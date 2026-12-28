package com.xdt.toytests

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject

/** 用法：传入当前标签文本 input。按网页支持的分隔符切分，返回去掉井号、空白和重复项后的标签列表。 */
internal fun questionTags(input: String): List<String> = input.split(Regex("[,，;；、\n]+"))
    .map { it.trim().trimStart('#').trimStart() }.filter { it.isNotEmpty() }.distinct()

/** 用法：传入现有题目 questions 和题目语言 language。返回所有可复用标签，优先显示本语种常用项。 */
internal fun availableTags(questions: List<JSONObject>, language: String): List<String> {
    val total = linkedMapOf<String, Int>()
    val local = mutableMapOf<String, Int>()
    for (question in questions) {
        for (tag in question.strings("tags").distinct()) {
            if (tag.isBlank()) continue
            total[tag] = total.getOrDefault(tag, 0) + 1
            if (question.optString("lang") == language) local[tag] = local.getOrDefault(tag, 0) + 1
        }
    }
    return total.keys.sortedWith(compareByDescending<String> { local[it] ?: 0 }.thenByDescending { total[it] })
}

/** 用法：传入待添加文本 input、已选标签 selected 和可复用项 available。返回真正的新增项，英文大小写不同也优先复用原标签。 */
internal fun tagAdditions(input: String, selected: List<String>, available: List<String>): List<String> {
    val used = selected.mapTo(mutableSetOf()) { it.lowercase() }
    val known = available.associateBy { it.lowercase() }
    return questionTags(input).mapNotNull { tag ->
        val key = tag.lowercase()
        if (used.add(key)) known[key] ?: tag else null
    }
}

/**
 * 用法：编辑题目时传入完整题集 questions、原表单字段 value、当前题目语种 language 与文本更新回调 onChange。
 * 无返回值。选标签只修改草稿。保存题目后，其他题即可复用新词，无须再维护第二份词表。
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun TagPicker(
    questions: List<JSONObject>, value: String, language: String = "zh", onChange: (String) -> Unit,
) {
    val available = remember(questions, language) { availableTags(questions, language) }
    val selected = remember(value) { questionTags(value) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var input by rememberSaveable { mutableStateOf("") }
    val setTags: (List<String>) -> Unit = { tags -> onChange(tags.joinToString("，")) }
    val help = tr("方便以后搜索，例如「打断」「嘈杂环境」。点已有标签就能复用，也可以自己写。",
        "Use tags like “Interruptions” or “City noise” to find this question later. Pick an existing tag or add your own.")
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(tr("标签（选填）", "Tags (optional)"), fontWeight = FontWeight.SemiBold)
        Text(help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (tag in selected) {
                InputChip(selected = true, onClick = { setTags(selected - tag) },
                    label = { Text(tag, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    trailingIcon = { Icon(Icons.Rounded.Close, tr("移除标签 $tag", "Remove $tag"), Modifier.size(16.dp)) })
            }
            for (tag in available.filterNot { it in selected }.take(4)) {
                val next = selected + tag
                AssistChip(onClick = { setTags(next) }, enabled = next.joinToString("，").length <= 800,
                    label = { Text(tag, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { Icon(Icons.Rounded.Add, null, Modifier.size(16.dp)) })
            }
        }
        OutlinedButton(onClick = { input = ""; picking = true }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Rounded.Search, null, Modifier.size(19.dp))
            Spacer(Modifier.width(6.dp))
            Text(tr("搜索或新建标签", "Find or create tags"))
        }
    }
    if (!picking) return
    ModalBottomSheet(onDismissRequest = { picking = false },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        val additions = remember(input, selected, available) { tagAdditions(input, selected, available) }
        val all = selected + additions
        val tooLong = all.joinToString("，").length > 800
        val add: () -> Unit = {
            if (!tooLong && additions.isNotEmpty()) {
                setTags(all)
                input = ""
            }
        }
        val options = remember(input, selected, available) {
            (selected + available).distinct().filter { it.contains(input.trim().trimStart('#'), ignoreCase = true) }
        }
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("选择标签", "Choose tags"), style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                // 搜索框同时用于创建新词。显示动作的实际含义，避免填好新词后点完成却丢掉输入。
                TextButton(onClick = { add(); picking = false }, enabled = !tooLong || additions.isEmpty()) {
                    Text(if (additions.isEmpty()) tr("完成", "Done") else tr("添加并完成", "Add & finish"))
                }
            }
            OutlinedTextField(value = input, onValueChange = { input = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                label = { Text(tr("搜索已有标签或输入新词", "Search or type a new tag")) },
                placeholder = { Text(tr("例如「远场」或「多人说话」", "For example, distance, crowd")) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { add() }),
                trailingIcon = {
                    if (input.isNotEmpty()) IconButton(onClick = { input = "" }) {
                        Icon(Icons.Rounded.Close, tr("清空输入", "Clear input"))
                    }
                },
                isError = tooLong,
                supportingText = {
                    Text(if (tooLong) tr("所有标签合计最多 800 字。", "Use up to 800 characters in total.")
                    else tr("点选即添加，再点取消。新词用逗号分隔，保存题目后可复用。",
                        "Tap to select or remove. Separate new tags with commas. Save the question to reuse them."))
                })
            if (additions.isNotEmpty()) {
                val text = additions.joinToString("、")
                FilledTonalButton(onClick = add, enabled = !tooLong, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.Add, null)
                    Text(tr("添加「$text」", "Add “$text”"), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 350.dp), contentPadding = PaddingValues(bottom = 18.dp)) {
                items(options, key = { it }) { tag ->
                    val checked = tag in selected
                    val next = if (checked) selected - tag else selected + tag
                    val enabled = checked || next.joinToString("，").length <= 800
                    Row(Modifier.fillMaxWidth().clickable(enabled) { setTags(next); input = "" }
                        .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
                        Text(tag, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
