// Bilibili audio relay as an Aliyun Function Compute **Web function** (Node.js 18).
//
// ESM build (.mjs): Aliyun's Node 18 web-function bootstrap loads the entry as an ES
// module, so this file uses `import` instead of `require`.
//
// Why Web function: it runs a real HTTP server behind the FC proxy, so audio bytes are
// streamed straight through. No base64, no 6 MB response limit, Range works natively.
//
// Routes:
//   GET /health          -> "ok"
//   GET /p?u=<encoded>   -> proxied audio (Range passthrough)
//   GET /?u=<encoded>    -> same
//   GET /debug           -> echoes the parsed request, for troubleshooting

import http from 'node:http';
import https from 'node:https';
import process from 'node:process';

const PORT = process.env.PORT || process.env.FC_SERVER_PORT || 9000;
const BROWSER_UA =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';
const REFERER = 'https://www.bilibili.com/';

const PASS_THROUGH_HEADERS = [
  'content-type',
  'content-length',
  'content-range',
  'accept-ranges',
  'last-modified',
  'etag',
  'cache-control',
];

function send(res, status, body, type) {
  res.writeHead(status, {
    'content-type': type || 'text/plain; charset=utf-8',
    'access-control-allow-origin': '*',
  });
  res.end(body);
}

const server = http.createServer((req, res) => {
  let url;
  try {
    url = new URL(req.url, 'http://localhost');
  } catch {
    return send(res, 400, 'bad request');
  }

  const path = url.pathname.replace(/\/+$/, '');

  if (path.endsWith('/health')) {
    return send(res, 200, 'ok');
  }

  if (path.endsWith('/debug')) {
    return send(
      res,
      200,
      JSON.stringify(
        {
          method: req.method,
          url: req.url,
          path,
          range: req.headers.range || null,
          host: req.headers.host || null,
        },
        null,
        2,
      ),
      'application/json; charset=utf-8',
    );
  }

  const raw = url.searchParams.get('u') || url.searchParams.get('url');
  if (!raw) {
    return send(res, 400, 'missing ?u=');
  }

  let upstream;
  try {
    upstream = new URL(decodeURIComponent(raw));
  } catch {
    return send(res, 400, 'bad url');
  }
  if (upstream.protocol !== 'https:' && upstream.protocol !== 'http:') {
    return send(res, 400, 'bad scheme');
  }

  const headers = {
    'User-Agent': BROWSER_UA,
    Referer: REFERER,
    Accept: '*/*',
  };
  if (req.headers.range) headers.Range = req.headers.range;

  const client = upstream.protocol === 'http:' ? http : https;
  const proxyReq = client.request(
    {
      protocol: upstream.protocol,
      hostname: upstream.hostname,
      port: upstream.port || (upstream.protocol === 'http:' ? 80 : 443),
      path: upstream.pathname + upstream.search,
      method: 'GET',
      headers,
      timeout: 25000,
    },
    (proxyRes) => {
      const outHeaders = { 'access-control-allow-origin': '*' };
      for (const name of PASS_THROUGH_HEADERS) {
        if (proxyRes.headers[name] !== undefined) outHeaders[name] = proxyRes.headers[name];
      }
      res.writeHead(proxyRes.statusCode || 502, outHeaders);
      proxyRes.pipe(res);
      proxyRes.on('error', () => res.destroy());
    },
  );

  proxyReq.on('timeout', () => proxyReq.destroy(new Error('upstream timeout')));
  proxyReq.on('error', (err) => {
    if (!res.headersSent) send(res, 502, `upstream error: ${err.message}`);
    else res.destroy();
  });

  req.on('close', () => proxyReq.destroy());
  proxyReq.end();
});

server.listen(PORT, '0.0.0.0', () => {
  console.log(`bili-relay (Aliyun FC web function) listening on ${PORT}`);
});
