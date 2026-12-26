package com.xdt.toytests

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private val editorRegions = mapOf("CN" to "中国大陆", "US" to "美国", "UK" to "英国", "AU" to "澳大利亚")
private val mainFields = listOf("title", "setup", "prompt", "expected")
private val translationFields = mainFields + "words"
private val spokenFields = listOf("en", "yue")

// 保存逻辑与界面共用相同的错误标识，切换界面语言时可立即重新展示，不把译文写入题库。
private const val REGION_ERROR = "请选择地区和分类。"
private const val NUMBER_ERROR = "题号须以英文字母开头，可含数字、短横线和下划线，最多 24 位。"
private const val DUPLICATE_ERROR = "该语言已有相同题号，请换一个。"
private const val CONTENT_ERROR = "请填写标题、逐轮提问和通过条件。"
private const val MANDARIN_ERROR = "中文话术需与英文逐轮对应，请核对轮数或留空。"
private const val ENGLISH_ERROR = "英文话术需与中文逐轮对应，请核对轮数或留空。"
private const val CANTONESE_ERROR = "粤语话术需与原文逐轮对应，请核对轮数或留空。"

/** 用法：编辑页展示保存失败原因。参数 issue 为校验返回的错误标识，返回当前界面语言的提示。 */
@Composable
private fun editorError(issue: String): String = when (issue) {
    REGION_ERROR -> tr(issue, "Select a region and category.")
    NUMBER_ERROR -> tr(issue, "Start the ID with a letter. Use up to 24 letters, digits, hyphens or underscores.")
    DUPLICATE_ERROR -> tr(issue, "This ID is already in use for this language.")
    CONTENT_ERROR -> tr(issue, "Enter a title, prompts and pass criteria.")
    MANDARIN_ERROR -> tr(issue, "Enter one Chinese line per English turn, or leave it blank.")
    ENGLISH_ERROR -> tr(issue, "Enter one English line per Chinese turn, or leave it blank.")
    CANTONESE_ERROR -> tr(issue, "Enter one Cantonese line per turn, or leave it blank.")
    else -> tr("请检查题目内容。", "Check the question details.")
}

/** 用法：为题目和译文统一处理空行。参数 text 为多行话术，返回去掉首尾空格和空白行的逐轮列表。 */
private fun promptLines(text: String): List<String> = text.lines().map { it.trim() }.filter { it.isNotEmpty() }

/**
 * 用法：新建或切换语言、分类时生成建议编号。region 为地区，category 为分类代码，
 * questions 为当前题目，records 为既往记录。返回未被同语言题目或历史快照使用的最小顺序编号。
 */
private fun suggestedNumber(region: String, category: String, questions: List<JSONObject>, records: List<JSONObject>): String {
    val language = if (region == "CN") "zh" else "en"
    val used = (questions.asSequence() + records.asSequence().map { it.getJSONObject("q") })
        .filter { it.optString("lang") == language }
        .map { it.optString("id") }
        .toSet()
    var number = 1
    while (category + number.toString().padStart(2, '0') in used) number++
    return category + number.toString().padStart(2, '0')
}

/**
 * 用法：点击保存时生成与网页相容的题目。original 为原题或新建时的空值，questions 用于同语言查重，
 * categories 是合法分类，fields 包含表单内容（中文对照以 cn_ 开头，其他播放文本以 spoken_ 开头），
 * quick 表示是否加入快测。英文题的普通话沿用 cn.prompt，避免两份中文内容不一致。
 * 返回值：校验通过的新题对象。编辑保留原标识，不修改历史快照；填写错误抛出可展示的参数异常。
 */
internal fun createEditedQuestion(
    original: JSONObject?,
    questions: List<JSONObject>,
    categories: Map<String, String>,
    fields: Map<String, String>,
    quick: Boolean,
): JSONObject {
    val region = fields["region"].orEmpty()
    val category = fields["cat"].orEmpty()
    val language = if (region == "CN") "zh" else "en"
    val id = fields["id"].orEmpty().trim().uppercase().replaceFirst(Regex("^(CN|EN)-"), "")
    require(region in editorRegions && category in categories) { REGION_ERROR }
    require(id.matches(Regex("[A-Z][A-Z0-9_-]{0,23}"))) { NUMBER_ERROR }
    require(questions.none {
        it.getString("lang") == language && it.getString("id") == id && it.getString("uid") != original?.getString("uid")
    }) { DUPLICATE_ERROR }

    val turns = promptLines(fields["prompt"].orEmpty())
    require(!fields["title"].isNullOrBlank() && turns.isNotEmpty() && !fields["expected"].isNullOrBlank()) {
        CONTENT_ERROR
    }
    val tags = fields["tags"].orEmpty().split(Regex("[,，;；、\n]+"))
        .map { it.trim().trimStart('#').trimStart() }.filter { it.isNotEmpty() }.distinct()
    val item = original?.let { JSONObject(it.toString()) } ?: JSONObject().put("uid", UUID.randomUUID().toString())
    item.put("lang", language).put("region", region).put("cat", category).put("id", id)
    item.put("tags", JSONArray(tags)).put("quick", quick)
    for (key in mainFields) {
        item.put(key, if (key == "prompt") turns.joinToString("\n") else fields[key].orEmpty().trim())
    }

    // 中文题不保留英文题的对照字段。仍使用旧机器译文时，继续携带原来的机器翻译标记。
    item.remove("cn")
    item.remove("machineCN")
    if (language == "en") {
        val cn = JSONObject()
        for (key in translationFields) {
            val text = fields["cn_$key"].orEmpty().trim()
            if (text.isEmpty()) continue
            if (key == "prompt") {
                val lines = promptLines(text)
                require(lines.size == turns.size) { MANDARIN_ERROR }
                cn.put(key, lines.joinToString("\n"))
            } else {
                cn.put(key, text)
            }
        }
        item.put("cn", cn)
        if (original?.optBoolean("machineCN") == true &&
            mainFields.any { cn.has(it) && cn.optString(it) == original.optJSONObject("cn")?.optString(it) }
        ) {
            item.put("machineCN", true)
        }
    }
    // 新增的播放文本与原题独立存储。旧表单没有传入新字段时，仅在原话和原语种都没改过时沿用旧值。
    val keepOriginal = original != null && original.optString("lang") == language &&
        promptLines(original.optString("prompt")) == turns
    val spoken = JSONObject()
    for (key in spokenFields) {
        if (language == "en" && key == "en") continue
        val fallback = if (keepOriginal) original?.optJSONObject("spoken")?.optString(key).orEmpty() else ""
        val lines = promptLines(fields["spoken_$key"] ?: fallback)
        if (lines.isEmpty()) continue
        require(lines.size == turns.size) { if (key == "en") ENGLISH_ERROR else CANTONESE_ERROR }
        spoken.put(key, lines.joinToString("\n"))
    }
    if (spoken.length() > 0) item.put("spoken", spoken) else item.remove("spoken")
    return item
}

/**
 * 用法：在题单中新增或从单题页编辑。original 为空时新建，questions 与 records 为现有题目和历史，
 * categories 为分类代码与中文名称。onCancel 返回上一页，onSave 接收校验后的题目及逐轮私有录音文件名映射，
 * onDelete 仅在确认删除后通知外层移除原题，历史记录保留。返回值：无。
 */
@Composable
internal fun EditorScreen(
    original: JSONObject?,
    questions: List<JSONObject>,
    categories: Map<String, String>,
    onCancel: () -> Unit,
    onSave: (JSONObject, Map<String, String>) -> Unit,
    records: List<JSONObject> = emptyList(),
    onDelete: () -> Unit,
) {
    val initial = remember(original, questions, categories, records) {
        val region = original?.getString("region") ?: "CN"
        val category = original?.getString("cat") ?: categories.keys.first()
        val tags = original?.optJSONArray("tags") ?: JSONArray()
        buildMap {
            put("region", region)
            put("cat", category)
            put("id", original?.getString("id") ?: suggestedNumber(region, category, questions, records))
            put("tags", (0 until tags.length()).joinToString("，") { tags.getString(it) })
            for (key in mainFields) put(key, original?.optString(key).orEmpty())
            for (key in translationFields) put("cn_$key", original?.optJSONObject("cn")?.optString(key).orEmpty())
            for (key in spokenFields) put("spoken_$key", original?.optJSONObject("spoken")?.optString(key).orEmpty())
        }
    }
    val originalQuick = original?.optBoolean("quick") == true
    val recordings = rememberRecordingDrafts(original?.getString("uid"))
    var changes by rememberSaveable { mutableStateOf(emptyMap<String, String>()) }
    var quick by rememberSaveable { mutableStateOf(originalQuick) }
    var error by rememberSaveable { mutableStateOf("") }
    var showTranslation by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var confirmCancel by rememberSaveable { mutableStateOf(false) }
    var pendingItem by remember { mutableStateOf<JSONObject?>(null) }

    // 原英文发生变化时，避免沿用不再匹配的旧译文。用户已重新填写的内容优先，撤回原文改动可恢复译文。
    val fields = (initial + changes).toMutableMap()
    var translationReset = false
    if (fields["region"] != "CN" && original?.optJSONObject("cn") != null) {
        for (key in translationFields) {
            val source = if (key == "words") "prompt" else key
            if (fields[source]?.trim() != initial[source] && "cn_$key" !in changes && !initial["cn_$key"].isNullOrBlank()) {
                fields["cn_$key"] = ""
                translationReset = true
            }
        }
    }
    // 仅改标题、分类或标签时保留逐轮播放文本。若原话变更则清空未重新填写的旧文本，撤销变更后恢复。
    val region = fields.getValue("region")
    if ((region == "CN") != (initial["region"] == "CN") ||
        promptLines(fields.getValue("prompt")) != promptLines(initial.getValue("prompt"))
    ) {
        for (key in spokenFields) {
            val field = "spoken_$key"
            if (field !in changes && !initial[field].isNullOrBlank()) {
                fields[field] = ""
                translationReset = true
            }
        }
    }
    val category = fields.getValue("cat")
    val update: (String, String) -> Unit = { key, value ->
        error = ""
        changes = changes + (key to value)
        if (key == "cat" || (key == "region" && (region == "CN") != (value == "CN"))) {
            val nextRegion = changes["region"] ?: region
            val nextCategory = changes["cat"] ?: category
            val number = suggestedNumber(nextRegion, nextCategory, questions, records)
            changes = changes + ("id" to number)
        }
    }
    val cancel: () -> Unit = {
        recordings.stopPreview()
        if (initial == fields && quick == originalQuick && !recordings.changed && !recordings.busy) {
            onCancel()
        } else confirmCancel = true
    }
    BackHandler(onBack = cancel)
    pendingItem?.let { item ->
        // 修改原话可能使旧录音失效，保存前允许退回核对，不能静默删除本人录制的材料。
        AlertDialog(
            onDismissRequest = { pendingItem = null },
            title = { Text(tr("有录音与新原话不匹配", "Some recordings no longer match")) },
            text = { Text(tr("原话、语种或轮次已变化。保存将删除不匹配的本机录音，JSON 备份无法恢复录音。",
                "The prompt, language or turn changed. Saving removes unmatched clips from this device. JSON backups cannot restore them.")) },
            confirmButton = { TextButton(onClick = {
                pendingItem = null
                onSave(item, recordings.submit(item))
            }) { Text(tr("删除失效录音并保存", "Remove clips and save")) } },
            dismissButton = { TextButton(onClick = { pendingItem = null }) { Text(tr("返回核对", "Review")) } },
        )
    }
    if (confirmDelete || confirmCancel) {
        val dismiss = { confirmDelete = false; confirmCancel = false }
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(if (confirmDelete) tr("删除这道题？", "Delete this question?") else tr("放弃编辑？", "Discard changes?")) },
            text = {
                val title = original?.optString("title").orEmpty()
                Text(
                    if (confirmDelete) tr(
                        "将删除「$title」及本机的逐轮录音。历史实测记录和当时的题目原文会保留。",
                        "Remove “$title” and its local recordings? Past results and their original prompts will be kept.",
                    ) else tr("尚未保存的内容会丢失。", "You’ll lose your unsaved changes."),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    recordings.discard()
                    if (confirmDelete) onDelete() else onCancel()
                    dismiss()
                }) { Text(if (confirmDelete) tr("确认删除", "Delete") else tr("放弃编辑", "Discard"), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = dismiss) { Text(tr("继续编辑", "Keep editing")) } },
        )
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = cancel) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, tr("返回", "Back")) }
            Text(
                if (original == null) tr("新增题目", "New question") else tr("编辑题目", "Edit question"),
                Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
            )
            if (original != null) {
                TextButton(onClick = { recordings.stopPreview(); confirmDelete = true }, enabled = !recordings.busy) {
                    Text(tr("删除", "Delete"), color = MaterialTheme.colorScheme.error)
                }
            }
        }

        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                Modifier.fillMaxWidth().glass().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val regions = mapOf(
                    "CN" to tr("中文 · 中国大陆", "Chinese · CN"),
                    "US" to tr("English · 美国", "English · US"),
                    "UK" to tr("English · 英国", "English · UK"),
                    "AU" to tr("English · 澳大利亚", "English · AU"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    EditorMenu(tr("语言与地区", "Language & region"), region, regions, Modifier.weight(1f)) { update("region", it) }
                    EditorMenu(tr("能力分类", "Category"), category, categories, Modifier.weight(1f)) { update("cat", it) }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    EditorField(tr("题号", "ID"), fields.getValue("id"), Modifier.weight(1f), limit = 27) { update("id", it) }
                    Row(
                        Modifier.toggleable(quick, role = Role.Checkbox, onValueChange = { quick = it }).padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Checkbox(quick, onCheckedChange = null)
                        Text(tr("精选快测", "Quick test"))
                    }
                }
                EditorField(tr("问题标题", "Title"), fields.getValue("title"), limit = 200) { update("title", it) }
                EditorField(tr("标签（用逗号或分号分隔）", "Tags, separated by commas"), fields.getValue("tags"), limit = 800) { update("tags", it) }
            }
            val prompts = remember(fields["prompt"]) { promptLines(fields.getValue("prompt")) }
            val count = prompts.size
            Column(
                Modifier.fillMaxWidth().glass().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                EditorField(tr("操作准备（可选）", "Setup (optional)"), fields.getValue("setup"), lines = 2) { update("setup", it) }
                EditorField(tr("逐轮提问 · 每行一轮 · $count 轮", "One prompt per line · $count"), fields.getValue("prompt"), lines = 4) { update("prompt", it) }
                EditorField(tr("通过条件", "Pass criteria"), fields.getValue("expected"), lines = 3) { update("expected", it) }
            }

            RecordingEditor(recordings, if (region == "CN") "zh" else "en", prompts)

            Column(
                Modifier.fillMaxWidth().glass().padding(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (translationReset) {
                    Text(
                        tr("原文已修改，保存时将清空对应的旧译文。请核对播放文本。",
                            "The source changed. Check the playback text before saving. Outdated translations will be cleared."),
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                    )
                }
                TextButton(onClick = { showTranslation = !showTranslation }, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        if (region == "CN") tr("英语与粤语播放文本（可选）", "English & Cantonese playback")
                        else tr("中文对照、词汇与粤语播放（可选）", "Chinese, vocabulary & Cantonese"),
                        Modifier.weight(1f),
                    )
                    Icon(if (showTranslation) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                        if (showTranslation) tr("收起", "Collapse") else tr("展开", "Expand"))
                }
                if (showTranslation) {
                    Text(
                        tr("每行对应一轮原文，共 $count 轮。没有译文的语言可留空。",
                            "Use one line per turn ($count total). Leave a language blank if you have no translation."),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (region == "CN") {
                        EditorField(tr("英语话术", "English prompts"), fields.getValue("spoken_en"), lines = 3) { update("spoken_en", it) }
                    } else {
                        EditorField(tr("中文话术 · 用于普通话播放", "Mandarin prompts"), fields.getValue("cn_prompt"), lines = 3) { update("cn_prompt", it) }
                    }
                    EditorField(tr("粤语话术", "Cantonese prompts"), fields.getValue("spoken_yue"), lines = 3) { update("spoken_yue", it) }
                    if (region != "CN") {
                        HorizontalDivider()
                        EditorField(tr("中文标题", "Chinese title"), fields.getValue("cn_title"), limit = 500) { update("cn_title", it) }
                        EditorField(tr("中文操作准备", "Setup in Chinese"), fields.getValue("cn_setup"), lines = 2) { update("cn_setup", it) }
                        EditorField(tr("中文通过条件", "Pass criteria in Chinese"), fields.getValue("cn_expected"), lines = 3) { update("cn_expected", it) }
                        EditorField(tr("词汇提示", "Vocabulary notes"), fields.getValue("cn_words"), lines = 2) { update("cn_words", it) }
                    }
                }
            }
        }
        HorizontalDivider()
        if (error.isNotBlank()) {
            Text(editorError(error), Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.error)
        }
        Button(
            onClick = {
                if (recordings.busy) return@Button
                val item = try {
                    createEditedQuestion(original, questions, categories, fields, quick)
                } catch (issue: IllegalArgumentException) {
                    error = issue.message.orEmpty()
                    if (error in listOf(MANDARIN_ERROR, ENGLISH_ERROR, CANTONESE_ERROR)) showTranslation = true
                    null
                }
                if (item != null) {
                    val keys = item.getString("prompt").lines().mapIndexed { turn, text ->
                        recordingKey(item.getString("lang"), turn, text)
                    }.toSet()
                    if (recordings.entries.keys.any { it !in keys }) pendingItem = item
                    else onSave(item, recordings.submit(item))
                }
            },
            enabled = !recordings.busy,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        ) { Text(tr("保存题目", "Save question")) }
    }
}

/**
 * 用法：选择地区或分类。参数 label 为字段说明，value 为选中代码，options 为代码与名称映射，
 * modifier 由父布局指定宽度，onChange 接收新代码。返回值：无。
 */
@Composable
private fun EditorMenu(label: String, value: String, options: Map<String, String>, modifier: Modifier, onChange: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box {
            OutlinedButton(
                onClick = { expanded = true },
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
            ) {
                Text(translated(options[value].orEmpty()), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Rounded.ArrowDropDown, label)
            }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                for ((code, title) in options) {
                    DropdownMenuItem(
                        text = { Text("$code  ·  ${translated(title)}") },
                        onClick = {
                            expanded = false
                            if (value != code) onChange(code)
                        },
                    )
                }
            }
        }
    }
}

/** 用法：输入题目字段。label 为标签，value 为文本，modifier 为布局，lines 为最少行数，limit 为长度上限，onChange 更新草稿。返回值：无。 */
@Composable
private fun EditorField(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    lines: Int = 1,
    limit: Int = 32000,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { if (it.length <= limit) onChange(it) },
        label = { Text(label) },
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        singleLine = lines == 1,
        minLines = lines,
        maxLines = if (lines == 1) 1 else 8,
    )
}
