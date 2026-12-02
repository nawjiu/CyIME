package com.kingzcheung.xime.settings

import android.content.SharedPreferences
import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** 小猫按键的设置：默认关、读不到就用默认值、存的值越界时收回范围内。 */
class CatPawPreferencesTest {
    private fun prefs(values: Map<String, Any>): SharedPreferences = mock<SharedPreferences>().also { prefs ->
        whenever(prefs.getBoolean(any(), any())).thenAnswer { values[it.getArgument<String>(0)] ?: it.getArgument<Boolean>(1) }
        whenever(prefs.getString(any(), anyOrNull())).thenAnswer { values[it.getArgument<String>(0)] ?: it.getArgument<String?>(1) }
        whenever(prefs.getFloat(any(), any())).thenAnswer { values[it.getArgument<String>(0)] ?: it.getArgument<Float>(1) }
        whenever(prefs.getInt(any(), any())).thenAnswer { values[it.getArgument<String>(0)] ?: it.getArgument<Int>(1) }
    }

    @Test fun `off by default and reading never writes`() {
        val empty = prefs(emptyMap())
        assertEquals(CatPawConfig(), CatPawPreferences.read(empty))
        assertFalse(CatPawPreferences.read(empty).enabled)
        assertFalse(KeyboardInputPreferences().catPaw.enabled)
        verify(empty, never()).edit()
    }

    @Test fun `stored choices are read back`() {
        val config = CatPawPreferences.read(prefs(mapOf(
            CatPawPreferences.ENABLED to true, CatPawPreferences.STYLE to "print",
            CatPawPreferences.CORNER to "left",
            CatPawPreferences.SIZE to 140, CatPawPreferences.OPACITY to .5f, CatPawPreferences.SPEED to 1.5f,
            CatPawPreferences.PINK_PADS to false, CatPawPreferences.HOLD to false, CatPawPreferences.MARK to false)))
        assertEquals(CatPawConfig(true, CatPawStyle.PRINT, CatPawCorner.LEFT_TOP, 140, .5f, 1.5f,
            pinkPads = false, hold = false, mark = false), config)
    }

    @Test fun `out of range and unknown values fall back`() {
        val config = CatPawPreferences.read(prefs(mapOf(
            CatPawPreferences.STYLE to "dog", CatPawPreferences.CORNER to "middle", CatPawPreferences.SIZE to 999,
            CatPawPreferences.OPACITY to 5f, CatPawPreferences.SPEED to 0f)))
        assertEquals(CatPawStyle.CAT, config.style)
        assertEquals(CatPawCorner.RIGHT_TOP, config.corner)
        assertEquals(CatPawPreferences.SIZE_RANGE.last, config.sizePercent)
        assertEquals(CatPawPreferences.OPACITY_RANGE.endInclusive, config.opacity, 0f)
        assertEquals(CatPawPreferences.SPEED_RANGE.start, config.speed, 0f)
    }

    @Test fun `style and corner ids are the stored values`() {
        // 存进设置里的字，改了会让已经选过的人回到默认。
        assertEquals(listOf("cat", "paw", "print"), CatPawStyle.entries.map { it.id })
        CatPawStyle.entries.forEach { assertEquals(it, CatPawStyle.of(it.id)) }
        assertEquals(listOf("left", "right"), CatPawCorner.entries.map { it.id })
        CatPawCorner.entries.forEach { assertEquals(it, CatPawCorner.of(it.id)) }
    }

    @Test fun `the showing keyboard hears every key and the cost is registered`() {
        // 设置页一改，正在显示的键盘就要重新读；少登记一个键，那一项要等输入法重启才生效。
        assertTrue(KeyboardInputPreferences.watchedKeys.containsAll(CatPawPreferences.keys))
        assertEquals(9, CatPawPreferences.keys.size)
        val item = PerformanceCosts.Item.byId("key_cat_paw")
        assertNotNull(item)
        assertEquals("小猫按键", item!!.title)
    }
}
