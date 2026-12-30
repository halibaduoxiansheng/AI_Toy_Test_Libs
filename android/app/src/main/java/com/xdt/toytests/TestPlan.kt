package com.xdt.toytests

import androidx.compose.runtime.*
import org.json.JSONObject

/** 一次清单的执行方式。手动、逐题判定、整单播后集中判定均由用户明确选择。 */
internal enum class AdvanceMode { MANUAL, QUESTION, LIST }

/**
 * 用法：为本次题单创建计划，mode 为执行方式，quietMs 为回话结束后需保持的安静毫秒数，isQueue 标记多选清单。
 * suite 是可选方案快照，id 区分多次测试，timing 是本次计时设置。持久化时不保存播放请求和音频。
 */
internal class TestPlan(
    mode: AdvanceMode = AdvanceMode.MANUAL,
    quietMs: Int = 2000,
    val isQueue: Boolean = false,
    val suite: TestSuite? = null,
    val id: String = java.util.UUID.randomUUID().toString(),
    timing: TimingPolicy = suite?.timing ?: TimingPolicy(),
    val task: TaskSettings = TaskSettings(),
    val clock: TaskClock = TaskClock(),
    val replay: List<ReplayItem> = emptyList(),
) {
    var timing by mutableStateOf(timing)
    val drafts = mutableStateMapOf<String, StepDraft>()
    var graded: Set<Int> = emptySet()
    var environment: JSONObject = JSONObject()
    var signature = ""
    var started = false
    var preferredMode = mode
        private set
    var mode by mutableStateOf(mode)
        private set
    var quietMs by mutableIntStateOf(quietMs)
        private set
    var requested by mutableStateOf<String?>(null)
    val pending = mutableStateMapOf<String, String>()
    var review by mutableStateOf(false)
        private set
    var showReview by mutableStateOf(false)

    /** 用法：传入执行顺序 order，返回保存断点所需的原题号。保留复测记录和题目的一一对应关系。 */
    fun sourceIds(order: List<String>): List<String> = suite?.ids ?: if (replay.isNotEmpty()) replay.map { it.uid } else order

    /** 用法：传入执行位置 slot 以及当前轮次 turn（零基），返回该轮原始复测参数，普通任务或降级复测返回空。 */
    fun replayTurn(slot: String, turn: Int): ReplayTurn? =
        replay.getOrNull(sourceIndex(slot, -1))?.turns?.getOrNull(turn)

    /** 用法：从当前题开始自动测试。uid 是首题，next 是执行方式，delay 是静音时长。无返回值。 */
    fun start(uid: String, next: AdvanceMode = mode, delay: Int = quietMs) {
        started = true
        preferredMode = next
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
        drafts[uid] = (drafts[uid] ?: StepDraft()).copy(answered = true, pending = mode == AdvanceMode.LIST)
        if (mode != AdvanceMode.LIST) return null
        pending[uid] = playback
        if (next == null) openReview() else requested = next
        return next
    }

    /**
     * 用法：传入已人工判定的 record、题单 order、是否跳转 advance 和独立执行位置 uid。在事务成功后应用。
     * 返回下一道应展示的 uid，空值表示留在原题。集中判定按清单原顺序跳过已保存项。
     */
    fun graded(record: JSONObject, order: List<String>, advance: Boolean,
               uid: String = record.getJSONObject("q").getString("uid")): String? {
        val index = order.indexOf(uid)
        graded = graded + index
        drafts.remove(uid)
        pending.remove(uid)
        if (review) {
            val next = order.firstOrNull { it in pending }
            if (next == null) {
                review = false
                showReview = false
            }
            return next
        }
        val next = if (isQueue) nextAvailable(order, index) else order.getOrNull(index + 1)
        if (mode != AdvanceMode.MANUAL && isQueue) {
            if (next == null) openReview() else requested = next
            return next
        }
        return next.takeIf { advance }
    }

    /** 用法：传入完整顺序 order 和当前序号 index，返回下一项未判定且不在集中复核列表的任务。 */
    fun nextAvailable(order: List<String>, index: Int): String? =
        (index + 1 until order.size).firstOrNull { it !in graded && order[it] !in pending }?.let(order::get)

    /** 用法：传入题单 order、目标位置 slot、固定的原题号 ids，返回不含活动播放请求的断点头。 */
    fun checkpoint(order: List<String>, slot: String, ids: List<String>): Checkpoint =
        Checkpoint(id, System.currentTimeMillis(), suite, ids, signature, order.indexOf(slot),
            drafts[slot]?.turn ?: 0, isQueue, preferredMode, quietMs, timing, review, graded, environment, task, clock.elapsed())

    /** 用法：人工判定写盘前调用，无参数。返回独立计划，防止保存失败时误清草稿或提前开麦。 */
    fun forCommit(): TestPlan = TestPlan(mode, quietMs, isQueue, suite, id, timing, task, clock, replay).also {
        it.drafts.putAll(drafts)
        it.pending.putAll(pending)
        it.review = review
        it.graded = graded
        it.environment = environment
        it.signature = signature
        it.started = started
        it.preferredMode = preferredMode
    }

    companion object {
        /** 用法：确认恢复后传入断点 head 和草稿 steps，返回静止计划。不会自行触发朗读或监听。 */
        fun restore(head: Checkpoint, steps: Map<String, StepDraft>, replay: List<ReplayItem> = emptyList()): TestPlan =
            TestPlan(head.mode, head.quietMs, head.queue, head.suite, head.id, head.timing,
                head.task, TaskClock(head.elapsedMs), replay).also { plan ->
                // 恢复自动配置供下次确认，但保存当前草稿不应顺带自动播放下一题。
                plan.stop()
                plan.environment = head.environment
                plan.signature = head.signature
                plan.started = true
                plan.graded = head.graded
                plan.drafts.putAll(steps)
                for ((slot, draft) in steps) {
                    if (draft.pending) draft.playback?.let { plan.pending[slot] = it }
                }
                if (head.review) plan.openReview()
            }
    }
}
