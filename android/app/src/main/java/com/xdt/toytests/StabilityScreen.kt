package com.xdt.toytests

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.util.Locale

/** 用法：传入统计结果 status。返回表示通过率变化的中英文名称，未配对原因沿用最近结果的名称。 */
@Composable
internal fun stabilityLabel(status: ComparisonStatus) = when (status) {
    ComparisonStatus.REGRESSION -> tr("通过率下降", "Lower pass rate")
    ComparisonStatus.IMPROVED -> tr("通过率上升", "Higher pass rate")
    ComparisonStatus.PASSED -> tr("两组全通过", "All passed")
    ComparisonStatus.STILL_FAILING -> tr("持平，未全通过", "Same rate, below 100%")
    else -> changeLabel(status)
}

/** 用法：传入判定统计标题 name 和 A、B 次数 a、b，展示原始次数及差值。无返回值。 */
@Composable
private fun CountLine(name: String, a: Int, b: Int) {
    ComparisonLine(name, a.toString(), b.toString(), String.format(Locale.ROOT, "%+d", b - a))
}

/** 用法：传入指标名 field 和该指标汇总 value，返回 Unit。每行注明实际有效的 A、B 样本量。 */
@Composable
private fun StabilityLine(field: String, value: StabilityMetric) {
    val name = when (field) {
        "pass" -> tr("严格通过率", "Pass rate")
        "first" -> tr("平均首响", "Mean first reply")
        "maxFirst" -> tr("最慢首响", "Max first reply")
        "p95First" -> tr("P95 首响", "P95 first reply")
        "length" -> tr("平均回答", "Mean reply")
        "timeout" -> tr("超时率", "Timeout rate")
        "interrupt" -> tr("打断成功率", "Interrupt success")
        "stop" -> tr("平均停播", "Stop delay")
        "promptMs" -> tr("平均朗读", "Mean prompt")
        else -> tr("平均整轮", "Mean turn")
    }
    val rate = field == "pass" || field == "timeout" || field == "interrupt"
    val format = if (rate) "%.1f%%" else "%.2f"
    ComparisonLine(name, String.format(Locale.ROOT, format, value.a), String.format(Locale.ROOT, format, value.b),
        String.format(Locale.ROOT, if (rate) "%+.1f" else "%+.2f", value.b - value.a))
    Text(tr("${value.groups} 组  ·  A ${value.countA} 次  ·  B ${value.countB} 次",
        "${value.groups} setups  ·  A ${value.countA} runs  ·  B ${value.countB} runs"),
        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * 用法：选择稳定性对比后传入 report。返回 Unit，展示共有条件的有效样本数、通过率和响应表现。
 * 次数用实测数量，比例和平均值按条件等权。未匹配的记录保留在下方明细。
 */
@Composable
internal fun StabilitySummary(report: StabilityReport) {
    val unmatched = report.entries.size - report.pairs
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().glass().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(tr("可比条件 ${report.pairs} 组 · 未配对 $unmatched 项",
            "${report.pairs} shared setups · $unmatched unmatched"), fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.titleMedium)
        Text(tr("已排除 ${report.excluded} 条阻塞或不适用记录。", "Excluded ${report.excluded} blocked or not applicable runs."),
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        if (report.pairs == 0) {
            Text(tr("没有双方均已测试的相同条件。请核对题目、话术和播放设置。",
                "No shared setups. Check the questions, prompts and playback conditions."))
        } else {
            if (report.smallSamples > 0) {
                Text(tr("${report.smallSamples} 组样本较少，至少一侧不足 5 次。建议多测几次再判断趋势。",
                    "${report.smallSamples} setups have fewer than 5 runs on one or both sides. Retest before drawing conclusions."),
                    style = MaterialTheme.typography.bodySmall, color = colors.error)
            }
            ComparisonLine(tr("共有条件", "Shared setups"), "A", "B", "B − A", true)
            HorizontalDivider()
            CountLine(tr("有效测试", "Valid runs"), report.a.total, report.b.total)
            CountLine(tr("通过", "Passed"), report.a.pass, report.b.pass)
            CountLine(tr("部分通过", "Partial"), report.a.partial, report.b.partial)
            CountLine(tr("失败", "Failed"), report.a.failed, report.b.failed)
            HorizontalDivider()
            StabilityLine("pass", report.metrics.getValue("pass"))
            Text(tr("仅完全通过计入分子。每组条件权重相同，重复次数多的条件不会占更大权重。比例变化以百分点表示。",
                "Only full passes count. Each shared setup has equal weight regardless of run count. Rate changes are in percentage points."),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            if (report.metrics.size > 1) {
                HorizontalDivider()
                Text(tr("响应表现（秒）", "Response timing (s)"), fontWeight = FontWeight.SemiBold)
                for ((field, value) in report.metrics) {
                    if (field != "pass") StabilityLine(field, value)
                }
                Text(tr("每项只比较双方均有读数的条件。P95 表示约 95% 的首响不超过该值。任一轮超时即算该次超时，打断结果由人工确认。",
                    "Each metric needs data on both sides. Around 95% of first replies fall at or below P95. A timeout in any turn counts. Interruption outcomes are graded manually."),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
    }
}

/** 用法：传入某次人工判定 score，用符号与颜色共同显示通过、部分通过或失败，返回 Unit。 */
@Composable
private fun AttemptMark(score: Int) {
    val colors = MaterialTheme.colorScheme
    val background = when (score) {
        1 -> colors.primaryContainer
        2 -> colors.tertiaryContainer
        else -> colors.errorContainer
    }
    val foreground = when (score) {
        1 -> colors.onPrimaryContainer
        2 -> colors.onTertiaryContainer
        else -> colors.onErrorContainer
    }
    val label = when (score) {
        1 -> tr("通过", "Passed")
        2 -> tr("部分通过", "Partial")
        else -> tr("失败", "Failed")
    }
    Box(Modifier.size(20.dp).background(background, CircleShape).semantics { contentDescription = label },
        contentAlignment = Alignment.Center) {
        Text(when (score) { 1 -> "✓"; 2 -> "~"; else -> "×" },
            style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = foreground)
    }
}

/**
 * 用法：传入侧别 label、全部有效记录 runs、判定计数 counts 和打开历史回调 show。无返回值。
 * 历史按保存顺序由左到右最多显示十次，点击可查阅该条件的全部记录。
 */
@Composable
private fun StabilitySide(label: String, runs: List<JSONObject>, counts: StabilityCounts, show: () -> Unit) {
    val rate = counts.rate ?: return
    Column(Modifier.fillMaxWidth().clickable(onClick = show).padding(vertical = 5.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(label, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            LinearProgressIndicator(progress = { (rate / 100).toFloat() }, modifier = Modifier.weight(1f))
            Text(String.format(Locale.ROOT, "%.1f%%  %d/%d", rate, counts.pass, counts.total),
                style = MaterialTheme.typography.labelLarge)
        }
        Text(tr("部分通过 ${counts.partial} · 失败 ${counts.failed}", "Partial ${counts.partial} · Failed ${counts.failed}"),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            for (item in runs.takeLast(10)) AttemptMark(item.optInt("score"))
        }
    }
}

/**
 * 用法：传入每个可比或未配对的条件 entry、原题存在标记 available、查看快照 open 与复测 retest。
 * 无返回值。左右各自展示通过数和样本数，保留单边记录与题目已删除的历史。
 */
@Composable
internal fun StabilityRow(
    entry: StabilityEntry, available: Boolean, open: (JSONObject) -> Unit, retest: (JSONObject) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val runs = entry.runs
    val record = runs.b.lastOrNull { it.optInt("score") != 1 } ?: runs.b.lastOrNull() ?: runs.a.last()
    val question = record.getJSONObject("q")
    var history by remember(entry) { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().glass().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(recordCode(question), style = MaterialTheme.typography.labelLarge, color = colors.primary)
            Text(stabilityLabel(entry.status), Modifier.weight(1f), textAlign = TextAlign.End,
                style = MaterialTheme.typography.labelMedium, color = when (entry.status) {
                    ComparisonStatus.REGRESSION -> colors.error
                    ComparisonStatus.IMPROVED -> colors.primary
                    else -> colors.onSurfaceVariant
                })
        }
        Text(question.optString("title"), fontWeight = FontWeight.SemiBold)
        PlaybackConditions(record)
        HorizontalDivider()
        val left = entry.a.rate
        val right = entry.b.rate
        if (left != null && right != null) {
            val diff = String.format(Locale.ROOT, "%+.1f", right - left)
            Text(tr("通过率变化 $diff 个百分点", "Pass rate change $diff pp"), fontWeight = FontWeight.SemiBold)
            if (minOf(entry.a.total, entry.b.total) < 5) {
                Text(tr("样本较少", "Small sample"), color = colors.error, style = MaterialTheme.typography.labelSmall)
            }
        }
        StabilitySide("A", runs.a, entry.a) { history = "A" }
        StabilitySide("B", runs.b, entry.b) { history = "B" }
        Text(tr("最近 10 次，左旧右新。✓ 通过　~ 部分通过　× 失败",
            "Last 10, oldest first. ✓ Pass  ~ Partial  × Fail"),
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        if (available) {
            OutlinedButton(onClick = { retest(record) }, modifier = Modifier.fillMaxWidth()) {
                Text(if (runs.unmatched == ComparisonStatus.INCOMPLETE) tr("核对并复测", "Review & retest")
                    else tr("按原条件复测", "Retest as saved"))
            }
        } else Text(tr("原题已删除，仅可查看历史。", "Question removed. History only."), style = MaterialTheme.typography.bodySmall)
    }
    if (history.isNotBlank()) {
        ConditionHistoryDialog("${recordCode(question)} · $history", if (history == "A") runs.a else runs.b, { history = "" }) {
            history = ""
            open(it)
        }
    }
}
