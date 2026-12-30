package com.xdt.toytests

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import java.io.OutputStream

/**
 * 用法：在后台向 output 输出 report 的 A4 概览、分组通过率和逐条异常摘要。返回 Unit。
 * 使用系统字体及矢量绘制，文件不依赖网络或额外的 PDF 应用。超长原文可从同一报告导出表格查看。
 */
internal fun writeReportPdf(report: ReportData, output: OutputStream) {
    val pdf = PdfDocument()
    try {
        val pages = ReportPages(pdf, report)
        try {
            pages.draw()
        } finally {
            pages.finish()
        }
        pdf.writeTo(output)
    } finally {
        pdf.close()
    }
}

/** pdf 为本次文档，report 为只读快照。坐标单位是 PDF 磅，预留页眉页脚，换页时重绘栏目标题。 */
private class ReportPages(private val pdf: PdfDocument, private val report: ReportData) {
    private val words = report.words
    private val ink = 0xff102d3a.toInt()
    private val teal = 0xff006f73.toInt()
    private val muted = 0xff425b66.toInt()
    private val pale = 0xffe3f3f1.toInt()
    private val white = 0xffffffff.toInt()
    private val red = 0xffa22d38.toInt()
    private val regular = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    private val bold = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var page: PdfDocument.Page? = null
    private val canvas: Canvas get() = checkNotNull(page).canvas
    private var number = 0
    private var y = 0f
    private var section = ""

    /** 用法：按坐标 left、top、right、bottom 和颜色 color 绘制填充区域，无返回值。 */
    private fun rectangle(left: Float, top: Float, right: Float, bottom: Float, color: Int) {
        paint.color = color
        canvas.drawRect(left, top, right, bottom, paint)
    }

    /**
     * 用法：在 x、baseline 处绘制 value。width 为最大宽度，size 为字号，color 为颜色，strong 选择粗体。
     * 返回 Unit。过长时显示省略号，避免覆盖相邻栏目或切断代理对。
     */
    private fun text(value: String, x: Float, baseline: Float, width: Float,
                     size: Float = 10f, color: Int = ink, strong: Boolean = false) {
        paint.textSize = size
        paint.typeface = if (strong) bold else regular
        paint.color = color
        val single = value.take(1024).replace('\n', ' ').replace('\r', ' ').replace('\t', ' ')
        val line = if (value.length == single.length && paint.measureText(single) <= width) single else {
            val end = paint.breakText(single, true, width - paint.measureText("…"), null)
            single.take(end).dropLastWhile { it.isHighSurrogate() } + "…"
        }
        canvas.drawText(line, x, baseline, paint)
    }

    /** 用法：当前页内容已画完时调用，无参数、无返回值，保证每一页只结束一次。 */
    fun finish() {
        page?.let { pdf.finishPage(it) }
        page = null
    }

    /** 用法：开始第一页或空间不足时调用。无参数、无返回值，创建新页并输出页眉和页码。 */
    private fun nextPage() {
        finish()
        number++
        page = pdf.startPage(PdfDocument.PageInfo.Builder(595, 842, number).create())
        rectangle(34f, 28f, 39f, 46f, teal)
        text(words.text("AI 玩具测试报告", "AI toy test report"), 48f, 42f, 200f, 14f, teal, true)
        text(report.title, 257f, 42f, 304f, 11f, muted)
        rectangle(34f, 799f, 561f, 800f, pale)
        text(words.text("测试记录摘要 · 完整明细可导出 Excel 或 CSV", "Summary · Export Excel or CSV for full results"),
            34f, 816f, 440f, 9f, muted)
        text("# $number", 510f, 816f, 51f, 10f, muted)
        y = 60f
    }

    /** 用法：传入栏目标题 title 和首条内容所需的高度 height，无返回值，确保栏目标题不孤立在页末。 */
    private fun heading(title: String, height: Float) {
        if (y + 34f + height > 790f) nextPage()
        section = title
        text(title, 34f, y + 20f, 525f, 12f, teal, true)
        y += 32f
    }

    /** 用法：绘制不可拆分的项目之前传入高度 height；无返回值，不足时自动换页并重复标题。 */
    private fun space(height: Float) {
        if (y + height <= 790f) return
        nextPage()
        heading(section, height)
    }

    /** 用法：传入栏目名 title 及每项带独立样本数的 rows，返回 Unit。 */
    private fun metrics(title: String, rows: List<ReportMetric>) {
        heading(title, 17f)
        for (row in rows) {
            space(17f)
            text(row.label, 38f, y + 11f, 145f, 10f, muted)
            text(row.value, 195f, y + 11f, 360f)
            y += 17f
        }
    }

    /** 用法：无参数调用，绘制全部统计及异常摘要。无返回值，最后一页由外层统一结束。 */
    fun draw() {
        nextPage()
        rectangle(34f, y, 561f, y + 74f, teal)
        text(report.results.first().label, 48f, y + 22f, 140f, 11f, white)
        text(report.rate, 48f, y + 54f, 142f, 25f, white, true)
        for ((index, item) in report.results.drop(2).withIndex()) {
            val left = 204f + 117f * (index % 3)
            text("${item.label}   ${item.value}", left, y + 27f + 24f * (index / 3), 112f, 10f, white, true)
        }
        y += 90f
        text(words.text("共 ${report.task.rows.size} 条记录，${report.task.valid} 次有效判定。",
            "${report.task.rows.size} results, ${report.task.valid} scored."), 36f, y, 520f, 10f, muted)
        y += 14f
        text(report.note, 36f, y, 525f, 9f, muted)
        y += 8f
        metrics(words.text("测试信息", "Test setup"), report.overview)
        metrics(words.text("响应性能 · 样本量", "Response performance · n"),
            report.performance.map { it.copy(label = "${it.label} · ${it.samples}") })

        for ((label, groups) in report.groups.groupBy { it.dimension }) {
            heading(label + words.text(" · 通过 / 有效", " · Passed / scored"), 20f)
            for (group in groups) {
                space(20f)
                text(group.label, 38f, y + 12f, 176f)
                rectangle(222f, y + 5f, 402f, y + 12f, pale)
                if (group.valid > 0) rectangle(222f, y + 5f, 222f + 180f * group.passed / group.valid, y + 12f, teal)
                text("${group.passed}/${group.valid}", 417f, y + 12f, 80f)
                text(reportRate(group.passed, group.valid), 502f, y + 12f, 55f, 10f, teal, true)
                y += 20f
            }
        }
        heading(words.text("异常摘要", "Issues") + " · ${report.issues.size}", 63f)
        for (row in report.issues) {
            space(63f)
            val question = row.getJSONObject("q")
            val risk = if (row.optBoolean("risk")) " · " + words.name("严重风险") else ""
            val condition = row.optJSONObject("playback")?.let {
                listOf(it.optString("speaker"), it.optString("scene")).filter(String::isNotBlank).joinToString(" · ", transform = words::name)
            }.orEmpty()
            text(recordCode(question) + "   " + question.optString("title"), 38f, y + 12f, 340f, 10f, ink, true)
            text(words.outcome(row.optInt("score")) + risk, 394f, y + 12f, 165f, 10f, red, true)
            val sub = listOf(row.optString("time"), row.getJSONObject("env").optString("firmware"), condition,
                row.optString("stage").takeIf { it.isNotBlank() }?.let(words::name).orEmpty()).filter(String::isNotBlank)
            text(sub.joinToString(" · "), 38f, y + 28f, 520f, 9f, muted)
            text(row.optString("actual").ifBlank { row.optString("notes").ifBlank { "—" } }, 38f, y + 44f, 520f)
            rectangle(34f, y + 54f, 561f, y + 55f, pale)
            y += 63f
        }
    }
}
