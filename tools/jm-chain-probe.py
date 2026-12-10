#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""禁漫（18comic / jm）真链路探测：登录 → 列表 → 详情 → 去乱序阅读 → 收藏。

和 tools/jm_probe.py 共用同一套解密/头部规则（SECRET/VERSION 与 App 的 JmApi 一致）。
凭据从 D:/dev/credentials/hentaiworld-accounts.txt 读（HW_ACCOUNTS 可覆盖），
**不打印**密码与 cookie。

用法：
    python tools/jm-chain-probe.py            # 完整链路
    python tools/jm-chain-probe.py --no-fav   # 不碰收藏（只读）
"""
import argparse
import base64
import hashlib
import http.cookiejar
import io
import json
import os
import sys
import time
import urllib.parse
import urllib.request

from Crypto.Cipher import AES
from PIL import Image

SECRET = "185Hcomic3PAPP7R"
VERSION = "2.1.13"
HOSTS = ["www.cdnhjk.net", "www.cdngwc.cc", "www.cdngwc.net", "www.cdngwc.club"]
IMG_HOSTS = [
    "cdn-msp3.18comic.vip",
    "cdn-msp2.18comic.vip",
    "cdn-msp.18comic.vip",
    "cdn-msp.jmapiproxy1.cc",
    "cdn-msp2.jmapiproxy2.cc",
    "cdn-msp3.jmapinodeudzn.net",
]
UA = (
    "Mozilla/5.0 (Linux; Android 9; V1938CT Build/PQ3A.190705.11211812; wv) "
    "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/91.0.4472.114 Safari/537.36"
)
PROXY = os.environ.get("JM_PROXY")  # 默认直连；需要代理时传 127.0.0.1:7890
ACCOUNTS = os.environ.get("HW_ACCOUNTS", r"D:/dev/credentials/hentaiworld-accounts.txt")

jar = http.cookiejar.CookieJar()
handlers = [urllib.request.HTTPCookieProcessor(jar)]
if PROXY:
    handlers.append(urllib.request.ProxyHandler({"http": f"http://{PROXY}", "https": f"http://{PROXY}"}))
opener = urllib.request.build_opener(*handlers)


def md5(text):
    return hashlib.md5(text.encode()).hexdigest()


def decrypt(data, ts):
    key = md5(f"{ts}{SECRET}").encode()
    cipher = AES.new(key, AES.MODE_ECB)
    plain = cipher.decrypt(base64.b64decode(data))
    pad = plain[-1] if isinstance(plain[-1], int) else ord(plain[-1])
    return plain[: len(plain) - min(pad, 32)].decode("utf-8", "ignore")


def headers(ts):
    return {
        "User-Agent": UA,
        "token": md5(f"{ts}{SECRET}"),
        "tokenparam": f"{ts},{VERSION}",
        "Accept": "application/json",
    }


def request(path, params=None, form=None, raw=False):
    query = ("?" + urllib.parse.urlencode(params)) if params else ""
    last = None
    for host in HOSTS:
        ts = int(time.time())
        url = f"https://{host}{path}{query}"
        try:
            data = urllib.parse.urlencode(form).encode() if form else None
            req = urllib.request.Request(url, headers=headers(ts), data=data)
            body = opener.open(req, timeout=25).read()
            if raw:
                return body
            env = json.loads(body.decode("utf-8", "ignore"))
            return json.loads(decrypt(env["data"], ts))
        except Exception as exc:  # noqa: BLE001
            last = exc
            print(f"  ! {host}{path}: {type(exc).__name__}: {exc}", file=sys.stderr)
    raise last


def creds():
    user = pwd = None
    section = None
    with open(ACCOUNTS, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line.startswith("["):
                section = line
                continue
            if section and "禁漫" in section or (section and "JM" in section):
                if line.startswith("username"):
                    user = line.split("=", 1)[1].strip()
                elif line.startswith("password"):
                    pwd = line.split("=", 1)[1].strip()
    if not user or not pwd:
        sys.exit("账号文件里没找到禁漫的 username/password")
    return user, pwd


def scramble_num(chapter_id: int, file_name: str, scramble_id: int) -> int:
    """和 App 的 JmApi.scrambleNum 同一套规则（含两个坑：ASCII 取值、章节 id 而非专辑 id）。"""
    if chapter_id < scramble_id:
        return 0
    if chapter_id < 268850:
        return 10
    x = 10 if chapter_id < 421926 else 8
    h = md5(f"{chapter_id}{file_name.rsplit('.', 1)[0]}")
    return (ord(h[-1]) % x) * 2 + 2


def descramble(img: Image.Image, num: int) -> Image.Image:
    """和 App 的 JmImages.descramble 逐行对齐：段是倒序拼回去的，余数段并进第一段。"""
    w, h = img.size
    if num <= 1:
        return img
    out = Image.new(img.mode, (w, h))
    over = h % num
    move = h // num
    for i in range(num):
        src_y = h - move * (i + 1) - over
        dst_y = move * i + (0 if i == 0 else over)
        slice_h = move + over if i == 0 else move
        if src_y < 0 or src_y + slice_h > h or dst_y + slice_h > h:
            continue
        out.paste(img.crop((0, src_y, w, src_y + slice_h)), (0, dst_y))
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--no-fav", action="store_true", help="不碰收藏（只读链路）")
    ap.add_argument("--album", type=int, default=0, help="指定专辑 id；默认取列表第一本")
    args = ap.parse_args()

    user, pwd = creds()
    print("== 登录")
    info = request("/login", form={"username": user, "password": pwd})
    print(f"  uid={info.get('uid')} level={info.get('level')} level_name={info.get('level_name')}")
    print(f"  cookie 条数={len(jar)}")

    print("== 列表")
    listing = request("/categories/filter", {"page": "1", "c": "", "order": "", "o": "mr"})
    # 列表在 `content` 里（`list` 是另一套网页接口的键，App 的 Page 模型也用 content）
    items = listing.get("content") or []
    print(f"  total={listing.get('total')} 本页={len(items)}")
    if not items:
        sys.exit("列表为空：检查分类参数或站点是否换了接口")
    album_id = args.album or int(items[0]["id"])

    print("== 详情")
    album = request("/album", {"id": str(album_id)})
    series = album.get("series") or []
    print(f"  id={album.get('id')} name_len={len(album.get('name') or '')} series={len(series)}")
    chapter_id = int(series[0]["id"]) if series else album_id

    print("== 章节")
    chapter = request("/chapter", {"id": str(chapter_id)})
    images = chapter.get("images") or []
    print(f"  chapter={chapter_id} images={len(images)} first_len={len(images[0]) if images else 0}")

    if images:
        first = images[0]
        scramble_html = request("/chapter_view_template", {"id": str(chapter_id)}, raw=True)
        import re

        m = re.search(rb"var scramble_id = (\d+);", scramble_html)
        scramble_id = int(m.group(1)) if m else 0
        segments = scramble_num(chapter_id, first, scramble_id)
        print(f"== 去乱序 scramble_id={scramble_id} segments={segments}")

        url_host = IMG_HOSTS[0]
        url = f"https://{url_host}/media/photos/{chapter_id}/{first}"
        req = urllib.request.Request(url, headers={"User-Agent": UA, "Referer": "https://18comic.vip/"})
        data = opener.open(req, timeout=60).read()
        print(f"  图片 {len(data)} 字节")
        img = Image.open(io.BytesIO(data)).convert("RGB")
        print(f"  尺寸 {img.size[0]}x{img.size[1]}")
        if segments > 0:
            fixed = descramble(img, segments)
            out = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "out", f"jm-descramble-{chapter_id}.png")
            os.makedirs(os.path.dirname(out), exist_ok=True)
            fixed.save(out)
            print(f"  已去乱序并落盘 {out}")
        else:
            print("  这本没打乱（chapter_id < scramble_id）")

    if not args.no_fav:
        print("== 收藏（切换后还原）")
        before = request("/favorite", {"page": "1", "folder_id": "0", "o": "mr"})
        print(f"  收藏 total={before.get('total')}")
        toggled = request("/favorite", {"aid": str(album_id)}, form={"aid": str(album_id)})
        print(f"  POST /favorite -> type={toggled.get('type')}")
        back = request("/favorite", {"aid": str(album_id)}, form={"aid": str(album_id)})
        print(f"  还原 -> type={back.get('type')}")
        after = request("/favorite", {"page": "1", "folder_id": "0", "o": "mr"})
        print(f"  还原后 total={after.get('total')}")

    return 0


if __name__ == "__main__":
    sys.exit(main())
