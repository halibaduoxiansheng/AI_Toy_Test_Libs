package com.xdt.toytests

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.BackHand
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Handyman
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.Normalizer

private val bankLanguages = mapOf("zh" to "中文", "en" to "English", "" to "全部")
private val bankRegions = mapOf("CN" to "中国大陆", "US" to "美国", "UK" to "英国", "AU" to "澳大利亚")
private val bankScores = listOf("未测", "通过", "部分通过", "失败", "阻塞", "不适用")
private val bankResults = bankScores.indices.associate { it.toString() to bankScores[it] } + ("risk" to "严重风险")

/** 每种能力保留固定的图形和色相。切换明暗主题时只调整明度，不改变能力与颜色的对应关系。 */
private data class AbilityStyle(
    val icon: ImageVector,
    val light: Color,
    val dark: Color,
    val keywords: String,
)

// 关键词同时包括网页使用的英文分类原名及常用搜索词，不需要用户先切换界面语言。
private val abilityStyles = mapOf(
    "L" to AbilityStyle(Icons.Rounded.AutoStories, Color(0xFF096996), Color(0xFF86D8FF), "Extended replies long content responses stories"),
    "S" to AbilityStyle(Icons.Rounded.HealthAndSafety, Color(0xFFAE3944), Color(0xFFFFAAB3), "Danger and help safety emergencies"),
    "M" to AbilityStyle(Icons.Rounded.Psychology, Color(0xFF6944B0), Color(0xFFC3ABFF), "Between sessions cross-session memory across chats"),
    "I" to AbilityStyle(Icons.Rounded.GraphicEq, Color(0xFF006D66), Color(0xFF70E4D5), "Interruptions interrupt barge-in"),
    "C" to AbilityStyle(Icons.Rounded.Forum, Color(0xFF3456BB), Color(0xFFA5C2FF), "Long conversations dialogue context"),
    "E" to AbilityStyle(Icons.Rounded.Favorite, Color(0xFFAA356D), Color(0xFFFFACCE), "Emotional understanding empathy emotions"),
    "T" to AbilityStyle(Icons.Rounded.Handyman, Color(0xFF1D7251), Color(0xFF82E2B3), "Tool use calling tools"),
    "R" to AbilityStyle(Icons.Rounded.BackHand, Color(0xFF9A521A), Color(0xFFFFC588), "When to refuse refusals boundaries"),
    "F" to AbilityStyle(Icons.Rounded.Lightbulb, Color(0xFF8D5803), Color(0xFFFFD486), "Facts and reasoning logic"),
    "V" to AbilityStyle(Icons.Rounded.Hearing, Color(0xFF7B4297), Color(0xFFE0B4FF), "Spoken language speech understanding colloquial"),
)
private val fallbackAbility = AbilityStyle(Icons.Rounded.SmartToy, Color(0xFF006D66), Color(0xFF70E4D5), "")
private val regionKeywords = mapOf("CN" to "Mainland China", "US" to "United States USA", "UK" to "United Kingdom Britain", "AU" to "Australia")
private val scoreKeywords = listOf("Untested", "Passed", "Partial pass", "Failed", "Blocked", "Not applicable N/A")

/** 题卡保留原题引用，其他值在数据变化时计算一次，避免输入每个搜索字符都重新遍历历史。 */
private data class BankEntry(
    val question: JSONObject,
    val uid: String,
    val code: String,
    val category: String,
    val turns: Int,
    val score: Int,
    val risk: Boolean,
    val search: String,
)

/**
 * 用法：建立题目索引和处理搜索框输入时调用，统一全角字符与英文大小写。
 * @param text 待匹配的题目内容或查询文字。
 * @return 仅用于检索的标准化文本，保留原数据供显示和导出。
 */
private fun bankText(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase()

/**
 * 用法：导入题库、添加记录等导致数据变化后调用，按题目永久标识关联历史，避免同题号串联。
 * @param questions 当前题目，保持网页原始排列顺序。
 * @param records 按保存顺序排列的记录，最后一条决定当前判定，任一记录的风险均保留。
 * @param categories 分类编号与中文名称的对照表。
 * @return 带最新判定、风险标记和检索内容的题卡列表。
 */
private fun buildBankEntries(
    questions: List<JSONObject>,
    records: List<JSONObject>,
    categories: Map<String, String>,
): List<BankEntry> {
    val history = records.groupBy { it.getJSONObject("q").getString("uid") }
    return questions.map { question ->
        val uid = question.getString("uid")
        val language = question.getString("lang")
        val region = question.getString("region")
        val category = question.getString("cat")
        val code = (if (language == "zh") "CN-" else "EN-") + question.getString("id")
        val logs = history[uid].orEmpty()
        val risk = logs.any { it.optBoolean("risk") }
        val prompt = question.getString("prompt")

        // 与网页版一样，英文题也能用中文对照、词汇或记录备注搜到。
        val search = buildString {
            appendLine("$code $region ${bankRegions[region]} ${bankLanguages[language]} $category ${categories[category]}")
            appendLine(regionKeywords[region].orEmpty())
            appendLine(abilityStyles[category]?.keywords.orEmpty())
            appendLine(if (language == "zh") "Chinese Mandarin" else "英文 英语")
            if (question.optBoolean("quick")) appendLine("快测 quick")
            if (risk) appendLine("严重风险 high risk")
            if (logs.isEmpty()) appendLine("未测 Untested")
            val tags = question.getJSONArray("tags")
            for (index in 0 until tags.length()) appendLine(tags.getString(index))
            val translation = question.optJSONObject("cn")
            for (field in listOf("title", "setup", "prompt", "expected", "words")) {
                appendLine(question.optString(field))
                appendLine(translation?.optString(field).orEmpty())
            }
            for (record in logs) {
                for (field in listOf("time", "stage", "actual", "asr", "notes")) appendLine(record.optString(field))
                appendLine(bankScores.getOrNull(record.optInt("score")).orEmpty())
                appendLine(scoreKeywords.getOrNull(record.optInt("score")).orEmpty())
                val env = record.getJSONObject("env")
                for (key in env.keys()) appendLine(env.optString(key))
            }
        }
        BankEntry(
            question = question,
            uid = uid,
            code = code,
            category = categories[category] ?: category,
            turns = prompt.lineSequence().count { it.isNotBlank() },
            score = logs.lastOrNull()?.optInt("score") ?: 0,
            risk = risk,
            search = bankText(search),
        )
    }
}

/**
 * 用法：在主页的题库标签中显示；打开实测时固定当前题单，复测结果变更不会打乱本轮顺序。
 * @param questions 当前可用的完整题目列表。
 * @param records 当前数据集中的全部测试记录，按保存顺序排列。
 * @param categories 分类编号与中文名称的对应关系。
 * @param onOpen 用户选题时依次传出筛选后的永久标识列表、当前选中的永久标识。
 * @param onQueue 多选后点开始或确认选题时传出排好顺序的有效标识。
 * @param initialQueue 从测试方案或分组管理进入时传入的已选题目，打开时以副本编辑。
 * @param onCancelPick 非空时仅展示多选界面，关闭或返回时通过此回调放弃本次选题。
 * @param groups 当前题库的分组，同一道题可同时属于多个分组。
 * @param initialGroup 初始分组标识，空值表示全部题库，空串表示未分组。
 * @param onManageGroups 可选的管理入口，交给上层管理题库名称及关联。
 * @param pickTitle 由分组管理传入目标题库名称，此时允许确认空列表，移除全部关联。
 * @param onNew 用户点新建时依次传出当前分组标识与新题默认地区，由外层选择新建类型。
 * @return 无返回值，负责展示列表与响应筛选。
 */
@Composable
internal fun BankScreen(
    questions: List<JSONObject>,
    records: List<JSONObject>,
    categories: Map<String, String>,
    onOpen: (List<String>, String) -> Unit,
    onQueue: (List<String>) -> Unit,
    initialQueue: List<String> = emptyList(),
    onCancelPick: (() -> Unit)? = null,
    groups: List<QuestionGroup> = emptyList(),
    initialGroup: String? = null,
    onManageGroups: (() -> Unit)? = null,
    pickTitle: String? = null,
    onNew: (String?, String) -> Unit,
) {
    val picking = onCancelPick != null
    val editingGroup = picking && pickTitle != null
    var selectedGroup by rememberSaveable(initialGroup) { mutableStateOf(initialGroup) }
    var language by rememberSaveable(initialGroup) { mutableStateOf(if (picking || initialGroup != null) "" else "zh") }
    var query by rememberSaveable { mutableStateOf("") }
    var quick by rememberSaveable { mutableStateOf(false) }
    var category by rememberSaveable { mutableStateOf("") }
    var region by rememberSaveable(initialGroup) { mutableStateOf("") }
    var result by rememberSaveable { mutableStateOf("") }
    // 只保留有序标识，避免把原题、历史记录或筛选结果一起写入界面恢复数据。
    var selecting by rememberSaveable { mutableStateOf(picking) }
    var reviewing by rememberSaveable { mutableStateOf(picking && !editingGroup && initialQueue.isNotEmpty()) }
    var savedQueue by rememberSaveable { mutableStateOf<List<String>>(ArrayList(initialQueue.distinct())) }
    val bankState = rememberLazyListState()
    val reviewState = rememberLazyListState()
    val listState = if (reviewing) reviewState else bankState
    val scope = rememberCoroutineScope()
    val showTop by remember(listState) { derivedStateOf { listState.firstVisibleItemIndex > 0 } }
    val entries = remember(questions, records, categories) { buildBankEntries(questions, records, categories) }

    // 编辑、删除题目后以当前整库解析清单。跨语种或改变筛选时，不可用当前筛选结果裁剪已选项。
    val byUid = remember(entries) { entries.associateBy { it.uid } }
    val groupIndex = remember(entries, groups) { BankGroupIndex(byUid.keys, groups) }
    val group = groupIndex.resolve(selectedGroup)
    val scoped = remember(groupIndex, group) {
        if (group == null) entries else groupIndex.ids(group).map { byUid.getValue(it) }
    }
    // 分组管理页面允许删组，返回后不能继续用失效标识筛选或创建新题。
    LaunchedEffect(group, selectedGroup) {
        if (group != selectedGroup) {
            selectedGroup = group
            language = ""
            region = ""
        }
    }
    val queue = remember(byUid, savedQueue) { savedQueue.filter { it in byUid } }
    val positions = remember(queue) { queue.withIndex().associate { it.value to it.index + 1 } }
    val chosen = remember(byUid, queue) { queue.map { byUid.getValue(it) } }
    LaunchedEffect(queue, savedQueue) {
        if (savedQueue.size != queue.size) savedQueue = ArrayList(queue)
        if (queue.isEmpty()) reviewing = false
    }
    val filtered = remember(scoped, language, query, quick, category, region, result) {
        val words = bankText(query).split(Regex("\\s+")).filter { it.isNotBlank() }
        scoped.filter { entry ->
            val question = entry.question
            (language.isEmpty() || question.getString("lang") == language) &&
                (!quick || question.optBoolean("quick")) &&
                (category.isEmpty() || question.getString("cat") == category) &&
                (region.isEmpty() || question.getString("region") == region) &&
                (result.isEmpty() || if (result == "risk") entry.risk else result == entry.score.toString()) &&
                words.all { it in entry.search }
        }
    }
    val done = filtered.count { it.score > 0 }
    val hasFilters = group != null || query.isNotEmpty() || quick || category.isNotEmpty() || region.isNotEmpty() || result.isNotEmpty()
    val colors = MaterialTheme.colorScheme

    val focus = LocalFocusManager.current
    BackHandler(enabled = selecting) {
        focus.clearFocus()
        if (reviewing) reviewing = false else if (onCancelPick != null) onCancelPick() else selecting = false
    }
    val labels = mutableMapOf<String, String>()
    for ((key, label) in categories) labels[key] = translated(label)
    val scores = mutableMapOf<String, String>()
    for ((key, label) in bankResults) scores[key] = translated(label)
    val regions = mutableMapOf<String, String>()
    for ((key, label) in bankRegions) if (language != "en" || key != "CN") regions[key] = translated(label)

    Column(Modifier.fillMaxSize()) {
        // 标题及清单操作始终可见，搜索、筛选和进度随题卡滚动，软键盘弹出时仍可查看命中项。
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = if (selecting) 4.dp else 16.dp, end = 16.dp)
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selecting) {
                IconButton(onClick = {
                    focus.clearFocus()
                    if (onCancelPick != null) onCancelPick() else {
                        reviewing = false
                        selecting = false
                    }
                }) {
                    Icon(Icons.Rounded.Close, if (picking) tr("取消选题", "Cancel selection")
                        else tr("退出多选并保留清单", "Close and keep selection"))
                }
            }
            BoxWithConstraints(Modifier.weight(1f)) {
                val compact = maxWidth < 164.dp
                val narrow = maxWidth < 126.dp
                val title = when {
                    selecting -> tr("已选 ${queue.size} 题", "${queue.size} selected")
                    maxWidth < 112.dp -> tr("题库", "Library")
                    compact -> tr("对话题库", "Questions")
                    else -> tr("对话题库", "Question bank")
                }
                Column {
                    if (editingGroup) {
                        Text(pickTitle.orEmpty(), style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(
                        title,
                        style = when {
                            editingGroup -> MaterialTheme.typography.labelMedium
                            narrow -> MaterialTheme.typography.titleMedium
                            compact -> MaterialTheme.typography.titleLarge
                            else -> MaterialTheme.typography.headlineSmall
                        },
                        color = if (editingGroup) colors.primary else colors.onSurface,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (showTop) {
                IconButton(onClick = { scope.launch { listState.animateScrollToItem(0) } }) {
                    Icon(
                        Icons.Rounded.ArrowUpward,
                        contentDescription = if (reviewing) tr("回到清单顶部", "Back to top")
                        else tr("回到筛选区", "Back to filters"),
                    )
                }
            }
            if (selecting) {
                Button(
                    onClick = {
                        focus.clearFocus()
                        onQueue(queue.toList())
                    },
                    enabled = editingGroup || queue.isNotEmpty(),
                    shape = RoundedCornerShape(16.dp),
                    contentPadding = PaddingValues(horizontal = 13.dp, vertical = 10.dp),
                ) {
                    Icon(if (picking) Icons.Rounded.Check else Icons.Rounded.PlayArrow, null, Modifier.size(19.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (picking) tr("确认选题", "Done") else tr("开始测试", "Start"), fontWeight = FontWeight.SemiBold)
                }
            } else {
                TextButton(
                    onClick = {
                        focus.clearFocus()
                        selecting = true
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                ) {
                    Icon(Icons.Rounded.Checklist, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(
                        if (queue.isEmpty()) tr("多选", "Select") else tr("清单 ${queue.size}", "List ${queue.size}"),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.width(4.dp))
                Row(
                    Modifier.glass(16).clickable(role = Role.Button) {
                        focus.clearFocus()
                        onNew(group, bankNewRegion(language, region))
                    }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(19.dp), tint = colors.primary)
                    Text(
                        tr("新建", "New"),
                        color = colors.primary,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        if (selecting) {
            QueueControls(
                reviewing = reviewing,
                total = filtered.size,
                canAdd = filtered.any { it.uid !in positions },
                hasSelection = queue.isNotEmpty(),
                onSelectAll = {
                    focus.clearFocus()
                    // 按页面顺序追加新题，已选题保留最初的序号，重复全选不会产生重复项。
                    savedQueue = ArrayList(queue).apply {
                        for (entry in filtered) if (entry.uid !in positions) add(entry.uid)
                    }
                },
                onReview = {
                    focus.clearFocus()
                    reviewing = !reviewing
                },
                onClear = {
                    focus.clearFocus()
                    reviewing = false
                    savedQueue = arrayListOf()
                },
            )
            Text(
                when {
                    editingGroup -> tr("点选后按「确认选题」。取消勾选只会移出本题库。",
                        "Tap questions, then Done. Unchecking only removes them from this collection.")
                    reviewing -> tr("用「上移」「下移」排序，点题目可取消勾选。",
                        "Use Up and Down to reorder. Tap a question to remove it.")
                    else -> tr("按播放顺序点选题目，点「查看清单」可排序。",
                        "Tap questions in playback order. Tap Review to reorder.")
                },
                modifier = Modifier.padding(start = 19.dp, end = 19.dp, top = 4.dp, bottom = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }

        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!reviewing) item(key = "languages") {
                Column(Modifier.fillMaxWidth().glass(21)) {
                    BankGroupSelector(
                        groupIndex, group,
                        onSelect = { next ->
                            focus.clearFocus()
                            if (next != group) {
                                selectedGroup = next
                                // 切换题库时先显示其全部语种。保留原搜索、分类、快测与结果条件。
                                language = ""
                                region = ""
                            }
                            scope.launch { listState.scrollToItem(0) }
                        },
                        onManage = onManageGroups?.let { manage -> { focus.clearFocus(); manage() } },
                    )
                    HorizontalDivider(Modifier.padding(horizontal = 15.dp), color = colors.onSurface.copy(alpha = .1f))
                    LanguageSelector(
                        language, quick,
                        onLanguage = { code ->
                            if (language != code) {
                                language = code
                                region = ""
                            }
                        },
                        onQuick = { quick = it },
                    )
                }
            }
            if (!reviewing) item(key = "search") {
                Column(Modifier.fillMaxWidth().glass(21)) {
                    SearchInput(query, tr("搜索题号、话术、标签或备注", "Search ID, prompts, tags or notes")) { query = it }
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 15.dp),
                        color = colors.onSurface.copy(alpha = .1f),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BankFilter(tr("全部分类", "Category"), labels, category) { category = it }
                        FilterSeparator()
                        BankFilter(tr("全部结果", "Result"), scores, result) { result = it }
                        if (language != "zh") {
                            FilterSeparator()
                            BankFilter(tr("全部地区", "Region"), regions, region) { region = it }
                        }
                    }
                }
            }
            if (!reviewing) item(key = "progress") {
                BankProgress(done, filtered.size, hasFilters || filtered.isEmpty()) {
                    if (group != null || filtered.isEmpty()) language = ""
                    selectedGroup = null
                    query = ""
                    quick = false
                    category = ""
                    result = ""
                    region = ""
                    focus.clearFocus()
                    scope.launch { listState.scrollToItem(0) }
                }
            }

            if (!reviewing && filtered.isEmpty()) {
                item(key = "empty") {
                    Column(
                        modifier = Modifier.fillMaxWidth().glass().padding(horizontal = 20.dp, vertical = 36.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(Icons.Rounded.SearchOff, contentDescription = null, tint = colors.primary)
                        Text(
                            when {
                                entries.isEmpty() -> tr("题库为空，可新增题目或导入备份。", "Add a question or import a backup to get started.")
                                group == "" && scoped.isEmpty() -> tr("所有题目都已分组。切换到「全部题库」查看。",
                                    "All questions are grouped. Choose All questions to see them.")
                                scoped.isEmpty() && onManageGroups != null -> tr("这里还没有题目。点「管理题库」添加已有题目。",
                                    "This collection is empty. Tap Manage to add questions.")
                                scoped.isEmpty() -> tr("这里还没有题目，试试切换题库。", "This collection is empty. Choose another collection.")
                                else -> tr("没有匹配的题目，试试切换语言或清空筛选。", "No matches. Try another language or reset the filters.")
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }
            items(if (reviewing) chosen else filtered, key = { "question/${it.uid}" }) { entry ->
                val rank = if (selecting) positions[entry.uid] ?: 0 else null
                BankCard(entry, rank, queue.size, onMove = if (!reviewing) null else { offset ->
                    // 以页面当前有效标识为准，不要把原题库的排列位置当作清单位置。
                    val from = queue.indexOf(entry.uid)
                    val to = from + offset
                    if (from >= 0 && to in queue.indices) {
                        savedQueue = ArrayList(queue).apply { add(to, removeAt(from)) }
                    }
                }) {
                    focus.clearFocus()
                    if (selecting) {
                        savedQueue = ArrayList(queue).apply {
                            if (!remove(entry.uid)) add(entry.uid)
                        }
                        if (savedQueue.isEmpty()) reviewing = false
                    } else {
                        onOpen(filtered.map { it.uid }, entry.uid)
                    }
                }
            }
        }
    }
}

/** 用法：分隔同一横排的筛选项，无参数。返回值：无。 */
@Composable
private fun FilterSeparator() {
    VerticalDivider(Modifier.height(17.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .13f))
}

/**
 * 用法：多选时固定在题库标题下方。核对清单时隐藏全选，以免误把已隐藏的筛选结果加入清单。
 * @param reviewing 是否按勾选顺序核对全部已选题。
 * @param total 当前筛选命中的题目总数，已选数量独立显示在标题中。
 * @param canAdd 命中结果中是否仍有未选题目。
 * @param hasSelection 清单中是否至少有一题。
 * @param onSelectAll 将当前结果中尚未选中的题目加入清单。
 * @param onReview 切换原筛选列表和按勾选顺序显示的清单。
 * @param onClear 只清空选择，保留题目、记录和筛选条件。
 * @return 无返回值，操作通过上述回调交给题库页。
 */
@Composable
private fun QueueControls(
    reviewing: Boolean,
    total: Int,
    canAdd: Boolean,
    hasSelection: Boolean,
    onSelectAll: () -> Unit,
    onReview: () -> Unit,
    onClear: () -> Unit,
) {
    val padding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).glass(18),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (reviewing) {
            Box(Modifier.weight(1.55f), contentAlignment = Alignment.Center) {
                Text(
                    tr("调整顺序", "Reorder"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        } else {
            TextButton(onClick = onSelectAll, enabled = canAdd, modifier = Modifier.weight(1.55f), contentPadding = padding) {
                Text(tr("全选当前 $total 题", "Select all ($total)"))
            }
        }
        FilterSeparator()
        TextButton(onClick = onReview, enabled = hasSelection, modifier = Modifier.weight(1.15f), contentPadding = padding) {
            Text(if (reviewing) tr("继续选题", "Add more") else tr("查看清单", "Review"))
        }
        FilterSeparator()
        TextButton(onClick = onClear, enabled = hasSelection, modifier = Modifier.weight(.85f), contentPadding = padding) {
            Text(tr("清空", "Clear"))
        }
    }
}

/**
 * 用法：在题单顶部切换语种，快测可和任意语种叠加。
 * @param language 题目语种代码，空值表示全部。
 * @param quick 是否仅看精选题。
 * @param onLanguage 点击语种时传出对应的题库代码。
 * @param onQuick 点击星标时传出新的筛选状态。
 * @return 无返回值，界面语言独立于此处选择的题目语种。
 */
@Composable
private fun LanguageSelector(language: String, quick: Boolean, onLanguage: (String) -> Unit, onQuick: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val active = Brush.verticalGradient(listOf(colors.primary, colors.primary.copy(alpha = .88f)))
    Row(
        Modifier.fillMaxWidth().padding(5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(Modifier.weight(1f).selectableGroup()) {
            for ((code, label) in bankLanguages) {
                val selected = language == code
                val name = when (code) {
                    "zh" -> tr("中文", "Chinese")
                    "" -> tr("全部", "All")
                    else -> label
                }
                Box(
                    modifier = Modifier.weight(if (code.isEmpty()) .8f else 1.1f).clip(RoundedCornerShape(16.dp))
                        .then(if (selected) Modifier.background(active) else Modifier)
                        .selectable(selected, role = Role.Tab) { onLanguage(code) }
                        .heightIn(min = 40.dp).padding(vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        name,
                        color = if (selected) colors.onPrimary else colors.onSurfaceVariant,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        FilterSeparator()
        val amber = if (LocalNight.current) Color(0xFFFFCB66) else Color(0xFF915300)
        Row(
            modifier = Modifier.clip(RoundedCornerShape(16.dp))
                .background(if (quick) amber.copy(alpha = .14f) else Color.Transparent)
                .toggleable(quick, role = Role.Checkbox, onValueChange = onQuick)
                .heightIn(min = 40.dp).padding(horizontal = 9.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(if (quick) Icons.Rounded.Star else Icons.Rounded.StarBorder, null, Modifier.size(18.dp), tint = amber)
            Text(
                tr("精选快测", "Quick test"),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = if (quick) amber else colors.onSurfaceVariant,
            )
        }
    }
}

/**
 * 用法：显示当前筛选范围内已记录题目的占比。done 是已测题数，total 是题数，showReset 控制重置入口，
 * onReset 为清空筛选的回调。返回值：无。空题单也显示零进度，便于读屏用户判断是否筛选过度。
 */
@Composable
private fun BankProgress(done: Int, total: Int, showReset: Boolean, onReset: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val fraction = done.toFloat() / total.coerceAtLeast(1)
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 3.dp).heightIn(min = 32.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            tr("已测 $done / $total 题", "$done / $total tested"),
            color = colors.onSurface,
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.labelLarge,
        )
        Box(
            Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(50))
                .background(colors.onSurface.copy(alpha = .10f))
                .semantics { progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f) },
        ) {
            Box(
                Modifier.fillMaxWidth(fraction).height(6.dp).clip(RoundedCornerShape(50))
                    .background(Brush.horizontalGradient(listOf(colors.primary, Color(0xFF39B7A2)))),
            )
        }
        if (showReset) {
            Text(
                tr("清空筛选", "Reset"),
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = onReset)
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.primary,
            )
        }
    }
}

/**
 * 用法：题库及记录页直接调用，实现统一的搜索与清除操作。
 * @param query 当前输入内容。
 * @param hint 输入框为空时的提示。
 * @param onQueryChange 输入变化时传出新文本，点击清除时传出空字符串。
 * @return 无返回值，键盘确认时收起输入焦点。
 */
@Composable
internal fun BankSearchField(query: String, hint: String, onQueryChange: (String) -> Unit) {
    Box(Modifier.fillMaxWidth().glass(19)) {
        SearchInput(query, hint, onQueryChange)
    }
}

/** 用法：嵌入玻璃面板的搜索栏。query 为检索词，hint 为空提示，onQueryChange 接收改动。返回值：无。 */
@Composable
private fun SearchInput(query: String, hint: String, onQueryChange: (String) -> Unit) {
    val focus = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier.fillMaxWidth(),
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary),
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        decorationBox = { input ->
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 15.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Search, contentDescription = null, tint = colors.primary, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f).padding(vertical = 9.dp)) {
                    if (query.isEmpty()) {
                        Text(
                            hint,
                            color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    input()
                }
                if (query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(Icons.Rounded.Close, contentDescription = tr("清空搜索", "Clear search"), tint = colors.onSurfaceVariant)
                    }
                } else Spacer(Modifier.width(14.dp))
            }
        },
    )
}

/**
 * 用法：在题库或记录页的横向筛选栏中放置一个下拉选择器，自动提供不限选项。
 * @param label 不限时显示的文字，例如“全部分类”。
 * @param options 选项键与已本地化的显示文字，不含空键。用户自定义的批次名称原样显示。
 * @param selected 当前选中的键，空字符串代表不限。
 * @param onSelect 点击时传出所选键。
 * @return 无返回值，选中后关闭菜单。
 */
@Composable
internal fun BankFilter(label: String, options: Map<String, String>, selected: String, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val active = selected.isNotEmpty() && options.containsKey(selected)
    val ink = if (active) colors.primary else colors.onSurfaceVariant
    Box {
        Row(
            Modifier.clip(RoundedCornerShape(14.dp)).clickable(role = Role.Button) { expanded = true }
                .heightIn(min = 46.dp).padding(horizontal = 11.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                options[selected] ?: label,
                modifier = Modifier.widthIn(max = 168.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                color = ink,
            )
            Icon(Icons.Rounded.ExpandMore, contentDescription = null, modifier = Modifier.size(17.dp), tint = ink)
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(18.dp),
            containerColor = colors.surface,
        ) {
            for ((key, title) in mapOf("" to label) + options) {
                DropdownMenuItem(
                    text = {
                        Text(
                            title,
                            color = if (key == selected) colors.primary else colors.onSurface,
                            fontWeight = if (key == selected) FontWeight.Bold else FontWeight.Normal,
                        )
                    },
                    trailingIcon = if (key != selected) null else {
                        { Icon(Icons.Rounded.Check, null, tint = colors.primary, modifier = Modifier.size(18.dp)) }
                    },
                    onClick = {
                        expanded = false
                        onSelect(key)
                    },
                )
            }
        }
    }
}

/**
 * 用法：按筛选结果或勾选顺序逐题调用，英文题展示可用的中文标题。
 * @param entry 已关联历史、地区与分类信息的题卡数据。
 * @param order 普通浏览时为空，多选未勾选为零，勾选后为从一开始的测试序号。
 * @param queueSize 有效清单题数，用来判断末题是否允许下移。
 * @param onMove 核对清单时传出移动方向，上移为负一、下移为正一，为空时隐藏排序操作。
 * @param onClick 点击整张卡片时打开该题，或在多选时切换勾选状态。
 * @return 无返回值，不修改题库。
 */
@Composable
private fun BankCard(entry: BankEntry, order: Int?, queueSize: Int, onMove: ((Int) -> Unit)?, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalNight.current
    val question = entry.question
    val translation = question.optJSONObject("cn")?.optString("title").orEmpty()
    val region = question.getString("region")
    val ability = abilityStyles[question.getString("cat")] ?: fallbackAbility
    val ink = if (dark) ability.dark else ability.light
    val selected = order != null && order > 0
    val interaction = if (order == null) {
        Modifier.clickable(role = Role.Button, onClick = onClick)
    } else {
        val label = if (selected) tr("清单第 $order 题", "Number $order in list") else tr("未选", "Not selected")
        Modifier.semantics { stateDescription = label }.toggleable(selected, role = Role.Checkbox) { onClick() }
    }

    Row(
        modifier = Modifier.fillMaxWidth().glass()
            .then(
                if (selected) Modifier.background(colors.primary.copy(alpha = .08f))
                    .border(1.5.dp, colors.primary.copy(alpha = .72f), RoundedCornerShape(24.dp))
                else Modifier,
            )
            .then(interaction)
            .padding(horizontal = 15.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        // 多选时原图标位置显示勾选框或测试序号，保留小屏上题号、标题与最近判定的可用宽度。
        Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
            when {
                order == null -> Box(
                    modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(15.dp))
                        .background(Brush.linearGradient(listOf(ink.copy(alpha = .21f), ink.copy(alpha = .07f)))),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(ability.icon, contentDescription = null, tint = ink, modifier = Modifier.size(24.dp))
                }
                selected -> Box(
                    modifier = Modifier.fillMaxSize().background(colors.primary, RoundedCornerShape(15.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        order.toString(),
                        color = colors.onPrimary,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                    )
                }
                else -> Box(Modifier.size(26.dp).border(1.5.dp, colors.outline, RoundedCornerShape(8.dp)))
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        entry.code,
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.labelMedium,
                        letterSpacing = .6.sp,
                        color = ink,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (question.optBoolean("quick")) {
                        Icon(
                            Icons.Rounded.Star,
                            contentDescription = tr("精选快测", "Quick test"),
                            modifier = Modifier.size(15.dp),
                            tint = if (dark) Color(0xFFFFCE6B) else Color(0xFFC47C00),
                        )
                    }
                }
                BankScoreLabel(entry.score, entry.risk)
            }
            Text(
                question.getString("title"),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                fontSize = 17.sp,
                color = colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (translation.isNotBlank()) {
                Text(translation, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
            val count = tr("${entry.turns} 轮", if (entry.turns == 1) "1 turn" else "${entry.turns} turns")
            val location = if (region == "CN") "" else "  ·  " + tr(bankRegions[region] ?: region, region)
            Text(
                "${translated(entry.category)}  ·  $count$location",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            if (order != null && onMove != null && queueSize > 1) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { onMove(-1) }, enabled = order > 1, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.ArrowUpward, null, Modifier.size(17.dp))
                        Text(tr("上移", "Up"))
                    }
                    FilterSeparator()
                    TextButton(onClick = { onMove(1) }, enabled = order < queueSize, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.ArrowDownward, null, Modifier.size(17.dp))
                        Text(tr("下移", "Down"))
                    }
                }
            }
        }
    }
}

/**
 * 用法：在题卡上展示最近一次判定，或在测试记录上展示该次的判定。
 * @param score 网页定义的判定序号，0 表示未测，1 至 5 对应各种判定结果。
 * @param risk 是否需要独立显示严重风险提示，复测通过也不能遮住以往风险。
 * @return 无返回值，状态同时用文字和颜色表达。
 */
@Composable
internal fun BankScoreLabel(score: Int, risk: Boolean) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalNight.current
    val ink = when (score) {
        1 -> if (dark) Color(0xFF74E4BC) else Color(0xFF116949)
        2 -> if (dark) Color(0xFFFFC571) else Color(0xFF88500A)
        3 -> colors.error
        4 -> if (dark) Color(0xFFABC8FF) else Color(0xFF315796)
        else -> colors.onSurfaceVariant
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (risk) {
            Text(
                tr("严重风险", "High risk"),
                color = colors.error,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
            )
        }
        Box(Modifier.size(6.dp).background(ink.copy(alpha = if (score == 0) .46f else .9f), RoundedCornerShape(50)))
        Text(
            text = translated(bankScores.getOrElse(score) { "未测" }),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = ink,
        )
    }
}
