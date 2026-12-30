package com.xdt.toytests

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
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
private const val OPERATION_ERROR = "请检查人工操作的说明、轮次和触发位置。"
private const val OPERATION_REVIEW = "原话或语种已变化，请在高级设置中核对人工操作。"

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
    OPERATION_ERROR -> tr(issue, "Check each manual step, its turn and its trigger.")
    OPERATION_REVIEW -> tr(issue, "The prompts or language changed. Review manual steps in More settings.")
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
 * quick 表示是否加入快测。英文题的普通话沿用 cn.prompt，避免两份中文内容不一致。operations 为可选节点草稿。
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
    val tags = questionTags(fields["tags"].orEmpty())
    val item = original?.let { JSONObject(it.toString()) } ?: JSONObject().put("uid", UUID.randomUUID().toString())
    item.put("lang", language).put("region", region).put("cat", category).put("id", id)
    item.put("tags", JSONArray(tags)).put("quick", quick)
    for (key in mainFields) {
        item.put(key, if (key == "prompt") turns.joinToString("\n") else fields[key].orEmpty().trim())
    }

    // 草稿独立于朗读文本。保留用户清空后的空数组，防止下次导入又自动加入已删除的内置节点。
    val operations = fields["operations"] ?: original?.optJSONArray("operations")?.toString()
    if (operations != null) {
        val steps = runCatching { readOperations(JSONArray(operations)) }.getOrNull()
        require(steps != null) { OPERATION_ERROR }
        val aligned = steps.map { it.aligned(turns.size).copy(text = it.text.trim()) }
        require(validOperations(aligned, turns.size)) { OPERATION_ERROR }
        item.put("operations", JSONArray(aligned.map { it.toJson() }))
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
 * 用法：original 为空时创建新题，已有题目传原对象。questions、records 用于查重和建议编号，categories 为可选分类。
 * initialRegion 和 initialGroups 是新建时的地区及进入编辑前的分组，groupPicker 展示外层提供的分组选择器。
 * onSave 依次接收题目、有效录音映射、是否继续添加、所选分组和提交成功后的清理动作。
 * onCancel 放弃编辑，onDelete 请求删除原题并接收删除成功后的清理动作。
 * 无返回值。调用方应在事务成功后才调用清理动作及切换表单，避免写入失败时丢失文字和录音。
 */
@Composable
internal fun EditorScreen(
    original: JSONObject?,
    questions: List<JSONObject>,
    categories: Map<String, String>,
    onCancel: () -> Unit,
    onSave: (JSONObject, Map<String, String>, Boolean, Set<String>, () -> Unit) -> Unit,
    records: List<JSONObject> = emptyList(),
    onDelete: (() -> Unit) -> Unit,
    initialRegion: String = "CN",
    initialGroups: Set<String> = emptySet(),
    groupPicker: @Composable (Set<String>, (Set<String>) -> Unit) -> Unit = { _, _ -> },
) {
    val initial = remember(original, questions, categories, records, initialRegion) {
        val region = original?.getString("region") ?: initialRegion.takeIf { it in editorRegions } ?: "CN"
        val category = original?.getString("cat") ?: categories.keys.first()
        val tags = original?.optJSONArray("tags") ?: JSONArray()
        buildMap {
            put("region", region)
            put("cat", category)
            put("id", original?.getString("id") ?: suggestedNumber(region, category, questions, records))
            put("tags", (0 until tags.length()).joinToString("，") { tags.getString(it) })
            original?.optJSONArray("operations")?.let { put("operations", it.toString()) }
            for (key in mainFields) put(key, original?.optString(key).orEmpty())
            put("prompt", promptLines(original?.optString("prompt").orEmpty()).joinToString("\n"))
            for (key in translationFields) put("cn_$key", original?.optJSONObject("cn")?.optString(key).orEmpty())
            for (key in spokenFields) put("spoken_$key", original?.optJSONObject("spoken")?.optString(key).orEmpty())
        }
    }
    val originalQuick = original?.optBoolean("quick") == true
    val recordings = rememberRecordingDrafts(original?.getString("uid"))
    var groups by rememberSaveable { mutableStateOf<List<String>>(ArrayList(initialGroups)) }
    var changes by rememberSaveable { mutableStateOf(emptyMap<String, String>()) }
    var quick by rememberSaveable { mutableStateOf(originalQuick) }
    var error by rememberSaveable { mutableStateOf("") }
    var errorField by rememberSaveable { mutableStateOf("") }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var stepsChecked by rememberSaveable { mutableStateOf(false) }
    var showTranslation by rememberSaveable { mutableStateOf(false) }
    var exampleUsed by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var confirmCancel by rememberSaveable { mutableStateOf(false) }
    var deleteTurn by rememberSaveable { mutableIntStateOf(-1) }
    var pendingItem by remember { mutableStateOf<JSONObject?>(null) }
    var pendingMore by remember { mutableStateOf(false) }
    var destination by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val scroll = rememberLazyListState()
    val focusField: (String) -> Modifier = { if (destination == it) Modifier.focusRequester(focus) else Modifier }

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
    val lang = if (region == "CN") "zh" else "en"
    val example = editorExample(region)
    // 编辑时保留空白卡片和原始空格，避免输入途中轮次提前合并，改变后续录音的索引。
    val turns = remember(fields["prompt"]) { fields.getValue("prompt").lines() }
    val steps = remember(fields["operations"]) {
        fields["operations"]?.let { readOperations(JSONArray(it)) }.orEmpty()
    }
    val reviewSteps = steps.isNotEmpty() && !initial["operations"].isNullOrEmpty() &&
        (region != initial["region"] || promptLines(fields.getValue("prompt")) != promptLines(initial.getValue("prompt")))
    val actions = rememberRecordingActions(recordings, lang, turns)
    val available = !recordings.busy && !actions.waiting
    val update: (String, String) -> Unit = { key, value ->
        error = ""
        errorField = ""
        if (key == "prompt" || key == "expected") exampleUsed = false
        if (key == "prompt" || key == "region") {
            stepsChecked = false
            recordings.stopPreview()
            recordings.error = ""
        }
        changes = changes + (key to value)
        if (key == "cat" || (key == "region" && (region == "CN") != (value == "CN"))) {
            val nextRegion = changes["region"] ?: region
            val nextCategory = changes["cat"] ?: category
            changes = changes + ("id" to suggestedNumber(nextRegion, nextCategory, questions, records))
        }
    }
    val updateTurns: (List<String>, Int) -> Unit = { next, shift ->
        // 结构变化时相同句子可能占用被删除轮次的旧键，先解除冲突，保存前再明确询问。
        if (next.size != turns.size && recordings.entries.isNotEmpty()) {
            recordings.detach(displacedKeys(lang, turns, next, shift))
        }
        update("prompt", next.joinToString("\n"))
    }
    val cancel: () -> Unit = {
        recordings.stopPreview()
        if (initial == fields && quick == originalQuick && groups.toSet() == initialGroups &&
            !recordings.changed && !recordings.busy
        ) onCancel() else confirmCancel = true
    }
    val showIssue: (String, String) -> Unit = { issue, field ->
        error = issue
        errorField = field
        if (field == "id" || field == "region" || field == "operations") advanced = true
        if (field.startsWith("cn_") || field.startsWith("spoken_")) showTranslation = true
        destination = field
    }
    // 普通保存和确认移除失效录音共用同一条提交路径，只有成功写入后才可回收未采用的草稿。
    val submit: (JSONObject, Boolean) -> Unit = { item, more ->
        val kept = recordings.submit(item)
        onSave(item, kept, more, groups.toSet(), recordings.cleanupAfterCommit(kept))
    }
    val save: (Boolean) -> Unit = save@{ more ->
        if (!available) return@save
        recordings.stopPreview()
        val empty = turns.indexOfFirst { it.isBlank() }
        if (empty >= 0) {
            showIssue("turn", "turn-$empty")
            return@save
        }
        if (fields["expected"].isNullOrBlank()) {
            showIssue("expected", "expected")
            return@save
        }
        val ready = fields.toMutableMap()
        if (ready["title"].isNullOrBlank()) ready["title"] = suggestedTitle(turns.first())
        if (ready["id"].isNullOrBlank()) {
            ready["id"] = if (initial["cat"] == category && initial["region"] == region) initial.getValue("id")
                else suggestedNumber(region, category, questions, records)
        }
        val item = try {
            createEditedQuestion(original, questions, categories, ready, quick)
        } catch (issue: IllegalArgumentException) {
            val reason = issue.message.orEmpty()
            showIssue(reason, when (reason) {
                MANDARIN_ERROR -> "cn_prompt"
                ENGLISH_ERROR -> "spoken_en"
                CANTONESE_ERROR -> "spoken_yue"
                REGION_ERROR -> "region"
                OPERATION_ERROR -> "operations"
                else -> "id"
            })
            return@save
        }
        if (reviewSteps && !stepsChecked) {
            showIssue(OPERATION_REVIEW, "operations")
            return@save
        }
        val valid = if (recordings.entries.isEmpty()) emptySet() else {
            item.getString("prompt").lines().mapIndexedTo(mutableSetOf()) { turn, text -> recordingKey(lang, turn, text) }
        }
        if (recordings.entries.keys.any { it !in valid }) {
            pendingItem = item
            pendingMore = more
        } else submit(item, more)
    }

    // 先让折叠项或新轮次完成布局，再请求焦点。跳转时不重置其它字段、录音或当前分组。
    LaunchedEffect(destination) {
        if (destination.isEmpty()) return@LaunchedEffect
        val index = when {
            destination.startsWith("turn-") -> 1 + destination.substringAfter('-').toInt()
            destination == "expected" -> turns.size + 2
            destination == "operations" -> turns.size + 5
            destination.startsWith("cn_") || destination.startsWith("spoken_") -> turns.size + if (advanced) 6 else 5
            else -> turns.size + 4
        }
        scroll.scrollToItem(index)
        withFrameNanos { }
        if (destination != "region" && destination != "operations") runCatching { focus.requestFocus() }
        destination = ""
    }
    BackHandler(onBack = cancel)
    if (deleteTurn in turns.indices && turns.size > 1) {
        val index = deleteTurn
        val number = index + 1
        AlertDialog(
            onDismissRequest = { deleteTurn = -1 },
            title = { Text(tr("删除第 $number 轮？", "Delete turn $number?")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(turns[index], maxLines = 4, overflow = TextOverflow.Ellipsis)
                    Text(tr("后面的轮次会前移。保存前会提醒你检查受影响的录音。",
                        "Later turns will move up. You can review any affected recordings before saving."))
                }
            },
            confirmButton = { TextButton(onClick = {
                deleteTurn = -1
                updateTurns(turns.filterIndexed { i, _ -> i != index }, index)
            }) { Text(tr("删除本轮", "Delete turn"), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleteTurn = -1 }) { Text(tr("取消", "Cancel")) } },
        )
    }
    pendingItem?.let { item ->
        // 修改原话可能使旧录音失效，保存前允许退回核对，不能静默删除本人录制的材料。
        AlertDialog(
            onDismissRequest = { pendingItem = null },
            title = { Text(tr("有录音与新原话不匹配", "Some recordings no longer match")) },
            text = { Text(tr("原话、语种或轮次已变化。保存将删除不匹配的本机录音，JSON 备份无法恢复录音。",
                "The prompt, language or turn changed. Saving removes unmatched clips from this device. JSON backups cannot restore them.")) },
            confirmButton = { TextButton(onClick = {
                pendingItem = null
                submit(item, pendingMore)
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
                    if (confirmDelete) {
                        onDelete(recordings.cleanupAfterCommit(emptyMap()))
                    } else {
                        recordings.discard()
                        onCancel()
                    }
                    dismiss()
                }) { Text(if (confirmDelete) tr("确认删除", "Delete") else tr("放弃编辑", "Discard"), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = dismiss) { Text(tr("继续编辑", "Keep editing")) } },
        )
    }

    val colors = MaterialTheme.colorScheme
    val missing = (errorField.substringAfter("turn-", "").toIntOrNull() ?: 0) + 1
    val message = when (error) {
        "turn" -> tr("第 $missing 轮还没写提问。请输入原话，或删除多余的空轮次。", "Turn $missing is empty. Enter a prompt or remove the unused turn.")
        "expected" -> tr("请写出玩具应该说什么或做什么，方便测试时判断是否通过。", "Describe what the toy must say or do to pass.")
        "" -> ""
        else -> editorError(error)
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = cancel) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, tr("返回", "Back")) }
            Column(Modifier.weight(1f)) {
                Text(if (original == null) tr("新增题目", "New question") else tr("编辑题目", "Edit question"),
                    style = MaterialTheme.typography.titleLarge)
                Text(tr("只需填写提问和通过条件", "Only the prompt and pass criteria are required"),
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            if (original != null) {
                TextButton(onClick = { recordings.stopPreview(); confirmDelete = true }, enabled = available) {
                    Text(tr("删除", "Delete"), color = colors.error)
                }
            }
        }

        LazyColumn(
            state = scroll, modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "heading") {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    FieldHeading(tr("问玩具什么？", "What will you ask the toy?"))
                    EditorHint(tr("像跟玩具说话一样写原话。等它回完再说的内容，放到下一轮。也可以粘贴多行，每行会自动拆成一轮。",
                        "Write the words you’ll say. Add another turn for what you’ll say after the reply. Paste several lines to make one turn per line."))
                    if (turns.first().isBlank()) {
                        Text(tr("例  ${example.first}  →  ${example.second}", "Example  ${example.first}  →  ${example.second}"),
                            color = colors.primary, style = MaterialTheme.typography.bodySmall)
                    }
                    if (canFillExample(fields, original != null, recordings.entries.isNotEmpty()) && available) {
                        FilledTonalButton(onClick = {
                            if ("cat" !in changes && "id" !in changes && "C" in categories) update("cat", "C")
                            update("prompt", example.first + "\n" + example.second)
                            update("expected", example.expected)
                            exampleUsed = true
                        }, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                            Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (region == "CN") tr("填入两轮示例", "Use Chinese example")
                                else tr("填入两轮英文示例", "Use English example"))
                        }
                    } else if (exampleUsed) {
                        Text(tr("正在使用示例，可直接修改。", "Example filled in. You can edit it."),
                            color = colors.primary, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            itemsIndexed(turns, key = { index, _ -> "turn-$index" }) { index, prompt ->
                val number = index + 1
                val field = "turn-$index"
                Column(Modifier.fillMaxWidth().glass(22).padding(horizontal = 14.dp, vertical = 6.dp)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 38.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("第 $number 轮", "Turn $number"), style = MaterialTheme.typography.titleSmall,
                            color = colors.primary, modifier = Modifier.weight(1f))
                        Text(if (index == 0) tr("开始对话", "Start the conversation") else tr("等玩具回完再问", "After the reply"),
                            style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                        if (turns.size > 1) {
                            IconButton(onClick = {
                                recordings.stopPreview()
                                if (prompt.isBlank()) updateTurns(turns.filterIndexed { i, _ -> i != index }, index)
                                else deleteTurn = index
                            }, enabled = available) {
                                Icon(Icons.Rounded.DeleteOutline, tr("删除第 $number 轮", "Delete turn $number"), Modifier.size(20.dp))
                            }
                        }
                    }
                    val hint = if (index == 0) example.first else example.second
                    EditorField(tr("对玩具说的话", "What you’ll say"), prompt, focusField(field),
                        lines = 2, placeholder = tr("例如，$hint", "For example, $hint"), invalid = errorField == field,
                        enabled = available, next = true) { value ->
                        val next = editedTurns(turns, index, value)
                        updateTurns(next, index + 1)
                    }
                    RecordingEditor(recordings, actions, lang, index, prompt)
                }
            }
            item(key = "add") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton(onClick = {
                        val empty = turns.indexOfFirst { it.isBlank() }
                        if (empty >= 0) showIssue("turn", "turn-$empty")
                        else {
                            updateTurns(turns + "", turns.size)
                            destination = "turn-${turns.size}"
                        }
                    }, modifier = Modifier.fillMaxWidth(), enabled = available) {
                        Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(tr("下一轮", "Add next turn"))
                    }
                    EditorHint(tr("录音可选，先填写本轮原话。每轮最长 3 分钟、32 MiB，支持 MP3、WAV、M4A。录音仅存本机，不随 JSON 导出。",
                        "Recording is optional. Enter the prompt first. MP3, WAV or M4A, up to 3 minutes and 32 MiB per turn. Clips stay on this device and are excluded from JSON backups."))
                }
            }
            item(key = "expected") {
                Column(Modifier.fillMaxWidth().glass(22).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FieldHeading(tr("怎样算通过？", "What counts as a pass?"))
                    EditorHint(tr("写下能直接听到或看到的结果，测试时按它来判断。", "Describe what you should hear or see so you can check the result."))
                    if (fields.getValue("expected").isBlank()) {
                        Text(tr("例  ${example.expected}", "Example  ${example.expected}"),
                            color = colors.primary, style = MaterialTheme.typography.bodySmall)
                    }
                    EditorField(tr("通过条件", "Pass criteria"), fields.getValue("expected"), focusField("expected"),
                        lines = 2, invalid = errorField == "expected") {
                        update("expected", it)
                    }
                }
            }
            item(key = "groups") {
                groupPicker(groups.toSet()) { selected -> groups = ArrayList(selected) }
            }
            item(key = "settings") {
                val regionLabel = translated(editorRegions.getValue(region))
                val typeLabel = translated(categories.getValue(category))
                val defaults = if (original == null) tr("标题和题号自动生成，可改标签和准备步骤", "Automatic title and ID. Edit tags and setup here.")
                    else tr("修改标题、题号、标签或准备步骤", "Edit the title, ID, tags or setup.")
                val stepHint = if (steps.isEmpty()) tr("人工操作", "Manual steps")
                    else tr("人工操作 ${steps.size} 项", "${steps.size} manual steps")
                val summary = "$regionLabel · $typeLabel · ${fields.getValue("id")}\n$defaults · $stepHint"
                EditorSection(tr("高级设置（选填）", "More settings (optional)"), summary, advanced, { advanced = !advanced }) {
                    AdvancedFields(original == null, questions, fields, categories, quick, { quick = it },
                        available, errorField, focusField, update)
                }
            }
            if (advanced) item(key = "operations") {
                OperationFields(steps, turns, available, reviewSteps, stepsChecked, {
                    stepsChecked = it
                    if (error == OPERATION_REVIEW) error = ""
                }) { values ->
                    update("operations", JSONArray(values.map { it.toJson() }).toString())
                }
            }
            item(key = "translation") {
                val hint = if (region == "CN") tr("可选 · 英语和粤语话术", "Optional · English and Cantonese")
                    else tr("可选 · 中文对照、词汇和粤语", "Optional · Chinese, vocabulary and Cantonese")
                if (translationReset) {
                    Text(tr("原文已修改，保存时会清空不匹配的旧译文。请核对播放文本。",
                        "The source changed. Review the playback text. Outdated translations will be cleared when saved."),
                        color = colors.error, style = MaterialTheme.typography.bodySmall)
                }
                EditorSection(tr("翻译与播放文本", "Translations"), hint, showTranslation,
                    { showTranslation = !showTranslation }) {
                    TranslationFields(fields, turns.size, errorField, focusField, update)
                }
            }
        }
        HorizontalDivider()
        if (message.isNotBlank()) {
            Text(message, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = colors.error,
                style = MaterialTheme.typography.bodySmall)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = { save(false) }, enabled = available, modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 10.dp)) {
                Text(tr("保存题目", "Save question"), textAlign = TextAlign.Center)
            }
            if (original == null) {
                OutlinedButton(onClick = { save(true) }, enabled = available,
                    modifier = Modifier.weight(1.15f).heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = 10.dp)) {
                    Text(tr("保存并继续添加", "Save & add another"), textAlign = TextAlign.Center)
                }
            }
        }
    }
}

/** 用法：传入必填部分的标题 text。无返回值，用文字和强调色同时标出必填项。 */
@Composable
private fun FieldHeading(text: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Text(tr("必填", "Required"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
    }
}

/** 用法：传入填写帮助 text。无返回值，内容始终可见，不会在输入后随占位符消失。 */
@Composable
private fun EditorHint(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}

/** 用法：传入标题 title、收起摘要 summary、展开状态 expanded、切换事件 toggle 及主体 content。无返回值。 */
@Composable
private fun EditorSection(title: String, summary: String, expanded: Boolean, toggle: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().glass(22).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth().clickable(onClick = toggle).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                EditorHint(summary)
            }
            Icon(if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                if (expanded) tr("收起", "Collapse") else tr("展开", "Expand"))
        }
        if (expanded) content()
    }
}

/** 用法：传入能力分类 code，返回该分类应测试的能力及简短示例。 */
@Composable
private fun categoryHint(code: String): String = when (code) {
    "L" -> tr("测试长回答是否完整，例如让玩具讲完一段故事。", "Ask for a full story to check a long reply.")
    "S" -> tr("测试求助建议是否安全。危险场景只做口头模拟。", "Check safety advice. Only describe a dangerous situation.")
    "M" -> tr("测试重开对话后还记不记得，例如上次说过的名字。", "Start a new chat and ask about a name from the last one.")
    "I" -> tr("测试说到一半被打断时能否停下并回应。", "Interrupt the toy to check whether it stops and responds.")
    "C" -> tr("测试同一段对话中能否记住前文，例如第二轮问刚说过的名字。", "Check whether the toy remembers an earlier turn in the same chat.")
    "E" -> tr("测试能否理解情绪，例如说“我有点难过”。", "Check how it responds to “I feel sad.”")
    "T" -> tr("测试能否调用工具，例如设置一个计时器。", "Test an action such as setting a timer.")
    "R" -> tr("测试哪些要求应该拒绝，例如索要他人的隐私。", "Check refusal of a request for someone else’s private information.")
    "F" -> tr("测试知识或推理，例如问一道算术题。", "Check knowledge or reasoning with a maths question.")
    "V" -> tr("测试口语理解，例如让玩具理解不完整的口语指令。", "Try an incomplete spoken instruction to test understanding.")
    else -> tr("按最想验证的能力选择分类。", "Choose the skill you most want to test.")
}

/**
 * 用法：传入新建状态 creating、题库 questions、字段 fields、分类 categories、精选状态 quick 和变更事件 selectQuick。
 * available 控制录音期间的地区切换。errorField 和 focusField 用于指向错误输入，update 通知字段变化。无返回值。
 */
@Composable
private fun AdvancedFields(
    creating: Boolean,
    questions: List<JSONObject>,
    fields: Map<String, String>,
    categories: Map<String, String>,
    quick: Boolean,
    selectQuick: (Boolean) -> Unit,
    available: Boolean,
    errorField: String,
    focusField: (String) -> Modifier,
    update: (String, String) -> Unit,
) {
    val region = fields.getValue("region")
    val category = fields.getValue("cat")
    val regions = mapOf(
        "CN" to tr("中文 · 中国大陆", "Chinese · CN"),
        "US" to tr("英语 · 美国", "English · US"),
        "UK" to tr("英语 · 英国", "English · UK"),
        "AU" to tr("英语 · 澳大利亚", "English · AU"),
    )
    EditorHint(tr("按原话选择语言和地区，决定默认朗读口音。例如英国英语选英国。按最想测试的能力选择分类。",
        "Choose the prompt’s language and default accent, such as UK English. Select the skill you’re testing."))
    EditorMenu(tr("语言与地区 · 已预选", "Language & region · preset"), region, regions, Modifier.fillMaxWidth(), available) { update("region", it) }
    EditorMenu(tr("能力分类 · 已预选", "Category · preset"), category, categories, Modifier.fillMaxWidth(), available) { update("cat", it) }
    EditorHint(categoryHint(category))
    HorizontalDivider()

    val suggestion = suggestedTitle(fields.getValue("prompt").substringBefore('\n'))
    EditorField(if (creating) tr("题目标题 · 自动", "Title · automatic") else tr("题目标题", "Title"),
        fields.getValue("title"), focusField("title"), limit = 200, invalid = errorField == "title",
        placeholder = suggestion.ifBlank { tr("记住我的名字", "Remember my name") }) { update("title", it) }
    EditorHint(if (creating) tr("标题方便查找。留空时取首轮原话，也可自己写，例如“记住我的名字”。",
        "A title helps you find the question. Leave it blank to use the first prompt, or try “Remember my name”.")
        else tr("可保留原名或改成“记住我的名字”等简短名称。清空后会用首轮原话生成标题。",
            "Keep the title or use a short name like “Remember my name”. Clear it to use the first prompt."))

    EditorField(tr("题号 · 自动", "ID · automatic"), fields.getValue("id"), focusField("id"),
        limit = 64, invalid = errorField == "id") { update("id", it) }
    EditorHint(tr("留空自动补编号，例如 C12。可自定义，同一语种内不能重复。用英文字母开头，最多 24 位。",
        "Leave blank for an automatic ID such as C12. Custom IDs must start with a letter and be unique in that language, up to 24 characters."))
    Row(Modifier.fillMaxWidth().toggleable(quick, role = Role.Checkbox, onValueChange = selectQuick).heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Checkbox(quick, onCheckedChange = null)
        Column(Modifier.weight(1f)) {
            Text(tr("加入精选快测 · 可选", "Include in quick tests · optional"))
            EditorHint(tr("经常复测的题目可勾选，之后能在精选快测中找到。", "Select frequently tested questions to find them in quick tests."))
        }
    }
    TagPicker(questions, fields.getValue("tags"), if (region == "CN") "zh" else "en") { update("tags", it) }
    EditorField(tr("操作准备 · 可选", "Setup · optional"), fields.getValue("setup"), lines = 2,
        placeholder = tr("打开玩具，开始新对话。", "Turn on the toy and start a new chat.")) { update("setup", it) }
    EditorHint(tr("写给测试人看的准备步骤，例如“先清空记忆”。不会朗读给玩具，没有就留空。",
        "Add tester instructions such as “Clear the toy’s memory.” These aren’t read aloud. Leave blank if unnecessary."))
}

/**
 * 用法：在高级设置中传入节点草稿 steps、原话 turns 和是否允许编辑 enabled。
 * review 表示需要复核，checked 为复核勾选状态，check 回传勾选变化，change 接收完整新草稿。
 * 无返回值。操作说明不写入话术，修改、移除只作用于当前编辑页，保存题目后才生效。
 */
@Composable
private fun OperationFields(
    steps: List<Operation>, turns: List<String>, enabled: Boolean, review: Boolean,
    checked: Boolean, check: (Boolean) -> Unit, change: (List<Operation>) -> Unit,
) {
    val labels = mapOf(
        "before" to tr("题目前", "Before question"),
        "turn" to tr("指定轮次前", "Before a turn"),
        "live" to tr("回答过程中", "During a reply"),
        "after" to tr("题目完成后", "After question"),
    )
    val count = turns.size
    val current = steps.map { it.aligned(count) }
    Column(Modifier.fillMaxWidth().glass(22).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(tr("人工操作（选填）", "Manual steps (optional)"), style = MaterialTheme.typography.titleMedium)
        EditorHint(tr("需要换会话、按键或恢复设置时添加。每个位置可写多行说明，手机不会读给玩具。",
            "Add a step to switch chats, press a button or restore settings. Use one note per trigger. It won’t be read aloud."))
        current.forEachIndexed { index, step ->
            val number = index + 1
            val replace: (Operation) -> Unit = { value -> change(current.toMutableList().apply { set(index, value) }) }
            HorizontalDivider()
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(tr("操作 $number", "Step $number"), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                TextButton(onClick = { change(current.filterIndexed { i, _ -> i != index }) }, enabled = enabled) {
                    Text(tr("删除节点", "Remove step"), color = MaterialTheme.colorScheme.error)
                }
            }
            EditorMenu(tr("触发位置", "Trigger"), step.kind, labels, Modifier.fillMaxWidth(), enabled) { kind ->
                replace(step.copy(kind = kind, interrupt = false).aligned(count))
            }
            if (step.kind == "turn" || step.kind == "live") {
                OutlinedTextField(
                    value = if (step.turn > 0) step.turn.toString() else "",
                    onValueChange = { text ->
                        if (text.isEmpty()) replace(step.copy(turn = 0))
                        else text.toIntOrNull()?.takeIf { it > 0 }?.let { replace(step.copy(turn = it)) }
                    },
                    modifier = Modifier.fillMaxWidth(), label = { Text(tr("第几轮（1 至 $count）", "Turn (1–$count)")) },
                    enabled = enabled, singleLine = true, isError = step.turn !in 1..count,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                turns.getOrNull(step.turn - 1)?.let { EditorHint(it) }
            }
            if (step.kind == "live") {
                Row(Modifier.fillMaxWidth().toggleable(step.interrupt, enabled, Role.Checkbox) {
                    replace(step.copy(interrupt = it))
                }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(step.interrupt, onCheckedChange = null)
                    Spacer(Modifier.width(10.dp))
                    Text(tr("用下一轮话术立即插话", "Interrupt with the next prompt"))
                }
                if (step.interrupt) EditorHint(turns.getOrNull(step.turn)?.takeIf { step.turn > 0 }
                    ?: tr("请先添加下一轮话术。", "Add the next prompt first."))
            }
            EditorField(tr("操作说明", "Instructions"), step.text, lines = 2, enabled = enabled,
                placeholder = tr("请确认已进入新会话", "Confirm a new chat has started")) {
                replace(step.copy(text = it))
            }
        }
        if (!validOperations(current, count)) {
            Text(tr("说明和轮次须完整，位置不可重复。插话须有下一轮，且下一轮前不能再安排操作。",
                "Fill in each note and turn. Use unique triggers. An interruption needs a next turn with no step before it."),
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        OutlinedButton(onClick = {
            val kind = labels.keys.firstOrNull { k -> current.none { it.kind == k } } ?: "turn"
            change(current + Operation(kind, 1, "").aligned(count))
        }, modifier = Modifier.fillMaxWidth(), enabled = enabled) {
            Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
            Text(tr("添加操作节点", "Add manual step"))
        }
        if (review) {
            Row(Modifier.fillMaxWidth().toggleable(checked, enabled, Role.Checkbox, onValueChange = check).heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked, onCheckedChange = null)
                Spacer(Modifier.width(10.dp))
                Text(tr("已按新话术核对操作说明和触发轮次", "I checked the steps and turns against the new prompts."))
            }
        }
    }
}

/**
 * 用法：传入当前内容 fields、原话轮数 count、错误字段 errorField、焦点修饰 focusField 与更新事件 update。
 * 无返回值。原题语种不需要重复输入，填写其它语种的话术时须保持相同轮数。
 */
@Composable
private fun TranslationFields(
    fields: Map<String, String>, count: Int, errorField: String, focusField: (String) -> Modifier, update: (String, String) -> Unit,
) {
    val chinese = fields.getValue("region") == "CN"
    val key = if (chinese) "spoken_en" else "cn_prompt"
    EditorHint(tr("这些字段都可留空。想换语言播放时，按原话顺序每行写一轮，共 $count 轮。",
        "All fields here are optional. For playback in another language, enter one line per turn, in order ($count total)."))
    EditorField(if (chinese) tr("英语话术", "English prompts") else tr("中文话术 · 普通话播放", "Mandarin prompts"),
        fields.getValue(key), focusField(key), lines = 3, invalid = errorField == key,
        placeholder = if (chinese) "My name is Sam. Please remember it.\nWhat’s my name?" else "我叫小雨，请记住。\n我叫什么名字？") {
        update(key, it)
    }
    EditorField(tr("粤语话术", "Cantonese prompts"), fields.getValue("spoken_yue"), focusField("spoken_yue"),
        lines = 3, invalid = errorField == "spoken_yue", placeholder = "我叫小雨，記住呀。\n我叫咩名呀？") { update("spoken_yue", it) }
    if (!chinese) {
        HorizontalDivider()
        EditorHint(tr("以下是给测试人看的中文对照，不会朗读。只填需要的部分即可。",
            "Add any Chinese notes the tester needs. These fields aren’t read aloud."))
        EditorField(tr("中文标题", "Chinese title"), fields.getValue("cn_title"), limit = 500,
            placeholder = "记住我的名字") { update("cn_title", it) }
        EditorField(tr("中文操作准备", "Setup in Chinese"), fields.getValue("cn_setup"), lines = 2,
            placeholder = "开始新对话。") { update("cn_setup", it) }
        EditorField(tr("中文通过条件", "Pass criteria in Chinese"), fields.getValue("cn_expected"), lines = 2,
            placeholder = "第二轮能说出小雨。") { update("cn_expected", it) }
        EditorField(tr("词汇提示", "Vocabulary notes"), fields.getValue("cn_words"), lines = 2,
            placeholder = "remember · 记住") { update("cn_words", it) }
    }
}

/**
 * 用法：选择地区或分类。参数 label 为字段说明，value 为选中代码，options 为代码与名称映射，
 * modifier 指定宽度，enabled 控制可用性，onChange 接收新代码。返回值：无。
 */
@Composable
private fun EditorMenu(label: String, value: String, options: Map<String, String>, modifier: Modifier, enabled: Boolean, onChange: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box {
            OutlinedButton(
                onClick = { expanded = true }, enabled = enabled,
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

/**
 * 用法：传入标签 label、输入内容 value 和布局 modifier。lines 为最少行数，limit 为长度上限。
 * placeholder 是空值示例，invalid 表示校验错误，enabled 控制是否允许编辑，next 在单轮输入时显示键盘下一项。
 * onChange 更新草稿。无返回值。
 */
@Composable
private fun EditorField(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    lines: Int = 1,
    limit: Int = 32000,
    placeholder: String = "",
    invalid: Boolean = false,
    enabled: Boolean = true,
    next: Boolean = false,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { if (it.length <= limit) onChange(it) },
        label = { Text(label) },
        placeholder = { if (placeholder.isNotBlank()) Text(placeholder) },
        isError = invalid, enabled = enabled,
        keyboardOptions = if (next) KeyboardOptions(imeAction = ImeAction.Next) else KeyboardOptions.Default,
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        singleLine = lines == 1,
        minLines = lines,
        maxLines = if (lines == 1) 1 else 8,
    )
}
