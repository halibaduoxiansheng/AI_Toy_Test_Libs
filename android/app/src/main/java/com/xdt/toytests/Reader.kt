package com.xdt.toytests

import androidx.core.content.edit

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/** 一次请求的不可变话术。recording 和 asset 为空时才允许系统离线合成，空话术不参与播放。 */
internal data class SpeechLine(val text: String, val locale: String, val asset: String?, val turn: Int, val recording: File? = null)

/** 用法：传入 question，根据题库地区返回默认语音代码。英国题的 UK 对应语音地区 GB。 */
internal fun defaultLocale(question: JSONObject): String = when (question.optString("region")) {
    "UK" -> "en-GB"
    "AU" -> "en-AU"
    "US" -> "en-US"
    else -> "zh-CN"
}

/**
 * 用法：传入 APK 索引 catalog、题目 question、从零开始的轮次 turn、语种 locale 和角色 speaker。
 * 返回实际话术与可复用的音频。缺译文时返回空话术。原话有改动就停用整个题目的自动译文，
 * 以免中间插入一轮后，仍按旧位置调出看似相同的上下文。手工录入的译文始终优先。
 */
internal fun resolveSpeech(catalog: JSONObject, question: JSONObject, turn: Int, locale: String, speaker: String): SpeechLine {
    val prompt = question.getString("prompt").lines().map { it.trim() }.filter { it.isNotEmpty() }
    val rows = catalog.optJSONArray(question.getString("uid"))
    val match = rows != null && prompt.size == rows.length() &&
        prompt.indices.all {
            val row = rows.optJSONObject(it)
            row?.optString("source") == prompt[it] && row?.optString(question.getString("lang")) == prompt[it]
        }
    val row = if (match) rows?.optJSONObject(turn) else null
    val key = when (locale) {
        "zh-CN" -> "zh"
        "zh-HK" -> "yue"
        else -> "en"
    }
    val original = question.getString("lang")
    val manual = when (key) {
        original -> question.getString("prompt")
        "zh" -> question.optJSONObject("cn")?.optString("prompt")
        else -> question.optJSONObject("spoken")?.optString(key)
    }
    val script = manual.orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }
    val text = when {
        script.isNotEmpty() -> if (script.size == prompt.size) script.getOrNull(turn).orEmpty() else ""
        else -> row?.optString(key).orEmpty()
    }
    val gender = if (speaker in listOf("male", "boy", "senior")) "m" else "f"
    val hash = row?.takeIf { text.isNotBlank() && text == it.optString(key) }
        ?.optJSONObject("clips")?.optString("$locale-$gender")?.takeIf { it.isNotBlank() }
    return SpeechLine(text, locale, hash?.let { "voice/$it.mp3" }, turn + 1)
}

// 索引只读且与当前 APK 同寿命。切题时复用，不持有 Activity、用户数据或音频采样。
@Volatile private var bundledIndex: JSONObject? = null

/** 用法：在实测页调用。无参数，返回只读索引，加载期间返回 null。缺资源时仍可使用系统离线语音。 */
@Composable
internal fun rememberSpeechIndex(): JSONObject? {
    val app = LocalContext.current.applicationContext
    val catalog by produceState(bundledIndex) {
        if (value == null) value = withContext(Dispatchers.IO) {
            try {
                app.assets.open("voice/index.json").bufferedReader().use { JSONObject(it.readText()) }
            } catch (_: java.io.IOException) {
                JSONObject()
            } catch (_: org.json.JSONException) {
                JSONObject()
            }.also { bundledIndex = it }
        }
    }
    return catalog
}

/**
 * 每个单题页持有一个播放控制器。context 是应用上下文，onPlayed 仅在实际播放时接收本轮快照。
 * 只保存设置，不持久化第三方文件的访问地址。空闲时切换选项不应改写刚听完的测试条件。
 */
internal class Reader(context: Context, private val onPlayed: (String) -> Unit) {
    private val prefs = preferences(context)
    private val recordings = LocalRecordings(context)
    var preferRecording by mutableStateOf(true)
        private set

    /** 用法：传入当前题 question、从零开始的轮次 turn 和本轮原话 prompt。返回仅本机可用的文件或空。 */
    fun ownFile(question: JSONObject, turn: Int, prompt: String): File? {
        val key = recordingKey(question.getString("lang"), turn, prompt)
        return recordings.entries(question.getString("uid"))[key]?.let(recordings::file)
    }

    /** 用法：选择是否使用本题已保存的本人录音 enabled。无返回值，切换后由用户重新播放。 */
    fun useRecording(enabled: Boolean) {
        if (controlled) return
        stopSpeech()
        preferRecording = enabled
    }
    var language by mutableStateOf(prefs.getString("locale", "auto") ?: "auto")
        private set
    var speaker by mutableStateOf(prefs.getString("speaker", "female") ?: "female")
        private set
    var speed by mutableFloatStateOf(prefs.getFloat("speed", 1f))
        private set
    var scene by mutableStateOf(prefs.getString("scene", "quiet") ?: "quiet")
        private set
    var speech by mutableFloatStateOf(prefs.getFloat("speech", .85f))
        private set
    var noise by mutableFloatStateOf(prefs.getFloat("noise", .35f))
        private set
    var snr by mutableStateOf(prefs.getInt("snr", 99).takeUnless { it == 99 })
        private set

    var state by mutableStateOf("idle")
        private set
    var background by mutableStateOf("bg_idle")
        private set
    var error by mutableStateOf("")
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    private var uri: Uri? = null
    /** 用法：锁定原条件复测时传入本题临时选择的 file。无返回值，保持个人背景音偏好和持久化路径不变。 */
    fun replayBackground(file: Uri?) {
        if (controlled && scene == "custom") uri = file
    }
    private var active: SpeechLine? = null
    private var condition by mutableStateOf<RunCondition?>(null)
    val controlled get() = condition != null
    private var policy = TimingPolicy()
    private var cue: SpeechLine? = null
    private var timing = TurnTiming(policy)
    private var snapshot: JSONObject? = null
    private var lastUpdate = 0L
    var liveTiming by mutableStateOf<JSONObject?>(null)
        private set
    var timedTurn by mutableIntStateOf(0)
        private set
    var interrupting by mutableStateOf(false)
        private set
    private var cueHeard = false

    // off 为纯手动。其他状态只在用户明确开启自动模式后出现。
    var phase by mutableStateOf("off")
        private set
    private var quietMs = 2000
    private var heard = false
    private val monitor = ReplyMonitor(context, ::onReply).apply { onWindow = ::observe }

    private val engine = VoiceEngine(context, { next ->
        if (next.startsWith("bg_")) background = next else state = next
        if (next == "playing" || next == "bg_playing" || next == "bg_idle") capture()
    }, {
        error = it
        if (it != "noise_trimmed" && phase != "off") {
            halt("interrupted")
        }
    }).apply {
        levels(speech, noise, snr)
        onProgress = { elapsed, duration ->
            progress = if (duration > 0) elapsed.toFloat() / duration else 0f
            if (elapsed > 0) progressChanged(elapsed)
        }
        onCompleted = { finished(completedAtMs) }
    }

    /**
     * 用法：任务生效前传入临时播放条件 condition、计时策略 policy 及已按题目语种解析的打断话术 cue。
     * 无返回值。普通测试 condition 为空，只设置计时和话术；批量任务的临时条件绝不写入个人播放偏好。
     */
    fun setup(condition: RunCondition?, policy: TimingPolicy, cue: SpeechLine?) {
        this.policy = policy
        this.cue = cue
        if (this.condition == condition) return
        stopSpeech()
        if (background != "bg_idle") engine.background(null, null)
        this.condition = condition
        language = condition?.locale ?: prefs.getString("locale", "auto") ?: "auto"
        speaker = condition?.speaker ?: prefs.getString("speaker", "female") ?: "female"
        preferRecording = condition == null || condition.speaker == "own"
        speed = condition?.speed ?: prefs.getFloat("speed", 1f)
        scene = condition?.scene ?: prefs.getString("scene", "quiet") ?: "quiet"
        speech = condition?.speech ?: prefs.getFloat("speech", .85f)
        noise = condition?.noise ?: prefs.getFloat("noise", .35f)
        snr = if (condition == null) prefs.getInt("snr", 99).takeUnless { it == 99 } else condition.snr
        engine.levels(speech, noise, snr)
        liveTiming = null
    }

    /** 用法：主线程更新实测数字。无参数，无返回值。只对已播出的原题追加计时，不用打断话术覆盖题目。 */
    private fun publish() {
        val played = snapshot ?: return
        timedTurn = played.getInt("turn")
        liveTiming = timing.snapshot()
        onPlayed(played.put("timing", liveTiming).toString())
    }

    /** 用法：进度回调传入实际播出的毫秒数 elapsed。无返回值。未成功输出声音时沿用上一次有效快照。 */
    private fun progressChanged(elapsed: Long) {
        if (interrupting) {
            if (!cueHeard) {
                cueHeard = true
                timing.interrupted(SystemClock.elapsedRealtime() - elapsed)
                publish()
            }
            return
        }
        timing.progress(elapsed)
        if (!heard) {
            heard = true
            capture()
        } else if (SystemClock.elapsedRealtime() - lastUpdate >= 100) {
            lastUpdate = SystemClock.elapsedRealtime()
            liveTiming = timing.snapshot(true)
        }
    }

    /** 用法：自然播完时传入输出线程记录的时刻 at。无返回值。打断话术结束后恢复原音量再开始下一次监听。 */
    private fun finished(at: Long) {
        if (!heard) return
        if (interrupting) {
            interrupting = false
            engine.levels(speech, noise, snr)
        } else {
            timing.promptFinished(at)
            publish()
        }
        if (phase == "reading") listen()
    }

    /** 用法：接收麦克风状态 event。无返回值，先更新计时快照再发出完成事件，供自动换轮或集中判定读取。 */
    private fun onReply(event: String) {
        if (event in listOf("complete", "timeout", "noisy", "unavailable")) {
            engine.listeningFocus(false)
            timing.finish(event)
            publish()
        }
        phase = event
    }

    /**
     * 用法：传入最新麦克风计时 window。无返回值。只在已检测回话、未停说且本机话术已就绪时打断。
     * 关闭监听后才发起播放，避免把手机自己的话术算进玩具回复。不在打断期间推断玩具何时停说。
     */
    private fun observe(window: ReplyWindow) {
        timing.observe(window)
        val now = SystemClock.elapsedRealtime()
        if (phase == "speaking" && engine.cueReady && timing.due(now)) {
            monitor.stop()
            phase = "reading"
            interrupting = true
            cueHeard = false
            engine.levels(policy.volume, noise, snr)
            if (!engine.playCue()) halt("interrupted")
        } else if (now - lastUpdate >= 100) {
            lastUpdate = now
            liveTiming = timing.snapshot(true)
        }
    }

    /** 用法：在开始、继续或实时混音变化时调用。无参数，无返回值。记录实际生效的最后一组参数。 */
    private fun capture() {
        val line = active ?: return
        if (!heard || interrupting || state != "playing" || background == "bg_loading") return
        val audible = background == "bg_playing"
        snapshot = JSONObject().apply {
            put("locale", line.locale)
            put("turn", line.turn)
            put("text", line.text)
            put("source", when {
                line.recording != null -> "recording"
                line.asset != null -> "asset"
                else -> "tts"
            })
            put("speaker", if (line.recording != null) "own" else speaker)
            put("speed", speed.toString().toDouble())
            put("scene", if (audible) scene else "quiet")
            put("speech", speech.toString().toDouble())
            if (audible) {
                if (snr == null) put("noise", noise.toString().toDouble())
                put("snr", snr ?: JSONObject.NULL)
            }
        }
        publish()
    }

    /** 用法：切换 locale 朗读语种、voice 音色或 rate 倍速。无返回值，新设置在下次播放生效，不中断背景。 */
    fun configure(locale: String = language, voice: String = speaker, rate: Float = speed) {
        if (controlled) return
        stopSpeech()
        language = locale
        speaker = voice
        speed = rate
        prefs.edit { putString("locale", locale).putString("speaker", voice).putFloat("speed", rate) }
    }

    /** 用法：用户确认权限后，传入当前轮 line 和静音毫秒数 delay。无返回值，朗读结束才开麦。 */
    fun automatic(line: SpeechLine, delay: Int) {
        if (line.text.isBlank()) {
            stop()
            phase = "interrupted"
            return
        }
        quietMs = delay
        phase = "reading"
        play(line)
    }

    /** 用法：当前轮播放自然结束，或用户选择重新等待回话时调用。无参数，无返回值。 */
    fun listen() {
        if (!heard || state != "idle" || phase !in listOf("reading", "held", "timeout", "noisy", "unavailable")) return
        monitor.stop()
        if (!engine.listeningFocus(true)) {
            error = "audio_focus"
            halt("interrupted")
            return
        }
        phase = "calibrating"
        monitor.start(quietMs)
    }

    /** 用法：暂停麦克风检测或人工接管时调用。next 为暂停后状态，默认退出自动。无返回值。 */
    fun halt(next: String = "off") {
        monitor.stop()
        engine.listeningFocus(false)
        if (phase in listOf("calibrating", "waiting", "speaking", "silence")) {
            timing.finish(next)
            publish()
        } else if (state in listOf("paused", "playing") && !interrupting && heard) {
            publish()
        }
        if (next != "held") engine.clearCue()
        if (interrupting) {
            // 若打断中失焦或被用户取消，禁止打断尾部的进度和结束回调落到原题上。
            if (state != "idle") engine.stop()
            interrupting = false
            engine.levels(speech, noise, snr)
        }
        phase = next
    }

    /** 用法：点击播放时传入当前 line。无返回值。背景已在播放时保留其时间位置。 */
    fun play(line: SpeechLine) {
        if (line.text.isBlank()) return
        error = ""
        if (phase == "finished") halt() else if (phase != "off") halt("reading")
        val interruption = phase == "reading" && policy.interruptUid.isNotBlank() && policy.count > 0
        val target = cue
        val request = condition
        val problem = when {
            request?.scene == "custom" && uri == null -> "condition_mismatch"
            request?.speaker == "own" && line.recording?.isFile != true -> "recording_missing"
            request != null && request.speaker != "own" && line.recording != null -> "condition_mismatch"
            request != null && request.locale != "auto" && request.locale != line.locale -> "condition_mismatch"
            interruption && (target == null || target.text.isBlank() || target.locale != line.locale ||
                (policy.speaker == "own" && target.recording?.isFile != true) ||
                (policy.speaker != "own" && target.recording != null)) -> "cue_missing"
            else -> null
        }
        if (problem != null) {
            val automatic = phase == "reading"
            stop()
            error = problem
            if (automatic) phase = "interrupted"
            return
        }
        if (scene != "quiet" && background == "bg_idle") startNoise()
        heard = false
        timing = TurnTiming(policy, target?.text?.takeIf { interruption })
        snapshot = null
        active = line
        if (interruption && target != null) {
            engine.prepareCue(target, policy.speaker, speed) { failure ->
                error = failure
                halt("interrupted")
            }
        }
        engine.play(line.asset, line.text, line.locale, if (line.recording == null) speaker else "own", speed, line.recording)
    }

    /** 用法：点击暂停或继续时调用。无参数，无返回值，背景保持循环。 */
    fun togglePause() {
        if (interrupting) {
            timing.pause(state == "playing", SystemClock.elapsedRealtime())
            if (state == "playing") engine.listeningFocus(false)
        }
        if (state == "paused") engine.resume() else engine.pause()
    }

    /** 用法：换轮或切换音色时调用。无参数，无返回值，不影响环境声。 */
    fun stopSpeech() {
        halt()
        engine.stop()
        active = null
        liveTiming = null
        timedTurn = 0
        error = ""
    }

    /** 用法：背景已选定，开始试听或随人声恢复时调用。无参数，无返回值。 */
    fun startNoise() {
        error = ""
        when (scene) {
            "quiet" -> engine.background(null, null)
            "custom" -> engine.background(null, uri)
            else -> engine.background("noise/$scene.mp3", null)
        }
    }

    /** 用法：传入场景名 code 和可选的本地文件 file。无返回值，选择后立即试听，安静选项关闭背景。 */
    fun selectScene(code: String, file: Uri? = null) {
        if (controlled) return
        if (phase !in listOf("off", "reading")) halt("interrupted")
        scene = code
        uri = file
        prefs.edit { putString("scene", if (code == "custom") "quiet" else code) }
        startNoise()
    }

    /** 用法：拖动主音 voice 或背景 bed 时调用。ratio 是可空的目标信噪比。无返回值，不重载音频。 */
    fun mix(voice: Float = speech, bed: Float = noise, ratio: Int? = snr) {
        if (controlled) return
        speech = voice
        noise = bed
        snr = ratio
        engine.levels(if (interrupting) policy.volume else speech, noise, snr)
        capture()
    }

    /** 用法：松开滑杆、切换模式或离开页面时调用。无参数，无返回值，避免拖动中频繁写偏好。 */
    fun persist() {
        if (condition != null) return
        prefs.edit { putFloat("speech", speech).putFloat("noise", noise).putInt("snr", snr ?: 99) }
    }

    /** 用法：点击停止、进入记录表或退至后台时调用。无参数，无返回值，下次播放仍沿用场景。 */
    fun stop() {
        halt()
        active = null
        engine.stopAll()
        persist()
    }

    /** 用法：退出单题或切换题目时调用。无参数，无返回值，释放两路音频并保存滑杆位置。 */
    fun close() {
        monitor.close()
        active = null
        persist()
        engine.close()
    }
}

/** 用法：在单题作用域传入可选的方案条件 condition 和快照接收回调 onPlayed。返回与页面及其前后台生命周期绑定的播放器。 */
@Composable
internal fun rememberReader(condition: RunCondition? = null, onPlayed: (String) -> Unit): Reader {
    val context = LocalContext.current.applicationContext
    val lifecycle = (LocalActivity.current as ComponentActivity).lifecycle
    val callback by rememberUpdatedState(onPlayed)
    val reader = remember(condition) {
        Reader(context) { callback(it) }.also { it.setup(condition, TimingPolicy(), null) }
    }
    DisposableEffect(reader, lifecycle) {
        val listener = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) reader.stop()
        }
        lifecycle.addObserver(listener)
        onDispose {
            lifecycle.removeObserver(listener)
            reader.close()
        }
    }
    return reader
}
