package com.xdt.toytests

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** 用法：传入语种代码 code。返回本机显示语言下的名称，同时供记录详情使用。 */
@Composable
internal fun localeLabel(code: String): String = when (code) {
    "auto" -> tr("跟随题目", "Match question")
    "zh-CN" -> tr("普通话", "Mandarin")
    "zh-HK" -> tr("粤语", "Cantonese")
    "en-US" -> tr("美式英语", "English (US)")
    "en-GB" -> tr("英式英语", "English (UK)")
    "en-AU" -> tr("澳式英语", "English (AU)")
    else -> code
}

/** 用法：传入说话人代码 code。返回对应标签，未知扩展值按原样显示。 */
@Composable
internal fun speakerLabel(code: String): String = when (code) {
    "own" -> tr("我的录音", "My recording")
    "female" -> tr("成年女声", "Woman")
    "male" -> tr("成年男声", "Man")
    "boy" -> tr("男孩", "Boy")
    "girl" -> tr("女孩", "Girl")
    "senior" -> tr("老年人", "Senior")
    "soft" -> tr("轻声", "Soft")
    "fast" -> tr("快语速", "Fast")
    else -> code
}

/** 用法：传入场景代码 code。返回与网页导出含义一致的场景名称。 */
@Composable
internal fun sceneLabel(code: String): String = when (code) {
    "quiet" -> tr("安静", "Quiet")
    "city" -> tr("嘈杂市区", "Busy street")
    "mall" -> tr("商场", "Shopping mall")
    "cafe" -> tr("餐厅", "Restaurant")
    "metro" -> tr("地铁", "Subway")
    "school" -> tr("教学楼走廊", "School hallway")
    "home" -> tr("家庭客厅", "Living room")
    "rain" -> tr("风雨", "Wind and rain")
    "crowd" -> tr("多人交谈", "Group chatter")
    "park" -> tr("公园", "Park")
    "shore" -> tr("海边", "Seashore")
    "office" -> tr("办公室", "Office")
    "construction" -> tr("建筑工地", "Construction")
    "car" -> tr("车内", "Car interior")
    "market" -> tr("超市", "Supermarket")
    "kitchen" -> tr("厨房", "Kitchen")
    "station" -> tr("车站", "Train station")
    "fan" -> tr("风扇空调", "Fan and AC")
    "custom" -> tr("本地音频", "Local audio")
    else -> code
}

/** 用法：传入引擎提示代码 code，返回面向测试人员的处理建议。 */
@Composable
private fun audioHint(code: String): String = when (code) {
    "tts_missing", "tts_language" -> tr("请在系统文字转语音设置中安装该语言的离线语音包。",
        "Install this language’s offline voice in Android text-to-speech settings.")
    "tts_failed" -> tr("本机语音合成失败，请检查系统语音包和话术长度。", "Check the offline voice and prompt length.")
    "noise_decode" -> tr("背景音无法读取，请重新选择 MP3 或 WAV。", "Choose another MP3 or WAV file.")
    "noise_limit" -> tr("此音频无法直接读取，请选择 128 MB 以内的文件。", "Choose a file under 128 MB for this source.")
    "noise_trimmed" -> tr("仅循环播放前 3 分钟。", "Looping the first 3 minutes.")
    "audio_focus", "focus_lost" -> tr("其他应用正在使用音频，请稍后重试。", "Audio is in use. Try again later.")
    "audio_output" -> tr("无法打开音频输出，请检查播放设备。", "Check the audio output device.")
    else -> tr("语音无法播放，请重试或切换音色。", "Try playing again or choose another voice.")
}

/** 用法：传入图标 icon、当前值 text、按钮修饰 modifier 和打开选项的 onClick。无返回值。 */
@Composable
private fun Selector(icon: ImageVector, text: String, modifier: Modifier, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = modifier, shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(.58f)) {
        Row(Modifier.heightIn(min = 46.dp).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Rounded.ExpandMore, null, Modifier.size(16.dp))
        }
    }
}

/**
 * 用法：传入标题 title、当前值 level、是否自动 auto、拖动回调 change 和松手回调 finish。
 * 无返回值。滑杆本身不缓存数值，百分比和混音器始终使用同一份状态。
 */
@Composable
private fun LiveVolume(title: String, level: Float, auto: Boolean, change: (Float) -> Unit, finish: () -> Unit) {
    val accent = if (auto) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.width(if (LocalEnglish.current) 74.dp else 54.dp), style = MaterialTheme.typography.labelLarge)
        Slider(
            value = level, onValueChange = { change((it * 100).roundToInt() / 100f) }, onValueChangeFinished = finish,
            modifier = Modifier.weight(1f).semantics { contentDescription = title },
            colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent,
                inactiveTrackColor = accent.copy(.15f)),
        )
        Text(if (auto) tr("自动", "Auto") else "${(level * 100).roundToInt()}%", Modifier.width(46.dp),
            textAlign = TextAlign.End, color = accent, style = MaterialTheme.typography.labelLarge)
    }
}

/**
 * 用法：实测提词卡传入 reader、当前话术 line、题面 original 和当前显示的对照 translation，onStop 用于退出自动计划，originalLocale 为存在本机录音时的题目原始语种。
 * 无返回值。语言、音色和场景在底部面板切换。两条滑杆留在播放器上，试听时直接修改。
 */
@Composable
internal fun PlayerCard(reader: Reader, line: SpeechLine?, original: String, translation: String?, onStop: () -> Unit, originalLocale: String?) {
    var sheet by remember { mutableStateOf("") }
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) reader.selectScene("custom", uri)
    }
    val speaking = reader.state == "playing"
    val paused = reader.state == "paused"
    val loading = reader.state == "loading" || line == null
    val bg = reader.scene != "quiet"
    val hasText = !line?.text.isNullOrBlank()
    val playingBackground = reader.background != "bg_idle"
    val ratio = reader.snr
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (originalLocale != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = line?.recording != null, onClick = {
                    onStop()
                    reader.useRecording(true)
                    reader.configure(locale = "auto")
                }, label = { Text(tr("我的录音", "My recording")) }, leadingIcon = {
                    Icon(Icons.Rounded.Mic, null, Modifier.size(17.dp))
                })
                FilterChip(selected = line?.recording == null, onClick = {
                    onStop()
                    reader.useRecording(false)
                }, label = { Text(tr("合成语音", "Synthesized")) })
            }
        }
        if (line != null && !hasText) {
            Text(tr("该语种还没有逐轮话术，请点右上角编辑补充。", "Edit this question to add prompts for this language."),
                color = colors.error, style = MaterialTheme.typography.bodySmall)
        } else if (line != null && line.text != original && line.text != translation) {
            Text(line.text, color = colors.primary, style = MaterialTheme.typography.bodyLarge)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(onClick = {
                if (paused || speaking) reader.togglePause() else line?.let(reader::play)
            }, enabled = hasText && !loading, modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 10.dp)) {
                if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else Icon(if (speaking) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null)
                Spacer(Modifier.width(6.dp))
                Text(when {
                    loading -> tr("准备中", "Loading")
                    speaking -> tr("暂停", "Pause")
                    paused -> tr("继续", "Resume")
                    else -> tr("播放", "Play")
                })
            }
            FilledTonalIconButton(onClick = { line?.let(reader::play) }, enabled = hasText && !loading) {
                Icon(Icons.Rounded.Replay, tr("从头重播", "Replay"))
            }
            FilledTonalIconButton(onClick = { reader.stop(); onStop() }, enabled = reader.state != "idle" || playingBackground) {
                Icon(Icons.Rounded.Stop, tr("停止全部声音", "Stop all audio"))
            }
            TextButton(onClick = { sheet = "speed" }, contentPadding = PaddingValues(4.dp)) { Text("${reader.speed}×") }
        }
        LinearProgressIndicator(progress = { reader.progress.coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().height(4.dp), trackColor = colors.primary.copy(.12f))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Selector(Icons.Rounded.Language, localeLabel(line?.locale ?: reader.language), Modifier.weight(1.08f)) { sheet = "locale" }
            Selector(Icons.Rounded.RecordVoiceOver, if (line?.recording == null) speakerLabel(reader.speaker) else tr("切换音色", "Voice style"),
                Modifier.weight(1f)) { sheet = "speaker" }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val scene = sceneLabel(reader.scene)
            Selector(Icons.Rounded.GraphicEq, if (bg) scene else tr("背景音 · 安静", "Background · Quiet"),
                Modifier.weight(1f)) { sheet = "scene" }
            if (bg) {
                IconButton(onClick = { if (playingBackground) reader.selectScene("quiet") else reader.startNoise() }) {
                    if (reader.background == "bg_loading") CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else if (playingBackground) Icon(Icons.Rounded.Close, tr("关闭背景音", "Turn off background"))
                    else Icon(Icons.AutoMirrored.Rounded.VolumeUp, tr("试听背景音", "Preview background"))
                }
                TextButton(onClick = { sheet = "snr" }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Text(if (ratio == null) tr("手动 ▾", "Manual ▾") else "$ratio dB ▾")
                }
            }
        }
        if (bg) {
            Column {
                LiveVolume(tr("主音", "Speech"), reader.speech, false, { reader.mix(voice = it) }, reader::persist)
                LiveVolume(tr("背景音", "Noise"), reader.noise, ratio != null, { reader.mix(bed = it, ratio = null) }, reader::persist)
                if (ratio != null) Text(tr("按信噪比自动混音，拖动背景音切回手动。", "Drag Noise to return to manual mixing."),
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        } else {
            LiveVolume(tr("主音", "Speech"), reader.speech, false, { reader.mix(voice = it) }, reader::persist)
        }
        if (reader.error.isNotEmpty()) Text(audioHint(reader.error), color = colors.error, style = MaterialTheme.typography.bodySmall)
        if (line != null && hasText && line.asset == null && line.recording == null) Text(tr("使用本机离线语音", "Using device TTS"),
            style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
    }

    if (sheet.isNotEmpty()) {
        PlayerOptions(sheet, reader, { sheet = "" }, onStop) {
            choose.launch(arrayOf("audio/mpeg", "audio/wav", "audio/x-wav", "audio/wave"))
        }
    }
}

/** 用法：传入待选值 keys、当前值 active、标签 label、回调 select。无返回值。窄屏和放大字体时自动换行。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Options(keys: List<String>, active: String, label: @Composable (String) -> String, select: (String) -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (key in keys) {
            FilterChip(selected = key == active, onClick = { select(key) }, label = { Text(label(key)) },
                leadingIcon = if (key == active) { { Icon(Icons.Rounded.Check, null, Modifier.size(16.dp)) } } else null)
        }
    }
}

/** 用法：传入面板名称 page、控制器 reader、关闭回调 dismiss、关闭自动模式回调 onStop 与文档选择器 openFile。无返回值。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerOptions(page: String, reader: Reader, dismiss: () -> Unit, onStop: () -> Unit, openFile: () -> Unit) {
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(when (page) {
                "locale" -> tr("朗读语言", "Voice language")
                "speaker" -> tr("说话人音色", "Voice and style")
                "speed" -> tr("播放速度", "Playback speed")
                "snr" -> tr("目标信噪比", "Target signal-to-noise ratio")
                else -> tr("背景音场景", "Background scene")
            }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            when (page) {
                "locale" -> Options(listOf("auto", "zh-CN", "zh-HK", "en-US", "en-GB", "en-AU"),
                    reader.language, { localeLabel(it) }) { onStop(); reader.configure(locale = it); dismiss() }
                "speaker" -> {
                    Options(listOf("female", "male", "boy", "girl", "senior", "soft", "fast"),
                        reader.speaker, { speakerLabel(it) }) { onStop(); reader.useRecording(false); reader.configure(voice = it); dismiss() }
                    Text(tr("男孩、女孩、老年人、轻声和快语速由成人音色调整模拟。",
                        "Child, senior, soft and fast voices are simulated from adult voices."),
                        style = MaterialTheme.typography.bodySmall)
                }
                "speed" -> Options(listOf("0.75", "0.9", "1.0", "1.1", "1.25", "1.5"),
                    reader.speed.toString(), { "$it×" }) { onStop(); reader.configure(rate = it.toFloat()); dismiss() }
                "snr" -> {
                    Options(listOf("manual", "20", "10", "5", "0", "-5"), reader.snr?.toString() ?: "manual",
                        { if (it == "manual") tr("手动", "Manual") else "$it dB" }) {
                        reader.mix(ratio = it.toIntOrNull())
                        reader.persist()
                        dismiss()
                    }
                    Text(tr("数值越低，背景音相对越强。目标按数字信号估算，实际声压受扬声器和距离影响。",
                        "Lower values mean louder noise relative to speech. These are digital targets, not measured sound levels."),
                        style = MaterialTheme.typography.bodyMedium)
                }
                else -> {
                    val groups = listOf(
                        "" to listOf("quiet", "custom"),
                        tr("街道与交通", "Street and transit") to listOf("city", "car", "metro", "station", "construction"),
                        tr("公共空间", "Shared spaces") to listOf("mall", "market", "cafe", "school", "office", "crowd"),
                        tr("室内与自然", "Home and nature") to listOf("home", "kitchen", "fan", "park", "shore", "rain"),
                    )
                    for ((heading, scenes) in groups) {
                        if (heading.isNotEmpty()) Text(heading, style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary)
                        Options(scenes, reader.scene, { sceneLabel(it) }) {
                            dismiss()
                            if (it == "custom") openFile() else reader.selectScene(it)
                        }
                    }
                    Text(tr("选择后立即循环试听。本地音频支持 MP3、WAV。", "Loops immediately. Local files can be MP3 or WAV."),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
