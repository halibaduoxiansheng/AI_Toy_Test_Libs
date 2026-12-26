package com.xdt.toytests

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/** 在 JVM 逐帧模拟麦克风输入，不需要录音权限、Android 设备或玩具。 */
class ReplyDetectorTest {
    private val quiet = ShortArray(ReplyDetector.FRAME_SAMPLES)
    private val voice = tone(7_000)

    /**
     * 用法：传入模拟有声段的峰值 peak。返回一帧含基频和倍频的 16 位单声道采样。
     * 帧尾保留几毫秒衰减时间，使下一帧可以精确模拟完全安静的起点。
     */
    private fun tone(peak: Int) = ShortArray(ReplyDetector.FRAME_SAMPLES) { i ->
        val angle = 2 * PI * 200 * i / ReplyDetector.RATE
        if (i < 240) (peak * (.8 * sin(angle) + .2 * sin(2 * angle))).toInt().toShort() else 0
    }

    /** 用法：给检测器重复发送音频帧 frame，时长为 ms 毫秒。返回这段时间内实际产生的所有事件。 */
    private fun ReplyDetector.feed(frame: ShortArray, ms: Int): List<String> = buildList {
        require(ms % ReplyDetector.FRAME_MS == 0)
        repeat(ms / ReplyDetector.FRAME_MS) { accept(frame)?.let { add(it) } }
    }

    /** 用法：JUnit 无参执行。无返回值，确认手机扬声器尾音不会触发回话，无人应答的超时包含标定阶段。 */
    @Test
    fun speakerTailAndQuietRoomTimeOutAfterFifteenSeconds() {
        val detector = ReplyDetector()
        assertEquals("calibrating", detector.state)
        assertTrue(detector.feed(voice, 120).isEmpty())
        assertTrue(detector.feed(quiet, 220).isEmpty())
        assertEquals("waiting", detector.accept(quiet))
        assertTrue(detector.feed(quiet, 14_620).isEmpty())
        assertEquals("timeout", detector.accept(quiet))
        assertTrue(detector.feed(voice, 400).isEmpty())
    }

    /** 用法：JUnit 无参执行。无返回值，确认隔开的短响声、低电平底噪及直流偏置不会触发开始。 */
    @Test
    fun shortPulsesAndLowNoiseDoNotAccumulateIntoSpeech() {
        val detector = ReplyDetector()
        assertEquals(listOf("waiting"), detector.feed(quiet, 360))
        repeat(5) {
            assertTrue(detector.feed(voice, 160).isEmpty())
            assertTrue(detector.feed(quiet, 240).isEmpty())
        }
        assertTrue(detector.feed(tone(100), 500).isEmpty())
        assertTrue(detector.feed(ShortArray(quiet.size) { 8_000 }, 500).isEmpty())
        assertEquals("waiting", detector.state)
    }

    /** 用法：JUnit 无参执行。无返回值，确认持续增大的宽带随机噪声不等于具有周期性的回话。 */
    @Test
    fun broadbandNoiseAloneDoesNotStartAReply() {
        val detector = ReplyDetector()
        val random = Random(2026)
        detector.feed(quiet, 360)
        repeat(200) {
            val input = ShortArray(quiet.size) { random.nextInt(-4_000, 4_001).toShort() }
            assertNull(detector.accept(input))
        }
        assertEquals("waiting", detector.state)
        assertEquals(listOf("speaking"), detector.feed(tone(20_000), 300))
    }

    /** 用法：JUnit 无参执行。无返回值，验证非安静环境的相对门槛，回答结束后仍有原背景也能完成。 */
    @Test
    fun calibratesAgainstSteadySpeakerLeakage() {
        val detector = ReplyDetector()
        val background = tone(1_000)
        assertEquals(listOf("waiting"), detector.feed(background, 360))
        assertTrue(detector.feed(tone(1_500), 500).isEmpty())
        assertEquals(listOf("speaking"), detector.feed(voice, 400))
        assertEquals(listOf("silence"), detector.feed(background, 1_980))
        assertEquals("complete", detector.accept(background))
    }

    /** 用法：JUnit 无参执行。无返回值，验证短回答的最后两帧较轻时，仍能在第 180 毫秒确认起声。 */
    @Test
    fun shortReplyCanEndWithTwoQuieterFrames() {
        val detector = ReplyDetector()
        val background = tone(1_000)
        detector.feed(background, 360)
        assertTrue(detector.feed(voice, 140).isEmpty())
        assertNull(detector.accept(tone(2_100)))
        assertEquals("speaking", detector.accept(tone(2_100)))
        assertEquals(listOf("silence", "complete"), detector.feed(background, 2_000))
    }

    /** 用法：JUnit 无参执行。无返回值，检验高频噪声不触发起声，静音临界点的短促噪声也不重置等待。 */
    @Test
    fun briefUnvoicedClickDoesNotRestartTheQuietPeriod() {
        val detector = ReplyDetector()
        val whistle = ShortArray(quiet.size) { (5_000 * sin(2 * PI * 2_000 * it / ReplyDetector.RATE)).toInt().toShort() }
        detector.feed(quiet, 360)
        assertTrue(detector.feed(whistle, 300).isEmpty())
        detector.feed(quiet, 300)
        assertEquals(listOf("speaking"), detector.feed(voice, 200))
        assertEquals(listOf("silence"), detector.feed(quiet, 1_980))
        // 先等待突发声结束，再确认确实不是下一段发音。
        assertNull(detector.accept(whistle))
        assertEquals("complete", detector.accept(quiet))
    }

    /** 用法：JUnit 无参执行。无返回值，确认静音即将结束时出现持续非周期声音也会推迟换题。 */
    @Test
    fun sustainedUnvoicedSoundDefersCompletion() {
        val detector = ReplyDetector()
        val random = Random(37)
        detector.feed(quiet, 360)
        detector.feed(voice, 200)
        detector.feed(quiet, 1_980)
        repeat(5) { assertNull(detector.accept(ShortArray(quiet.size) { random.nextInt(-7_000, 7_001).toShort() })) }
        assertEquals("speaking", detector.accept(ShortArray(quiet.size) { random.nextInt(-7_000, 7_001).toShort() }))
        assertEquals(listOf("silence"), detector.feed(quiet, 1_900))
        assertEquals(listOf("complete"), detector.feed(quiet, 140))
    }

    /** 用法：JUnit 无参执行。无返回值，验证 180 毫秒起声判定、短停顿防闪和恢复说话后的重新计时。 */
    @Test
    fun requiresContinuousQuietAfterLastSpeech() {
        val detector = ReplyDetector()
        detector.feed(quiet, 360)
        assertTrue(detector.feed(voice, 160).isEmpty())
        assertEquals("speaking", detector.accept(voice))
        assertTrue(detector.feed(quiet, 100).isEmpty())
        assertEquals("silence", detector.accept(quiet))
        assertTrue(detector.feed(quiet, 1_860).isEmpty())
        assertEquals("speaking", detector.accept(voice))
        assertEquals(listOf("silence"), detector.feed(quiet, 1_980))
        assertEquals("complete", detector.accept(quiet))
        assertTrue(detector.feed(voice, 200).isEmpty())
    }

    /** 用法：JUnit 无参执行。无返回值，验证可配置等待长度按整帧向上取整，不会提前宣布完成。 */
    @Test
    fun customQuietTimeRoundsUpToFullFrames() {
        val detector = ReplyDetector(1_001)
        detector.feed(quiet, 360)
        detector.feed(voice, 400)
        assertEquals(listOf("silence"), detector.feed(quiet, 1_000))
        assertEquals("complete", detector.accept(quiet))
    }

    /** 用法：JUnit 无参执行。无返回值，验证持续回话 90 秒仍不安静时退出检测，且不再误报完成。 */
    @Test
    fun givesUpWhenReplyNeverGoesQuiet() {
        val detector = ReplyDetector()
        detector.feed(quiet, 360)
        assertEquals(listOf("speaking"), detector.feed(voice, 180))
        assertTrue(detector.feed(voice, 89_980).isEmpty())
        assertEquals("noisy", detector.accept(voice))
        assertTrue(detector.feed(quiet, 2_500).isEmpty())
    }
}
