package com.xdt.toytests

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale

/** 用法：传入全部历史记录 records 和比较维度 field。返回按最近保存顺序排列的非空名称及对应实测次数。 */
private fun comparisonOptions(records: List<JSONObject>, field: String): Map<String, Int> =
    records.asReversed().map { it.getJSONObject("env").optString(field).trim() }
        .filter(String::isNotEmpty).groupingBy { it }.eachCount()

/**
 * 用法：传入侧别 label、可选名称与次数 options、当前值 selected、另一侧值 other 及变更通知 select。
 * 返回 Unit。完整保留用户填写的固件版本和批次名，禁止同一组与自身比较。
 */
@Composable
private fun ComparisonChoice(
    label: String,
    options: Map<String, Int>,
    selected: String,
    other: String,
    select: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = colors.primary)
        Box {
            OutlinedButton(
                onClick = { open = true },
                enabled = options.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
            ) {
                Text(selected.ifEmpty { "—" }, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Rounded.ArrowDropDown, null)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                for ((value, count) in options) {
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(value, fontWeight = if (value == selected) FontWeight.Bold else FontWeight.Normal)
                                Text(tr("实测 $count 次", "$count runs"), style = MaterialTheme.typography.labelSmall)
                            }
                        },
                        enabled = value != other,
                        onClick = {
                            open = false
                            select(value)
                        },
                    )
                }
            }
        }
    }
}

/** 用法：传入指标名称 title、A/B 显示值 left/right、变化量 difference 与是否为表头 heading。返回 Unit。 */
@Composable
internal fun ComparisonLine(title: String, left: String, right: String, difference: String, heading: Boolean = false) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val colors = MaterialTheme.colorScheme
        val values = listOf(title, left, right, difference)
        for ((i, text) in values.withIndex()) {
            Text(
                text,
                modifier = Modifier.weight(if (i == 0) 1.55f else 1f),
                textAlign = if (i == 0) TextAlign.Start else TextAlign.End,
                style = if (heading) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodySmall,
                fontWeight = if (i == 3 || heading) FontWeight.Bold else FontWeight.Normal,
                color = if (heading) colors.onSurfaceVariant else colors.onSurface,
            )
        }
    }
}

/** 用法：在每组明细中传入侧别 label、原始快照 record 和打开详情的回调 open。返回 Unit。 */
@Composable
internal fun SnapshotLink(label: String, record: JSONObject, open: (JSONObject) -> Unit) {
    val env = record.getJSONObject("env")
    val versions = listOf(env.optString("batch"), env.optString("firmware"))
        .filter(String::isNotBlank).joinToString(" · ")
    Row(
        Modifier.fillMaxWidth().clickable { open(record) }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(label, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) {
            Text(versions, style = MaterialTheme.typography.labelLarge)
            Text(record.optString("time"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        BankScoreLabel(record.optInt("score"), record.optBoolean("risk"))
    }
}

/** 用法：传入分类 status。返回双语结果名，条件不一致的记录分别显示，避免误读成配对结果。 */
@Composable
internal fun changeLabel(status: ComparisonStatus) = when (status) {
    ComparisonStatus.REGRESSION -> tr("新增问题 / 退步", "Regressions")
    ComparisonStatus.IMPROVED -> tr("改善 / 修复", "Improvements")
    ComparisonStatus.STILL_FAILING -> tr("持续未通过", "Still not passing")
    ComparisonStatus.PASSED -> tr("均通过", "Both passed")
    ComparisonStatus.CHANGED -> tr("话术或条件变化", "Prompts or settings changed")
    ComparisonStatus.ONE_SIDE -> tr("仅一侧有记录", "One side only")
    ComparisonStatus.INCOMPLETE -> tr("播放条件不完整", "Incomplete playback data")
}

/** 用法：传入对比结果 report。返回 Unit。每个指标显示独立样本数，比例差以百分点表示。 */
@Composable
private fun ComparisonSummary(report: ComparisonReport) {
    val colors = MaterialTheme.colorScheme
    val unmatched = report.entries.size - report.pairs
    Column(Modifier.fillMaxWidth().glass().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            tr("配对 ${report.pairs} 组 · 未配对 $unmatched 条", "${report.pairs} pairs · $unmatched unpaired"),
            fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium,
        )
        if (report.pairs > 0) {
            ComparisonLine(tr("指标 · 样本", "Metric · n"), "A", "B", "B − A", true)
            HorizontalDivider()
            for ((field, value) in report.metrics) {
                val rate = field == "pass" || field == "interrupt" || field == "timeout"
                val name = when (field) {
                    "pass" -> tr("通过率", "Pass rate")
                    "promptMs" -> tr("平均朗读", "Prompt")
                    "totalMs" -> tr("平均整轮", "Turn total")
                    "first" -> tr("平均首响", "First sound")
                    "stop" -> tr("平均停播", "Stop delay")
                    "length" -> tr("平均播放", "Reply length")
                    "timeout" -> tr("超时率", "Timeout rate")
                    else -> tr("打断成功率", "Interrupt success")
                }
                val format = if (rate) "%.1f%%" else "%.2f"
                val diff = String.format(Locale.ROOT, if (rate) "%+.1f" else "%+.2f", value.b - value.a)
                ComparisonLine(
                    "$name · ${value.count}",
                    String.format(Locale.ROOT, format, value.a),
                    String.format(Locale.ROOT, format, value.b),
                    diff,
                )
            }
            Text(
                tr("耗时为平均秒数，比例差为百分点。各项只统计双方都有该数据的配对。超时按任一轮超时计算，打断结果由人工确认。",
                    "Times are means in seconds. Rate changes use percentage points. Each metric needs data on both sides. A timeout in any turn counts. Interruption outcomes are graded manually."),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
            )
        } else {
            Text(
                if (report.entries.isEmpty()) tr("两组都没有有效判定。", "Neither group has a valid result.")
                else tr("没有可直接比较的记录。请查看下方未配对原因。", "No comparable pairs. See the unmatched results below."),
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
            )
        }
        Text(
            tr("按同题、同话术与同播放条件，分别取最近的通过、部分通过或失败。已排除 ${report.excluded} 条阻塞或不适用记录。",
                "Latest pass, partial or fail per question, script and playback setup. Excluded ${report.excluded} blocked or not applicable runs."),
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
        )
    }
}

/** 用法：传入单条差异 entry、是否还可复测 available 与快照查看回调 open。无返回值。 */
@Composable
private fun ComparisonRow(entry: ComparisonEntry, available: Boolean, open: (JSONObject) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val record = entry.b ?: requireNotNull(entry.a)
    val question = record.getJSONObject("q")
    val status = entry.status
    Column(Modifier.fillMaxWidth().glass().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(recordCode(question), style = MaterialTheme.typography.labelLarge, color = colors.primary)
            Text(
                changeLabel(status),
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.End,
                style = MaterialTheme.typography.labelMedium,
                color = when (status) {
                    ComparisonStatus.REGRESSION -> colors.error
                    ComparisonStatus.IMPROVED -> colors.primary
                    else -> colors.onSurfaceVariant
                },
            )
        }
        Text(question.optString("title"), fontWeight = FontWeight.SemiBold)
        PlaybackConditions(record)
        entry.a?.let { SnapshotLink("A", it, open) }
        entry.b?.let { SnapshotLink("B", it, open) }
        if (!available) Text(tr("原题已删除，仅可查看历史。", "Question removed. View history only."),
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
}

/**
 * 用法：传入整库 bank、返回回调 onBack 与生成退步题复测清单的回调 onRetest。
 * 返回 Unit。所有统计均只读历史快照。复测传递仍有原题的历史记录以还原条件，不复制旧判定。
 */
@Composable
internal fun FirmwareComparison(bank: QuestionBank, onBack: () -> Unit, onRetest: (List<JSONObject>) -> Unit) {
    BackHandler(onBack = onBack)
    val firmware = remember(bank) { comparisonOptions(bank.records, "firmware") }
    val batches = remember(bank) { comparisonOptions(bank.records, "batch") }
    var field by rememberSaveable { mutableStateOf(if (firmware.size < 2 && batches.size >= 2) "batch" else "firmware") }
    val options = if (field == "firmware") firmware else batches
    val values = remember(options) { options.keys.toList() }
    var a by rememberSaveable(field) { mutableStateOf(values.getOrNull(1).orEmpty()) }
    var b by rememberSaveable(field) { mutableStateOf(values.firstOrNull().orEmpty()) }
    var stable by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable(field, a, b, stable) { mutableStateOf("") }
    var detail by rememberSaveable { mutableStateOf<String?>(null) }
    // 更新整库、交换组别时不复用上一组报告。大批次的逐轮配对和统计放到后台，避免阻塞下拉选择。
    val ready = a != b && a in options && b in options
    val report = if (!ready || stable) null else key(bank, field, a, b) {
        val dimension = field
        val baseline = a
        val candidate = b
        produceState<ComparisonReport?>(null) {
            value = withContext(Dispatchers.Default) { compareFirmware(bank, dimension, baseline, candidate) }
        }.value
    }
    val stability = if (!ready || !stable) null else key(bank, field, a, b) {
        val dimension = field
        val baseline = a
        val candidate = b
        produceState<StabilityReport?>(null) {
            value = withContext(Dispatchers.Default) { compareStability(bank, dimension, baseline, candidate) }
        }.value
    }
    val counts = remember(report, stability) {
        stability?.entries?.groupingBy { it.status }?.eachCount()
            ?: report?.entries?.groupingBy { it.status }?.eachCount().orEmpty()
    }
    // 复测成功后，原来选择的分类可能已经没有条目。这时恢复全部，避免误以为记录被清空。
    val activeFilter = counts.keys.firstOrNull { it.name == filter }
    val visible = remember(report, activeFilter) {
        report?.entries.orEmpty().filter { activeFilter == null || it.status == activeFilter }
    }
    val visibleStability = remember(stability, activeFilter) {
        stability?.entries.orEmpty().filter { activeFilter == null || it.status == activeFilter }
    }
    val retest = stability?.retest ?: report?.regressionRecords.orEmpty()
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(end = 16.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, tr("返回", "Back")) }
            Text(tr("固件与批次对比", "Compare test runs"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        }
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Column(Modifier.fillMaxWidth().glass().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(field == "firmware", onClick = { field = "firmware" }, label = { Text(tr("按固件", "Firmware")) })
                        FilterChip(field == "batch", onClick = { field = "batch" }, label = { Text(tr("按批次", "Batch")) })
                    }
                    if (options.size < 2) {
                        Text(
                            if (field == "firmware") tr("请在两组测试环境中填写不同的固件版本。", "Save results with two different firmware versions.")
                            else tr("请在两组测试环境中填写不同的批次。", "Save results from two different batches."),
                            color = colors.onSurfaceVariant,
                        )
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                ComparisonChoice(tr("A · 基准", "A · Baseline"), options, a, b) { a = it }
                            }
                            IconButton(onClick = { val previous = a; a = b; b = previous }) {
                                Icon(Icons.Rounded.SwapHoriz, tr("交换 A 与 B", "Swap A and B"))
                            }
                            Column(Modifier.weight(1f)) {
                                ComparisonChoice(tr("B · 对比", "B · Candidate"), options, b, a) { b = it }
                            }
                        }
                        Text(
                            tr("按最近保存顺序列出，请核对 A、B 方向。", "Listed by most recent save. Check the baseline before comparing."),
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(!stable, onClick = { stable = false }, label = { Text(tr("最近结果", "Latest")) })
                            FilterChip(stable, onClick = { stable = true }, label = { Text(tr("稳定性对比", "Stability")) })
                        }
                    }
                }
            }
            if (ready && report == null && stability == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (report != null) item { ComparisonSummary(report) }
            if (stability != null) item { StabilitySummary(stability) }
            if (counts.isNotEmpty()) {
                item {
                    Column {
                        Text(if (stable) tr("点击 A 或 B 查看各次实测", "Tap A or B for all runs")
                            else tr("点击 A 或 B 查看实测快照", "Tap A or B for the saved result"),
                            style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(activeFilter == null, onClick = { filter = "" }, label = { Text(tr("全部", "All")) })
                            for ((status, count) in counts) {
                                FilterChip(activeFilter == status, onClick = { filter = status.name },
                                    label = { Text((if (stable) stabilityLabel(status) else changeLabel(status)) + " · $count") })
                            }
                        }
                    }
                }
                items(visible) { row ->
                    ComparisonRow(row, row.uid in bank.byId) { detail = it.getString("key") }
                }
                items(visibleStability) { row ->
                    StabilityRow(row, row.runs.uid in bank.byId, open = { detail = it.getString("key") },
                        retest = { onRetest(listOf(it)) })
                }
            }
        }
        if (retest.isNotEmpty()) {
            Button(
                onClick = { onRetest(retest) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(tr("按原条件复测退步项 · ${retest.size} 项", "Retest ${retest.size} regressed setups"))
            }
        }
    }

    detail?.let { key ->
        bank.records.firstOrNull { it.optString("key") == key }?.let { record ->
            val uid = record.getJSONObject("q").getString("uid")
            RecordDetails(record, emptyMap(), uid in bank.byId, onClose = { detail = null }) {
                detail = null
                onRetest(listOf(record))
            }
        }
    }
}
