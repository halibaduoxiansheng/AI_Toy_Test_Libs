package com.xdt.toytests

import org.json.JSONObject

/** 处理状态仅由同一固件及同一测试条件的最近有效判定决定。 */
internal enum class FailureStatus { PENDING, PARTIAL, RESOLVED }

/** 问题记录保留原始顺序，不修改历史。verifiedIn 仅提示另一固件稍后验证通过，不改变本版本的状态。 */
internal data class FailureEntry(
    val uid: String,
    val firmware: String,
    val status: FailureStatus,
    val history: List<JSONObject>,
    val available: Boolean,
    val changed: Boolean,
    val missing: Boolean,
    val verifiedIn: String?,
) {
    val latest = history.last()
    val failures = history.count { it.optInt("score") == 3 }
    val lastFailure = history.lastOrNull { it.optInt("score") == 3 }?.optString("time").orEmpty()
}

/** 缺少播放条件时，每次记录单独列出，不用同题的其他声音或人工朗读结果抵消失败。 */
private data class FailureKey(
    val firmware: String,
    val condition: ComparisonKey?,
    val expected: String,
    val unknownIndex: Int,
)

/** 同一固件、同一条件的有效记录集合。lastIndex 取原始保存顺序，不依赖用户可能调整的设备时间。 */
private class FailureGroup {
    val history = mutableListOf<JSONObject>()
    var lastIndex = -1
}

/** 用法：传入完整题库 bank，返回按固件和逐轮播放条件归集的有效记录，忽略阻塞和不适用。 */
private fun failureGroups(bank: QuestionBank): Map<FailureKey, FailureGroup> {
    val groups = linkedMapOf<FailureKey, FailureGroup>()
    for ((index, record) in bank.records.withIndex()) {
        if (record.optInt("score") !in 1..3) continue
        val firmware = record.getJSONObject("env").optString("firmware").trim()
        // 最近重播轮次只影响耗时比较。复测任务在实际播放过的轮次和每轮参数相同时视为相同条件。
        val condition = comparisonKey(record)?.copy(latest = 0)
        // 条件还原时要求通过标准一致。修改通过条件后按新标准通过，不能自动解决旧标准下的失败。
        val expected = record.getJSONObject("q").optString("expected")
        val key = FailureKey(firmware, condition, expected, if (condition == null) index else -1)
        val group = groups.getOrPut(key) { FailureGroup() }
        group.history += record
        group.lastIndex = index
    }
    return groups
}

/** 用法：首页传入当前 bank，返回原题仍存在、最近一次有效判定是失败的条件数量。 */
internal fun pendingFailureCount(bank: QuestionBank): Int = failureGroups(bank).values.count { group ->
    val record = group.history.last()
    record.optInt("score") == 3 && record.getJSONObject("q").getString("uid") in bank.byId
}

/** 用法：传入已保存的题目 old 和当前题目 current，返回原话、语言、翻译或通过条件是否变化。 */
private fun failureQuestionChanged(old: JSONObject, current: JSONObject): Boolean =
    listOf("lang", "region", "prompt", "expected").any { old.optString(it) != current.optString(it) } ||
        listOf("en", "yue").any { old.optJSONObject("spoken")?.optString(it) != current.optJSONObject("spoken")?.optString(it) } ||
        old.optJSONObject("cn")?.optString("prompt") != current.optJSONObject("cn")?.optString("prompt")

/**
 * 用法：传入整库 bank，返回按最近测试顺序排列的待处理、部分通过及已解决问题。
 * 只出现过通过的组不在问题清单中展示，但可作为其他固件后续已验证通过的依据。
 */
internal fun failureHistory(bank: QuestionBank): List<FailureEntry> {
    val groups = failureGroups(bank).entries.sortedByDescending { it.value.lastIndex }
    val verified = mutableMapOf<Pair<ComparisonKey, String>, String>()
    return buildList {
        for ((key, group) in groups) {
            val latest = group.history.last()
            val condition = key.condition
            val status = when (latest.optInt("score")) {
                3 -> FailureStatus.PENDING
                2 -> FailureStatus.PARTIAL
                else -> {
                    // 固件名称可以任意填写，按记录时间先后提示具体验证版本，不尝试比较版本字符串。
                    if (condition != null && key.firmware.isNotBlank()) {
                        verified.putIfAbsent(condition to key.expected, key.firmware)
                    }
                    if (group.history.all { it.optInt("score") == 1 }) continue
                    FailureStatus.RESOLVED
                }
            }
            val old = latest.getJSONObject("q")
            val uid = old.getString("uid")
            val current = bank.byId[uid]
            val other = if (status == FailureStatus.RESOLVED || condition == null || key.firmware.isBlank()) null
                else verified[condition to key.expected]
            add(FailureEntry(uid, key.firmware, status, group.history, current != null,
                current != null && failureQuestionChanged(old, current),
                condition == null || condition.turns.size != condition.prompts.size, other))
        }
    }
}
