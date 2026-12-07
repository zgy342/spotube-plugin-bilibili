# Bilibili stream relay for the Spotube plugin.
# Spotube's StreamProxy forwards VLC's User-Agent, and Bilibili's CDN only accepts a
# browser UA (plus Referer for DASH/upos). This relay adds both and passes Range through.
param(
    [int]$Port = 8791,
    [string]$BindHost = '127.0.0.1'
)

$ErrorActionPreference = 'Stop'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
[Net.ServicePointManager]::DefaultConnectionLimit = 64

$ChromeUA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36'

$listener = New-Object System.Net.HttpListener
$listener.Prefixes.Add("http://${BindHost}:$Port/")
$listener.Start()
Write-Host "bili-relay listening on http://${BindHost}:$Port/  (ctrl+c to stop)"

while ($listener.IsListening) {
    $ctx = $null
    try {
        $ctx = $listener.GetContext()
    } catch {
        break
    }

    $req = $ctx.Request
    $res = $ctx.Response
    try {
        if ($req.Url.AbsolutePath -eq '/health') {
            $body = [Text.Encoding]::UTF8.GetBytes('ok')
            $res.ContentType = 'text/plain'
            $res.OutputStream.Write($body, 0, $body.Length)
            continue
        }

        $raw = $req.QueryString['u']
        if ([string]::IsNullOrWhiteSpace($raw)) {
            $res.StatusCode = 400
            continue
        }
        $upstream = [uri]::UnescapeDataString($raw)
        if ($upstream -notmatch '^https?://') {
            $res.StatusCode = 400
            continue
        }

        $hreq = [Net.HttpWebRequest]::Create($upstream)
        $hreq.UserAgent = $ChromeUA
        $hreq.Referer = 'https://www.bilibili.com/'
        $hreq.AllowAutoRedirect = $true
        $hreq.Timeout = 20000
        $hreq.ReadWriteTimeout = 60000
        $hreq.KeepAlive = $true

        $range = $req.Headers['Range']
        if ($range -and ($range -match 'bytes=(\d+)-(\d*)')) {
            $start = [int64]$matches[1]
            if ($matches[2] -ne '') {
                $hreq.AddRange($start, [int64]$matches[2])
            } else {
                $hreq.AddRange($start)
            }
        }

        $hres = $hreq.GetResponse()
        $res.StatusCode = [int]$hres.StatusCode
        if ($hres.ContentType) { $res.ContentType = $hres.ContentType }
        $cr = $hres.Headers['Content-Range']
        if ($cr) { $res.AddHeader('Content-Range', $cr) }
        $ar = $hres.Headers['Accept-Ranges']
        if ($ar) { $res.AddHeader('Accept-Ranges', $ar) } else { $res.AddHeader('Accept-Ranges', 'bytes') }
        if ($hres.ContentLength -ge 0) { $res.ContentLength64 = $hres.ContentLength }

        $src = $hres.GetResponseStream()
        $buf = New-Object byte[] 131072
        while (($n = $src.Read($buf, 0, $buf.Length)) -gt 0) {
            $res.OutputStream.Write($buf, 0, $n)
        }
        $src.Close()
        $hres.Close()
    } catch {
        try { $res.StatusCode = 502 } catch { }
    } finally {
        try { $res.OutputStream.Close() } catch { }
        try { $res.Close() } catch { }
    }
}
