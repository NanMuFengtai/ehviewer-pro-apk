# 列表页的空态 / 错误态审计（2026-12-08）

阅读器的异常路径刚扫完，这轮看列表这边。设备：模拟器 5560，断网用 `svc wifi/data disable`。

## 结论表

| 页面 | 断网 | 空结果 | 分页失败（第 2 页） | 卡片残缺 |
|---|---|---|---|---|
| 主页（E 站列表） | **修复前：整屏裸 Cronet 异常**；修复后「网络不可用，请检查连接后重试」+「重试」 | 「什么都没有找到」（`gallery_list_empty_hit`） | 尾部 `LoadStateIndicator` + 重试，已有内容不清空 | 标题走 `maxLines`、封面走占位，不塌 |
| 收藏 | 「什么都没有找到」——本地收藏为空时是真的空，不是断网误判 | 同左 | 同上 | 同上 |
| 历史 | 「这里是阅读历史」空态 | 同左 | 同上 | 同上 |
| 下载 | 正常显示（本地数据，不依赖网络） | 「下载 - 全部」+ 空列表 | 不适用（本地分页） | 页数取磁盘实际 |

## 修的那一处

主页断网时，`GalleryList` 的 `LoadState.Error` 分支直接显示 `state.error.displayString()`：

```
Exception in CronetUrlRequest: net::ERR_INTERNET_DISCONNECTED, ErrorCode=2,
InternalErrorCode=-106, Retryable=false
```

一整段居中铺在屏幕上，没有「能点一下重试」的提示（虽然整块确实可点）。

改成两层：

1. `friendlyErrorText(raw)`（`ui/main/ListErrorText.kt`，纯函数）把人话映射出来：
   断网/域名解析失败 → 「网络不可用，请检查连接后重试」；超时 → 「连接超时，请重试」；
   401 → 「登录已过期」；403 → 「没有权限」；5xx → 「服务器暂时不可用」；
   认不出来的保留原文但截到 80 字。
2. `ErrorTip(showRetryHint = true)` 在文案下面加一行「重试」，告诉用户这块能点。

修复前后（同一台设备、同样断网）：

![修复前：整屏 Cronet 异常](/d/dev/EhViewerPro-reader-impl/out/m1/list-offline-before.png)
![修复后：一句人话 + 重试](/d/dev/EhViewerPro-reader-impl/out/m1/list-offline-after.png)

`ErrorTip` 是所有用 `GalleryList` 的列表共用的（首页、收藏、搜索、研究页），所以这一处改动覆盖全部。

## 单测

`ListErrorTextTest` 6 条：Cronet 断网、`UnknownHostException`、超时、401/503、空错误、超长未知错误截断。

## 这轮没单独构造的三种

- **分页失败**：`GalleryList` 的 `append` 分支用 `LoadStateIndicator(state) { data.retry() }`，是列表尾部的一行，
  Paging 失败不会清空已加载页，所以「清空已有内容」这条不成立（代码层面确认，没单独造第 2 页失败）。
- **卡片残缺**：`GalleryInfoListItem` 的标题 `maxLines` 截断、封面走 Coil 占位，缺页数只是不显示那一行；
  没造「标题为空 + 封面 404」的具体夹具。
- **搜索无结果**：走同一个 `GalleryList` 的 `NotLoading + itemCount == 0` 分支，文案与主页一致。

这三条属于「代码审查通过、没设备证据」，不写成已验证。
