package com.xdt.toytests

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject

/** 用法：传入完整题目 question，返回带题库语种前缀的题号与原题名，避免中英文同编号混淆。 */
internal fun suiteQuestionTitle(question: JSONObject): String {
    val prefix = if (question.getString("lang") == "zh") "CN" else "EN"
    return "$prefix-${question.getString("id")}   ${question.getString("title")}"
}

/** 用法：传入原题 question。返回去掉空行及首尾空白后的逐轮原话，与实测页的轮次编号对齐。 */
internal fun suiteLines(question: JSONObject): List<String> =
    question.getString("prompt").lines().map { it.trim() }.filter { it.isNotEmpty() }

/**
 * 用法：在自动对话或方案编辑页显示阈值与打断设置。阈值为零时关闭对应的超时提示。
 * @param bank 当前完整题库，打断语句可以从主测试清单以外的题目中选择。
 * @param policy 当前计时与打断配置。空的打断题目标识表示关闭自动打断。
 * @param onChange 每次确认设置后传出新的配置副本，不直接启动监听或修改已保存方案。
 * @return 无返回值，时长在界面显示为秒，回调仍使用毫秒。
 */
@Composable
internal fun TimingEditor(bank: QuestionBank, policy: TimingPolicy, onChange: (TimingPolicy) -> Unit) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    val question = bank.byId[policy.interruptUid]
    val lines = remember(question) { question?.let(::suiteLines).orEmpty() }
    val enabled = policy.interruptUid.isNotBlank()
    SuiteBlock(Icons.Rounded.Timer, tr("计时与打断", "Timing and interruptions")) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.weight(1f)) {
                SuiteNumber(tr("首响阈值", "First response limit"), policy.firstLimitMs, 0..15_000, seconds = true) {
                    onChange(policy.copy(firstLimitMs = it))
                }
            }
            Box(Modifier.weight(1f)) {
                SuiteNumber(tr("回复时长阈值", "Reply duration limit"), policy.replyLimitMs, 0..90_000, seconds = true) {
                    onChange(policy.copy(replyLimitMs = it))
                }
            }
        }
        SuiteNote(tr("首响和回复时长由麦克风估算。阈值只作提示，停播耗时和成绩需人工确认。",
            "The mic estimates first response and reply duration. Limits flag delays. Check stop time and grade manually."))
        HorizontalDivider(Modifier.padding(vertical = 7.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(.55f))
        val subtitle = when {
            question != null -> suiteQuestionTitle(question)
            enabled -> tr("原题已移除，请重新选择", "Question removed. Choose another.")
            else -> tr("关闭 · 选择打断用的题目", "Off · Choose an interruption prompt")
        }
        SuiteField(tr("自动打断", "Automatic interruption"), subtitle) { choosing = true }
        if (enabled) {
            if (question != null) {
                SuiteChoice(
                    tr("打断话术", "Interruption prompt"), lines.indices.toList(),
                    listOf(policy.interruptTurn).filter { it in lines.indices },
                    { index -> tr("第 ${index + 1} 轮", "Turn ${index + 1}") + " · " + lines[index] },
                ) { onChange(policy.copy(interruptTurn = it.single())) }
            }
            if (policy.interruptTurn !in lines.indices) {
                SuiteNote(tr("原打断话术已失效，请重新选择或关闭打断。", "Choose another turn or turn interruptions off."), true)
            }
            Row(
                Modifier.fillMaxWidth().toggleable(policy.random, role = Role.Switch) { onChange(policy.copy(random = it)) }
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(tr("随机延时", "Random delay"), Modifier.weight(1f))
                Switch(policy.random, onCheckedChange = null)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f)) {
                    SuiteNumber(
                        if (policy.random) tr("延时上限", "Maximum delay") else tr("开口后延时", "Delay after speech"),
                        policy.delayMs, 200..30_000, seconds = true,
                    ) { onChange(policy.copy(delayMs = it)) }
                }
                Box(Modifier.weight(1f)) {
                    SuiteNumber(tr("最多打断", "Max interruptions"), policy.count, 1..5) {
                        onChange(policy.copy(count = it))
                    }
                }
            }
            SuiteChoice(
                tr("打断音色", "Interruption voice"), suiteVoices, listOf(policy.speaker), { speakerLabel(it) },
            ) { onChange(policy.copy(speaker = it.single())) }
            SuiteVolume(tr("打断音量", "Volume"), policy.volume) { onChange(policy.copy(volume = it)) }
            val delay = suiteSeconds(policy.delayMs)
            SuiteNote(
                if (policy.random) tr("每次检测到新的回话，等待 0.2 至 $delay 秒随机打断。回话结束时可能提前停止。",
                    "Each new reply triggers a random delay of 0.2 to $delay seconds. The sequence may end early.")
                else tr("每次检测到新的回话，等待 $delay 秒后打断。回话结束时可能提前停止。",
                    "Wait $delay seconds after each new reply starts. The sequence may end early."),
            )
            TextButton(
                onClick = { onChange(policy.copy(interruptUid = "", interruptTurn = 0)) },
                modifier = Modifier.align(Alignment.End),
            ) { Text(tr("关闭自动打断", "Turn interruptions off")) }
        }
    }
    if (choosing) {
        InterruptQuestionSheet(bank, onClose = { choosing = false }) {
            onChange(policy.copy(interruptUid = it, interruptTurn = if (it == policy.interruptUid && policy.interruptTurn in lines.indices)
                policy.interruptTurn else 0))
            choosing = false
        }
    }
}

/**
 * 用法：在计时设置中打开可搜索的单选题库。bank 是当前题库，onClose 关闭不保存，
 * onPick 传回题目永久标识。无返回值，不更改主测试清单及原筛选条件。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InterruptQuestionSheet(bank: QuestionBank, onClose: () -> Unit, onPick: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val matches = remember(bank, query) {
        val key = query.trim()
        bank.questions.filter { q ->
            key.isEmpty() || suiteQuestionTitle(q).contains(key, ignoreCase = true) ||
                q.getString("prompt").contains(key, ignoreCase = true) ||
                q.optJSONObject("cn")?.optString("title")?.contains(key, ignoreCase = true) == true
        }
    }
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).imePadding()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("选择打断题目", "Choose a prompt"), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = onClose) { Text(tr("取消", "Cancel")) }
            }
            BankSearchField(query, tr("搜索题号、标题或原话", "Search ID, title or prompt")) { query = it }
            LazyColumn(Modifier.weight(1f, fill = false), contentPadding = PaddingValues(vertical = 12.dp)) {
                if (matches.isEmpty()) item { SuiteNote(tr("没有匹配的题目。", "No matching questions.")) }
                items(matches, key = { it.getString("uid") }) { question ->
                    Column(
                        Modifier.fillMaxWidth().clickable(role = Role.Button) { onPick(question.getString("uid")) }
                            .padding(vertical = 13.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(suiteQuestionTitle(question), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                        Text(
                            question.getString("prompt"), maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
