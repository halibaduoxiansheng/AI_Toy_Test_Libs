package com.xdt.toytests

import androidx.compose.runtime.*
import org.json.JSONObject

/** 一次清单的执行方式。手动、逐题判定、整单播后集中判定均由用户明确选择。 */
internal enum class AdvanceMode { MANUAL, QUESTION, LIST }

/**
 * 用法：为本次题单创建计划，mode 为执行方式，quietMs 为回话结束后需保持的安静毫秒数，isQueue 标记多选清单。
 * 计划只随页面模型存活。待判定项只含已经播放的条件，不含音频，也没有默认成绩。
 */
internal class TestPlan(
    mode: AdvanceMode = AdvanceMode.MANUAL,
    quietMs: Int = 2000,
    val isQueue: Boolean = false,
) {
    var mode by mutableStateOf(mode)
        private set
    var quietMs by mutableIntStateOf(quietMs)
        private set
    var requested by mutableStateOf<String?>(null)
    val pending = mutableStateMapOf<String, String>()
    var review by mutableStateOf(false)
        private set
    var showReview by mutableStateOf(false)

    /** 用法：从当前题开始自动测试。uid 是首题，next 是执行方式，delay 是静音时长。无返回值。 */
    fun start(uid: String, next: AdvanceMode = mode, delay: Int = quietMs) {
        mode = next
        quietMs = delay
        requested = uid.takeUnless { mode == AdvanceMode.MANUAL }
        review = false
        showReview = false
    }

    /** 用法：停止自动推进。无参数，无返回值，已经完成的待判定项目仍可集中处理。 */
    fun stop() {
        requested = null
        mode = AdvanceMode.MANUAL
    }

    /** 用法：用户提前结束或完成全部题时调用，无参数，无返回值。只展示尚未人工判定的题。 */
    fun openReview() {
        stop()
        review = pending.isNotEmpty()
        showReview = review
    }

    /**
     * 用法：只在最后一轮已检测到完整回话后传入 uid、实际播放快照 playback 和下一题 next。
     * 返回可自动前往的题号。逐题判定或没有下一题时返回 null，绝不直接生成测试结果。
     */
    fun answered(uid: String, playback: String, next: String?): String? {
        requested = null
        if (mode != AdvanceMode.LIST) return null
        pending[uid] = playback
        if (next == null) openReview() else requested = next
        return next
    }

    /**
     * 用法：记录已写入存储后传入 record、题单 order 和是否要求跳转的 advance。
     * 返回下一道应展示的 uid，空值表示留在原题。集中判定按清单原顺序跳过已保存项。
     */
    fun graded(record: JSONObject, order: List<String>, advance: Boolean): String? {
        val uid = record.getJSONObject("q").getString("uid")
        pending.remove(uid)
        if (review) {
            val next = order.firstOrNull { it in pending }
            if (next == null) {
                review = false
                showReview = false
            }
            return next
        }
        val next = order.getOrNull(order.indexOf(uid) + 1)
        if (mode != AdvanceMode.MANUAL && isQueue) {
            if (next == null) openReview() else requested = next
            return next
        }
        return next.takeIf { advance }
    }
}
