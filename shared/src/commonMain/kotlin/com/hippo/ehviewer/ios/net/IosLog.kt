package com.hippo.ehviewer.ios.net

/**
 * commonMain 能用的诊断日志入口。
 *
 * [DiagLog] 是 iosMain 的实现（直接 fopen 写文件），commonMain 里的下载引擎也要打日志，
 * 所以这里留一个 expect：iOS 侧转给 [DiagLog]，其它平台（目前没有）不做事。
 *
 * 只有 `DSH_DIAG=1` 时才真正落盘，正式包不留痕迹。
 */
expect object IosLog {
    fun append(line: String)
}
