package com.xdt.toytests

import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/** 使用真实 APK 音频、系统解码器和 AudioTrack 验证播放。只测试本应用的低增益输出，不调系统音量。 */
@RunWith(AndroidJUnit4::class)
class VoiceEngineTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val events = CopyOnWriteArrayList<String>()
    private val errors = CopyOnWriteArrayList<String>()
    private val position = AtomicLong()
    private val duration = AtomicLong()
    private lateinit var engine: VoiceEngine

    /** 用法：将界面操作 block 提交主线程并等待执行完毕。无返回值，测试等待始终留在测试线程。 */
    private fun main(block: () -> Unit) = instrumentation.runOnMainSync { block() }

    /**
     * 用法：等待 condition 成立，step 是失败时的英文步骤名，timeout 为最长等待毫秒数。
     * 无返回值，遇到引擎报错立即失败，防止把静音或无声超时误认为播完。
     */
    private fun await(step: String, timeout: Long = 12_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeout
        while (true) {
            assertTrue("Unexpected audio errors during $step: $errors", errors.isEmpty())
            if (condition()) return
            assertTrue("Timed out during $step: $events", SystemClock.elapsedRealtime() < deadline)
            SystemClock.sleep(20)
        }
    }

    /** 用法：从 APK 的 index.json 展开所有内置话术。无参数，返回逐轮对象，不绑定题号和具体录音文件名。 */
    private fun bundledTurns(): List<JSONObject> {
        val json = instrumentation.targetContext.assets.open("voice/index.json").bufferedReader().use { it.readText() }
        val index = JSONObject(json)
        return index.keys().asSequence().flatMap { key -> index.getJSONArray(key).objects().asSequence() }.toList()
    }

    /**
     * 用法：传入索引中的 turn、语种地区 locale、性别 suffix、角色 role 和倍速 speed。
     * 无返回值，直接取实际 APK 内的语音路径，不依赖手机系统中是否安装语音包。
     */
    private fun play(turn: JSONObject, locale: String, suffix: String, role: String, speed: Float) {
        val asset = "voice/" + turn.getJSONObject("clips").getString("$locale-$suffix") + ".mp3"
        main { engine.play(asset, turn.getString("source"), locale, role, speed) }
        await("start $locale") { position.get() > 0 && duration.get() > 0 }
    }

    /**
     * 用法：由 AndroidJUnitRunner 执行，无参数、无返回值。用两段真实 APK 语音模拟一次完整的主问、插话和再插话。
     * 此处主动发起打断，专门验证预解码、播放头、背景持续、焦点衔接与停止释放，不采集麦克风。
     */
    @Test
    fun preparedInterruptionPlaysOnlyWhenRequestedAndSurvivesTheFirstReply() {
        val turn = bundledTurns().minBy { it.getString("zh").length }
        val line = SpeechLine(turn.getString("zh"), "zh-CN",
            "voice/" + turn.getJSONObject("clips").getString("zh-CN-m") + ".mp3", 1)
        val completions = AtomicLong()
        ActivityScenario.launch(MainActivity::class.java).use {
            main {
                engine = VoiceEngine(instrumentation.targetContext, { events.add(it) }, { errors.add(it) })
                engine.onProgress = { value, total -> position.set(value); duration.set(total) }
                engine.onCompleted = { completions.incrementAndGet() }
                engine.levels(.03f, .01f, null)
                engine.background("noise/city.mp3", null)
                engine.prepareCue(line, "male", 1.3f) { errors.add(it) }
            }
            try {
                play(turn, "zh-CN", "f", "female", 1.4f)
                await("main prompt") { completions.get() == 1L }
                await("cue ready") { engine.cueReady }
                for (expected in 2L..3L) {
                    main {
                        assertTrue(engine.listeningFocus(true))
                        assertTrue(engine.playCue())
                        assertTrue(!engine.playCue())
                    }
                    await("interruption $expected") { completions.get() == expected }
                    assertTrue(duration.get() > 0)
                    assertEquals(duration.get(), position.get())
                }
                assertEquals(1, events.count { it == "bg_playing" })
                assertEquals(3, events.count { it == "playing" })
                main {
                    engine.stopAll()
                    assertTrue(!engine.cueReady)
                    assertTrue(!engine.playCue())
                }
            } finally {
                main { engine.close() }
            }
        }
    }

    /**
     * 用法：由 AndroidJUnitRunner 无参执行。返回值：无。打开应用使 Android 15 及以上系统允许请求音频焦点。
     * 验证三语音频、音高变速、暂停冻结人声、滑动不重播、自然播完、城市背景至少完整回卷一次及全部停止。
     */
    @Test
    fun packagedSpeechWithContinuousCityNoise() {
        val turns = bundledTurns()
        val longTurn = turns.minBy { kotlin.math.abs(it.getString("zh").length - 30) }
        val shortTurn = turns.minBy { it.getString("en").length + it.getString("yue").length }
        ActivityScenario.launch(MainActivity::class.java).use {
            main {
                engine = VoiceEngine(
                    instrumentation.targetContext,
                    onState = { state ->
                        if (Looper.myLooper() != Looper.getMainLooper()) errors.add("state_thread")
                        events.add(state)
                    },
                    onError = { errors.add(it) },
                )
                engine.onProgress = { value, total ->
                    if (Looper.myLooper() != Looper.getMainLooper()) errors.add("progress_thread")
                    if (value !in 0L..total || (value != 0L && value < position.get())) errors.add("progress_order")
                    duration.set(total)
                    position.set(value)
                }
                engine.levels(.06f, .02f, null)
                engine.background("noise/city.mp3", null)
            }
            try {
                play(longTurn, "zh-CN", "f", "girl", .85f)
                assertTrue(events.indexOf("bg_playing") in 0 until events.indexOf("playing"))
                main { engine.pause() }
                val frozen = engine.mixPosition()
                val held = position.get()
                assertEquals("paused", events.last())
                await("independent background") { engine.mixPosition().noiseFrames != frozen.noiseFrames }
                SystemClock.sleep(160)
                assertEquals(frozen.speechFrames, engine.mixPosition().speechFrames)
                assertEquals(held, position.get())

                main { engine.resume() }
                await("resume") { position.get() > held }
                val resumed = engine.mixPosition()
                // 连续拖动两路滑杆。要求实际混音倍率到达终值，且解码序号及场景加载次数都不变。
                for (index in 1..8) {
                    main { engine.levels(.06f - index * .005f, .02f + index * .005f, null) }
                    SystemClock.sleep(16)
                }
                await("live gain change") {
                    val output = engine.mixPosition()
                    output.speechGain < .021 && output.noiseGain > .059 && output.speechFrames > resumed.speechFrames
                }
                assertEquals(resumed.token, engine.mixPosition().token)
                assertEquals(1, events.count { it == "loading" })
                assertEquals(1, events.count { it == "bg_loading" })
                main { engine.stop() }
                assertEquals(0L, position.get())
                assertEquals("idle", events.last())
                assertTrue(engine.mixPosition().noiseLength > 0)

                main { engine.levels(.05f, .03f, 5) }
                play(shortTurn, "zh-HK", "m", "senior", 1.1f)
                await("Cantonese end") { events.last() == "idle" }
                assertEquals(duration.get(), position.get())
                play(shortTurn, "en-US", "f", "female", 1f)
                await("English end") { events.last() == "idle" }
                assertEquals(duration.get(), position.get())

                // 依据实际打包的背景时长确定等待上限，避免更换场景素材后用固定秒数误判。
                val period = engine.mixPosition().noiseLength * 1000L / MIX_RATE
                await("background loop", period + 10_000) { engine.mixPosition().loops > 0 }
                assertEquals(1, events.count { it == "bg_playing" })
                main { engine.stopAll() }
                assertEquals("bg_idle", events.last())
                assertEquals(0, engine.mixPosition().noiseLength)
                assertEquals(0L, duration.get())
                assertTrue("Unexpected audio errors: $errors", errors.isEmpty())
            } finally {
                main { engine.close() }
            }
        }
    }
}
