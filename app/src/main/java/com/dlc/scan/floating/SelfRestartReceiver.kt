package com.dlc.scan.floating

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * ## 屏幕事件自检接收器
 *
 * 监听 SCREEN_ON（亮屏）和 USER_PRESENT（解锁），
 * 如果这时候 Service 已经挂了就重新启动。
 *
 * 这是一个 lightweight 的"兜底保活"：
 * - BootReceiver 覆盖开机 + 更新
 * - SelfRestartReceiver 覆盖用户日常使用中 Service 被杀的场景
 * - 都不是 100% 可靠（ROM 可能连 Broadcast 都拦截），但多一层总是好的
 *
 * ### 注册时机
 * 这个接收器在 Manifest 中静态注册 `android:exported="false"`，
 * 省去动态 register/unregister 的麻烦，也避免了 Activity 暂停时 receiver 丢失。
 * 但由于 Android 8+ 限制后台广播，部分 action 可能收不到——
 * 所以它只是一个辅助手段，核心保活还是前台 Service。
 */
class SelfRestartReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_SCREEN_ON && action != Intent.ACTION_USER_PRESENT) return
        if (!PermissionHelper.canDrawOverlays(context)) return
        if (isServiceRunning(context)) return
        try {
            FloatingService.start(context)
            Log.i(TAG, "Restarted on $action")
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to restart on $action", t)
        }
    }

    private fun isServiceRunning(context: Context): Boolean {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        @Suppress("DEPRECATION")
        return manager.getRunningServices(Int.MAX_VALUE).any {
            it.service.className == FloatingService::class.java.name
        }
    }

    companion object {
        private const val TAG = "SelfRestartReceiver"
    }
}
