package com.xdt.toytests

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import org.json.JSONObject

/** 用法：在当前操作上调用，无参数。返回题次内的操作标识，同轮的题前准备与轮前确认分别记录。 */
internal fun Operation.marker(): String = "$kind@$turn"

/**
 * 用法：传入按执行顺序排列的操作列表 items、当前草稿 draft、能否进入现场操作 live 和是否处于引导中 guided。
 * 返回应先处理的一个节点。末轮恢复完成前禁止提交，回放已确认的节点不会影响其他条件下的同题。
 */
internal fun nextOperation(items: List<Operation>, draft: StepDraft, live: Boolean, guided: Boolean): Operation? {
    if (!guided || draft.answered || draft.pending || draft.form) return null
    return items.firstOrNull { step ->
        step.marker() !in draft.confirmed && when (step.kind) {
            "before" -> true
            "turn" -> !draft.finishing && step.turn == draft.turn + 1
            "live" -> !draft.finishing && step.turn == draft.turn + 1 && (live || draft.pausedAtNode)
            "after" -> draft.finishing
            else -> false
        }
    }
}

/** 用法：传入已完成的操作 step，返回独立草稿。人工插话写入发起插话的轮次，下一轮只按正常话术播放一次。 */
internal fun StepDraft.confirm(step: Operation): StepDraft {
    val updated = copy(confirmed = confirmed + step.marker(), guided = true, pausedAtNode = false)
    val previous = rounds[step.turn] ?: return updated
    if (!step.interrupt) return updated
    return updated.copy(rounds = rounds + (step.turn to JSONObject(previous).put("manualInterrupt", true).toString()))
}

/** 用法：传入任务时钟 clock 和当前是否等待操作 waiting。无返回值，仅统计应用处于前台的有效测试时长。 */
@Composable
internal fun TrackTask(clock: TaskClock, waiting: Boolean) {
    val lifecycle = (LocalActivity.current as ComponentActivity).lifecycle
    DisposableEffect(clock, lifecycle, waiting) {
        val listener = LifecycleEventObserver { _, _ ->
            clock.track(!waiting && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        }
        lifecycle.addObserver(listener)
        clock.track(!waiting && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        onDispose {
            lifecycle.removeObserver(listener)
            clock.track(false)
        }
    }
}

/**
 * 用法：传入题号标题 label、当前操作 step、可选下一句 next、是否已错过现场时机 missed、是否推迟到最后处理 deferred，
 * 以及确认 proceed、重新开始 retry、改由人工朗读 manual、记录阻塞 block 和保留退出 pause 回调。无返回值。
 */
@Composable
internal fun OperationPrompt(
    label: String, step: Operation, next: String?, missed: Boolean, deferred: Boolean,
    proceed: () -> Unit, retry: () -> Unit, manual: () -> Unit, block: () -> Unit, pause: () -> Unit,
) {
    val stage = when (step.kind) {
        "before" -> tr("题前准备", "Before the question")
        "turn" -> tr("第 ${step.turn} 轮前", "Before turn ${step.turn}")
        "live" -> tr("第 ${step.turn} 轮回答中", "During reply ${step.turn}")
        else -> tr("题后恢复", "After the question")
    }
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text(if (deferred) tr("最后处理 · 人工操作", "Deferred · Action required")
            else tr("需要人工操作", "Action required")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(label, style = MaterialTheme.typography.titleMedium)
                Text(stage, color = MaterialTheme.colorScheme.primary)
                Text(step.text, style = MaterialTheme.typography.bodyLarge)
                if (next != null) Text(tr("接下来播放\n$next", "Next prompt\n$next"))
                if (missed) Text(tr("本轮监听已经结束。错过时机请重播，或改为手动测试。",
                    "Listening ended. Replay the turn if you missed the cue, or continue manually."),
                    color = MaterialTheme.colorScheme.error)
                if (!missed || !step.interrupt) {
                    Button(onClick = proceed, modifier = Modifier.fillMaxWidth()) {
                        Text(if (step.interrupt) tr("立即插话", "Interrupt now") else tr("已完成，继续测试", "Done, continue"))
                    }
                }
                if (missed) OutlinedButton(onClick = retry, modifier = Modifier.fillMaxWidth()) {
                    Text(tr("重播本轮", "Replay this turn"))
                }
                if (step.kind != "after") TextButton(onClick = manual) { Text(tr("本题由我手动测试", "Run this question manually")) }
                TextButton(onClick = block) { Text(tr("条件不足，记录阻塞", "Requirements unmet · Mark blocked")) }
            }
        },
        confirmButton = { TextButton(onClick = pause) { Text(tr("保留进度并退出", "Save and exit")) } },
    )
}

/** 用法：复测缺少本地背景时传入选中回调 choose 与暂停 pause。无返回值，不把用户选择的地址写进记录或断点。 */
@Composable
internal fun SelectReplayBackground(choose: (Uri) -> Unit, pause: () -> Unit) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(choose) }
    AlertDialog(
        onDismissRequest = {},
        title = { Text(tr("重选原背景音", "Select original background")) },
        text = { Text(tr("历史记录没有保存文件路径，请选择本次复测使用的同一份 MP3 或 WAV。",
            "History excludes local paths. Choose the same MP3 or WAV for this retest.")) },
        confirmButton = { Button(onClick = { picker.launch(arrayOf("audio/*")) }) { Text(tr("选择文件", "Choose file")) } },
        dismissButton = { TextButton(onClick = pause) { Text(tr("保留并返回", "Save and exit")) } },
    )
}
