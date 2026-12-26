package com.xdt.toytests

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** 首响和回答阈值为零时关闭提醒。打断题号为空时关闭插话，轮次从零开始，所有时间单位均为毫秒。 */
internal data class TimingPolicy(
    val firstLimitMs: Int = 0,
    val replyLimitMs: Int = 0,
    val interruptUid: String = "",
    val interruptTurn: Int = 0,
    val delayMs: Int = 1000,
    val random: Boolean = false,
    val count: Int = 1,
    val speaker: String = "female",
    val volume: Float = .85f,
) {
    /** 用法：保存计时和插话设置时调用。无参数，返回只含配置的对象。 */
    fun toJson(): JSONObject = JSONObject()
        .put("firstLimitMs", firstLimitMs).put("replyLimitMs", replyLimitMs)
        .put("interruptUid", interruptUid).put("interruptTurn", interruptTurn)
        .put("delayMs", delayMs).put("random", random).put("count", count)
        .put("speaker", speaker).put("volume", volume.toDouble())

    companion object {
        /** 用法：传入本机配置 data。返回恢复的策略，旧配置没有的选项沿用默认值。 */
        fun fromJson(data: JSONObject): TimingPolicy = TimingPolicy(
            data.optInt("firstLimitMs"), data.optInt("replyLimitMs"),
            data.optString("interruptUid"), data.optInt("interruptTurn"),
            data.optInt("delayMs", 1000), data.optBoolean("random"), data.optInt("count", 1),
            data.optString("speaker", "female"), data.optDouble("volume", .85).toFloat(),
        )
    }
}

/** 一次具体测试的播放参数。repeat 从一开始，snr 为空时使用独立音量。 */
internal data class RunCondition(
    val locale: String, val speaker: String, val speed: Float, val scene: String,
    val speech: Float, val noise: Float, val snr: Int?, val repeat: Int,
)

/** 用法：传入题单中的独立位置 slot，返回原题号。题库的合法题号不包含分隔符。 */
internal fun questionUid(slot: String): String = slot.substringBefore('@')

/** 用法：从本机数据按 key 取得选择列表，返回按原顺序保存的字符串，保留草稿中的空选择。 */
internal fun JSONObject.strings(key: String): List<String> {
    val array = getJSONArray(key)
    return List(array.length()) { array.getString(it) }
}

/** 参数 ids 是固定顺序的题号，语言、音色、速度和场景做笛卡尔积，每组按题序播放，整套重复 repeats 次。 */
internal data class TestSuite(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val ids: List<String> = emptyList(),
    val locales: List<String> = listOf("auto"),
    val speakers: List<String> = listOf("female"),
    val speeds: List<Float> = listOf(1f),
    val scenes: List<String> = listOf("quiet"),
    val speech: Float = .85f,
    val noise: Float = .35f,
    val snr: Int? = null,
    val repeats: Int = 1,
    val mode: AdvanceMode = AdvanceMode.QUESTION,
    val quietMs: Int = 2000,
    val timing: TimingPolicy = TimingPolicy(),
) {
    val combinations: Long get() = locales.size.toLong() * speakers.size * speeds.size * scenes.size
    val total: Long get() = combinations * ids.size * repeats

    /** 用法：开始测试前调用，无参数。返回有序独立位置，每次重复都能各自判定和恢复。 */
    fun slots(): List<String> {
        require(total in 1L..10000L && repeats in 1..100)
        return List(total.toInt()) { "${ids[it % ids.size]}@$it" }
    }

    /** 用法：传入从零开始的位置 index，返回唯一对应的条件。按需计算，无需为每道题展开全部配置。 */
    fun condition(index: Int): RunCondition {
        require(index >= 0 && index < total)
        var group = index / ids.size
        val scene = scenes[group % scenes.size]
        group /= scenes.size
        val speed = speeds[group % speeds.size]
        group /= speeds.size
        val speaker = speakers[group % speakers.size]
        group /= speakers.size
        return RunCondition(locales[group % locales.size], speaker, speed, scene, speech, noise, snr, group / locales.size + 1)
    }

    /** 用法：保存方案或固定本次执行参数时调用，无参数。返回不含题目正文、音频、结果的本机对象。 */
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("ids", JSONArray(ids))
        .put("locales", JSONArray(locales)).put("speakers", JSONArray(speakers))
        .put("speeds", JSONArray(speeds)).put("scenes", JSONArray(scenes))
        .put("speech", speech.toDouble()).put("noise", noise.toDouble()).put("snr", snr)
        .put("repeats", repeats).put("mode", mode.name).put("quietMs", quietMs)
        .put("timing", timing.toJson())

    companion object {
        /** 用法：传入仅来自本机的方案 data，返回保持选择顺序的方案，运行上限在执行前另行校验。 */
        fun fromJson(data: JSONObject): TestSuite = TestSuite(
            data.getString("id"), data.getString("name"), data.strings("ids"),
            data.strings("locales"), data.strings("speakers"),
            data.getJSONArray("speeds").let { a -> List(a.length()) { a.getDouble(it).toFloat() } },
            data.strings("scenes"), data.getDouble("speech").toFloat(), data.getDouble("noise").toFloat(),
            if (data.isNull("snr")) null else data.getInt("snr"), data.getInt("repeats"),
            AdvanceMode.valueOf(data.getString("mode")), data.getInt("quietMs"),
            TimingPolicy.fromJson(data.getJSONObject("timing")),
        )
    }
}
