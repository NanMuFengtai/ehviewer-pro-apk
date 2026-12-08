#!/usr/bin/env python3
"""测试专用的最小 WebDAV 服务。只给自己用，不进任何产品包。

支持：PROPFIND(depth 0/1)、MKCOL、PUT、GET、DELETE、HEAD、OPTIONS，
外加一组控制端点，用来注入失败与慢响应：

    POST /__control   {"method": "PROPFIND", "times": 2, "status": 503,
                       "retry_after": 2, "slow_ms": 800, "prefix": "d",
                       "mtime_days_ago": 45,
                       "redirect_method": "PUT", "redirect_times": 1,
                       "redirect_location": "/ehviewer-pro/devices/a/ops.jsonl"}
    POST /__reset     清空文件与注入配置
    GET  /__health    200 表示服务活着
    GET  /__state     返回当前文件/目录清单（JSON）

prefix 控制 multistatus 的 XML 前缀，用来测三种真实服务端的写法：
    "d"     -> <d:multistatus xmlns:d="DAV:">（ownCloud/Nextcloud 风格）
    "D"     -> <D:multistatus xmlns:D="DAV:">
    "none"  -> <multistatus xmlns="DAV:">

用法：
    python3 tools/webdav-test-server/server.py --port 18080
    python3 tools/webdav-test-server/server.py --port 18080 --auth user:pass
"""

import argparse
import base64
import datetime
import json
import os
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import unquote, urlparse

STATE_LOCK = threading.Lock()
FILES = {}      # path -> bytes
DIRS = {"/"}    # path -> set
CONTROL = {
    "fail_method": None,
    "fail_times": 0,
    "fail_status": 0,
    "retry_after": None,
    "slow_ms": 0,
    "prefix": "d",
    # PROPFIND 里 Last-Modified 往前偏这么多天。用来测「超期设备可清理」：
    # 服务是纯内存的，文件没有真实 mtime，不偏就永远显示「刚刚写过」。
    "mtime_days_ago": 0,
    # 302 注入：模拟 Nextcloud 的补斜杠、坚果云的 http→https。
    # 只对指定方法生效，次数用完就恢复正常处理（客户端跟随后那次请求会走到这里）。
    "redirect_method": None,
    "redirect_times": 0,
    "redirect_location": None,
}
COUNTS = {}     # method -> 已处理的请求数


def log(msg):
    sys.stderr.write("[webdav-test] %s\n" % msg)
    sys.stderr.flush()


def normalize(path):
    path = unquote(path or "/")
    if not path.startswith("/"):
        path = "/" + path
    if len(path) > 1 and path.endswith("/"):
        path = path.rstrip("/")
    return path


def parent_of(path):
    if path == "/":
        return "/"
    idx = path.rfind("/")
    return path[:idx] if idx > 0 else "/"


def xml_escape(text):
    return (
        text.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace('"', "&quot;")
    )


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "WebDavTest/1.0"

    # ---- 基础 ----

    def send_error(self, code, message=None, explain=None):
        """记录原始请求行：501（不认识的方法）这类不进 do_* 的响应只有这里能抓到现场。"""
        log("ERR code=%s line=%r msg=%s" % (code, getattr(self, "requestline", ""), message))
        super().send_error(code, message, explain)

    def log_message(self, fmt, *args):
        # 默认实现会往 stderr 打一行一行的访问日志，测试输出会被刷屏
        pass

    def _send(self, status, body=b"", headers=None):
        self.send_response(status)
        self.send_header("Content-Length", str(len(body)))
        for key, value in (headers or {}).items():
            self.send_header(key, value)
        self.end_headers()
        if body and self.command != "HEAD":
            self.wfile.write(body)

    def _read_body(self):
        length = int(self.headers.get("Content-Length") or 0)
        return self.rfile.read(length) if length else b""

    def _authorized(self):
        expected = self.server.auth
        if not expected:
            return True
        header = self.headers.get("Authorization") or ""
        if not header.startswith("Basic "):
            return False
        try:
            raw = base64.b64decode(header[6:]).decode("utf-8")
        except Exception:
            return False
        return raw == expected

    # ---- 故障注入 ----

    def _maybe_fail(self):
        """返回 True 表示已经替客户端处理完（发送了失败响应）。"""
        with STATE_LOCK:
            method = self.command
            COUNTS[method] = COUNTS.get(method, 0) + 1
            log("%s %s" % (method, self.path))
            slow = CONTROL["slow_ms"]
            redirect = (
                CONTROL["redirect_method"] == method
                and CONTROL["redirect_times"] > 0
                and CONTROL["redirect_location"]
            )
            if redirect:
                CONTROL["redirect_times"] -= 1
                location = CONTROL["redirect_location"]
            fail = (
                CONTROL["fail_method"] == method
                and CONTROL["fail_times"] > 0
                and CONTROL["fail_status"] > 0
            )
            status = CONTROL["fail_status"]
            retry_after = CONTROL["retry_after"]
            if fail:
                CONTROL["fail_times"] -= 1
        if slow:
            time.sleep(slow / 1000.0)
        if redirect or fail:
            # 必须先读掉请求体再回响应。不读的话，keep-alive 连接上残留的 body 会跟
            # 下一个请求行粘在一起，服务端把 "bodyPUT /x" 当成方法名回 501——
            # 设备上表现为「302 跟随之后所有请求都 501」，查了半天才发现是测试服务的锅。
            self._read_body()
        if redirect:
            self._send(302, b"", {"Location": location})
            return True
        if fail:
            headers = {}
            if retry_after is not None:
                headers["Retry-After"] = str(retry_after)
            log("injecting %d for %s" % (status, method))
            self._send(status, b"injected failure", headers)
            return True
        return False

    # ---- 控制端点 ----

    def _handle_control(self, path):
        if path == "/__health":
            self._send(200, b"ok", {"Content-Type": "text/plain"})
            return True
        if path == "/__reset":
            # 必须读掉 body：带 Content-Length 的 POST 不读，keep-alive 上残留的 body
            # 会被当成下一个请求行（`{}` 直接 400），和 302 不读 body 是同一个坑。
            self._read_body()
            with STATE_LOCK:
                FILES.clear()
                DIRS.clear()
                DIRS.add("/")
                COUNTS.clear()
                CONTROL.update(
                    fail_method=None,
                    fail_times=0,
                    fail_status=0,
                    retry_after=None,
                    slow_ms=0,
                    prefix="d",
                    # 重定向和 mtime 偏移也必须清：只清 fail_* 的话，上一次注入的
                    # redirect_times=1 会留到下一轮，把首次同步的 PUT 302 到不存在的
                    # /moved/...，表现为「父目录不存在（409）」，排查时会严重误判。
                    mtime_days_ago=0,
                    redirect_method=None,
                    redirect_times=0,
                    redirect_location=None,
                )
            self._send(200, b"reset", {"Content-Type": "text/plain"})
            return True
        if path == "/__control":
            body = self._read_body()
            payload = json.loads(body or b"{}")
            with STATE_LOCK:
                for key in (
                    "fail_method",
                    "fail_times",
                    "fail_status",
                    "retry_after",
                    "slow_ms",
                    "prefix",
                    "mtime_days_ago",
                    "redirect_method",
                    "redirect_times",
                    "redirect_location",
                ):
                    if key in payload:
                        CONTROL[key] = payload[key]
                COUNTS.clear()
            self._send(200, b"ok", {"Content-Type": "text/plain"})
            return True
        if path == "/__state":
            with STATE_LOCK:
                snapshot = {
                    "dirs": sorted(DIRS),
                    "files": {k: len(v) for k, v in sorted(FILES.items())},
                    "control": dict(CONTROL),
                    "counts": dict(COUNTS),
                }
            self._send(200, json.dumps(snapshot).encode(), {"Content-Type": "application/json"})
            return True
        return False

    # ---- WebDAV ----

    def _multistatus(self, path, entries, depth):
        prefix = CONTROL["prefix"] or "d"
        if prefix == "none":
            ns = 'xmlns="DAV:"'
            open_tag = "<multistatus %s>" % ns
            close_tag = "</multistatus>"
            response = "response"
            href = "href"
            propstat = "propstat"
            prop = "prop"
            status = "status"
            resourcetype = "resourcetype"
            collection = "collection"
            getcontentlength = "getcontentlength"
            getlastmodified = "getlastmodified"
            getetag = "getetag"
            displayname = "displayname"
        else:
            ns = 'xmlns:%s="DAV:"' % prefix
            open_tag = "<%s:multistatus %s>" % (prefix, ns)
            close_tag = "</%s:multistatus>" % prefix
            response = "%s:response" % prefix
            href = "%s:href" % prefix
            propstat = "%s:propstat" % prefix
            prop = "%s:prop" % prefix
            status = "%s:status" % prefix
            resourcetype = "%s:resourcetype" % prefix
            collection = "%s:collection" % prefix
            getcontentlength = "%s:getcontentlength" % prefix
            getlastmodified = "%s:getlastmodified" % prefix
            getetag = "%s:getetag" % prefix
            displayname = "%s:displayname" % prefix

        chunks = ['<?xml version="1.0" encoding="utf-8"?>', open_tag]
        for entry_path, is_dir, size in entries:
            if is_dir:
                type_xml = "<{rt}><{c}/></{rt}>".format(rt=resourcetype, c=collection)
                size_xml = ""
                etag_xml = ""
            else:
                type_xml = "<{rt}/>".format(rt=resourcetype)
                size_xml = "<{n}>{s}</{n}>".format(n=getcontentlength, s=size)
                etag_xml = '<{n}>"{s}"</{n}>'.format(n=getetag, s=size)
            modified = (
                datetime.datetime.now(datetime.timezone.utc)
                - datetime.timedelta(days=CONTROL["mtime_days_ago"])
            ).strftime("%a, %d %b %Y %H:%M:%S GMT")
            name = entry_path.rsplit("/", 1)[-1] or "/"
            chunks.append(
                "<{resp}>"
                "<{href}>{href_text}</{href}>"
                "<{ps}>"
                "<{prop}>"
                "{type_xml}"
                "<{dn}>{dn_text}</{dn}>"
                "{size_xml}"
                "{etag_xml}"
                "<{lm}>{lm_text}</{lm}>"
                "</{prop}>"
                "<{st}>HTTP/1.1 200 OK</{st}>"
                "</{ps}>"
                "</{resp}>".format(
                    resp=response,
                    href=href,
                    href_text=xml_escape(entry_path),
                    ps=propstat,
                    prop=prop,
                    type_xml=type_xml,
                    dn=displayname,
                    dn_text=xml_escape(name),
                    size_xml=size_xml,
                    etag_xml=etag_xml,
                    lm=getlastmodified,
                    lm_text=modified,
                    st=status,
                )
            )
        chunks.append(close_tag)
        body = "".join(chunks).encode("utf-8")
        self._send(207, body, {"Content-Type": "application/xml; charset=utf-8"})

    def _entries_for(self, path, depth):
        with STATE_LOCK:
            entries = []
            if path in DIRS:
                entries.append((path if path != "/" else "/", True, 0))
                if depth != "0":
                    for d in sorted(DIRS):
                        if d != path and parent_of(d) == path:
                            entries.append((d, True, 0))
                    for f in sorted(FILES):
                        if parent_of(f) == path:
                            entries.append((f, False, len(FILES[f])))
            elif path in FILES:
                entries.append((path, False, len(FILES[path])))
            return entries

    def do_PROPFIND(self):
        if self._maybe_fail():
            return
        if not self._authorized():
            self._send(401, b"unauthorized", {"WWW-Authenticate": 'Basic realm="dav"'})
            return
        path = normalize(urlparse(self.path).path)
        if path.startswith("/__"):
            self._handle_control(path)
            return
        depth = self.headers.get("Depth") or "1"
        entries = self._entries_for(path, depth)
        if not entries:
            self._send(404, b"not found")
            return
        self._multistatus(path, entries, depth)

    def do_MKCOL(self):
        if self._maybe_fail():
            return
        if not self._authorized():
            self._send(401, b"unauthorized", {"WWW-Authenticate": 'Basic realm="dav"'})
            return
        path = normalize(urlparse(self.path).path)
        with STATE_LOCK:
            if path in DIRS or path in FILES:
                self._send(405, b"exists")
                return
            if parent_of(path) not in DIRS:
                self._send(409, b"parent missing")
                return
            DIRS.add(path)
        self._send(201, b"")

    def do_PUT(self):
        if self._maybe_fail():
            return
        if not self._authorized():
            self._send(401, b"unauthorized", {"WWW-Authenticate": 'Basic realm="dav"'})
            return
        path = normalize(urlparse(self.path).path)
        body = self._read_body()
        with STATE_LOCK:
            if parent_of(path) not in DIRS:
                self._send(409, b"parent missing")
                return
            FILES[path] = body
        self._send(201, b"", {"ETag": '"%d"' % len(body)})

    def do_GET(self):
        if self._maybe_fail():
            return
        if not self._authorized():
            self._send(401, b"unauthorized", {"WWW-Authenticate": 'Basic realm="dav"'})
            return
        path = normalize(urlparse(self.path).path)
        if path.startswith("/__") and self._handle_control(path):
            return
        with STATE_LOCK:
            body = FILES.get(path)
        if body is None:
            self._send(404, b"not found")
            return
        self._send(200, body, {"Content-Type": "application/octet-stream"})

    def do_HEAD(self):
        if self._maybe_fail():
            return
        path = normalize(urlparse(self.path).path)
        with STATE_LOCK:
            body = FILES.get(path)
            exists = path in DIRS or body is not None
            size = len(body) if body is not None else 0
        if not exists:
            self._send(404, b"")
            return
        self.send_response(200)
        self.send_header("Content-Length", str(size))
        self.end_headers()

    def do_DELETE(self):
        if self._maybe_fail():
            return
        if not self._authorized():
            self._send(401, b"unauthorized", {"WWW-Authenticate": 'Basic realm="dav"'})
            return
        path = normalize(urlparse(self.path).path)
        with STATE_LOCK:
            if path in FILES:
                del FILES[path]
                self._send(204, b"")
                return
            if path in DIRS and path != "/":
                DIRS.discard(path)
                for key in [k for k in FILES if k.startswith(path + "/")]:
                    del FILES[key]
                for key in [k for k in DIRS if k.startswith(path + "/")]:
                    DIRS.discard(key)
                self._send(204, b"")
                return
        self._send(404, b"not found")

    def do_OPTIONS(self):
        self._send(
            200,
            b"",
            {
                "DAV": "1, 2",
                "Allow": "OPTIONS, PROPFIND, MKCOL, PUT, GET, HEAD, DELETE, POST",
            },
        )

    def do_POST(self):
        """只用于控制端点；WebDAV 本身不需要 POST。"""
        path = normalize(urlparse(self.path).path)
        if path.startswith("/__") and self._handle_control(path):
            return
        self._send(405, b"")


def main():
    parser = argparse.ArgumentParser(description="WebDAV test server for SyncEngine tests")
    parser.add_argument("--port", type=int, default=18080)
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--auth", default=None, help='user:pass，不给就不要求认证')
    args = parser.parse_args()

    server = ThreadingHTTPServer((args.host, args.port), Handler)
    server.auth = args.auth
    log("listening on http://%s:%d%s" % (args.host, args.port, " (auth)" if args.auth else ""))
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
