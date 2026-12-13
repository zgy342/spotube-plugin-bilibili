// Bilibili audio relay — NAS / Linux / Docker 部署版（Node.js 18+，零依赖）
//
// 和 relay/aliyun-fc-web/index.mjs 逻辑相同，但设计为**常驻服务**：
// 原生流式转发，没有 base64、没有 6MB 上限、没有冷启动、没有调用计费。
// 适合群晖 / 威联通 / TrueNAS / 树莓派 / 任意常开 Linux 机器。
//
// 启动：
//   node bili-relay-nas.mjs            # 默认 0.0.0.0:8791
//   PORT=9000 node bili-relay-nas.mjs  # 自定义端口
//
// 路由：
//   GET /health          -> "ok"
//   GET /p?u=<encoded>   -> 转发音频（Range 透传）
//   GET /?u=<encoded>    -> 同上
//   GET /debug           -> 回显请求信息

import http from 'node:http';
import https from 'node:https';

const PORT = Number(process.env.PORT || 8791);
const HOST = process.env.HOST || '0.0.0.0';
const BROWSER_UA =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';
const REFERER = 'https://www.bilibili.com/';

const PASS_THROUGH = [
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

  if (path.endsWith('/health')) return send(res, 200, 'ok');

  if (path.endsWith('/debug')) {
    return send(
      res,
      200,
      JSON.stringify(
        { method: req.method, url: req.url, path, range: req.headers.range || null },
        null,
        2,
      ),
      'application/json; charset=utf-8',
    );
  }

  const raw = url.searchParams.get('u') || url.searchParams.get('url');
  if (!raw) return send(res, 400, 'missing ?u=');

  let upstream;
  try {
    upstream = new URL(decodeURIComponent(raw));
  } catch {
    return send(res, 400, 'bad url');
  }
  if (upstream.protocol !== 'https:' && upstream.protocol !== 'http:') {
    return send(res, 400, 'bad scheme');
  }

  const headers = { 'User-Agent': BROWSER_UA, Referer: REFERER, Accept: '*/*' };
  if (req.headers.range) headers.Range = req.headers.range;

  const client = upstream.protocol === 'http:' ? http : https;
  const proxyReq = client.request(
    {
      hostname: upstream.hostname,
      port: upstream.port || (upstream.protocol === 'http:' ? 80 : 443),
      path: upstream.pathname + upstream.search,
      method: 'GET',
      headers,
      timeout: 25000,
    },
    (proxyRes) => {
      const out = { 'access-control-allow-origin': '*' };
      for (const n of PASS_THROUGH) {
        if (proxyRes.headers[n] !== undefined) out[n] = proxyRes.headers[n];
      }
      res.writeHead(proxyRes.statusCode || 502, out);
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

server.listen(PORT, HOST, () => {
  console.log(`bili-relay listening on http://${HOST}:${PORT}`);
  console.log(`  health: http://<this-host>:${PORT}/health`);
});
