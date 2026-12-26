package com.xdt.toytests

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/** 本机 JVM 直接推进采样和单调时钟，验证每轮测量与打断条件，不开麦、不播放声音，也不需要等待真实时间。 */
class TurnTimingTest {
    private val policy = TimingPolicy(
        firstLimitMs = 900, replyLimitMs = 1_500, interruptUid = "another", interruptTurn = 1,
        delayMs = 1_000, count = 2, speaker = "boy", volume = .65f,
    )
    private val quiet = ShortArray(ReplyDetector.FRAME_SAMPLES)
    private val voice = ShortArray(ReplyDetector.FRAME_SAMPLES) { i ->
        if (i >= 240) 0 else (8_000 * sin(2 * PI * 200 * i / ReplyDetector.RATE)).toInt().toShort()
    }

    /** 用法：传入可选配置 options。返回已播满 2 秒、在时钟第 10 秒自然结束的计时器。 */
    private fun started(options: TimingPolicy = policy) = TurnTiming(options, "再问一句", Random(42)).apply {
        progress(600)
        progress(2_000)
        promptFinished(10_000)
    }

    /** 用法：JUnit 无参执行。无返回值，验证开麦延迟、起声校验、回答中途停顿和最后等待静音的统计口径。 */
    @Test
    fun sampleClockExcludesConfirmationAndTrailingSilence() {
        val detector = ReplyDetector()
        val timer = started()
        // 自然播放完毕后 100 毫秒开始采样，800 毫秒安静，180 毫秒后确认首响。
        repeat(40) { detector.accept(quiet) }
        repeat(9) { detector.accept(voice) }
        val first = detector.window(10_100)
        assertEquals(10_900L, first.first)
        assertTrue(first.active)
        timer.observe(first)
        assertEquals(900, timer.snapshot().getInt("firstMs"))
        assertFalse(timer.snapshot().has("replyMs"))
        assertEquals(180, timer.snapshot(true).getInt("replyMs"))

        repeat(10) { detector.accept(quiet) }
        repeat(31) { detector.accept(voice) }
        repeat(100) { detector.accept(quiet) }
        assertEquals("complete", detector.state)
        val end = detector.window(10_100)
        assertEquals(11_900L, end.last)
        assertFalse(end.active)
        timer.observe(end)
        timer.finish("complete")
        val result = timer.snapshot()
        assertEquals(2_000, result.getInt("promptMs"))
        assertEquals(1_000, result.getInt("replyMs"))
        assertEquals(3_900, result.getInt("totalMs"))
        assertFalse(result.getBoolean("timeout"))
        assertEquals(0, result.getInt("interruptions"))
        assertFalse(result.has("stopMs"))
    }

    /** 用法：JUnit 无参执行。无返回值，验证超限颜色的边界，未开启监听的单纯播放不伪造回应结果。 */
    @Test
    fun manualPlaybackDoesNotClaimAReplyOrTimeout() {
        val timer = TurnTiming(policy)
        timer.progress(2_000)
        timer.promptFinished(10_000)
        val result = timer.snapshot()
        assertEquals(2_000, result.getInt("promptMs"))
        for (key in listOf("timeout", "firstMs", "replyMs", "totalMs", "interruptCount")) {
            assertFalse(result.has(key))
        }
        assertFalse(overTimingLimit(null, 1))
        assertFalse(overTimingLimit(9_999, 0))
        assertFalse(overTimingLimit(900, 900))
        assertTrue(overTimingLimit(901, 900))
    }

    /** 用法：JUnit 无参执行。无返回值。即使界面尚未显示静音，只要当前帧已安静就不能发起打断。 */
    @Test
    fun alreadyFinishedShortReplyIsNeverInterrupted() {
        val timer = started()
        val detector = ReplyDetector()
        repeat(30) { detector.accept(quiet) }
        repeat(49) { detector.accept(voice) }
        timer.observe(detector.window(10_000))
        assertFalse(timer.due(11_580))
        detector.accept(quiet)
        assertEquals("speaking", detector.state)
        timer.observe(detector.window(10_000))
        assertFalse(timer.due(11_600))
        repeat(99) { detector.accept(quiet) }
        timer.observe(detector.window(10_000))
        timer.finish("complete")
        val result = timer.snapshot()
        assertEquals(980, result.getInt("replyMs"))
        assertEquals(0, result.getInt("interruptions"))
        assertFalse(timer.due(13_580))
    }

    /** 用法：JUnit 无参执行。无返回值，验证连续打断每次都需新的回话，计入间隔与插话但扣除暂停。 */
    @Test
    fun repeatedInterruptionsUseNewRepliesAndPreserveTheOriginalFirstResponse() {
        val timer = started()
        timer.observe(ReplyWindow(11_800, 10_800, 11_800, true))
        assertTrue(timer.due(11_800))
        assertFalse(timer.due(12_500))
        timer.interrupted(11_840)
        assertFalse(timer.due(11_850))
        timer.pause(true, 12_000)
        timer.pause(false, 12_500)
        timer.observe(ReplyWindow(14_500, 13_600, 14_500, true))
        assertFalse(timer.due(14_500))
        timer.observe(ReplyWindow(14_600, 13_600, 14_600, true))
        assertTrue(timer.due(14_600))
        timer.interrupted(14_680)
        timer.observe(ReplyWindow(17_800, 16_600, 17_800, true))
        assertFalse(timer.due(17_800))
        timer.observe(ReplyWindow(20_000, 16_600, 18_000, false))
        timer.finish("complete")
        val result = timer.snapshot()
        assertEquals(800, result.getInt("firstMs"))
        assertEquals(9_500, result.getInt("totalMs"))
        assertEquals(2, result.getInt("interruptCount"))
        assertEquals(2, result.getInt("interruptions"))
        assertEquals(1_000, result.getInt("interruptDelayMs"))
        assertEquals(1_080, result.getJSONArray("interruptActualMs").getInt(1))
        assertEquals("再问一句", result.getString("interruptText"))
        assertEquals("boy", result.getString("interruptSpeaker"))
        assertEquals(.65, result.getDouble("interruptVolume"), .001)
        assertFalse(result.has("replyMs"))
        assertFalse(result.has("stopMs"))
    }

    /** 用法：JUnit 无参执行。无返回值，验证随机延时在 200 毫秒与上限间且不会在每一帧重新抽取。 */
    @Test
    fun randomDelayIsDrawnOncePerReplyWithinBounds() {
        val timer = started(policy.copy(random = true))
        var threshold = 0
        for (elapsed in 0..1_000) {
            val now = 11_000L + elapsed
            timer.observe(ReplyWindow(now, 11_000L, now, true))
            if (timer.due(now)) {
                if (threshold == 0) threshold = elapsed
            } else assertEquals(0, threshold)
        }
        assertTrue(threshold in 200..1_000)
        assertTrue(timer.snapshot().getBoolean("interruptRandom"))
    }

    /** 用法：JUnit 无参执行。无返回值。回话超时、人工暂停或故障后，不把等待时间当作实测时长。 */
    @Test
    fun timeoutAndIncompleteCaptureNeverInventDurations() {
        for (event in listOf("timeout", "unavailable", "held", "noisy")) {
            val timer = started()
            timer.observe(ReplyWindow(15_000, null, null, false))
            assertEquals(5_000, timer.snapshot(true).getInt("firstMs"))
            timer.finish(event)
            val result = timer.snapshot()
            assertEquals(event == "timeout", result.optBoolean("timeout"))
            assertFalse(result.has("firstMs"))
            assertFalse(result.has("replyMs"))
            assertFalse(result.has("totalMs"))
        }
        val timer = started()
        timer.observe(ReplyWindow(12_000, 11_000, 12_000, true))
        timer.interrupted(12_020)
        timer.finish("timeout")
        assertTrue(timer.snapshot().getBoolean("timeout"))
        assertFalse(timer.snapshot().has("replyMs"))
        assertFalse(timer.snapshot().has("totalMs"))
    }
}
