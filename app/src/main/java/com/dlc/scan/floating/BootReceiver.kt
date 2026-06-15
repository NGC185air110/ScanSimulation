package com.dlc.scan.floating

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * ## 开机 / 更新 / 报警自启接收器
 *
 * 监听系统事件，在以下时机尝试启动 FloatingService：
 * - 设备开机完成（`BOOT_COMPLETED`）
 * - 系统快速启动完成（`QUICKBOOT_POWERON`，部分 HTC/LG 设备）
 * - 本 App 更新后（`MY_PACKAGE_REPLACED` / `PACKAGE_REPLACED`）
 * - Service 被杀后的 1 秒自启闹钟（`ACTION_RESTART_TRIGGER`）
 *
 * ### 注意事项
 * - 需要 `RECEIVE_BOOT_COMPLETED` 权限（已在 Manifest 声明）
 * - 开机自启在国产 ROM 上大概率被拦截，需要用户在「自启动管理」里手动加白名单
 * - 如果悬浮窗权限（SYSTEM_ALERT_WINDOW）没有被授予 → 跳过（没有悬浮窗权限启动 Service 也没用）
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        Log.i(TAG, "onReceive action=$action")

        if (!shouldStartForAction(action)) return

        // 没有悬浮窗权限就没必要启动 Service（Service 内部也会因为 addView 失败而 crash）
        if (!PermissionHelper.canDrawOverlays(context)) {
            Log.w(TAG, "Overlay permission not granted, skip start")
            return
        }

        // 已经运行了就不要重复启动
        if (isServiceRunning(context)) {
            Log.i(TAG, "Service already running, skip start")
            return
        }

        try {
            FloatingService.start(context)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start service from receiver", t)
        }
    }

    /** 判断当前收到的 action 是否属于"应该启动服务"的那一类 */
    private fun shouldStartForAction(action: String): Boolean {
        return when (action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON",
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_PACKAGE_REPLACED,
            FloatingService.ACTION_RESTART_TRIGGER -> true
            else -> false
        }
    }

    /**
     * 检查 FloatingService 是否正在运行。
     * getRunningServices 在 API 21+ 被标记为 deprecated，
     * 但对 own-process services 仍然有效。
     */
    private fun isServiceRunning(context: Context): Boolean {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        @Suppress("DEPRECATION")
        return manager.getRunningServices(Int.MAX_VALUE).any {
            it.service.className == FloatingService::class.java.name
        }
    }

    companion object {
        private const val TAG = "BootReceiver"
    }
}
