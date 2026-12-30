package com.xdt.toytests

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** 每个执行位置独立保存轮次、最新播放轮、各轮实际参数、人工填写和等待状态。只保存数字和文本。 */
internal data class StepDraft(
    val turn: Int = 0,
    val latest: Int = 0,
    val rounds: Map<Int, String> = emptyMap(),
    val form: Boolean = false,
    val score: Int = 0,
    val risk: Boolean = false,
    val values: Map<String, String> = emptyMap(),
    val answered: Boolean = false,
    val pending: Boolean = false,
    // 仅本题次有效。换场景或再次测试同一题仍须重新执行操作。
    val confirmed: Set<String> = emptySet(),
    val finishing: Boolean = false,
    val guided: Boolean = false,
    val pausedAtNode: Boolean = false,
    val manualControl: Boolean = false,
) {
    val playback: String? get() = rounds[latest]

    /** 用法：传入播放器更新的 snapshot，返回当前轮替换后的草稿。重播和动态音量不会凭空增加轮数。 */
    fun played(snapshot: String): StepDraft {
        val number = JSONObject(snapshot).getInt("turn")
        return copy(latest = number, rounds = rounds + (number to snapshot))
    }

    /** 用法：无参数，返回最近一次实测的估算秒数。缺少首响或未听完时留空，人工填写优先。 */
    fun estimates(): Map<String, String> {
        val timing = playback?.let { JSONObject(it).optJSONObject("timing") } ?: return emptyMap()
        return buildMap {
            for ((field, name) in listOf("first" to "firstMs", "length" to "replyMs")) {
                val ms = timing.optLong(name, -1)
                if (ms >= 0) put(field, (ms / 1000.0).toString())
            }
        }
    }

    /** 用法：人工点击保存后传入 record、可选方案 suite 和从一开始的任务序号 index。无返回值。 */
    fun attach(record: JSONObject, suite: TestSuite?, index: Int) {
        playback?.let { record.put("playback", JSONObject(it)) }
        if (rounds.isNotEmpty()) record.put("rounds", JSONArray(rounds.toSortedMap().values.map { JSONObject(it) }))
        for ((key, value) in estimates()) {
            if (key !in values && record.optString(key).isBlank()) record.put(key, value)
        }
        values["interruptResult"]?.takeIf { it in listOf("success", "failed") }?.let { record.put("interruptResult", it) }
        if (suite != null) {
            val condition = suite.condition(index - 1)
            record.put("suite", JSONObject().put("name", suite.name).put("repeat", condition.repeat)
                .put("index", index).put("total", suite.total))
        }
    }

    /** 用法：写入本机草稿时调用，无参数。返回可独立存储的单个位置，不包含音频路径。 */
    fun toJson(): JSONObject = JSONObject().put("turn", turn).put("latest", latest)
        .put("rounds", JSONArray(rounds.values.map { JSONObject(it) }))
        .put("form", form).put("score", score).put("risk", risk).put("values", JSONObject(values))
        .put("answered", answered).put("pending", pending)
        .put("confirmed", JSONArray(confirmed.toList())).put("finishing", finishing)
        .put("guided", guided).put("pausedAtNode", pausedAtNode)
        .put("manualControl", manualControl)

    companion object {
        /** 用法：读取单个位置的 data，返回可继续填写的草稿。没有的轮次保持为空。 */
        fun fromJson(data: JSONObject): StepDraft = StepDraft(
            data.getInt("turn"), data.getInt("latest"),
            data.getJSONArray("rounds").objects().associate { it.getInt("turn") to it.toString() },
            data.getBoolean("form"), data.getInt("score"), data.getBoolean("risk"),
            data.getJSONObject("values").let { fields -> fields.keys().asSequence().associateWith { fields.getString(it) } },
            data.getBoolean("answered"), data.getBoolean("pending"),
            if (data.has("confirmed")) data.strings("confirmed").toSet() else emptySet(),
            data.optBoolean("finishing"), data.optBoolean("guided"), data.optBoolean("pausedAtNode"),
            data.optBoolean("manualControl"),
        )
    }
}

/** 任务头只记录位置和配置。完成位置用序号保存，重复测试无需复制一万份题目正文。 */
internal data class Checkpoint(
    val id: String, val updated: Long, val suite: TestSuite?, val ids: List<String>, val signature: String,
    val position: Int, val turn: Int, val queue: Boolean, val mode: AdvanceMode, val quietMs: Int,
    val timing: TimingPolicy, val review: Boolean, val graded: Set<Int>, val environment: JSONObject,
    val task: TaskSettings = TaskSettings(), val elapsedMs: Long = 0,
) {
    val total: Int get() = suite?.total?.toInt() ?: ids.size
    val uid: String get() = questionUid(order()[position])

    /** 用法：恢复前无参调用。返回与开始时顺序一致的独立执行位置。 */
    fun order(): List<String> = task.ordered(ids, suite)

    /** 用法：传入当前题库 bank。返回原题和打断话术是否仍在且内容保持一致。 */
    fun valid(bank: QuestionBank): Boolean = signature == questionSignature(bank, ids, timing, task)

    /** 用法：保存本机任务头时调用，无参数。返回可恢复的配置、位置和完成信息。 */
    fun toJson(): JSONObject = JSONObject().put("id", id).put("updated", updated).put("suite", suite?.toJson())
        .put("ids", JSONArray(ids)).put("signature", signature).put("position", position).put("turn", turn)
        .put("queue", queue).put("mode", mode.name).put("quietMs", quietMs).put("timing", timing.toJson())
        .put("review", review).put("graded", JSONArray(graded)).put("environment", environment)
        .put("task", task.toJson()).put("elapsedMs", elapsedMs)

    companion object {
        /** 用法：读取本机断点 data。返回独立配置，不还原任何麦克风权限或正在执行的播放请求。 */
        fun fromJson(data: JSONObject): Checkpoint = Checkpoint(
            data.getString("id"), data.getLong("updated"), data.optJSONObject("suite")?.let(TestSuite::fromJson),
            data.strings("ids"), data.getString("signature"), data.getInt("position"), data.getInt("turn"),
            data.getBoolean("queue"), AdvanceMode.valueOf(data.getString("mode")), data.getInt("quietMs"),
            TimingPolicy.fromJson(data.getJSONObject("timing")), data.getBoolean("review"),
            data.getJSONArray("graded").let { a -> List(a.length()) { a.getInt(it) }.toSet() },
            data.getJSONObject("environment"),
            data.optJSONObject("task")?.let(TaskSettings::fromJson) ?: TaskSettings(),
            data.optLong("elapsedMs"),
        )
    }
}

/** id 为任务编号，header 置空表示结束整个任务，draft 置空只移除已判定的 slot。 */
internal data class ProgressChange(val id: String, val header: Checkpoint?, val slot: String = "", val draft: StepDraft? = null)

/** 用法：传入题库 bank、原始题号 ids、计时策略 timing 和任务设置 task，按任务版本生成内容摘要。缺题返回空串，禁止错位续测。 */
internal fun questionSignature(bank: QuestionBank, ids: List<String>, timing: TimingPolicy, task: TaskSettings = TaskSettings()): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (uid in ids + listOfNotNull(timing.interruptUid.ifBlank { null })) {
        val q = bank.byId[uid] ?: return ""
        if (task.checkOperations) {
            digest.update(operationsOf(q).toString().toByteArray())
            digest.update(0.toByte())
        }
        for (value in listOf(uid, q.optString("lang"), q.optString("region"), q.optString("prompt"),
                q.optJSONObject("cn")?.optString("prompt"), q.optJSONObject("spoken")?.optString("en"),
                q.optJSONObject("spoken")?.optString("yue"), q.optString("expected"))) {
            digest.update(value.orEmpty().toByteArray())
            digest.update(0.toByte())
        }
    }
    return java.util.Base64.getEncoder().encodeToString(digest.digest())
}
