package com.xdt.toytests

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** 用法：传入音量比例 value，返回与滑杆显示一致的 0 到 100 整数百分比，避免连续浮点加减累积误差。 */
internal fun volumePercent(value: Float): Int = (value.coerceIn(0f, 1f) * 100).roundToInt()

/** 用法：给当前音量 value 增减一个百分点，方向 direction 为正一或负一。返回新比例，到达边界时返回空。 */
internal fun volumeStep(value: Float, direction: Int): Float? {
    require(direction == -1 || direction == 1)
    val next = volumePercent(value) + direction
    return if (next in 0..100) next / 100f else null
}

/**
 * 用法：系统确认长按后在界面协程中调用。松开、取消、离开前台或到达端点后停止，结束时不再追加一步。
 * @param level 获取当前已生效的音量，保持与切换场景、混音状态同步。
 * @param direction 降低为负一，增加为正一。
 * @param active 检查按键仍被按住、当前窗口仍在前台且允许编辑。
 * @param change 每一步传出新的音量比例。
 * @param finish 有实际变化时仅在本次操作结束后调用一次，供播放页写入偏好。
 * @return 无返回值。取消协程时也会完成最后一次偏好保存。
 */
internal suspend fun repeatVolume(
    level: () -> Float,
    direction: Int,
    active: () -> Boolean,
    change: (Float) -> Unit,
    finish: () -> Unit,
) {
    var changed = false
    try {
        while (currentCoroutineContext().isActive && active()) {
            val next = volumeStep(level(), direction) ?: break
            change(next)
            changed = true
            if (next == 0f || next == 1f) break
            delay(85)
        }
    } finally {
        if (changed) finish()
    }
}

/**
 * 用法：在播放卡片和方案编辑器中显示可拖动、点按或长按的音量控件。
 * @param title 音轨名称，供可见标题与读屏使用。
 * @param value 外部持有的音量比例，范围为 0 到 1。
 * @param automatic 固定信噪比的背景音显示自动，禁用微调按钮，保留原有拖动切回手动的行为。
 * @param onChange 拖动或按键实时更新音量的回调。
 * @param onFinish 每次调节结束时保存偏好，编辑方案仅更新草稿时可省略。
 * @return 无返回值。窄屏或放大字体时将标题和百分比放到上一行，给滑杆保留操作空间。
 */
@Composable
internal fun VolumeSlider(
    title: String,
    value: Float,
    automatic: Boolean,
    onChange: (Float) -> Unit,
    onFinish: () -> Unit = {},
) {
    val accent = if (automatic) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
    val label = if (automatic) tr("自动", "Auto") else "${volumePercent(value)}%"
    val adjust: @Composable RowScope.() -> Unit = {
        VolumeButton(title, value, -1, automatic, onChange, onFinish)
        Slider(
            value = value, onValueChange = { onChange(volumePercent(it) / 100f) }, onValueChangeFinished = onFinish,
            modifier = Modifier.weight(1f).semantics { contentDescription = title; stateDescription = label },
            colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent, inactiveTrackColor = accent.copy(.15f)),
        )
        VolumeButton(title, value, 1, automatic, onChange, onFinish)
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val separate = maxWidth < 274.dp || LocalDensity.current.fontScale > 1.12f
        val style = MaterialTheme.typography.labelLarge
        if (separate) {
            Column {
                Row(Modifier.fillMaxWidth().padding(top = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), style = style)
                    Text(label, color = accent, style = style, fontWeight = FontWeight.Bold)
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, content = adjust)
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.width(60.dp), style = style)
                adjust()
                Text(label, Modifier.width(44.dp), textAlign = TextAlign.End, color = accent,
                    style = style, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/**
 * 用法：在滑杆两端传入音轨标题 title、比例 value、方向 direction 和自动混音状态 automatic。
 * onChange 接收变化，onFinish 在调节结束时调用。无返回值。使用系统点击与长按互斥的手势，
 * 支持键盘和读屏点击，图标外保留 48 dp 的完整触摸区。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VolumeButton(
    title: String,
    value: Float,
    direction: Int,
    automatic: Boolean,
    onChange: (Float) -> Unit,
    onFinish: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val held by interaction.collectIsPressedAsState()
    val scope = rememberCoroutineScope()
    val lifecycle = (LocalActivity.current as ComponentActivity).lifecycle
    val phase by lifecycle.currentStateFlow.collectAsState()
    val window = LocalWindowInfo.current
    val adjustable = !automatic && volumeStep(value, direction) != null
    val enabled = adjustable && phase == Lifecycle.State.RESUMED && window.isWindowFocused
    val current by rememberUpdatedState(value)
    val canAdjust by rememberUpdatedState(adjustable)
    val change by rememberUpdatedState(onChange)
    val finish by rememberUpdatedState(onFinish)
    var job by remember { mutableStateOf<Job?>(null) }
    LaunchedEffect(interaction) {
        // 极快的松手再按下可能发生在同一次界面刷新前，逐个处理结束事件，不能只依赖下一帧的按压状态。
        interaction.interactions.collect {
            if (it is PressInteraction.Release || it is PressInteraction.Cancel) job?.cancel()
        }
    }
    LaunchedEffect(enabled) {
        if (!enabled) job?.cancel()
    }

    val plus = direction > 0
    val label = if (automatic) tr("自动", "Auto") else "${volumePercent(value)}%"
    val action = if (plus) tr("调高$title 1%", "Increase $title by 1%") else tr("调低$title 1%", "Decrease $title by 1%")
    val repeatLabel = if (plus) tr("连续调高$title", "Keep increasing $title") else tr("连续调低$title", "Keep decreasing $title")
    val tap: () -> Unit = {
        if (enabled) volumeStep(current, direction)?.let { next ->
            change(next)
            finish()
        }
    }
    val colors = MaterialTheme.colorScheme
    val ink = if (enabled) colors.primary else colors.onSurface.copy(alpha = .32f)
    Box(
        modifier = Modifier.size(48.dp).clip(CircleShape)
            .semantics {
                contentDescription = action
                stateDescription = label
            }
            .combinedClickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                enabled = enabled,
                role = Role.Button,
                onClick = tap,
                onLongClickLabel = repeatLabel,
                onLongClick = {
                    // 读屏软件可直接发出长按，没有按住与松手事件时只走单步，避免无人释放的循环。
                    if (!held) tap() else {
                        job?.cancel()
                        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                            repeatVolume(
                                level = { current }, direction = direction,
                                active = {
                                    held && canAdjust && lifecycle.currentState == Lifecycle.State.RESUMED &&
                                        window.isWindowFocused
                                },
                                change = { change(it) }, finish = { finish() },
                            )
                        }
                    }
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(32.dp).background(ink.copy(alpha = if (enabled) .13f else .06f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(if (plus) Icons.Rounded.Add else Icons.Rounded.Remove, null, Modifier.size(20.dp), tint = ink)
        }
    }
}
