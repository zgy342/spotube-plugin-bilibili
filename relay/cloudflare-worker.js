// Cloudflare Worker: a personal relay for Bilibili audio.
//
// Bilibili's CDN rejects requests that carry a player User-Agent (VLC/ExoPlayer) and
// requires a Referer for DASH audio. This worker re-adds both, so any player can stream.
//
// Deploy: dash.cloudflare.com -> Workers & Pages -> Create -> Worker -> paste -> Deploy.
// Free plan: 100,000 requests/day, no credit card, nothing to maintain.
//
// Usage:  https://<your-worker>.workers.dev/p?u=<url-encoded bilibili audio url>
// Health: https://<your-worker>.workers.dev/health

const BROWSER_UA =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';

export default {
  async fetch(request) {
    const url = new URL(request.url);

    if (url.pathname === '/health') {
      return new Response('ok', { headers: { 'content-type': 'text/plain' } });
    }

    const raw = url.searchParams.get('u');
    if (!raw) {
      return new Response('missing ?u=', { status: 400 });
    }

    let upstream;
    try {
      upstream = decodeURIComponent(raw);
    } catch {
      return new Response('bad url encoding', { status: 400 });
    }
    if (!/^https?:\/\//i.test(upstream)) {
      return new Response('bad url', { status: 400 });
    }

    const headers = new Headers();
    headers.set('User-Agent', BROWSER_UA);
    headers.set('Referer', 'https://www.bilibili.com/');
    const range = request.headers.get('Range');
    if (range) headers.set('Range', range);

    const upstreamResp = await fetch(upstream, {
      headers,
      method: 'GET',
      redirect: 'follow',
    });

    const out = new Headers(upstreamResp.headers);
    out.set('Access-Control-Allow-Origin', '*');
    out.delete('set-cookie');

    return new Response(upstreamResp.body, {
      status: upstreamResp.status,
      headers: out,
    });
  },
};
