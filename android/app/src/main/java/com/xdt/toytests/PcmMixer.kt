package com.xdt.toytests

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

// 人声与背景统一为 24 kHz、单声道、有符号 16 位。离线题、系统合成和文档音频共用同一条输出通路。
internal const val MIX_RATE = 24_000

/** 语速与音高分开调整。level 是角色的相对响度，播放器的音量滑杆在其基础上生效。 */
internal data class VoiceProfile(val speed: Float, val pitch: Float, val level: Float)

/**
 * 用法：解码前调用。speaker 是播放面板的说话人代码，speed 是用户选择的倍速。
 * 返回值：独立的时间伸缩、音高和增益参数。男孩、老人基于男声素材，女孩、轻声、快速基于女声素材。
 */
internal fun voiceProfile(speaker: String, speed: Float): VoiceProfile {
    val rate = speed.coerceIn(.75f, 1.5f)
    return when (speaker) {
        "boy" -> VoiceProfile(rate * 1.07f, 1.35f, 1f)
        "girl" -> VoiceProfile(rate * 1.08f, 1.23f, 1f)
        "senior" -> VoiceProfile(rate * .84f, .90f, 1f)
        "soft" -> VoiceProfile(rate * .94f, .98f, .50f)
        "fast" -> VoiceProfile(rate * 1.32f, 1f, 1f)
        else -> VoiceProfile(rate, 1f, 1f)
    }
}

/** rms 与 peak 都使用 PCM 原始幅值单位，避免左右声道混合及取样率转换造成参考不一致。 */
internal data class PcmLevel(val rms: Double, val peak: Double)

/**
 * 用法：解码完成后在工作线程计算一次，samples 为单声道 PCM，speech 指示是否按人声活动帧计量。
 * 返回值：有效值及整段绝对峰值。人声以 20 ms 为一帧，排除低于最响帧 40 dB 的停顿，背景包含所有帧。
 */
internal fun measurePcm(samples: ShortArray, speech: Boolean): PcmLevel {
    require(samples.isNotEmpty())
    val size = MIX_RATE / 50
    val energies = DoubleArray((samples.size + size - 1) / size)
    var peak = 0
    var loudest = 0.0
    for (frame in energies.indices) {
        val start = frame * size
        val end = min(samples.size, start + size)
        var energy = 0.0
        for (i in start until end) {
            val sample = samples[i].toInt()
            peak = max(peak, abs(sample))
            energy += sample.toDouble() * sample
        }
        energies[frame] = energy
        loudest = max(loudest, energy / (end - start))
    }
    val threshold = if (speech) loudest / 10_000.0 else 0.0
    var total = 0.0
    var length = 0
    for (frame in energies.indices) {
        val count = min(size, samples.size - frame * size)
        if (energies[frame] >= threshold * count) {
            length += count
            total += energies[frame]
        }
    }
    return PcmLevel(sqrt(total / max(1, length)), peak.toDouble())
}

/**
 * 用法：将待循环的背景 samples 交给本函数，原数组会就地改写，不再用于其它场合。
 * 返回值：拼接后有效采样数。首尾重叠最多 40 ms，先播放原尾部再渐入开头，跨周期不跳变。
 */
internal fun overlapLoop(samples: ShortArray): Int {
    val overlap = min(samples.size / 4, MIX_RATE / 25)
    if (overlap < 2) return samples.size
    val start = samples.size - overlap
    for (i in 0 until overlap) {
        val share = i.toDouble() / (overlap - 1)
        samples[i] = ((1.0 - share) * samples[start + i] + share * samples[i]).roundToInt().toShort()
    }
    return start
}

/** samples 是后续只读的播放采样，level 是同一段采样的统计结果。 */
internal class PcmClip(val samples: ShortArray, speech: Boolean) {
    val level = measurePcm(samples, speech)
}

/** 两路实际乘数，含同倍率防削波衰减。 */
internal data class PcmGains(val speech: Double, val noise: Double)

/**
 * 用法：切换素材或音量时调用。voice、background 为测得的两路电平，speech、noise 是 0 到 1 的相对音量；
 * snr 为目标分贝数，空值表示手动模式。固定信噪比时仅从人声推算噪声音量，不重复应用背景滑杆。
 * 返回值：预留 2% 峰值余量的两路增益。声压受手机扬声器和距离影响，此处只控制数字混音。
 */
internal fun mixGains(
    voice: PcmLevel,
    background: PcmLevel?,
    speech: Float,
    noise: Float,
    snr: Int?,
): PcmGains {
    val spoken = speech.coerceIn(0f, 1f).toDouble()
    val bed = when {
        background == null || background.rms == 0.0 -> 0.0
        snr == null -> noise.coerceIn(0f, 1f).toDouble()
        else -> spoken * voice.rms / (background.rms * 10.0.pow(snr / 20.0))
    }
    val bound = spoken * voice.peak + bed * (background?.peak ?: 0.0)
    val scale = min(1.0, .98 * Short.MAX_VALUE / max(1.0, bound))
    return PcmGains(spoken * scale, bed * scale)
}

/** count 是本次应写的样本数；ended 是本段恰好播完的人声序号，零表示没有结束事件。 */
internal data class MixBlock(val count: Int, val ended: Long)

/** 混音线程当前的只读进度。位置以 PCM 样本计，圈数仅在背景回卷时递增。 */
internal data class MixPosition(
    val token: Long,
    val speechFrames: Int,
    val noiseFrames: Int,
    val noiseLength: Int,
    val loops: Long,
    val speechGain: Double,
    val noiseGain: Double,
)

/**
 * 两路单声道混音器。界面线程只原子切换素材和控制项，音频线程每次生成一小块采样。
 * 不在锁内解码或访问设备。无人声时背景独立前进，暂停和停止不会把背景重置到起点。
 */
internal class PcmMixer {
    private var voice: PcmClip? = null
    private var noise: PcmClip? = null
    private var voiceIndex = 0
    private var noiseIndex = 0
    private var loops = 0L
    private var token = 0L
    private var paused = false
    private var speechVolume = 1f
    private var noiseVolume = .35f
    private var snr: Int? = null
    private var profileLevel = 1f
    // 人声尚未开始时仅用于背景预听。第一句开始即改用实测电平，句末保持该值避免背景突然变响。
    private var reference = PcmLevel(3200.0, 28_000.0)
    private var gains = PcmGains(1.0, 0.0)
    private var speechGain = gains.speech
    private var noiseGain = gains.noise
    private var rampLeft = 0

    /**
     * 用法：持锁更新配置时调用。smooth 为真时在 10 ms 内同时渐变两路音量，避免滑动时阶跃杂音。
     * 无返回值。加载另一段素材时必须立即采用新素材的峰值限制，避免沿用上一段的高增益造成削波。
     */
    private fun refresh(smooth: Boolean = false) {
        val target = mixGains(reference, noise?.level, speechVolume * profileLevel, noiseVolume, snr)
        if (smooth && gains == target) return
        gains = target
        rampLeft = if (smooth && (voiceIndex > 0 || noiseIndex > 0 || loops > 0)) MIX_RATE / 100 else 0
        if (rampLeft == 0) {
            speechGain = gains.speech
            noiseGain = gains.noise
        }
    }

    /** 用法：传入 clip 替换人声，从头开始。id 是本次播放序号，level 是说话人增益。无返回值。 */
    @Synchronized
    fun start(clip: PcmClip, id: Long, level: Float) {
        voice = clip
        reference = clip.level
        profileLevel = level
        token = id
        voiceIndex = 0
        paused = false
        refresh()
    }

    /** 用法：传入新背景 clip 从头开始，空值关闭背景。无返回值，不会改变朗读进度。 */
    @Synchronized
    fun background(clip: PcmClip?) {
        noise = clip
        noiseIndex = 0
        loops = 0L
        refresh()
    }

    /** 用法：传入人声 speech、背景 noise 的相对音量和可空目标分贝 snr。无返回值。 */
    @Synchronized
    fun levels(speech: Float, noise: Float, snr: Int?) {
        speechVolume = speech.coerceIn(0f, 1f)
        noiseVolume = noise.coerceIn(0f, 1f)
        this.snr = snr
        refresh(smooth = true)
    }

    /** 用法：paused 为真时冻结人声读取位置，为假时从原处继续。无返回值。 */
    @Synchronized
    fun pause(paused: Boolean) {
        this.paused = paused
    }

    /** 用法：结束当前话术时调用。无参数，无返回值，保留背景及其响度。 */
    @Synchronized
    fun stop() {
        voice = null
        voiceIndex = 0
        paused = false
    }

    /** 用法：音频输出线程结束或恢复朗读时调用。无参数，返回是否还有待播放的采样。 */
    @Synchronized
    fun audible(): Boolean = noise != null || (!paused && voice != null)

    /** 用法：定期读取，不传参数。返回同一时刻的解码进度和实际应用的增益，未扣除输出设备排队长度。 */
    @Synchronized
    fun position() = MixPosition(token, voiceIndex, noiseIndex, noise?.samples?.size ?: 0, loops, speechGain, noiseGain)

    /**
     * 用法：音频线程传入可复用的输出缓冲 out。暂停时只推进背景；读到背景末尾时回卷。
     * 返回值：输出的有效样本数及本块触发的结束序号。没有音源时返回零，不向系统持续灌静音。
     */
    @Synchronized
    fun render(out: ShortArray): MixBlock {
        val spoken = if (paused) null else voice?.samples
        val bed = noise?.samples
        val count = when {
            bed != null -> out.size
            spoken != null -> min(out.size, spoken.size - voiceIndex)
            else -> 0
        }
        for (i in 0 until count) {
            if (rampLeft > 0) {
                // 使用正在输出的倍率作为下一次调节的起点，快速连续滑动也不跳回上一次设定值。
                speechGain += (gains.speech - speechGain) / rampLeft
                noiseGain += (gains.noise - noiseGain) / rampLeft
                rampLeft--
            }
            var sample = 0.0
            if (spoken != null && voiceIndex < spoken.size) sample += spoken[voiceIndex++] * speechGain
            if (bed != null) {
                sample += bed[noiseIndex++] * noiseGain
                if (noiseIndex == bed.size) {
                    noiseIndex = 0
                    loops++
                }
            }
            out[i] = sample.roundToInt().coerceIn(-32768, 32767).toShort()
        }
        if (spoken != null && voiceIndex == spoken.size) {
            voice = null
            return MixBlock(count, token)
        }
        return MixBlock(count, 0)
    }
}
