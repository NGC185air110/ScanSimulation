package com.dlc.scan.floating

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.ComposeView
import com.dlc.scan.floating.ui.ContainerState
import com.dlc.scan.floating.ui.FloatingContent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * ## 悬浮窗前台服务 — 整个 App 的核心
 *
 * ### 一句话概括
 * 在屏幕最上层画一个 Compose UI（绿色按钮 + 可选的输入框），
 * 用户拖拽移动它、长按弹出输入框、短按发送广播给其他 App。
 *
 * ### 为什么要用前台服务而不是 Activity？
 * - Activity 按 Home 键就不可见，悬浮窗必须画在所有 App 上方
 * - `WindowManager.addView()` 需要 `SYSTEM_ALERT_WINDOW` 特殊权限
 * - 前台 Service 有持久通知，降低被系统杀掉的概率
 *
 * ### 核心技术难点：为什么不用 Compose 的 pointerInput 做拖拽？
 * Compose 的 `pointerInput` 接触事件坐标是 view-relative（相对 View 左上角）。
 * 当我们通过 `WindowManager.updateViewLayout()` 移动 View 的屏幕位置时，
 * view-relative 坐标系随之改变——这导致同一个屏幕上手指位置，
 * 在不同 frame 被换算成不同的 view-relative 值，delta 计算形成正反馈震荡。
 *
 * **解决方案**：OnTouchListener + `MotionEvent.rawX/rawY`。
 * rawX/rawY 是屏幕物理坐标，永远不会因为 View 移动而改变，
 * 因此 `新位置 = 拖拽起点位置 + (手指当前位置 - 手指起点位置)` 这个公式永远准确。
 *
 * ### 生命周期
 * ```
 * MainActivity 点击「启动」
 *   → FloatingService.start(useDefault=true)
 *     → onCreate: 初始化位置、创建 ComposeView、添加到 WindowManager
 *     → onStartCommand: 返回 START_STICKY（被杀自动重启）
 *   → 用户拖拽 / 长按 / 短按 → OnTouchListener 处理
 *   → MainActivity 点击「停止」
 *     → FloatingService.stop()
 *       → stopService() → onDestroy: 移除 View、释放资源
 * ```
 */
class FloatingService : Service() {

    // ==================== Compose 状态（与浮动 UI 共享） ====================

    /** 浮窗 UI 的状态：目前只包含 isEditing（输入框是否可见） */
    private val containerState = mutableStateOf(ContainerState())

    // ==================== WindowManager 相关 ====================

    /** 系统窗口管理器，用于添加/移除/更新悬浮窗 */
    private var windowManager: WindowManager? = null
    /** 悬浮窗的根 View，里面运行 Compose UI */
    private var composeView: ComposeView? = null
    /** ComposeView 脱离 Activity 需要手动提供的生命周期宿主 */
    private var lifecycleOwner: FloatingLifecycleOwner? = null
    /** 浮窗位置持久化（SharedPreferences），重启后恢复上次位置 */
    private lateinit var positionStore: WindowPosition

    // ==================== 协程 ====================

    /** Service 生命周期内复用的协程作用域 */
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** 监听 isEditing 变化 → 动态切换窗口焦点标志的协程 */
    private var flagObserverJob: Job? = null

    // ==================== 手势状态（OnTouchListener 使用的原始触摸数据） ====================

    // 一次触摸手势的起点（屏幕绝对坐标，永不变）
    private var gestureStartRawX: Int = 0
    private var gestureStartRawY: Int = 0
    // 一次触摸手势开始时 View 在屏幕上的位置
    private var gestureStartViewX: Int = 0
    private var gestureStartViewY: Int = 0
    // 一次触摸手势的开始时间（用于判断长按）
    private var gestureStartTime: Long = 0
    // 当前触摸序列是否已经进入拖拽模式
    private var isDragging: Boolean = false
    // 短按触发器——OnTouchListener 收到短按时自增，驱动 Compose 侧发送广播
    private val sendTrigger = mutableStateOf(0)

    // 系统阈值：多远的移动才算"拖拽"（不同设备密度不同）
    private val touchSlopPx by lazy { ViewConfiguration.get(this).scaledTouchSlop.toFloat() }
    // 系统阈值：多长时间的按住才算"长按"
    private val longPressTimeoutMs by lazy { ViewConfiguration.getLongPressTimeout().toLong() }

    // ==================== 保活控制 ====================

    @Volatile
    private var stoppingVoluntarily = stoppingVoluntarilyStatic

    /** 窗口参数——width/height = WRAP_CONTENT 自适应 Compose 内容 */
    private lateinit var params: WindowManager.LayoutParams

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stoppingVoluntarily = stoppingVoluntarilyStatic
        // START_STICKY：Service 被杀后系统自动重新创建
        return START_STICKY
    }

    // =================================================================
    // 区域 A：onCreate — 初始化窗口、ComposeView、前台通知、手势监听
    // =================================================================

    override fun onCreate() {
        super.onCreate()
        positionStore = WindowPosition(this)
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        windowManager = wm

        // --- 1. 确定初始位置 ---
        // 如果是用户主动点击「启动」→ 用屏幕正中心
        // 如果是系统重建（被杀了自动重启）→ 恢复上次保存的位置
        val defaultX = computeDefaultX()
        val defaultY = computeDefaultY()
        val useDefault = useDefaultPositionStatic
        val initialX = if (useDefault || !positionStore.isInitialized()) defaultX else positionStore.x
        val initialY = if (useDefault || !positionStore.isInitialized()) defaultY else positionStore.y
        containerState.value = ContainerState(isEditing = false)

        // --- 2. 创建 WindowManager.LayoutParams ---
        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            // TYPE_APPLICATION_OVERLAY：画在所有 App 上方（API 26+，minSdk=24 时降级用 TYPE_PHONE）
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // FLAG_NOT_FOCUSABLE：不抢系统焦点（不关键盘、不退出全屏视频）
            // FLAG_NOT_TOUCH_MODAL：点击窗口之外的区域，事件透过给下面的 App
            // FLAG_LAYOUT_NO_LIMITS：允许 View 出现在状态栏区域
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            // 坐标系原点在屏幕左上角
            gravity = Gravity.TOP or Gravity.START
            x = initialX
            y = initialY
            // 输入框弹出时，窗口被键盘推上去而不是挡住
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        }

        // --- 3. 创建 ComposeView（悬浮窗的 UI 内容） ---
        val view = ComposeView(this).apply {
            val owner = FloatingLifecycleOwner()
            lifecycleOwner = owner
            // 关键：给 ComposeView 手动提供 LifecycleOwner / ViewModelStoreOwner / SavedStateRegistryOwner
            // 因为 ComposeView 挂在 WindowManager 上，没有父 Activity 提供这些
            FloatingLifecycleOwner.attachTo(this, owner)
            owner.markCreated()
            owner.markStarted()
            owner.markResumed()
            setContent {
                FloatingContent(
                    containerState = containerState,
                    // sendTrigger 变化时，FloatingContent 内部用 LaunchedEffect 取当前输入框文字发广播
                    sendTrigger = sendTrigger,
                    onSend = { data -> BroadcastSender.send(this@FloatingService, data) }
                )
            }
        }
        composeView = view

        // --- 4. 安装触摸监听器 ---
        // OnTouchListener 比 Compose 内部的 pointerInput 更底层，
        // 在这里直接拿 MotionEvent.rawX/rawY（屏幕绝对坐标）做拖拽，
        // 彻底避开 Compose view-relative 坐标系的漂移问题。
        view.setOnTouchListener(touchListener)

        // --- 5. 启动前台服务 ---
        NotificationHelper.ensureChannel(this)
        val notification = NotificationHelper.build(this)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NotificationHelper.NOTIFICATION_ID,
                    notification,
                    // Android 10+ 的前台服务类型声明
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NotificationHelper.NOTIFICATION_ID, notification)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "startForeground failed", t)
            stopSelf()
            return
        }

        // --- 6. 将 View 添加到 WindowManager ---
        try {
            wm.addView(view, params)
        } catch (t: Throwable) {
            Log.e(TAG, "addView failed", t)
            stopSelf()
            return
        }

        // --- 7. 启动焦点标志观察协程 ---
        // 当用户长按切换 isEditing 时，需要动态清除/恢复 FLAG_NOT_FOCUSABLE：
        // - 编辑模式：去掉 FLAG_NOT_FOCUSABLE → 输入框可以获得焦点 → 键盘弹出
        // - 普通模式：加上 FLAG_NOT_FOCUSABLE → 不抢系统焦点 → 不影响其他 App
        flagObserverJob = serviceScope.launch {
            snapshotFlow { containerState.value.isEditing }
                .distinctUntilChanged()
                .collect { isEditing ->
                    val currentView = composeView ?: return@collect
                    params.flags = if (isEditing) {
                        params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
                    } else {
                        params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    }
                    try {
                        wm.updateViewLayout(currentView, params)
                    } catch (t: Throwable) {
                        Log.w(TAG, "updateViewLayout (flags) failed", t)
                    }
                }
        }
    }

    // =================================================================
    // 区域 B：OnTouchListener — 拖拽、长按、短按三合一
    // =================================================================

    /**
     * ## 核心触摸事件处理器
     *
     * ### 为什么不用 Compose 的 pointerInput？
     * Compose pointerInput 的 delta 是 view-relative 坐标，View 移动后坐标系漂移
     * → 形成正反馈震荡 → 拖动抖动。
     *
     * ### 为什么 rawX/rawY 可以解决？
     * `MotionEvent.rawX/rawY` 是屏幕物理像素坐标，View 移动不影响这个值。
     * 拖动位置计算公式：
     * ```
     * newViewX = gestureStartViewX + (fingerCurrentRawX - fingerStartRawX)
     * ```
     * gestureStartViewX 和 fingerStartRawX 都在 ACTION_DOWN 时记录，全程不变。
     *
     * ### 手势三态决策树
     * ```
     * ACTION_DOWN → 记录起点 → return false（不消费，让 Compose 也能收到）
     *   ├─ ACTION_MOVE（超出 touchSlop）→ 设为拖拽模式 → return true
     *   │    └─ 后续 MOVE → 计算新位置 → updateViewLayout → return true
     *   ├─ ACTION_UP（拖拽中）→ 结束拖拽 + 保存位置 → return true
     *   ├─ ACTION_UP（未拖拽，时长 >= longPressMs）→ 切换编辑框 → return true
     *   ├─ ACTION_UP（未拖拽，未长按，手指在编辑框区域）→ return false（透传给 Compose 处理输入） TODO 编辑框点位置有要求吗
     *   └─ ACTION_UP（未拖拽，未长按，手指在按钮区域）→ sendTrigger++ → return true
     * ```
     */
    private val touchListener = View.OnTouchListener { v, event ->
        when (event.actionMasked) {
            // ---------- 手指按下 ----------
            MotionEvent.ACTION_DOWN -> {
                // 记录起始状态（屏幕绝对坐标 + View 当前位置 + 时间）
                gestureStartRawX = event.rawX.toInt()
                gestureStartRawY = event.rawY.toInt()
                gestureStartViewX = params.x
                gestureStartViewY = params.y
                gestureStartTime = event.eventTime
                isDragging = false
                // 不消费 DOWN 事件——让 Compose 也能收到，
                // 这样 BasicTextField 的焦点机制能正常工作
                false
            }

            // ---------- 手指移动 ----------
            MotionEvent.ACTION_MOVE -> {
                if (isDragging) {
                    // 已进入拖拽模式：用屏幕坐标公式计算新位置
                    // 核心公式：起点 View 位置 + 手指从起点开始的偏移量
                    val newX = gestureStartViewX + (event.rawX - gestureStartRawX).toInt()
                    val newY = gestureStartViewY + (event.rawY - gestureStartRawY).toInt()
                    // 限制不超出屏幕边界
                    val (clampedX, clampedY) = limitPosition(newX, newY)
                    params.x = clampedX
                    params.y = clampedY
                    val cw = composeView ?: return@OnTouchListener true
                    val wm = windowManager ?: return@OnTouchListener true
                    try {
                        wm.updateViewLayout(cw, params)
                    } catch (t: Throwable) {
                        Log.w(TAG, "updateViewLayout failed", t)
                    }
                    return@OnTouchListener true
                }
                // 未进入拖拽模式：检查是否超出 touch slop
                val dx = abs(event.rawX - gestureStartRawX)
                val dy = abs(event.rawY - gestureStartRawY)
                if (dx > touchSlopPx || dy > touchSlopPx) {
                    // 移动距离超过系统拖拽阈值 → 进入拖拽模式，以后所有事件都归咱管
                    isDragging = true
                    return@OnTouchListener true
                }
                false
            }

            // ---------- 手指抬起 ----------
            MotionEvent.ACTION_UP -> {
                if (isDragging) {
                    // 拖拽结束：保存最终位置（下次启动在此位置出现）
                    isDragging = false
                    positionStore.save(params.x, params.y)
                    return@OnTouchListener true
                }
                // 判断时长：按住超过系统长按阈值 = 长按
                val held = event.eventTime - gestureStartTime >= longPressTimeoutMs
                if (held) {
                    // 长按：切换输入框的显示/隐藏
                    containerState.value = containerState.value.copy(
                        isEditing = !containerState.value.isEditing
                    )
                    return@OnTouchListener true
                }
                // 短按 + 手指在输入框区域 → 透传给 Compose 处理输入框聚焦
                if (containerState.value.isEditing && isTapOnEditText(event.x)) {
                    return@OnTouchListener false
                }
                // 短按 + 手指在按钮区域 → 触发广播发送
                sendTrigger.value++
                return@OnTouchListener true
            }

            // ---------- 手势取消（如来电、系统弹窗） ----------
            MotionEvent.ACTION_CANCEL -> {
                if (isDragging) {
                    isDragging = false
                    positionStore.save(params.x, params.y)
                }
                false
            }

            else -> false
        }
    }

    // =================================================================
    // 区域 C：位置计算工具方法
    // =================================================================

    /**
     * 将 [x, y] 限制在屏幕可用范围内（0 到 maxX / maxY）
     */
    private fun limitPosition(x: Int, y: Int): Pair<Int, Int> {
        val (maxX, maxY) = computeBounds()
        return Pair(x.coerceIn(0, maxX), y.coerceIn(0, maxY))
    }

    /**
     * 判断触摸点的 x 坐标是否命中了编辑框区域。
     * 编辑框位于浮动窗口内、绿色按钮的左边。
     * 布局结构：Row { EditText(220dp) + Spacer(6dp) + Button(52dp) }，有 6dp 水平内边距。
     * 因此编辑框的像素范围是 [6dp, 6dp + 220dp + 6dp]。
     *
     * 仅在编辑框可见时（isEditing == true）才有意义。
     */
    private fun isTapOnEditText(touchX: Float): Boolean {
        if (!containerState.value.isEditing) return false
        val density = resources.displayMetrics.density
        val paddingLeft = (6f * density).toInt()
        val editWidth = (220f * density).toInt()
        val spacer = (6f * density).toInt()
        val editEnd = paddingLeft + editWidth + spacer
        return touchX >= paddingLeft && touchX <= editEnd
    }

    /**
     * 计算浮动窗口的允许移动范围 [maxX, maxY]
     *
     * maxX = 屏幕宽度 - view 宽度（view 的右边缘不能超出屏幕右边）
     * maxY = 屏幕高度 - view 高度（view 的下边缘不能超出屏幕下边）
     *
     * 注意：view 宽度取决于是否在编辑模式（编辑框展开后更宽）
     */
    private fun computeBounds(): Pair<Int, Int> {
        val dm = resources.displayMetrics
        val density = dm.density
        val viewSizeDp = 52f
        val editWidthDp = 220f + 6f + 52f
        val maxWidth = if (containerState.value.isEditing) {
            (editWidthDp * density).toInt() - 1
        } else {
            (viewSizeDp * density).toInt() - 1
        }
        val maxHeight = (viewSizeDp * density).toInt() - 1
        val screenW = dm.widthPixels
        val screenH = dm.heightPixels
        return Pair((screenW - maxWidth).coerceAtLeast(0), (screenH - maxHeight).coerceAtLeast(0))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * 用户从最近任务列表划掉 App 时触发。
     * 先把当前位置存下来，再重新启动 Service（保持浮窗不消失）。
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        positionStore.save(params.x, params.y)
        val wm = windowManager
        val view = composeView
        if (wm != null && view != null) {
            try {
                wm.removeView(view)
            } catch (t: Throwable) {
                Log.w(TAG, "removeView onTaskRemoved failed", t)
            }
        }
        val startIntent = Intent(applicationContext, FloatingService::class.java)
        try {
            startService(startIntent)
        } catch (t: Throwable) {
            Log.w(TAG, "startService from onTaskRemoved failed", t)
            // 正常启动失败 → 用 AlarmManager 1 秒后抢救一次
            scheduleRestartAlarm()
        }
    }

    /**
     * Service 销毁时清理所有资源：协程、View、生命周期、重启闹钟
     */
    override fun onDestroy() {
        flagObserverJob?.cancel()
        serviceScope.coroutineContext[Job]?.cancel()
        val wm = windowManager
        val view = composeView
        if (wm != null && view != null) {
            try {
                // removeViewImmediate 比 removeView 更快，不会等动画
                wm.removeViewImmediate(view)
            } catch (t: Throwable) {
                Log.w(TAG, "removeViewImmediate failed", t)
            }
        }
        windowManager = null
        composeView = null
        lifecycleOwner?.handleDestroy()
        lifecycleOwner = null
        // 如果是被系统杀死（不是用户主动停止），1 秒后自动重启
        if (!stoppingVoluntarily) {
            scheduleRestartAlarm()
        }
        super.onDestroy()
    }

    // =================================================================
    // 区域 D：默认位置计算
    // =================================================================

    /**
     * 默认水平位置：屏幕正中心
     */
    private fun computeDefaultX(): Int {
        val dm = resources.displayMetrics
        val screenWidthPx = dm.widthPixels
        val buttonSizePx = (52f * dm.density).toInt()
        return (screenWidthPx - buttonSizePx) / 2
    }

    /**
     * 默认垂直位置：状态栏到导航栏之间的可用区域的中心
     *
     * 不用全屏高度是因为 TYPE_APPLICATION_OVERLAY 可以覆盖导航栏区域，
     * 但用户的手指按不到导航栏下面，所以排除掉再居中。
     */
    private fun computeDefaultY(): Int {
        val density = resources.displayMetrics.density
        val statusH = getSystemBarSize("status_bar_height")
        val navH = getSystemBarSize("navigation_bar_height")
        val usableH = resources.displayMetrics.heightPixels - statusH - navH
        val btnH = (52f * density).toInt()
        return statusH + (usableH - btnH) / 2
    }

    /**
     * 从 Android 系统资源读取系统栏的真实高度（dimen）。
     * 读取失败时返回 0。
     */
    private fun getSystemBarSize(name: String): Int {
        val resId = resources.getIdentifier(name, "dimen", "android")
        return if (resId > 0) resources.getDimensionPixelSize(resId) else 0
    }

    // =================================================================
    // 区域 E：保活辅助 — 被杀后自启动
    // =================================================================

    /**
     * 用 AlarmManager 安排 1 秒后触发 BootReceiver 重启 Service。
     * 在 onDestroy（非自愿停止）和 onTaskRemoved 兜底路径使用。
     */
    private fun scheduleRestartAlarm() {
        try {
            val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val intent = Intent(this, BootReceiver::class.java).apply {
                action = ACTION_RESTART_TRIGGER
            }
            val pi = PendingIntent.getBroadcast(
                this,
                REQUEST_RESTART,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val triggerAt = SystemClock.elapsedRealtime() + 1000L
            alarmManager.set(AlarmManager.ELAPSED_REALTIME, triggerAt, pi)
        } catch (t: Throwable) {
            Log.w(TAG, "scheduleRestartAlarm failed", t)
        }
    }

    // =================================================================
    // 区域 F：静态工具方法（外部启动/停止入口）
    // =================================================================

    companion object {
        private const val TAG = "FloatingService"
        const val ACTION_START = "com.dlc.scan.floating.START"
        const val ACTION_STOP = "com.dlc.scan.floating.STOP"
        const val ACTION_RESTART_TRIGGER = "com.dlc.scan.floating.RESTART_TRIGGER"
        private const val REQUEST_RESTART = 2001

        const val EXTRA_USE_DEFAULT = "use_default"

        /**
         * 启动悬浮窗。
         * @param useDefault true = 从屏幕中心开始（用户手动启动）；
         *                   false = 恢复上次保存的位置（系统自动重启）
         */
        fun start(context: Context, useDefault: Boolean = false) {
            stoppingVoluntarilyStatic = false
            useDefaultPositionStatic = useDefault
            val intent = Intent(context, FloatingService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_USE_DEFAULT, useDefault)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        /** 停止悬浮窗。设置自愿停止标志，onDestroy 不会触发自启闹钟。 */
        fun stop(context: Context) {
            stoppingVoluntarilyStatic = true
            context.stopService(Intent(context, FloatingService::class.java))
        }

        @Volatile
        private var stoppingVoluntarilyStatic: Boolean = false

        @Volatile
        private var useDefaultPositionStatic: Boolean = false
    }
}
