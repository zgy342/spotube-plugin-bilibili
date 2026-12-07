// Bilibili audio relay for Tencent CloudBase / SCF (Node.js 18).
//
// Same job as relay/cloudflare-worker.js: re-add the browser User-Agent and the
// Referer that Bilibili's CDN demands, and pass Range requests through.
//
// Difference from the Worker: 云函数 responses are buffered, not streamed, and the
// synchronous response limit is ~6 MB. So every request is capped to MAX_CHUNK and
// answered with 206 + Content-Range; players then ask for the next chunk.
//
// Usage:  https://<your-http-access-domain>/bili-relay?u=<url-encoded bilibili url>
// Health: https://<your-http-access-domain>/bili-relay/health

const BROWSER_UA =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';
const REFERER = 'https://www.bilibili.com/';
const MAX_CHUNK = 2 * 1024 * 1024; // 2 MB per response, well under the 6 MB limit

function headerOf(event, name) {
  const headers = event.headers || {};
  const key = Object.keys(headers).find((k) => k.toLowerCase() === name.toLowerCase());
  return key ? headers[key] : '';
}

function parseRange(rangeHeader) {
  const m = /bytes=(\d+)-(\d*)/.exec(rangeHeader || '');
  if (!m) return { start: 0, end: MAX_CHUNK - 1 };
  const start = parseInt(m[1], 10) || 0;
  const rawEnd = m[2] ? parseInt(m[2], 10) : start + MAX_CHUNK - 1;
  return { start, end: Math.min(rawEnd, start + MAX_CHUNK - 1) };
}

exports.main = async (event) => {
  const path = event.path || '/';
  if (path.replace(/\/+$/, '').endsWith('/health')) {
    return { statusCode: 200, headers: { 'content-type': 'text/plain; charset=utf-8' }, body: 'ok' };
  }

  const qs = event.queryStringParameters || {};
  const raw = qs.u || qs.url || '';
  if (!raw) {
    return { statusCode: 400, headers: { 'content-type': 'text/plain' }, body: 'missing ?u=' };
  }

  let upstream;
  try {
    upstream = decodeURIComponent(raw);
  } catch (e) {
    return { statusCode: 400, headers: { 'content-type': 'text/plain' }, body: 'bad url encoding' };
  }
  if (!/^https?:\/\//i.test(upstream)) {
    return { statusCode: 400, headers: { 'content-type': 'text/plain' }, body: 'bad url' };
  }

  const { start, end } = parseRange(headerOf(event, 'range'));

  let resp;
  try {
    resp = await fetch(upstream, {
      method: 'GET',
      redirect: 'follow',
      headers: {
        'User-Agent': BROWSER_UA,
        Referer: REFERER,
        Range: `bytes=${start}-${end}`,
      },
    });
  } catch (e) {
    return { statusCode: 502, headers: { 'content-type': 'text/plain' }, body: `upstream error: ${e.message}` };
  }

  if (resp.status >= 400) {
    const text = await resp.text().catch(() => '');
    return {
      statusCode: resp.status,
      headers: { 'content-type': 'text/plain; charset=utf-8' },
      body: `upstream ${resp.status}: ${text.slice(0, 200)}`,
    };
  }

  const buf = Buffer.from(await resp.arrayBuffer());
  const total = (resp.headers.get('content-range') || '').split('/')[1] || '*';
  const lastByte = start + buf.length - 1;

  return {
    statusCode: 206,
    headers: {
      'content-type': resp.headers.get('content-type') || 'application/octet-stream',
      'accept-ranges': 'bytes',
      'content-range': `bytes ${start}-${lastByte}/${total}`,
      'content-length': String(buf.length),
      'cache-control': 'no-store',
      'access-control-allow-origin': '*',
    },
    body: buf.toString('base64'),
    isBase64Encoded: true,
  };
};
