package com.xdt.toytests

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.SystemClock
import androidx.annotation.MainThread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 用法：前台实测页持有一个实例，在获得录音权限且手机已自然播完问题后调用 start。
 * context 只取应用上下文。onEvent 在主线程接收标定、等待、回话、静音和最终结果，无返回值。
 * 只读取一帧所需的内存，原始声音不写文件、不上传，也不改变系统音量、音频路由或通话模式。
 */
internal class ReplyMonitor(context: Context, private val onEvent: (String) -> Unit) {
    private val app = context.applicationContext
    private val manager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val microphone = Mutex()
    private var task: Job? = null
    private var sequence = 0L

    /** 主线程可选回调，参数为本轮检测时间窗，仅提供时间，绝不传出麦克风样本。无返回值。 */
    var onWindow: ((ReplyWindow) -> Unit)? = null

    /**
     * 用法：主线程传入回话后连续安静的毫秒数 quietMs，省略时为 2 秒，无返回值。
     * 重复调用会取消上一轮。完成、超时、持续噪声或麦克风异常均先释放设备再通知，便于下一轮直接播放。
     */
    @MainThread
    fun start(quietMs: Int = 2_000) {
        if (!scope.isActive) return
        stop()
        val id = sequence
        val next = scope.launch(start = CoroutineStart.LAZY) {
            onEvent("calibrating")
            val result = try {
                // 取消后旧任务仍可能正在释放录音器。串行打开设备，防止快速停止重试时抢占同一个麦克风。
                microphone.withLock {
                    withContext(Dispatchers.IO) { listen(id, ReplyDetector(quietMs)) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 包括权限被撤回、设备被占用、不支持的采样格式和系统录音服务异常。
                "unavailable"
            }
            if (id == sequence && isActive) {
                task = null
                onEvent(result)
            }
        }
        task = next
        next.start()
    }

    /** 用法：手动停止、重播、切题、失焦或进入后台时在主线程调用。无参数，无返回值，可再次 start。 */
    @MainThread
    fun stop() {
        ++sequence
        task?.cancel()
        task = null
    }

    /** 用法：实测页永久销毁时在主线程调用。无参数，无返回值，此后不再接受启动请求。 */
    @MainThread
    fun close() {
        stop()
        onWindow = null
        scope.cancel()
    }

    /**
     * 用法：后台传入本轮序号 id 和检测器 detector，返回最终事件。中途状态只送给仍有效的一轮。
     * 使用非阻塞读取，部分设备暂停送帧时也能响应取消；超过 1.5 秒没有新采样则交回手动操作。
     */
    private suspend fun listen(id: Long, detector: ReplyDetector): String {
        val recorder = openRecorder() ?: return "unavailable"
        val effects = mutableListOf<AudioEffect>()
        val frame = ShortArray(ReplyDetector.FRAME_SAMPLES)
        try {
            val session = recorder.audioSessionId
            enableEffect(effects) { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(session) else null }
            enableEffect(effects) { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(session) else null }
            var filled = 0
            var frames = 0
            var origin = 0L
            var lastData = SystemClock.elapsedRealtime()
            val context = currentCoroutineContext()
            while (true) {
                context.ensureActive()
                val count = recorder.read(frame, filled, frame.size - filled, AudioRecord.READ_NON_BLOCKING)
                if (count < 0) return "unavailable"
                if (count == 0) {
                    if (SystemClock.elapsedRealtime() - lastData >= 1_500) return "unavailable"
                    delay(5)
                    continue
                }
                lastData = SystemClock.elapsedRealtime()
                filled += count
                if (filled < frame.size) continue
                filled = 0
                val event = detector.accept(frame)
                // 系统有时会给被静音的客户端持续送零。此时不能把一段全零输入当作玩具已经回答完毕。
                if ((frames % 10 == 0 || event != null) && blocked(recorder)) return "unavailable"
                if (frames++ == 0) origin = lastData - ReplyDetector.FRAME_MS
                if (event == "waiting") origin = captureOrigin(recorder, origin)
                val ended = event != null && event !in listOf("waiting", "speaking", "silence")
                // 等待时每 100 毫秒刷新数字。说话时逐帧核对是否仍有声，不能在已安静的间隙发起打断。
                if (event != null || frames % 5 == 0 || detector.state == "speaking") {
                    val window = detector.window(origin)
                    withContext(Dispatchers.Main.immediate) {
                        if (id == sequence && isActive) {
                            if (event != null && !ended) onEvent(event)
                            if (id == sequence && isActive) onWindow?.invoke(window)
                        }
                    }
                }
                if (ended) return requireNotNull(event)
            }
        } finally {
            frame.fill(0)
            runCatching { recorder.stop() }
            effects.forEach { effect -> runCatching { effect.release() } }
            runCatching { recorder.release() }
        }
    }

    /**
     * 用法：标定后传入正在工作的 recorder 与第一帧读到时反推的 fallback 毫秒数。
     * 返回采集起点，优先用系统硬件时间戳校正排队误差，缺失、异常或时基不符时保留读帧估算。
     */
    private fun captureOrigin(recorder: AudioRecord, fallback: Long): Long {
        val stamp = AudioTimestamp()
        val status = runCatching { recorder.getTimestamp(stamp, AudioTimestamp.TIMEBASE_BOOTTIME) }.getOrNull()
        if (status != AudioRecord.SUCCESS || stamp.framePosition <= 0L) return fallback
        val start = stamp.nanoTime / 1_000_000L - stamp.framePosition * 1000L / ReplyDetector.RATE
        return if (start in (fallback - 1_000)..(fallback + 40)) start else fallback
    }

    /** 用法：传入正在使用的 recorder。返回权限、系统麦克风静音或其他应用抢占是否阻止本轮采集。 */
    private fun blocked(recorder: AudioRecord): Boolean =
        app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ||
            manager.isMicrophoneMute || recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING ||
            (Build.VERSION.SDK_INT >= 29 && recorder.activeRecordingConfiguration?.isClientSilenced == true)

    /**
     * 用法：在后台调用，无参数。返回已经启动的单声道录音器，不可用时返回 null。
     * 优先采用有语音预处理的通信输入，厂商不支持时回退普通麦克风。每次尝试失败均先释放旧实例。
     */
    private suspend fun openRecorder(): AudioRecord? {
        if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ||
            manager.isMicrophoneMute
        ) return null
        val channel = AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minimum = AudioRecord.getMinBufferSize(ReplyDetector.RATE, channel, encoding)
        if (minimum <= 0) return null
        val size = maxOf(minimum, ReplyDetector.FRAME_SAMPLES * 2 * 8)
        for (source in intArrayOf(MediaRecorder.AudioSource.VOICE_COMMUNICATION, MediaRecorder.AudioSource.MIC)) {
            currentCoroutineContext().ensureActive()
            var recorder: AudioRecord? = null
            try {
                recorder = AudioRecord(source, ReplyDetector.RATE, channel, encoding, size)
                check(recorder.state == AudioRecord.STATE_INITIALIZED)
                recorder.startRecording()
                check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                return recorder
            } catch (e: Exception) {
                runCatching { recorder?.release() }
                if (e is SecurityException) throw e
            }
        }
        return null
    }

    /**
     * 用法：传入保存本轮效果器的 effects 和创建方法 create，无返回值。
     * 回声消除和降噪效果依手机硬件而定，缺少其中一项时仍继续进行底噪标定。
     */
    private fun enableEffect(effects: MutableList<AudioEffect>, create: () -> AudioEffect?) {
        val effect = runCatching { create() }.getOrNull() ?: return
        effects.add(effect)
        runCatching { effect.setEnabled(true) }
    }
}
