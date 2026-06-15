package com.dlc.scan.floating.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dlc.scan.R
import kotlinx.coroutines.delay

/**
 * ## 悬浮窗的 Compose UI
 *
 * ### 视觉结构
 * ```
 * Row (白色圆角背景 + 阴影)
 * ├── [可选] AnimatedVisibility 内:
 * │       BasicTextField(220dp, 44dp) + Spacer(6dp)  ← 用户在长按后在这里输入
 * └── 绿色圆形按钮(52dp)                               ← 发送图标
 * ```
 *
 * ### 手势处理
 * 本 Composable **不处理任何手势**（没有 pointerInput、没有 clickable）。
 * 所有手势（拖拽、长按、短按）都由父级 `FloatingService.touchListener` 处理。
 * 当 `sendTrigger` 值变化时 → 取当前输入框文本 → 回调 `onSend()`。
 *
 * ### 输入框焦点
 * `isEditing` 变化时用 `LaunchedEffect` 延迟 80ms 后请求焦点 + 弹出键盘。
 * 延迟是因为 WindowManager 的 flag 切换（FLAG_NOT_FOCUSABLE）也需要一点时间生效。
 */
@Composable
fun FloatingContent(
    /** 浮窗状态：目前只有 isEditing */
    containerState: MutableState<ContainerState>,
    /** 短按触发器——FloatingService 检测到短按时自增这个值 */
    sendTrigger: State<Int>,
    /** 广播发送回调，参数是输入框中的文本 */
    onSend: (String) -> Unit
) {
    val isEditing = containerState.value.isEditing
    // 输入框文本（只有本地 Compose 状态，不需要 viewModel）
    var text by remember { mutableStateOf("") }
    // 焦点请求器——用于在 isEditing 切换时自动聚焦输入框
    val focusRequester = remember { FocusRequester() }
    // 软键盘控制器
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    // ---- 响应短按：发送广播 ----
    // sendTrigger 自增 → LaunchedEffect 重启 → 取当前 text 发广播
    LaunchedEffect(sendTrigger.value) {
        if (sendTrigger.value > 0) {
            val payload = text
            onSend(payload)
            // 发送后清空输入框（根据之前的需求：发送后清空，关闭后保留）
            if (isEditing) text = ""
        }
    }

    // ---- 响应编辑模式切换：控制焦点和键盘 ----
    LaunchedEffect(isEditing) {
        if (isEditing) {
            // 延迟 80ms 等待 WindowManager flag 切换生效
            delay(80)
            try {
                focusRequester.requestFocus()
                keyboard?.show()
            } catch (_: Throwable) {
            }
        } else {
            focusManager.clearFocus()
            keyboard?.hide()
        }
    }

    // ---- 浮窗主体 ----
    Row(
        modifier = Modifier
            // 6dp 阴影，圆角 28dp — 给浮窗一点立体感
            .shadow(elevation = 6.dp, shape = RoundedCornerShape(28.dp))
            .background(Color.White, RoundedCornerShape(28.dp))
            .wrapContentHeight()
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // ---- 可选：输入框（isEditing = true 时显示） ----
        AnimatedVisibility(
            visible = isEditing,
            enter = fadeIn(animationSpec = tween(150)),
            exit = fadeOut(animationSpec = tween(150))
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier
                        .width(220.dp)
                        .height(44.dp)
                        .background(Color(0xFFF2F2F2), RoundedCornerShape(20.dp))
                        .focusRequester(focusRequester)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        // 物理键盘 Back 键 → 关闭编辑框
                        .onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown &&
                                event.key == Key.Back
                            ) {
                                containerState.value =
                                    containerState.value.copy(isEditing = false)
                                true
                            } else {
                                false
                            }
                        },
                    textStyle = LocalTextStyle.current.copy(
                        color = Color(0xFF1A1A1A),
                        fontSize = 15.sp
                    ),
                    singleLine = true,
                    cursorBrush = SolidColor(Color(0xFF00C853)),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        // IME Done 按钮 → 发送并关闭编辑框
                        onDone = {
                            if (text.isNotEmpty()) {
                                onSend(text)
                            }
                            containerState.value =
                                containerState.value.copy(isEditing = false)
                        }
                    ),
                    decorationBox = { inner ->
                        Box(
                            modifier = Modifier.fillMaxHeight(),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            // placeholder 提示文字
                            if (text.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.hint_enter_data),
                                    color = Color(0xFF888888),
                                    fontSize = 14.sp
                                )
                            }
                            inner()
                        }
                    }
                )
                Spacer(Modifier.width(6.dp))
            }
        }

        // ---- 绿色发送按钮（始终可见） ----
        Box(
            modifier = Modifier
                .size(52.dp)
                .background(
                    color = Color(0xFF00C853),  // 鲜绿
                    shape = RoundedCornerShape(26.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_send),
                contentDescription = stringResource(R.string.cd_floating_button),
                tint = Color.White,
                modifier = Modifier.size(24.dp)
            )
        }
    }
}

/**
 * 浮窗 UI 状态——目前仅包含编辑框是否可见。
 * 未来可扩展（例如加一个"最小化"状态）。
 */
data class ContainerState(
    val isEditing: Boolean = false
)
