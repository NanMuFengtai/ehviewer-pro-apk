# 阅读模式设置「运行中不生效」排查记录（2026-12-07）

## 现象

在阅读器里改「阅读模式」（设置项 `readingMode`，或者底栏的模式菜单），画面不变；
退出阅读器再进才生效。重启后设置是正确的，说明写入没问题。

## 四条线索的实测结论

### 线索 1：fire-and-forget 写入没落盘？——**不成立**

`PrefDelegate.value` 的 setter 确实是 `edit(blocking = false)`，但落盘是成功的：

```
# 写之前
-rw------- 512 2026-12-07 14:46 .../moe.tarsin.ehviewer.pro.debug_preferences.preferences_pb
# 写 readingMode=6，sleep 3 后
-rw------- 512 2026-12-07 17:44 .../moe.tarsin.ehviewer.pro.debug_preferences.preferences_pb
```

mtime 从 14:46 变成 17:44。而且 `force-stop` 重启后进阅读器是 `mode=TWO_PAGE`（pref 6 生效）——
**持久化是好的**，重启能读到新值。

### 线索 2：有多个 DataStore 文件？——**只有一个主文件**

```
files/datastore/moe.tarsin.ehviewer.pro.debug_preferences.preferences_pb
files/datastore/Remembered.preferences_pb
```

`Remembered` 是另一个用途的独立库，`getDateStore(null)` 没有第二份主文件。`shared_prefs/` 里也没有
`*_preferences.xml`（迁移早就跑完了，不会每次启动覆盖）。

### 线索 3：测的是条漫本，选双页本来就不该生效？——**不适用**

夹具是哔咔的多话本，`webtoon=false`。`READER-MODE` 日志里就是 `webtoon=false`；
`ReaderScreen` 的 `webtoon` 来自 `pageLoader.defaultWebtoon`（false）和标签（info 为 null）。
条漫 → 双页被强制退回单页（`effectiveReadingMode` 那条）没有参与。

### 线索 4：日志取的是 readingMode 还是 effectiveReadingMode？——**取的是 readingMode 本身**

我加的是：

```kotlin
val readingMode by Settings.readingMode.collectAsState { resolveReadingMode(it, webtoon) }
LaunchedEffect(readingMode) { AppLog.i("READER-MODE", "readingMode=$readingMode webtoon=$webtoon") }
```

第一句就是 Composable 拿到的值，第二句只在它变化时打。日志停在 `readingMode=WEBTOON` 不再刷新，
说明**这个 State 没更新**，不是被 `effectiveReadingMode` 的规则盖住。

## 剩下的结论

写入、落盘、重启读取都正常；**只有「运行中 Composable 不更新」**。

同一进程里 `Settings.autoNextChapter`（不带 transform 的 `collectAsState()`）是即时的：
写 `true` 后倒计时立刻开始。所以 DataStore 的 flow 本身没问题。

带 transform 的那一版两次尝试都没修好：

1. 原实现 `remember { valueFlow().map { transform(it) } }` —— 不更新；
2. 改成 `val source = collectAsState(); remember { derivedStateOf { transform(source.value) } }` —— 也不更新（已回退，没留在分支里）。

两个写法都不动，说明问题不在「transform 怎么写」，更可能在
`ReaderScreen` 这一层的某个环节（`Await` → `key(loader)` → `ReaderScreen` 的组合路径），
或者 `Settings.readingMode` 这个特定 key 的 flow 在运行中没有把新值送到已有的订阅者。

`Await` 的实现看过，`completed.onSome { content(it) }` 每次重组都会执行，没缓存内容。
`ReaderModeSetting` 用的 `asMutableState()` 也是基于同一个 `collectAsState()`。

## 影响面与建议的下一步

**影响**：改阅读模式要退出阅读器再进才生效。不影响进度落库、不影响自动衔接/自动翻页/亮度等其他设置。

**下一步（比继续猜更直接）**：在 `ReaderScreen` 里并排打两个值，一次实验就能把范围切成两半：

```kotlin
LaunchedEffect(Unit) {
    while (true) {
        AppLog.i("READER-MODE", "state=$readingMode stored=${Settings.readingMode.value} webtoon=$webtoon")
        delay(500)
    }
}
```

- `stored` 变了而 `state` 不变 → 是 `collectAsState`/组合层的问题（需要看 inline + remember 的展开）；
- 两个都不变 → 是 `settings.readingMode.value` 这条读取路径（runBlocking snapshot）在运行中读到旧快照，
  那就跟 DataStore 的 `data.first()` 缓存有关，方向完全不同。

还没做这一步：这轮时间花在四条线索的澄清和两次修复尝试上，没有再往下挖。
建议单独排一轮，别再和别的功能混。
