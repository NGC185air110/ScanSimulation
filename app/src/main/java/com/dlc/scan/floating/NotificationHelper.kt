package com.dlc.scan.floating

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.getSystemService
import com.dlc.scan.MainActivity
import com.dlc.scan.R

/**
 * ## 前台通知构建工具
 *
 * Android 8+ 要求前台 Service 必须显示一条不可滑动清除的通知。
 * 这条通知就是放在状态栏里的那个「悬浮按钮已运行」的提示。
 *
 * ### 设计决策
 * - **IMPORTANCE_LOW**：低优先级，不会响铃/震动，用户几乎无感
 * - **setOngoing(true)**：用户不能右滑清除（清除 = Service 会被杀）
 * - **点击通知打开 App**：通过 PendingIntent 指向 MainActivity
 */
object NotificationHelper {

    /** 通知通道 ID（Android 8+ 必需） */
    const val CHANNEL_ID = "floating_service_channel"
    /** 通知 ID（固定值，用于 update/remove） */
    const val NOTIFICATION_ID = 1001

    /**
     * 确保通知通道已创建。
     * 如果通道已存在，这个方法不做任何事（幂等）。
     */
    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService<NotificationManager>() ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW  // 低优先级 = 无声音/无震动
        ).apply {
            description = context.getString(R.string.notification_channel_description)
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        manager.createNotificationChannel(channel)
    }

    /**
     * 构建一条前台通知。
     * 点击通知跳转到 MainActivity。
     */
    fun build(context: Context): Notification {
        ensureChannel(context)
        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val contentPi = PendingIntent.getActivity(context, 0, openAppIntent, flags)

        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.notification_title))
            .setContentText(context.getString(R.string.notification_text))
            .setOngoing(true)  // 用户不能滑动清除
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(contentPi)
            .setShowWhen(false)
            .build()
    }
}
