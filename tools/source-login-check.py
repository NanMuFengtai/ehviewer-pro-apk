#!/usr/bin/env python3
"""真账号连通性检查：哔咔（picacg）与禁漫（jm）的登录接口。

为什么单独有这个脚本：单元测试用的是假 HTTP，验的是「我们发的请求长什么样」，
验不到「服务器同不同意」。这个脚本直接打真实接口，回答一个只有真账号才能回答
的问题：这套签名/加密对不对、账号能不能进去。

用法：
    python tools/source-login-check.py            # 两个站都查
    python tools/source-login-check.py picacg     # 只查哔咔
    python tools/source-login-check.py jm         # 只查禁漫

账号从仓库外的私有文件读（不进 Git）：
    D:/dev/credentials/hentaiworld-accounts.txt
    [picacg 哔咔] username / password
    [禁漫天堂]   username / password

退出码：0 全部通过；1 有站点失败。
"""

from __future__ import annotations

import base64
import hashlib
import hmac
import json
import ssl
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

CRED_FILE = "D:/dev/credentials/hentaiworld-accounts.txt"

# ---- 哔咔：常量与签名照抄 core/common/.../picacg/PicacgEndpoints.kt ----
PICA_BASE = "https://picaapi.picacomic.com"
PICA_API_KEY = "C69BAF41DA5ABD1FFEDC6D2FEA56B"
PICA_HMAC_KEY = r"~d}$Q7$eIni=V)9\RK/P.RM4;9[7|@/CA}b~OW!3?EV`:<>M7pddUBL5n|0/*Cn"

# ---- 禁漫：常量照抄 app/.../jm/JmApi.kt ----
JM_SECRET = "185Hcomic3PAPP7R"
JM_APP_VERSION = "2.1.13"
JM_HOSTS = ["www.cdnhjk.net", "www.cdngwc.cc", "www.cdngwc.net", "www.cdngwc.club"]
JM_UA = (
    "Mozilla/5.0 (Linux; Android 9; V1938CT Build/PQ3A.190705.11211812; wv) "
    "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/91.0.4472.114 Safari/537.36"
)

CTX = ssl.create_default_context()
CTX.check_hostname = False
CTX.verify_mode = ssl.CERT_NONE


def load_accounts() -> dict[str, dict[str, str]]:
    out: dict[str, dict[str, str]] = {}
    section = None
    with open(CRED_FILE, encoding="utf-8") as fh:
        for line in fh:
            s = line.strip()
            if s.startswith("["):
                section = s
                out.setdefault(section, {})
            elif "=" in s and not s.startswith("#") and section:
                k, v = s.split("=", 1)
                out[section][k.strip()] = v.strip()
    return out


def md5_hex(text: str) -> str:
    return hashlib.md5(text.encode()).hexdigest()


def http(url: str, headers: dict[str, str], data: bytes | None = None, method: str = "GET"):
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        resp = urllib.request.urlopen(req, timeout=30, context=CTX)
        return resp.status, resp.read().decode("utf-8", "replace"), resp
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode("utf-8", "replace"), e


# ---------------------------- 哔咔 ----------------------------


def pica_headers(path: str, method: str = "GET", token: str | None = None) -> dict[str, str]:
    t = str(int(time.time()))
    nonce = uuid.uuid4().hex
    msg = (path + t + nonce + method + PICA_API_KEY).lower()
    sig = hmac.new(PICA_HMAC_KEY.encode(), msg.encode(), hashlib.sha256).hexdigest()
    h = {
        "api-key": PICA_API_KEY,
        "accept": "application/vnd.picacomic.com.v1+json",
        "app-channel": "3",
        "time": t,
        "nonce": nonce,
        "app-version": "2.2.1.3.3.4",
        "app-build-version": "45",
        "app-uuid": "defaultUuid",
        "image-quality": "original",
        "app-platform": "android",
        "content-type": "application/json; charset=UTF-8",
        "user-agent": "okhttp/3.8.1",
        "version": "v1.4.1",
        "host": "picaapi.picacomic.com",
        "signature": sig,
    }
    if token:
        h["authorization"] = token
    return h


def check_picacg(acc: dict[str, str]) -> bool:
    print("== 哔咔 picacg")
    path = "auth/sign-in"
    body = json.dumps({"email": acc.get("username", ""), "password": acc.get("password", "")}).encode()
    st, raw, _ = http(PICA_BASE + "/" + path, pica_headers(path, "POST"), body, "POST")
    try:
        j = json.loads(raw)
    except json.JSONDecodeError:
        print(f"   登录失败 HTTP {st}（返回不是 JSON）")
        print("   " + raw[:200])
        return False
    token = (j.get("data") or {}).get("token")
    if st != 200 or not token:
        print(f"   登录失败 HTTP {st} {j.get('error', '')} {j.get('message', '')}")
        return False
    print(f"   登录 OK，token 长度 {len(token)}")

    ok = True
    # 个人资料
    st, raw, _ = http(PICA_BASE + "/users/profile", pica_headers("users/profile", "GET", token))
    try:
        u = (json.loads(raw).get("data") or {}).get("user") or {}
        print(f"   资料 HTTP {st}  名字={u.get('name')}  等级={u.get('level')}  收藏夹={u.get('favorites')}")
    except json.JSONDecodeError:
        ok = False
        print(f"   资料 HTTP {st} 解析失败")

    # 列表：真接口是 data.comics = {docs, limit, page, pages, total}
    p = "comics?page=1&s=dd"
    st, raw, _ = http(PICA_BASE + "/" + p, pica_headers(p, "GET", token))
    try:
        page = (json.loads(raw).get("data") or {}).get("comics") or {}
        docs = page.get("docs") or []
        print(f"   列表 HTTP {st}  本页 {len(docs)} 本  总数 {page.get('total')}")
        if docs:
            print(f"     首本：{docs[0].get('title')}（{docs[0].get('pagesCount')} 页）")
    except (json.JSONDecodeError, AttributeError):
        ok = False
        print(f"   列表 HTTP {st} 解析失败")

    # 网络收藏
    p = "users/favorites?page=1&s=dd"
    st, raw, _ = http(PICA_BASE + "/" + p, pica_headers(p, "GET", token))
    try:
        page = (json.loads(raw).get("data") or {}).get("comics") or {}
        docs = page.get("docs") or []
        print(f"   收藏 HTTP {st}  本页 {len(docs)} 本  总数 {page.get('total')}")
    except (json.JSONDecodeError, AttributeError):
        print(f"   收藏 HTTP {st} 解析失败（有些账号没有收藏夹权限）")
    return ok


# ---------------------------- 禁漫 ----------------------------


def jm_decrypt(payload: str, ts: int) -> str:
    from Crypto.Cipher import AES  # pycryptodome

    key = md5_hex(f"{ts}{JM_SECRET}").encode()
    plain = AES.new(key, AES.MODE_ECB).decrypt(base64.b64decode(payload))
    pad = plain[-1]
    return plain[:-pad].decode("utf-8", "replace")


def check_jm(acc: dict[str, str]) -> bool:
    print("== 禁漫 jm")
    ts = int(time.time())
    token = md5_hex(f"{ts}{JM_SECRET}")
    headers = {
        "User-Agent": JM_UA,
        "token": token,
        "tokenparam": f"{ts},{JM_APP_VERSION}",
        "Accept": "application/json",
        "Content-Type": "application/x-www-form-urlencoded",
    }
    body = urllib.parse.urlencode(
        {"username": acc.get("username", ""), "password": acc.get("password", "")}
    ).encode()
    for host in JM_HOSTS:
        st, raw, resp = http(f"https://{host}/login", headers, body, "POST")
        try:
            env = json.loads(raw)
        except json.JSONDecodeError:
            print(f"   {host} HTTP {st} 返回不是 JSON")
            continue
        data = env.get("data")
        if not isinstance(data, str) or not data:
            print(f"   {host} HTTP {st} {env.get('errorMsg') or env.get('message') or ''}")
            continue
        try:
            obj = json.loads(jm_decrypt(data, ts))
        except Exception as e:  # noqa: BLE001
            print(f"   {host} 解密失败 {type(e).__name__}: {e}")
            continue
        cookies = [c.split(";")[0].strip() for c in (resp.headers.get_all("Set-Cookie") or [])]
        print(f"   登录 OK（{host}）")
        print(f"   账号={obj.get('username')}  等级={obj.get('level_name')}  收藏={obj.get('album_favorites')}/{obj.get('album_favorites_max')}")
        print(f"   Set-Cookie {len(cookies)} 条，AVS={'有' if obj.get('s') else '无'}")
        return True
    print("   登录失败：所有域名都拒了")
    return False


def main() -> int:
    accounts = load_accounts()
    which = sys.argv[1:] or ["picacg", "jm"]
    results = {}
    for name in which:
        if name == "picacg":
            acc = accounts.get("[picacg 哔咔]", {})
            results[name] = check_picacg(acc) if acc else False
        elif name == "jm":
            acc = accounts.get("[禁漫天堂]", {})
            results[name] = check_jm(acc) if acc else False
        else:
            print(f"未知站点：{name}")
            results[name] = False
        print()
    print("汇总：" + "  ".join(f"{k}={'OK' if v else 'FAIL'}" for k, v in results.items()))
    return 0 if all(results.values()) else 1


if __name__ == "__main__":
    raise SystemExit(main())
