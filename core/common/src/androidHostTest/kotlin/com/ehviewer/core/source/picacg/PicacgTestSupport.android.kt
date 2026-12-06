package com.ehviewer.core.source.picacg

import kotlinx.coroutines.runBlocking

internal actual fun runPicacgTest(block: suspend () -> Unit) {
    runBlocking { block() }
}
