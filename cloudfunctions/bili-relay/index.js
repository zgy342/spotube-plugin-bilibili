// Bilibili audio relay for Tencent CloudBase / SCF (Node.js 18).
//
// Same job as relay/cloudflare-worker.js: re-add the browser User-Agent and the
// Referer that Bilibili's CDN demands, and pass Range requests through.
//
// Difference from the Worker: 云函数 responses are buffered, not streamed, and the
// synchronous response limit is ~6 MB. So every request is capped to MAX_CHUNK and
// answered with 206 + Content-Range; players then ask for the next chunk.
//
// Usage:  https://<function-url>/?u=<url-encoded bilibili url>
// Health: https://<function-url>/health

const BROWSER_UA =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';
const REFERER = 'https://www.bilibili.com/';
const MAX_CHUNK = 2 * 1024 * 1024; // 2 MB per response, well under the 6 MB limit

// SCF 函数 URL 的事件格式随「参数兼容」开关而变，这里把两种形态都兼容掉。
function pathOf(event) {
  return (
    event.path ||
    (event.requestContext && event.requestContext.http && event.requestContext.http.path) ||
    '/'
  );
}

/**
 * Different Tencent gateway flavours put the query in different places:
 *   参数兼容 off : requestContext.http.rawQueryString / rawQueryString
 *   API 网关风格 : queryString (object) or queryStringParameters (object)
 * So try every shape instead of guessing one.
 */
function queryOf(event) {
  const objects = [
    event.queryStringParameters,
    event.queryString,
    event.query,
    event.requestContext && event.requestContext.http && event.requestContext.http.queryString,
  ];
  for (const candidate of objects) {
    if (candidate && typeof candidate === 'object' && Object.keys(candidate).length) {
      const out = {};
      for (const k of Object.keys(candidate)) out[k] = candidate[k];
      return out;
    }
  }

  const raws = [
    event.requestContext && event.requestContext.http && event.requestContext.http.rawQueryString,
    event.rawQueryString,
    typeof event.queryString === 'string' ? event.queryString : '',
    typeof event.query === 'string' ? event.query : '',
  ];
  const raw = raws.find((r) => typeof r === 'string' && r.length) || '';

  const out = {};
  for (const pair of raw.split('&')) {
    if (!pair) continue;
    const idx = pair.indexOf('=');
    const k = idx === -1 ? pair : pair.slice(0, idx);
    const v = idx === -1 ? '' : pair.slice(idx + 1);
    try {
      out[decodeURIComponent(k)] = v;
    } catch (e) {
      out[k] = v;
    }
  }
  return out;
}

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

async function handleEvent(event) {
  const path = pathOf(event);

  if (path.replace(/\/+$/, '').endsWith('/health')) {
    return { statusCode: 200, headers: { 'content-type': 'text/plain; charset=utf-8' }, body: 'ok' };
  }

  // Diagnostic: show the event shape the gateway actually sent (keys + parsed query).
  if (path.replace(/\/+$/, '').endsWith('/debug')) {
    const info = {
      path,
      eventKeys: Object.keys(event || {}),
      parsedQuery: queryOf(event || {}),
      headerKeys: Object.keys((event && event.headers) || {}),
      requestContextKeys: Object.keys((event && event.requestContext) || {}),
    };
    return {
      statusCode: 200,
      headers: { 'content-type': 'application/json; charset=utf-8' },
      body: JSON.stringify(info, null, 2),
    };
  }

  // Diagnostic: three ways of returning binary, to find what this gateway accepts.
  //   /probe?v=1  base64 + isBase64Encoded=true   (boolean)
  //   /probe?v=2  base64 + isBase64Encoded="true" (string)
  //   /probe?v=3  raw Buffer body, no base64
  if (path.replace(/\/+$/, '').endsWith('/probe')) {
    const v = String(queryOf(event).v || '1');
    const bytes = Buffer.from('RIFFPROBE-0123456789'.repeat(48));

    if (v === '3') {
      return {
        statusCode: 200,
        headers: { 'content-type': 'application/octet-stream', 'x-probe': 'buffer' },
        body: bytes,
      };
    }

    const body = bytes.toString('base64');
    return {
      statusCode: 200,
      headers: { 'content-type': 'application/octet-stream', 'x-probe': `base64-${v}` },
      body,
      isBase64Encoded: v === '2' ? 'true' : true,
    };
  }

  const qs = queryOf(event);
  const raw = qs.u || qs.url || '';
  if (!raw) {
    return {
      statusCode: 400,
      headers: { 'content-type': 'text/plain; charset=utf-8' },
      body: 'missing ?u=',
    };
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
    return {
      statusCode: 502,
      headers: { 'content-type': 'text/plain; charset=utf-8' },
      body: `upstream error: ${e.message}`,
    };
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
      'cache-control': 'no-store',
      'access-control-allow-origin': '*',
    },
    body: buf.toString('base64'),
    isBase64Encoded: true,
  };
}

// SCF 的执行方法字段在不同版本里叫 index.main / index.main_handler / index.handler，
// 三个都导出，省得去控制台里翻那个被藏起来的配置项。
exports.main = handleEvent;
exports.main_handler = handleEvent;
exports.handler = handleEvent;
