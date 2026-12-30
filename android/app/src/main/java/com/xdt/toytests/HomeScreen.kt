package com.xdt.toytests

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.CompareArrows
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.sin

/** 用法：传入完整题库 bank，按最近有效人工判定筛出仍失败的现有题，返回去重的复测题号。 */
internal fun failedQuestions(bank: QuestionBank): List<String> = bank.records.asReversed()
    .filter { it.optInt("score") in 1..3 }.distinctBy { it.getJSONObject("q").getString("uid") }
    .filter { it.getInt("score") == 3 }.map { it.getJSONObject("q").getString("uid") }.filter { it in bank.byId }

/** 用法：在今日概览右侧绘制装饰声波，无参数，无返回值。不访问麦克风，不代表实测音频。 */
@Composable
private fun BoxScope.WaveArt() {
    Canvas(Modifier.align(Alignment.TopEnd).fillMaxWidth(.55f).height(62.dp)) {
        val w = size.width
        val h = size.height
        drawCircle(Color(0x226BFFF0), w * .52f, Offset(w * .93f, h * -.22f))
        for (line in 0..20) {
            val path = Path()
            for (i in 0..120) {
                val t = i / 120f
                val x = t * w
                val y = h * (.46f + sin(t * 8.4f + line * .11f) * .25f * sin(t * 2.7f)
                    + .007f * line - .08f * sin(t * 17f + .05f * line))
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, Brush.horizontalGradient(listOf(Color.Transparent, Color(0x806EFFF3), Color(0xAAE7ECFF))),
                style = Stroke(width = .8.dp.toPx()))
        }
    }
}

/** 用法：传入今日记录 rows 和打开记录页的 open 回调。无返回值，无有效样本时显示空值，避免误解为零分。 */
@Composable
private fun TodayCard(rows: List<JSONObject>, open: () -> Unit) {
    val valid = rows.filter { it.optInt("score") in 1..3 }
    val first = rows.mapNotNull { it.optString("first").toDoubleOrNull()?.takeIf { v -> v in 0.0..86400.0 } }
    val pass = if (valid.isEmpty()) "—" else "%.0f%%".format(Locale.ROOT, 100.0 * valid.count { it.optInt("score") == 1 } / valid.size)
    val mean = if (first.isEmpty()) "—" else "%.2f s".format(Locale.ROOT, first.average())
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Brush.linearGradient(
        listOf(Color(0xFF006C71), Color(0xFF135778), Color(0xFF393879)))).clickable(onClick = open)) {
        WaveArt()
        Column(Modifier.padding(21.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.GraphicEq, null, tint = Color(0xFF98F8E4))
                Spacer(Modifier.width(8.dp))
                Text(tr("今日实测", "Today’s tests"), color = Color.White, fontWeight = FontWeight.SemiBold)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                for ((label, value) in listOf(
                    tr("测试记录", "Results") to rows.size.toString(), tr("通过率", "Pass rate") to pass,
                    tr("平均首响", "Avg. first reply") to mean,
                )) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(value, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                        Text(label, color = Color(0xFFE0F4FF), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

/** 用法：传入图标 icon、名称 title、简述 note 和点击 action。无返回值，使用整块触控区域。 */
@Composable
private fun RowScope.HomeAction(icon: ImageVector, title: String, note: String, action: () -> Unit) {
    Column(Modifier.weight(1f).glass(22).clickable(onClick = action).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
        Text(title, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
        Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 用法：传入单项任务 head、题库 bank、恢复 resume 和删除 remove 回调。无返回值，删除及恢复均二次确认。 */
@Composable
private fun ContinueCard(head: Checkpoint, bank: QuestionBank, resume: () -> Unit, remove: () -> Unit) {
    var choice by rememberSaveable { mutableStateOf("") }
    val current = bank.byId[head.uid]
    val title = head.suite?.name ?: current?.getString("title") ?: tr("题目已移除", "Question removed")
    val subtitle = tr("第 ${head.position + 1} / ${head.total} 项 · 第 ${head.turn + 1} 轮",
        "Item ${head.position + 1} / ${head.total} · Turn ${head.turn + 1}")
    Column(Modifier.fillMaxWidth().glass(22).clickable { choice = "resume" }.padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.History, null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.padding(horizontal = 10.dp).weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                Text(subtitle, style = MaterialTheme.typography.bodySmall)
            }
            IconButton(onClick = { choice = "remove" }) {
                Icon(Icons.Rounded.DeleteOutline, tr("删除断点", "Discard session"))
            }
            FilledIconButton(onClick = { choice = "resume" }) { Icon(Icons.Rounded.PlayArrow, tr("继续测试", "Continue test")) }
        }
        if (head.queue) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(progress = { head.graded.size.toFloat() / head.total }, modifier = Modifier.fillMaxWidth())
        }
    }
    if (choice.isNotBlank()) {
        val deleting = choice == "remove"
        AlertDialog(
            onDismissRequest = { choice = "" },
            title = { Text(if (deleting) tr("放弃这次进度？", "Discard progress?") else tr("继续测试？", "Resume test?")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(title)
                    Text(subtitle)
                    val info = listOf("batch", "firmware").map { head.environment.optString(it) }.filter { it.isNotBlank() }
                    if (info.isNotEmpty()) Text(info.joinToString(" · "))
                    Text(if (deleting) tr("将清除这次的草稿和待判定项目，保留正式记录及方案。",
                        "This removes drafts and pending items for this session. Saved results and suites are kept.")
                    else tr("回到上次的位置，不自动播放或开麦。确认继续人工操作或重新启动自动对话后，才会开始播放和监听。",
                        "Return without playback or the mic. Confirm a pending action or restart Auto to play and listen."))
                }
            },
            confirmButton = { TextButton(onClick = {
                choice = ""
                if (deleting) remove() else resume()
            }) { Text(if (deleting) tr("放弃进度", "Discard") else tr("继续测试", "Resume")) } },
            dismissButton = { TextButton(onClick = { choice = "" }) { Text(tr("取消", "Cancel")) } },
        )
    }
}

/**
 * 用法：传入状态 model、题库 bank、页签切换 navigate、清单选择 choose、新建方案 create 、启动方案 launch 与统一新建入口 onNew。
 * 无返回值。首页只展示真实数据，快捷入口复用原题库精选标记、人工判定和方案检查流程。
 */
@Composable
internal fun HomeScreen(
    model: ToyModel, bank: QuestionBank, navigate: (Int) -> Unit, choose: (List<String>) -> Unit,
    create: (TestSuite) -> Unit, launch: (TestSuite) -> Unit, onNew: () -> Unit,
) {
    val today = LocalDate.now()
    val english = LocalEnglish.current
    val date = today.format(DateTimeFormatter.ofPattern(if (english) "EEE, MMM d" else "M月d日  EEEE",
        if (english) Locale.US else Locale.CHINA))
    val rows = remember(today, bank) { bank.records.filter { it.optString("time").startsWith(today.toString()) } }
    val failed by produceState<Int?>(null, bank) {
        value = withContext(Dispatchers.Default) { pendingFailureCount(bank) }
    }
    val quick = remember(bank) { bank.questions.filter { it.optBoolean("quick") } }
    var picking by rememberSaveable { mutableStateOf(false) }
    var seeAll by rememberSaveable { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(17.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(date, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                    Text(tr("语音测试台", "Voice lab"), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                }
                Button(onClick = onNew, contentPadding = PaddingValues(horizontal = 11.dp, vertical = 8.dp)) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(3.dp))
                    Text(tr("新建", "New"))
                }
                Spacer(Modifier.width(6.dp))
                TextButton(onClick = { navigate(5) }, modifier = Modifier.glass()) {
                    Icon(Icons.Rounded.FolderOpen, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(tr("文件同步", "File sync"))
                }
            }
        }
        item { TodayCard(rows) { navigate(3) } }
        if (model.sessions.isNotEmpty()) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("继续测试", "Continue testing"), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    if (model.sessions.size > 1) TextButton(onClick = { seeAll = !seeAll }) {
                        Text(if (seeAll) tr("收起", "Collapse") else tr("全部 ${model.sessions.size}", "All ${model.sessions.size}"))
                    }
                }
            }
            items(if (seeAll) model.sessions else model.sessions.take(1), key = { it.id }) { head ->
                ContinueCard(head, bank, { model.resume(head) }, { model.discard(head.id) })
            }
        }
        item {
            Text(tr("开始测试", "Start testing"), Modifier.padding(top = 6.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HomeAction(Icons.Rounded.Bolt, tr("快速测试", "Quick test"), tr("精选 ${quick.size} 题", "${quick.size} selected questions")) { picking = true }
                HomeAction(Icons.Rounded.Layers, tr("组合测试", "Combine"), tr("语种、音色与场景", "Voices and scenes")) { create(TestSuite()) }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HomeAction(Icons.Rounded.Replay, tr("失败复测", "Retest failures"),
                    tr("待复测 ${failed ?: "…"} 项", "${failed ?: "…"} pending")) { navigate(9) }
                HomeAction(Icons.AutoMirrored.Rounded.CompareArrows, tr("固件对比", "Compare"), tr("版本或批次 A/B", "Firmware or batch")) { navigate(6) }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("我的方案", "My suites"), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                TextButton(onClick = { navigate(2) }) {
                    Text(tr("全部方案", "All suites"))
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(17.dp))
                }
            }
        }
        if (model.suites.isEmpty()) item {
            Row(Modifier.fillMaxWidth().glass(22).clickable { create(TestSuite()) }.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Rounded.Add, null, Modifier.clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer).padding(9.dp))
                Column {
                    Text(tr("新建测试方案", "Create a suite"), fontWeight = FontWeight.SemiBold)
                    Text(tr("保存题单、播放条件和自动打断设置", "Save questions, playback and interruptions"),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        items(model.suites.take(3), key = { "suite:${it.id}" }) { suite ->
            Row(Modifier.fillMaxWidth().glass(22).clickable { launch(suite) }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(suite.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                    Text(tr("${suite.ids.size} 题 · ${suite.combinations} 组条件 · ${suite.total} 项",
                        "${suite.ids.size} questions · ${suite.combinations} conditions · ${suite.total} items"), style = MaterialTheme.typography.bodySmall)
                }
                Icon(Icons.AutoMirrored.Rounded.PlaylistPlay, tr("启动方案", "Start suite"), tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
    if (picking) AlertDialog(
        onDismissRequest = { picking = false },
        title = { Text(tr("精选快测", "Quick test")) },
        text = {
            Column {
                for ((code, name) in listOf("zh" to tr("中文", "Chinese"), "en" to "English", "" to tr("全部", "All"))) {
                    val ids = quick.filter { code.isEmpty() || it.optString("lang") == code }.map { it.getString("uid") }
                    OutlinedButton(onClick = { picking = false; choose(ids) }, enabled = ids.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                        Text(tr("$name · ${ids.size} 题", "$name · ${ids.size} questions"))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { picking = false }) { Text(tr("取消", "Cancel")) } },
    )
}
