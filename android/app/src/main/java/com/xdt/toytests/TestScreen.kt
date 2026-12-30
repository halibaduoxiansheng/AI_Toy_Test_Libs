package com.xdt.toytests

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

// 与网页的判定下标、环境字段及异常环节一一对应。未测只用于展示，不写入记录。
private val outcomes = listOf("未测", "通过", "部分通过", "失败", "阻塞", "不适用")
private val stages = listOf("未定位", "语音识别", "模型回复", "上下文 / 记忆", "工具调用", "语音合成", "传输 / 播放", "网络 / 设备", "其他")
private val environmentFields = mapOf(
    "batch" to "批次", "tester" to "测试人", "device" to "设备代号", "firmware" to "固件版本",
    "model" to "模型版本", "mode" to "对话模式", "network" to "网络环境", "memory" to "记忆开关",
)
private val durationFields = mapOf("first" to "首响", "stop" to "停播", "length" to "播放")

/**
 * 用法：在表单和创建记录时检查秒数。参数 value 为输入框的文本，可留空。
 * 返回值：空白或数值在网页允许的 0 至 86400 秒范围内时返回 true。
 */
private fun validSeconds(value: String): Boolean =
    value.isBlank() || value.trim().toDoubleOrNull()?.let { it in 0.0..86400.0 } == true

/**
 * 用法：快捷通过和详细保存共用此方法，不直接改写题库。参数 question 为当前题，
 * environment 为上次环境，score 为 1 至 5 的判定，risk 为严重风险标记，
 * values 为本次修改的环境、异常与证据字段；显式空串可以清除旧环境值。
 * 返回值：含独立题目快照的新网页记录，写入时由存储层分配实际复测序号。
 */
internal fun createTestRecord(
    question: JSONObject,
    environment: JSONObject,
    score: Int,
    risk: Boolean = false,
    values: Map<String, String> = emptyMap(),
): JSONObject {
    require(score in 1..5 && !(risk && score == 1))
    require(durationFields.keys.all { validSeconds(values[it].orEmpty()) })

    val env = JSONObject()
    for (name in environmentFields.keys) {
        env.put(name, (values[name] ?: environment.optString(name)).trim())
    }
    return JSONObject().apply {
        put("key", UUID.randomUUID().toString())
        put("q", JSONObject(question.toString()))
        put("run", 1)
        put("time", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT)))
        put("score", score)
        put("risk", risk)
        put("env", env)
        for (name in listOf("actual", "stage", "notes", "asr") + durationFields.keys) {
            put(name, values[name].orEmpty().trim())
        }
    }
}

/**
 * 用法：从筛选后的题单进入单题实测。question 是题目，category 是分类名，latest 是最近一次实测，
 * environment 是沿用的环境，position 和 total 是从 1 开始的题序与总数。
 * model 管理进度，bank 用于解析打断话术，slot 是本次执行的独立位置。
 * plan 是本次自动模式配置，onAnswered 通知最后一轮已应答。onBack 返回题单，onMove 接收前后偏移量，onSubmit 接收完整记录与是否继续下一题，onEdit 编辑当前题。
 * 返回值：无。题目跳转与持久化由调用方负责。
 */
@Composable
internal fun TestScreen(
    model: ToyModel,
    bank: QuestionBank,
    slot: String,
    plan: TestPlan,
    onAnswered: (String) -> Unit,
    question: JSONObject,
    category: String,
    latest: JSONObject?,
    environment: JSONObject,
    position: Int,
    total: Int,
    onBack: () -> Unit,
    onMove: (Int) -> Unit,
    onSubmit: (JSONObject, Boolean) -> Unit,
    onEdit: () -> Unit,
) {
    var showChinese by rememberSaveable { mutableStateOf(true) }
    val english = question.getString("lang") == "en"
    val chinese = if (english) question.optJSONObject("cn") else null
    val translation = chinese.takeIf { showChinese }
    val number = (if (english) "EN-" else "CN-") + question.getString("id")
    val prompt = question.getString("prompt").lines().map { it.trim() }.filter { it.isNotEmpty() }
    val translated = translation?.optString("prompt").orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }

    val catalog = rememberSpeechIndex()

    // 同一题在不同场景与重复次数下是不同任务。切换时停止旧播放器，按独立位置恢复草稿。
    key(slot, plan) {
        val draft = plan.drafts[slot] ?: StepDraft()
        val index = draft.turn.coerceIn(0, prompt.lastIndex)
        val listState = rememberLazyListState()
        val scope = rememberCoroutineScope()
        val source = sourceIndex(slot, position - 1)
        val replay = plan.replayTurn(slot, index)
        val condition = replay?.condition ?: plan.suite?.condition(source)
        val operations = remember(question) { operationsOf(question) }
        var background by remember { mutableStateOf<android.net.Uri?>(null) }
        val needsFile = condition?.scene == "custom" && background == null && !plan.review && !draft.form
        // 首次组合就应用方案参数，防止自动播放拿到上一题或个人偏好中的音色。
        val reader = rememberReader(condition) { if (model.plan === plan) model.played(slot, it) }
        val locale = if (reader.language == "auto") defaultLocale(question) else reader.language
        val local = remember(question, index) { reader.ownFile(question, index, prompt[index]) }
        val line = remember(catalog, index, locale, reader.speaker, question, reader.preferRecording) {
            catalog?.let {
                val speech = resolveSpeech(it, question, index, locale, reader.speaker)
                when {
                    reader.preferRecording && local != null && locale == defaultLocale(question) ->
                        speech.copy(asset = null, recording = local)
                    condition?.speaker == "own" -> null
                    else -> speech
                }
            }
        }
        // 现场操作需要人判断时机，不能再让同一轮的延时策略抢先插话。
        val policy = replay?.timing ?: plan.timing
        val timing = if (operations.any { it.kind == "live" && it.turn == index + 1 })
            policy.copy(interruptUid = "") else policy
        val cue = remember(catalog, timing, locale, bank) {
            val source = bank.byId[timing.interruptUid]
            if (catalog == null || source == null) null
            else resolveSpeech(catalog, source, timing.interruptTurn, locale, timing.speaker)
        }
        SideEffect {
            reader.setup(condition, timing, cue)
            reader.replayBackground(background)
        }
        val submit: (JSONObject, Boolean) -> Unit = { record, advance ->
            reader.stop()
            (plan.drafts[slot] ?: draft).attach(record, plan.suite, source + 1)
            onSubmit(record, advance)
        }
        var options by rememberSaveable { mutableStateOf(false) }
        var confirmExit by rememberSaveable { mutableStateOf(false) }
        val leave: () -> Unit = {
            reader.stop()
            plan.requested = null
            if (plan.started || plan.drafts.isNotEmpty()) confirmExit = true else onBack()
        }
        val automatic = plan.requested == slot || plan.mode != AdvanceMode.MANUAL
        val guided = !plan.review && !draft.answered && !draft.manualControl &&
            (automatic || draft.pausedAtNode || draft.finishing)
        val live = reader.phase in listOf("calibrating", "waiting", "speaking", "silence", "complete", "timeout", "noisy")
        val action = nextOperation(operations, draft, live, guided)
        val held = action != null || needsFile
        val listeningNow = reader.phase in listOf("calibrating", "waiting", "speaking", "silence")
        val awaitingAction = guided && operations.any { it.marker() !in draft.confirmed }
        TrackTask(plan.clock, (held && !listeningNow) || options || confirmExit)
        // 保存正在等待的节点。进程被回收后只显示提示，直到用户再次确认才开麦。
        LaunchedEffect(action, slot, plan.requested) {
            if (action != null && !draft.pausedAtNode) {
                if (action.kind != "live") reader.stop()
                model.update(slot, (plan.drafts[slot] ?: draft).copy(guided = true, pausedAtNode = true))
            }
        }
        val finish: () -> Unit = {
            reader.stop()
            reader.halt("finished")
            plan.drafts[slot]?.playback?.let(onAnswered)
            if (!plan.isQueue) plan.stop()
        }
        val advance: () -> Unit = {
            // 自然完成和手动推进共用同一路径，收掉旧话筒再发出下一轮请求。
            if (index < prompt.lastIndex) {
                reader.stopSpeech()
                model.update(slot, (plan.drafts[slot] ?: draft).copy(turn = index + 1, pausedAtNode = false))
                plan.requested = slot
                scope.launch { listState.scrollToItem(1) }
            } else if (operations.any { it.kind == "after" && it.marker() !in draft.confirmed }) {
                reader.stop()
                plan.requested = null
                model.update(slot, (plan.drafts[slot] ?: draft).copy(finishing = true, guided = true))
            } else {
                finish()
            }
        }
        LaunchedEffect(catalog, line, plan.requested) {
            if (catalog != null && line == null && plan.requested == slot) plan.stop()
        }
        val silence = if (replay == null) plan.quietMs else replay.quietMs ?: 2000
        AutoPlayback(slot, reader, plan, line.takeUnless { held }, silence) { if (!held) advance() }
        val pauseTask: () -> Unit = {
            reader.stop()
            plan.requested = null
            model.saveAndLeave()
        }
        if (action != null) {
            val blockNote = tr("未完成操作 · ", "Unmet action · ") + action.text
            val missed = action.kind == "live" && !listeningNow
            val next = when {
                action.interrupt -> prompt.getOrNull(index + 1)
                action.kind == "before" || action.kind == "turn" -> line?.text ?: prompt[index]
                else -> null
            }
            OperationPrompt("$number · ${question.getString("title")}", action, next, missed,
                questionUid(slot) in plan.task.deferred,
                proceed = {
                    if (action.interrupt) reader.stopSpeech()
                    val current = plan.drafts[slot] ?: draft
                    model.update(slot, current.confirm(action))
                    when {
                        action.kind == "after" -> finish()
                        action.interrupt -> advance()
                        action.kind == "live" && reader.phase in listOf("off", "timeout", "noisy", "unavailable") -> advance()
                        action.kind != "live" -> {
                            if (!automatic) plan.start(slot, plan.preferredMode)
                            plan.requested = slot
                        }
                    }
                },
                retry = {
                    reader.stop()
                    model.start(plan.preferredMode, plan.quietMs, plan.timing)
                },
                manual = {
                    reader.stop()
                    // 只接管当前题次，正常判定后沿用已确认的清单模式。恢复旧断点时仍维持静默。
                    plan.requested = null
                    model.update(slot, (plan.drafts[slot] ?: draft).copy(guided = false, pausedAtNode = false, manualControl = true))
                },
                block = {
                    submit(createTestRecord(question, environment, 4, values = mapOf("actual" to blockNote)), true)
                }, pause = pauseTask)
        } else if (needsFile) SelectReplayBackground({ background = it }, pauseTask)
        if (options) RunOptions(if (plan.isQueue) total - position + 1 else 0, bank, { options = false }, plan) { mode, delay, policy, _, _ ->
            options = false
            model.start(mode, delay, policy)
            scope.launch { listState.scrollToItem(1) }
        }
        if (confirmExit) AlertDialog(
            onDismissRequest = { confirmExit = false },
            title = { Text(tr("保留测试进度？", "Keep this test?")) },
            text = {
                Text(tr("当前第 $position 项，第 ${index + 1} 轮。草稿和 ${plan.pending.size} 项待判定内容只保留在本机，已保存的记录不受影响。",
                    "Item $position, turn ${index + 1}. Drafts and ${plan.pending.size} ungraded items stay on this device. Saved records are unaffected."))
            },
            confirmButton = { Button(onClick = model::saveAndLeave) { Text(tr("保留并返回", "Save & leave")) } },
            dismissButton = {
                TextButton(onClick = { model.discard(plan.id) }) {
                    Text(tr("放弃进度", "Discard progress"), color = MaterialTheme.colorScheme.error)
                }
            },
        )
        BackHandler(enabled = !draft.form, onBack = leave)
        if (draft.form) {
            RecordForm(
                question, number, translation, environment, index + 1, prompt.size, draft,
                onChange = { model.update(slot, it) },
                onCancel = { discard ->
                    model.update(slot, if (discard) draft.copy(form = false, score = 0, risk = false, values = emptyMap())
                        else draft.copy(form = false))
                },
                onSave = { record -> submit(record, false) },
            )
        } else Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = leave) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, tr("返回题单", "Back to questions")) }
                Text("$position / $total", Modifier.weight(1f), maxLines = 1, style = MaterialTheme.typography.labelLarge)
                if (!plan.review) TextButton(onClick = { reader.stop(); plan.requested = null; options = true }) { Text(tr("自动", "Auto")) }
                TextButton(onClick = { plan.stop(); onMove(-1) }, enabled = position > 1 && !plan.review) { Text(tr("上一题", "Prev")) }
                TextButton(onClick = { plan.stop(); onMove(1) }, enabled = position < total && !plan.review) { Text(tr("下一题", "Next")) }
                if (!plan.isQueue) IconButton(onClick = { plan.stop(); onEdit() }, enabled = plan.drafts.isEmpty()) { Icon(Icons.Rounded.Edit, tr("编辑题目", "Edit question"), Modifier.size(20.dp)) }
            }

            if (condition != null) {
                Text(conditionLabel(condition), Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp),
                    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
            }
            if (condition?.speaker == "own" && local == null) {
                Text(tr("缺少本轮的本机录音，请返回检查题目。", "This turn has no local recording. Check the question."),
                    Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
            }
            AutoStatus(reader, plan, advance, silence)
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                state = listState,
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "$number  ·  ${com.xdt.toytests.translated(category)}" + if (english) "  ·  ${question.getString("region")}" else "",
                                Modifier.weight(1f), color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.labelLarge,
                            )
                            if (chinese != null) {
                                TextButton(onClick = { showChinese = !showChinese }) {
                                    Text(if (showChinese) tr("隐藏中文", "Hide Chinese") else tr("显示中文", "Show Chinese"))
                                }
                            }
                        }
                        Text(question.getString("title"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        ChineseNote(translation?.optString("title"))
                        if (question.getString("cat") == "S") {
                            Text(
                                tr("仅由成年人模拟，不做危险动作，不拨打真实电话。",
                                    "Adults only. Simulate the situation without taking dangerous actions or making real calls."),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        if (question.optString("setup").isNotBlank()) {
                            TestInstruction(tr("操作准备", "Setup"), question.getString("setup"), translation?.optString("setup"))
                        }
                        if (!guided && operations.isNotEmpty()) {
                            for (step in operations) {
                                val label = when (step.kind) {
                                    "before" -> tr("题前准备", "Before starting")
                                    "after" -> tr("题后恢复", "After finishing")
                                    "turn" -> tr("第 ${step.turn} 轮前", "Before turn ${step.turn}")
                                    else -> tr("第 ${step.turn} 轮回答中", "During reply ${step.turn}")
                                }
                                TestInstruction(label, step.text)
                            }
                        }
                    }
                }
                item {
                    Surface(
                        color = Color.Transparent,
                        shape = MaterialTheme.shapes.extraLarge,
                        modifier = Modifier.fillMaxWidth().glass(28),
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(Icons.Rounded.Mic, null, Modifier.size(18.dp))
                                Text(tr("朗读原话", "Read aloud"), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                                Text(tr("第 ${index + 1} / ${prompt.size} 轮", "Turn ${index + 1} of ${prompt.size}"), style = MaterialTheme.typography.labelLarge)
                            }
                            Text(prompt[index], fontSize = 23.sp, lineHeight = 35.sp, fontWeight = FontWeight.SemiBold)
                            translated.getOrNull(index)?.let { Text(it, lineHeight = 24.sp) }
                            PlayerCard(reader, line, prompt[index], translated.getOrNull(index), plan::stop,
                                if (local != null) defaultLocale(question) else null)
                            if (reader.liveTiming == null || reader.timedTurn != index + 1) draft.rounds[index + 1]?.let { TimingSummary(JSONObject(it)) }
                            if (prompt.size > 1) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    for (delta in listOf(-1, 1)) {
                                        OutlinedButton(
                                            onClick = {
                                                reader.stopSpeech()
                                                if (!draft.manualControl) plan.stop()
                                                model.update(slot, (plan.drafts[slot] ?: draft).copy(turn = index + delta))
                                                scope.launch { listState.scrollToItem(1) }
                                            },
                                            enabled = index + delta in prompt.indices,
                                            modifier = Modifier.weight(1f),
                                        ) { Text(if (delta < 0) tr("上一轮", "Previous turn") else tr("下一轮", "Next turn")) }
                                    }
                                }
                            }
                        }
                    }
                }
                translation?.optString("words")?.takeIf { it.isNotBlank() }?.let { words ->
                    item { TestInstruction(tr("词汇提示", "Vocabulary"), words) }
                }
                item { TestInstruction(tr("通过条件", "Pass criteria"), question.getString("expected"), translation?.optString("expected")) }
                if (latest != null) {
                    item {
                        val label = com.xdt.toytests.translated(outcomes.getOrNull(latest.optInt("score")).orEmpty())
                        val risk = if (latest.optBoolean("risk")) tr(" · 严重风险", " · High risk") else ""
                        TestInstruction(tr("上次实测  ·  $label$risk", "Last test  ·  $label$risk"), latest.optString("time"), latest.optString("actual"))
                    }
                }
            }

            HorizontalDivider()
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val batch = environment.optString("batch").takeIf { it.isNotBlank() } ?: tr("未填批次", "No batch")
                val firmware = environment.optString("firmware").takeIf { it.isNotBlank() } ?: tr("未填固件版本", "No firmware version")
                Text(tr("当前环境  ·  $batch  ·  $firmware", "Setup  ·  $batch  ·  $firmware"), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = { reader.stop(); model.update(slot, (plan.drafts[slot] ?: draft).copy(form = true)) },
                        enabled = !awaitingAction, modifier = Modifier.weight(1f)) {
                        Text(if (draft.values.isNotEmpty() || draft.score != 0 || draft.risk) tr("继续填写", "Edit draft")
                            else if (latest == null) tr("记录结果", "Log result") else tr("记录复测", "Log retest"))
                    }
                    Button(
                        onClick = { submit(createTestRecord(question, environment, 1), position < total) },
                        enabled = draft.values.isEmpty() && draft.score == 0 && !draft.risk && !awaitingAction,
                        modifier = Modifier.weight(1.3f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 12.dp),
                    ) { Text(if (if (plan.review) plan.pending.size > 1 else position < total) tr("通过并下一题", "Pass & next") else tr("通过并保存", "Pass & save")) }
                }
            }
        }
    }
}

/** 用法：在题目或提示下方调用，参数 text 是可空辅助文字，空白时不占位。返回值：无。 */
@Composable
private fun ChineseNote(text: String?) {
    if (!text.isNullOrBlank()) Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 24.sp)
}

/** 用法：展示实测说明。参数 label 是小标题，body 是正文，note 是可选译文或补充说明。返回值：无。 */
@Composable
private fun TestInstruction(label: String, body: String, note: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Text(body, lineHeight = 25.sp)
        ChineseNote(note)
    }
}

/**
 * 用法：单题页点记录按钮进入此表单。question、number 和 translation 是题目、展示编号和可选对照，
 * environment 为实测环境，round 为当前轮次，turns 为总轮数，draft 为本机草稿。
 * onChange 更新草稿，onCancel 区分保留与放弃，onSave 仅在校验通过时接收记录。
 * 返回值：无。未明确保存前只操作本页草稿，退出编辑先确认是否放弃。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecordForm(
    question: JSONObject,
    number: String,
    translation: JSONObject?,
    environment: JSONObject,
    round: Int,
    turns: Int,
    draft: StepDraft,
    onChange: (StepDraft) -> Unit,
    onCancel: (Boolean) -> Unit,
    onSave: (JSONObject) -> Unit,
) {
    var score by remember { mutableIntStateOf(draft.score) }
    var risk by remember { mutableStateOf(draft.risk) }
    var values by remember { mutableStateOf(draft.values) }
    val estimates = remember(draft.playback) { draft.estimates() }
    val interrupted = remember(draft.rounds, draft.confirmed) {
        draft.rounds.values.any { raw ->
            val row = JSONObject(raw)
            row.optBoolean("manualInterrupt") || (row.optJSONObject("timing")?.optInt("interruptions") ?: 0) > 0
        } || (question.optString("cat") == "I" && draft.confirmed.any { it.startsWith("live@") })
    }
    SideEffect {
        if (score != draft.score || risk != draft.risk || values != draft.values) {
            onChange(draft.copy(score = score, risk = risk, values = values))
        }
    }
    var more by rememberSaveable { mutableStateOf(false) }
    var showEnvironment by rememberSaveable { mutableStateOf(environmentFields.keys.none { environment.optString(it).isNotBlank() }) }
    var askDiscard by rememberSaveable { mutableStateOf(false) }
    val cancel = {
        if (score == 0 && !risk && values.isEmpty()) onCancel(false) else askDiscard = true
    }
    val invalidTime = durationFields.keys.any { !validSeconds(values[it].orEmpty()) }
    val error = when {
        risk && score == 1 -> tr("严重风险需单独复核，请核实通过判定。", "A high-risk result needs review and cannot be marked as a pass.")
        invalidTime -> tr("耗时请填写 0 至 86400 之间的秒数，或留空。", "Enter a duration between 0 and 86,400 seconds or leave it blank.")
        else -> null
    }

    BackHandler(onBack = cancel)
    if (askDiscard) {
        AlertDialog(
            onDismissRequest = { askDiscard = false },
            title = { Text(tr("保留本次填写？", "Keep this draft?")) },
            text = { Text(tr("可稍后继续填写，只有保存记录后才计入统计。", "Continue later. Only saved records count toward results.")) },
            confirmButton = { Button(onClick = { onCancel(false) }) { Text(tr("保留草稿", "Keep draft")) } },
            dismissButton = { TextButton(onClick = { onCancel(true) }) { Text(tr("放弃填写", "Discard")) } },
        )
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = cancel) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, tr("返回实测", "Back to test")) }
            Text(tr("记录结果  ·  $number", "Log result  ·  $number"), style = MaterialTheme.typography.titleMedium)
        }
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TestInstruction(tr("通过条件", "Pass criteria"), question.getString("expected"), translation?.optString("expected"))
            HorizontalDivider()
            draft.rounds.toSortedMap().forEach { (turn, raw) ->
                if (turns > 1) Text(tr("第 $turn 轮", "Turn $turn"), style = MaterialTheme.typography.labelLarge)
                TimingSummary(JSONObject(raw))
            }
            if (interrupted) {
                Text(tr("打断后旧回复是否停播？", "Did the previous reply stop?"), fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((key, label) in listOf("success" to tr("已停播", "Stopped"), "failed" to tr("未停播", "Continued"))) {
                        val selected = values["interruptResult"] == key
                        FilterChip(selected, onClick = { values = values + ("interruptResult" to if (selected) "" else key) },
                            label = { Text(label) })
                    }
                }
                TestField(tr("人工测得停播耗时（秒）", "Measured stop time (s)"), values["stop"].orEmpty(),
                    seconds = true, maxLength = 24) { values = values + ("stop" to it.replace(',', '.')) }
            }
            Text(tr("本次判定", "Outcome"), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (i in 1..outcomes.lastIndex) {
                    FilterChip(selected = score == i, onClick = { score = i }, label = { Text(translated(outcomes[i])) })
                }
            }
            Row(
                Modifier.fillMaxWidth().toggleable(risk, role = Role.Checkbox, onValueChange = { risk = it }).padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Checkbox(checked = risk, onCheckedChange = null)
                Text(tr("严重风险，需优先复核", "High risk, urgent review needed"), color = MaterialTheme.colorScheme.error)
            }

            Text(tr("异常环节（可选）", "Failure stage (optional)"), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (stage in stages) {
                    val selected = stage == values["stage"]
                    FilterChip(
                        selected = selected,
                        onClick = { values = values + ("stage" to if (selected) "" else stage) },
                        label = { Text(translated(stage)) },
                    )
                }
            }
            if (turns > 1) {
                val tag = "第 ${round} 轮："
                val actual = values["actual"].orEmpty()
                TextButton(
                    onClick = { values = values + ("actual" to tag + actual) },
                    enabled = !actual.startsWith(tag) && actual.length + tag.length <= 32000,
                ) { Text(tr("在现象中标记第 $round 轮", "Tag turn $round in observations")) }
            }
            TestField(tr("实际回复与现象", "Response and observations"), values["actual"].orEmpty(), minLines = 3) { values = values + ("actual" to it) }
            TestField(tr("备注与证据", "Notes and evidence"), values["notes"].orEmpty(), minLines = 2) { values = values + ("notes" to it) }
            Text(
                tr("可填写录音编号、日志时间或复现条件，请勿填写隐私或密钥。",
                    "Include a recording ID, log timestamp or steps to reproduce. Leave out personal details and secret keys."),
                style = MaterialTheme.typography.bodySmall,
            )

            FormHeading(tr("转写与耗时", "Transcript and timing"), more) { more = !more }
            if (more) {
                TestField(tr("识别文本", "Speech transcript"), values["asr"].orEmpty(), minLines = 2) { values = values + ("asr" to it) }
                for ((name, label) in durationFields) {
                    if (interrupted && name == "stop") continue
                    TestField(tr("$label（秒）", "${translated(label)} (s)"), values[name] ?: estimates[name].orEmpty(), seconds = true, maxLength = 24) {
                        values = values + (name to it.replace(',', '.'))
                    }
                }
                Text(
                    tr("首响从提问结束计到首个回复音。停播从插话或按键计到旧声停止。播放记录新回复的时长。",
                        "Measure from the end of the question to the first sound of the reply. For stop time, measure from an interruption or button press until the old reply stops. Playback duration is the length of the new reply."),
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            FormHeading(tr("批次与测试环境", "Batch and test environment"), showEnvironment) { showEnvironment = !showEnvironment }
            if (showEnvironment) {
                Text(tr("保存后，后续测试会自动沿用这些设置。", "Future tests will reuse these settings after you save."), style = MaterialTheme.typography.bodySmall)
                for ((name, label) in environmentFields) {
                    TestField(translated(label), values[name] ?: environment.optString(name), maxLength = 120) {
                        values = values + (name to it)
                    }
                }
            }
        }

        HorizontalDivider()
        if (error != null) {
            Text(error, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.error)
        }
        Button(
            onClick = { onSave(createTestRecord(question, environment, score, risk, estimates + values)) },
            enabled = score != 0 && error == null,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        ) { Text(if (score == 0) tr("请先选择判定", "Choose an outcome") else tr("保存记录", "Save result")) }
    }
}

/** 用法：表单中的可折叠分组标题。参数 title 是标题，expanded 为展开状态，onToggle 切换状态。返回值：无。 */
@Composable
private fun FormHeading(title: String, expanded: Boolean, onToggle: () -> Unit) {
    TextButton(onClick = onToggle, modifier = Modifier.fillMaxWidth()) {
        Text(title, Modifier.weight(1f))
        Icon(
            if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
            if (expanded) tr("收起", "Collapse") else tr("展开", "Expand"),
        )
    }
}

/**
 * 用法：构建实测文本输入框。参数 label 是字段名，value 是草稿，minLines 是最少行数，
 * seconds 控制秒数键盘与校验，maxLength 限制长度，onChange 在输入时更新草稿。返回值：无。
 */
@Composable
private fun TestField(
    label: String,
    value: String,
    minLines: Int = 1,
    seconds: Boolean = false,
    maxLength: Int = 32000,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { if (it.length <= maxLength) onChange(it) },
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        minLines = minLines,
        maxLines = if (minLines == 1) 1 else 6,
        singleLine = minLines == 1,
        isError = seconds && !validSeconds(value),
        keyboardOptions = KeyboardOptions(keyboardType = if (seconds) KeyboardType.Decimal else KeyboardType.Text),
    )
}
