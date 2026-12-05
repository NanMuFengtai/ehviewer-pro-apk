package com.hippo.ehviewer.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VolumeKeyActionTest {
    @Test
    fun volumeUpGoesToPreviousPage() {
        assertEquals(
            PageTurnDirection.PREVIOUS,
            volumeKeyAction(VOLUME_UP, inverted = false),
        )
    }

    @Test
    fun volumeDownGoesToNextPage() {
        assertEquals(
            PageTurnDirection.NEXT,
            volumeKeyAction(VOLUME_DOWN, inverted = false),
        )
    }

    @Test
    fun invertedSwapsTheTwoKeys() {
        assertEquals(
            PageTurnDirection.NEXT,
            volumeKeyAction(VOLUME_UP, inverted = true),
        )
        assertEquals(
            PageTurnDirection.PREVIOUS,
            volumeKeyAction(VOLUME_DOWN, inverted = true),
        )
    }

    @Test
    fun otherKeysAreIgnored() {
        assertNull(volumeKeyAction(4, inverted = false)) // KEYCODE_BACK
        assertNull(volumeKeyAction(26, inverted = false)) // KEYCODE_POWER
        assertNull(volumeKeyAction(66, inverted = false)) // KEYCODE_ENTER
    }

    private companion object {
        // android.view.KeyEvent.KEYCODE_VOLUME_UP / _DOWN
        const val VOLUME_UP = 24
        const val VOLUME_DOWN = 25
    }
}
