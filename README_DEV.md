# ScanSimulation — 悬浮发送按钮 | 技术文档

> 一个**纯原生 Android + Jetpack Compose** 的全局悬浮窗应用。
> 用户长按弹出输入框，输入后点击绿色按钮即可通过 Android 广播（Broadcast）将数据发送给其他 App。
> 适配手机、模拟器、PDA 等设备。

---

## 1. 项目概述

### 一句话说清

在屏幕最上层画一个**可拖拽的绿色圆形按钮**，长按弹出文本框、输入内容、点击发送 → 通过系统广播发给目标 App。

### 设备支持

| 设备类型 | 屏幕尺寸 | Android 版本 | 备注 |
|----------|----------|--------------|------|
| 手机 | 5-7 英寸 | 7-15 | 全功能场景 |
| 模拟器 | 任意 | 任意 | 开发/测试 |
| PDA | 4-5 英寸 | 9-13 | 无物理扫描键时替代手输 |

### minSdk / targetSdk

```
minSdk     = 24 (Android 7.0)
targetSdk  = 36
compileSdk = 36
```

---

## 2. 技术栈

| 技术 | 用途 |
|------|------|
| Kotlin 2.2.10 | 主语言 |
| Jetpack Compose (BOM 2026.02.01) | 浮窗 UI + 主界面 UI |
| Material 3 | UI 组件 |
| AndroidX Lifecycle 2.6.1 | LifecycleOwner 自建 |
| AndroidX SavedState 1.2.1 | SavedStateRegistryOwner |
| AndroidX ViewModel 2.6.1 | ViewModelStoreOwner |
| Android 系统 WindowManager | 悬浮窗窗口管理 |
| Android 系统 Broadcast | 跨 App 数据传递 |
| Android 系统 ForegroundService | 后台保活 |

**零第三方库**，全部使用 AndroidX / Android SDK 原生 API。

---

## 3. 架构总览

### 组件图

```
                         ┌────────────────────┐
                         │   MainActivity     │  ← 设置入口：授权 + 启停
                         └────────┬───────────┘
                                  │ startService / stopService
                                  ▼
                         ┌────────────────────┐
                         │  FloatingService   │  ← 前台服务 + 悬浮窗宿主
                         │                    │
                         │  ┌──────────────┐  │
                         │  │ OnTouchListener│ │  ← 拖拽/长按/短按（rawX/Y）
                         │  └──────────────┘  │
                         │  ┌──────────────┐  │
                         │  │  ComposeView  │  │  ← 绿色按钮 + EditText
                         │  │   (Compose)   │  │
                         │  └──────────────┘  │
                         └────────┬───────────┘
                                  │ sendBroadcast(data)
                                  ▼
                         ┌────────────────────┐
                         │   Broadcast 广播    │  ← 系统级，任意 App 可接收
                         └────────┬───────────┘
                                  │
                  ┌───────────────┼───────────────┐
                  ▼                               ▼
         ┌──────────────┐               ┌──────────────┐
         │  目标 App     │               │  DemoActivity │  ← 本 App 内的测试页
         │  (其他软件)    │               │  (演示用)      │
         └──────────────┘               └──────────────┘
```

### 数据流

```
用户触摸 → OnTouchListener → 判断手势类型
  ├── 拖拽 → rawX/Y 算新位置 → updateViewLayout
  ├── 长按 → 切换 isEditing → flagObserverJob 切换焦点标志
  └── 短按 → sendTrigger++ → LaunchedEffect → onSend(text) → sendBroadcast
```

---

## 4. 手势实现（核心技术难点）

### 4.1 为什么不用 Compose 的 `pointerInput`？

Compose 的 `pointerInput` 接触事件 delta 是基于 **view-relative 坐标系**的（"(0,0) = View 左上角"）。当通过 `WindowManager.updateViewLayout()` 移动 View 在屏幕上的位置时，view-relative 坐标系随之改变，导致**同一个手指的屏幕位置，在不同帧被换算成不同的 view-relative 值**。

这形成正反馈震荡：

```
帧 1：View(100,100) → touch viewRel=(50,0) → delta=5 → View 移到 (105,100)
帧 2：View(105,100) → touch viewRel=(50,0) → delta=0 → 不动
帧 3：View(105,100) → touch viewRel=(55,0) → delta=5 → View 移到 (110,100)
```

在高刷设备上，`updateViewLayout` 的 IPC 延迟（vsync relayout）与 touch 事件异步，导致 view-relative 坐标系在**新值和旧值之间"漂移"**，连续 touch 事件的 delta 计算出现反向错误 → 按钮左右跳动，且越拖跳越大。

### 4.2 解决方案：OnTouchListener + `MotionEvent.rawX/rawY`

**`MotionEvent.rawX/rawY` 是屏幕物理像素坐标，View 移动不影响这个值。**

拖动公式：
```
newViewX = gestureStartViewX + (fingerCurrentRawX - fingerStartRawX)
newViewY = gestureStartViewY + (fingerCurrentRawY - fingerStartRawY)
```

四个值都在 `ACTION_DOWN` 时记录一次，全程不变，只有 `fingerCurrentRawX/Y` 随手指移动变化。
→ 无论 View 移动多少次、移动了多少距离，公式算出来的位置永远准确。

```kotlin
// FloatingService.kt: touchListener — ACTION_MOVE
if (isDragging) {
    // 核心公式：起点位置 + (手指当前屏幕坐标 - 手指起点屏幕坐标)
    val newX = gestureStartViewX + (event.rawX - gestureStartRawX).toInt()
    val newY = gestureStartViewY + (event.rawY - gestureStartRawY).toInt()
    val (clampedX, clampedY) = limitPosition(newX, newY)
    params.x = clampedX
    params.y = clampedY
    windowManager.updateViewLayout(composeView, params)
    return@OnTouchListener true
}
```

### 4.3 手势三态决策树

```
ACTION_DOWN
  │ 记录 startRawX/Y, startViewX/Y, startTime
  │ return false（不消费，Compose 也能收到 → BasicTextField 焦点正常）
  │
  ├─ ACTION_MOVE(没拖动)
  │    │ 手指移动 < touchSlop → return false（忽略微小移动）
  │    │ 手指移动 ≥ touchSlop → isDragging = true（进入拖动模式）
  │    │
  ├─ ACTION_MOVE(拖动中)
  │    │ rawX/Y 公式算位置 → updateViewLayout → return true
  │    │
  └─ ACTION_UP
       ├─ 拖动中 → 保存位置 → return true
       ├─ 长按(≥500ms) → 切换编辑框 → return true
       ├─ 编辑框区域短按 → return false（给 Compose 的 BasicTextField 处理聚焦）
       └─ 按钮区域短按 → sendTrigger++ → return true（驱动 Compose 发广播）
```

### 4.4 拖动边界保护

```kotlin
private fun computeBounds(): Pair<Int, Int> {
    maxX = 屏幕宽 - view宽   // 右边缘不能超出
    maxY = 屏幕高 - view高   // 下边缘不能超出
}
// 使用:
currentX = newX.coerceIn(0, maxX)
```

view 宽在编辑模式时变大（多了 220dp 输入框 + 6dp spacer）。

### 4.5 编辑框命中区判断

编辑框和按钮的像素位置在 Compose 中是固定的布局结构：
```
Row(6dp padding)
├── EditText(220dp) + Spacer(6dp)  ← isTapOnEditText 判断这个区域
└── GreenButton(52dp)
```

```kotlin
private fun isTapOnEditText(touchX: Float): Boolean {
    if (!isEditing) return false
    val editEnd = paddingLeft + editWidth + spacer
    return touchX in paddingLeft..editEnd
}
```

---

## 5. Compose 实现

### 5.1 浮窗 UI 结构

`FloatingContent.kt` 的核心结构：

```kotlin
Row(白色圆角背景 + 阴影) {
    AnimatedVisibility(visible = isEditing) {
        Row {
            BasicTextField(220dp, 44dp, 占位文字"输入要发送的内容")
            Spacer(6dp)
        }
    }
    Box(52dp, 绿色 #00C853, Send 图标)
}
```

### 5.2 ComposeView 需要手动自建 LifecycleOwner

`ComposeView` 如果是直接 `WindowManager.addView()` 而非放在 Activity 中，ViewTree 里没有 LifecycleOwner / ViewModelStoreOwner / SavedStateRegistryOwner。

这三个 Owner 是 Compose 内部硬依赖——缺任何一个都会 crash：

| Owner | 作用 | 缺失时的错误 |
|-------|------|-------------|
| LifecycleOwner | 驱动 recomposition 生命周期 | `ViewTreeLifecycleOwner not found` |
| ViewModelStoreOwner | `viewModel()` 函数 | 本 App 未用，但加上防未来需求 |
| SavedStateRegistryOwner | `rememberSaveable` 恢复 | `ViewTreeSavedStateRegistryOwner not found` |

解决方案：`FloatingLifecycleOwner` 类同时实现三个接口，用 `View.setViewTree*Owner()` 挂载到 ComposeView 上。

### 5.3 sendTrigger 通知模式

Compose 内部**没有绑任何手势检测器**（没有 `pointerInput` / `clickable` / `detectTapGestures`）。所有手势由 OnTouchListener 处理。

当 OnTouchListener 判定为"短按按钮"时，自增 `sendTrigger`（一个 `MutableState<Int>`）：

```kotlin
// FloatingService
sendTrigger.value++

// FloatingContent — 观察值变化 → 发广播
LaunchedEffect(sendTrigger.value) {
    if (sendTrigger.value > 0) {
        onSend(text)       // 回调 → BroadcastSender.send(data)
        if (isEditing) text = ""  // 发送后清空
    }
}
```

### 5.4 编辑框焦点与窗口 FLAG_NOT_FOCUSABLE 的配合

悬浮窗默认加了 `FLAG_NOT_FOCUSABLE`（不抢系统焦点 → 不影响其他 App）。
但编辑框需要获得焦点才能弹出键盘。

通过 `flagObserverJob`（`snapshotFlow { isEditing }`）动态切换：
```kotlin
// isEditing = true  → 去掉 FLAG_NOT_FOCUSABLE → 编辑框能拿焦点 → 键盘弹出
// isEditing = false → 加回 FLAG_NOT_FOCUSABLE → 不影响其他 App
```

同时在 Compose 内部用 `LaunchedEffect(isEditing)` 做 80ms 延迟后才 `requestFocus()`，
确保 WindowManager flag 更新先生效。

---

## 6. 广播机制

### 6.1 发送端

```kotlin
object BroadcastSender {
    const val ACTION = "com.honeywell.decode.intent.action.EDIT_DATA"
    const val EXTRA_DATA = "data"
    const val EXTRA_TIMESTAMP = "timestamp"

    fun send(context: Context, data: String) {
        val intent = Intent(ACTION).apply {
            putExtra(EXTRA_DATA, data)
            putExtra(EXTRA_TIMESTAMP, System.currentTimeMillis())
        }
        context.sendBroadcast(intent)
    }
}
```

### 6.2 接收端（其他 App 中）

```kotlin
class MyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != "com.honeywell.decode.intent.action.EDIT_DATA") return
        val data = intent.getStringExtra("data") ?: ""
        // 处理 data...
    }
}

// 注册（Android 14+ 必须显式声明 RECEIVER_EXPORTED）
registerReceiver(
    receiver,
    IntentFilter("com.honeywell.decode.intent.action.EDIT_DATA"),
    RECEIVER_EXPORTED
)
```

### 6.3 本 App 内的演示

`DemoActivity` 动态注册 `DemoReceiver`，实时显示收到的 data + 时间戳。
验证链路：悬浮按钮发送 → DemoActivity 显示 → 确认广播正常发出。

---

## 7. 权限与保活

### 7.1 SYSTEM_ALERT_WINDOW（悬浮窗特殊权限）

- **不是**标准运行时权限，不能用 `ActivityResultContracts.RequestPermission`
- 必须跳系统设置页：`ACTION_MANAGE_OVERLAY_PERMISSION`
- 用户拒绝后 Service 无法启动（因为没有权限 `addView` 会崩溃）

### 7.2 POST_NOTIFICATIONS（Android 13+ 通知权限）

- 标准运行时权限，用 `requestPermission("android.permission.POST_NOTIFICATIONS")`
- 前台 Service 必须显示通知，但通知权限不是启动前台 Service 的硬前置条件

### 7.3 前台 Service（Android 14+ 必须声明 `foregroundServiceType`）

- Android 10+：`startForeground(id, notif, FOREGROUND_SERVICE_TYPE_SPECIAL_USE)`
- Android 14+：Manifest 必须声明 `android:foregroundServiceType="specialUse"`
- Play Store 上架：还需要 `<property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" android:value="..." />`

### 7.4 保活四层策略

| 层级 | 手段 | 说明 |
|------|------|------|
| 1 | 前台 Service（`startForeground`） | 通知栏持续显示 + Service 优先级提高 |
| 2 | `START_STICKY` + 被杀后自启 | Service 被 kill 后系统重建 |
| 3 | `BootReceiver`（开机/更新/1秒闹钟） | 覆盖冷启动和异常退出 |
| 4 | 厂商自启动引导页面 | 帮助用户给小米/华为/OPPO/Vivo 加白名单 |

**注意**：国产 ROM 的保活无法 100% 保证，四层策略尽量覆盖大部分场景。

### 7.5 厂商白名单跳转

| 厂商 | 自启动管理页 Activity |
|------|----------------------|
| 小米 | `com.miui.securitycenter` / `AutoStartManagementActivity` |
| 华为 | `com.huawei.systemmanager` / `StartupNormalAppListActivity` |
| OPPO | `com.coloros.safecenter` / `StartupAppListActivity` |
| Vivo | `com.vivo.permissionmanager` / `BgStartUpManagerActivity` |
| 三星 | 无固定入口 → 跳电池优化设置兜底 |
| 原生/类原生 | 跳电池优化设置 |

---

## 8. 目录结构

```
app/src/main/java/com/dlc/scan/
│
├── MainActivity.kt                    # [设置主页] 权限引导、启停服务、测试入口
│
├── floating/                          # 【核心包】悬浮窗全部逻辑
│   ├── FloatingService.kt             # 前台 Service + WindowManager + OnTouchListener
│   ├── BroadcastSender.kt             # 广播发送封装（action/extra 常量 + send 方法）
│   ├── NotificationHelper.kt          # 前台通知构建（低优先级、ongoing、不可滑动）
│   ├── PermissionHelper.kt            # 悬浮窗/通知权限工具 + 厂商检测 + 自启动跳转
│   ├── WindowPosition.kt              # 拖拽位置 SharedPreferences 持久化
│   ├── BootReceiver.kt                # 开机/更新/自启闹钟接收器
│   ├── SelfRestartReceiver.kt         # 亮屏/解锁自检接收器
│   ├── FloatingLifecycleOwner.kt      # 自建三个 Owner（给 WindowManager 上的 ComposeView）
│   └── ui/
│       ├── FloatingContent.kt         # Compose 浮窗 UI（绿色按钮 + 编辑框 + sendTrigger）
│       └── ContainerState.kt          # 附着在 FloatingContent.kt 中的 data class
│
├── demo/                              # 【演示包】本 App 内广播接收验证
│   ├── DemoActivity.kt                # 接收演示页面
│   └── DemoReceiver.kt                # 动态注册的广播接收器
│
└── ui/theme/                          # Compose 主题（初始化模板保留）
    ├── Color.kt / Theme.kt / Type.kt

app/src/main/res/
├── values/strings.xml                 # 所有 UI 文案
├── values/colors.xml                  # 绿色按钮颜色常量
└── drawable/
    ├── ic_send.xml                    # 发送图标（vector）
    └── ic_notification.xml            # 通知图标
```

---

## 9. 常见问题

### Q1：怎么改按钮颜色？
修改 `FloatingContent.kt` 中绿色背景色：
```kotlin
.background(color = Color(0xFF00C853), ...)  // 改为你需要的颜色
```

### Q2：怎么改广播 action？
修改 `BroadcastSender.kt` 的常量：
```kotlin
const val ACTION_BUTTON_CLICK = "com.yourcompany.yourapp.YOUR_ACTION"
```

### Q3：怎么让特定 App 才收到广播？
在 `BroadcastSender.send()` 中加 `setPackage()`：
```kotlin
intent.setPackage("com.target.package")  // 只有这个包名的 App 能收到
```

### Q4：怎么修改按钮大小？
修改 `FloatingContent.kt` 中 `.size(52.dp)` 的值，同时调整 `computeBounds` 中的 `viewSizeDp`。

### Q5：想加「自动发送心跳」怎么办？
不改代码逻辑，可以在 `FloatingService.onCreate` 里加一个 `serviceScope.launch { while (true) { delay(间隔); BroadcastSender.send(this@FloatingService, 内容) } }`。

### Q6：在 PDA 上运行没反应？
1. 确认「显示在其他应用上层」权限已授予
2. 确认通知权限（Android 13+）
3. 在厂商自启动管理中加白名单
4. 重启设备试一次

### Q7：编辑框焦点拿不到，键盘不弹？
1. 确认长按了按钮区域（非编辑框区域）弹出编辑框
2. 编辑框弹出后，轻点编辑框内部（OnTouchListener 会判断命中区，短按编辑框透传给 Compose）
3. 如果键盘还是不弹 → 检查设备是否禁用了 IME

---

## 10. 编译与安装

```bash
# 编译 debug APK
./gradlew :app:assembleDebug

# 安装到设备
adb install -r app/build/outputs/apk/debug/app-debug.apk

# 查看广播 log
adb logcat -s BroadcastSender:I DemoReceiver:*
```
