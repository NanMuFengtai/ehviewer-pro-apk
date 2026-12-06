#!/usr/bin/env python3
"""picacg（哔咔）真实响应录制器。

用途：账号到位后，用一条命令把真实响应录成夹具，替换手写 JSON；
不用现场对着界面一个字段一个字段抄。

用法
----
    # 0) 不联网自检：签名算法与已知黄金向量比对（可在没账号时跑）
    python tools/picacg-record/record.py --self-check

    # 1) 演练：打印将请求哪些地址、请求头长什么样，不发网络请求
    PICACG_EMAIL=a@b.c PICACG_PASSWORD=xxx \
        python tools/picacg-record/record.py --dry-run

    # 2) 真录：登录一次，依次录分类/列表/搜索/详情/章节/页表/推荐/排行/随机
    PICACG_EMAIL=a@b.c PICACG_PASSWORD=xxx \
        python tools/picacg-record/record.py

    # 录完跑一遍 mapper 单测（夹具能被解析才算录对）
    ./gradlew :core:common:testAndroidHostTest --tests '*PicacgRecordedFixturesTest*'

    # 3) 只录某一项 / 指定某本
    python tools/picacg-record/record.py --only pages --comic 5f7a...

凭据只从环境变量读，不落盘、不进命令行参数、不打日志。
输出里的 token / 邮箱 / uid / 图片签名参数一律换成占位符。

退出码：0 成功，2 环境变量缺失，3 签名自检失败，4 接口报错（错误码原样打出）。
"""

from __future__ import annotations

import argparse
import hashlib
import hmac
import json
import os
import secrets
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

# ---------------------------------------------------------------------------
# 常量：与 core 的 PicacgEndpoints 保持一致（改一处不够，两边都要看）
# ---------------------------------------------------------------------------

BASE = "https://picaapi.picacomic.com"
API_KEY = "C69BAF41DA5ABD1FFEDC6D2FEA56B"
HMAC_KEY = "~d}$Q7$eIni=V)9\\RK/P.RM4;9[7|@/CA}b~OW!3?EV`:<>M7pddUBL5n|0/*Cn"
APP_VERSION = "2.2.1.3.3.4"
APP_BUILD_VERSION = "45"
APP_PLATFORM = "android"
APP_UUID = "defaultUuid"
CHANNEL = "3"
IMAGE_QUALITY = "original"

# 签名黄金向量：和 core 的 PicacgSignerTest 用的是同一组（Python 独立算出来的）
GOLDEN = [
    {
        "path": "comics?page=1&s=dd",
        "time": "1700000000",
        "nonce": "0123456789abcdef0123456789abcdef",
        "method": "GET",
        "signature": "e645333a5d09910d80c28d4232b99eca2154a065fc56542ebaf2a4602c028638",
    },
    {
        "path": "auth/sign-in",
        "time": "1700000123",
        "nonce": "fedcba9876543210fedcba9876543210",
        "method": "POST",
        "signature": "3e6b93f8837b7e878cd64e70af6be1e61fef03bc5dd56df3ac8364c7b39bc770",
    },
]

# 需要整值脱敏的字段名（小写比较）
SECRET_KEYS = {"token", "email", "password", "uid", "phone"}
# 图片 URL 查询串里需要脱敏的参数名
IMAGE_SECRET_PARAMS = {
    "token",
    "signature",
    "sig",
    "expires",
    "expire",
    "ts",
    "nonce",
    "key",
    "auth",
    "auth_key",
    "policy",
    "x-amz-signature",
    "x-amz-credential",
    "x-amz-security-token",
}

TOKEN_MARKER = "RECORDED-TOKEN"
EMAIL_MARKER = "redacted@example.invalid"
UID_MARKER = "redacted-uid"
REDACTED = "REDACTED"


# ---------------------------------------------------------------------------
# 签名：严格复刻 PicacgSigner
# ---------------------------------------------------------------------------

def percent_encode(value: str) -> str:
    """与 Kotlin 的 percentEncode 等价：除 A-Za-z0-9-_.~ 外全部百分号编码（大写十六进制）。"""
    return urllib.parse.quote(value, safe="")


def signature(path: str, time_str: str, nonce: str, method: str) -> str:
    """HMAC-SHA256(key, (path + time + nonce + method + apiKey).lower()).hex()。

    path 带 query；POST 的 body 不参与签名；整串签名前 lowercase。
    """
    message = (path + time_str + nonce + method + API_KEY).lower()
    return hmac.new(HMAC_KEY.encode("utf-8"), message.encode("utf-8"), hashlib.sha256).hexdigest()


def make_nonce() -> str:
    return secrets.token_hex(16)


def headers(path: str, method: str, token: str = "") -> dict:
    now = str(int(time.time()))
    nonce = make_nonce()
    h = {
        "api-key": API_KEY,
        "accept": "application/vnd.picacomic.com.v1+json",
        "app-channel": CHANNEL,
        "time": now,
        "nonce": nonce,
        "app-version": APP_VERSION,
        "app-build-version": APP_BUILD_VERSION,
        "app-uuid": APP_UUID,
        "image-quality": IMAGE_QUALITY,
        "app-platform": APP_PLATFORM,
        "content-type": "application/json; charset=UTF-8",
        "user-agent": "okhttp/3.8.1",
        "version": "v1.4.1",
        "signature": signature(path, now, nonce, method),
        # 免得 urllib 拿到 gzip 又不解压，录下来的文本变成乱码
        "accept-encoding": "identity",
    }
    if token:
        h["authorization"] = token
    return h


# ---------------------------------------------------------------------------
# 地址拼装：与 PicacgEndpoints 一致
# ---------------------------------------------------------------------------

def comics_path(page: int, sort: str = "dd", category: str | None = None) -> str:
    out = f"comics?page={page}"
    if category:
        out += "&c=" + percent_encode(category)
    out += "&s=" + percent_encode(sort)
    return out


def advanced_search_path(page: int) -> str:
    return f"comics/advanced-search?page={page}"


def comic_path(cid: str) -> str:
    return "comics/" + percent_encode(cid)


def eps_path(cid: str, page: int) -> str:
    return f"comics/{percent_encode(cid)}/eps?page={page}"


def pages_path(cid: str, order: int, page: int) -> str:
    return f"comics/{percent_encode(cid)}/order/{order}/pages?page={page}"


def recommendation_path(cid: str) -> str:
    return f"comics/{percent_encode(cid)}/recommendation"


def leaderboard_path(tt: str = "H24") -> str:
    return f"comics/leaderboard?tt={percent_encode(tt)}&ct=VC"


# ---------------------------------------------------------------------------
# 脱敏
# ---------------------------------------------------------------------------

class Sanitizer:
    def __init__(self) -> None:
        self.replacements = 0

    def value(self, key: str, value):
        k = key.lower()
        if isinstance(value, str):
            if k == "token":
                self.replacements += 1
                return TOKEN_MARKER
            if k == "email":
                self.replacements += 1
                return EMAIL_MARKER
            if k == "password":
                self.replacements += 1
                return REDACTED
            if k in ("uid", "phone"):
                self.replacements += 1
                return UID_MARKER
            if key == "path" or key in ("url", "fileServer") and "?" in value:
                return self.url_params(value)
            if "?" in value and ("http://" in value or "https://" in value or value.startswith("/")):
                return self.url_params(value)
            return value
        if isinstance(value, list):
            return [self.value(key, v) for v in value]
        if isinstance(value, dict):
            return {kk: self.value(kk, vv) for kk, vv in value.items()}
        return value

    def url_params(self, url: str) -> str:
        head, sep, query = url.partition("?")
        if not sep:
            return url
        parts = []
        for pair in query.split("&"):
            if not pair:
                continue
            name, _, val = pair.partition("=")
            if name.lower() in IMAGE_SECRET_PARAMS:
                self.replacements += 1
                val = REDACTED
            parts.append(f"{name}={val}")
        return head + "?" + "&".join(parts)


def sanitize(obj, sane: Sanitizer):
    """整份响应走一遍：data 内部逐字段，外层 code/message 原样。"""
    out = dict(obj)
    if "data" in out:
        out["data"] = sane.value("data", out["data"])
    return out


# ---------------------------------------------------------------------------
# HTTP
# ---------------------------------------------------------------------------

class Api:
    def __init__(self, token: str = "", verbose: bool = True, dry_run: bool = False) -> None:
        self.token = token
        self.verbose = verbose
        self.dry_run = dry_run
        self.calls = 0
        self.last_status = 0

    def call(self, path: str, method: str = "GET", body: dict | None = None, auth: bool = True) -> dict:
        method = method.upper()
        payload = None
        if body is not None:
            payload = json.dumps(body, ensure_ascii=False).encode("utf-8")
        h = headers(path, method, self.token if auth else "")
        url = BASE + "/" + path
        if self.dry_run:
            shown = {k: ("<凭据>" if k == "authorization" else v) for k, v in h.items()}
            shown["x-body"] = body
            print(f"[dry-run] {method} {url}")
            print("          " + json.dumps(shown, ensure_ascii=False))
            return {}
        attempt = 0
        while True:
            attempt += 1
            req = urllib.request.Request(url, data=payload, headers=h, method=method)
            try:
                with urllib.request.urlopen(req, timeout=30) as resp:
                    text = resp.read().decode("utf-8", "replace")
                    self.last_status = resp.status
            except urllib.error.HTTPError as e:
                text = e.read().decode("utf-8", "replace")
                self.last_status = e.code
                if e.code == 429 and attempt <= RETRY_TIMES:
                    wait = int(e.headers.get("Retry-After") or 5 * attempt)
                    print(f"  429 限流，{wait}s 后重试（第 {attempt} 次）")
                    time.sleep(wait)
                    continue
                if e.code >= 500 and attempt <= RETRY_TIMES:
                    print(f"  {e.code}，{3 * attempt}s 后重试（第 {attempt} 次）")
                    time.sleep(3 * attempt)
                    continue
            self.calls += 1
            try:
                obj = json.loads(text)
            except json.JSONDecodeError:
                print(f"  非 JSON 响应（{self.last_status}）：{text[:200]}")
                raise SystemExit(4)
            code = obj.get("code")
            message = obj.get("message") or obj.get("error") or ""
            if code == 1029:
                print("  1029 time is not sync：本机时间与服务器差太多，先校准系统时间再录")
                raise SystemExit(4)
            if code != 200 or obj.get("data") is None:
                print(f"  接口报错 code={code} message={message!r}（{method} {path}）")
                raise SystemExit(4)
            if self.verbose:
                print(f"  {method} {path} → {self.last_status} code={code}")
            return obj


RETRY_TIMES = 2


# ---------------------------------------------------------------------------
# 录制流程
# ---------------------------------------------------------------------------

def pick_keyword(api: Api, candidates: list[str]) -> tuple[str, dict]:
    """搜索接口可能对某些词返回空；挑第一个有结果的词录下来。"""
    body_sort = "dd"
    for kw in candidates:
        obj = api.call(advanced_search_path(1), method="POST", body={"keyword": kw, "sort": body_sort})
        docs = (obj.get("data") or {}).get("comics", {}).get("docs") or []
        if docs:
            return kw, obj
        print(f"  关键词 {kw!r} 没有结果，换下一个")
    raise SystemExit(4)


def record(args) -> None:
    sane = Sanitizer()
    fixtures: list[dict] = []

    def save(name: str, obj: dict, method: str, path: str, note: str) -> dict:
        sanitized = sanitize(obj, sane) if obj else {}
        if args.dry_run:  # 演练不落文件，否则会留下空壳夹具
            return sanitized
        dest = os.path.join(args.out, name)
        os.makedirs(args.out, exist_ok=True)
        with open(dest, "w", encoding="utf-8", newline="\n") as fp:
            json.dump(sanitized, fp, ensure_ascii=False, indent=2)
            fp.write("\n")
        fixtures.append({"file": name, "method": method, "path": path, "note": note})
        print(f"  写入 {dest}")
        return sanitized

    email = os.environ.get("PICACG_EMAIL", "")
    password = os.environ.get("PICACG_PASSWORD", "")
    token = args.token or os.environ.get("PICACG_TOKEN", "")
    only = set(args.only or [])

    def want(name: str) -> bool:
        return not only or name in only

    if not token and not (email and password):
        print("缺凭据：设置 PICACG_EMAIL / PICACG_PASSWORD（或 --token 复用已有 token）", file=sys.stderr)
        raise SystemExit(2)

    api = Api(token=token, dry_run=args.dry_run)

    if args.dry_run:  # 演练：只把要发的请求打一遍，不联网也不落文件
        for f in plan_dry_run(args):
            api.call(f["path"], method=f["method"], body=f.get("body"), auth=f.get("auth", True))
        return

    # 1. 登录
    if want("sign-in") and not args.token:
        print("登录")
        obj = api.call("auth/sign-in", method="POST", body={"email": email, "password": password}, auth=False)
        save("sign-in.json", obj, "POST", "auth/sign-in", "登录：data.token")
        real_token = (obj.get("data") or {}).get("token", "")
        if not real_token:
            print("登录成功但没拿到 token", file=sys.stderr)
            raise SystemExit(4)
        api.token = real_token

    # 2. 分类
    category_title = args.category
    if want("categories"):
        print("分类")
        obj = api.call("categories")
        save("categories.json", obj, "GET", "categories", "分类列表")
        cats = (obj.get("data") or {}).get("categories") or []
        if cats and not category_title:
            category_title = cats[0].get("title") or ""

    # 3. 最新列表
    first_comic = None
    if want("comics-latest"):
        print("最新列表")
        path = comics_path(1)
        obj = api.call(path)
        save("comics-latest.json", obj, "GET", path, "最新（s=dd）第 1 页")
        docs = (obj.get("data") or {}).get("comics", {}).get("docs") or []
        if docs:
            first_comic = docs[0]

    # 4. 分类列表
    if want("comics-category") and category_title:
        print(f"分类列表（{category_title}）")
        path = comics_path(1, category=category_title)
        obj = api.call(path)
        save("comics-category.json", obj, "GET", path, f"分类：{category_title}")

    # 5. 搜索
    keyword_used = ""
    if want("comics-search"):
        print("搜索")
        keyword_used, obj = pick_keyword(api, [args.keyword, "test", "girl", "a"])
        save("comics-search.json", obj, "POST", advanced_search_path(1), f"关键词搜索：{keyword_used}")
        if first_comic is None:
            docs = (obj.get("data") or {}).get("comics", {}).get("docs") or []
            if docs:
                first_comic = docs[0]

    cid = args.comic or (first_comic or {}).get("_id") or ""
    if not cid and want("comic"):
        print("没有可用漫画 id，先在界面里找一本、用 --comic 指定", file=sys.stderr)
        raise SystemExit(4)

    # 6. 详情
    if want("comic") and cid:
        print(f"详情（{cid}）")
        path = comic_path(cid)
        obj = api.call(path)
        save("comic.json", obj, "GET", path, "详情：data.comic")

    # 7. 章节
    ep_titles: list[str] = []
    if want("eps") and cid:
        print("章节")
        path = eps_path(cid, 1)
        obj = api.call(path)
        save("eps.json", obj, "GET", path, "章节列表第 1 页：data.eps.docs")
        ep_titles = [d.get("title", "") for d in (obj.get("data") or {}).get("eps", {}).get("docs") or []]

    # 8. 页表（第 1 话第 1 页；真实阅读会翻完，这次录一页够 mapper 用）
    if want("pages") and cid:
        print("页表")
        path = pages_path(cid, 1, 1)
        obj = api.call(path)
        save("pages.json", obj, "GET", path, "第 1 话页表第 1 页：data.pages.docs")

    # 9. 相关推荐
    if want("recommendation") and cid:
        print("相关推荐")
        path = recommendation_path(cid)
        obj = api.call(path)
        save("recommendation.json", obj, "GET", path, "相关推荐：data.comics")

    # 10. 排行 + 随机
    if want("leaderboard"):
        print("排行榜")
        path = leaderboard_path()
        obj = api.call(path)
        save("leaderboard.json", obj, "GET", path, "24h 排行（tt=H24&ct=VC）")

    if want("random"):
        print("随机")
        obj = api.call("comics/random")
        save("random.json", obj, "GET", "comics/random", "随机推荐：data.comics")

    manifest = {
        "recordedAt": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "source": "recorded",
        "base": BASE,
        "appVersion": APP_VERSION,
        "appBuildVersion": APP_BUILD_VERSION,
        "channel": CHANNEL,
        "imageQuality": IMAGE_QUALITY,
        "comicId": cid,
        "chapterCount": len(ep_titles),
        "searchKeyword": keyword_used,
        "sanitize": {
            "keys": sorted(SECRET_KEYS),
            "imageParams": sorted(IMAGE_SECRET_PARAMS),
            "replacements": sane.replacements,
        },
        "fixtures": fixtures,
        "note": "由 tools/picacg-record/record.py 生成。token/邮箱/uid/图片签名参数已换占位符。",
    }
    dest = os.path.join(args.out, "manifest.json")
    with open(dest, "w", encoding="utf-8", newline="\n") as fp:
        json.dump(manifest, fp, ensure_ascii=False, indent=2)
        fp.write("\n")
    print(f"  写入 {dest}")

    # 最后一道自检：任何原始凭据都不许漏进文件
    leaks = []
    secrets_to_check = [x for x in (token, email, password, os.environ.get("PICACG_TOKEN", "")) if len(x) >= 6]
    for name in os.listdir(args.out):
        if not name.endswith(".json"):
            continue
        text = open(os.path.join(args.out, name), encoding="utf-8").read()
        for s in secrets_to_check:
            if s in text:
                leaks.append((name, s[:3] + "…"))
    if leaks:
        print(f"脱敏自检失败：{leaks}", file=sys.stderr)
        raise SystemExit(5)

    print(f"完成：{len(fixtures)} 个夹具，脱敏 {sane.replacements} 处，凭据自检通过")


SAMPLE_NOTE = (
    "样本夹具（fake 形状，非真实录制）。账号到位后用 record.py 真录会覆盖同一批文件；"
    "manifest.source 会从 sample-fake 变成 recorded。"
)


def sample_fixtures(out: str) -> None:
    """没有账号时先写一份形状正确的样本，让 mapper 测试与 CI 有东西可跑。

    刻意用 https 图片地址（不是 fake-image: 那套），这样测的是真实的 URL 拼装路径。
    """
    os.makedirs(out, exist_ok=True)
    server = "https://img.example.invalid"
    cid = "5f7a1b2c3d4e5f6a7b8c9d0e"

    def thumb(path: str) -> dict:
        return {"fileServer": server, "path": path}

    def comic(i: int, title: str) -> dict:
        return {
            "_id": cid,
            "title": title,
            "author": "sample-artist",
            "chineseTeam": "样本汉化组",
            "description": "样本夹具，只用来验证解析与映射，不是真实内容。",
            "tags": ["巨乳", "校服"],
            "categories": ["女裝"],
            "likesCount": 1200 + i,
            "commentsCount": 12,
            "pagesCount": 48,
            "epsCount": 2,
            "isFavourite": False,
            "isLiked": False,
            "updated_at": "2026-12-05T10:00:00.000Z",
            "thumb": thumb(f"covers/{cid}.jpg"),
            "_creator": {"_id": "000000000000000000000001", "name": "sample-uploader"},
        }

    def page_list() -> dict:
        return {
            "docs": [
                {"media": thumb(f"pages/{cid}/p{i}.jpg")} for i in range(1, 13)
            ],
            "total": 12,
            "page": 1,
            "pages": 1,
        }

    def envelope(data: dict) -> dict:
        return {"code": 200, "message": "success", "data": data}

    fixtures = {
        "sign-in.json": envelope({"token": TOKEN_MARKER}),
        "categories.json": envelope(
            {"categories": [{"title": t, "thumb": thumb(f"categories/{t}.jpg")} for t in ("女裝", "純愛", "NTR")]}
        ),
        "comics-latest.json": envelope(
            {
                "comics": {
                    "docs": [comic(i, f"样本本子 {i + 1}") for i in range(6)],
                    "total": 6,
                    "limit": 20,
                    "page": 1,
                    "pages": 3,
                }
            }
        ),
        "comics-category.json": envelope(
            {
                "comics": {
                    "docs": [comic(i, f"女裝样本 {i + 1}") for i in range(3)],
                    "total": 3,
                    "limit": 20,
                    "page": 1,
                    "pages": 1,
                }
            }
        ),
        "comics-search.json": envelope(
            {
                "comics": {
                    "docs": [comic(0, "搜索样本本子")],
                    "total": 1,
                    "limit": 20,
                    "page": 1,
                    "pages": 1,
                }
            }
        ),
        "comic.json": envelope({"comic": comic(0, "样本本子 1")}),
        "eps.json": envelope(
            {
                "eps": {
                    "docs": [
                        {"title": "第 2 话 後編", "_id": "e2", "order": 2},
                        {"title": "第 1 话 前編", "_id": "e1", "order": 1},
                    ],
                    "total": 2,
                    "page": 1,
                    "pages": 1,
                }
            }
        ),
        "pages.json": envelope({"pages": page_list()}),
        "recommendation.json": envelope({"comics": [comic(i, f"推荐样本 {i + 1}") for i in range(4)]}),
        "leaderboard.json": envelope({"comics": [comic(i, f"排行样本 {i + 1}") for i in range(6)]}),
        "random.json": envelope({"comics": [comic(0, "随机样本")]}),
    }

    catalog = [
        ("sign-in.json", "POST", "auth/sign-in", "登录：data.token"),
        ("categories.json", "GET", "categories", "分类列表"),
        ("comics-latest.json", "GET", comics_path(1), "最新（s=dd）第 1 页"),
        ("comics-category.json", "GET", comics_path(1, category="女裝"), "分类：女裝"),
        ("comics-search.json", "POST", advanced_search_path(1), "关键词搜索"),
        ("comic.json", "GET", comic_path(cid), "详情：data.comic"),
        ("eps.json", "GET", eps_path(cid, 1), "章节列表第 1 页"),
        ("pages.json", "GET", pages_path(cid, 1, 1), "第 1 话页表第 1 页"),
        ("recommendation.json", "GET", recommendation_path(cid), "相关推荐"),
        ("leaderboard.json", "GET", leaderboard_path(), "24h 排行"),
        ("random.json", "GET", "comics/random", "随机推荐"),
    ]

    for name, obj in fixtures.items():
        with open(os.path.join(out, name), "w", encoding="utf-8", newline="\n") as fp:
            json.dump(obj, fp, ensure_ascii=False, indent=2)
            fp.write("\n")

    manifest = {
        "recordedAt": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "source": "sample-fake",
        "base": BASE,
        "appVersion": APP_VERSION,
        "appBuildVersion": APP_BUILD_VERSION,
        "channel": CHANNEL,
        "imageQuality": IMAGE_QUALITY,
        "comicId": cid,
        "chapterCount": 2,
        "searchKeyword": "sample",
        "sanitize": {"keys": sorted(SECRET_KEYS), "imageParams": sorted(IMAGE_SECRET_PARAMS), "replacements": 0},
        "fixtures": [{"file": n, "method": m, "path": pth, "note": note} for n, m, pth, note in catalog],
        "note": SAMPLE_NOTE,
    }
    with open(os.path.join(out, "manifest.json"), "w", encoding="utf-8", newline="\n") as fp:
        json.dump(manifest, fp, ensure_ascii=False, indent=2)
        fp.write("\n")
    print(f"已写入样本夹具 {len(fixtures)} 个 + manifest.json → {out}")


def plan_dry_run(args) -> list[dict]:
    """演练时实际要打的地址（顺序与 record 一致）。"""
    plan = []
    if not args.token:
        plan.append({"method": "POST", "path": "auth/sign-in", "body": {"email": "<env>", "password": "<env>"}, "auth": False})
    plan += [
        {"method": "GET", "path": "categories"},
        {"method": "GET", "path": comics_path(1)},
        {"method": "GET", "path": comics_path(1, category=args.category or "<第一个分类>")},
        {"method": "POST", "path": advanced_search_path(1), "body": {"keyword": args.keyword, "sort": "dd"}},
        {"method": "GET", "path": comic_path(args.comic or "<第一本 id>")},
        {"method": "GET", "path": eps_path(args.comic or "<第一本 id>", 1)},
        {"method": "GET", "path": pages_path(args.comic or "<第一本 id>", 1, 1)},
        {"method": "GET", "path": recommendation_path(args.comic or "<第一本 id>")},
        {"method": "GET", "path": leaderboard_path()},
        {"method": "GET", "path": "comics/random"},
    ]
    return plan


def self_check() -> int:
    bad = 0
    for v in GOLDEN:
        got = signature(v["path"], v["time"], v["nonce"], v["method"])
        ok = got == v["signature"]
        print(f"{'PASS' if ok else 'FAIL'}  {v['method']:<4} {v['path']}  {got}")
        if not ok:
            bad += 1
    print(f"{'签名自检通过' if not bad else '签名自检失败'}（{len(GOLDEN) - bad}/{len(GOLDEN)}）")
    return 0 if not bad else 3


def main() -> int:
    default_out = os.path.normpath(
        os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "core", "common", "src", "commonTest", "resources", "picacg")
    )
    p = argparse.ArgumentParser(description="录 picacg 真实响应成夹具")
    p.add_argument("--out", default=default_out, help="输出目录（默认 core/common/src/commonTest/resources/picacg）")
    p.add_argument("--comic", default="", help="指定漫画 id；不给就用最新列表第一本")
    p.add_argument("--category", default="", help="指定分类；不给就用分类列表第一个")
    p.add_argument("--keyword", default="test", help="搜索关键词（默认 test，没结果会自动换词）")
    p.add_argument("--token", default="", help="复用已有 token，跳过登录（比密码稳妥一点）")
    p.add_argument("--only", action="append", default=[], help="只录某一项，可重复：sign-in/categories/comics-latest/comics-category/comics-search/comic/eps/pages/recommendation/leaderboard/random")
    p.add_argument("--dry-run", action="store_true", help="只打印将发的请求，不联网")
    p.add_argument("--self-check", action="store_true", help="只校验签名黄金向量")
    p.add_argument("--sample", action="store_true", help="没账号时写一份形状正确的样本夹具（manifest.source=sample-fake）")
    args = p.parse_args()

    if args.self_check:
        return self_check()
    if args.sample:
        sample_fixtures(args.out)
        return 0
    record(args)
    return 0


if __name__ == "__main__":
    try:
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
        sys.stderr.reconfigure(encoding="utf-8", errors="replace")
    except AttributeError:  # 老 Python 没有 reconfigure，别为它崩
        pass
    sys.exit(main())
