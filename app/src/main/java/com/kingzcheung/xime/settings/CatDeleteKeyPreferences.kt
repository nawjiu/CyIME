package com.kingzcheung.xime.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * 删除键上的小黑（默认关）。
 *
 * 开着时删除键的键面换成一只小黑猫：待机时原地眨眼、偶尔扭头看键、久不按键会打盹；
 * 按下（含长按连删）时它探身把爪子按在键上，头跟着转向按键的方向。
 *
 * 只改「画成什么样」，按键行为一点不动：点按删除、长按连删、左右滑连续删字、
 * 上滑清空、下滑撤回、按住变 Ctrl+退格，全部照旧走原来那条回调链。
 */
object CatDeleteKeyPreferences {
    /** 存进 kime_settings 的键名，不要改。 */
    const val ENABLED = "cat_delete_key_enabled"

    /** 键盘和设置页读同一份状态：开关一动，两边一起重组。 */
    private val enabledState = mutableStateOf(false)
    private var prefs: SharedPreferences? = null

    // SharedPreferences 只持弱引用，监听器要自己拿着，不然会被回收。
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    val enabled: State<Boolean> get() = enabledState

    /** 第一次用到时从磁盘读一次，之后跟着进程内的状态走。 */
    fun ensureLoaded(context: Context) {
        if (prefs != null) return
        val store = SettingsPreferences.getPrefsPublic(context.applicationContext)
        prefs = store
        enabledState.value = store.getBoolean(ENABLED, false)
        val onChange = SharedPreferences.OnSharedPreferenceChangeListener { changed, key ->
            if (key == null || key == ENABLED) enabledState.value = changed.getBoolean(ENABLED, false)
        }
        listener = onChange
        store.registerOnSharedPreferenceChangeListener(onChange)
    }

    fun setEnabled(context: Context, on: Boolean) {
        ensureLoaded(context)
        enabledState.value = on
        prefs?.edit()?.putBoolean(ENABLED, on)?.apply()
    }
}

/** 在 Compose 里读开关；读的是 Compose 状态，所以改完不用手动刷新键盘。 */
@Composable
fun rememberCatDeleteKeyEnabled(): Boolean {
    val context = LocalContext.current
    remember(context) { CatDeleteKeyPreferences.ensureLoaded(context) }
    return CatDeleteKeyPreferences.enabled.value
}
