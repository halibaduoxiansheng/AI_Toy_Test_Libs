package com.xdt.toytests

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

/** 用法：传入记录 record，展示最近一轮的语种、音色、场景、音量及打断摘要。无返回值，缺项不补默认值。 */
@Composable
internal fun PlaybackConditions(record: JSONObject) {
    val rounds = remember(record) { playedTurns(record) }
    val playback = record.optJSONObject("playback") ?: rounds.lastOrNull() ?: return
    val conditions = mutableListOf(playbackProfile(playback))
    playback.optDouble("speed").takeIf { it.isFinite() && it > 0 }?.let { conditions += "$it×" }
    val description = mutableListOf<String>()
    playback.optDouble("speech").takeIf { it in 0.0..1.0 }?.let {
        description += tr("主音", "Voice") + " ${(it * 100).roundToInt()}%"
    }
    if (playback.optString("scene") != "quiet") {
        val snr = playback.optDouble("snr")
        val noise = playback.optDouble("noise")
        if (snr.isFinite()) description += tr("信噪比", "SNR") + " " + playback.optString("snr") + " dB"
        else if (noise in 0.0..1.0) description += tr("背景", "Background") + " ${(noise * 100).roundToInt()}%"
    }
    val timing = playback.optJSONObject("timing")
    if (timing != null && timing.optInt("interruptCount") > 0) {
        val delay = timing.optDouble("interruptDelayMs")
        val label = if (timing.optBoolean("interruptRandom")) tr("随机打断，最长", "Random, up to")
            else tr("自动打断", "Interrupt at")
        if (delay.isFinite()) description += "$label " + String.format(Locale.ROOT, "%.2f s", delay / 1000)
    }
    if (rounds.any { it.optBoolean("manualInterrupt") }) description += tr("人工插话", "Manual interruption")
    val turn = playback.optInt("turn")
    if (rounds.size > 1) conditions.add(0, tr("第 $turn 轮", "Turn $turn"))
    val style = MaterialTheme.typography.bodySmall
    Text(conditions.filter(String::isNotBlank).joinToString(" · "), style = style, color = MaterialTheme.colorScheme.primary)
    if (description.isNotEmpty()) Text(description.joinToString(" · "), style = style)
    if (rounds.any { it.optString("scene") == "custom" || it.optString("source") == "recording" }) {
        Text(tr("复测前请核对本机音频是否与原文件相同。", "Check that local audio matches the original before retesting."),
            style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 用法：传入标题 title、条件内历史记录 records、关闭 close 和打开某次记录 open。无返回值，倒序浏览所有有效判定。 */
@Composable
internal fun ConditionHistoryDialog(title: String, records: List<JSONObject>, close: () -> Unit, open: (JSONObject) -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("$title · ${records.size}", style = MaterialTheme.typography.titleMedium) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 460.dp)) {
                items(records.asReversed(), key = { it.getString("key") }) { record ->
                    SnapshotLink("#${record.optInt("run")}", record, open)
                    HorizontalDivider()
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(tr("关闭", "Close")) } },
    )
}

/** 用法：传入问题状态 status，返回当前语言下的名称。 */
@Composable
private fun failureLabel(status: FailureStatus) = when (status) {
    FailureStatus.PENDING -> tr("待复测", "Pending")
    FailureStatus.PARTIAL -> tr("部分通过", "Partial")
    FailureStatus.RESOLVED -> tr("已解决", "Resolved")
}

/**
 * 用法：传入同一条件的 entry、勾选状态 selected 及切换 toggle、查看记录 history、逐项复测 retest。
 * 返回 Unit。题目移除时保留详情，禁用复测。缺少历史参数的项目需先核对后才能开始。
 */
@Composable
private fun FailureCard(
    entry: FailureEntry, selected: Boolean, toggle: () -> Unit, history: () -> Unit, retest: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val record = entry.latest
    val question = record.getJSONObject("q")
    val savedAt = record.optString("time")
    Column(Modifier.fillMaxWidth().glass().padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Checkbox(checked = selected, enabled = entry.available, onCheckedChange = { toggle() })
            Column(Modifier.weight(1f)) {
                Text(recordCode(question), color = colors.primary, style = MaterialTheme.typography.labelMedium)
                Text(question.optString("title"), fontWeight = FontWeight.SemiBold)
            }
            BankScoreLabel(record.optInt("score"), record.optBoolean("risk"))
        }
        Text(entry.firmware.ifBlank { tr("未填固件", "No firmware") } + " · " + savedAt, style = MaterialTheme.typography.bodySmall)
        PlaybackConditions(record)
        HorizontalDivider()
        val total = entry.history.size
        Text(tr("有效测试 $total 次 · 失败 ${entry.failures} 次", "$total valid runs · ${entry.failures} failed"),
            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        if (entry.lastFailure.isNotEmpty() && entry.lastFailure != savedAt) {
            Text(tr("最近失败  ${entry.lastFailure}", "Last failure  ${entry.lastFailure}"), style = MaterialTheme.typography.bodySmall)
        }
        entry.verifiedIn?.let { firmware ->
            Text(tr("后续已在 $firmware 验证通过", "Later verified on $firmware"), color = colors.primary)
        }
        val notice = when {
            !entry.available -> tr("原题已删除，仅可查看历史。", "Question removed. History only.")
            entry.changed -> tr("题目已更新，请核对原始话术和判定条件。", "Question changed. Check the prompts and criteria.")
            entry.missing -> tr("播放条件不完整，需核对后普通复测。", "Incomplete playback data. Review settings for a standard retest.")
            else -> ""
        }
        if (notice.isNotBlank()) Text(notice, color = colors.error, style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = history, modifier = Modifier.weight(1f)) { Text(tr("查看记录", "History")) }
            Button(onClick = retest, enabled = entry.available, modifier = Modifier.weight(1.3f)) {
                Text(if (entry.changed || entry.missing) tr("核对并复测", "Review & retest")
                    else tr("按原条件复测", "Retest as saved"))
            }
        }
    }
}

/**
 * 用法：首页进入时传入完整题库 bank、返回回调 onBack 和复测回调 onRetest。
 * 返回 Unit。筛选仅影响当前列表，复测传实际记录，保留同题在多个条件下的独立位置。
 */
@Composable
internal fun FailureScreen(bank: QuestionBank, onBack: () -> Unit, onRetest: (List<JSONObject>) -> Unit) {
    BackHandler(onBack = onBack)
    val data = key(bank) {
        produceState<List<FailureEntry>?>(null) {
            value = withContext(Dispatchers.Default) { failureHistory(bank) }
        }.value
    }
    var firmware by rememberSaveable { mutableStateOf("") }
    var status by rememberSaveable { mutableStateOf(FailureStatus.PENDING) }
    val unknown = tr("未填固件", "No firmware")
    // 给版本值加前缀，使空版本也能单独筛选，避免和“不限”或用户实际填写的名称冲突。
    val versions = remember(data, unknown) {
        data.orEmpty().map { it.firmware }.distinct().associate { "v:$it" to it.ifBlank { unknown } }
    }
    val subset = remember(data, firmware) {
        data.orEmpty().filter { firmware !in versions || "v:${it.firmware}" == firmware }
    }
    val counts = remember(subset) { subset.filter { it.available }.groupingBy { it.status }.eachCount() }
    val visible = remember(subset, status) { subset.filter { it.status == status } }
    val eligible = remember(visible) { visible.filter { it.available } }
    val selected = remember(visible) { mutableStateMapOf<String, Boolean>() }
    var history by remember(bank) { mutableStateOf<FailureEntry?>(null) }
    var detail by remember(bank) { mutableStateOf<JSONObject?>(null) }
    val colors = MaterialTheme.colorScheme

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, tr("返回", "Back")) }
            Text(tr("失败复测", "Retest"), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            BankFilter(tr("全部固件", "All firmware"), versions, firmware) { firmware = it }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (state in FailureStatus.entries) {
                FilterChip(status == state, onClick = { status = state },
                    label = { Text("${failureLabel(state)} ${counts[state] ?: 0}") })
            }
        }
        if (data == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        key(firmware, status) {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Text(tr("同一固件、同题、同播放条件按最近有效判定归类。缺少条件的历史记录单独保留。",
                        "Latest valid result per firmware, question and playback setup. Unknown setups stay separate."),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                if (eligible.size < visible.size) item {
                    val deleted = visible.size - eligible.size
                    Text(tr("另有 $deleted 项原题已删除，仅供查阅。", "Also showing $deleted archived items with removed questions."),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                if (data != null && visible.isEmpty()) item {
                    Text(tr("当前没有符合条件的项目。", "No matching items."), Modifier.padding(vertical = 20.dp))
                }
                items(visible, key = { it.latest.getString("key") }) { entry ->
                    val id = entry.latest.getString("key")
                    FailureCard(entry, id in selected, toggle = {
                        if (selected.remove(id) == null) selected[id] = true
                    }, history = {
                        if (entry.history.size == 1) detail = entry.latest else history = entry
                    }, retest = { onRetest(listOf(entry.latest)) })
                }
            }
        }
        if (eligible.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (selected.isNotEmpty()) TextButton(onClick = selected::clear) { Text(tr("取消选择", "Clear")) }
                Button(onClick = {
                    onRetest(eligible.filter { selected.isEmpty() || it.latest.getString("key") in selected }.map { it.latest })
                }, modifier = Modifier.weight(1f)) {
                    Text(if (selected.isEmpty()) tr("复测当前全部 · ${eligible.size} 项", "Retest all · ${eligible.size}")
                        else tr("复测已选 · ${selected.size} 项", "Retest selected · ${selected.size}"))
                }
            }
        }
    }
    if (detail == null) history?.let { entry ->
        ConditionHistoryDialog(recordCode(entry.latest.getJSONObject("q")), entry.history, { history = null }) { detail = it }
    }
    detail?.let { record ->
        val uid = record.getJSONObject("q").getString("uid")
        RecordDetails(record, emptyMap(), uid in bank.byId, onClose = { detail = null }) {
            detail = null
            history = null
            onRetest(listOf(record))
        }
    }
}
