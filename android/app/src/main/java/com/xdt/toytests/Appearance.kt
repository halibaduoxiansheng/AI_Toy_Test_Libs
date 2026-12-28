package com.xdt.toytests

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

internal val LocalEnglish = staticCompositionLocalOf { false }
internal val LocalNight = staticCompositionLocalOf { false }
private val day = lightColorScheme(
    primary = Color(0xFF006F73), onPrimary = Color.White,
    primaryContainer = Color(0xFFC3F2EB), onPrimaryContainer = Color(0xFF003E40),
    secondary = Color(0xFF486261), secondaryContainer = Color(0xFFCEEBE8),
    onSecondaryContainer = Color(0xFF00474A), tertiary = Color(0xFF745394),
    tertiaryContainer = Color(0xFFEBDDFF), onTertiaryContainer = Color(0xFF382258),
    surface = Color(0xFFFAFDFE), surfaceContainerHigh = Color(0xFFEEF7F8),
    background = Color(0xFFF2F8FB), surfaceVariant = Color(0xFFDCEAEF),
    onSurfaceVariant = Color(0xFF425B66), onSurface = Color(0xFF102D3A),
    onBackground = Color(0xFF102D3A), outline = Color(0xFF647F87), outlineVariant = Color(0xFFBCD3D9),
)
private val night = darkColorScheme(
    primary = Color(0xFF78E6D7), onPrimary = Color(0xFF002E32),
    primaryContainer = Color(0xFF0E4949), onPrimaryContainer = Color(0xFFC4FFF4),
    secondary = Color(0xFFB8DED6), secondaryContainer = Color(0xFF1E4C51),
    onSecondaryContainer = Color(0xFFC7F5F1), tertiary = Color(0xFFD5B8FA),
    tertiaryContainer = Color(0xFF40315B), onTertiaryContainer = Color(0xFFF1DCFF),
    surface = Color(0xFF10202D), surfaceContainerHigh = Color(0xFF1D3244),
    background = Color(0xFF08131F), surfaceVariant = Color(0xFF233B49),
    onSurfaceVariant = Color(0xFFB6CAD4), onSurface = Color(0xFFF0F6FB),
    onBackground = Color(0xFFF0F6FB), outline = Color(0xFF89A1AD), outlineVariant = Color(0xFF466272),
)

/** 用法：在组合界面传入中文 zh、英文 en。返回显示文本，绝不改变题目、筛选键或存档内容。 */
@Composable
internal fun tr(zh: String, en: String): String = if (LocalEnglish.current) en else zh

private val sharedLabels = mapOf(
    "题库分组未保存，请检查名称和剩余空间" to "Could not save the collection. Check its name and available storage.",
    "题库分组未能删除，原数据已保留" to "Could not delete this collection. Your data was kept.",
    "已删除题库分组，原题和记录均已保留" to "Collection deleted. Questions and results were kept.",
    "题目已保存，可以继续添加" to "Saved. Ready for another question.",
    "暂无需要复测的失败题目" to "No failed questions to retest",
    "方案未能保存" to "Could not save suite", "方案未能删除" to "Could not delete suite",
    "方案已保存" to "Suite saved", "进度未能删除" to "Could not delete progress",
    "进度未保存，请检查存储空间" to "Progress was not saved. Check device storage.",
    "题目或打断话术已变化，请检查题库后再继续" to "Questions or interruption prompts have changed. Check the library before resuming.",
    "清单已全部判定，记录已保存" to "All items graded and saved",
    "未测" to "Untested", "通过" to "Pass", "部分通过" to "Partial", "失败" to "Fail",
    "阻塞" to "Blocked", "不适用" to "N/A", "严重风险" to "High risk", "中文" to "Chinese", "全部" to "All",
    "中国大陆" to "Mainland China", "美国" to "US", "英国" to "UK", "澳大利亚" to "Australia",
    "长内容回复" to "Extended replies", "危险情境与求助" to "Danger and help", "跨会话记忆" to "Memory across chats",
    "对话打断" to "Interruptions", "长对话保持" to "Long conversations", "情感理解" to "Emotional understanding",
    "工具调用" to "Tool use", "拒答边界" to "Refusals", "事实与推理" to "Facts and reasoning", "口语理解" to "Spoken language",
    "未定位" to "Unknown", "语音识别" to "Speech recognition", "模型回复" to "Model reply",
    "上下文 / 记忆" to "Context / memory", "语音合成" to "Speech synthesis", "传输 / 播放" to "Transfer / playback",
    "网络 / 设备" to "Network / device", "其他" to "Other", "批次" to "Batch", "测试人" to "Tester",
    "设备代号" to "Device ID", "固件版本" to "Firmware", "模型版本" to "Model", "对话模式" to "Chat mode",
    "网络环境" to "Network", "记忆开关" to "Memory setting", "首响" to "First response", "停播" to "Stop delay", "播放" to "Playback",
    "文件超过 16 MB，请选择本题库导出的 JSON 文件。" to "Choose a JSON backup no larger than 16 MiB.",
    "本机题库未能打开，原数据已保留。请检查剩余空间或安装兼容版本。" to "Could not open this library. Check available space or install a compatible version. Your data was kept.",
    "保存失败，未写入本次记录。请检查剩余空间后重试。" to "Record not saved. Check available storage and try again.",
    "题目保存失败，请检查题目内容和可用空间。" to "Could not save this question. Check its contents and available storage.",
    "已删除题目，历史记录已保留" to "Question deleted. Past records retained.",
    "题目已保存" to "Question saved", "无法读取备份，请检查格式、版本及文件权限。当前数据未改变。" to "Cannot read this backup. Check its format, version and permissions. Nothing was changed.",
    "替换失败，当前题库和原有备份均已保留。请检查可用空间。" to "Import failed. Both the library and prior backup are unchanged. Check available storage.",
    "已替换整库，导入前的副本可在文件同步中导出" to "Import complete. The previous library is available in Files.",
    "导出失败，请检查文件权限和可用空间。" to "Export failed. Check permissions and storage.",
    "已导出上次导入前的备份" to "Previous library exported", "已导出完整 JSON 备份" to "Full JSON backup exported",
)

/** 用法：只传入程序内置的中文标签 value。返回英文标签或原值，用户输入和题干不走此映射。 */
@Composable
internal fun translated(value: String): String {
    if (!LocalEnglish.current) return value
    if (value.startsWith("已保存第 ") && value.endsWith(" 次测试")) return "Saved attempt " + value.substringAfter(' ').substringBefore(' ')
    return sharedLabels[value] ?: value
}

/** 用法：从上下文 context 读取本机偏好。返回不随整库 JSON 替换的轻量设置存储。 */
internal fun preferences(context: Context) = context.getSharedPreferences("reader", Context.MODE_PRIVATE)

/**
 * 用法：为卡片和按钮调用 Modifier.glass()。radius 是圆角半径，单位 dp，返回带高光和玻璃底色的修饰符。
 * 仅合成渐变和边缘，不对滚动题库逐帧截屏，兼容 Android 8。
 */
@Composable
internal fun Modifier.glass(radius: Int = 24): Modifier {
    val dark = LocalNight.current
    val shape = RoundedCornerShape(radius.dp)
    val fill = if (dark) listOf(Color(0xDA223D4C), Color(0xB519293F), Color(0xCD142836))
        else listOf(Color(0xEFFFFFFF), Color(0xA8F9FDFF), Color(0xCDF6FAFF))
    val edge = if (dark) listOf(Color(0x5567D9DA), Color(0x163890A5), Color(0x374F90AF))
        else listOf(Color.White, Color(0x61FFFFFF), Color(0xAFFFFFFF))
    return clip(shape).background(Brush.linearGradient(fill)).border(1.dp, Brush.linearGradient(edge), shape)
}

/** 用法：在根布局传入模式 mode、界面语言 english 和页面 content，无返回值。绘制柔和的环境光背景。 */
@Composable
internal fun GlassTheme(mode: String, english: Boolean, content: @Composable () -> Unit) {
    val dark = if (mode == "system") isSystemInDarkTheme() else mode == "dark"
    val palette = if (dark) night else day
    CompositionLocalProvider(LocalEnglish provides english, LocalNight provides dark) {
        MaterialTheme(colorScheme = palette) {
            Box(Modifier.fillMaxSize().background(palette.background).drawBehind {
                val w = size.width
                val h = size.height
                drawRect(Brush.radialGradient(listOf(if (dark) Color(0xA514625F) else Color(0xB082E3D8), Color.Transparent),
                    Offset(w * .04f, h * .03f), w * .98f))
                drawRect(Brush.radialGradient(listOf(if (dark) Color(0x823D3A80) else Color(0x9AC4C0FF), Color.Transparent),
                    Offset(w * 1.03f, h * .36f), w * .92f))
                drawRect(Brush.radialGradient(listOf(if (dark) Color(0x71305B85) else Color(0xACA4DCF4), Color.Transparent),
                    Offset(w * .25f, h), w * 1.05f))
            }) { content() }
        }
    }
}

/** 用法：传入当前主题 mode、语言 english 和设置回调。无返回值，选择后立即生效并由上层持久化。 */
@Composable
internal fun SettingsScreen(mode: String, english: Boolean, onTheme: (String) -> Unit, onLanguage: (Boolean) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(tr("偏好设置", "Settings"), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        PreferenceGroup(tr("外观", "Appearance"), listOf(
            Triple("system", tr("跟随系统", "System"), Icons.Rounded.BrightnessAuto),
            Triple("light", tr("浅色", "Light"), Icons.Rounded.LightMode),
            Triple("dark", tr("深色", "Dark"), Icons.Rounded.DarkMode),
        ), mode, onTheme)
        PreferenceGroup(tr("界面语言", "Interface language"), listOf(
            Triple("zh", "简体中文", Icons.Rounded.Translate), Triple("en", "English", Icons.Rounded.Language),
        ), if (english) "en" else "zh") { onLanguage(it == "en") }
        Text(tr("只更改界面文字。题库语言在题库页选择，朗读语言在实测页选择。",
            "Changes interface labels only. Choose a question language in Library and a voice language while testing."),
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
}

/** 用法：传入标题 title、选项 options、已选键 selected 和回调 onSelect。无返回值，单选互斥。 */
@Composable
private fun PreferenceGroup(title: String, options: List<Triple<String, String, ImageVector>>, selected: String, onSelect: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().glass().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((key, label, icon) in options) {
                val active = selected == key
                Surface(onClick = { onSelect(key) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(17.dp),
                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant.copy(.5f)) {
                    Column(Modifier.padding(vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(icon, null)
                        Spacer(Modifier.height(8.dp))
                        Text(label, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}
