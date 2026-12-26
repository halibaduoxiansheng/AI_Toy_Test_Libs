package com.xdt.toytests

import kotlin.math.log10
import kotlin.math.max

/** 单帧计时快照。时间均为开机后经过的毫秒数，无回话时首尾时间为空，active 代表本帧仍有声。 */
internal data class ReplyWindow(val time: Long, val first: Long?, val last: Long?, val active: Boolean)

/**
 * 一轮回话的本地检测器。用法：每轮新建一个实例，按时间顺序交给 accept 完整的 20 毫秒单声道帧。
 * quietMs 是认定回话结束所需的连续安静毫秒数。仅检测声音活动，无法识别具体词句或区分玩具与旁人。
 * 输入和计时都以实际采样为准，便于在 JVM 上用相同的帧序列重放边界情况。
 */
internal class ReplyDetector(private val quietMs: Int = 2_000) {
    companion object {
        const val RATE = 16_000
        const val FRAME_MS = 20
        const val FRAME_SAMPLES = RATE * FRAME_MS / 1_000
        private const val TAIL_MS = 120
        private const val CALIBRATION_FRAMES = 240 / FRAME_MS
        private const val WAIT_MS = 15_000
        private const val REPLY_LIMIT_MS = 90_000
        private const val WINDOW = 240 / FRAME_MS
    }

    init {
        require(quietMs in 1..REPLY_LIMIT_MS)
    }

    var state = "calibrating"
        private set
    private var elapsed = 0
    private var replyStart = 0
    private var onset = 0
    private var quiet = 0
    private var pending = 0
    private var floorDb = -64.0
    private val calibration = DoubleArray(CALIBRATION_FRAMES)
    private val band = DoubleArray(FRAME_SAMPLES / 2)
    private var previous = 0.0
    private var filtered = 0.0
    private var activity = 0
    private var periodic = 0
    private var peaks = 0

    /**
     * 用法：传入第一帧起点 origin，与手机播放结束时间使用同一单调时钟。
     * 返回有声区间，不计起声确认延迟、末尾安静和候选噪声。停顿间隙仍计入整段回答的时长。
     */
    fun window(origin: Long): ReplyWindow {
        val now = origin + elapsed
        if (replyStart == 0) return ReplyWindow(now, null, null, false)
        return ReplyWindow(now, origin + onset, now - quiet - pending * FRAME_MS,
            state == "speaking" && quiet == 0 && pending == 0)
    }

    /**
     * 用法：传入一帧 16 位 samples。返回新事件，状态未改变或本轮已经结束时返回 null。
     * 开始播题之前以及播题过程中不调用，避免把手机自己朗读的内容识别为回话。
     */
    fun accept(samples: ShortArray): String? {
        require(samples.size == FRAME_SAMPLES)
        if (state != "calibrating" && state != "waiting" && state != "speaking" && state != "silence") return null
        elapsed += FRAME_MS
        val level = levelDb(samples)
        if (elapsed <= TAIL_MS) return null
        if (state == "calibrating") {
            val count = (elapsed - TAIL_MS) / FRAME_MS
            calibration[count - 1] = level
            if (count != CALIBRATION_FRAMES) return null
            // 取偏低分位数，允许标定期间出现一两次碰触或玩具提前开口。
            calibration.sort()
            floorDb = calibration[CALIBRATION_FRAMES / 4].coerceAtLeast(-64.0)
            return change("waiting")
        }
        if (state == "waiting") {
            if (heardReply(level)) {
                replyStart = elapsed
                // 最近窗口内最早的有声帧即首响估计，避免把确认所需的 180～240 毫秒也算作等待。
                onset = elapsed - (Int.SIZE_BITS - activity.countLeadingZeroBits()) * FRAME_MS
                return change("speaking")
            }
            return if (elapsed >= WAIT_MS) change("timeout") else null
        }

        // 开口后降低门槛，保护弱尾音、气音和无声辅音。此时冻结底噪，避免长回答逐渐被当成环境声。
        trackQuiet(level)
        return when {
            quiet >= quietMs -> change("complete")
            elapsed - replyStart >= REPLY_LIMIT_MS -> change("noisy")
            quiet == 0 && state == "silence" -> change("speaking")
            // 不在每个音节间隙闪动界面，实际静音计时仍从第一帧开始。
            quiet >= 120 && state == "speaking" -> change("silence")
            else -> null
        }
    }

    /** 用法：传入目标状态 next。返回相同的事件名称，调用方据此更新界面或结束本轮。 */
    private fun change(next: String): String {
        state = next
        return next
    }

    /**
     * 用法：回话已开始时传入帧电平 level，单位 dBFS。无返回值，原地更新安静时长。
     * 安静超过 120 毫秒后，单个非周期脉冲先暂存，避免环境噪声反复重置计时。
     * 出现明显的有声段或持续响声立即重新计时。候选尚未确认时暂停倒计时，避免在开口瞬间换题。
     */
    private fun trackQuiet(level: Double) {
        val paused = quiet >= 120
        val threshold = max(-55.0, floorDb + if (paused) 7.5 else 4.0)
        if (level < threshold) {
            // 候选很快消失，按环境声处理，补回暂存帧对应的时间。
            quiet += (pending + 1) * FRAME_MS
            pending = 0
            return
        }
        pending++
        val clear = level >= max(-50.0, floorDb + 12.0)
        if (!paused || pending >= 6 || ((clear || pending >= 3) && hasPitch())) {
            quiet = 0
            pending = 0
        }
    }

    /**
     * 用法：传入刚测得的帧电平 level，单位为相对数字满幅的分贝。返回是否达到持续回话的条件。
     * 最近 12 帧至少 9 帧有声，其中至少 7 帧明显高于底噪、3 帧具有周期性，允许短回答起止处较轻。
     */
    private fun heardReply(level: Double): Boolean {
        val loud = level >= max(-50.0, floorDb + 5.0)
        val strong = level >= max(-50.0, floorDb + 8.0)
        val voiced = strong && hasPitch()
        val mask = (1 shl WINDOW) - 1
        activity = ((activity shl 1) and mask) or (if (loud) 1 else 0)
        peaks = ((peaks shl 1) and mask) or (if (strong) 1 else 0)
        periodic = ((periodic shl 1) and mask) or (if (voiced) 1 else 0)
        // 环境变安静时较快跟随，持续风噪变大时缓慢校正，避免把刚开口的人声并入底噪。
        if (!strong || (!voiced && periodic == 0)) {
            val rate = if (level < floorDb) .12 else .025
            floorDb += (level.coerceIn(-64.0, floorDb + 8.0) - floorDb) * rate
        }
        return activity.countOneBits() >= 9 && peaks.countOneBits() >= 7 && periodic.countOneBits() >= 3
    }

    /**
     * 用法：传入单声道 samples，返回抑制直流和低频振动后的均方根电平，单位 dBFS。
     * 两两取平均后以 8 kHz 处理，保留本帧滤波结果供周期判定使用，不累积原始音频。
     */
    private fun levelDb(samples: ShortArray): Double {
        var energy = 0.0
        for (i in band.indices) {
            val value = (samples[i * 2] + samples[i * 2 + 1]) * .5
            // 一阶高通，截止频率约 150 Hz；跨帧保存滤波状态，避免每一帧开头出现假脉冲。
            filtered = .894 * (filtered + value - previous)
            previous = value
            band[i] = filtered
            energy += filtered * filtered
        }
        return 10 * log10(max(1.0, energy / band.size) / (32768.0 * 32768.0))
    }

    /**
     * 用法：测量电平后调用，无参数。返回当前帧在约 90 至 500 Hz 基频范围内是否有明显周期性。
     * 先排除过零次数极少的低频振动和过多的高频噪声，再按 0.70 的归一化自相关门槛判断。
     * 仅在起声或停顿后的候选帧计算。它是辅助筛选，不具备说话人识别能力。
     */
    private fun hasPitch(): Boolean {
        var changes = 0
        for (i in 1..band.lastIndex) {
            if (band[i] * band[i - 1] < 0) changes++
        }
        if (changes !in 4..48) return false
        for (lag in 16..88) {
            var dot = 0.0
            var a = 0.0
            var b = 0.0
            for (i in lag until band.size) {
                val x = band[i]
                val y = band[i - lag]
                dot += x * y
                a += x * x
                b += y * y
            }
            if (dot > 0 && dot * dot >= .70 * .70 * a * b) return true
        }
        return false
    }
}
