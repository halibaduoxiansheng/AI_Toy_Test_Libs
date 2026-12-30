package com.xdt.toytests

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** 用法：传入上次测试环境 initial，返回仅在当前确认窗口内可编辑的环境快照，旋转屏幕后沿用草稿。 */
@Composable
internal fun rememberEnvironment(initial: JSONObject): MutableState<String> =
    rememberSaveable { mutableStateOf(initial.toString()) }

/** 用法：传入窗口的环境草稿 state，显示三项非必填信息。无返回值，跳过时清空本次三项，避免误挂旧固件。 */
@Composable
internal fun EnvironmentFields(state: MutableState<String>) {
    val fields = listOf("firmware" to tr("固件版本", "Firmware"), "device" to tr("设备代号", "Device"),
        "batch" to tr("批次", "Batch"))
    val env = remember(state.value) { JSONObject(state.value) }
    Text(tr("本次环境 · 可修改或留空", "Test setup · Optional"), style = MaterialTheme.typography.titleSmall)
    for ((key, name) in fields) {
        OutlinedTextField(env.optString(key), { input ->
            state.value = JSONObject(state.value).put(key, input.take(120)).toString()
        }, Modifier.fillMaxWidth(), label = { Text(name) }, singleLine = true)
    }
    TextButton(onClick = {
        val blank = JSONObject(state.value)
        fields.forEach { blank.put(it.first, "") }
        state.value = blank.toString()
    }) { Text(tr("本次跳过这三项", "Leave these three fields blank")) }
}

/** 用法：传入待执行题号 ids 和当前题库 bank。返回实际需要人工配合的题号集合，重复题只解析一次。 */
internal fun interactiveIds(ids: List<String>, bank: QuestionBank): Set<String> =
    ids.distinct().filterTo(linkedSetOf()) { uid -> bank.byId[uid]?.let { operationsOf(it).isNotEmpty() } == true }

/** 用法：传入需要人工配合的题次数 count 和是否推迟的状态 later。无返回值，推迟只调整顺序，不虚构判定。 */
@Composable
internal fun HandlingChoice(count: Int, later: MutableState<Boolean>) {
    if (count <= 0) return
    Text(tr("有 $count 项需要人工操作", "$count items need your help"), color = MaterialTheme.colorScheme.primary)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(!later.value, { later.value = false }, label = { Text(tr("按顺序暂停", "Pause in order")) })
        FilterChip(later.value, { later.value = true }, label = { Text(tr("最后处理", "Do last")) })
    }
    if (later.value) Text(tr("先测其余项目，再依次提示人工操作。推迟不计成绩。",
        "Run other items first. Deferred items still need your input and have no grade yet."),
        style = MaterialTheme.typography.bodySmall)
}

/** 用法：传入待启动的计时设置 timing，启用延时打断时说明人工操作的优先顺序。无返回值。 */
@Composable
internal fun LiveStepNotice(timing: TimingPolicy) {
    if (timing.interruptUid.isBlank()) return
    Text(tr("如果某轮需要在回答中手动操作，手机会提示你操作，并暂停该轮的自动打断。",
        "If a turn requires a manual action during the reply, it will prompt you instead of running a timed interruption."),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
}

/** 用法：从核对结果 item 获取当前语言的风险提示，返回空串表示可以直接还原。 */
@Composable
private fun replayNote(item: ReplayItem): String = when (item.problem) {
    "deleted" -> tr("原题已删除，仅可查看历史", "Question removed. History only.")
    "changed" -> tr("话术、操作、音源或通过条件有变，请核对后普通复测", "Script, steps, source or criteria changed. Review before a regular retest.")
    "own" -> tr("请回题目编辑页重新录制或导入录音", "Re-record or import the missing audio in the editor.")
    "missing" -> tr("缺少完整逐轮参数或打断话术，请普通复测", "Incomplete playback or interruption details. Use a regular retest.")
    else -> listOfNotNull(
        if (item.turns.any { it.condition.scene == "custom" }) tr("开播前需重选原背景文件", "Select the original background before playback") else null,
        if (item.turns.any { it.condition.speaker == "own" }) tr("请确认本机录音未更换", "Check the original recording is unchanged") else null,
    ).joinToString(" · ")
}

/**
 * 用法：从失败页、对比或报告传入原记录 rows、题库 bank、关闭 dismiss、普通复测 ordinary 和原条件复测 begin。
 * 无返回值。只把预检通过的题次交给锁定播放器。缺失项必须明确选择普通复测，不用默认条件冒充原条件。
 */
@Composable
internal fun ConfirmReplay(
    rows: List<JSONObject>, bank: QuestionBank, dismiss: () -> Unit, ordinary: (List<String>) -> Unit,
    begin: (List<ReplayItem>, AdvanceMode, JSONObject, Set<String>) -> Unit,
) {
    val env = rememberEnvironment(bank.environment)
    val context = LocalContext.current.applicationContext
    val catalog = rememberSpeechIndex()
    val checked by produceState<List<ReplayItem>?>(null, rows, catalog, bank) {
        if (catalog != null) value = withContext(Dispatchers.IO) { checkReplays(context, bank, rows, catalog) }
    }
    val ready = remember(checked) { checked.orEmpty().filter { it.problem.isBlank() } }
    val other = remember(checked) { checked.orEmpty().filter { it.problem.isNotBlank() && it.uid in bank.byId }.map { it.uid }.distinct() }
    val manual = remember(ready) { interactiveIds(ready.map { it.uid }, bank) }
    // 旧版没有标记现场插话，手动完成的记录也可能没有这个标记。保留逐轮参数，同时说明自动执行的差异。
    val unmarked = remember(ready, bank) {
        ready.any { item ->
            item.uid in manual && operationsOf(bank.byId.getValue(item.uid)).any { step ->
                step.interrupt && item.turns.getOrNull(step.turn - 1)?.manualInterrupt != true
            }
        }
    }
    val later = rememberSaveable { mutableStateOf(false) }
    var mode by rememberSaveable { mutableStateOf(AdvanceMode.QUESTION) }
    val automaticRequired = ready.any { item -> item.turns.any { it.timing.interruptUid.isNotBlank() || it.manualInterrupt } }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(tr("按原条件复测", "Retest with original settings")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                if (checked == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else {
                    Text(tr("可还原 ${ready.size} / ${rows.size} 项，按原记录逐轮执行。",
                        "${ready.size} of ${rows.size} items can be restored, turn by turn."))
                    val versions = rows.map { it.optJSONObject("env")?.optString("firmware").orEmpty() }
                        .filter(String::isNotBlank).distinct().joinToString(limit = 4)
                    if (versions.isNotBlank()) Text(tr("原固件  $versions", "Original firmware  $versions"))
                    val warnings = remember(checked) {
                        checked.orEmpty().filter { it.problem.isNotEmpty() || it.turns.any { t ->
                            t.condition.scene == "custom" || t.condition.speaker == "own"
                        } }.distinctBy { item -> listOf(item.uid, item.problem, item.turns.any { it.condition.scene == "custom" },
                            item.turns.any { it.condition.speaker == "own" }) }.sortedBy { it.problem.isEmpty() }
                    }
                    for (item in warnings.take(12)) {
                        val note = replayNote(item)
                        if (note.isNotBlank()) Text("${item.uid} · $note", color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall)
                    }
                    if (warnings.size > 12) Text(tr("部分项目未展开，请分批选择核对。", "Select smaller groups to review every item."))
                    if (other.isNotEmpty()) OutlinedButton(onClick = { ordinary(other) }) {
                        Text(tr("仅普通复测无法还原的 ${other.size} 题", "Regular retest for ${other.size} unavailable questions"))
                    }
                    if (ready.isNotEmpty()) {
                        EnvironmentFields(env)
                        Text(tr("自动模式将在播放后使用麦克风，仅检测回话。旧记录未保存安静时长时使用 2 秒。",
                            "Auto mode uses the mic for reply detection only. Missing silence settings default to 2 seconds."),
                            style = MaterialTheme.typography.bodySmall)
                        for ((key, label) in listOf(AdvanceMode.QUESTION to tr("自动换轮，逐题判定", "Auto, grade each"),
                            AdvanceMode.LIST to tr("自动连续，最后判定", "Auto, grade at end"),
                            AdvanceMode.MANUAL to tr("手动播放", "Manual playback"))) {
                            if (key != AdvanceMode.MANUAL || !automaticRequired)
                                FilterChip(mode == key, { mode = key }, label = { Text(label) })
                        }
                        if (mode != AdvanceMode.MANUAL) {
                            if (unmarked) Text(tr("有些原记录未标记现场插话。自动模式会按当前题目提示插话，请核对原测试方式。",
                                "Some original runs have no live interruption marker. Check the original procedure before following the current prompts."),
                                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            HandlingChoice(ready.count { it.uid in manual }, later)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                begin(ready, mode, JSONObject(env.value), if (later.value && mode != AdvanceMode.MANUAL) manual else emptySet())
            }, enabled = ready.isNotEmpty()) { Text(tr("开始复测 ${ready.size} 项", "Retest ${ready.size} items")) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(tr("取消", "Cancel")) } },
    )
}
