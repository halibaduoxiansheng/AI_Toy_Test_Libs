package com.xdt.toytests

import org.json.JSONArray
import org.json.JSONObject

/**
 * 一次需要测试人配合的操作。kind 表示题前、指定轮前、回答中或题后，turn 从 1 开始。
 * text 仅供人阅读，绝不拼入朗读文本。interrupt 仅用于回答中需要立即播放下一轮的插话。
 * 题前与题后的轮号统一指向首轮和末轮，编辑时据新轮数调整，避免与展示位置脱节。
 */
internal data class Operation(
    val kind: String,
    val turn: Int,
    val text: String,
    val interrupt: Boolean = false,
) {
    /** 用法：编辑器修改轮次后传入总轮数 count。返回重新定位题前、题后节点的副本，具体轮次留给用户核对。 */
    fun aligned(count: Int): Operation = when (kind) {
        "before" -> copy(turn = 1)
        "after" -> copy(turn = count)
        else -> this
    }

    /** 用法：持久化节点时无参调用。返回独立的网页兼容对象，未开启插话时省略可选开关。 */
    fun toJson(): JSONObject = JSONObject().put("kind", kind).put("turn", turn).put("text", text).also {
        if (interrupt) it.put("interrupt", true)
    }
}

/** 用法：传入编辑草稿或已存的节点数组 data。返回保留输入顺序的节点，类型错误时拒绝隐式转换。 */
internal fun readOperations(data: JSONArray): List<Operation> = List(data.length()) { index ->
    val item = data.getJSONObject(index)
    require(item.opt("kind") is String && item.opt("text") is String && item.opt("turn") is Int)
    require(!item.has("interrupt") || item.opt("interrupt") is Boolean)
    Operation(item.getString("kind"), item.getInt("turn"), item.getString("text"), item.optBoolean("interrupt"))
}

/**
 * 用法：从编辑器或导入流程传入步骤 items 以及有效话术轮数 count。返回能否无歧义地依次执行。
 * 同一触发位置的多项要求写在同一段说明中。插话要直接播放下一句，目标轮前不能再等待人工确认。
 */
internal fun validOperations(items: List<Operation>, count: Int): Boolean {
    val occupied = mutableSetOf<Pair<String, Int>>()
    for (item in items) {
        if (item.kind !in listOf("before", "turn", "live", "after") || item.text.isBlank() ||
            item.turn !in 1..count || item != item.aligned(count) || !occupied.add(item.kind to item.turn)
        ) return false
        if (item.interrupt && (item.kind != "live" || item.turn == count)) return false
    }
    return items.none { it.interrupt && ("turn" to it.turn + 1) in occupied }
}

/**
 * 用法：播放、导入和历史查看时传入题目 question。返回按实际执行顺序排列的节点，旧题缺字段时返回空列表。
 * 保存前拒绝损坏、重复和越界的数据；不静默丢弃会影响测试条件的操作。
 */
internal fun operationsOf(question: JSONObject): List<Operation> {
    if (!question.has("operations")) return emptyList()
    val items = readOperations(question.getJSONArray("operations"))
    require(validOperations(items, question.getString("prompt").lines().count(String::isNotBlank)))
    return items.sortedWith(compareBy<Operation> { it.turn }.thenBy {
        when (it.kind) {
            "before" -> 0
            "turn" -> 1
            "live" -> 2
            else -> 3
        }
    })
}
