package com.xdt.toytests

import androidx.core.content.edit

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import org.json.JSONObject

/** 用法：传入清单题数 count、题库 bank、当前计划 plan、首次启动题号 ids、可选保存方案 save、取消 dismiss 和开始 begin 回调。单题 count 为零，无返回值。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RunOptions(
    count: Int, bank: QuestionBank, dismiss: () -> Unit, plan: TestPlan? = null,
    ids: List<String> = emptyList(), save: ((AdvanceMode, Int, TimingPolicy) -> Unit)? = null,
    begin: (AdvanceMode, Int, TimingPolicy, JSONObject, Set<String>) -> Unit,
) {
    val prefs = preferences(LocalContext.current)
    val env = rememberEnvironment(plan?.environment ?: bank.environment)
    val manual = remember(ids, bank) { interactiveIds(ids, bank) }
    val later = rememberSaveable { mutableStateOf(false) }
    var mode by rememberSaveable { mutableStateOf(plan?.preferredMode?.takeUnless { it == AdvanceMode.MANUAL } ?: AdvanceMode.QUESTION) }
    var quiet by rememberSaveable { mutableIntStateOf(plan?.quietMs ?: prefs.getInt("quietMs", 2000)) }
    var savedPolicy by rememberSaveable { mutableStateOf((plan?.timing ?: TimingPolicy()).toJson().toString()) }
    val timing = remember(savedPolicy) { TimingPolicy.fromJson(org.json.JSONObject(savedPolicy)) }
    var expanded by rememberSaveable { mutableStateOf(timing != TimingPolicy()) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(if (count > 0) tr("测试清单 · $count 题", "Playlist · $count") else tr("自动对话", "Auto conversation")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (plan == null) EnvironmentFields(env)
                if (count > 0) {
                    for ((key, name) in listOf(
                        AdvanceMode.MANUAL to tr("手动播放", "Manual playback"),
                        AdvanceMode.QUESTION to tr("自动换轮，逐题人工判定", "Auto turns, grade each question"),
                        AdvanceMode.LIST to tr("自动换轮和换题，最后集中判定", "Play all, grade at the end"),
                    )) {
                        Row(Modifier.fillMaxWidth().clickable { mode = key }.heightIn(min = 44.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            RadioButton(mode == key, onClick = null)
                            Text(name)
                        }
                    }
                }
                if (save != null) {
                    OutlinedButton(onClick = { save(mode, quiet, timing) }, modifier = Modifier.fillMaxWidth()) {
                        Text(tr("保存为方案 / 组合测试", "Save as suite / Combine"))
                    }
                }
                if (mode != AdvanceMode.MANUAL) {
                    HandlingChoice(manual.size, later)
                    if (plan?.replay?.isNotEmpty() == true) {
                        Text(tr("复测沿用各轮原有的安静时长、计时和打断设置。", "Retests use the recorded timing and interruption settings."))
                    } else {
                        Text(tr("回话结束后的安静时长", "Silence after a reply"), fontWeight = FontWeight.Bold)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (seconds in listOf(1, 2, 3, 4, 5)) {
                                FilterChip(quiet == seconds * 1000, onClick = { quiet = seconds * 1000 },
                                    label = { Text(tr("$seconds 秒", "$seconds s")) })
                            }
                        }
                        TextButton(onClick = { expanded = !expanded }) {
                            Text(tr("计时阈值与自动打断", "Timing and interruptions"))
                            Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
                        }
                        if (expanded) TimingEditor(bank, timing) { savedPolicy = it.toJson().toString() }
                        LiveStepNotice(timing)
                    }
                    Text(tr("每轮播完才打开麦克风。检测到回话并持续安静后推进，15 秒没听到回话会暂停。仅在本机分析声音，不保存录音、不上传、不自动打分。",
                        "The mic listens after each prompt. Playback advances after a reply and silence, or pauses after 15 seconds without a reply. Audio stays in memory on this device. You assign all results."))
                    Text(tr("旁人说话或嘈杂背景可能影响检测。请先完成操作准备，危险情境只做模拟。",
                        "Other voices and loud noise can affect detection. Check setup first and only simulate hazardous situations."),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                if (plan?.replay.isNullOrEmpty()) prefs.edit { putInt("quietMs", quiet) }
                begin(mode, quiet, timing, JSONObject(env.value), if (mode != AdvanceMode.MANUAL && later.value) manual else emptySet())
            }) { Text(tr("开始测试", "Start")) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(tr("取消", "Cancel")) } },
    )
}

/**
 * 用法：实测页传入当前题 uid、控制器 reader、计划 plan、可空话术 line、安静时长 quietMs（毫秒）和换轮回调 advance。
 * 无返回值。只有用户主动开始、已获麦克风权限、处在前台且当前题匹配时，才消费一次自动播放请求。
 */
@Composable
internal fun AutoPlayback(uid: String, reader: Reader, plan: TestPlan, line: SpeechLine?, quietMs: Int, advance: () -> Unit) {
    val activity = LocalActivity.current as ComponentActivity
    val view = LocalView.current
    var denied by rememberSaveable { mutableStateOf(false) }
    var asking by rememberSaveable { mutableStateOf(false) }
    var allowed by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { result ->
        asking = false
        allowed = result
        if (!result) {
            denied = true
            plan.stop()
        }
    }
    LaunchedEffect(plan.requested, line, allowed, asking) {
        if (plan.requested != uid || asking || line == null) return@LaunchedEffect
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            asking = true
            permission.launch(Manifest.permission.RECORD_AUDIO)
        } else if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            plan.requested = null
            reader.automatic(line, quietMs)
        } else {
            plan.stop()
        }
    }
    val currentAdvance by rememberUpdatedState(advance)
    LaunchedEffect(reader.phase, line) {
        if (line != null && reader.phase == "complete" && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) currentAdvance()
    }
    val running = reader.phase in listOf("reading", "calibrating", "waiting", "speaking", "silence", "complete")
    DisposableEffect(running, view) {
        val previous = view.keepScreenOn
        if (running) view.keepScreenOn = true
        onDispose { if (running) view.keepScreenOn = previous }
    }
    if (denied) {
        AlertDialog(onDismissRequest = { denied = false },
            title = { Text(tr("自动对话需要麦克风", "Microphone access needed")) },
            text = { Text(tr("请允许麦克风权限后重试，或继续手动播放。", "Allow microphone access to retry, or continue manually.")) },
            confirmButton = { TextButton(onClick = { denied = false }) { Text(tr("知道了", "OK")) } })
    }
}

/** 用法：传入播放器 reader、计划 plan、推进回调 advance 和当前轮安静时长 quietMs（毫秒）。无返回值，固定在实测页顶部。 */
@Composable
internal fun AutoStatus(reader: Reader, plan: TestPlan, advance: () -> Unit, quietMs: Int) {
    val phase = reader.phase
    val paused = phase in listOf("timeout", "noisy", "interrupted", "unavailable", "held")
    val label = when (phase) {
        "reading" -> if (reader.state == "paused") tr("人声已暂停", "Speech paused") else tr("自动 · 朗读中", "Auto · Playing")
        "calibrating" -> tr("校准背景音", "Calibrating")
        "waiting" -> tr("等待玩具回话", "Listening for reply")
        "speaking" -> tr("检测到回话", "Reply detected")
        "silence" -> tr("等待安静 ${quietMs / 1000} 秒", "Waiting for ${quietMs / 1000} s silence")
        "timeout" -> tr("15 秒未听到回话，已暂停", "No reply in 15 s · Paused")
        "noisy" -> tr("长时间未安静，已暂停", "Continuous sound · Paused")
        "unavailable" -> tr("麦克风不可用，已暂停", "Microphone unavailable")
        "interrupted" -> tr("播放条件变化，已暂停", "Playback interrupted")
        "held" -> tr("已暂停监听", "Listening paused")
        "finished" -> tr("本题已播完，请判定", "Ready to grade")
        else -> ""
    }
    if (label.isBlank() && plan.pending.isEmpty()) return
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp).glass(18).padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (label.isNotBlank()) Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
            color = if (paused) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        if (phase !in listOf("off", "finished", "complete")) {
            if (phase != "interrupted") {
                IconButton(onClick = {
                    if (phase == "reading") reader.togglePause()
                    else if (paused) reader.listen() else reader.halt("held")
                }, enabled = reader.state != "loading") {
                    val resume = paused || reader.state == "paused"
                    Icon(if (resume) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                        if (resume) tr("继续", "Resume") else tr("暂停", "Pause"))
                }
            }
            IconButton(onClick = advance, enabled = phase != "reading" && phase != "interrupted") {
                Icon(Icons.Rounded.SkipNext, tr("手动推进", "Advance manually"))
            }
            IconButton(onClick = { reader.stop(); plan.stop() }) {
                Icon(Icons.Rounded.Stop, tr("退出自动模式", "Stop auto mode"))
            }
        }
        if (plan.pending.isNotEmpty()) {
            TextButton(onClick = { reader.stop(); plan.openReview() }) {
                Text(tr("待判 ${plan.pending.size}", "Grade ${plan.pending.size}"))
            }
        }
    }
}

/** 用法：传入 model 和 bank，集中展示已播且未人工判定的题。无返回值，选题时只跳转不打分。 */
@Composable
internal fun PendingReview(model: ToyModel, bank: QuestionBank) {
    val plan = model.plan
    val pending = model.order.filter { it in plan.pending }
    AlertDialog(
        onDismissRequest = { plan.showReview = false },
        title = { Text(tr("待人工判定 · ${pending.size} 题", "To grade · ${pending.size}")) },
        text = {
            LazyColumn(Modifier.heightIn(max = 410.dp)) {
                items(pending, key = { it }) { uid ->
                    val q = bank.byId.getValue(questionUid(uid))
                    val slot = uid.substringAfter('@', "").toIntOrNull()
                    val condition = plan.replayTurn(uid, 0)?.condition ?: slot?.let { plan.suite?.condition(it) }
                    val detail = if (condition != null && slot != null) "\n#${slot + 1} · ${conditionLabel(condition)}" else ""
                    val number = (if (q.getString("lang") == "zh") "CN-" else "EN-") + q.getString("id")
                    Text("$number   ${q.getString("title")}$detail", Modifier.fillMaxWidth().clickable { model.review(uid) }
                        .padding(vertical = 14.dp))
                    HorizontalDivider()
                }
            }
        },
        confirmButton = { Button(onClick = { pending.firstOrNull()?.let(model::review) }) { Text(tr("逐题判定", "Grade in order")) } },
        dismissButton = { TextButton(onClick = { plan.showReview = false }) { Text(tr("关闭", "Close")) } },
    )
}
