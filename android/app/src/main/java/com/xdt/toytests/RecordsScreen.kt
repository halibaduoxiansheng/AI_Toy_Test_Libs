package com.xdt.toytests

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale
import kotlin.math.roundToInt

private val resultNames = mapOf("1" to "通过", "2" to "部分通过", "3" to "失败", "4" to "阻塞", "5" to "不适用")
private val environmentNames = mapOf(
    "batch" to "批次", "tester" to "测试人", "device" to "设备代号", "firmware" to "固件版本",
    "model" to "模型版本", "mode" to "对话模式", "network" to "网络环境", "memory" to "记忆开关",
)

/** 用法：传入历史题目快照，返回与网页一致的完整题号，避免同编号的中英文题混淆。 */
internal fun recordCode(question: JSONObject): String =
    (if (question.optString("lang") == "zh") "CN-" else "EN-") + question.optString("id")

/** 用法：传入记录快照 record，按当前界面语言返回题号及本次测试的序号，不修改快照本身。 */
@Composable
private fun recordHeading(record: JSONObject): String {
    val run = record.optInt("run")
    return recordCode(record.getJSONObject("q")) + "  ·  " + tr("第 $run 次", "Run $run")
}

/** 用法：传入用户输入或待检索文字，返回统一全半角和大小写的搜索文本。 */
private fun normalizeRecordText(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)

/**
 * 用法：构建记录列表时为每条历史快照生成一次检索文本。
 * 参数 record 是包含题目与证据的历史记录，categories 是内置分类编号与名称的映射，labels 是界面显示名。
 * 返回可匹配批次、版本、题干、译文、播放场景和实测现象的归一化字符串。
 */
private fun recordText(record: JSONObject, categories: Map<String, String>, labels: Map<String, String>): String {
    val question = record.getJSONObject("q")
    val translation = question.optJSONObject("cn")
    val env = record.getJSONObject("env")
    val text = buildList {
        add(recordCode(question))
        val category = categories[question.optString("cat")].orEmpty()
        add(category)
        add(labels[category].orEmpty())
        add(question.optString("region"))
        add(question.optJSONArray("tags")?.join(" ").orEmpty())
        for (key in listOf("title", "setup", "prompt", "expected", "words")) {
            add(question.optString(key))
            add(translation?.optString(key).orEmpty())
        }
        for (key in listOf("time", "actual", "asr", "notes", "stage")) add(record.optString(key))
        for (key in environmentNames.keys) add(env.optString(key))
        add(record.optJSONObject("suite")?.optString("name").orEmpty())
        add(record.optJSONObject("task")?.optString("title").orEmpty())
        val rounds = record.optJSONArray("rounds")
        for (index in 0 until (rounds?.length() ?: 0)) {
            val played = rounds?.optJSONObject(index) ?: continue
            add(played.optString("text"))
            add(played.optJSONObject("timing")?.optString("interruptText").orEmpty())
        }
        val outcome = resultNames[record.optInt("score").toString()].orEmpty()
        add(outcome)
        add(labels[outcome].orEmpty())
        add(labels[record.optString("stage")].orEmpty())
        if (record.optBoolean("risk")) {
            add("严重风险")
            add(labels["严重风险"].orEmpty())
        }
        record.optJSONObject("playback")?.let { playback ->
            add(playback.optString("text"))
            add(playback.optJSONObject("timing")?.optString("interruptText").orEmpty())
            for (field in listOf("locale", "speaker", "scene", "source")) {
                val value = playback.optString(field)
                add(value)
                add(labels[value].orEmpty())
            }
        }
    }
    return normalizeRecordText(text.joinToString(" "))
}

/**
 * 用法：在底部导航的记录页调用，显示筛选后的统计和从新到旧的实测明细。
 * 参数 records 按保存先后排列，questionIds 为当前题库可用的内部标识集合，
 * onRetest 接收需要重新测试的原题标识，categories 为分类编号与中文名称的映射。
 * reportId 指向刚完成或从历史选中的任务，onReport 切换报告，传空表示关闭。
 * onReportRetest 接收待复测的原始快照，onCompare 打开固件对比。
 * 返回 Unit。页面只读取记录，题库更新或删除题目后依然展示当时的原话。
 */
@Composable
fun RecordsScreen(
    records: List<JSONObject>,
    questionIds: Set<String>,
    onRetest: (String) -> Unit,
    categories: Map<String, String> = emptyMap(),
    reportId: String?,
    onReport: (String?) -> Unit,
    onReportRetest: (List<JSONObject>) -> Unit,
    onCompare: () -> Unit,
) {
    var history by rememberSaveable { mutableStateOf(reportId != null) }
    var filteredReport by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var batch by rememberSaveable { mutableStateOf("") }
    var score by rememberSaveable { mutableStateOf("") }
    var riskOnly by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val showTop by remember { derivedStateOf { listState.firstVisibleItemIndex > 0 } }
    val batches = remember(records) {
        records.asReversed().map { it.getJSONObject("env").optString("batch") }
            .filter { it.isNotBlank() }.associateWith { it }
    }
    // 只把界面展示名加入检索索引；批次名、备注和原话始终沿用测试时的原文。
    val stageKeys = remember(records) { records.map { it.optString("stage") }.filter(String::isNotBlank).distinct() }
    val labels = mutableMapOf<String, String>()
    val results = mutableMapOf<String, String>()
    for ((key, name) in resultNames) {
        val value = translated(name)
        results[key] = value
        labels[name] = value
    }
    for (name in categories.values + stageKeys) labels[name] = translated(name)
    for (code in listOf("zh-CN", "zh-HK", "en-US", "en-GB", "en-AU")) labels[code] = localeLabel(code)
    for (code in listOf("female", "male", "boy", "girl", "senior", "soft", "fast", "own")) labels[code] = speakerLabel(code)
    for (code in listOf("quiet", "city", "mall", "cafe", "metro", "school", "home", "rain", "crowd", "park",
        "shore", "office", "construction", "car", "market", "kitchen", "station", "fan", "custom")) {
        labels[code] = sceneLabel(code)
    }
    labels["严重风险"] = tr("严重风险", "High risk")
    labels["asset"] = tr("内置语音", "Built-in audio")
    labels["recording"] = tr("我的录音", "My recording")
    labels["tts"] = tr("本机语音合成", "Device TTS")
    for (field in environmentNames.values) labels[field] = translated(field)
    val words = ReportWords(LocalEnglish.current, labels, categories)

    // 任务报告直接按任务编号读取。即使记录页保留了上一次的筛选，也不会截掉本次结果。
    if (reportId != null) {
        val task = remember(records, reportId) { reportTask(records, reportId) }
        // 新任务结束后始终显示自己的概览，不能沿用上一份报告停留的异常详情页。
        key(reportId) {
            ReportPage(task, words, questionIds, onBack = {
                history = true
                filteredReport = false
                onReport(null)
            }, onRetest = onReportRetest, onCompare = onCompare)
        }
        return
    }
    if (history) {
        ReportHistory(records, words, { history = false }, onReport)
        return
    }

    val index = remember(records, categories, labels) {
        records.asReversed().map { it to recordText(it, categories, labels) }
    }
    // 导入另一份题库后，旧筛选中的批次可能已不存在，避免把新库误显示为空。
    val activeBatch = batch.takeIf { it in batches }.orEmpty()
    val visible = remember(index, query, activeBatch, score, riskOnly) {
        val keywords = normalizeRecordText(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
        index.mapNotNull { (record, text) ->
            record.takeIf {
                (activeBatch.isEmpty() || activeBatch == it.getJSONObject("env").optString("batch")) &&
                    (score.isEmpty() || score == it.optInt("score").toString()) &&
                    (!riskOnly || it.optBoolean("risk")) && keywords.all { word -> word in text }
            }
        }
    }

    if (filteredReport) {
        val summary = remember(visible, words) {
            ReportTask(words.text("筛选汇总", "Filtered summary"), visible.asReversed())
        }
        ReportPage(summary, words, questionIds, { filteredReport = false }, onReportRetest, onCompare)
        return
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ReportTabs(false, Modifier.weight(1f)) { history = true }
            if (showTop) {
                IconButton(onClick = { scope.launch { listState.scrollToItem(0) } }) {
                    Icon(Icons.Default.ArrowUpward, contentDescription = tr("回到筛选区", "Back to filters"))
                }
            }
            TextButton(
                enabled = query.isNotEmpty() || activeBatch.isNotEmpty() || score.isNotEmpty() || riskOnly,
                onClick = {
                    query = ""
                    batch = ""
                    score = ""
                    riskOnly = false
                    scope.launch { listState.scrollToItem(0) }
                },
            ) { Text(tr("清空筛选", "Reset")) }
        }

        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (records.isNotEmpty()) {
                item {
                    BankSearchField(query, tr("搜索批次、题号、版本、备注", "Batch, ID, version or notes")) { query = it }
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (batches.isNotEmpty()) BankFilter(tr("全部批次", "All batches"), batches, activeBatch) { batch = it }
                        BankFilter(tr("全部结果", "All results"), results, score) { score = it }
                        FilterChip(
                            selected = riskOnly,
                            onClick = { riskOnly = !riskOnly },
                            shape = RoundedCornerShape(12.dp),
                            label = { Text(labels.getValue("严重风险")) },
                        )
                    }
                }
            }
            if (visible.isEmpty()) {
                item {
                    Column(
                        Modifier.fillMaxWidth().glass().padding(horizontal = 20.dp, vertical = 44.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Default.History, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(if (records.isEmpty()) tr("还没有测试记录", "No results yet") else tr("没有匹配的记录", "No matching results"),
                            fontWeight = FontWeight.SemiBold)
                        Text(
                            if (records.isEmpty()) tr("在题库中选择一道题，完成测试后保存结果。", "Choose a question and save a test result.")
                            else tr("试试其他关键词或清空筛选。", "Try another search or reset the filters."),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            } else {
                item {
                    RecordSummary(visible)
                    OutlinedButton(onClick = { filteredReport = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(tr("生成筛选报告 · ${visible.size} 次", "Report for ${visible.size} filtered results"))
                    }
                }
                items(visible, key = { "record/${it.getString("key")}" }) { record ->
                    RecordCard(record) { selected = record.getString("key") }
                }
            }
        }
    }

    selected?.let { key ->
        records.find { it.getString("key") == key }?.let { record ->
            val uid = record.getJSONObject("q").getString("uid")
            RecordDetails(record, categories, uid in questionIds, onClose = { selected = null }, ordinaryRetest = {
                selected = null
                onRetest(uid)
            }) {
                selected = null
                onReportRetest(listOf(record))
            }
        }
    }
}

/**
 * 用法：在记录列表前显示统计。参数 records 为筛选后的全部实测，包含同题多次复测。
 * 返回 Unit。与网页一致，阻塞和不适用不计入分母，严重风险是独立标记。
 */
@Composable
private fun RecordSummary(records: List<JSONObject>) {
    val counts = remember(records) { records.groupingBy { it.optInt("score") }.eachCount() }
    val passed = counts[1] ?: 0
    val partial = counts[2] ?: 0
    val failed = counts[3] ?: 0
    val risks = remember(records) { records.count { it.optBoolean("risk") } }
    val scored = passed + partial + failed
    val rate = if (scored == 0) "—" else String.format(Locale.ROOT, "%.1f%%", passed * 100.0 / scored)
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().glass().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(tr("严格通过率", "Strict pass rate"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    tr("共 ${records.size} 次实测（含复测）", "Runs incl. retests · ${records.size}"),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                )
            }
            Text(rate, color = colors.primary, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        }
        HorizontalDivider(color = colors.outlineVariant.copy(alpha = .55f))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            val metrics = listOf(
                tr("通过", "Pass") to passed, tr("部分通过", "Partial") to partial,
                tr("失败", "Fail") to failed, tr("风险", "Risk") to risks,
            )
            for ((index, metric) in metrics.withIndex()) {
                val (label, value) = metric
                Column(Modifier.weight(1f)) {
                    Text(
                        value.toString(), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium,
                        color = if (index >= 2 && value > 0) colors.error else colors.onSurface,
                    )
                    Text(label, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                }
            }
        }
        Text(
            tr("通过率仅统计通过、部分通过和失败的记录。", "Pass rate excludes blocked and not applicable results."),
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
        )
    }
}

/** 用法：列表传入实测记录 record 和打开快照的回调 onOpen，展示单次结果摘要，返回 Unit。 */
@Composable
internal fun RecordCard(record: JSONObject, onOpen: () -> Unit) {
    val question = record.getJSONObject("q")
    val env = record.getJSONObject("env")
    val description = listOf(record.optString("time"), env.optString("batch"), env.optString("firmware"),
        record.optJSONObject("suite")?.optString("name").orEmpty())
        .filter { it.isNotBlank() }.joinToString("  ·  ")
    Surface(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth().glass(),
        shape = RoundedCornerShape(24.dp),
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    recordHeading(record),
                    Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                )
                BankScoreLabel(record.optInt("score"), record.optBoolean("risk"))
            }
            Text(question.optString("title"), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
            val actual = record.optString("actual").takeIf(String::isNotBlank) ?: translated(record.optString("stage"))
            if (actual.isNotBlank()) {
                Text(actual, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            }
            record.optJSONObject("playback")?.let { playback ->
                Text(
                    playbackProfile(playback), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                description,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 用法：传入历史播放快照 playback，返回当前语言下的语种、说话人和场景摘要。缺失项不作推断。 */
@Composable
internal fun playbackProfile(playback: JSONObject): String {
    val locale = playback.optString("locale")
    val speaker = playback.optString("speaker")
    val scene = playback.optString("scene")
    return listOf(
        if (locale.isNotBlank()) localeLabel(locale) else "",
        if (speaker.isNotBlank()) speakerLabel(speaker) else "",
        if (scene.isNotBlank()) sceneLabel(scene) else "",
    ).filter(String::isNotBlank).joinToString("  ·  ")
}

/** 用法：传入历史快照 playback 和音量字段名 key，返回显示百分比，旧记录未存此值时返回空串。 */
private fun recordedVolume(playback: JSONObject, key: String): String {
    val gain = playback.optDouble(key, Double.NaN)
    return if (gain.isFinite()) "${(gain * 100).roundToInt()}%" else ""
}

/** 用法：传入保存时的 playback 只读快照。展示真实播放文稿和当时的混音参数，无返回值。 */
@Composable
private fun PlaybackDetails(playback: JSONObject) {
    val turn = playback.optInt("turn")
    val caption = if (turn > 0) tr("第 $turn 轮播放原文", "Spoken text · Turn $turn") else tr("播放原文", "Spoken text")
    RecordField(caption, playback.optString("text"))
    RecordField(tr("语言、说话人与场景", "Language, voice and scene"), playbackProfile(playback))
    val source = when (val type = playback.optString("source")) {
        "recording" -> tr("我的录音", "My recording")
        "asset" -> tr("内置语音", "Built-in audio")
        "tts" -> tr("本机语音合成", "Device TTS")
        else -> type
    }
    RecordField(tr("语音来源", "Speech source"), source)
    if (!playback.isNull("speed")) RecordField(tr("语速", "Speed"), playback.optString("speed") + "×")
    RecordField(tr("人声音量", "Speech volume"), recordedVolume(playback, "speech"))
    if (playback.optString("scene") != "quiet") {
        if (playback.isNull("snr")) RecordField(tr("背景音量", "Background volume"), recordedVolume(playback, "noise"))
        else RecordField(tr("目标信噪比", "Target SNR"), playback.optString("snr") + " dB")
    }
    playback.optJSONObject("timing")?.let { timing ->
        TimingSummary(playback)
        timing.optJSONArray("interruptActualMs")?.let { delays ->
            val values = (0 until delays.length()).mapNotNull { index ->
                (delays.opt(index) as? Number)?.toLong()?.takeIf { it >= 0 }?.let { "$it ms" }
            }
            RecordField(tr("实际打断延时", "Actual interruption delays"), values.joinToString(" · "))
        }
    }
}

/** 用法：传入实测记录 record。返回 Unit，展示方案任务进度及人工确认的打断结果，缺失项不作推断。 */
@Composable
private fun RecordTask(record: JSONObject) {
    val suite = record.optJSONObject("suite")
    if (suite != null) {
        val repeat = suite.optInt("repeat")
        val index = suite.optInt("index")
        val total = suite.optInt("total")
        val description = listOf(
            suite.optString("name"),
            if (repeat > 0) tr("第 $repeat 次重复", "Repetition $repeat") else "",
            if (index in 1..total) tr("任务 $index / $total", "Task $index of $total") else "",
        ).filter(String::isNotBlank).joinToString("  ·  ")
        RecordField(tr("测试方案", "Test suite"), description)
    }
    val result = when (record.optString("interruptResult")) {
        "success" -> tr("成功", "Succeeded")
        "failed" -> tr("失败", "Failed")
        else -> ""
    }
    RecordField(tr("打断结果（人工确认）", "Interruption outcome (manual)"), result)
}

/** 用法：传入包含逐轮快照或旧版单次播放快照的 record。返回 Unit，默认展示最近一轮，可切换查看原始计时和话术。 */
@Composable
private fun RecordPlayback(record: JSONObject) {
    val recent = record.optJSONObject("playback")
    val turns = remember(record) {
        val raw = record.optJSONArray("rounds")
        val items = (0 until (raw?.length() ?: 0)).mapNotNull { raw?.optJSONObject(it) }
        if (items.isEmpty()) listOfNotNull(recent) else items
    }
    if (turns.isEmpty()) return
    val last = turns.indexOfLast { it.optInt("turn") == recent?.optInt("turn") }
    var selected by rememberSaveable(record.optString("key")) { mutableIntStateOf(if (last >= 0) last else turns.lastIndex) }
    HorizontalDivider()
    Text(tr("播放信息", "Playback"), fontWeight = FontWeight.Bold)
    if (turns.size > 1) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(turns.size) { i ->
                val number = turns[i].optInt("turn", i + 1)
                FilterChip(selected == i, onClick = { selected = i }, label = { Text(tr("第 $number 轮", "Turn $number")) })
            }
        }
    }
    PlaybackDetails(turns.getOrElse(selected) { turns.last() })
}

/** 用法：详情传入字段名 label 与实际内容 value，空值自动略过，返回 Unit。 */
@Composable
private fun RecordField(label: String, value: String) {
    if (value.isBlank()) return
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * 用法：点击一条记录后展示只读详情，允许长按复制证据和原始话术。
 * 参数 record 为历史快照，categories 为分类映射，canRetest 表示原题仍在当前题库中，
 * onClose 关闭详情，ordinaryRetest 为原记录页的普通复测，onRetest 请求按原条件复测。
 * 返回 Unit。两个复测入口都不会修改本次结果。
 */
@Composable
internal fun RecordDetails(
    record: JSONObject,
    categories: Map<String, String>,
    canRetest: Boolean,
    onClose: () -> Unit,
    ordinaryRetest: (() -> Unit)? = null,
    onRetest: () -> Unit,
) {
    val q = record.getJSONObject("q")
    val env = record.getJSONObject("env")
    val cn = q.optJSONObject("cn")
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(recordHeading(record), style = MaterialTheme.typography.titleMedium) },
        text = {
            SelectionContainer {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(q.optString("title"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    BankScoreLabel(record.optInt("score"), record.optBoolean("risk"))
                    RecordField(tr("测试时间", "Test time"), record.optString("time"))
                    RecordTask(record)
                    RecordField(tr("异常环节", "Failure stage"), translated(record.optString("stage")))
                    RecordField(tr("实际回复与现象", "Response and observations"), record.optString("actual"))
                    RecordField(tr("备注与证据", "Notes and evidence"), record.optString("notes"))
                    RecordField(tr("识别文本", "Transcript"), record.optString("asr"))
                    val seconds = tr("秒", "s")
                    val timings = listOf("first" to tr("首响", "Response"), "stop" to tr("停播", "Stop"), "length" to tr("播放", "Playback"))
                        .mapNotNull { (key, name) ->
                            record.optString(key).takeIf { it.isNotBlank() }?.let { "$name $it $seconds" }
                        }
                    RecordField(tr("耗时", "Timing"), timings.joinToString("  ·  "))
                    RecordPlayback(record)
                    if (environmentNames.keys.any { env.optString(it).isNotBlank() }) {
                        HorizontalDivider()
                        Text(tr("测试环境", "Test environment"), fontWeight = FontWeight.Bold)
                        for ((key, name) in environmentNames) RecordField(translated(name), env.optString(key))
                    }

                    HorizontalDivider()
                    Text(tr("测试时的题目", "Question at test time"), fontWeight = FontWeight.Bold)
                    if (!canRetest) Text(tr("当前题库已无此题，仍可查看历史内容。", "This question is no longer in the bank. Its original text is preserved here."))
                    val category = q.optString("cat")
                    RecordField(tr("分类与地区", "Category and region"), "${translated(categories[category] ?: category)} / ${q.optString("region")}")
                    RecordField(tr("中文标题", "Chinese title"), cn?.optString("title").orEmpty())
                    for ((key, label) in listOf(
                        "setup" to tr("操作准备", "Setup"), "prompt" to tr("逐轮提问", "Prompts"),
                        "expected" to tr("通过条件", "Pass criteria"),
                    )) {
                        RecordField(label, q.optString(key))
                        RecordField(tr("中文对照", "Chinese translation"), cn?.optString(key).orEmpty())
                    }
                    RecordField(tr("词汇提示", "Vocabulary notes"), cn?.optString("words").orEmpty())
                    val spoken = q.optJSONObject("spoken")
                    RecordField(tr("英语话术", "English prompts"), spoken?.optString("en").orEmpty())
                    RecordField(tr("粤语话术", "Cantonese prompts"), spoken?.optString("yue").orEmpty())
                }
            }
        },
        confirmButton = {
            if (canRetest) Column(horizontalAlignment = Alignment.End) {
                Button(onClick = onRetest) { Text(tr("按原条件复测", "Retest original setup")) }
                ordinaryRetest?.let { action ->
                    TextButton(onClick = action) { Text(tr("回到原题复测", "Open current question")) }
                }
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(tr("关闭", "Close")) } },
    )
}
