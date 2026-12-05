package eu.kanade.tachiyomi.ui.reader.setting

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ReadingModeTypeTest {
    @Test
    fun defaultIsUnchanged() {
        assertEquals(0, ReadingModeType.DEFAULT.prefValue)
        assertEquals(ReadingModeType.DEFAULT, ReadingModeType.fromPreference(0))
    }

    @Test
    fun legacyValuesKeepTheirOrdinals() {
        // 已发布的版本把 0–5 存进了 DataStore，序号一个都不能动
        val expected = listOf(
            0 to ReadingModeType.DEFAULT,
            1 to ReadingModeType.LEFT_TO_RIGHT,
            2 to ReadingModeType.RIGHT_TO_LEFT,
            3 to ReadingModeType.VERTICAL,
            4 to ReadingModeType.WEBTOON,
            5 to ReadingModeType.CONTINUOUS_VERTICAL,
        )
        expected.forEach { (value, type) ->
            assertEquals("prefValue $value 应解析成 $type", type, ReadingModeType.fromPreference(value))
        }
    }

    @Test
    fun twoPageValuesParse() {
        assertEquals(6, ReadingModeType.TWO_PAGE.prefValue)
        assertEquals(7, ReadingModeType.TWO_PAGE_REVERSED.prefValue)
        assertEquals(ReadingModeType.TWO_PAGE, ReadingModeType.fromPreference(6))
        assertEquals(ReadingModeType.TWO_PAGE_REVERSED, ReadingModeType.fromPreference(7))
    }

    @Test
    fun outOfRangeFallsBackToDefault() {
        assertEquals(ReadingModeType.DEFAULT, ReadingModeType.fromPreference(-1))
        assertEquals(ReadingModeType.DEFAULT, ReadingModeType.fromPreference(8))
        assertEquals(ReadingModeType.DEFAULT, ReadingModeType.fromPreference(Int.MAX_VALUE))
    }

    @Test
    fun twoPageIsPagedNotWebtoonNorVertical() {
        listOf(ReadingModeType.TWO_PAGE, ReadingModeType.TWO_PAGE_REVERSED).forEach { type ->
            assertFalse("$type 不该走条漫分支", ReadingModeType.isWebtoon(type))
            assertFalse("$type 不该走竖向翻页", ReadingModeType.isVertical(type))
        }
    }

    @Test
    fun everyEntryIsReachableByItsPrefValue() {
        ReadingModeType.entries.forEach { type ->
            assertEquals(type, ReadingModeType.fromPreference(type.prefValue))
        }
        // 0–5 老值 + 6/7 双页
        assertEquals(8, ReadingModeType.entries.size)
    }
}
