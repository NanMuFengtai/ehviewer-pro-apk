#!/usr/bin/env python3
"""哔咔（picacg）收藏接口探测。

背景：`users/favorites`（美式）实测 404，PicaComic 源码里写的是 `users/favourite`（英式）。
这个脚本用真账号把候选路径打一遍，打印状态码与响应片段，确认哪个是真的。

用法：
    python tools/picacg-favorites-probe.py            # 只探测 GET 路径
    python tools/picacg-favorites-probe.py --toggle    # 额外验证 comics/<id>/favourite 开关

凭据从 D:/dev/credentials/hentaiworld-accounts.txt 读（可用 HW_ACCOUNTS 覆盖路径）。
**不打印**密码与 token。
"""
import argparse
import hashlib
import hmac
import json
import os
import random
import string
import sys
import time

import requests

BASE = "https://picaapi.picacomic.com"
API_KEY = "C69BAF41DA5ABD1FFEDC6D2FEA56B"
# Kotlin 里是 "~d}\$Q7\$eIni=V)9\\RK/P.RM4;9[7|@/CA}b~OW!3?EV`:<>M7pddUBL5n|0/*Cn"
HMAC_KEY = r"~d}$Q7$eIni=V)9\RK/P.RM4;9[7|@/CA}b~OW!3?EV`:<>M7pddUBL5n|0/*Cn"
APP_VERSION = "2.2.1.3.3.4"
APP_BUILD_VERSION = "45"
APP_PLATFORM = "android"
APP_UUID = "defaultUuid"
CHANNEL = "3"
IMAGE_QUALITY = "original"
ACCOUNTS = os.environ.get("HW_ACCOUNTS", r"D:/dev/credentials/hentaiworld-accounts.txt")


def nonce() -> str:
    return "".join(random.choice(string.hexdigits.lower()) for _ in range(32))


def signature(path: str, t: str, n: str, method: str) -> str:
    msg = (path + t + n + method + API_KEY).lower().encode()
    return hmac.new(HMAC_KEY.encode(), msg, hashlib.sha256).hexdigest()


def headers(path: str, method: str, token: str = "") -> dict:
    t = str(int(time.time()))
    n = nonce()
    h = {
        "api-key": API_KEY,
        "accept": "application/vnd.picacomic.com.v1+json",
        "app-channel": CHANNEL,
        "time": t,
        "nonce": n,
        "app-version": APP_VERSION,
        "app-build-version": APP_BUILD_VERSION,
        "app-uuid": APP_UUID,
        "image-quality": IMAGE_QUALITY,
        "app-platform": APP_PLATFORM,
        "content-type": "application/json; charset=UTF-8",
        "user-agent": "okhttp/3.8.1",
        "version": "v1.4.1",
        "host": "picaapi.picacomic.com",
        "signature": signature(path, t, n, method),
    }
    if token:
        h["authorization"] = token
    return h


def creds():
    user = pwd = None
    section = None
    with open(ACCOUNTS, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line.startswith("["):
                section = line
                continue
            if section and "picacg" in section:
                if line.startswith("username"):
                    user = line.split("=", 1)[1].strip()
                elif line.startswith("password"):
                    pwd = line.split("=", 1)[1].strip()
    if not user or not pwd:
        sys.exit("账号文件里没找到 picacg 的 username/password")
    return user, pwd


def call(method: str, path: str, token: str = "", body=None):
    """发一次请求；连接被重置/超时最多重试 3 次（服务端偶发掐连接）。"""
    url = f"{BASE}/{path}"
    last = None
    for attempt in range(3):
        h = headers(path, method, token)
        try:
            if method == "POST":
                r = requests.post(url, headers=h, json=body if body is not None else {}, timeout=20)
            else:
                r = requests.get(url, headers=h, timeout=20)
            return r.status_code, r.text
        except requests.RequestException as e:
            last = e
            print(f"  [{method} {path}] 第 {attempt + 1} 次失败：{type(e).__name__}", flush=True)
            time.sleep(1.5)
    raise last


def snippet(text: str, n: int = 160) -> str:
    text = " ".join(text.split())
    return text if len(text) <= n else text[:n] + "…"




def run_chain(token: str):
    """真链路：列表 → 详情 → 章节表 → 某话页表 → 真下两张图看魔数。"""
    import tempfile

    status, text = call("GET", "comics?page=1&s=dd", token)
    docs = json.loads(text)["data"]["comics"]["docs"]
    print(f"\n[chain] 列表 200，本页 {len(docs)} 本，总 {json.loads(text)['data']['comics']['total']}")
    comic = docs[0]
    cid = comic["_id"]
    print(f"[chain] 挑中 {cid[:8]}… 标题长度 {len(comic.get('title') or '')} eps={comic.get('epsCount')}")

    status, text = call("GET", f"comics/{cid}", token)
    detail = json.loads(text)["data"]["comic"]
    print(f"[chain] 详情 {status}：isFavourite={detail.get('isFavourite')} pages={detail.get('pagesCount')}")

    status, text = call("GET", f"comics/{cid}/eps?page=1", token)
    eps = json.loads(text)["data"]["eps"]["docs"]
    print(f"[chain] 章节 {status}：{len(eps)} 话，第一话标题长度 {len(eps[0].get('title') or '')}")

    order = 1
    status, text = call("GET", f"comics/{cid}/order/{order}/pages?page=1", token)
    pages = json.loads(text)["data"]["pages"]["docs"]
    print(f"[chain] 页表 {status}：{len(pages)} 页")
    urls = []
    for doc in pages[:2]:
        media = doc.get("media") or {}
        server = (media.get("fileServer") or "").rstrip("/")
        path = media.get("path") or ""
        urls.append(f"{server}/static/{path}")
    tmp = tempfile.mkdtemp(prefix="hw-picacg-")
    for i, url in enumerate(urls):
        r = requests.get(url, timeout=30)
        head = r.content[:4]
        magic = "jpeg" if head[:2] == b"\xff\xd8" else ("png" if head[:4] == b"\x89PNG" else ("webp" if head[:4] == b"RIFF" else "unknown"))
        target = os.path.join(tmp, f"{i + 1}.bin")
        with open(target, "wb") as f:
            f.write(r.content)
        print(f"[chain] 下载第 {i + 1} 页 {r.status_code} {len(r.content)} 字节 magic={magic}")
    print(f"[chain] 落盘目录 {tmp}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--toggle", action="store_true", help="验证 comics/<id>/favourite 开关")
    ap.add_argument("--chain", action="store_true", help="跑真链路：列表→详情→章节→页表→下载两张")
    args = ap.parse_args()

    user, pwd = creds()
    status, text = call("POST", "auth/sign-in", body={"email": user, "password": pwd})
    print(f"auth/sign-in -> {status}")
    if status != 200:
        print("登录失败：", snippet(text))
        return 1
    token = json.loads(text)["data"]["token"]
    print(f"token 长度 {len(token)}")

    candidates = [
        "users/favourite?s=dd&page=1",
        "users/favourite?page=1&s=dd",
        "users/favourite?page=1",
        "users/favourite",
        "users/favorites?page=1&s=dd",
        "favourite?s=dd&page=1",
        "users/self/favourite?s=dd&page=1",
    ]
    ok = []
    for path in candidates:
        status, text = call("GET", path, token)
        body = snippet(text)
        print(f"GET  {path:<40} -> {status}  {body}")
        if status == 200:
            try:
                data = json.loads(text)
                if isinstance(data.get("data"), dict) and "comics" in data["data"]:
                    docs = data["data"]["comics"].get("docs")
                    if isinstance(docs, list):
                        ok.append((path, len(docs), data["data"]["comics"].get("pages")))
            except Exception:
                pass

    if ok:
        print("\n可用路径：")
        for path, count, pages in ok:
            print(f"  {path}  docs={count} pages={pages}")
    else:
        print("\n没有一条 200 且结构像 data.comics.docs")

    if args.chain:
        run_chain(token)

    if args.toggle:
        status, text = call("GET", "comics?page=1&s=dd", token)
        comic_id = json.loads(text)["data"]["comics"]["docs"][0]["_id"]
        print(f"\n挑一本做开关测试 id={comic_id[:8]}…")
        status, text = call("GET", f"comics/{comic_id}", token)
        before = json.loads(text)["data"]["comic"]["isFavourite"]
        print(f"  当前 isFavourite={before}")
        for path in (f"comics/{comic_id}/favourite", f"comics/{comic_id}/favorite"):
            status, text = call("POST", path, token)
            print(f"POST {path:<45} -> {status}  {snippet(text, 80)}")
            if status == 200:
                break
        status, text = call("GET", f"comics/{comic_id}", token)
        after = json.loads(text)["data"]["comic"]["isFavourite"]
        print(f"  切换后 isFavourite={after}")
        if after != before:
            # 还原：再切换一次
            call("POST", f"comics/{comic_id}/favourite", token)
            status, text = call("GET", f"comics/{comic_id}", token)
            print(f"  已还原 isFavourite={json.loads(text)['data']['comic']['isFavourite']}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
