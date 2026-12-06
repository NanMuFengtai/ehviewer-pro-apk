package com.ehviewer.core.source.picacg

/**
 * picacg 的录制夹具读取。
 *
 * 夹具由 `tools/picacg-record/record.py` 生成到
 * `core/common/src/commonTest/resources/picacg/`；没有账号时是 `--sample` 写的样本，
 * 账号到位后真录会覆盖同一批文件。读取方式照抄 hitomi 的 `fixtureBytes`：
 * commonTest 没有文件 API，各平台 actual 各接各的。
 */
internal expect fun picacgFixtureBytes(name: String): ByteArray?

internal fun picacgFixtureText(name: String): String? = picacgFixtureBytes(name)?.decodeToString()
