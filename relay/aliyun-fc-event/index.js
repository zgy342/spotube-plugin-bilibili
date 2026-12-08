// Bilibili audio relay for Aliyun Function Compute (Node.js 18, CommonJS).
//
// Entry: handler "index.handler"   (file: index.js)
//
// Routes (path may be rewritten by FC, so behaviour is mostly query-driven):
//   no ?u=            -> health JSON (status ok) + diagnostics
//   ?probe=1|2|3      -> three binary return shapes (diagnostics)
//   ?dbg=1            -> echo the parsed event
//   ?u=<encoded url>  -> proxy Bilibili audio, Range passthrough, 2 MB chunks
//
// Notes:
//   * FC may hand the handler an object, a JSON string, or a Buffer; normalizeEvent
//     takes care of all three.
//   * Responses cap at MAX_CHUNK (2 MB) and answer 206 + Content-Range, which makes
//     the event-function response limit irrelevant for audio.

const BROWSER_UA =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';
const REFERER = 'https://www.bilibili.com/';
const MAX_CHUNK = 2 * 1024 * 1024;

function normalizeEvent(raw) {
  if (raw && typeof raw === 'object' && !Buffer.isBuffer(raw) && !Array.isArray(raw)) {
    return raw;
  }
  var text = raw;
  if (Buffer.isBuffer(raw)) text = raw.toString('utf8');
  if (typeof text === 'string') {
    try {
      var parsed = JSON.parse(text);
      if (parsed && typeof parsed === 'object') return parsed;
    } catch (e) {
      // ignore
    }
    return { __rawString: text };
  }
  return {};
}

function pathOf(event) {
  return (
    event.rawPath ||
    event.path ||
    (event.requestContext && event.requestContext.http && event.requestContext.http.path) ||
    ''
  );
}

function queryOf(event) {
  var objects = [
    event.queryParameters,
    event.queryStringParameters,
    event.queryString,
    event.query,
  ];
  for (var i = 0; i < objects.length; i++) {
    var candidate = objects[i];
    if (candidate && typeof candidate === 'object' && Object.keys(candidate).length) {
      return Object.assign({}, candidate);
    }
  }

  var raws = [
    event.requestContext && event.requestContext.http && event.requestContext.http.rawQueryString,
    event.rawQueryString,
    typeof event.queryString === 'string' ? event.queryString : '',
    typeof event.query === 'string' ? event.query : '',
  ];
  var raw = '';
  for (var j = 0; j < raws.length; j++) {
    if (typeof raws[j] === 'string' && raws[j].length) {
      raw = raws[j];
      break;
    }
  }

  var out = {};
  raw.split('&').forEach(function (pair) {
    if (!pair) return;
    var idx = pair.indexOf('=');
    var k = idx === -1 ? pair : pair.slice(0, idx);
    var v = idx === -1 ? '' : pair.slice(idx + 1);
    try {
      out[decodeURIComponent(k)] = v;
    } catch (e) {
      out[k] = v;
    }
  });
  return out;
}

function headerOf(event, name) {
  var headers = event.headers || {};
  var key = Object.keys(headers).find(function (k) {
    return k.toLowerCase() === name.toLowerCase();
  });
  return key ? headers[key] : '';
}

function parseRange(rangeHeader) {
  var m = /bytes=(\d+)-(\d*)/.exec(rangeHeader || '');
  if (!m) return { start: 0, end: MAX_CHUNK - 1 };
  var start = parseInt(m[1], 10) || 0;
  var rawEnd = m[2] ? parseInt(m[2], 10) : start + MAX_CHUNK - 1;
  return { start: start, end: Math.min(rawEnd, start + MAX_CHUNK - 1) };
}

function text(status, body, type) {
  return {
    statusCode: status,
    headers: { 'content-type': type || 'text/plain; charset=utf-8' },
    body: body,
  };
}

function json(status, obj) {
  return text(status, JSON.stringify(obj, null, 2), 'application/json; charset=utf-8');
}

exports.handler = async function (rawEvent, context) {
  var event = normalizeEvent(rawEvent);
  var path = String(pathOf(event) || '').replace(/\/+$/, '');
  var qs = queryOf(event);
  var raw = qs.u || qs.url || '';

  // --- diagnostics: three binary return shapes -------------------------------
  var probe = qs.probe || qs.v;
  if (probe && !raw) {
    var bytes = Buffer.from('RIFFPROBE-0123456789'.repeat(48));
    if (String(probe) === '3') {
      return {
        statusCode: 200,
        headers: { 'content-type': 'application/octet-stream', 'x-probe': 'base64-plain' },
        body: bytes.toString('base64'),
        isBase64Encoded: false,
      };
    }
    return {
      statusCode: 200,
      headers: { 'content-type': 'application/octet-stream', 'x-probe': 'base64-' + probe },
      body: bytes.toString('base64'),
      isBase64Encoded: String(probe) === '2' ? 'true' : true,
    };
  }

  // --- diagnostics: echo the event -------------------------------------------
  if (qs.dbg === '1' && !raw) {
    return json(200, {
      path: path,
      eventType: typeof rawEvent,
      isBuffer: Buffer.isBuffer(rawEvent),
      preview: String(Buffer.isBuffer(rawEvent) ? rawEvent.toString('utf8') : rawEvent).slice(0, 400),
      eventKeys: Object.keys(event || {}),
      parsedQuery: qs,
      headerKeys: Object.keys((event && event.headers) || {}),
    });
  }

  // --- health: any request without ?u= is a health check ----------------------
  if (!raw) {
    return json(200, {
      status: 'ok',
      note: 'pass ?u=<encoded bilibili url> to proxy audio',
      path: path,
      eventType: typeof rawEvent,
      isBuffer: Buffer.isBuffer(rawEvent),
      parsedQuery: qs,
      eventKeys: Object.keys(event || {}),
    });
  }

  // --- audio proxy ------------------------------------------------------------
  var upstream;
  try {
    upstream = decodeURIComponent(raw);
  } catch (e) {
    return text(400, 'bad url encoding');
  }
  if (!/^https?:\/\//i.test(upstream)) {
    return text(400, 'bad url');
  }

  var range = parseRange(headerOf(event, 'range'));

  var resp;
  try {
    resp = await fetch(upstream, {
      method: 'GET',
      redirect: 'follow',
      headers: {
        'User-Agent': BROWSER_UA,
        Referer: REFERER,
        Range: 'bytes=' + range.start + '-' + range.end,
      },
    });
  } catch (e) {
    return text(502, 'upstream error: ' + e.message);
  }

  if (resp.status >= 400) {
    var errBody = await resp.text().catch(function () {
      return '';
    });
    return text(resp.status, 'upstream ' + resp.status + ': ' + errBody.slice(0, 200));
  }

  var buf = Buffer.from(await resp.arrayBuffer());
  var total = (resp.headers.get('content-range') || '').split('/')[1] || '*';

  return {
    statusCode: 206,
    headers: {
      'content-type': resp.headers.get('content-type') || 'application/octet-stream',
      'accept-ranges': 'bytes',
      'content-range': 'bytes ' + range.start + '-' + (range.start + buf.length - 1) + '/' + total,
      'cache-control': 'no-store',
      'access-control-allow-origin': '*',
    },
    body: buf.toString('base64'),
    isBase64Encoded: true,
  };
};
