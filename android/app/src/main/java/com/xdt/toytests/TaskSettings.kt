package com.xdt.toytests

import org.json.JSONArray
import org.json.JSONObject

/**
 * 一次任务共用的信息。deferred 保存需要放到末尾的题号，replayKeys 按原始位置保存历史记录键。
 * 断点不复制大段题文、个人录音和文件路径。checkOperations 用于区分旧版不含操作节点的断点。
 */
internal data class TaskSettings(
    val title: String = "",
    val deferred: Set<String> = emptySet(),
    val replayKeys: List<String> = emptyList(),
    val checkOperations: Boolean = false,
) {
    /** 用法：传入原始题号 ids 与可选方案 suite，返回实际顺序。先编号再推迟，防止复测或重复方案用错播放条件。 */
    fun ordered(ids: List<String>, suite: TestSuite?): List<String> {
        val slots = when {
            suite != null -> suite.slots()
            replayKeys.isNotEmpty() -> ids.mapIndexed { i, id -> "$id@$i" }
            else -> ids
        }
        if (deferred.isEmpty()) return slots
        val (later, normal) = slots.partition { questionUid(it) in deferred }
        return normal + later
    }

    /** 用法：保存任务头时调用，无参数。返回仅供当前手机恢复的配置。 */
    fun toJson(): JSONObject = JSONObject().put("title", title).put("deferred", JSONArray(deferred.toList()))
        .put("replayKeys", JSONArray(replayKeys)).put("checkOperations", checkOperations)

    companion object {
        /** 用法：传入本机断点对象 data，返回当次任务的固定配置。 */
        fun fromJson(data: JSONObject) = TaskSettings(data.optString("title"), data.strings("deferred").toSet(),
            data.strings("replayKeys"), data.optBoolean("checkOperations"))
    }
}

/** 用法：传入实际槽位 slot 及未编号时的顺序值 fallback，返回原始的零基条件序号。 */
internal fun sourceIndex(slot: String, fallback: Int): Int = slot.substringAfter('@', "").toIntOrNull() ?: fallback

/** 活动耗时只使用单调时钟。initial 是断点保存的毫秒数，now 为可在测试时替换的计时函数。 */
internal class TaskClock(initial: Long = 0, private val now: () -> Long = { System.nanoTime() / 1_000_000L }) {
    private var accumulated = initial
    private var since: Long? = null

    /** 用法：页面前台且无需等待人工操作时传入 active=true。无返回值，多次接收同一状态不会重复累计。 */
    fun track(active: Boolean) {
        if (active && since == null) since = now()
        if (!active && since != null) {
            accumulated = elapsed()
            since = null
        }
    }

    /** 用法：生成断点或正式记录时调用，无参数。返回累计有效毫秒，不改变计时状态。 */
    fun elapsed(): Long = accumulated + (since?.let { (now() - it).coerceAtLeast(0) } ?: 0L)
}

/** 用法：传入任务内的 slot、当前顺序 order 与完成状态 complete，返回本条记录的任务快照。 */
internal fun TestPlan.taskSnapshot(slot: String, order: List<String>, complete: Boolean): JSONObject {
    val index = order.indexOf(slot)
    val result = JSONObject().put("id", id).put("title", task.title.ifBlank { suite?.name.orEmpty() })
        .put("index", index + 1).put("total", order.size).put("complete", complete)
        .put("elapsedMs", clock.elapsed()).put("mode", preferredMode.name)
        .put("quietMs", if (replay.isEmpty()) quietMs else replayTurn(slot, 0)?.quietMs ?: 2000)
    task.replayKeys.getOrNull(sourceIndex(slot, index))?.let { result.put("retestOf", it) }
    return result
}
