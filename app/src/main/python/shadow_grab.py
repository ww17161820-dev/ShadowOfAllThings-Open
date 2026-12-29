"""媒体抓取入口：yt-dlp 官方库直调（纯 Python，无原生库）。

职责只有三件：解析链接信息、下载单文件、分轨下载（视频/音频各一份，
交给 Kotlin 侧 MediaMuxer 做无损封装）。
明确不做转码——转码需要 ffmpeg，本项目不打包 ffmpeg，也不假装能转。
"""

import json
import os

try:
    import certifi
    os.environ.setdefault("SSL_CERT_FILE", certifi.where())
except Exception:
    pass


# --------------------------------------------------------------------------
# 2.0.4 P0-2：出网 100% 单入口 · 逐跳防重定向 + 防 DNS 重绑定
# strict_lan=True 时，下载前先手动跟一遍重定向（禁用自动跳转），
# 每一跳都校验落点：https 放行；http/ws 只允许局域网私有地址/回环。
# 这样即便远端返回 302 到公网明文，也会在落地前被拒绝。
# --------------------------------------------------------------------------

def _is_reserved(ip):
    """2.1.1 P2-9：保留网段一律拒绝（0/8、文档网段、组播、240/4、未指定地址）。"""
    import ipaddress
    try:
        if ip.is_multicast or ip.is_unspecified or ip.is_reserved:
            return True
        if ip.version == 4:
            b = int(ip)
            if b >> 24 == 0:                       # 0.0.0.0/8
                return True
            if (b >> 24) >= 240:                   # 240.0.0.0/4
                return True
            # 192.0.2.0/24 / 198.51.100.0/24 / 203.0.113.0/24 文档网段
            if ip in ipaddress.ip_network("192.0.2.0/24") \
                    or ip in ipaddress.ip_network("198.51.100.0/24") \
                    or ip in ipaddress.ip_network("203.0.113.0/24"):
                return True
    except Exception:
        return True
    return False


def _is_private_host(h):
    import ipaddress
    import socket
    h = (h or "").strip().strip("[]").lower()
    if not h:
        return False
    if h == "localhost" or h.endswith(".local"):
        return True
    try:
        infos = socket.getaddrinfo(h, None)
    except Exception:
        return False
    if not infos:
        return False
    for info in infos:
        try:
            ip = ipaddress.ip_address(info[4][0])
        except Exception:
            return False
        if _is_reserved(ip):
            return False
        if not (ip.is_private or ip.is_loopback or ip.is_link_local):
            return False
    return True


def _guard(url, strict_lan=True, max_hops=5):
    """逐跳校验并返回最终落点；strict_lan=False 时原样返回（仅测试/显式豁免）。"""
    if not strict_lan:
        return url
    import urllib.error
    import urllib.parse
    import urllib.request

    class _NoRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, req, fp, code, msg, headers, newurl):
            return None

    opener = urllib.request.build_opener(_NoRedirect)
    current = url
    for _ in range(max_hops):
        parsed = urllib.parse.urlparse(current)
        scheme = (parsed.scheme or "").lower()
        host = parsed.hostname or ""
        if scheme in ("http", "ws"):
            if not _is_private_host(host):
                raise ValueError("仅允许局域网私有地址明文连接，已拒绝：" + current)
        elif scheme not in ("https", "wss", "ssl"):
            raise ValueError("拒绝非 http(s) 协议：" + current)
        code = -1
        location = None
        try:
            resp = opener.open(urllib.request.Request(current, method="HEAD"), timeout=8)
            code = resp.getcode()
            location = resp.headers.get("Location")
            resp.close()
        except urllib.error.HTTPError as exc:
            code = exc.code
            location = exc.headers.get("Location") if exc.headers else None
        if code in (301, 302, 303, 307, 308) and location:
            current = urllib.parse.urljoin(current, location)
            continue
        return current
    raise ValueError("重定向超过 %d 跳，已拒绝：%s" % (max_hops, url))


def _opts(outdir, fmt):
    return {
        "outtmpl": os.path.join(outdir, "%(title).80s_%(id)s.%(ext)s"),
        "format": fmt,
        "noplaylist": True,
        "quiet": True,
        "no_warnings": True,
        "noprogress": True,
        "socket_timeout": 20,
        "retries": 2,
        "cachedir": False,
        "nocheckcertificate": False,
        "prefer_free_formats": False,
    }


def probe(url, strict_lan=True):
    """只解析不下，返回标题/时长/可选清晰度，用于让用户决定要不要下。"""
    try:
        from yt_dlp import YoutubeDL
        url = _guard(url, strict_lan)
        opts = _opts("/tmp", "b")
        opts["skip_download"] = True
        with YoutubeDL(opts) as ydl:
            info = ydl.extract_info(url, download=False)
        formats = info.get("formats") or []
        heights = sorted(
            {f.get("height") for f in formats if isinstance(f.get("height"), int)},
            reverse=True,
        )[:6]
        return json.dumps({
            "ok": True,
            "title": info.get("title"),
            "duration": info.get("duration"),
            "uploader": info.get("uploader"),
            "heights": heights,
            "size_hint": info.get("filesize") or info.get("filesize_approx"),
        }, ensure_ascii=False)
    except Exception as e:
        return json.dumps(
            {"ok": False, "error": "%s: %s" % (type(e).__name__, e)}, ensure_ascii=False
        )


def grab(url, outdir, mode="single", strict_lan=True):
    """mode: single=带音轨的单文件；video=仅画面；audio=仅声音。"""
    try:
        from yt_dlp import YoutubeDL
        url = _guard(url, strict_lan)
        os.makedirs(outdir, exist_ok=True)
        fmt = {
            "single": "b[ext=mp4]/b",
            "video": "bv*[ext=mp4]/bv*/b",
            "audio": "ba/b",
        }.get(mode, "b")
        files = []

        def hook(d):
            if d.get("status") == "finished":
                path = d.get("filename")
                if path:
                    files.append(path)

        opts = _opts(outdir, fmt)
        opts["progress_hooks"] = [hook]
        with YoutubeDL(opts) as ydl:
            info = ydl.extract_info(url, download=True)
        if not files:
            for item in info.get("requested_downloads") or []:
                path = item.get("filepath")
                if path:
                    files.append(path)
        return json.dumps({
            "ok": bool(files),
            "files": files,
            "title": info.get("title"),
        }, ensure_ascii=False)
    except Exception as e:
        return json.dumps(
            {"ok": False, "files": [], "error": "%s: %s" % (type(e).__name__, e)},
            ensure_ascii=False,
        )
