package com.xdt.toytests

import android.content.Context
import org.json.JSONObject

/** 每轮锁定的实播参数和插话计划。旧记录没有安静时长时，由启动窗口明确指定。 */
internal data class ReplayTurn(val condition: RunCondition, val timing: TimingPolicy, val quietMs: Int?, val manualInterrupt: Boolean)

/** 同一道题在不同条件下可出现多次，key 指向原始记录。problem 非空时只允许普通复测。 */
internal data class ReplayItem(val key: String, val uid: String, val turns: List<ReplayTurn>, val problem: String = "")

/** 用法：传入快照 data 和音量字段 field，返回校验过的音量。异常值交由调用方降级处理。 */
private fun replayLevel(data: JSONObject, field: String): Float {
    val level = (data.get(field) as Number).toFloat()
    require(level in 0f..1f)
    return level
}

/**
 * 用法：传入单轮播放数据 raw、实际语言 locale、题库 bank 和本机语音索引 catalog。
 * 返回历史插话配置。固定和随机延时均还原计划值，实际触发次数与延时由本次回话决定。
 */
private fun replayPolicy(raw: JSONObject, locale: String, bank: QuestionBank, catalog: JSONObject): TimingPolicy {
    val t = raw.optJSONObject("timing") ?: return TimingPolicy()
    val base = TimingPolicy(t.optInt("firstLimitMs").coerceAtLeast(0), t.optInt("replyLimitMs").coerceAtLeast(0))
    if (t.optInt("interruptCount") == 0) return base
    val policy = base.copy(
        interruptUid = t.getString("interruptUid"), interruptTurn = t.getInt("interruptTurn") - 1,
        delayMs = t.getInt("interruptDelayMs"), random = t.getBoolean("interruptRandom"),
        count = t.getInt("interruptCount"), speaker = t.getString("interruptSpeaker"),
        volume = replayLevel(t, "interruptVolume"),
    )
    require(policy.count in 1..5 && policy.delayMs in 200..30000 && policy.speaker in suiteVoices)
    require(t.getDouble("interruptCount") == policy.count.toDouble() &&
        t.getDouble("interruptDelayMs") == policy.delayMs.toDouble() &&
        t.getDouble("interruptTurn") == policy.interruptTurn + 1.0)
    val cue = bank.byId.getValue(policy.interruptUid)
    require(policy.interruptTurn in suiteLines(cue).indices)
    val line = resolveSpeech(catalog, cue, policy.interruptTurn, locale, policy.speaker)
    require(line.text.isNotBlank() && line.text == t.getString("interruptText"))
    return policy
}

/**
 * 用法：传入记录 record、现有题库 bank、语音索引 catalog 和本机录音可用性检查 hasRecording。
 * 返回按轮次对齐的复测配置或具体不可还原原因。只接受应用支持的场景和参数，绝不把导入字符串当文件路径。
 */
internal fun replayItem(
    record: JSONObject, bank: QuestionBank, catalog: JSONObject, hasRecording: (JSONObject, Int, String) -> Boolean,
): ReplayItem {
    val old = record.getJSONObject("q")
    val uid = old.getString("uid")
    val empty = ReplayItem(record.getString("key"), uid, emptyList())
    val q = bank.byId[uid] ?: return empty.copy(problem = "deleted")
    val lines = suiteLines(q)
    if (lines != suiteLines(old) || q.optString("lang") != old.optString("lang") || q.optString("region") != old.optString("region") ||
        q.optString("expected") != old.optString("expected")) return empty.copy(problem = "changed")
    return try {
        val nodes = operationsOf(q)
        if ((old.has("operations") || record.has("task")) && operationsOf(old) != nodes) return empty.copy(problem = "changed")
        val rows = record.optJSONArray("rounds")?.objects()?.takeIf { it.isNotEmpty() }
            ?: listOfNotNull(record.optJSONObject("playback"))
        if (rows.size != lines.size || comparisonKey(record) == null) return empty.copy(problem = "missing")
        val quiet = record.optJSONObject("task")?.optInt("quietMs")?.takeIf { it in 1000..5000 }
        val steps = rows.mapIndexed { i, raw ->
            require(raw.getInt("turn") == i + 1)
            val locale = raw.getString("locale")
            val voice = raw.getString("speaker")
            val speed = raw.getDouble("speed").toFloat()
            val scene = raw.getString("scene")
            require(locale != "auto" && locale in suiteLanguages && speed in suiteRates)
            require(voice in suiteVoices || voice == "own")
            require(scene in suiteScenes || scene == "custom")
            val speech = resolveSpeech(catalog, q, i, locale, voice)
            if (speech.text.isBlank() || speech.text != raw.getString("text")) return empty.copy(problem = "changed")
            if (voice == "own") {
                if (locale != defaultLocale(q) || !hasRecording(q, i, lines[i])) return empty.copy(problem = "own")
                require(raw.getString("source") == "recording")
            } else {
                val source = if (speech.asset == null) "tts" else "asset"
                if (raw.getString("source") != source) return empty.copy(problem = "changed")
            }
            val snr = if (scene == "quiet" || raw.isNull("snr")) null else raw.getInt("snr")
            require(snr == null || (snr in listOf(20, 10, 5, 0, -5) && raw.getDouble("snr") == snr.toDouble()))
            val noise = if (scene == "quiet" || snr != null) 0f else replayLevel(raw, "noise")
            val condition = RunCondition(locale, voice, speed, scene, replayLevel(raw, "speech"), noise, snr, 1)
            val timing = replayPolicy(raw, locale, bank, catalog)
            val live = nodes.firstOrNull { it.kind == "live" && it.turn == i + 1 }
            val manual = raw.optBoolean("manualInterrupt")
            if ((live != null && timing.interruptUid.isNotEmpty()) || (manual && live?.interrupt != true)) {
                return empty.copy(problem = "changed")
            }
            ReplayTurn(condition, timing, quiet, manual)
        }
        empty.copy(turns = steps)
    } catch (_: Exception) {
        empty.copy(problem = "missing")
    }
}

/**
 * 用法：后台传入应用上下文 context、题库 bank、待复测记录 rows 及可复用索引 index。
 * 返回逐项检查结果。恢复断点时再次核对文件，避免在文件被移走后改用合成音。
 */
internal fun checkReplays(
    context: Context, bank: QuestionBank, rows: List<JSONObject>, index: JSONObject? = null,
): List<ReplayItem> {
    val catalog = index ?: context.assets.open("voice/index.json").bufferedReader().use { JSONObject(it.readText()) }
    val recordings = LocalRecordings(context)
    return rows.map { row ->
        replayItem(row, bank, catalog) { q, indexInQuestion, prompt ->
            val key = recordingKey(q.getString("lang"), indexInQuestion, prompt)
            recordings.entries(q.getString("uid"))[key]?.let { recordings.file(it).isFile } == true
        }
    }
}
