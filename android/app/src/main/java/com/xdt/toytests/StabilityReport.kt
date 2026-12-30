package com.xdt.toytests

import org.json.JSONObject

/** 每项指标独立保留双方有读数的条件数、样本量和汇总值。时间用秒，比例用百分数。 */
internal data class StabilityMetric(val groups: Int, val countA: Int, val countB: Int, val a: Double, val b: Double)

/** 某一侧全部有效判定的次数。阻塞和不适用在配对前已单独排除。 */
internal data class StabilityCounts(val pass: Int, val partial: Int, val failed: Int) {
    val total = pass + partial + failed
    val rate: Double? = if (total > 0) 100.0 * pass / total else null
}

/** 单个题目及播放条件下，两侧所有的原始记录及其计数。只比较严格通过率，不用最近一次判定替代。 */
internal data class StabilityEntry(val runs: MatchedRuns, val a: StabilityCounts, val b: StabilityCounts) {
    // 用交叉相乘比较比例，避免不同样本量下相同比例因浮点误差被标记为退步。
    val status: ComparisonStatus = runs.unmatched ?: when {
        b.pass.toLong() * a.total < a.pass.toLong() * b.total -> ComparisonStatus.REGRESSION
        b.pass.toLong() * a.total > a.pass.toLong() * b.total -> ComparisonStatus.IMPROVED
        b.pass == b.total -> ComparisonStatus.PASSED
        else -> ComparisonStatus.STILL_FAILING
    }
}

/** 明细含未配对项。总次数、各项指标与少样本提醒只统计可比条件。复测按条件逐项传递原始记录。 */
internal data class StabilityReport(
    val entries: List<StabilityEntry>,
    val a: StabilityCounts,
    val b: StabilityCounts,
    val metrics: Map<String, StabilityMetric>,
    val excluded: Int,
    val retest: List<JSONObject>,
) {
    val pairs = entries.count { it.runs.unmatched == null }
    val smallSamples = entries.count { it.runs.unmatched == null && minOf(it.a.total, it.b.total) < 5 }
}

/** 用法：传入某一侧的记录 records，返回通过、部分通过与失败的次数，不计未判定的记录。 */
private fun stabilityCounts(records: List<JSONObject>): StabilityCounts =
    StabilityCounts(records.count { it.optInt("score") == 1 }, records.count { it.optInt("score") == 2 },
        records.count { it.optInt("score") == 3 })

/** 用法：传入一侧各条件的非空首响列表 groups。返回每个条件权重相同的第 95 百分位数（秒）。 */
private fun weightedP95(groups: List<List<Double>>): Double {
    // 每个条件的总权重为 1，条件内部每个样本均分。单组时等价于按向上取整的第 95% 顺位取原始值。
    val sorted = groups.flatMap { values -> values.map { it to 1.0 / values.size } }.sortedBy { it.first }
    var cumulative = 0.0
    for ((value, weight) in sorted) {
        cumulative += weight
        if (cumulative + 1e-9 >= groups.size * .95) return value
    }
    return sorted.last().first
}

/**
 * 用法：传入可比的题目和播放条件 groups，返回双方都有读数的各项指标。
 * 每项先在同条件内算平均，再按条件等权汇总。最大值仍为所有可比实测的最大值，不平均各组的极值。
 */
private fun stabilityMetrics(groups: List<MatchedRuns>): Map<String, StabilityMetric> = buildMap {
    for (field in listOf("pass", "first", "length", "timeout", "interrupt", "stop", "promptMs", "totalMs")) {
        val a = mutableListOf<List<Double>>()
        val b = mutableListOf<List<Double>>()
        for (group in groups) {
            val left = group.a.mapNotNull { metricValue(it, field) }
            val right = group.b.mapNotNull { metricValue(it, field) }
            if (left.isEmpty() || right.isEmpty()) continue
            a += left
            b += right
        }
        if (a.isEmpty()) continue
        val metric = StabilityMetric(a.size, a.sumOf { it.size }, b.sumOf { it.size },
            a.map { it.average() }.average(), b.map { it.average() }.average())
        put(field, metric)
        if (field == "first") {
            put("maxFirst", metric.copy(a = a.maxOf { it.maxOrNull()!! }, b = b.maxOf { it.maxOrNull()!! }))
            put("p95First", metric.copy(a = weightedP95(a), b = weightedP95(b)))
        }
    }
}

/**
 * 用法：传入完整题库 bank、维度 field（固件或批次）以及两侧名称 a、b。
 * 返回全次数稳定性报告。两组样本量可不同，未配对记录只在明细中展示。复测取 B 侧实际未通过的记录。
 */
internal fun compareStability(bank: QuestionBank, field: String, a: String, b: String): StabilityReport {
    val (groups, excluded) = matchedRuns(bank, field, a, b)
    val entries = groups.map { StabilityEntry(it, stabilityCounts(it.a), stabilityCounts(it.b)) }.sortedBy { it.status }
    val pairs = groups.filter { it.unmatched == null }
    val retest = entries.filter { it.status == ComparisonStatus.REGRESSION && it.runs.uid in bank.byId }
        .mapNotNull { entry -> entry.runs.b.lastOrNull { it.optInt("score") != 1 } }

    return StabilityReport(entries, stabilityCounts(pairs.flatMap { it.a }), stabilityCounts(pairs.flatMap { it.b }),
        stabilityMetrics(pairs), excluded, retest)
}
