package com.xdt.toytests

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/** 在本机 JVM 验证数字混音、背景循环和同步控制，不依赖 Android 音频设备或某一道题。 */
class PcmMixerTest {
    /** 用法：JUnit 无参执行，验证人声活动帧排除静默，负满幅不会因取绝对值而溢出。无返回值。 */
    @Test
    fun activeVoiceExcludesPausesButBackgroundKeepsThem() {
        val samples = ShortArray(MIX_RATE / 25)
        samples.fill(Short.MIN_VALUE, 0, samples.size / 2)
        val active = measurePcm(samples, true)
        val bed = measurePcm(samples, false)
        assertEquals(32768.0, active.rms, .001)
        assertEquals(32768.0, active.peak, .001)
        assertEquals(32768 / sqrt(2.0), bed.rms, .001)
        assertEquals(0.0, measurePcm(ShortArray(100), true).rms, .001)
    }

    /** 用法：JUnit 无参执行，逐档核对合成后的电平比，验证背景音量滑杆不会抵消固定信噪比。无返回值。 */
    @Test
    fun allSnrPresetsSurvivePeakProtection() {
        // 两路交错放置，混合后可直接从奇偶采样分别量出两路输出有效值。
        val voice = PcmClip(ShortArray(960) { if (it % 2 == 0) 30_000 else 0 }, true)
        val bed = PcmClip(ShortArray(960) { if (it % 2 == 0) 0 else -20_000 }, false)
        val output = ShortArray(960)
        for (target in listOf(20, 10, 5, 0, -5)) {
            val mixer = PcmMixer()
            mixer.levels(1f, 0f, target)
            mixer.background(bed)
            mixer.start(voice, 42, 1f)
            val block = mixer.render(output)
            assertEquals(MixBlock(960, 42), block)
            val ratio = 20 * log10(abs(output[0].toDouble() / output[1]))
            assertEquals(target.toDouble(), ratio, .01)
            val gains = mixGains(voice.level, bed.level, 1f, 1f, target)
            assertTrue(gains.speech * 30_000 + gains.noise * 20_000 <= 32767 * .981)
        }
    }

    /** 用法：JUnit 无参执行，检验手动音量分别生效，静音及叠加过载时无除零或采样反转。无返回值。 */
    @Test
    fun manualGainsAndCoincidentPeaks() {
        val mixer = PcmMixer()
        val output = ShortArray(2)
        val voice = PcmClip(shortArrayOf(8000, -8000), true)
        val noise = PcmClip(shortArrayOf(4000, 4000), false)
        mixer.background(noise)
        mixer.start(voice, 1, .5f)
        mixer.levels(.5f, .25f, null)
        mixer.render(output)
        assertTrue(output.contentEquals(shortArrayOf(3000, -1000)))
        mixer.levels(1f, 1f, null)
        mixer.background(PcmClip(shortArrayOf(32767, -32768), false))
        mixer.start(PcmClip(shortArrayOf(32767, -32768), true), 2, 1f)
        mixer.render(output)
        assertTrue(output[0] in 32000..32113 && output[1] in -32113..-32000)
        val gains = mixGains(voice.level, PcmLevel(0.0, 0.0), 1f, 1f, -5)
        assertEquals(0.0, gains.noise, 0.0)
    }

    /** 用法：JUnit 无参执行，验证暂停保持人声位置、背景继续回卷、停止与自然结束互不混淆。无返回值。 */
    @Test
    fun pauseStopAndEndAreIndependentFromTheLoop() {
        val mixer = PcmMixer()
        val voice = PcmClip(shortArrayOf(10, 20, 30), true)
        val buffer = ShortArray(2)
        mixer.levels(1f, 1f, null)
        mixer.background(PcmClip(shortArrayOf(1, 2, 3), false))
        mixer.start(voice, 7, 1f)
        assertEquals(MixBlock(2, 0), mixer.render(buffer))
        assertTrue(buffer.contentEquals(shortArrayOf(11, 22)))
        mixer.pause(true)
        assertEquals(MixBlock(2, 0), mixer.render(buffer))
        assertTrue(buffer.contentEquals(shortArrayOf(3, 1)))
        mixer.pause(false)
        assertEquals(MixBlock(2, 7), mixer.render(buffer))
        assertTrue(buffer.contentEquals(shortArrayOf(32, 3)))
        mixer.start(voice, 8, 1f)
        mixer.stop()
        assertTrue(mixer.audible())
        assertEquals(MixBlock(2, 0), mixer.render(buffer))
        assertTrue(buffer.contentEquals(shortArrayOf(1, 2)))
        mixer.background(null)
        assertFalse(mixer.audible())
        assertEquals(MixBlock(0, 0), mixer.render(buffer))
    }

    /** 用法：JUnit 无参执行，检查单独朗读时没有旧缓冲尾巴，重播替换旧序号。无返回值。 */
    @Test
    fun speechOnlyEndsAtItsLastSample() {
        val mixer = PcmMixer()
        val out = ShortArray(4)
        mixer.start(PcmClip(shortArrayOf(1, 2), true), 1, 1f)
        mixer.start(PcmClip(shortArrayOf(4, 5, 6), true), 2, 1f)
        mixer.pause(true)
        assertFalse(mixer.audible())
        assertEquals(MixBlock(0, 0), mixer.render(out))
        mixer.pause(false)
        assertEquals(MixBlock(3, 2), mixer.render(out))
        assertTrue(out.copyOf(3).contentEquals(shortArrayOf(4, 5, 6)))
        assertFalse(mixer.audible())
        assertEquals(MixBlock(0, 0), mixer.render(out))
    }

    /** 用法：JUnit 无参执行，以单调斜坡检查拼接首尾的连续性及极短输入边界。无返回值。 */
    @Test
    fun overlapJoinsBothBoundaries() {
        val samples = ShortArray(MIX_RATE) { it.toShort() }
        val count = overlapLoop(samples)
        assertEquals(MIX_RATE - MIX_RATE / 25, count)
        assertEquals(1, samples[0] - samples[count - 1])
        val n = MIX_RATE - count
        assertEquals(1, samples[n] - samples[n - 1])
        assertEquals(2, overlapLoop(shortArrayOf(1, -1)))
    }

    /** 用法：JUnit 无参执行，检查所有角色和速度边界，确认调速不直接改变角色音高。无返回值。 */
    @Test
    fun profilesKeepPitchWhenRateChanges() {
        for (role in listOf("female", "male", "boy", "girl", "senior", "soft", "fast")) {
            val slow = voiceProfile(role, .75f)
            val fast = voiceProfile(role, 1.5f)
            assertEquals(slow.pitch, fast.pitch, .0001f)
            assertEquals(slow.speed * 2f, fast.speed, .0001f)
        }
        assertTrue(voiceProfile("senior", 1f).pitch < 1f)
        assertTrue(voiceProfile("soft", 1f).level < 1f)
        assertTrue(voiceProfile("fast", 1f).speed > 1f)
        assertTrue(voiceProfile("girl", 1f).pitch > 1f)
        assertTrue(voiceProfile("boy", 1f).pitch > 1f)
    }

    /** 用法：JUnit 无参执行。无返回值，验证滑杆更新在 10 ms 内逐样本渐变，且不会重置人声和场景。 */
    @Test
    fun changingLevelsUsesShortContinuousRamps() {
        val mixer = PcmMixer()
        mixer.levels(1f, 0f, null)
        mixer.background(PcmClip(ShortArray(2000) { -6000 }, false))
        mixer.start(PcmClip(ShortArray(2000) { 12000 }, true), 5, 1f)
        val window = ShortArray(MIX_RATE / 100)
        mixer.render(window)
        assertEquals(12000, window.last().toInt())
        mixer.levels(0f, 1f, null)
        mixer.render(window)
        assertEquals(11925, window.first().toInt())
        assertEquals(-6000, window.last().toInt())
        for (i in 1..window.lastIndex) assertEquals(75, window[i - 1] - window[i])
        val position = mixer.position()
        assertEquals(5L, position.token)
        assertEquals(window.size * 2, position.speechFrames)
        assertEquals(window.size * 2, position.noiseFrames)
        assertEquals(0.0, position.speechGain, .0001)
        assertEquals(1.0, position.noiseGain, .0001)
    }

    /** 用法：JUnit 无参执行。无返回值，验证连续滑动改变目标时沿用当前增益，不产生幅度突跳。 */
    @Test
    fun rapidChangesRampFromActualCurrentGain() {
        val mixer = PcmMixer()
        mixer.start(PcmClip(ShortArray(2000) { 12000 }, true), 7, 1f)
        val window = ShortArray(MIX_RATE / 200)
        mixer.render(window)
        mixer.levels(0f, 0f, null)
        mixer.render(window)
        assertEquals(6000, window.last().toInt())
        mixer.levels(1f, 0f, null)
        mixer.render(window)
        assertEquals(6025, window.first().toInt())
        mixer.levels(1f, 0f, null)
        mixer.render(window)
        assertEquals(12000, window.last().toInt())
    }
}
