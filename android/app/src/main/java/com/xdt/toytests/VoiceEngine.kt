package com.xdt.toytests

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val MAX_SAMPLES = MIX_RATE * 180
private const val MAX_TEMP_BYTES = 128L * 1024 * 1024
private const val FRAME = MIX_RATE / 100

/** 错误只传递约定代码，不把提问原文、文件地址或引擎返回的内部信息放进日志或提示。 */
private class AudioProblem(val code: String) : Exception()

/**
 * 页面专用播放器。构造和所有公开操作均在主线程调用，媒体读取、合成和播放在工作线程。
 * context 只取应用上下文。onState 分别回传人声和背景状态，onError 回传待本地化的错误代码。
 * 页面退到后台调用 stopAll，永久退出时调用 close。
 */
internal class VoiceEngine(
    context: Context,
    private val onState: (String) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mixer = PcmMixer()
    private val manager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private var focus: AudioFocusRequest? = null
    private var listening = false
    private var voiceTask: Job? = null
    private var cueTask: Job? = null
    private var prepared: PcmClip? = null
    private var cueLevel = 1f
    private var noiseTask: Job? = null
    private var stream: Job? = null
    private var sequence = 0L
    private var scene = 0L
    private var session = 0L
    private var state = "idle"
    private var voiceLength = 0
    private var lastFrame = 0
    private var waitingForResume = false

    /** 可选的人声进度通知，参数依次为已播毫秒与总毫秒，无返回值。仅在主线程回调。 */
    var onProgress: ((Long, Long) -> Unit)? = null

    // 只在当前人声实际播完后通知自动模式。主动停止、失焦、暂停及换题均不会推进。
    var onCompleted: (() -> Unit)? = null

    /** 最近一次人声自然结束的开机毫秒数。由输出线程在检测到播放头到达句末时取值，避免界面排队干扰。 */
    var completedAtMs = 0L
        private set

    /** 打断话术是否已在内存中就绪。预处理不占用播放焦点，不接触麦克风。 */
    val cueReady get() = prepared != null

    /** 用法：自动化测试需要核对背景循环或滑杆响应时调用。无参数，返回混音器当前的只读快照。 */
    @androidx.annotation.VisibleForTesting
    internal fun mixPosition(): MixPosition = mixer.position()

    /** 用法：启动或停止时传入人声长度 length，以采样为单位。无返回值，重置进度和单调性检测。 */
    private fun resetProgress(length: Int) {
        waitingForResume = false
        lastFrame = 0
        voiceLength = length
        onProgress?.invoke(0, length * 1000L / MIX_RATE)
    }

    /** 用法：传入已实际播出的采样序号 frame。无返回值，忽略暂停切换或排队抖动产生的倒退位置。 */
    private fun progress(frame: Int) {
        val current = frame.coerceIn(0, voiceLength)
        if (current <= lastFrame) return
        lastFrame = current
        onProgress?.invoke(current * 1000L / MIX_RATE, voiceLength * 1000L / MIX_RATE)
    }

    /** 用法：在主线程传入人声状态 next，防止重复通知。无返回值。 */
    private fun voiceState(next: String) {
        if (state != next) {
            state = next
            onState(next)
        }
    }

    /**
     * 用法：题目与打断话术共用此方法，传入本机 recording、内置 asset 或 text、locale 和 speaker。
     * profile 是语速、音调与响度参数。返回解码完成的人声采样，离线合成临时文件始终在返回前清理。
     */
    private suspend fun decodeVoice(
        recording: File?, asset: String?, text: String, locale: String, speaker: String, profile: VoiceProfile,
    ): PcmClip = withContext(Dispatchers.IO) {
        when {
            recording != null -> decodeFile(recording, profile).clip
            asset != null -> decodeAsset(app, asset, null, profile).clip
            else -> {
                val temp = File.createTempFile("utterance-", ".wav", app.cacheDir)
                try {
                    synthesize(app, text, locale, speaker, temp)
                    decodeFile(temp, profile).clip
                } finally {
                    temp.delete()
                }
            }
        }
    }

    /**
     * 用法：自动对话启用打断时，传入独立话术 line、音色 speaker、语速 speed 和失败回调 fail。
     * 无返回值。首句播放期间异步准备一次，后续多次打断重复使用，不在玩具已开口后等待解码或合成。
     */
    fun prepareCue(line: SpeechLine, speaker: String, speed: Float, fail: (String) -> Unit) {
        clearCue()
        val profile = voiceProfile(speaker, speed)
        cueTask = scope.launch {
            try {
                val clip = decodeVoice(line.recording, line.asset, line.text, line.locale, speaker, profile)
                ensureActive()
                cueLevel = profile.level
                prepared = clip
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isActive) fail((e as? AudioProblem)?.code ?: "voice_decode")
            }
        }
    }

    /** 用法：仅在当前帧仍有回话时调用。无参数，返回是否成功发起预备话术播放，保留原有循环背景。 */
    fun playCue(): Boolean {
        val clip = prepared ?: return false
        if (!scope.isActive || state != "idle") return false
        mixer.start(clip, ++sequence, cueLevel)
        resetProgress(clip.samples.size)
        voiceState("playing")
        ensureOutput()
        return state == "playing"
    }

    /** 用法：离开当前轮、手动接管或关闭自动模式时调用。无参数，无返回值，释放打断话术的缓存。 */
    fun clearCue() {
        cueTask?.cancel()
        cueTask = null
        prepared = null
    }

    /**
     * 用法：点播放或重播时调用。recording 是可选的私有录音，asset 是打包路径，两者均空时使用系统离线语音。
     * text 是当前轮目标语种原话，locale 为语言地区标签，speaker 是说话人代码，speed 是播放倍速。
     * 无返回值。只替换人声，不打断已在循环的背景，异步完成时还会核对本次序号。
     */
    fun play(asset: String?, text: String, locale: String, speaker: String, speed: Float, recording: File? = null) {
        if (!scope.isActive) return
        val id = ++sequence
        voiceTask?.cancel()
        mixer.stop()
        resetProgress(0)
        voiceState("loading")
        val profile = voiceProfile(speaker, speed)
        voiceTask = scope.launch {
            try {
                val clip = decodeVoice(recording, asset, text, locale, speaker, profile)
                // 同时选择背景与播放时，等待背景就绪，避免题干前几个字在无干扰条件下提前播出。
                while (true) {
                    val pending = noiseTask ?: break
                    pending.join()
                    if (pending === noiseTask) break
                }
                if (sequence == id) {
                    mixer.start(clip, id, profile.level)
                    resetProgress(clip.samples.size)
                    voiceState("playing")
                    ensureOutput()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (sequence == id) {
                    voiceState("idle")
                    onError((e as? AudioProblem)?.code ?: "voice_decode")
                }
            }
        }
    }

    /**
     * 用法：选择场景后传入素材路径 asset 或系统文档 uri，两者均为空即关闭背景。
     * 无返回值。背景可以单独启动并连续循环，不会随一轮人声自然结束而停止。
     */
    fun background(asset: String?, uri: Uri?) {
        if (!scope.isActive) return
        val id = ++scene
        noiseTask?.cancel()
        noiseTask = null
        mixer.background(null)
        if (asset == null && uri == null) {
            onState("bg_idle")
            return
        }
        onState("bg_loading")
        noiseTask = scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { decodeAsset(app, asset, uri, null) }
                if (scene == id) {
                    mixer.background(result.clip)
                    onState("bg_playing")
                    ensureOutput()
                    if (result.trimmed && scene == id) onError("noise_trimmed")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (scene == id) {
                    onState("bg_idle")
                    if (state == "loading") stop()
                    onError((e as? AudioProblem)?.code ?: "noise_decode")
                }
            }
        }
    }

    /** 用法：传入 0 到 1 的 speech 人声和 noise 背景音量。snr 为空时手动调节，非空时指定分贝数。无返回值。 */
    fun levels(speech: Float, noise: Float, snr: Int?) = mixer.levels(speech, noise, snr)

    /** 用法：暂停当前人声，背景继续播放。无参数，无返回值。 */
    fun pause() {
        if (state == "playing") {
            mixer.pause(true)
            voiceState("paused")
        }
    }

    /** 用法：从暂停点恢复人声，必要时重新获取焦点。无参数，无返回值。 */
    fun resume() {
        if (state == "paused") {
            mixer.pause(false)
            voiceState("playing")
            // 如果点暂停时最后一块已交给声卡，恢复后只补发完成事件，不能重放或永远停在 playing。
            if (waitingForResume) completeVoice(sequence, SystemClock.elapsedRealtime()) else ensureOutput()
        }
    }

    /**
     * 用法：自动回话开始前传 true，人工接管、等待结束或暂停时传 false。返回当前操作是否成功。
     * 播完题目到回话结束之间保留同一音频焦点，避免其他播放器自动恢复后触发假回话。失焦必须停止监听。
     */
    fun listeningFocus(enabled: Boolean): Boolean {
        if (!scope.isActive) return false
        listening = enabled && takeFocus()
        if (!listening && stream == null) releaseFocus()
        return !enabled || listening
    }

    /** 用法：停止朗读或取消尚未完成的语音合成，保留背景。无参数，无返回值。 */
    fun stop() {
        ++sequence
        voiceTask?.cancel()
        voiceTask = null
        mixer.stop()
        resetProgress(0)
        voiceState("idle")
    }

    /** 用法：失焦、离开实测页或切到后台时调用，停止两路并归还焦点。无参数，无返回值。 */
    fun stopAll() {
        listening = false
        ++session
        stream?.cancel()
        stream = null
        clearCue()
        stop()
        ++scene
        noiseTask?.cancel()
        noiseTask = null
        mixer.background(null)
        onState("bg_idle")
        releaseFocus()
    }

    /** 用法：页面永久销毁时调用，注销所有后台任务。无参数，无返回值。 */
    fun close() {
        if (!scope.isActive) return
        stopAll()
        onProgress = null
        onCompleted = null
        scope.cancel()
    }

    /** 用法：最后一路出声结束后调用。无参数，无返回值，先清状态以忽略过期的焦点回调。 */
    private fun releaseFocus() {
        val old = focus ?: return
        focus = null
        manager.abandonAudioFocusRequest(old)
    }

    /** 用法：需要输出声音时调用。无参数，返回是否已获播放焦点；失焦后不自动续播，以免误触发玩具。 */
    private fun takeFocus(): Boolean {
        if (focus != null) return true
        lateinit var request: AudioFocusRequest
        request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { change ->
                if (change < 0 && focus === request) {
                    stopAll()
                    onError("focus_lost")
                }
            }.build()
        val result = runCatching { manager.requestAudioFocus(request) }.getOrNull()
        if (result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        focus = request
        return true
    }

    /**
     * 用法：任一音源就绪时调用，无参数，无返回值。后台只有一条混音输出流。
     * 排空系统缓冲期间如果又收到播放请求，在旧流结束后按最新混音状态重启。
     */
    private fun ensureOutput() {
        if (stream != null || !mixer.audible() || !scope.isActive) return
        if (!takeFocus()) {
            stopAll()
            onError("audio_focus")
            return
        }
        val current = ++session
        stream = scope.launch {
            try {
                withContext(Dispatchers.IO) { outputAudio() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (current == session) {
                    stopAll()
                    onError("audio_output")
                }
            } finally {
                if (current == session) {
                    stream = null
                    if (mixer.audible()) ensureOutput() else if (!listening) releaseFocus()
                }
            }
        }
    }

    /**
     * 用法：主线程接收音频输出序号 id 及实际结束时刻 finished。无返回值。
     * 暂停时暂存自然结束，停止、换题或失焦会清掉它。进度与状态回调有可能同步取消播放，每次都复核序号。
     */
    private fun completeVoice(id: Long, finished: Long) {
        if (id != sequence) return
        if (state == "paused") {
            waitingForResume = true
            return
        }
        if (state != "playing") return
        waitingForResume = false
        completedAtMs = finished
        progress(voiceLength)
        if (id != sequence) return
        if (state == "paused") {
            waitingForResume = true
            return
        }
        voiceState("idle")
        if (id == sequence) onCompleted?.invoke()
    }

    /** 用法：后台每次启动一条输出流，无参数，无返回值。按实际播放头判断人声结束，避免尾音被提前丢掉。 */
    private suspend fun outputAudio() {
        val format = AudioFormat.Builder().setSampleRate(MIX_RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
        val minimum = AudioTrack.getMinBufferSize(MIX_RATE, format.channelMask, format.encoding)
        check(minimum > 0)
        val track = AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(format)
            .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(max(minimum, FRAME * 8)).build()
        try {
            track.play()
            val samples = ShortArray(FRAME)
            var submitted = 0L
            var endPosition = 0L
            var ended = 0L
            var nextProgress = 0L
            val context = currentCoroutineContext()
            while (true) {
                val block = synchronized(mixer) {
                    context.ensureActive()
                    mixer.render(samples)
                }
                if (block.count > 0) {
                    var offset = 0
                    while (offset < block.count) {
                        context.ensureActive()
                        val written = track.write(samples, offset, block.count - offset, AudioTrack.WRITE_BLOCKING)
                        check(written > 0)
                        offset += written
                        submitted += written
                    }
                    if (block.ended != 0L) {
                        ended = block.ended
                        endPosition = submitted
                    }
                } else {
                    // 避免部分设备失去音频路由后播放头停滞，导致下一句无法启动。
                    val deadline = SystemClock.elapsedRealtime() + 600
                    while ((track.playbackHeadPosition.toLong() and 0xffffffffL) < submitted &&
                        SystemClock.elapsedRealtime() < deadline && !mixer.audible()
                    ) delay(5)
                    if (mixer.audible()) continue
                }
                // 以系统实际播放头扣掉排队中的采样，避免按解码进度把进度条提前推到句末。
                if (submitted >= nextProgress && ended == 0L) {
                    nextProgress = submitted + MIX_RATE / 20
                    val position = mixer.position()
                    if (position.speechFrames > 0) {
                        val head = track.playbackHeadPosition.toLong() and 0xffffffffL
                        val played = (position.speechFrames - (submitted - head)).coerceAtLeast(0).toInt()
                        scope.launch {
                            if (position.token == sequence && state == "playing") progress(played)
                        }
                    }
                }
                if (ended != 0L && (block.count == 0 || (track.playbackHeadPosition.toLong() and 0xffffffffL) >= endPosition)) {
                    // 输出路由异常、排空超时不能冒充播完。进入错误处理后停止自动模式，不能误开麦克风。
                    check((track.playbackHeadPosition.toLong() and 0xffffffffL) >= endPosition)
                    val completed = ended
                    val finished = SystemClock.elapsedRealtime()
                    scope.launch { completeVoice(completed, finished) }
                    ended = 0L
                }
                if (block.count == 0) break
            }
        } finally {
            track.release()
        }
    }
}

/**
 * 用法：对系统 TTS 候选 voice 校验目标 target 的语言和地区。返回是否为所需的本机可用音色。
 * 普通话和粤语必须分别判断，不能仅根据 zh 选择，否则部分系统会用普通话朗读粤语。
 */
private fun localVoice(voice: Voice, target: Locale): Boolean {
    if (voice.isNetworkConnectionRequired || TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED in voice.features.orEmpty()) return false
    val actual = voice.locale
    return when (target.toLanguageTag()) {
        "zh-HK", "yue-HK" -> actual.language == "yue" || (actual.language == "zh" && actual.country in listOf("HK", "MO"))
        "zh-CN" -> actual.language in listOf("zh", "cmn") && actual.country in listOf("CN", "SG", "") &&
            actual.script != "Hant"
        else -> actual.language == target.language && actual.country == target.country
    }
}

/**
 * 用法：仅当无离线录音时传入应用 app、目标原话 text、地区 locale、说话人 speaker 和独立临时文件 file。
 * 无返回值。只选已安装的离线音色，语音合成到文件后交给相同的解码混音器，杜绝绕过音量控制直接外放。
 */
private suspend fun synthesize(app: Context, text: String, locale: String, speaker: String, file: File) {
    if (text.isBlank() || text.length > TextToSpeech.getMaxSpeechInputLength()) throw AudioProblem("tts_failed")
    val ready = CompletableDeferred<Int>()
    val complete = CompletableDeferred<Boolean>()
    val engine = TextToSpeech(app) { ready.complete(it) }
    try {
        withTimeout(45_000) {
            if (ready.await() != TextToSpeech.SUCCESS) throw AudioProblem("tts_missing")
            val target = Locale.forLanguageTag(locale)
            val male = speaker in listOf("male", "boy", "senior")
            // 系统标准接口没有性别字段。仅在引擎明确给出音色标签时优先对应音色，否则按离线质量择优。
            val gender = if (male) "male" else "female"
            val voice = engine.voices.orEmpty().filter { localVoice(it, target) }
                .maxByOrNull { candidate ->
                    val labels = candidate.name.lowercase(Locale.ROOT).split('-', '_', ' ')
                    candidate.quality + if (gender in labels) 1000 else 0
                } ?: throw AudioProblem("tts_language")
            if (engine.setVoice(voice) != TextToSpeech.SUCCESS) throw AudioProblem("tts_language")
            engine.setSpeechRate(1f)
            engine.setPitch(1f)
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                /** 用法：系统以 utteranceId 通知开始，无返回值。真正的 playing 状态留给混音器。 */
                override fun onStart(utteranceId: String?) = Unit

                /** 用法：系统以 utteranceId 通知文件就绪。无返回值，唤醒等待合成的任务。 */
                override fun onDone(utteranceId: String?) {
                    complete.complete(true)
                }

                /** 用法：兼容旧引擎失败通知，utteranceId 为本次标识。无返回值。 */
                @Deprecated("兼容旧版语音服务")
                override fun onError(utteranceId: String?) {
                    complete.complete(false)
                }

                /** 用法：系统以 utteranceId 和 errorCode 报告合成失败，无返回值，不记录原文。 */
                override fun onError(utteranceId: String?, errorCode: Int) {
                    complete.complete(false)
                }
            })
            if (engine.synthesizeToFile(text, Bundle(), file, file.name) != TextToSpeech.SUCCESS ||
                !complete.await() || file.length() <= 44
            ) throw AudioProblem("tts_failed")
        }
    } catch (_: TimeoutCancellationException) {
        throw AudioProblem("tts_failed")
    } finally {
        engine.stop()
        engine.shutdown()
    }
}

/** clip 为输出 PCM，trimmed 表示过长的背景只保留了开头三分钟。 */
private data class Decoded(val clip: PcmClip, val trimmed: Boolean)

/**
 * 用法：传入应用 app、内置路径 asset 或用户选取的文档 uri，profile 非空表示解码人声。
 * 返回值：可供混音的素材。可定位的文件直接使用描述符，压缩资源或提供流式内容的文档只临时落盘一次。
 */
private suspend fun decodeAsset(app: Context, asset: String?, uri: Uri?, profile: VoiceProfile?): Decoded {
    require(asset != null || uri?.scheme == "content")
    val descriptor = try {
        if (uri != null) app.contentResolver.openAssetFileDescriptor(uri, "r")
        else app.assets.openFd(requireNotNull(asset))
    } catch (_: IOException) {
        null
    }
    descriptor?.use {
        if (it.length > 0) {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(it.fileDescriptor, it.startOffset, it.length)
                return decodeTrack(extractor, profile)
            } finally {
                extractor.release()
            }
        }
    }

    val temp = File.createTempFile("scene-", ".audio", app.cacheDir)
    try {
        val source = if (uri != null) app.contentResolver.openInputStream(uri) else app.assets.open(requireNotNull(asset))
        requireNotNull(source).use { input ->
            temp.outputStream().use { output ->
                val buffer = ByteArray(32 * 1024)
                var total = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > MAX_TEMP_BYTES) throw AudioProblem("noise_limit")
                    output.write(buffer, 0, n)
                }
            }
        }
        return decodeFile(temp, profile)
    } finally {
        temp.delete()
    }
}

/** 用法：将本机文件 file 与可空人声参数 profile 传给媒体读取器。返回解码后的素材，异常时也释放句柄。 */
private suspend fun decodeFile(file: File, profile: VoiceProfile?): Decoded {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(file.absolutePath)
        return decodeTrack(extractor, profile)
    } finally {
        extractor.release()
    }
}

/**
 * 用法：对已打开的 extractor 选取第一条音轨，profile 为空时作为循环背景。
 * 返回值：同一采样率的单声道 PCM。非压缩 WAV 直接读取，MP3 等压缩音频交给系统解码器。
 */
private suspend fun decodeTrack(extractor: MediaExtractor, profile: VoiceProfile?): Decoded {
    val index = (0 until extractor.trackCount).first {
        extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
    }
    extractor.selectTrack(index)
    val format = extractor.getTrackFormat(index)
    val mime = requireNotNull(format.getString(MediaFormat.KEY_MIME))
    val pcm = SampleCollector(profile)
    if (mime == MediaFormat.MIMETYPE_AUDIO_RAW) {
        val buffer = ByteBuffer.allocateDirect(256 * 1024)
        while (!pcm.trimmed) {
            currentCoroutineContext().ensureActive()
            buffer.clear()
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            buffer.position(0)
            buffer.limit(size)
            pcm.write(buffer, format)
            if (!extractor.advance()) break
        }
    } else {
        val decoder = MediaCodec.createDecoderByType(mime)
        try {
            decoder.configure(format, null, null, 0)
            decoder.start()
            pumpDecoder(extractor, decoder, pcm)
        } finally {
            decoder.release()
        }
    }
    return pcm.finish()
}

/**
 * 用法：将 extractor 的压缩采样送入已启动的 decoder，解码输出分块传给 pcm。无返回值。
 * 遇到损坏文件、解码器长时间无进展、用户切换场景时及时退出，不在主线程等待媒体服务。
 */
private suspend fun pumpDecoder(extractor: MediaExtractor, decoder: MediaCodec, pcm: SampleCollector) {
    val info = MediaCodec.BufferInfo()
    var outputFormat: MediaFormat? = null
    var endOfInput = false
    var lastProgress = SystemClock.elapsedRealtime()
    while (!pcm.trimmed) {
        currentCoroutineContext().ensureActive()
        check(SystemClock.elapsedRealtime() - lastProgress < 10_000)
        if (!endOfInput) {
            val slot = decoder.dequeueInputBuffer(2_000)
            if (slot >= 0) {
                val buffer = requireNotNull(decoder.getInputBuffer(slot))
                buffer.clear()
                val count = extractor.readSampleData(buffer, 0)
                if (count < 0) {
                    decoder.queueInputBuffer(slot, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    endOfInput = true
                } else {
                    decoder.queueInputBuffer(slot, 0, count, extractor.sampleTime, 0)
                    extractor.advance()
                }
                lastProgress = SystemClock.elapsedRealtime()
            }
        }
        val slot = decoder.dequeueOutputBuffer(info, if (endOfInput) 10_000 else 1_000)
        if (slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) outputFormat = decoder.outputFormat
        if (slot >= 0) {
            try {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val buffer = requireNotNull(decoder.getOutputBuffer(slot))
                    buffer.position(info.offset)
                    buffer.limit(info.offset + info.size)
                    pcm.write(buffer, outputFormat ?: decoder.outputFormat)
                }
            } finally {
                decoder.releaseOutputBuffer(slot, false)
            }
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            lastProgress = SystemClock.elapsedRealtime()
        }
    }
}

/**
 * 音频解码结果汇总器。profile 为空时只做背景转换，有值时还独立调整音高与语速。
 * 逐块处理，常驻采样按实际时长增长，背景限三分钟，变速人声预留慢放空间，避免按外部文件声明的长度直接分配内存。
 */
@androidx.annotation.OptIn(UnstableApi::class)
private class SampleCollector(private val profile: VoiceProfile?) {
    private val sonic = SonicAudioProcessor()
    private var sampleRate = 0
    private var convert = false
    private var mono = ByteBuffer.allocateDirect(16 * 1024).order(ByteOrder.nativeOrder())
    private val chunks = mutableListOf<ShortArray>()
    private var length = 0
    var trimmed = false
        private set

    /** 用法：首次读到 PCM 时传入源采样率 rate，建立变速及采样率转换器。无返回值。 */
    private fun configure(rate: Int) {
        require(rate in 4_000..192_000)
        sampleRate = rate
        sonic.setOutputSampleRateHz(MIX_RATE)
        sonic.setSpeed(profile?.speed ?: 1f)
        sonic.setPitch(profile?.pitch ?: 1f)
        sonic.configure(AudioProcessor.AudioFormat(rate, 1, androidx.media3.common.C.ENCODING_PCM_16BIT))
        convert = sonic.isActive
        if (convert) sonic.flush(AudioProcessor.StreamMetadata.DEFAULT)
    }

    /** 用法：传入解码后的 PCM 缓冲 source 及媒体格式 format。无返回值，按通道均值转单声道再分块变速。 */
    fun write(source: ByteBuffer, format: MediaFormat) {
        val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        if (sampleRate == 0) configure(rate)
        require(rate == sampleRate)
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        require(channels in 1..8)
        val encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            format.getInteger(MediaFormat.KEY_PCM_ENCODING)
        } else AudioFormat.ENCODING_PCM_16BIT
        val bytes = when (encoding) {
            AudioFormat.ENCODING_PCM_8BIT -> 1
            AudioFormat.ENCODING_PCM_16BIT -> 2
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
            AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 4
            else -> throw IOException()
        }
        source.order(ByteOrder.LITTLE_ENDIAN)
        val frameSize = channels * bytes
        while (source.remaining() >= frameSize && !trimmed) {
            mono.clear()
            val count = min(mono.capacity() / 2, source.remaining() / frameSize)
            repeat(count) {
                var sum = 0
                repeat(channels) {
                    sum += when (encoding) {
                        AudioFormat.ENCODING_PCM_8BIT -> ((source.get().toInt() and 255) - 128) shl 8
                        AudioFormat.ENCODING_PCM_FLOAT -> (source.float.coerceIn(-1f, 1f) * 32767f).roundToInt()
                        AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                            source.get()
                            source.short.toInt()
                        }
                        AudioFormat.ENCODING_PCM_32BIT -> source.int shr 16
                        else -> source.short.toInt()
                    }
                }
                mono.putShort((sum / channels).toShort())
            }
            mono.flip()
            if (convert) {
                sonic.queueInput(mono)
                capture(sonic.output)
            } else capture(mono)
        }
    }

    /** 用法：传入单声道 16 位 PCM 缓冲 buffer。无返回值，按剩余容量截取并记录是否达到时长上限。 */
    private fun capture(buffer: ByteBuffer) {
        val data = buffer.order(ByteOrder.nativeOrder()).asShortBuffer()
        // 3 分钟录音在最低 0.75 倍播放时会拉长至 4 分钟。背景仍严格限制到 3 分钟。
        val limit = if (profile == null) MAX_SAMPLES else MIX_RATE * 241
        val count = min(data.remaining(), limit - length)
        if (count > 0) {
            val chunk = ShortArray(count)
            data.get(chunk)
            length += count
            chunks.add(chunk)
        }
        buffer.position(buffer.limit())
        if (data.hasRemaining()) trimmed = true
    }

    /**
     * 用法：所有数据写完后调用，无参数。返回整段可播放的 PCM 及背景截取标志。
     * 最后一批采样必须先从变速器排出，避免人声尾音丢失。过长人声整句拒播，不把截断当成正常朗读。
     */
    fun finish(): Decoded {
        if (convert && !trimmed) {
            sonic.queueEndOfStream()
            capture(sonic.output)
        }
        sonic.reset()
        require(length > 0 && !(trimmed && profile != null))
        val data = ShortArray(length)
        var offset = 0
        for (part in chunks) {
            part.copyInto(data, offset)
            offset += part.size
        }
        chunks.clear()
        val samples = if (profile == null) data.copyOf(overlapLoop(data)) else data
        val clip = PcmClip(samples, profile != null)
        require(clip.level.rms > 0.0)
        return Decoded(clip, trimmed)
    }
}
