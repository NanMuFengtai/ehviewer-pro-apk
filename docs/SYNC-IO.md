# 同步的请求数与字节数（2026-12-09）

先量，再优化；优化只做有证据的那几处。

## 一、怎么量

`SyncHarnessTest#syncStats`：给 `WebDavClient` 套一层录制 transport，
把每个请求的 method / path / 请求体 / 响应体 / 耗时打出来，最后给一行汇总。

```
adb shell am instrument -w \
  -e class com.hippo.ehviewer.sync.SyncHarnessTest#syncStats \
  -e label before $R
```

为此给 `SyncClientFactory.create()` 和 `SyncRunner.run()` 各加了一个可选的 transport 参数
（生产调用不传，走 `OkHttpDavTransport`）。**加参数而不是改内部**：这东西只在测量时替换，
不能让生产路径依赖它。

夹具（两次测量完全一致）：`injectOps -e count 3000 -e slots 40` → `ops.jsonl` 450,783 字节、
3000 条 op、40 个 slot；测试服务 `tools/webdav-test-server` 在同一台机器上，走 `10.0.2.2:18096`。

**注意量的是「首次」和「稳态」两种**：首次有东西要推、还会触发压实；稳态是它的日常样子。
只量首次会把压实那一次的成本算进常态。

## 二、优化前：一轮同步发什么

```
首次（3000 条 / 450 KB）
#1  MKCOL    /ehviewer-pro                                    201
#2  MKCOL    /ehviewer-pro/devices                            201
#3  PROPFIND …/ops.jsonl                                      404
#4  MKCOL    /ehviewer-pro                                    405   ← 和 #1 重复
#5  MKCOL    /ehviewer-pro/devices                            405   ← 和 #2 重复
#6  MKCOL    …/88a25c22                                      201
#7  PUT      …/ops.jsonl                          req=450,783B  201
#8  GET      …/ops.jsonl                          resp=450,783B 200   ← 校验刚推的
#9  PROPFIND /ehviewer-pro/devices                             207
#10 GET      …/ops.jsonl                          resp=450,783B 200   ← 又拉一遍自己的
#11 PUT      …/ops.jsonl                          req=30,200B   201   ← 压实后再推
#12 GET      …/ops.jsonl                          resp=30,200B  200
→ requests=12  upload=481,369B  download=932,527B  5209ms

稳态（压实后 200 条 / 30 KB）
#1  MKCOL    /ehviewer-pro                                    405
#2  MKCOL    /ehviewer-pro/devices                            405
#3  PROPFIND …/ops.jsonl                                      207
#4  PROPFIND /ehviewer-pro/devices                             207
#5  GET      …/ops.jsonl                          resp=30,200B  200   ← 拉自己的
→ requests=5  upload=386B  download=31,425B  2582ms
```

**四处浪费，都有名字**：

1. **重复 MKCOL**（#4/#5）：`ensureCollection("$root/devices")` 和
   `ensureCollection("$root/devices/$deviceId")` 前两级完全一样，各发一遍（第二次 405）。
2. **拉自己的日志**（#10、稳态 #5）：合并时遍历 `devices/` 下所有目录，**包括自己**，
   把刚 PUT 上去的整份再 GET 回来。
3. **先推整份、再压实推一遍**（#7 + #11）：压实在同步**之后**跑，于是同一份数据推两遍。
4. **校验下载**（#8、#12）：`verify=true` 时 PUT 完读回来比字节——这是防「网盘静默截断」的
   可靠性设计，**不是浪费**，保留。

## 三、改了什么

| # | 改动 | 位置 |
|---|---|---|
| 1 | `ensureCollection` 加实例内路径缓存，同一路径只发一次 MKCOL | `WebDavClient` |
| 2 | 合并时用自己的 `ownOps`，跳过自己那个目录的 GET | `SyncEngine` |
| 3 | 压实挪到**同步之前**，推上去的就是压缩后那份 | `SyncRunner` / `LogCompactor` |

**改动 1 的安全性**：缓存只活在单个 `WebDavClient` 实例里，而每次同步都 new 一个
（`SyncClientFactory.create()`）。所以不存在「远端被别的设备删了、本地还以为在」的长期漂移——
下一次同步是新的实例，会重新建。

**改动 2 的关键**：`deviceDirs` **不删**自己那一项，只在读文件时跳过。
`devices` 计数要算上本机，删了会让「已连接设备」少一台。

**改动 3 的坑（我自己踩了一次）**：压实挪到前面时，`$root/devices/$deviceId/` 目录还没建
（同步里才建），压实那次 PUT 直接 **409**，白跑一趟 30 KB。第二次改成「在 LogCompactor 内部、
PUT 之前建目录」，并且只在真要推的时候建——没触发压实就一个 MKCOL 都不发。

## 四、优化后

```
首次（同一个夹具：3000 条 / 450 KB）
#1  MKCOL    /ehviewer-pro                                    201
#2  MKCOL    /ehviewer-pro/devices                            201
#3  MKCOL    …/88a25c22                                      201
#4  PUT      …/ops.jsonl                          req=30,200B   201   ← 压实后只推 30 KB
#5  GET      …/ops.jsonl                          resp=30,200B 200   ← 校验
#6  PROPFIND …/ops.jsonl                                      207
#7  PROPFIND /ehviewer-pro/devices                             207
→ requests=7  upload=30,586B  download=31,413B  2478ms

稳态（压实后 200 条 / 30 KB）
#1  MKCOL    /ehviewer-pro                                    405
#2  MKCOL    /ehviewer-pro/devices                            405
#3  PROPFIND …/ops.jsonl                                      207
#4  PROPFIND /ehviewer-pro/devices                             207
→ requests=4  upload=386B  download=1,225B  1459ms
```

| 场景 | | 请求数 | 上传 | 下载 | 耗时 |
|---|---|---|---|---|---|
| **首次**（3000 条 → 450 KB） | 前 | 12 | 481,369B | 932,527B | 5209ms |
| | 后 | **7**（-42%） | **30,586B**（-94%） | **31,413B**（-97%） | **2478ms**（-52%） |
| **稳态**（压实后 30 KB） | 前 | 5 | 386B | 31,425B | 2582ms |
| | 后 | **4**（-20%） | 386B | **1,225B**（-96%） | **1459ms**（-43%） |

首次的上传掉得最狠（481 KB → 30 KB），因为**压实从「推完再压」变成了「压完再推」**：
原来那 450 KB 白推了一次。

稳态的下载掉 96%（31 KB → 1.2 KB），因为不再把自己那份拉回来。
剩下的 1,225B 主要是两次 PROPFIND 的响应。

**耗时**只掉一半左右，因为它在模拟器上跑、单请求延迟占大头（MKCOL 405 一次 750ms）；
真机上这个比例会更接近字节数的比例。

## 五、压缩上传：评估，不做

如果还想让首次那条 PUT 更小，唯一的方向是 gzip。**结论是不做**，理由按重要性排：

1. **主收益已经拿到了**。压实把 450 KB 压到 30 KB，剩下的 30 KB 再 gzip 大约到 6~8 KB
   （JSONL 重复度高），省 20 多 KB——对一次几秒的同步没有体感。
2. **WebDAV 对 `Content-Encoding` 的支持不一致**。有的服务端会解压后存储、`Content-Length`
   和实际字节对不上；有的原样存，别家设备读回来就是 gzip 二进制。我们要兼容 Nextcloud / 群晖 /
   坚果云，赌不起。
3. **和 `verifyUpload` 冲突**。现在的校验是「PUT 完读回来比字节数」，一旦加了传输层压缩，
   比的是压缩后的字节还是解压后的，两边都得改，而且改错了会变成「静默不校验」。
4. **本机日志已经不是瓶颈了**。真实用户一年也就几万条 op，压实后是几十 KB 量级。

真要再省，正确的方向是**按设备分片 / 按月分文件**（把「一份大文件」拆成「多份小文件」），
但那会改「每设备一个文件」这个约定——涉及远端布局和跨设备合并语义，不是一个优化，
是重新设计。这轮不做。

## 六、没动的东西

- **「每设备一个文件」的约定**：没改。它存在的理由是 WebDAV 没有 CAS、没有原子追加，
  多设备写同一个文件必然互相覆盖。
- **差量协议**：没引入。WebDAV 只支持整份 PUT，没有 Range 追加的通用实现。
- **`verifyUpload` 的校验下载**：保留。它挡的是「网盘静默截断大文件」，450 KB 那条实际
  就有意义；现在常态只有 30 KB，成本更低。
- **`PROPFIND depth=1` 一次拿全目录**：本来就一次，没改。

## 七、真机上要注意的

这轮的数字全在模拟器上（`emulator-5558`，与测试服务同宿主机，走 `10.0.2.2`）。
**请求数的结论可以直接搬**（它和网络无关）；**耗时的绝对值不能**——
模拟器的 MKCOL 单次要 750ms，真机一般是几十毫秒，那时耗时会明显更贴近字节数。
