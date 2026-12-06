# picacg 真实响应录制器

账号没到之前，picacg 的单测用的是手写 JSON；这个脚本用来把真实响应一次性录成夹具，
省得等账号到手了现场对着界面一个字段一个字段抄。

## 一条命令

```bash
# 凭据只走环境变量，不进命令行、不落盘、不打日志
PICACG_EMAIL='你的测试邮箱' PICACG_PASSWORD='你的密码' \
    python tools/picacg-record/record.py
```

输出到 `core/common/src/commonTest/resources/picacg/`：

| 文件 | 内容 |
| --- | --- |
| `sign-in.json` | `POST auth/sign-in`，`data.token` |
| `categories.json` | `GET categories` |
| `comics-latest.json` | `GET comics?page=1&s=dd`，最新列表第 1 页 |
| `comics-category.json` | `GET comics?page=1&c=<第一个分类>&s=dd` |
| `comics-search.json` | `POST comics/advanced-search?page=1`（挑第一个有结果的关键词） |
| `comic.json` | `GET comics/{id}`，`data.comic` |
| `eps.json` | `GET comics/{id}/eps?page=1`，章节 |
| `pages.json` | `GET comics/{id}/order/1/pages?page=1`，第 1 话页表 |
| `recommendation.json` | `GET comics/{id}/recommendation`，相关推荐 |
| `leaderboard.json` | `GET comics/leaderboard?tt=H24&ct=VC` |
| `random.json` | `GET comics/random` |
| `manifest.json` | 录制时间、来源（`recorded` / `sample-fake`）、每个夹具对应的请求、脱敏统计 |

录完跑一遍 mapper 回归，夹具能被解析才算录对：

```bash
./gradlew :core:common:testAndroidHostTest --tests '*PicacgRecordedFixturesTest*'
```

## 没账号时

```bash
python tools/picacg-record/record.py --sample   # 写一份形状正确的样本，manifest.source=sample-fake
python tools/picacg-record/record.py --self-check  # 只校验签名黄金向量，不联网
PICACG_EMAIL=x PICACG_PASSWORD=y python tools/picacg-record/record.py --dry-run  # 打印将发的请求
```

样本夹具让 CI 现在就能覆盖「解析 → 映射」这条链；真录会覆盖同一批文件，
`manifest.source` 变成 `recorded`，测试里的脱敏断言随之生效。

## 脱敏

- 整值替换：`token` → `RECORDED-TOKEN`，`email` → `redacted@example.invalid`，
  `uid`/`phone` → `redacted-uid`，`password` → `REDACTED`；
- 图片地址的查询参数里，`token`/`signature`/`sig`/`expires`/`ts`/`nonce`/`key`/
  `auth`/`policy`/`x-amz-*` 的值换成 `REDACTED`，参数名保留；
- 收工前会把内存里的凭据（邮箱、密码、token）在输出里 grep 一遍，命中一个就**报错退出**，
  不留半份带凭据的夹具。

## 注意

- 签名算法与 `PicacgSigner` 必须一致：`path` 带 query、整串签名前 lowercase、POST body 不参与签名；
  `--self-check` 用的黄金向量和 `PicacgSignerTest` 是同一组。
- 服务端回 `1029`（时间不同步）时脚本直接退出，先把系统时间校准再录。
- `429` 会按 `Retry-After` 重试两次；仍然失败就退出，不硬撞账号风控。
- 只用测试账号。同一个账号多端同时在线会被挤下线（PicaComic 也这样）。
