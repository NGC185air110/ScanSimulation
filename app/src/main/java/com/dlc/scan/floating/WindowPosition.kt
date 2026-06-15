package com.dlc.scan.floating

import android.content.Context
import android.content.SharedPreferences

/**
 * ## 浮窗位置持久化
 *
 * 用 SharedPreferences 保存浮窗的屏幕坐标 (x, y)。
 * 拖拽结束时保存，Service 重启时恢复。
 *
 * 为什么不用 DataStore 或 Room？
 * — 就存两个 int 值，SharedPreferences 是最轻量的方案，零依赖。
 */
class WindowPosition(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    /** X 位置（屏幕像素） */
    var x: Int
        get() = prefs.getInt(KEY_X, INVALID)
        set(value) = prefs.edit().putInt(KEY_X, value).apply()

    /** Y 位置（屏幕像素） */
    var y: Int
        get() = prefs.getInt(KEY_Y, INVALID)
        set(value) = prefs.edit().putInt(KEY_Y, value).apply()

    /** 是否已经保存过位置（首次启动时 x/y 都是 INVALID） */
    fun isInitialized(): Boolean = x != INVALID && y != INVALID

    /** 同时保存 x 和 y（一次 apply，少一次 IO） */
    fun save(x: Int, y: Int) {
        prefs.edit()
            .putInt(KEY_X, x)
            .putInt(KEY_Y, y)
            .apply()
    }

    companion object {
        private const val PREF_NAME = "floating_pos"
        private const val KEY_X = "x"
        private const val KEY_Y = "y"
        /** 无效值标记——x 或 y 为此值时表示尚未保存过位置 */
        const val INVALID = Int.MIN_VALUE
    }
}
