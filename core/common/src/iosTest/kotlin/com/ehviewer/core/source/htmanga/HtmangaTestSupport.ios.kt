package com.ehviewer.core.source.htmanga

import kotlinx.coroutines.runBlocking

internal actual fun runHtmangaTest(block: suspend () -> Unit) {
    runBlocking { block() }
}
