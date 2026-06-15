package com.dlc.scan.floating

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * ## 权限与系统设置跳转工具
 *
 * 处理三件事：
 * 1. **悬浮窗特殊权限**（`SYSTEM_ALERT_WINDOW`）— 不能通过运行时权限弹窗获取，
 *    必须跳系统设置页让用户手动打开。用 `ACTION_MANAGE_OVERLAY_PERMISSION`。
 * 2. **通知权限**（Android 13+ `POST_NOTIFICATIONS`）— 标准运行时权限。
 * 3. **厂商自启动/电池优化白名单** — 不同厂商的跳转入口都藏在不同位置，
 *    这里做了一层适配。
 */
object PermissionHelper {

    /** 判断当前是否已获得悬浮窗权限 */
    fun canDrawOverlays(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(context)
        } else {
            true  // API < 23 时 SYSTEM_ALERT_WINDOW 是 install-time 权限
        }
    }

    /** 跳转到「显示在其他应用上层」设置页 */
    fun overlaySettingsIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}")
            )
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
            }
        }
    }

    /** 跳转到电池优化白名单设置 */
    fun batteryOptimizationIntent(context: Context): Intent {
        return Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
        }
    }

    /** 跳转到应用详情页（通用兜底） */
    fun appDetailsIntent(context: Context): Intent {
        return Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
        }
    }

    /**
     * 检测当前设备厂商（基于 `Build.MANUFACTURER` / `Build.BRAND`）。
     * 用于显示不同的自启动引导文案和跳转入口。
     */
    fun detectVendor(): Vendor {
        val manufacturer = Build.MANUFACTURER.lowercase()
        val brand = Build.BRAND.lowercase()
        return when {
            manufacturer.contains("xiaomi") || brand.contains("xiaomi") ||
                manufacturer.contains("redmi") || brand.contains("redmi") -> Vendor.XIAOMI
            manufacturer.contains("huawei") || brand.contains("huawei") ||
                brand.contains("honor") -> Vendor.HUAWEI
            manufacturer.contains("oppo") || brand.contains("oppo") ||
                brand.contains("realme") || brand.contains("oneplus") -> Vendor.OPPO
            manufacturer.contains("vivo") || brand.contains("vivo") ||
                brand.contains("iqoo") -> Vendor.VIVO
            manufacturer.contains("meizu") || brand.contains("meizu") -> Vendor.MEIZU
            manufacturer.contains("samsung") || brand.contains("samsung") -> Vendor.SAMSUNG
            else -> Vendor.STOCK
        }
    }

    /**
     * 尝试获取厂商自启动管理页面的跳转 Intent。
     * 如果厂商的页面不存在（系统版本差异导致类名对不上），
     * 则回退到电池优化设置作为兜底。
     */
    fun vendorAutoStartIntent(context: Context): Intent? {
        val vendor = detectVendor()
        val component = vendor.autoStartComponent ?: return null
        val intent = Intent().apply {
            setComponent(ComponentName(component.first, component.second))
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        return if (canResolve(context, intent)) intent else vendor.fallbackSettingsIntent(context)
    }

    private fun canResolve(context: Context, intent: Intent): Boolean {
        return intent.resolveActivity(context.packageManager) != null
    }

    /**
     * 厂商枚举。
     * 每个厂商包含：
     * - displayName: 显示给用户的中文名
     * - autoStartComponent: 自启动管理 Activity 的 (包名, 类名)，
     *   为 null 表示没有已知入口，主界面只给用户显示「电池优化设置」兜底
     */
    enum class Vendor(val displayName: String, val autoStartComponent: Pair<String, String>?) {
        XIAOMI(
            "小米",
            "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity"
        ),
        HUAWEI(
            "华为",
            "com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
        ),
        OPPO(
            "OPPO",
            "com.coloros.safecenter" to "com.coloros.safecenter.permission.startup.StartupAppListActivity"
        ),
        VIVO(
            "vivo",
            "com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"
        ),
        MEIZU(
            "魅族",
            "com.meizu.safe" to "com.meizu.safe.security.SHOW_APPSEC"
        ),
        SAMSUNG("三星", null),  // 三星的自启动管理位置随 OneUI 版本变化，不做硬编码
        STOCK("原生/类原生", null);  // Pixel / AOSP 等没有自启动管理页

        fun fallbackSettingsIntent(context: Context): Intent {
            return Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:${context.packageName}")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
        }
    }
}
