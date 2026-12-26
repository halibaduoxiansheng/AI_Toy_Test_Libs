package com.xdt.toytests

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * 用法：在方案或自动设置页分组展示相关设置。icon 是分组图标，title 是本地化标题，
 * content 为卡片中的可组合内容。无返回值，子项自己负责读写配置副本。
 */
@Composable
internal fun SuiteBlock(icon: ImageVector, title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().glass().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(
            Modifier.padding(vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Icon(icon, null, Modifier.size(21.dp), tint = MaterialTheme.colorScheme.primary)
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
        content()
    }
}

/** 用法：在设置项下显示简短说明。text 为本地化文字，error 表示需要处理的问题。无返回值。 */
@Composable
internal fun SuiteNote(text: String, error: Boolean = false) {
    Text(
        text, Modifier.padding(vertical = 5.dp),
        style = MaterialTheme.typography.bodySmall,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** 用法：显示可点击设置行。title 为设置名，value 为当前值摘要，onClick 打开详细选项。无返回值。 */
@Composable
internal fun SuiteField(title: String, value: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 58.dp).padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Rounded.ExpandMore, null, tint = MaterialTheme.colorScheme.primary)
    }
}

/**
 * 用法：在方案编辑页设置一个条件。单选后立即返回，多选在确认前只暂存选项下标。
 * @param title 本地化字段名，同时用于选择面板标题。
 * @param options 按显示顺序排列的选项，选项间不得重复。
 * @param active 已选择的值，按实际测试所用的顺序排列。
 * @param label 将选项值转成本机界面文字。
 * @param multiple 允许勾选多项时传入真，至少保留一个选项才可提交。
 * @param onApply 确认时传出新列表，单选只含一项。
 * @return 无返回值，取消不会更改原设置。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun <T> SuiteChoice(
    title: String,
    options: List<T>,
    active: List<T>,
    label: @Composable (T) -> String,
    multiple: Boolean = false,
    onApply: (List<T>) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val names = mutableListOf<String>()
    for (item in active) names.add(label(item))
    val summary = if (names.size <= 3) names.joinToString(" · ")
        else names.take(2).joinToString(" · ") + tr(" 等 ${names.size} 项", " +${names.size - 2}")
    SuiteField(title, summary.ifBlank { tr("选择", "Choose") }) { expanded = true }
    if (!expanded) return

    val indices = remember(options, active) { active.map { options.indexOf(it) }.filter { it >= 0 } }
    var selected by rememberSaveable(indices, options) { mutableStateOf<List<Int>>(ArrayList(indices)) }
    ModalBottomSheet(
        onDismissRequest = { expanded = false },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                if (multiple) {
                    val all = selected.size == options.size
                    TextButton(onClick = {
                        selected = if (all) arrayListOf() else ArrayList(selected + options.indices.filterNot { it in selected })
                    }) { Text(if (all) tr("清空", "Clear") else tr("全选", "Select all")) }
                }
            }
            LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth()) {
                itemsIndexed(options) { index, value ->
                    val checked = index in selected
                    val action = if (multiple) {
                        Modifier.toggleable(checked, role = Role.Checkbox) {
                            selected = ArrayList(selected).apply { if (!remove(index)) add(index) }
                        }
                    } else {
                        Modifier.selectable(checked, role = Role.RadioButton) {
                            onApply(listOf(value))
                            expanded = false
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().then(action).heightIn(min = 50.dp).padding(vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (multiple) Checkbox(checked, onCheckedChange = null) else RadioButton(checked, onClick = null)
                        Text(label(value), Modifier.weight(1f))
                    }
                }
            }
            if (multiple) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
                Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { expanded = false }) { Text(tr("取消", "Cancel")) }
                    Spacer(Modifier.weight(1f))
                    Button(onClick = {
                        onApply(selected.map { options[it] })
                        expanded = false
                    }, enabled = selected.isNotEmpty()) { Text(tr("确认", "Apply") + " (${selected.size})") }
                }
            } else Spacer(Modifier.height(18.dp))
        }
    }
}

/** 用法：显示相对音量。title 是音轨名，value 是 0 到 1 的比例，onChange 返回拖动后的比例。无返回值。 */
@Composable
internal fun SuiteVolume(title: String, value: Float, onChange: (Float) -> Unit) {
    val percentage = (value * 100).roundToInt()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.bodyMedium)
        Slider(
            value, onValueChange = { onChange((it * 100).roundToInt() / 100f) },
            modifier = Modifier.padding(horizontal = 10.dp).weight(1f).semantics { contentDescription = title },
        )
        Text("$percentage%", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
    }
}

/** 用法：传入毫秒值 ms。返回最多三位小数的秒数字符串，供输入框和简体中文、英文摘要复用。 */
internal fun suiteSeconds(ms: Int): String = (ms / 1000.0).toString().removeSuffix(".0")

/**
 * 用法：输入重复次数或精确到毫秒的时长。编辑只在弹窗内进行，避免不完整输入改动播放条件。
 * @param title 本地化字段名。
 * @param value 当前整数值，时长用毫秒，其余用次数。
 * @param range 包含上下限的合法取值范围。
 * @param seconds 为真时用秒展示与输入，允许三位小数，范围下限为零时允许关闭计时提示。
 * @param onApply 传出通过范围校验的整数。
 * @return 无返回值，非法值无法确认。
 */
@Composable
internal fun SuiteNumber(
    title: String,
    value: Int,
    range: IntRange,
    seconds: Boolean = false,
    onApply: (Int) -> Unit,
) {
    var editing by rememberSaveable { mutableStateOf(false) }
    val initial = if (seconds) suiteSeconds(value) else value.toString()
    val off = seconds && range.first == 0
    val unit = if (seconds) tr("秒", "s") else tr("次", "×")
    SuiteField(title, if (off && value == 0) tr("关闭", "Off") else "$initial $unit") { editing = true }
    if (!editing) return

    var input by rememberSaveable(value) { mutableStateOf(initial) }
    val parsed = if (seconds) input.toFloatOrNull()?.let { (it * 1000).roundToInt() } else input.toIntOrNull()
    val valid = parsed != null && parsed in range
    val bounds = if (seconds) "${suiteSeconds(range.first)} – ${suiteSeconds(range.last)}" else "${range.first} – ${range.last}"
    AlertDialog(
        onDismissRequest = { editing = false },
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { next ->
                        val normalized = next.replace(',', '.')
                        val pattern = if (seconds) Regex("[0-9]{0,3}(\\.[0-9]{0,3})?") else Regex("[0-9]{0,3}")
                        if (normalized.matches(pattern)) input = normalized
                    },
                    singleLine = true,
                    isError = !valid && input.isNotBlank(),
                    suffix = { Text(unit) },
                    supportingText = { Text("$bounds $unit" + if (off) tr("，0 表示关闭", " · 0 turns it off") else "") },
                    keyboardOptions = KeyboardOptions(keyboardType = if (seconds) KeyboardType.Decimal else KeyboardType.Number),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { parsed?.let(onApply); editing = false }, enabled = valid) { Text(tr("确认", "Apply")) }
        },
        dismissButton = { TextButton(onClick = { editing = false }) { Text(tr("取消", "Cancel")) } },
    )
}
