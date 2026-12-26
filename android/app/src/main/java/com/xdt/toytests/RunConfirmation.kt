package com.xdt.toytests

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** 用法：传入具体播放条件 c。返回包含重复序号的双语标签，实测与集中判定共用。 */
@Composable
internal fun conditionLabel(c: RunCondition): String =
    listOf(tr("第 ${c.repeat} 次", "Run ${c.repeat}"), localeLabel(c.locale), speakerLabel(c.speaker),
        "${c.speed}×", sceneLabel(c.scene)).joinToString(" · ")

/**
 * 用法：在后台传入上下文 context、当前题库 bank、只读语音索引 catalog 和即将执行的方案 suite。
 * 返回首个缺失条件的题号和轮次，全部具备时返回空。只核对不同语种，不为每个语速和重复次数重复查文件。
 */
internal fun missingResource(context: Context, bank: QuestionBank, catalog: JSONObject, suite: TestSuite): String? {
    val recordings = LocalRecordings(context)
    val policy = suite.timing
    val cue = bank.byId[policy.interruptUid]
    for (uid in suite.ids) {
        val q = bank.byId[uid] ?: return uid
        val lines = suiteLines(q)
        if ("own" in suite.speakers) {
            val names = recordings.entries(uid)
            for ((index, text) in lines.withIndex()) {
                val name = names[recordingKey(q.getString("lang"), index, text)]
                if (name == null || !recordings.file(name).isFile) return "${recordCode(q)} · #${index + 1}"
            }
        }
        for (language in suite.locales) {
            val locale = if (language == "auto") defaultLocale(q) else language
            for (index in lines.indices) {
                if (resolveSpeech(catalog, q, index, locale, "female").text.isBlank()) {
                    return "${recordCode(q)} · #${index + 1} · $locale"
                }
            }
            if (cue != null && suite.mode != AdvanceMode.MANUAL &&
                resolveSpeech(catalog, cue, policy.interruptTurn, locale, policy.speaker).text.isBlank()) {
                return "${recordCode(cue)} · #${policy.interruptTurn + 1} · $locale"
            }
        }
    }
    return null
}

/** 用法：传入 bank、待执行方案 suite、取消 dismiss 与开始 begin 回调。无返回值，用户确认前不打开话筒。 */
@Composable
internal fun ConfirmSuite(bank: QuestionBank, suite: TestSuite, dismiss: () -> Unit, begin: (JSONObject) -> Unit) {
    val catalog = rememberSpeechIndex()
    val context = LocalContext.current.applicationContext
    val error = suiteProblem(bank, suite)
    var batch by rememberSaveable { mutableStateOf(bank.environment.optString("batch")) }
    var firmware by rememberSaveable { mutableStateOf(bank.environment.optString("firmware")) }
    val missing by produceState<String?>(null, bank, suite, catalog) {
        if (error == null && catalog != null) {
            value = withContext(Dispatchers.IO) { missingResource(context, bank, catalog, suite).orEmpty() }
        }
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(suite.name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(tr("${suite.ids.size} 题 × ${suite.combinations} 组条件 × ${suite.repeats} 次，共 ${suite.total} 项",
                    "${suite.ids.size} questions × ${suite.combinations} conditions × ${suite.repeats} runs · ${suite.total} items"))
                OutlinedTextField(batch, { batch = it.take(120) }, label = { Text(tr("批次", "Batch")) }, singleLine = true)
                OutlinedTextField(firmware, { firmware = it.take(120) }, label = { Text(tr("固件版本", "Firmware")) }, singleLine = true)
                Text(when (suite.mode) {
                    AdvanceMode.MANUAL -> tr("手动播放与判定。", "Play and grade manually.")
                    AdvanceMode.QUESTION -> tr("自动换轮，每题结束后人工判定。", "Automatic turns. Grade after each question.")
                    AdvanceMode.LIST -> tr("自动切换所有题次，最后集中人工判定。", "Automatic playback. Grade all items at the end.")
                })
                if (suite.mode != AdvanceMode.MANUAL) {
                    Text(tr("每轮播完后使用麦克风，回话后安静 ${suite.quietMs / 1000} 秒推进。只在本机检测声音，不保存录音。请先完成准备，危险情境仅做模拟。",
                        "The mic listens after playback. Advance after a reply and ${suite.quietMs / 1000} s of silence. Detection stays on this device with no recording. Simulate dangerous situations only."),
                        style = MaterialTheme.typography.bodySmall)
                }
                when {
                    error != null -> Text(error, color = MaterialTheme.colorScheme.error)
                    missing == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    !missing.isNullOrEmpty() -> Text(tr("$missing 缺少对应话术或本机录音，请先补齐。",
                        "$missing needs a script or a local recording."), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                begin(JSONObject(bank.environment.toString()).put("batch", batch.trim()).put("firmware", firmware.trim()))
            }, enabled = error == null && missing == "") { Text(tr("开始测试", "Start")) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(tr("取消", "Cancel")) } },
    )
}
