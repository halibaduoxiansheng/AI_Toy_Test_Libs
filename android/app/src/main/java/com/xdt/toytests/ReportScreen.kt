package com.xdt.toytests

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 用法：在记录页或历史报告页传入是否在报告页 history、布局 modifier 和切换页回调 switch。无返回值。 */
@Composable
internal fun ReportTabs(history: Boolean, modifier: Modifier, switch: () -> Unit) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((active, title) in listOf(!history to tr("测试记录", "Results"), history to tr("测试报告", "Reports"))) {
            FilterChip(selected = active, onClick = { if (!active) switch() }, label = { Text(title) })
        }
    }
}

/**
 * 用法：在记录页打开。records 为按时间保存的记录，words 为界面词条，back 回到记录，open 接收选中任务的编号。
 * 返回 Unit。旧记录仍可通过原记录页的筛选生成汇总，不推断任务分界。
 */
@Composable
internal fun ReportHistory(records: List<JSONObject>, words: ReportWords, back: () -> Unit, open: (String) -> Unit) {
    BackHandler(onBack = back)
    val tasks = remember(records) { reportHistory(records) }
    val old = remember(tasks) { records.size - tasks.sumOf { it.rows.size } }
    Column(Modifier.fillMaxSize()) {
        ReportTabs(true, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), back)
        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Text(tr("按任务查看", "Runs"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(tr("每次执行独立统计，未完成任务只显示已保存的判定。", "Each run is separate. Open runs include saved results only."),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (old > 0 || tasks.isEmpty()) item {
                Column(Modifier.fillMaxWidth().glass().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(if (old > 0) tr("有 $old 条记录未关联任务，可回到测试记录按批次或关键词生成报告。",
                        "$old results have no run ID. Filter by batch or keyword in Results to include them.")
                    else tr("完成快测、清单或方案后即可查看报告。", "Finish a quick test, list or suite to view its report."))
                    if (old > 0) TextButton(onClick = back) { Text(tr("筛选记录", "Filter results")) }
                }
            }
            items(tasks, key = { it.id!! }) { task ->
                val latest = task.rows.last()
                Column(Modifier.fillMaxWidth().glass().clickable { open(task.id!!) }.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(words.title(task), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(reportRate(task.passed, task.valid), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null)
                    }
                    Text(statusLabel(task), style = MaterialTheme.typography.labelLarge)
                    val env = latest.getJSONObject("env")
                    Text(listOf(latest.optString("time"), env.optString("firmware"), env.optString("batch"))
                        .filter(String::isNotBlank).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

/** 用法：给定报告范围 task，返回实际完成情况。恢复旧断点或历史记录不全时展示可用数量。 */
@Composable
private fun statusLabel(task: ReportTask): String {
    val count = task.rows.size
    val status = when {
        task.id == null -> tr("按记录汇总", "Filtered results")
        task.complete && (task.total == null || task.total == count) -> tr("测试完成", "Complete")
        task.complete -> tr("已结束，部分记录可用", "Ended, partial data")
        else -> tr("已保存", "Saved so far")
    }
    val progress = if (task.total == null) count.toString() else "$count / ${task.total}"
    return "$status · $progress" + tr(" 次", " results")
}

/**
 * 用法：传入本次报告范围 task、词条 words、当前可用题目标识 questionIds。
 * onBack 关闭详情，onRetest 接收原始记录，onCompare 打开版本对比。返回 Unit。
 * 只向保存状态写编号或简单布尔值，避免系统重建时复制完整题目快照。
 */
@Composable
internal fun ReportPage(
    task: ReportTask,
    words: ReportWords,
    questionIds: Set<String>,
    onBack: () -> Unit,
    onRetest: (List<JSONObject>) -> Unit,
    onCompare: () -> Unit,
) {
    var selected by rememberSaveable(task.id) { mutableStateOf<String?>(null) }
    var details by rememberSaveable(task.id) { mutableStateOf(false) }
    val data by produceState<ReportData?>(null, task, words) {
        value = withContext(Dispatchers.Default) { ReportData(task, words) }
    }
    BackHandler { if (details) details = false else onBack() }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (details) details = false else onBack() }) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, tr("返回", "Back"))
            }
            Text(if (details) tr("异常明细", "Issues") else tr("测试报告", "Test report"), Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (task.rows.isNotEmpty()) data?.let { ReportExportButton(it) }
        }
        val report = data
        if (task.rows.isEmpty()) {
            Text(tr("没有可用于该报告的记录。", "No records are available for this report."), Modifier.padding(16.dp))
        } else if (report == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else if (details) {
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item { Text(tr("包含部分通过、失败、阻塞和严重风险。", "Includes partial, failed, blocked and high-risk results.")) }
                items(report.issues, key = { it.getString("key") }) { record ->
                    RecordCard(record) { selected = record.getString("key") }
                }
            }
        } else {
            ReportOverview(report, { details = true }, onRetest, onCompare)
        }
    }
    selected?.let { key ->
        task.rows.find { it.optString("key") == key }?.let { row ->
            val available = row.getJSONObject("q").optString("uid") in questionIds
            RecordDetails(row, words.categories, available, { selected = null }) {
                selected = null
                onRetest(listOf(row))
            }
        }
    }
}

/** 用法：传入报告 report、打开异常页 issues、按原条件复测 retest 和进入对比 compare。无返回值。 */
@Composable
private fun ReportOverview(report: ReportData, issues: () -> Unit, retest: (List<JSONObject>) -> Unit, compare: () -> Unit) {
    val task = report.task
    val colors = MaterialTheme.colorScheme
    val dimensions = remember(report) { report.groups.groupBy { it.dimension } }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Column(Modifier.fillMaxWidth().glass(26).padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(report.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(statusLabel(task), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("严格通过率", "Strict pass rate"), Modifier.weight(1f))
                    Text(report.rate, style = MaterialTheme.typography.headlineLarge, color = colors.primary, fontWeight = FontWeight.Bold)
                }
                HorizontalDivider()
                for (line in report.results.drop(2).chunked(3)) {
                    Row(Modifier.fillMaxWidth()) {
                        for (metric in line) {
                            Column(Modifier.weight(1f)) {
                                Text(metric.label, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                                Text(metric.value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
                Text(report.note, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = issues, enabled = report.issues.isNotEmpty(), modifier = Modifier.weight(1f)) {
                    Text(tr("异常项目 · ${report.issues.size}", "Issues · ${report.issues.size}"))
                }
                Button(onClick = { retest(report.failures) }, enabled = report.failures.isNotEmpty(), modifier = Modifier.weight(1f)) {
                    Text(tr("复测失败 · ${report.failures.size}", "Retest failed · ${report.failures.size}"))
                }
            }
            TextButton(onClick = compare, modifier = Modifier.fillMaxWidth()) { Text(tr("对比其他版本", "Compare versions")) }
        }
        item { ReportSection(tr("测试信息", "Test setup"), report.overview) }
        item { ReportSection(tr("响应性能", "Response performance"), report.performance) }
        for ((label, groups) in dimensions) {
            item {
                Column(Modifier.fillMaxWidth().glass().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(tr("按${label}分析", "By $label"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(tr("通过次数 / 有效题次", "Passed / scored"), style = MaterialTheme.typography.labelSmall)
                    for (group in groups) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(group.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            Text("${group.passed}/${group.valid}   " + reportRate(group.passed, group.valid),
                                style = MaterialTheme.typography.labelLarge)
                        }
                        if (group.valid > 0) LinearProgressIndicator(
                            progress = { group.passed.toFloat() / group.valid }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}

/** 用法：传入标题 title 和指标 rows，每项分别显示样本量。返回 Unit。 */
@Composable
private fun ReportSection(title: String, rows: List<ReportMetric>) {
    Column(Modifier.fillMaxWidth().glass().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        for ((label, value, samples) in rows) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(label + (samples?.let { " · $it" } ?: ""), Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, Modifier.weight(1.35f), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End)
            }
        }
    }
}

/** 用法：传入不可变的报告数据 report。分别注册系统文件创建器，返回 Unit。只向用户选中的 URI 写入。 */
@Composable
private fun ReportExportButton(report: ReportData) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var choose by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    val words = report.words
    val launchers = ReportFormat.entries.map { format ->
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(format.mime)) { uri ->
            if (uri != null) {
                busy = true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            require(uri.scheme == "content")
                            context.contentResolver.openOutputStream(uri, "wt")?.use { output ->
                                writeReport(report, format, output)
                            } ?: error("Missing output stream")
                        }
                        message = words.text("报告导出完成", "Report exported")
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: ReportCellTooLong) {
                        message = words.text("内容超过 Excel 单元格长度限制，请改用 CSV。", "An entry exceeds Excel's cell limit. Use CSV.")
                    } catch (_: Exception) {
                        message = words.text("报告导出失败，请检查文件权限和剩余空间。", "Export failed. Check file access and available space.")
                    } finally {
                        busy = false
                    }
                }
            }
        }
    }
    TextButton(onClick = { choose = true }, enabled = !busy) {
        Icon(Icons.Rounded.FileDownload, null, Modifier.size(18.dp))
        Spacer(Modifier.width(4.dp))
        Text(tr("导出", "Export"))
    }
    if (choose) AlertDialog(
        onDismissRequest = { choose = false },
        title = { Text(tr("导出本次报告", "Export this report")) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((index, format) in ReportFormat.entries.withIndex()) {
                    OutlinedButton(onClick = {
                        choose = false
                        val time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.ROOT))
                        launchers[index].launch("ToyTest_${time}.${format.extension}")
                    }, modifier = Modifier.fillMaxWidth()) {
                        Text(when (format) {
                            ReportFormat.PDF -> tr("PDF · 概览与异常摘要", "PDF · Overview and issues")
                            ReportFormat.XLSX -> tr("Excel · 汇总与逐题明细", "Excel · Summary and details")
                            ReportFormat.CSV -> tr("CSV · 逐题明细", "CSV · Results")
                        })
                    }
                }
                Text(tr("文件包含测试环境和记录内容。分享前请检查敏感信息。", "Check test settings and observations for sensitive information before sharing."),
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { choose = false }) { Text(tr("取消", "Cancel")) } },
    )
    if (busy) AlertDialog(onDismissRequest = {}, text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
        title = { Text(tr("正在导出报告", "Exporting report")) }, confirmButton = {})
    message?.let { text ->
        AlertDialog(onDismissRequest = { message = null }, text = { Text(text) },
            confirmButton = { TextButton(onClick = { message = null }) { Text(tr("关闭", "Close")) } })
    }
}
