package com.hippo.ehviewer.ios.net

/** iOS 实现：转给 [DiagLog]（`DSH_DIAG=1` 时才写 Documents/ios-diag.log）。 */
actual object IosLog {
    actual fun append(line: String) {
        DiagLog.append(line)
    }
}
