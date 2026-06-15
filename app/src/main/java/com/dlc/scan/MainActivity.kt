package com.dlc.scan

import android.Manifest
import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.dlc.scan.demo.DemoActivity
import com.dlc.scan.floating.FloatingService
import com.dlc.scan.floating.PermissionHelper
import com.dlc.scan.ui.theme.ScanSimulationTheme

/**
 * ## 主界面 — App 的设置与启动入口
 *
 * ### 界面结构（从上到下）
 * - TopAppBar：「悬浮发送按钮」
 * - 悬浮窗权限状态卡片 → 点击跳系统设置授予权限
 * - 通知权限状态卡片 → 点击触发运行时权限弹窗（Android 13+）
 * - 服务状态卡片 → 启动 / 停止悬浮窗
 * - 厂商后台保活引导卡片
 * -「广播接收演示」按钮 → 打开 DemoActivity
 * -「电池优化设置」按钮
 *
 * ### 权限引导流程
 * 1. 用户首次打开 App → 所有状态红点
 * 2. 点击「悬浮窗权限」→ 跳系统设置 → 授权后返回 → LaunchedEffect 刷新状态
 * 3. 点击「通知权限」→ 系统弹窗 → 授权后状态变绿
 * 4. 点击「启动悬浮按钮」→ 调用 FloatingService.start(useDefault=true)
 *    → 绿色按钮出现在屏幕正中心
 */
class MainActivity : ComponentActivity() {

    // 当页面恢复或收到系统事件时自增，触发所有状态重新查询
    private var refreshTrigger by mutableStateOf(0)

    private val refreshReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            refreshTrigger++
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ScanSimulationTheme {
                Scaffold(
                    topBar = { MainTopBar() }
                ) { padding ->
                    MainContent(
                        padding = padding,
                        refreshTrigger = refreshTrigger
                    )
                }
            }
        }
    }

    // 每次回来刷新一下状态（用户可能刚从设置页授权回来）
    override fun onResume() {
        super.onResume()
        refreshTrigger++
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(refreshReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(refreshReceiver, filter)
        }
    }

    override fun onPause() {
        super.onPause()
        try {
            unregisterReceiver(refreshReceiver)
        } catch (_: IllegalArgumentException) {
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainTopBar() {
    TopAppBar(
        title = { Text(stringResource(R.string.main_title)) },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer
        )
    )
}

/**
 * 主界面内容——用 `remember(refreshTrigger)` + `LaunchedEffect(refreshTrigger)`
 * 保证从系统设置页返回后状态会刷新。
 */
@Composable
private fun MainContent(
    padding: PaddingValues,
    refreshTrigger: Int
) {
    val context = LocalContext.current
    var overlayGranted by remember(refreshTrigger) {
        mutableStateOf(PermissionHelper.canDrawOverlays(context))
    }
    var notifGranted by remember(refreshTrigger) {
        mutableStateOf(hasNotificationPermission(context))
    }
    var serviceRunning by remember(refreshTrigger) {
        mutableStateOf(isServiceRunning(context))
    }

    // 每次 refreshTrigger 变化时重新查一遍真实状态
    LaunchedEffect(refreshTrigger) {
        overlayGranted = PermissionHelper.canDrawOverlays(context)
        notifGranted = hasNotificationPermission(context)
        serviceRunning = isServiceRunning(context)
    }

    // 悬浮窗权限跳转（StartActivityForResult，因为需要从系统设置返回）
    val overlayLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        overlayGranted = PermissionHelper.canDrawOverlays(context)
    }

    // 通知权限弹窗
    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        notifGranted = granted || hasNotificationPermission(context)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        StatusCard(
            title = stringResource(R.string.status_overlay_granted),
            granted = overlayGranted,
            actionLabel = stringResource(R.string.action_grant_overlay)
        ) {
            overlayLauncher.launch(PermissionHelper.overlaySettingsIntent(context))
        }
        StatusCard(
            title = stringResource(R.string.status_notification_granted),
            granted = notifGranted,
            actionLabel = stringResource(R.string.action_grant_notification),
            showButton = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        // 启动 / 停止按钮
        ServiceStatusCard(
            running = serviceRunning,
            canStart = overlayGranted,  // 悬浮窗权限未授予时禁用启动
            onStart = {
                FloatingService.start(context, useDefault = true)
                serviceRunning = true
            },
            onStop = {
                FloatingService.stop(context)
                serviceRunning = false
            }
        )
        // 厂商自启动引导
        VendorHintCard()

        // 「广播接收演示」→ DemoActivity
        Button(
            onClick = {
                context.startActivity(Intent(context, DemoActivity::class.java))
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.action_open_demo))
        }

        // 电池优化设置（防后台被杀）
        OutlinedButton(
            onClick = {
                runCatching {
                    overlayLauncher.launch(
                        PermissionHelper.batteryOptimizationIntent(context)
                    )
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.action_open_battery_optimization))
        }

        Spacer(Modifier.height(8.dp))
    }
}

/** 权限/状态卡片：左边绿/红圆点 + 状态文字 + 右边操作按钮 */
@Composable
private fun StatusCard(
    title: String,
    granted: Boolean,
    actionLabel: String,
    showButton: Boolean = true,
    onAction: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(12.dp)
                    .background(
                        color = if (granted) Color(0xFF00C853) else Color(0xFFB00020),
                        shape = CircleShape
                    )
            )
            Spacer(Modifier.size(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title.replace(Regex("：.*"), ""),
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = if (granted) "已授权" else "未授权",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            if (showButton) {
                OutlinedButton(onClick = onAction) {
                    Text(actionLabel)
                }
            }
        }
    }
}

/** 服务启停卡片：「运行中」显示停止按钮 / 「未运行」显示启动按钮 */
@Composable
private fun ServiceStatusCard(
    running: Boolean,
    canStart: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier.size(12.dp)
                        .background(
                            color = if (running) Color(0xFF00C853) else Color(0xFFB00020),
                            shape = CircleShape
                        )
                )
                Spacer(Modifier.size(12.dp))
                Column {
                    Text("服务状态", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        text = if (running) "运行中" else "未运行",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            if (running) {
                OutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.action_stop_service))
                }
            } else {
                Button(onClick = onStart, enabled = canStart, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.action_start_service))
                }
                if (!canStart) {
                    Spacer(Modifier.height(8.dp))
                    Text("请先授权悬浮窗权限", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

/** 厂商自启动引导——检测到厂商后显示对应入口 */
@Composable
private fun VendorHintCard() {
    val context = LocalContext.current
    val vendor = remember { PermissionHelper.detectVendor() }
    val autoStartIntent = remember { PermissionHelper.vendorAutoStartIntent(context) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp)
        ) {
            Text(
                text = stringResource(R.string.vendor_auto_start_hint, vendor.displayName),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = {
                    autoStartIntent?.let { runCatching { context.startActivity(it) } }
                },
                enabled = autoStartIntent != null,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.action_open_vendor_settings))
            }
        }
    }
}

/** 判断通知权限（Android 13+） */
private fun hasNotificationPermission(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
    return ContextCompat.checkSelfPermission(
        context, Manifest.permission.POST_NOTIFICATIONS
    ) == PackageManager.PERMISSION_GRANTED
}

/** 判断 FloatingService 是否正在运行 */
private fun isServiceRunning(context: Context): Boolean {
    val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
    @Suppress("DEPRECATION")
    return manager.getRunningServices(Int.MAX_VALUE).any {
        it.service.className == FloatingService::class.java.name
    }
}
