# 阅读器异常路径审计（2026-12-08）

正常路径验了很多轮，这轮专门用构造的坏数据打六种异常。设备：模拟器 5560，哔咔两话本（每话 3 页，本地）。

## 结论表

| 异常 | 怎么构造 | 结果 | 判据 |
|---|---|---|---|
| 缺页 | 删中间第 2 页 | 不白屏、能继续翻；内测假数据会补一张生成图，真机走网络 | 截图 |
| 坏图（随机字节） | `dd if=/dev/urandom` 覆盖某页 | **修复前白屏，修复后错误页 + 原因 + 重试** | 截图 + `page N failed` |
| 清单损坏 | 把 `pages.json` 写成 `{bad json` | 回网络详情（24 页 · 2 话），阅读器进网络版 2/12 | 截图 + 状态 |
| 下载目录被外部删 | `rm -rf` 整个书目录 | 详情页正确显示「未下载」；**下载页卡片仍残留「6P」** | 截图（已知问题） |
| 超大图 | 10000×10000 jpg（2.5MB） | 降采样后正常显示，不 OOM，进程存活 | 截图 + `pidof` |
| 图片被解码成空白 | 截断的 jpg（`head -c 800`） | 解出一张灰图、状态 Ready，尺寸校验没拦住 | 记录，见下 |

## 两个修复

**1. 错误页在浅色主题下白底白字 = 白屏**

`PagerItem` 的 `PageStatus.Error` 分支文案是白色，背景只有「有预览图时」才压一层黑；
没有预览图（本地坏图）时白字落在浅色背景上，整页看着像卡住。

修法：`errorBackdropAlpha(hasPreview)` 纯函数，没有预览图时给 0.55 的黑底。
单测 `ErrorBackdropTest` 2 条。

修复前后对比（同一张随机字节的坏图）：

- 修复前：整页浅灰，没有文字、没有重试；
- 修复后：深灰底 +「无法加载该图片」+ 解码错误原因 +「重试」按钮，页码 `2/3` 照常。

日志：

```
E RealImageLoader: 🚨 Failed - file:///.../00000002.jpg
E RealImageLoader: android.graphics.ImageDecoder$DecodeException: ... Input contained an error.
W PageLoader: page 2 failed 3 次: ... Input contained an error.，6000ms 后重试
```

**2. 解码出 1×1 图也当成功**

`BitmapFactory` 对某些残图会「成功」返回一张 1×1 或空白位图，状态变 Ready，
界面上一片白、日志里连失败都没有。`atomicallyDecodeAndUpdate` 加了一道
`isDecodedImageUsable(width, height)`（宽高都 > 1），不满足就按解码失败走错误页。
单测 `DecodedImageUsableTest` 2 条。

**说实话的一处**：截断的 jpg（`head -c 800`）在这台机器上解出来的是 1080×1920 的灰图，
尺寸校验拦不住，状态仍然是 Ready。所以「坏图 → 错误页」的实拍用的是**随机字节**
（解码器直接抛 `Input contained an error`）。尺寸校验防的是另一个已知形态（1×1 占位图），
不是这一档——两件事分开记。

## 已知问题（没在本轮修）

**下载目录被外部删除后，下载页卡片残留旧页数。**

`rm -rf` 整本书目录后：详情页正确显示未下载（章节行变「下载」），但下载页卡片还是「6P」，
点进去才知道要重下。渔夫这轮的 `syncPageTotal` 是「详情页打开时校正」，卡片列表页没有触发点。

影响：只在「外部删目录」这种场景出现；不是白屏、不丢数据。
建议下一轮在下载列表加载时也跑一次「磁盘为空 → 撤记录/标未下载」，属于 `DownloadManager` 侧改动，
不塞进阅读器这一笔。

## 复跑方式

```
# 坏图
adb shell "dd if=/dev/urandom of='<书目录>/01-第一话/00000002.jpg' bs=2000 count=1"
# 清单
adb shell "echo '{bad json' > '<书目录>/01-第一话/pages.json'"
# 目录
adb shell "rm -rf '<书目录>'"
# 超大图
python -c "from PIL import Image; Image.new('RGB',(10000,10000),(200,60,60)).save('huge.jpg')"
```

每次改完都要 `am force-stop` 再进（`PageLoader` 有内存缓存，不重启看不到）。
