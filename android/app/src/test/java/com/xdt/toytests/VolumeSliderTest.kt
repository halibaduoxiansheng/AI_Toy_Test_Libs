package com.xdt.toytests

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** 音量计算及长按取消测试。只使用内存中的回调，不改变系统音量、设备偏好或实际播放状态。 */
class VolumeSliderTest {
    /** 用法：JUnit 无参调用。验证每档增减一个百分点，达到边界不再写入。无返回值。 */
    @Test
    fun allOnePercentStepsMatchTheDisplayedValue() {
        var level = 0f
        assertNull(volumeStep(level, -1))
        for (percent in 1..100) {
            level = requireNotNull(volumeStep(level, 1))
            assertEquals(percent, volumePercent(level))
            assertEquals(percent / 100f, level, 0f)
        }
        assertNull(volumeStep(level, 1))
        for (percent in 99 downTo 0) {
            level = requireNotNull(volumeStep(level, -1))
            assertEquals(percent / 100f, level, 0f)
        }
        assertNull(volumeStep(level, -1))
        assertEquals(.36f, requireNotNull(volumeStep(.3499f, 1)), 0f)
        assertEquals(.34f, requireNotNull(volumeStep(.3501f, -1)), 0f)
    }

    /** 用法：JUnit 无参调用。模拟持续按住直至最大、最小音量，验证无重复写入且每次长按只保存一次。无返回值。 */
    @Test
    fun holdingToTheBoundaryPersistsOnlyTheFinalValue() = runBlocking {
        for (direction in listOf(1, -1)) {
            var level = if (direction > 0) .98f else .02f
            val changes = mutableListOf<Int>()
            val saved = mutableListOf<Int>()
            repeatVolume({ level }, direction, { true }, { level = it; changes.add(volumePercent(it)) }, {
                saved.add(volumePercent(level))
            })
            assertEquals(if (direction > 0) listOf(99, 100) else listOf(1, 0), changes)
            assertEquals(listOf(changes.last()), saved)
        }
    }

    /** 用法：JUnit 无参调用。模拟长按中途松手或退出前台，验证末尾不会多走一步，无有效按压时不写偏好。无返回值。 */
    @Test
    fun releasingOrLeavingTheWindowCannotTriggerAnotherStep() = runBlocking {
        var active = true
        var level = .41f
        var saves = 0
        val actions = mutableListOf<Int>()
        repeatVolume({ level }, 1, { active }, {
            level = it
            actions.add(volumePercent(it))
            active = false
        }, { saves++ })
        repeatVolume({ level }, 1, { active }, { fail("Unexpected change") }, { saves++ })
        repeatVolume({ 0f }, -1, { true }, { fail("Unexpected change at zero") }, { saves++ })
        assertEquals(listOf(42), actions)
        assertEquals(1, saves)
    }

    /** 用法：JUnit 无参调用。取消等待下一次调节的协程，最后的有效值仍需保存一次。无返回值。 */
    @Test
    fun disposingDuringRepeatCancelsFutureTicksButKeepsTheLastChange() = runBlocking {
        var level = .5f
        var saves = 0
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            repeatVolume({ level }, -1, { true }, { level = it }, { saves++ })
        }
        job.cancelAndJoin()
        assertEquals(.49f, level, 0f)
        assertEquals(1, saves)
    }
}
