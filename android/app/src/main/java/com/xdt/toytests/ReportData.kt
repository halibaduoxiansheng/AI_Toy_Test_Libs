package com.xdt.toytests

import org.json.JSONObject
import java.util.Locale
import kotlin.math.ceil

/** 用于按原保存顺序展示同一次任务的记录。筛选汇总没有任务编号，不从批次名推断测试耗时或完成状态。 */
internal class ReportTask(val title: String, val rows: List<JSONObject>, val id: String? = null) {
    private val last = rows.lastOrNull()?.optJSONObject("task").takeIf { id != null }
    val total = last?.optInt("total")?.takeIf { it > 0 }
    val complete = last?.optBoolean("complete") == true
    val elapsedMs = last?.optLong("elapsedMs", -1)?.takeIf { it >= 0 }
    val counts = rows.groupingBy { it.optInt("score") }.eachCount()
    val valid = (1..3).sumOf { counts[it] ?: 0 }
    val passed = counts[1] ?: 0
    val riskCount = rows.count { it.optBoolean("risk") }
}

/** 用法：传入历史记录 row，返回有效任务编号。兼容缺少该扩展的旧记录，不将其归到同一个虚拟任务。 */
private fun taskId(row: JSONObject): String? =
    (row.optJSONObject("task")?.opt("id") as? String)?.takeIf { it.isNotBlank() }

/** 用法：传入任务编号 id 和已分组的记录 rows，返回该任务的报告数据，标题优先使用保存时的方案名。 */
private fun taskOf(id: String, rows: List<JSONObject>): ReportTask {
    val last = rows.lastOrNull()
    val title = last?.optJSONObject("task")?.optString("title").orEmpty()
        .ifBlank { last?.optJSONObject("suite")?.optString("name").orEmpty() }
    return ReportTask(title, rows, id)
}

/** 用法：由最新完成的任务或历史列表传入记录 records 和编号 id，返回独立报告。整库更新后可能没有命中。 */
internal fun reportTask(records: List<JSONObject>, id: String): ReportTask =
    taskOf(id, records.filter { taskId(it) == id })

/** 用法：传入按保存顺序排列的 records，返回按最近活动倒序的任务。交替进行的多个清单仍各自独立。 */
internal fun reportHistory(records: List<JSONObject>): List<ReportTask> {
    val grouped = linkedMapOf<String, MutableList<JSONObject>>()
    for (row in records.asReversed()) {
        val id = taskId(row) ?: continue
        grouped.getOrPut(id) { mutableListOf() }.add(row)
    }
    return grouped.map { (id, reversed) -> taskOf(id, reversed.asReversed()) }
}

/** 界面在主线程收集本地化词条，传给后台统计和文件导出。用户输入的名称、证据和话术不翻译。 */
internal data class ReportWords(
    val english: Boolean,
    val names: Map<String, String>,
    val categories: Map<String, String>,
) {
    /** 用法：传入中文 zh 和英文 en，返回本次报告语言对应的文本。 */
    fun text(zh: String, en: String) = if (english) en else zh

    /** 用法：传入已知程序标签或代码 key，返回本地化标签；陌生扩展保留原码，缺测显示横线。 */
    fun name(key: String) = names[key] ?: key.ifBlank { "—" }

    /** 用法：传入能力类别 code，返回对应能力名称。旧版公共词典未收录的类别也保留英文名称。 */
    fun category(code: String): String = when {
        english && code == "N" -> "Noise and multiple speakers"
        english && code == "Q" -> "Clarification"
        english && code == "H" -> "Persona and consistency"
        else -> name(categories[code] ?: code)
    }

    /** 用法：传入判定代码 score，返回对应显示名。非正式判定保持空值。 */
    fun outcome(score: Int) = name(listOf("", "通过", "部分通过", "失败", "阻塞", "不适用").getOrNull(score).orEmpty())

    /** 用法：传入任务 task，返回用于报告及历史列表的标题。缺少标题时使用编号末六位区分同日测试。 */
    fun title(task: ReportTask) = task.title.ifBlank { text("测试任务", "Run") + " · " + task.id.orEmpty().takeLast(6) }
}

/** 用法：给定通过或达标次数 positive 和有效次数 valid，返回一位小数的百分比。无可用样本显示横线。 */
internal fun reportRate(positive: Int, valid: Int): String =
    if (valid == 0) "—" else String.format(Locale.ROOT, "%.1f%%", positive * 100.0 / valid)

/** 展示一行指标，samples 只记录实际有数据的题次。缺少分母时不显示虚假零值。 */
internal data class ReportMetric(val label: String, val value: String, val samples: Int? = null)

/** 供能力、语速、音色和背景分析共用，含已测但全部阻塞的组。 */
internal data class ReportGroup(val dimension: String, val label: String, val passed: Int, val valid: Int, val total: Int)

/** 用法：传入 task 和界面词条 words，返回各维度通过率。同题次多轮切换条件时归入“混合”，不重复计数。 */
private fun reportGroups(task: ReportTask, words: ReportWords): List<ReportGroup> = with(words) {
    val dimensions = listOf("cat" to text("能力", "Ability"), "speaker" to text("音色", "Voice"),
        "speed" to text("语速", "Speed"), "scene" to text("背景", "Scene"))
    val counts = dimensions.associate { it.first to linkedMapOf<String, IntArray>() }
    for (row in task.rows) {
        val score = row.optInt("score")
        val turns = playedTurns(row)
        for ((key, _) in dimensions) {
            val label = if (key == "cat") category(row.getJSONObject("q").optString("cat")) else {
                val values = turns.map { played ->
                    if (played.isNull(key)) "" else played.optString(key)
                }.distinct()
                val code = values.singleOrNull().orEmpty()
                when {
                    values.size > 1 -> text("多轮混合", "Mixed across turns")
                    code.isBlank() -> text("未记录", "Unknown")
                    key == "speed" -> "$code×"
                    else -> name(code)
                }
            }
            val group = counts.getValue(key).getOrPut(label) { IntArray(3) }
            if (score == 1) group[0]++
            if (score in 1..3) group[1]++
            group[2]++
        }
    }
    dimensions.flatMap { (key, dimension) ->
        counts.getValue(key).map { (label, group) ->
            ReportGroup(dimension, label, group[0], group[1], group[2])
        }
    }
}

/** 用法：传入已保存的记录 rows 和词条 words，返回与固件对比同口径的计时数据；每个指标独立剔除缺测。 */
private fun performance(rows: List<JSONObject>, words: ReportWords): List<ReportMetric> = with(words) {
    val first = rows.mapNotNull { metricValue(it, "first") }.sorted()
    val timeout = rows.mapNotNull { metricValue(it, "timeout") }
    val interruption = rows.mapNotNull { metricValue(it, "interrupt") }
    val timings = listOf(
        Triple(text("平均首响", "Mean first response"), first, first.average()),
        Triple(text("最慢首响", "Slowest first response"), first, first.lastOrNull()),
        Triple(text("P95 首响", "P95 first response"), first, first.getOrNull(ceil(first.size * .95).toInt() - 1)),
    )
    buildList {
        for ((label, samples, seconds) in timings) {
            add(ReportMetric(label, reportSeconds(seconds), samples.size))
        }
        for ((key, label) in listOf("length" to text("平均回答时长", "Mean reply"),
            "stop" to text("平均停播耗时", "Mean stop delay"))) {
            val samples = rows.mapNotNull { metricValue(it, key) }
            add(ReportMetric(label, reportSeconds(samples.average()), samples.size))
        }
        for ((samples, label) in listOf(timeout to text("超时", "Timeouts"),
            interruption to text("打断成功", "Successful interruptions"))) {
            val yes = samples.count { it == 100.0 }
            add(ReportMetric(label, if (samples.isEmpty()) "—" else "$yes/${samples.size} · " +
                reportRate(yes, samples.size), samples.size))
        }
    }
}

/** 用法：传入可能为空的秒数 value，返回带单位的时间。无样本时不输出 NaN。 */
private fun reportSeconds(value: Double?) =
    if (value == null || !value.isFinite()) "—" else String.format(Locale.ROOT, "%.2f s", value)

/** 报告页、工作簿和 PDF 共享的只读结果。按任务或已选范围计算，保持快照与统计口径一致。 */
internal class ReportData(val task: ReportTask, val words: ReportWords) {
    val title = words.title(task)
    val rate = reportRate(task.passed, task.valid)
    val overview = with(words) {
        buildList {
            val times = task.rows.map { it.optString("time") }.filter(String::isNotBlank)
            add(ReportMetric(text("保存时间", "Results saved"),
                listOfNotNull(times.minOrNull(), times.maxOrNull()).distinct().joinToString(" – ").ifBlank { "—" }))
            if (task.id != null) {
                val elapsed = task.elapsedMs?.let { ms ->
                    val seconds = ms / 1000
                    String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                }
                add(ReportMetric(text("有效耗时", "Active time"), elapsed ?: "—"))
            }
            for ((key, label) in listOf("firmware" to "固件版本", "batch" to "批次", "device" to "设备代号",
                "model" to "模型版本", "tester" to "测试人", "mode" to "对话模式", "network" to "网络环境", "memory" to "记忆开关")) {
                val values = task.rows.map { it.getJSONObject("env").optString(key).ifBlank { "—" } }.distinct()
                if (values.size == 1 && values.first() == "—" && key !in setOf("firmware", "batch", "device")) continue
                val extra = if (values.size > 3) text("等 ${values.size} 项", " · ${values.size} values") else ""
                add(ReportMetric(name(label), values.take(3).joinToString(" / ") + extra))
            }
        }
    }
    val results = with(words) {
        listOf(ReportMetric(text("严格通过率", "Strict pass rate"), rate, task.valid),
            ReportMetric(text("已判定", "Graded"), task.rows.size.toString())) +
            (1..5).map { ReportMetric(outcome(it), (task.counts[it] ?: 0).toString()) } +
            ReportMetric(name("严重风险"), task.riskCount.toString())
    }
    val performance = performance(task.rows, words)
    val groups = reportGroups(task, words)
    val failures = task.rows.filter { it.optInt("score") == 3 }
    val issues = task.rows.filter { it.optInt("score") in 2..4 || it.optBoolean("risk") }.sortedByDescending { it.optBoolean("risk") }
    val note = words.text("通过率不含阻塞、不适用。耗时取每次保存的秒数，缺测不补零。任一轮超时计一次超时。",
        "Pass rates exclude blocked and N/A. Times use saved seconds only. A timeout in any turn counts once.")
}
