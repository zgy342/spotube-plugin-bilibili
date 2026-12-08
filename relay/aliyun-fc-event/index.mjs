// Bilibili audio relay as an Aliyun Function Compute **event function** (Node.js 18, ESM).
//
// Entry: index.handler  (请求处理程序填 index.handler)
//
// Why event function here: the function was created as an event function with an HTTP
// trigger. Aliyun's HTTP trigger honours `isBase64Encoded` in the response, so binary
// audio can be returned - unlike Tencent SCF's function URL.
//
// Responses are capped to MAX_CHUNK (2 MB) per request and answered with 206 +
// Content-Range, so the player streams the file in chunks.
//
// Routes:
//   /health           -> "ok"
//   /probe?v=1|2|3    -> three ways of returning the same 912 bytes (diagnostic)
//   /debug            -> echoes the parsed event
//   /?u=<encoded>     -> proxied audio (also /p?u=)

const BROWSER_UA =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';
const REFERER = 'https://www.bilibili.com/';
const MAX_CHUNK = 2 * 1024 * 1024;

function pathOf(event) {
  return (
    event.rawPath ||
    event.path ||
    (event.requestContext &&
      event.requestContext.http &&
      event.requestContext.http.path) ||
    '/'
  );
}

function queryOf(event) {
  const objects = [
    event.queryParameters,
    event.queryStringParameters,
    event.queryString,
    event.query,
  ];
  for (const candidate of objects) {
    if (candidate && typeof candidate === 'object' && Object.keys(candidate).length) {
      return { ...candidate };
    }
  }

  const raws = [
    (event.requestContext && event.requestContext.http && event.requestContext.http.rawQueryString) ||
      '',
    event.rawQueryString || '',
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
    } catch {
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

function text(status, body, type) {
  return {
    statusCode: status,
    headers: { 'content-type': type || 'text/plain; charset=utf-8' },
    body,
  };
}

async function handleEvent(event, context) {
  const path = pathOf(event).replace(/\/+$/, '');

  if (path.endsWith('/health')) {
    return text(200, 'ok');
  }

  if (path.endsWith('/debug')) {
    return text(
      200,
      JSON.stringify(
        {
          path,
          eventKeys: Object.keys(event || {}),
          parsedQuery: queryOf(event || {}),
          headerKeys: Object.keys((event && event.headers) || {}),
          requestContextKeys: Object.keys((event && event.requestContext) || {}),
        },
        null,
        2,
      ),
      'application/json; charset=utf-8',
    );
  }

  // Diagnostic: three ways of returning the same binary payload.
  if (path.endsWith('/probe')) {
    const v = String(queryOf(event).v || '1');
    const bytes = Buffer.from('RIFFPROBE-0123456789'.repeat(48));

    if (v === '3') {
      return {
        statusCode: 200,
        headers: { 'content-type': 'application/octet-stream', 'x-probe': 'base64-plain' },
        body: bytes.toString('base64'),
        isBase64Encoded: false,
      };
    }
    return {
      statusCode: 200,
      headers: { 'content-type': 'application/octet-stream', 'x-probe': `base64-${v}` },
      body: bytes.toString('base64'),
      isBase64Encoded: v === '2' ? 'true' : true,
    };
  }

  const qs = queryOf(event);
  const raw = qs.u || qs.url || '';
  if (!raw) {
    return text(400, 'missing ?u=');
  }

  let upstream;
  try {
    upstream = decodeURIComponent(raw);
  } catch {
    return text(400, 'bad url encoding');
  }
  if (!/^https?:\/\//i.test(upstream)) {
    return text(400, 'bad url');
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
    return text(502, `upstream error: ${e.message}`);
  }

  if (resp.status >= 400) {
    const body = await resp.text().catch(() => '');
    return text(resp.status, `upstream ${resp.status}: ${body.slice(0, 200)}`);
  }

  const buf = Buffer.from(await resp.arrayBuffer());
  const total = (resp.headers.get('content-range') || '').split('/')[1] || '*';

  return {
    statusCode: 206,
    headers: {
      'content-type': resp.headers.get('content-type') || 'application/octet-stream',
      'accept-ranges': 'bytes',
      'content-range': `bytes ${start}-${start + buf.length - 1}/${total}`,
      'cache-control': 'no-store',
      'access-control-allow-origin': '*',
    },
    body: buf.toString('base64'),
    isBase64Encoded: true,
  };
};

// Aliyun's Node.js 18 runtime differs slightly between console versions in how it
// looks up the entry point. Export every shape we know of:
//   index.handler (named)  |  module.default  |  index.main
export const handler = handleEvent;
export const main = handleEvent;
export const main_handler = handleEvent;
export default handleEvent;