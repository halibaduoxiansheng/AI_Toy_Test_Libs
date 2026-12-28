package com.xdt.toytests

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.Locale

private const val MAX_RECORDING_BYTES = 32L * 1024 * 1024
private const val MAX_RECORDING_MS = 180_000

/** 仅携带内部错误标识，界面统一翻译，不记录设备、音频路径或原文。 */
private class RecordingProblem(val code: String) : Exception()

/** 用法：传入文档提供方的地址 uri、应用上下文 context 和新草稿 file。无返回值，流式限量复制，不申请长期读取权限。 */
private suspend fun importRecording(uri: Uri, context: Context, file: File) {
    require(uri.scheme == "content")
    requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
        file.outputStream().buffered().use { output ->
            val buffer = ByteArray(32 * 1024)
            var total = 0L
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                if (total > MAX_RECORDING_BYTES) throw RecordingProblem("size")
                output.write(buffer, 0, n)
            }
        }
    }
}

/** 用法：在后台传入录制或导入后的私有文件 file。无返回值，拒绝空文件、视频、非支持音轨和超过限制的时长。 */
private fun validateRecording(file: File) {
    if (file.length() > MAX_RECORDING_BYTES) throw RecordingProblem("size")
    require(file.length() > 0)
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(file.absolutePath)
        require(extractor.trackCount == 1)
        val format = extractor.getTrackFormat(0)
        val header = file.inputStream().use { input -> ByteArray(12).also { require(input.read(it) == it.size) } }
        // 扩展名是统一的 .audio，不能依赖文件名或由文档提供方声明的 MIME 类型。
        val signature = String(header, Charsets.ISO_8859_1)
        when (format.getString(MediaFormat.KEY_MIME)) {
            MediaFormat.MIMETYPE_AUDIO_MPEG -> Unit
            MediaFormat.MIMETYPE_AUDIO_RAW -> require(signature.startsWith("RIFF") && signature.endsWith("WAVE"))
            MediaFormat.MIMETYPE_AUDIO_AAC -> require(signature.substring(4, 8) == "ftyp")
            else -> throw RecordingProblem("format")
        }
        if (format.containsKey(MediaFormat.KEY_DURATION) && format.getLong(MediaFormat.KEY_DURATION) > MAX_RECORDING_MS * 1000L) {
            throw RecordingProblem("duration")
        }
        extractor.selectTrack(0)
        require(extractor.sampleTime >= 0)
    } finally {
        extractor.release()
    }
    // 试听也使用 MediaPlayer。先核实系统可以打开此文件，避免损坏的导入覆盖原录音。
    val probe = MediaPlayer()
    try {
        probe.setDataSource(file.absolutePath)
        probe.prepare()
        require(probe.duration > 0)
        if (probe.duration > MAX_RECORDING_MS) throw RecordingProblem("duration")
    } finally {
        probe.release()
    }
}

/**
 * 编辑页的一次录音会话。context 为应用上下文，scope 随界面释放，library 管理本地私有文件，
 * original 是已保存的映射，draft 是支持恢复的编辑副本。旧文件仅由持久化层在提交成功后回收。
 */
internal class RecordingDrafts(
    private val context: Context,
    private val scope: CoroutineScope,
    private val library: LocalRecordings,
    private val original: Map<String, String>,
    draft: MutableState<Map<String, String>>,
) {
    var entries by draft
        private set
    val changed get() = entries != original
    var recording by mutableStateOf(false)
        private set
    var working by mutableStateOf(false)
        private set
    var previewName by mutableStateOf("")
        private set
    val preview get() = previewName.isNotEmpty()
    var error by mutableStateOf("")
    val busy get() = recording || working
    var startedAt = 0L
        private set
    private var recorder: MediaRecorder? = null
    private var recordingFile: File? = null
    private var target = ""
    private var player: MediaPlayer? = null
    private var pending: Job? = null

    /** 用法：传入当前原话的录音键 key 和已验证的文件名 name；空值表示移除。无返回值，仅回收被替换的未提交草稿。 */
    fun replace(key: String, name: String?) {
        stopPreview()
        val previous = entries[key]
        entries = if (name == null) entries - key else entries + (key to name)
        if (previous != null && previous !in original.values && previous !in entries.values) {
            library.file(previous).delete()
        }
        error = ""
    }

    /**
     * 用法：插入或删除轮次时传入受影响且仍会与别轮重名的旧键 keys。无返回值。
     * 同一句话可能重复出现，不能让后一轮移位后误用前一轮的录音。只在草稿内暂时解除匹配，
     * 保留文件到用户确认保存或撤销编辑，沿用原先的失效确认与事务清理逻辑。
     */
    fun detach(keys: Set<String>) {
        if (keys.isEmpty()) return
        val next = entries.toMutableMap()
        for (key in keys) {
            val name = next.remove(key) ?: continue
            next["removed-$name"] = name
        }
        entries = next
    }

    /**
     * 用法：提交前传入通过题库校验的 item。返回仍与语言、轮次和原话一致的录音映射快照。
     * 排除被删或改写的轮次，但不在这里修改草稿。写入失败后仍可恢复原话、试听或重新保存。
     */
    fun submit(item: JSONObject): Map<String, String> {
        stopPreview()
        if (entries.isEmpty()) return emptyMap()
        val lang = item.getString("lang")
        val lines = item.getString("prompt").lines()
        val valid = lines.mapIndexedTo(mutableSetOf()) { turn, text -> recordingKey(lang, turn, text) }
        return entries.filterKeys { it in valid }
    }

    /**
     * 用法：保存时传入 submit 返回的映射 kept，删除整题时传空映射。
     * 返回无参、无返回值的清理动作，仅在题目与录音索引事务成功后调用，失败时直接丢弃此动作。
     * 已提交的旧文件交给持久化层统一回收。只捕获文件管理器和本次无效草稿名，不在后台读取界面状态。
     */
    fun cleanupAfterCommit(kept: Map<String, String>): () -> Unit {
        val obsolete = entries.values.toSet() - original.values.toSet() - kept.values.toSet()
        val files = library
        return {
            for (name in obsolete) {
                // 事务已提交，个别临时文件清理失败不能让界面误报保存失败或干扰其它草稿。
                runCatching { files.file(name).delete() }
            }
        }
    }

    /** 用法：明确放弃编辑时调用，无参数和返回值。销毁界面可能源于旋转或异步提交成功，不能把销毁等同于取消。 */
    fun discard() {
        pending?.cancel()
        release()
        for (name in entries.values - original.values.toSet()) library.file(name).delete()
        entries = original
    }

    /** 用法：从系统选择音频后传入 key 和 uri，或录音完成后传入 key 和文件 captured。无返回值，验证完成前保留原映射。 */
    fun attach(key: String, uri: Uri? = null, captured: File? = null) {
        stopPreview()
        error = ""
        working = true
        pending = scope.launch {
            var file = captured
            var accepted = false
            try {
                val name = withContext(Dispatchers.IO) {
                    val candidate = captured ?: library.draft().also { file = it }
                    if (uri != null) importRecording(uri, context, candidate)
                    validateRecording(candidate)
                    candidate.name
                }
                replace(key, name)
                accepted = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = (e as? RecordingProblem)?.code ?: if (uri == null) "short" else "format"
            } finally {
                if (!accepted) file?.delete()
                working = false
            }
        }
    }

    /** 用法：已获麦克风权限后传入当前轮次的 key。无返回值；仅写新建的 M4A 草稿，录制失败时原录音不变。 */
    @Suppress("DEPRECATION")
    fun start(key: String) {
        if (busy) return
        stopPreview()
        error = ""
        try {
            val file = library.draft()
            recordingFile = file
            target = key
            val mic = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
            recorder = mic
            mic.setAudioSource(MediaRecorder.AudioSource.MIC)
            mic.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mic.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mic.setAudioSamplingRate(44_100)
            mic.setAudioChannels(1)
            mic.setAudioEncodingBitRate(96_000)
            mic.setMaxDuration(MAX_RECORDING_MS)
            mic.setMaxFileSize(MAX_RECORDING_BYTES)
            mic.setOutputFile(file.absolutePath)
            mic.setOnErrorListener { current, _, _ ->
                if (current === recorder) {
                    finish(false)
                    error = "mic"
                }
            }
            mic.setOnInfoListener { current, what, _ ->
                if (current === recorder && (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED ||
                        what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED)
                ) finish(true)
            }
            mic.prepare()
            mic.start()
            startedAt = SystemClock.elapsedRealtime()
            recording = true
        } catch (_: Exception) {
            finish(false)
            error = "mic"
        }
    }

    /** 用法：停止录音时传入 keep，表示校验后保留或直接放弃。无返回值，先清除活动引用再释放硬件，忽略迟到的监听回调。 */
    fun finish(keep: Boolean) {
        val file = recordingFile
        val mic = recorder
        recordingFile = null
        recorder = null
        if (recording) runCatching { mic?.stop() }
        runCatching { mic?.release() }
        recording = false
        if (file != null && keep) attach(target, captured = file) else file?.delete()
    }

    /** 用法：传入当前录音的私有文件名 name 切换试听。无返回值，使用异步准备并核对播放器实例，避免切换后播放旧音频。 */
    fun togglePreview(name: String) {
        if (previewName == name) return stopPreview()
        if (busy) return
        stopPreview()
        error = ""
        try {
            val audio = MediaPlayer()
            player = audio
            previewName = name
            audio.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            audio.setOnPreparedListener {
                if (it === player) {
                    try {
                        it.start()
                    } catch (_: Exception) {
                        stopPreview()
                        error = "preview"
                    }
                }
            }
            audio.setOnCompletionListener { if (it === player) stopPreview() }
            audio.setOnErrorListener { current, _, _ ->
                if (current === player) {
                    stopPreview()
                    error = "preview"
                }
                true
            }
            audio.setDataSource(library.file(name).absolutePath)
            audio.prepareAsync()
        } catch (_: Exception) {
            stopPreview()
            error = "preview"
        }
    }

    /** 用法：换轮、改原文或离开界面时调用。无参数和返回值，停止并释放当前试听。 */
    fun stopPreview() {
        val old = player
        player = null
        previewName = ""
        runCatching { old?.release() }
    }

    /** 用法：切到后台或销毁编辑页时调用。无参数和返回值；立即关麦，保留已完成校验的录音草稿。 */
    fun release() {
        stopPreview()
        if (recording) {
            finish(false)
            error = "background"
        }
    }
}

/** 用法：在编辑页传入原题永久标识 uid，新题传空值。返回支持旋转恢复的逐轮草稿控制器，不保存硬件对象。 */
@Composable
internal fun rememberRecordingDrafts(uid: String?): RecordingDrafts {
    val app = LocalContext.current.applicationContext
    val owner = LocalActivity.current as ComponentActivity
    val scope = rememberCoroutineScope()
    val library = remember(app) { LocalRecordings(app) }
    val original = remember(uid) { if (uid == null) emptyMap() else library.entries(uid) }
    val entries = rememberSaveable(uid) { mutableStateOf(original.toMap()) }
    val state = remember(uid, scope) { RecordingDrafts(app, scope, library, original, entries) }
    DisposableEffect(owner, state) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) state.release()
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            state.release()
        }
    }
    return state
}

/** 用法：传入内部错误标识 code。返回双语提示，取消录音或导入失败均不覆盖原录音。 */
@Composable
private fun recordingMessage(code: String) = when (code) {
    "permission" -> tr("没有麦克风权限。请在系统设置中允许录音，或导入现有音频。", "Allow microphone access in Settings or import an audio file.")
    "size" -> tr("文件不能超过 32 MiB。", "Choose a file no larger than 32 MiB.")
    "duration" -> tr("每轮录音不能超过 3 分钟。", "Choose a clip up to 3 minutes long.")
    "short" -> tr("录音太短或未能保存，请重试。", "Recording too short or unavailable. Try again.")
    "mic" -> tr("无法录音，请检查麦克风是否被占用。", "Could not record. Check whether the microphone is in use.")
    "preview" -> tr("无法试听这段录音，请重新录制或导入。", "Could not play this clip. Record or import it again.")
    "background" -> tr("切到后台已停止录音，未完成的片段已丢弃。", "Recording stopped in the background. The unfinished clip was discarded.")
    else -> tr("无法读取音频，请选择可播放的 MP3、WAV 或 M4A 文件。", "Choose a playable MP3, WAV or M4A file.")
}

/** 用法：录音开始后传入控制器 state、从 1 开始的轮次 turn 及当前原话 prompt。无返回值，显示计时、结束和取消入口。 */
@Composable
private fun RecordingDialog(state: RecordingDrafts, turn: Int, prompt: String) {
    var elapsed by remember { mutableIntStateOf(0) }
    LaunchedEffect(state.startedAt) {
        while (state.recording) {
            val duration = SystemClock.elapsedRealtime() - state.startedAt
            elapsed = (duration / 1000).toInt()
            // 略早于硬件上限收尾，给 AAC 编码器留出最后一个音频帧的时间。
            if (duration >= MAX_RECORDING_MS - 500) {
                state.finish(true)
                break
            }
            delay(100)
        }
    }
    AlertDialog(
        onDismissRequest = {},
        icon = { Icon(Icons.Rounded.FiberManualRecord, null, tint = MaterialTheme.colorScheme.error) },
        title = { Text(tr("正在录制第 $turn 轮", "Recording turn $turn")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(String.format(Locale.ROOT, "%02d:%02d / 03:00", elapsed / 60, elapsed % 60),
                    style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.error)
                LinearProgressIndicator(progress = { elapsed / 180f }, modifier = Modifier.fillMaxWidth())
                Text(prompt, Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()))
            }
        },
        confirmButton = {
            Button(onClick = { state.finish(true) }) {
                Icon(Icons.Rounded.Stop, null)
                Text(tr("完成录音", "Finish"))
            }
        },
        dismissButton = { TextButton(onClick = { state.finish(false) }) { Text(tr("放弃本次", "Discard take")) } },
    )
}

/** 每个编辑页共享一对系统选择器，避免滚动时销毁某轮卡片导致权限或文档结果丢失。 */
internal class RecordingActions(
    val turn: Int,
    val waiting: Boolean,
    val record: (Int, String) -> Unit,
    val open: (Int, String) -> Unit,
    val preview: (Int, String) -> Unit,
    val remove: (Int, String) -> Unit,
)

/**
 * 用法：在编辑页传入录音草稿 state、题目语种 lang 及包含未填写轮次的 prompts。
 * 返回逐轮共用的操作入口。系统授权和选取文档返回时再次核对目标键，防止重建界面后写入其它轮次。
 */
@Composable
internal fun rememberRecordingActions(state: RecordingDrafts, lang: String, prompts: List<String>): RecordingActions {
    val context = LocalContext.current
    var selected by rememberSaveable { mutableIntStateOf(-1) }
    var target by rememberSaveable { mutableStateOf("") }
    var confirmRemoval by rememberSaveable { mutableStateOf("") }
    val prompt = prompts.getOrNull(selected).orEmpty().trim()
    val key = remember(lang, selected, prompt) { if (prompt.isBlank()) "" else recordingKey(lang, selected, prompt) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (target.isNotEmpty() && target == key && !state.busy) {
            if (granted) state.start(key) else state.error = "permission"
        }
        target = ""
    }
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && target.isNotEmpty() && target == key && !state.busy) state.attach(key, uri)
        target = ""
    }

    if (state.recording) RecordingDialog(state, selected + 1, prompt)
    if (confirmRemoval.isNotEmpty() && confirmRemoval == key) {
        AlertDialog(
            onDismissRequest = { confirmRemoval = "" },
            title = { Text(tr("移除本轮录音？", "Remove this recording?")) },
            text = { Text(tr("保存题目后生效，取消编辑会保留原录音。", "Save the question to apply this change. Discarding edits keeps the original clip.")) },
            confirmButton = {
                TextButton(onClick = { state.replace(key, null); confirmRemoval = "" }) {
                    Text(tr("移除", "Remove"), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmRemoval = "" }) { Text(tr("取消", "Cancel")) } },
        )
    }

    return RecordingActions(
        turn = selected,
        waiting = target.isNotEmpty(),
        record = { index, id ->
            selected = index
            state.stopPreview()
            state.error = ""
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                state.start(id)
            } else {
                target = id
                try {
                    permission.launch(Manifest.permission.RECORD_AUDIO)
                } catch (_: Exception) {
                    target = ""
                    state.error = "permission"
                }
            }
        },
        open = { index, id ->
            selected = index
            state.stopPreview()
            state.error = ""
            target = id
            try {
                choose.launch(arrayOf("audio/mpeg", "audio/wav", "audio/x-wav", "audio/wave", "audio/mp4", "audio/x-m4a", "audio/m4a"))
            } catch (_: Exception) {
                target = ""
                state.error = "format"
            }
        },
        preview = { index, name ->
            selected = index
            state.togglePreview(name)
        },
        remove = { index, id ->
            selected = index
            state.stopPreview()
            confirmRemoval = id
        },
    )
}

/**
 * 用法：放在每轮输入框下方。state 是录音草稿，actions 为共享入口，lang 为语种，index 从零开始，prompt 为该轮原文。
 * 无返回值。已保存与新录音使用相同的匹配规则，只在对应轮次显示试听、移除、读取进度和错误。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RecordingEditor(state: RecordingDrafts, actions: RecordingActions, lang: String, index: Int, prompt: String) {
    val id = remember(lang, index, prompt) { if (prompt.isBlank()) "" else recordingKey(lang, index, prompt) }
    val name = state.entries[id]
    val colors = MaterialTheme.colorScheme
    val ready = id.isNotBlank() && !state.busy && !actions.waiting
    val compact = PaddingValues(horizontal = 7.dp, vertical = 4.dp)
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        TextButton(onClick = { actions.record(index, id) }, enabled = ready, contentPadding = compact) {
            Icon(Icons.Rounded.Mic, null, Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text(if (name == null) tr("录音", "Record") else tr("重录", "Retake"))
        }
        TextButton(onClick = { actions.open(index, id) }, enabled = ready, contentPadding = compact) {
            Icon(Icons.Rounded.UploadFile, null, Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text(tr("导入", "Import"))
        }
        if (name != null) {
            val playing = state.previewName == name
            TextButton(onClick = { actions.preview(index, name) }, enabled = ready, contentPadding = compact) {
                Icon(if (playing) Icons.Rounded.Stop else Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (playing) tr("停止", "Stop") else tr("试听", "Preview"))
            }
            IconButton(onClick = { actions.remove(index, id) }, enabled = ready) {
                Icon(Icons.Rounded.DeleteOutline, tr("移除录音", "Remove recording"), tint = colors.error)
            }
        }
    }
    if (actions.turn == index) {
        if (state.working) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(tr("正在读取并检查音频…", "Checking audio…"), style = MaterialTheme.typography.bodySmall)
        }
        if (state.error.isNotEmpty()) Text(recordingMessage(state.error), color = colors.error, style = MaterialTheme.typography.bodySmall)
    }
}
