package com.dlc.scan.floating

import android.os.Bundle
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * ## 自建生命周期宿主 — 给 WindowManager 上的 ComposeView 用
 *
 * ### 为什么需要这个？
 * ComposeView 如果放在 Activity/AppCompatActivity 里，会通过 ViewTree 自动找到
 * LifecycleOwner、ViewModelStoreOwner、SavedStateRegistryOwner。
 * 但我们的 ComposeView 是直接 `WindowManager.addView()` 的，没有父 ViewTree 提供这些，
 * 所以必须手动注入三个 Owner，否则 Compose 内部会抛：
 * - ViewTreeLifecycleOwner not found
 * - ViewTreeViewModelStoreOwner not found
 * - ViewTreeSavedStateRegistryOwner not found
 *
 * ### 三个 Owner 的作用
 * | Owner | 作用 | 如果没有会怎样 |
 * |-------|------|----------------|
 * | LifecycleOwner | 驱动 Compose 的 recomposition 生命周期 | 直接 crash |
 * | ViewModelStoreOwner | 让 `viewModel()` 函数正常工作 | 只有用了 viewModel 才会 crash |
 * | SavedStateRegistryOwner | 让 `rememberSaveable` 在进程被杀后恢复状态 | rememberSaveable 降级为 remember |
 *
 * ### 生命周期管理
 * - attach → markCreated/markStarted/markResumed → Compose 正常渲染
 * - handleDestroy → 先存 SavedState → 再标记 DESTROYED → 最后 clear ViewModelStore
 *   顺序不能乱，否则可能有状态丢失或泄漏
 */
class FloatingLifecycleOwner :
    LifecycleOwner,
    ViewModelStoreOwner,
    SavedStateRegistryOwner {

    // ---- Lifecycle 管理 ----
    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    // ---- ViewModel 管理 ----
    private val store = ViewModelStore()
    override val viewModelStore: ViewModelStore
        get() = store

    // ---- SavedState 管理 ----
    private val savedStateController = SavedStateRegistryController.create(this)
    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateController.savedStateRegistry

    init {
        // 初始化 SavedState：先 attach、再 restore（传 null 表示没有已保存的状态）
        savedStateController.performAttach()
        savedStateController.performRestore(null)
    }

    /**
     * 标记生命周期为已创建（Compose 的 composition 可以开始了）
     */
    fun markCreated() {
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
    }

    /**
     * 标记生命周期为已开始（Compose 可以开始响应状态变化）
     */
    fun markStarted() {
        lifecycleRegistry.currentState = Lifecycle.State.STARTED
    }

    /**
     * 标记生命周期为已恢复（Compose 正常运行）
     */
    fun markResumed() {
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
    }

    /**
     * 销毁三件套：先存 SavedState → 标记 DESTROYED → 清 ViewModelStore。
     * 顺序重要：SavedState 必须在 lifecycle 进入 DESTROYED 之前保存。
     */
    fun handleDestroy() {
        savedStateController.performSave(Bundle())
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        store.clear()
    }

    companion object {
        /**
         * 将一个 FloatingLifecycleOwner 挂载到 View 上。
         * 一次性设置三个 ViewTree owner。
         */
        fun attachTo(view: View, owner: FloatingLifecycleOwner) {
            view.setViewTreeLifecycleOwner(owner)
            view.setViewTreeViewModelStoreOwner(owner)
            view.setViewTreeSavedStateRegistryOwner(owner)
        }
    }
}
