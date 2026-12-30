package com.xdt.toytests

import org.json.JSONObject

/** 前四类是严格配对的结果，后面三类只用于说明缺少配对的原因，不参与统计。 */
internal enum class ComparisonStatus {
    REGRESSION, IMPROVED, STILL_FAILING, PASSED, CHANGED, ONE_SIDE, INCOMPLETE
}

/** 每行的左右两侧始终保留原始快照。无法配对时只填一侧，不把条件不同的实测拼成一对。 */
internal data class ComparisonEntry(
    val uid: String,
    val a: JSONObject?,
    val b: JSONObject?,
    val status: ComparisonStatus,
)

/** 各指标分别记录有效配对数和两组均值。比例的单位为百分数，时间的单位为秒。 */
internal data class PairedMeasure(val count: Int, val a: Double, val b: Double)

/** 结果列表含未配对项。metrics 只包含两侧均有有效样本的指标，retest 按题目永久标识去重。 */
internal data class ComparisonReport(
    val entries: List<ComparisonEntry>,
    val metrics: Map<String, PairedMeasure>,
    val retest: List<String>,
    val excluded: Int,
) {
    val pairs = entries.count { it.a != null && it.b != null }

    // 旧接口 retest 仍按题号去重，原条件复测改传每个退步条件的 B 侧快照，避免合并同题的多个场景。
    val regressionRecords: List<JSONObject> = retest.toSet().let { available ->
        entries.filter { it.status == ComparisonStatus.REGRESSION && it.uid in available }.mapNotNull { it.b }
    }
}

/** 同轮的播放条件。按类型保存以免文字中的分隔符导致误匹配，数字 1 和 1.0 视为相同。 */
internal data class TurnCondition(
    val turn: Int,
    val locale: String,
    val text: String,
    val source: String,
    val speaker: String,
    val speed: Double,
    val speech: Double,
    val scene: String,
    val noise: Double?,
    val snr: Double?,
    val interruption: List<Any?>?,
    val manualInterrupt: Boolean,
)

/** 同一永久标识下仍需核对语种、逐轮原话以及全部已播放轮次的实际话术与参数。 */
internal data class ComparisonKey(
    val uid: String,
    val lang: String,
    val prompts: List<String>,
    val turns: List<TurnCondition>,
    val latest: Int,
)

/** 用法：在接收外部 JSON 的对象上按 key 取数字。返回有限数值，未测量或类型异常时返回空。 */
private fun JSONObject.finiteNumber(key: String): Double? =
    (opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() }

/** 用法：在播放快照上按 key 取非空文本。返回原文，拒绝把空值、数字和子对象转换成可配对的话术。 */
private fun JSONObject.requiredText(key: String): String? =
    (opt(key) as? String)?.takeIf { it.isNotBlank() }

/**
 * 用法：传入单轮播放快照 playback 与题目轮数 size。返回本次实际播放条件，资料不全时返回空。
 * 安静时不用背景参数，固定信噪比下忽略未生效的手动音量。只比较插话计划，忽略提示阈值和实测结果。
 */
private fun turnCondition(playback: JSONObject, size: Int): TurnCondition? {
    val turn = playback.finiteNumber("turn") ?: return null
    if (turn != turn.toInt().toDouble() || turn.toInt() !in 1..size) return null
    if (playback.has("manualInterrupt") && playback.opt("manualInterrupt") !is Boolean) return null
    val scene = playback.requiredText("scene") ?: return null
    val snr = if (scene != "quiet" && !playback.isNull("snr")) playback.finiteNumber("snr") ?: return null else null
    val noise = if (scene == "quiet" || snr != null) null else {
        playback.finiteNumber("noise")?.takeIf { it in 0.0..1.0 } ?: return null
    }
    val timing = playback.optJSONObject("timing")
    val count = if (timing == null || timing.isNull("interruptCount")) 0.0
        else timing.finiteNumber("interruptCount") ?: return null
    if (count < 0 || count.toInt().toDouble() != count) return null
    val interruption = if (count > 0 && timing != null) {
        listOf(count, timing.finiteNumber("interruptDelayMs") ?: return null, timing.opt("interruptRandom") as? Boolean ?: return null,
            timing.requiredText("interruptText") ?: return null, timing.requiredText("interruptSpeaker") ?: return null,
            timing.finiteNumber("interruptVolume")?.takeIf { it in 0.0..1.0 } ?: return null)
    } else null
    return TurnCondition(
        turn.toInt(), playback.requiredText("locale") ?: return null, playback.requiredText("text") ?: return null,
        playback.requiredText("source") ?: return null, playback.requiredText("speaker") ?: return null,
        playback.finiteNumber("speed")?.takeIf { it > 0 } ?: return null,
        playback.finiteNumber("speech")?.takeIf { it in 0.0..1.0 } ?: return null,
        scene, noise, snr, interruption, playback.optBoolean("manualInterrupt"),
    )
}

/** 用法：传入记录 record。返回按原有播放顺序排列的快照，旧版只有最后一轮时使用 playback，异常轮次不参与配对。 */
internal fun playedTurns(record: JSONObject): List<JSONObject> {
    val rounds = record.optJSONArray("rounds")
    if (rounds != null && rounds.length() > 0) {
        return List(rounds.length()) { rounds.optJSONObject(it) ?: return emptyList() }
    }
    return listOfNotNull(record.optJSONObject("playback"))
}

/** 用法：传入判定记录 record，按历史题目与实际播放条件生成可比较的键，缺少快照时返回空。 */
internal fun comparisonKey(record: JSONObject): ComparisonKey? {
    val q = record.getJSONObject("q")
    val prompts = q.getString("prompt").lines().map(String::trim).filter(String::isNotEmpty)
    val conditions = playedTurns(record).map { turnCondition(it, prompts.size) ?: return null }
    if (conditions.isEmpty() || conditions.map { it.turn }.distinct().size != conditions.size) return null
    // 逐轮明细按轮次排序，但最终秒数来自最近一次播放。同样的两轮若分别重播了不同轮，不能拿来计算耗时差。
    val recent = record.optJSONObject("playback")
    val latest = if (recent == null) conditions.last() else turnCondition(recent, prompts.size) ?: return null
    if (latest !in conditions) return null
    return ComparisonKey(q.getString("uid"), q.getString("lang"), prompts, conditions, latest.turn)
}

/** 用法：为一条记录 record 取指标 field。返回秒数或百分值，未测量时返回空，保留明确测得的零值。 */
internal fun metricValue(record: JSONObject, field: String): Double? = when (field) {
    "pass" -> if (record.optInt("score") == 1) 100.0 else 0.0
    "promptMs", "totalMs" -> record.optJSONObject("playback")?.optJSONObject("timing")?.finiteNumber(field)
        ?.takeIf { it >= 0.0 }?.div(1000.0)
    "interrupt" -> when (record.optString("interruptResult")) {
        "success" -> 100.0
        "failed" -> 0.0
        else -> null
    }
    "timeout" -> {
        // 任何一轮明确超时即可判定本次超时。只有各轮都明确未超时，才把本次纳入未超时样本。
        val flags = playedTurns(record).map { it.optJSONObject("timing")?.opt("timeout") as? Boolean }
        when {
            true in flags -> 100.0
            flags.isNotEmpty() && flags.all { it == false } -> 0.0
            else -> null
        }
    }
    else -> record.optString(field).trim().toDoubleOrNull()?.takeIf { it in 0.0..86400.0 }
}

/** 用法：传入完整结果 rows。返回每个指标各自的同样本统计，两侧只要有一侧缺失就同时跳过，避免改变分母。 */
private fun comparisonMetrics(rows: List<ComparisonEntry>): Map<String, PairedMeasure> = buildMap {
    for (field in listOf("pass", "promptMs", "first", "length", "stop", "totalMs", "timeout", "interrupt")) {
        var count = 0
        var sumA = 0.0
        var sumB = 0.0
        for (row in rows) {
            val a = metricValue(row.a ?: continue, field) ?: continue
            val b = metricValue(row.b ?: continue, field) ?: continue
            sumA += a
            sumB += b
            count++
        }
        if (count > 0) put(field, PairedMeasure(count, sumA / count, sumB / count))
    }
}

/** 按同一组播放条件保存两侧所有有效记录，unmatched 非空表示该项只展示不统计。 */
internal data class MatchedRuns(
    val uid: String,
    val a: List<JSONObject>,
    val b: List<JSONObject>,
    val unmatched: ComparisonStatus? = null,
)

/** 用法：传入整库 bank、固件或批次字段 field 和两个分组 a、b。返回按保存顺序配对的历史及排除的判定数。 */
internal fun matchedRuns(bank: QuestionBank, field: String, a: String, b: String): Pair<List<MatchedRuns>, Int> {
    require(field == "firmware" || field == "batch")
    require(a.isNotBlank() && b.isNotBlank() && a != b)
    val left = linkedMapOf<ComparisonKey, MutableList<JSONObject>>()
    val right = linkedMapOf<ComparisonKey, MutableList<JSONObject>>()
    val rows = mutableListOf<MatchedRuns>()
    var excluded = 0
    for (record in bank.records) {
        val group = record.getJSONObject("env").optString(field).trim()
        if (group != a && group != b) continue
        if (record.optInt("score") !in 1..3) {
            excluded++
            continue
        }
        val key = comparisonKey(record)
        if (key == null) {
            val uid = record.getJSONObject("q").getString("uid")
            rows += MatchedRuns(uid, listOfNotNull(record.takeIf { group == a }),
                listOfNotNull(record.takeIf { group == b }), ComparisonStatus.INCOMPLETE)
        } else {
            val side = if (group == a) left else right
            side.getOrPut(key) { mutableListOf() }.add(record)
        }
    }
    val leftIds = left.keys.mapTo(mutableSetOf()) { it.uid }
    val rightIds = right.keys.mapTo(mutableSetOf()) { it.uid }
    for (key in left.keys + right.keys) {
        val first = left[key].orEmpty()
        val second = right[key].orEmpty()
        val unmatched = when {
            first.isNotEmpty() && second.isNotEmpty() -> null
            key.uid in leftIds && key.uid in rightIds -> ComparisonStatus.CHANGED
            else -> ComparisonStatus.ONE_SIDE
        }
        rows += MatchedRuns(key.uid, first, second, unmatched)
    }
    return rows to excluded
}

/**
 * 用法：传入当前整库 bank、分组字段 field（固件或批次）以及 A、B 两组名称 a、b。
 * 返回严格配对、各指标有效样本及退步复测题单。按记录保存顺序保留同一条件下的最后一次有效判定。
 * 通过、部分通过、失败依次为 1、2、3。阻塞和不适用不挤掉以前的有效数据，不把已删题加入复测。
 */
internal fun compareFirmware(bank: QuestionBank, field: String, a: String, b: String): ComparisonReport {
    val (groups, excluded) = matchedRuns(bank, field, a, b)
    val rows = groups.map { group ->
        val first = group.a.lastOrNull()
        val second = group.b.lastOrNull()
        val status = when {
            first == null || second == null -> requireNotNull(group.unmatched)
            first.getInt("score") < second.getInt("score") -> ComparisonStatus.REGRESSION
            first.getInt("score") > second.getInt("score") -> ComparisonStatus.IMPROVED
            second.getInt("score") == 1 -> ComparisonStatus.PASSED
            else -> ComparisonStatus.STILL_FAILING
        }
        ComparisonEntry(group.uid, first, second, status)
    }
    val retest = rows.filter { it.status == ComparisonStatus.REGRESSION && it.uid in bank.byId }.map { it.uid }.distinct()
    return ComparisonReport(rows.sortedBy { it.status }, comparisonMetrics(rows), retest, excluded)
}
