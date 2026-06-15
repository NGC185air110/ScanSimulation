package com.dlc.scan.demo

import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dlc.scan.R
import com.dlc.scan.floating.BroadcastSender
import com.dlc.scan.ui.theme.ScanSimulationTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * ## 广播接收演示页 — 验证广播发送链路的独立页面
 *
 * ### 作用
 * 不需要另一个 App，就能在本 App 内验证：「用户点发送 → 广播发出 → 接收方收到 data」。
 *
 * ### 工作原理
 * 1. 动态注册 `DemoReceiver`（用 `RECEIVER_EXPORTED`，因为广播是公开的）
 * 2. 每次收到广播，在主线程将 data + 时间戳先入 `records` 列表
 * 3. Compose 自动渲染最新收到的那条 + 历史记录
 *
 * ### 数据流
 * ```
 * 悬浮按钮 → BroadcastSender.send(data)
 *   → DemoReceiver.onReceive
 *     → onReceiveCallback(data, ts)
 *       → records.add(Record(data, ts)) + totalCount++
 *         → Compose UI 刷新
 * ```
 */
class DemoActivity : ComponentActivity() {

    private val records = mutableStateListOf<Record>()
    private val receiver = DemoReceiver()
    private var totalCount by mutableStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // 设置回调：收到广播 → 主线程更新列表
        receiver.onReceiveCallback = { data, ts ->
            runOnUiThread {
                records.add(0, Record(data, ts))
                // 只保留最近 50 条，防止列表太长
                if (records.size > 50) records.removeAt(records.size - 1)
                totalCount += 1
            }
        }

        // 注册广播接收器
        val filter = IntentFilter(BroadcastSender.ACTION_BUTTON_CLICK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Android 14+ 必须显式声明 RECEIVER_EXPORTED
            registerReceiver(receiver, filter, RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(receiver, filter)
        }

        setContent {
            ScanSimulationTheme {
                Scaffold(
                    topBar = { DemoTopBar() }
                ) { padding ->
                    DemoContent(
                        padding = padding,
                        totalCount = totalCount,
                        records = records,
                        onClear = {
                            records.clear()
                            totalCount = 0
                        }
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(receiver)
        } catch (_: IllegalArgumentException) {
            // 有可能已经被反注册了
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DemoTopBar() {
    TopAppBar(
        title = { Text(stringResource(R.string.demo_title)) },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer
        )
    )
}

@Composable
private fun DemoContent(
    padding: PaddingValues,
    totalCount: Int,
    records: List<Record>,
    onClear: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp)
    ) {
        // 接收计数
        Text(
            text = stringResource(R.string.demo_count_label, totalCount),
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(4.dp))
        // 当前监听的 action
        Text(
            text = stringResource(R.string.demo_broadcast_action, BroadcastSender.ACTION_BUTTON_CLICK),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = onClear,
            enabled = records.isNotEmpty()
        ) {
            Text(stringResource(R.string.demo_clear))
        }
        Spacer(Modifier.height(12.dp))
        HorizontalDivider()
        Spacer(Modifier.height(8.dp))

        if (records.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = stringResource(R.string.demo_empty),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 14.sp
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(records, key = { it.timestamp }) { record ->
                    RecordCard(record)
                }
            }
        }
    }
}

/** 单条记录卡片：显示时间和内容 */
@Composable
private fun RecordCard(record: Record) {
    val time = remember(record.timestamp) {
        SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date(record.timestamp))
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(time, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (record.data.isEmpty()) "(空)" else record.data,
                fontSize = 15.sp
            )
        }
    }
}

@Composable
private fun stringResource(id: Int, vararg formatArgs: Any): String {
    return androidx.compose.ui.res.stringResource(id, *formatArgs)
}

/** 一条广播记录 */
private data class Record(
    val data: String,
    val timestamp: Long
)
