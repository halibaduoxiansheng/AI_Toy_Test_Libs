package com.xdt.toytests

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

/** 所有记录均使用本地内存构造，不读取用户的题库或音频。 */
class ReportDataTest {
    private val words = ReportWords(false, emptyMap(), mapOf("L" to "长内容回复"))

    /** 用法：传入判定 score、可选任务编号 id、是否已经完成 complete，返回可继续设置环境的独立记录。 */
    private fun row(score: Int, id: String = "", complete: Boolean = false): JSONObject = JSONObject().apply {
        put("q", JSONObject().put("lang", "zh").put("cat", "L").put("id", "L01").put("title", "A < B & C"))
        put("env", JSONObject().put("batch", "同批次").put("firmware", "1.0"))
        put("score", score)
        put("run", 1)
        if (id.isNotEmpty()) put("task", JSONObject().put("id", id).put("title", "同名方案")
            .put("total", 2).put("elapsedMs", if (complete) 65400 else 25000).put("complete", complete))
    }

    /** 用法：单元测试无参执行，确认同名、同批次、交替保存的任务仍独立，旧记录不会被猜测分组。无返回值。 */
    @Test
    fun historySeparatesRunsAndDoesNotInventOldOnes() {
        val rows = listOf(row(3, "one"), row(2, "two"), row(5), row(1, "one", true))
        val history = reportHistory(rows)
        assertEquals(listOf("one", "two"), history.map { it.id })
        assertEquals(listOf(rows[0], rows[3]), history.first().rows)
        assertTrue(history.first().complete)
        assertEquals(65400L, history.first().elapsedMs)
        assertFalse(history.last().complete)
        assertEquals("50.0%", ReportData(reportTask(rows, "one"), words).rate)
        val combined = ReportTask("旧记录与任务", rows)
        assertNull(combined.elapsedMs)
        assertEquals(4, combined.rows.size)
        assertEquals(3, combined.valid)
        assertTrue(reportTask(rows, "removed").rows.isEmpty())
    }

    /** 用法：构造每种判定及缺测数据，验证独立分母、按题次统计和风险优先排序。无参数、无返回值。 */
    @Test
    fun severityTimingAndMultipleTurns() {
        val rows = (1..5).map { row(it) }
        rows[0].put("first", "0").put("stop", "0.2").put("interruptResult", "success")
        rows[1].put("first", "1.2").put("interruptResult", "failed")
        rows[2].put("first", "-1").put("risk", true)
        rows[3].put("first", "NaN")
        val quiet = JSONObject().put("speaker", "female").put("scene", "quiet")
            .put("timing", JSONObject().put("timeout", false))
        val city = JSONObject().put("speaker", "female").put("scene", "city")
            .put("timing", JSONObject().put("timeout", true))
        rows[0].put("rounds", JSONArray().put(quiet).put(city))
        rows[1].put("playback", quiet)
        val report = ReportData(ReportTask("多轮", rows), words)
        assertEquals("33.3%", report.rate)
        assertEquals(listOf(rows[2], rows[1], rows[3]), report.issues)
        assertEquals(listOf(rows[2]), report.failures)
        assertEquals(1, report.task.riskCount)
        assertEquals(ReportMetric("平均首响", "0.60 s", 2), report.performance[0])
        assertEquals("1.20 s", report.performance[1].value)
        assertEquals("—", report.performance.first { it.label == "平均回答时长" }.value)
        assertEquals("1/2 · 50.0%", report.performance.first { it.label == "超时" }.value)
        assertEquals("1/2 · 50.0%", report.performance.first { it.label == "打断成功" }.value)
        assertEquals(1, report.groups.first { it.dimension == "背景" && it.label == "多轮混合" }.total)
        assertEquals(2, report.groups.first { it.dimension == "音色" && it.label == "female" }.total)
        assertTrue(report.groups.groupBy { it.dimension }.values.all { groups -> groups.sumOf { it.total } == 5 })
        assertEquals("—", ReportData(ReportTask("空", rows.takeLast(2)), words).rate)
    }

    /** 用法：在 20 项样本中确认第 95 百分位按向上取整的顺位取值。无参数、无返回值。 */
    @Test
    fun percentileUsesNearestRank() {
        val rows = (20 downTo 1).map { row(1).put("first", it.toString()) }
        assertEquals("19.00 s", ReportData(ReportTask("", rows), words).performance.first { it.label == "P95 首响" }.value)
    }

    /** 用法：传入源记录 record 和目标格式 format，返回内存中的完整工作簿或 CSV 字节数组。 */
    private fun export(record: JSONObject, format: ReportFormat): ByteArray {
        val out = ByteArrayOutputStream()
        writeReport(ReportData(ReportTask("报告", listOf(record)), words), format, out)
        return out.toByteArray()
    }

    /** 用法：无参数调用，验证 CSV 的中文、引号、换行、公式保护及真实负数，不改变原始证据。无返回值。 */
    @Test
    fun csvEscapesFormulaAndMaintainsNumbers() {
        val row = row(3).put("actual", " =1+2").put("notes", "甲,\n\"乙\"")
            .put("playback", JSONObject().put("snr", -5))
        val text = export(row, ReportFormat.CSV).toString(Charsets.UTF_8)
        assertTrue(text.startsWith("\uFEFF"))
        assertTrue(text.contains("\"' =1+2\""))
        assertTrue(text.contains("\"甲,\n\"\"乙\"\"\""))
        assertTrue(text.contains("\"-5\""))
        assertEquals(" =1+2", row.getString("actual"))
    }

    /** 用法：无参数执行，将生成的工作簿全部解包并解析，验证中文、数字与用户证据的文本类型。无返回值。 */
    @Test
    fun workbookIsStructuredXml() {
        val bytes = export(row(3).put("first", "1.25").put("actual", "=1+1"), ReportFormat.XLSX)
        val parts = mutableMapOf<String, String>()
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val content = zip.readBytes()
                DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(content.inputStream())
                parts[entry.name] = content.toString(Charsets.UTF_8)
            }
        }
        assertEquals(7, parts.size)
        assertTrue(parts.getValue("xl/worksheets/sheet1.xml").contains("严格通过率"))
        val sheet = parts.getValue("xl/worksheets/sheet2.xml")
        assertTrue(sheet.contains("A &lt; B &amp; C"))
        assertTrue(sheet.contains("<v>1.25</v>"))
        assertTrue(sheet.contains(">=1+1</t>"))
        assertFalse(sheet.contains("<f>"))
    }

    /** 用法：无参数调用，过长的用户证据必须明确拒绝导出为 XLSX，CSV 仍保留全文。无返回值。 */
    @Test
    fun longCellsDoNotSilentlyLoseEvidence() {
        val longText = "文".repeat(32768)
        val row = row(3).put("notes", longText)
        assertThrows(ReportCellTooLong::class.java) { export(row, ReportFormat.XLSX) }
        assertTrue(export(row, ReportFormat.CSV).toString(Charsets.UTF_8).contains(longText))
    }
}
