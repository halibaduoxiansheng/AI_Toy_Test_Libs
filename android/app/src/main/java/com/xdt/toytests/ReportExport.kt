package com.xdt.toytests

import org.json.JSONObject
import java.io.OutputStream
import java.io.Writer
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 系统文件创建器使用的输出格式，扩展名和媒体类型始终保持一致。 */
internal enum class ReportFormat(val extension: String, val mime: String) {
    PDF("pdf", "application/pdf"),
    XLSX("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
    CSV("csv", "text/csv"),
}

/** 不默默截断测试证据。超过工作簿单元格的上限时提示改用 CSV。 */
internal class ReportCellTooLong : IllegalArgumentException("Cell exceeds 32767 characters")

/**
 * 用法：后台线程将报告 report 按格式 format 输出到系统选定的 output。返回 Unit，写入失败向上抛出。
 * 各格式只读取实测快照，不包含录音文件、文件路径或其他任务的内容。
 */
internal fun writeReport(report: ReportData, format: ReportFormat, output: OutputStream) {
    when (format) {
        ReportFormat.PDF -> writeReportPdf(report, output)
        ReportFormat.XLSX -> writeWorkbook(report, output)
        ReportFormat.CSV -> output.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.write("\uFEFF")
            for (row in details(report)) {
                writer.write(row.joinToString(",") { csvCell(it) })
                writer.write("\r\n")
            }
        }
    }
}

/** 用法：逐行导出 report 实测明细。返回首行为列标题的序列，保留数字类型，不构造包含所有题文的大字符串。 */
private fun details(report: ReportData): Sequence<List<Any?>> = sequence {
    with(report.words) {
        yield(listOf(
            text("保存时间", "Saved"), text("任务名称", "Run"), text("任务序号", "Item"), name("批次"), name("固件版本"),
            name("设备代号"), name("模型版本"), name("测试人"), name("对话模式"), name("网络环境"), name("记忆开关"),
            text("题号", "ID"), text("标题", "Title"), text("能力", "Ability"), text("复测序号", "Attempt"),
            text("判定", "Result"), name("严重风险"), text("异常环节", "Stage"), text("实际表现", "Observed"),
            text("备注与证据", "Notes"), text("转写", "Transcript"), text("首响秒数", "First response (s)"),
            text("回答秒数", "Reply (s)"), text("停播秒数", "Stop delay (s)"), text("超时", "Timed out"),
            text("打断成功", "Interruption succeeded"), text("最近播放轮次", "Latest turn"), text("语言", "Language"),
            text("音色", "Voice"), text("语速", "Speed"), text("背景", "Scene"), text("主音量 0–1", "Voice gain 0–1"),
            text("背景音量 0–1", "Background gain 0–1"), text("信噪比 dB", "SNR (dB)"), text("操作准备", "Setup"),
            text("逐轮提问", "Prompts"), text("通过条件", "Criteria"), text("任务编号", "Run ID"), text("记录编号", "Result ID"),
        ))
        for (row in report.task.rows) {
            val task = row.optJSONObject("task")
            val setup = row.getJSONObject("env")
            val q = row.getJSONObject("q")
            val latest = row.optJSONObject("playback") ?: playedTurns(row).lastOrNull()
            yield(listOf(
                row.optString("time"), task?.optString("title") ?: row.optJSONObject("suite")?.optString("name"),
                task?.opt("index") as? Number, setup.optString("batch"), setup.optString("firmware"), setup.optString("device"),
                setup.optString("model"), setup.optString("tester"), setup.optString("mode"), setup.optString("network"),
                setup.optString("memory"), recordCode(q), q.optString("title"), category(q.optString("cat")),
                row.optInt("run"), outcome(row.optInt("score")), if (row.optBoolean("risk")) name("严重风险") else "",
                row.optString("stage").takeIf { it.isNotBlank() }?.let { name(it) }, row.optString("actual"),
                row.optString("notes"), row.optString("asr"), metricValue(row, "first"), metricValue(row, "length"),
                metricValue(row, "stop"), metricValue(row, "timeout")?.let { if (it == 100.0) text("是", "Yes") else text("否", "No") },
                metricValue(row, "interrupt")?.let { if (it == 100.0) text("是", "Yes") else text("否", "No") },
                latest?.opt("turn") as? Number, latest?.let { name(it.optString("locale")) },
                latest?.let { name(it.optString("speaker")) }, latest?.opt("speed") as? Number,
                latest?.let { name(it.optString("scene")) }, latest?.opt("speech") as? Number,
                latest?.opt("noise") as? Number, latest?.opt("snr") as? Number, q.optString("setup"), q.optString("prompt"),
                q.optString("expected"), task?.optString("id"), row.optString("key"),
            ))
        }
    }
}

/** 用法：将 report 的概览、计时和分组统计转换为工作簿首表。返回表头和内容行，样本量可直接排序。 */
private fun summary(report: ReportData): Sequence<List<Any?>> = sequence {
    with(report.words) {
        yield(listOf(text("项目", "Section"), text("指标", "Metric"), text("结果", "Value"),
            text("样本量", "Samples"), text("通过次数", "Passed"), text("记录数", "Results")))
        yield(listOf(text("范围", "Scope"), report.title, report.task.id.orEmpty()))
        for ((label, metrics) in listOf(text("概览", "Overview") to report.results,
            text("测试信息", "Setup") to report.overview, text("响应性能", "Performance") to report.performance)) {
            for (line in metrics) yield(listOf(label, line.label, line.value, line.samples))
        }
        for (group in report.groups) yield(listOf(group.dimension, group.label, reportRate(group.passed, group.valid),
            group.valid, group.passed, group.total))
        yield(listOf(text("口径", "Method"), "", report.note))
    }
}

/** 用法：传入任意单元格值 cell，返回 RFC 4180 引号字段；对可能被电子表格解释为公式的文本前缀加保护。 */
private fun csvCell(cell: Any?): String {
    val raw = cell?.toString().orEmpty()
    val first = raw.dropWhile { it.isWhitespace() || it.isISOControl() || it == '\uFEFF' }.firstOrNull()
    val guarded = if (cell is String && first != null && first in "=+-@＝＋－＠") "'$raw" else raw
    return "\"" + guarded.replace("\"", "\"\"") + "\""
}

/** 用法：传入工作簿文本 value，返回可放入内联字符串的 XML 文本，保留换行并拒绝超长单元格。 */
private fun xml(value: String): String {
    if (value.length > 32767) throw ReportCellTooLong()
    return buildString(value.length) {
        for (char in value) when (char) {
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '&' -> append("&amp;")
            '\r' -> append("&#13;")
            '\t', '\n' -> append(char)
            else -> if (char >= ' ' && char != '\uFFFE' && char != '\uFFFF') append(char)
        }
    }
}

/** 用法：传入从零开始的列序号 index，返回 A 至 Z、AA 等工作表列名。 */
private fun columnName(index: Int): String {
    var n = index + 1
    var value = ""
    while (n > 0) {
        n--
        value = ('A' + n % 26) + value
        n /= 26
    }
    return value
}

private const val sheetNamespace = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
private const val docRelations = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
private const val packageRelations = "http://schemas.openxmlformats.org/package/2006/relationships"
private const val excelType = "application/vnd.openxmlformats-officedocument.spreadsheetml"

/** 用法：依次写入 rows 表格序列，detail 指示明细列宽。无返回值。使用内联字符串，用户文本永不作为公式执行。 */
private fun Writer.sheet(rows: Sequence<List<Any?>>, detail: Boolean) {
    write("""<worksheet xmlns="$sheetNamespace"><sheetViews><sheetView workbookViewId="0"><pane ySplit="1" topLeftCell="A2" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews>""")
    var columns = emptyList<String>()
    var count = 0
    for (row in rows) {
        if (count == 0) {
            columns = row.indices.map(::columnName)
            write("<cols>")
            for (index in columns.indices) {
                val width = when {
                    !detail -> listOf(22, 30, 65, 14, 14, 14)[index]
                    index in 18..20 || index in 34..36 -> 52
                    index == 12 || index == 1 -> 36
                    index >= 37 -> 40
                    index == 0 -> 24
                    else -> 18
                }
                val n = index + 1
                write("""<col min="$n" max="$n" width="$width" customWidth="1"/>""")
            }
            write("</cols><sheetData>")
        }
        count++
        write("""<row r="$count">""")
        for ((index, cell) in row.withIndex()) {
            if (cell == null) continue
            val ref = columns[index] + count
            val style = if (count == 1) 1 else 2
            if (cell is Number && cell.toDouble().isFinite()) {
                write("""<c r="$ref" s="$style"><v>$cell</v></c>""")
            } else {
                write("""<c r="$ref" s="$style" t="inlineStr"><is><t xml:space="preserve">${xml(cell.toString())}</t></is></c>""")
            }
        }
        write("</row>")
    }
    write("</sheetData>")
    if (detail) write("""<autoFilter ref="A1:${columns.last()}$count"/>""")
    write("</worksheet>")
}

/** 用法：传入 ZIP 文件内路径 path，由 block 写 XML 主体。无返回值，逐表刷新，避免把整份工作簿留在内存中。 */
private fun ZipOutputStream.entry(path: String, block: Writer.() -> Unit) {
    putNextEntry(ZipEntry(path))
    val writer = bufferedWriter(Charsets.UTF_8)
    writer.write("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
    writer.block()
    writer.flush()
    closeEntry()
}

/** 用法：将报告 report 流式写至 output，返回 Unit。工作簿提供汇总及明细两个工作表，无需网络或额外办公组件。 */
private fun writeWorkbook(report: ReportData, output: OutputStream) {
    ZipOutputStream(output.buffered()).use { zip ->
        zip.entry("[Content_Types].xml") {
            write("""<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                <Default Extension="xml" ContentType="application/xml"/>
                <Override PartName="/xl/workbook.xml" ContentType="$excelType.sheet.main+xml"/>
                <Override PartName="/xl/styles.xml" ContentType="$excelType.styles+xml"/>
                <Override PartName="/xl/worksheets/sheet1.xml" ContentType="$excelType.worksheet+xml"/>
                <Override PartName="/xl/worksheets/sheet2.xml" ContentType="$excelType.worksheet+xml"/>
                </Types>""")
        }
        zip.entry("_rels/.rels") {
            write("""<Relationships xmlns="$packageRelations"><Relationship Id="rId1" Type="$docRelations/officeDocument" Target="xl/workbook.xml"/></Relationships>""")
        }
        zip.entry("xl/workbook.xml") {
            val summary = report.words.text("测试汇总", "Summary")
            val detail = report.words.text("逐题明细", "Results")
            write("""<workbook xmlns="$sheetNamespace" xmlns:r="$docRelations"><sheets>
                <sheet name="$summary" sheetId="1" r:id="rId1"/><sheet name="$detail" sheetId="2" r:id="rId2"/>
                </sheets></workbook>""")
        }
        zip.entry("xl/_rels/workbook.xml.rels") {
            write("""<Relationships xmlns="$packageRelations">
                <Relationship Id="rId1" Type="$docRelations/worksheet" Target="worksheets/sheet1.xml"/>
                <Relationship Id="rId2" Type="$docRelations/worksheet" Target="worksheets/sheet2.xml"/>
                <Relationship Id="rId3" Type="$docRelations/styles" Target="styles.xml"/>
                </Relationships>""")
        }
        zip.entry("xl/styles.xml") {
            write("""<styleSheet xmlns="$sheetNamespace">
                <fonts count="2"><font><sz val="11"/><name val="Calibri"/></font><font><b/><color rgb="FFFFFFFF"/><sz val="11"/><name val="Calibri"/></font></fonts>
                <fills count="3"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill><fill><patternFill patternType="solid"><fgColor rgb="FF006F73"/><bgColor indexed="64"/></patternFill></fill></fills>
                <borders count="1"><border/></borders><cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
                <cellXfs count="3"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
                <xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1"/>
                <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0" applyAlignment="1"><alignment vertical="top" wrapText="1"/></xf></cellXfs>
                <cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles></styleSheet>""")
        }
        zip.entry("xl/worksheets/sheet1.xml") { sheet(summary(report), false) }
        zip.entry("xl/worksheets/sheet2.xml") { sheet(details(report), true) }
    }
}
