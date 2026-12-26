package com.xdt.toytests

import org.json.JSONArray
import org.json.JSONObject
import kotlin.random.Random

/** 用法：传入实际毫秒数 value 和上限 limit。返回是否超标，关闭阈值或缺少测量时始终返回假。 */
internal fun overTimingLimit(value: Long?, limit: Int): Boolean = value != null && limit > 0 && value > limit

/**
 * 单轮计时，所有绝对时刻均来自同一开机单调时钟，持久化时只保留相对时长。
 * policy 为本轮策略，cueText 为实际选定的打断话术，手动播放或关闭打断时传空。random 可在测试中固定种子。
 */
internal class TurnTiming(
    private val policy: TimingPolicy,
    private val cueText: String? = null,
    private val random: Random = Random.Default,
) {
    private val enabled = policy.interruptUid.isNotBlank() && !cueText.isNullOrBlank() && policy.count > 0
    private var playedMs = 0L
    private var promptEnd: Long? = null
    private var firstMs: Long? = null
    private var replyMs: Long? = null
    private var totalMs: Long? = null
    private var timeout = false
    private var continuous = true
    private var completed = false
    private var pauseAt: Long? = null
    private var pausedMs = 0L
    private var latest: ReplyWindow? = null
    private val actualDelays = mutableListOf<Long>()
    private var plannedDelay = drawDelay()
    val remaining get() = enabled && actualDelays.size < policy.count

    /** 用法：无参调用。返回下次打断的延时毫秒数，每次打断只抽取一次，停顿和刷新不会重新随机。 */
    private fun drawDelay(): Int = if (enabled && policy.random) {
        random.nextLong(200, maxOf(200L, policy.delayMs.toLong()) + 1).toInt()
    } else policy.delayMs.coerceAtLeast(0)

    /** 用法：传入题目实际播出的 elapsed 毫秒数。无返回值。进度来自播放头，排除合成、排队和暂停时长。 */
    fun progress(elapsed: Long) {
        if (promptEnd == null) playedMs = maxOf(playedMs, elapsed)
    }

    /** 用法：仅在题目自然播完时传入开机时刻 at。无返回值。打断话术的播完事件不重设首响基准。 */
    fun promptFinished(at: Long) {
        if (playedMs > 0 && promptEnd == null) promptEnd = at
    }

    /** 用法：传入监听获得的时间窗 window，无返回值。首响只取原问题的首次开口，后续说话不覆盖。 */
    fun observe(window: ReplyWindow) {
        if (completed) return
        latest = window
        val end = promptEnd ?: return
        val start = window.first ?: return
        if (continuous && firstMs == null && actualDelays.isEmpty() && start >= end) firstMs = start - end
    }

    /**
     * 用法：传入当前开机时刻 now。返回是否应立即尝试已就绪的打断话术。
     * 超过延时后仍须确认最近一帧有声。安静、已结束或主线程积压的过期采样不会触发打断。
     */
    fun due(now: Long): Boolean {
        val frame = latest ?: return false
        val first = frame.first ?: return false
        return !completed && remaining && frame.active && now - frame.time in -40L..160L &&
            frame.time - first >= plannedDelay
    }

    /**
     * 用法：首批打断语音确实播出后传入估计起播时刻 at。无返回值。
     * 一次只消费当前回答，下一次必须有全新的回话窗口；打断后不能再推断原回答的完整时长或停说时间。
     */
    fun interrupted(at: Long) {
        val first = latest?.first ?: return
        if (!remaining || completed) return
        actualDelays.add((at - first).coerceAtLeast(0))
        latest = null
        replyMs = null
        if (remaining) plannedDelay = drawDelay()
    }

    /** 用法：打断话术暂停或恢复时传入暂停状态 paused 和时刻 at。无返回值，避免把人工暂停计入整轮。 */
    fun pause(paused: Boolean, at: Long) {
        if (paused) {
            if (pauseAt == null) pauseAt = at
        } else {
            val start = pauseAt ?: return
            pausedMs += (at - start).coerceAtLeast(0)
            pauseAt = null
        }
    }

    /**
     * 用法：传入监听终止事件 event。无返回值。未完整采集、暂停后重新听取时，不猜测缺失时段。
     * 总时长从题目实际开始到最后回答结束，包含打断话术和中间停顿，不含最后等待安静的时间。
     */
    fun finish(event: String) {
        if (completed) return
        if (event == "timeout") timeout = true
        if (event != "complete") {
            continuous = false
            latest = null
            return
        }
        completed = true
        val frame = latest ?: return
        val end = promptEnd ?: return
        val start = frame.first ?: return
        val last = frame.last ?: return
        if (!continuous || start < end || last < start || pauseAt != null) return
        if (actualDelays.isEmpty()) replyMs = last - start
        totalMs = (playedMs + last - end - pausedMs).takeIf { it >= playedMs }
    }

    /**
     * 用法：界面刷新传 live 为真，保存快照使用默认值。返回可放入 playback.timing 的独立对象。
     * 进行中的数字只显示，不作为实测结果导出。缺少的测量不补零，阈值仅作显示提示，不参与人工评分。
     */
    fun snapshot(live: Boolean = false): JSONObject = JSONObject().apply {
        val frame = latest
        val end = promptEnd
        val current = live && !completed && continuous
        if (playedMs > 0) put("promptMs", playedMs)
        firstMs?.let { put("firstMs", it) }
        replyMs?.let { put("replyMs", it) }
        totalMs?.let { put("totalMs", it) }
        if (current && frame != null && end != null) {
            val first = frame.first
            val last = frame.last
            if (firstMs == null && first == null && actualDelays.isEmpty()) {
                put("firstMs", (frame.time - end).coerceAtLeast(0))
            }
            if (actualDelays.isEmpty() && first != null && last != null) put("replyMs", last - first)
            put("totalMs", playedMs + ((last ?: frame.time) - end - pausedMs).coerceAtLeast(0))
        }
        put("firstLimitMs", policy.firstLimitMs)
        put("replyLimitMs", policy.replyLimitMs)
        if (timeout || firstMs != null) put("timeout", timeout)
        put("interruptions", actualDelays.size)
        if (enabled) {
            put("interruptUid", policy.interruptUid)
            put("interruptTurn", policy.interruptTurn + 1)
            put("interruptCount", policy.count)
            put("interruptDelayMs", policy.delayMs)
            put("interruptRandom", policy.random)
            put("interruptText", cueText)
            put("interruptSpeaker", policy.speaker)
            put("interruptVolume", policy.volume.toString().toDouble())
            if (actualDelays.isNotEmpty()) put("interruptActualMs", JSONArray(actualDelays))
        }
    }
}
