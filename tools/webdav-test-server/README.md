# WebDAV 测试服务

给 `SyncEngine` 的端到端测试用的最小 WebDAV 服务。**只用于测试，不进任何产品包**，
依赖只有 Python 3 标准库，不需要 docker、不需要额外 pip 包。

## 起服务

```bash
python3 tools/webdav-test-server/server.py --port 18080
```

可选参数：

| 参数 | 说明 |
| --- | --- |
| `--port` | 监听端口，默认 18080 |
| `--host` | 监听地址，默认 127.0.0.1 |
| `--auth user:pass` | 打开 Basic 认证，不给就不要求 |

## 跑测试

```bash
python3 tools/webdav-test-server/server.py --port 18080 &
WEBDAV_TEST_URL=http://127.0.0.1:18080 ./gradlew :core:data:testAndroidHostTest
```

`WEBDAV_TEST_URL` 不设时默认 `http://127.0.0.1:18080`；服务连不上时
`WebDavEndToEndTest` 会打印一行提示后整组跳过（本地没起服务不会让普通单测变红）。
CI 里由 workflow 先起服务再跑，所以那边是真跑。

## 支持的方法

`OPTIONS`、`PROPFIND`（depth 0/1）、`MKCOL`、`PUT`、`GET`、`HEAD`、`DELETE`。

`PROPFIND` 的 multistatus 前缀有三种写法，用控制端点切换，覆盖真实服务端的差异：

| prefix | 输出 |
| --- | --- |
| `d` | `<d:multistatus xmlns:d="DAV:">`（Nextcloud/ownCloud 风格，默认） |
| `D` | `<D:multistatus xmlns:D="DAV:">` |
| `none` | `<multistatus xmlns="DAV:">` |

## 控制端点

```bash
# 注入失败：接下来 2 次 PROPFIND 返回 429，Retry-After: 1
curl -X POST -d '{"fail_method":"PROPFIND","fail_times":2,"fail_status":429,"retry_after":1}' \
  http://127.0.0.1:18080/__control

# 注入慢响应（毫秒）
curl -X POST -d '{"slow_ms":800}' http://127.0.0.1:18080/__control

# 切 XML 前缀
curl -X POST -d '{"prefix":"none"}' http://127.0.0.1:18080/__control

# 清空文件与配置
curl -X POST http://127.0.0.1:18080/__reset

# 当前状态（文件、目录、注入配置、每个方法的请求数）
curl http://127.0.0.1:18080/__state
```

`fail_times` 用一次减一次，所以「5xx 两次后成功」直接写 `fail_times: 2`。
`Retry-After` 只在注入失败时带上。

## 已覆盖的端到端场景

见 `core/data/src/androidHostTest/kotlin/com/ehviewer/core/sync/WebDavEndToEndTest.kt`：

1. 首次同步真的写到服务端
2. 第二台设备能拉到第一台的收藏并推自己的
3. 两台设备改同一本会进冲突报告
4. 删除变成墓碑并同步到另一台
5. 429 两次后重试成功
6. 503 两次后重试成功
7. 三种 XML 前缀都能解析
8. 慢响应不会把同步搞挂
