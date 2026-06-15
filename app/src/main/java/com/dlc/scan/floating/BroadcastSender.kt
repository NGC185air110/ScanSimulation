package com.dlc.scan.floating

import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * ## 广播发送器
 *
 * 把用户输入的数据通过 Android 系统广播（Broadcast）发给其他 App。
 * 接收方只需要注册一个监听相同 action 的 BroadcastReceiver。
 *
 * ### 接收方示例（其他 App 中）
 * ```kotlin
 * class MyReceiver : BroadcastReceiver() {
 *     override fun onReceive(context: Context, intent: Intent) {
 *         if (intent.action == "com.honeywell.decode.intent.action.EDIT_DATA") {
 *             val data = intent.getStringExtra("data") ?: ""
 *             // 处理收到的数据
 *         }
 *     }
 * }
 *
 * // 注册（Android 14+ 必须显式声明 RECEIVER_EXPORTED）
 * registerReceiver(receiver, IntentFilter("com.honeywell.decode.intent.action.EDIT_DATA"), RECEIVER_EXPORTED)
 * ```
 */
object BroadcastSender {

    private const val TAG = "BroadcastSender"

    /**
     * 广播的 action 名称。
     *
     * 此处使用 Honeywell PDA 数据采集 SDK 的标准 EditData action，
     * 这样支持 Honeywell 设备的业务 App 可以直接收到，无需额外配置。
     * 如果你需要改成自己的 action（如 `com.your.app.SCAN_DATA`），只改这一行即可。
     */
    const val ACTION_BUTTON_CLICK = "com.honeywell.decode.intent.action.EDIT_DATA"

    /** 广播中携带的数据 key，接收方用 `getStringExtra("data")` 取出 */
    const val EXTRA_DATA = "data"

    /** 广播中携带的时间戳 key（unixtime 毫秒），用于接收方判断时效 */
    const val EXTRA_TIMESTAMP = "timestamp"

    /**
     * 发送一条公开广播。
     * @param context 上下文（Service 或 Activity 都可以）
     * @param data   要发送的文本数据（用户输入的内容）
     */
    fun send(context: Context, data: String) {
        val intent = Intent(ACTION_BUTTON_CLICK).apply {
            putExtra(EXTRA_DATA, data)
            putExtra(EXTRA_TIMESTAMP, System.currentTimeMillis())
        }
        try {
            context.sendBroadcast(intent)
            Log.i(TAG, "Broadcast sent: data='$data' len=${data.length}")
        } catch (e: Exception) {
            Log.e(TAG, "sendBroadcast failed", e)
        }
    }
}
