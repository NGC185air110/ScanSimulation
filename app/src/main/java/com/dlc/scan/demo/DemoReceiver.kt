package com.dlc.scan.demo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.dlc.scan.floating.BroadcastSender

/**
 * ## 广播接收器（Demo 用）
 *
 * 动态注册在当前 App 内部，专门用于验证广播发送链路。
 * 生产环境中，接收方是其他 App 内的 BroadcastReceiver。
 *
 * ### 使用方式
 * 在 Activity 中 `registerReceiver(receiver, filter, RECEIVER_EXPORTED)`，
 * 在 `onDestroy` 中 `unregisterReceiver`。
 *
 * ### 回调设计
 * 通过 `onReceiveCallback` lambda 把接收到的数据 + 时间戳传回 Activity，
 * 由 Activity 更新 Compose UI 显示。
 */
class DemoReceiver : BroadcastReceiver() {

    var onReceiveCallback: ((String, Long) -> Unit)? = null

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BroadcastSender.ACTION_BUTTON_CLICK) return
        val data = intent.getStringExtra(BroadcastSender.EXTRA_DATA) ?: ""
        val ts = intent.getLongExtra(BroadcastSender.EXTRA_TIMESTAMP, System.currentTimeMillis())
        onReceiveCallback?.invoke(data, ts)
    }
}
