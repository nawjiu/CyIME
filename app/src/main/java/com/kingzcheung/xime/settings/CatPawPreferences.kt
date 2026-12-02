package com.kingzcheung.xime.settings

import android.content.SharedPreferences

/** 小猫按键的样式；[id] 是存进设置里的值，不要改。 */
enum class CatPawStyle(val id: String, val title: String) {
    /** 一只小黑猫趴在键盘上沿，按键时伸一只前爪去按那个键，另一只继续扒着边（左上或右上，见 [CatPawCorner]）。 */
    CAT("cat", "趴边小猫"),
    /** 只有一个肉垫爪，直接按在键上。 */
    PAW("paw", "肉垫"),
    /** 线稿爪印，按下去像在键上盖了个印。 */
    PRINT("print", "爪印");

    companion object {
        fun of(id: String?): CatPawStyle = entries.firstOrNull { it.id == id } ?: CAT
    }
}

/** 小猫趴在键盘的哪一头；[id] 是存进设置里的值，不要改。 */
enum class CatPawCorner(val id: String, val title: String) {
    LEFT_TOP("left", "左上"),
    RIGHT_TOP("right", "右上");

    companion object {
        fun of(id: String?): CatPawCorner = entries.firstOrNull { it.id == id } ?: RIGHT_TOP
    }
}

/**
 * 小猫按键：一只小黑猫趴在键盘上沿（只露头和两只前爪），每按一下键就伸一只前爪按在那个键上，
 * 另一只爪继续扒着边，松手缩回去；待机时偶尔眨眼，可以留一个爪印慢慢淡掉。
 * 默认关；关着时键盘上不多挂任何东西（[com.kingzcheung.xime.ui.keyboard.CatPawLayer] 是 null）。
 *
 * 画法参考「幸福输入法」的桌宠按键：猫趴在边上不动，按下的就是手指按的那个键，
 * 所以位置、大小都跟着键走，不改键的布局。
 */
data class CatPawConfig(
    val enabled: Boolean = false,
    val style: CatPawStyle = CatPawStyle.CAT,
    /** 小猫趴在哪一头（只在 [CatPawStyle.CAT] 下有用）。 */
    val corner: CatPawCorner = CatPawCorner.RIGHT_TOP,
    /** 相对键盘的大小（百分比），100 = 头半径约为键盘短边的 10%。 */
    val sizePercent: Int = 90,
    /** 整个小猫的不透明度。 */
    val opacity: Float = .95f,
    /** 动效快慢：1 = 伸爪 170 ms；越大越快。 */
    val speed: Float = 1f,
    /** 肉垫用粉色（关掉就跟主题强调色走）。 */
    val pinkPads: Boolean = true,
    /** 按住不放时爪子一直按着，松手才收回去；关掉就按一下收一下。 */
    val hold: Boolean = true,
    /** 松手后在键上留一个爪印，几百毫秒淡掉。 */
    val mark: Boolean = true,
)

object CatPawPreferences {
    const val ENABLED = "key_cat_paw_enabled"
    const val STYLE = "key_cat_paw_style"
    const val CORNER = "key_cat_paw_corner"
    const val SIZE = "key_cat_paw_size"
    const val OPACITY = "key_cat_paw_opacity"
    const val SPEED = "key_cat_paw_speed"
    const val PINK_PADS = "key_cat_paw_pink_pads"
    const val HOLD = "key_cat_paw_hold"
    const val MARK = "key_cat_paw_mark"

    val SIZE_RANGE = 50..160
    val OPACITY_RANGE = .3f..1f
    val SPEED_RANGE = .5f..2f

    /** 正在显示的键盘监听这些键，改了立即生效（并进 KeyboardInputPreferences.watchedKeys）。 */
    val keys: Set<String> = setOf(ENABLED, STYLE, CORNER, SIZE, OPACITY, SPEED, PINK_PADS, HOLD, MARK)

    fun enabled(prefs: SharedPreferences): Boolean = prefs.getBoolean(ENABLED, false)

    fun setEnabled(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(ENABLED, enabled).apply()
    }

    fun read(prefs: SharedPreferences): CatPawConfig {
        val defaults = CatPawConfig()
        return CatPawConfig(
            enabled = enabled(prefs),
            style = CatPawStyle.of(prefs.getString(STYLE, null)),
            corner = CatPawCorner.of(prefs.getString(CORNER, null)),
            sizePercent = prefs.getInt(SIZE, defaults.sizePercent).coerceIn(SIZE_RANGE),
            opacity = prefs.getFloat(OPACITY, defaults.opacity).takeIf { it.isFinite() }?.coerceIn(OPACITY_RANGE)
                ?: defaults.opacity,
            speed = prefs.getFloat(SPEED, defaults.speed).takeIf { it.isFinite() }?.coerceIn(SPEED_RANGE)
                ?: defaults.speed,
            pinkPads = prefs.getBoolean(PINK_PADS, defaults.pinkPads),
            hold = prefs.getBoolean(HOLD, defaults.hold),
            mark = prefs.getBoolean(MARK, defaults.mark),
        )
    }

    /** 设置页改细调项用；总开关也一起写（[setEnabled] 只拨开关）。 */
    fun save(prefs: SharedPreferences, config: CatPawConfig) {
        prefs.edit()
            .putBoolean(ENABLED, config.enabled)
            .putString(STYLE, config.style.id)
            .putString(CORNER, config.corner.id)
            .putInt(SIZE, config.sizePercent.coerceIn(SIZE_RANGE))
            .putFloat(OPACITY, config.opacity.coerceIn(OPACITY_RANGE))
            .putFloat(SPEED, config.speed.coerceIn(SPEED_RANGE))
            .putBoolean(PINK_PADS, config.pinkPads)
            .putBoolean(HOLD, config.hold)
            .putBoolean(MARK, config.mark)
            .apply()
    }
}
