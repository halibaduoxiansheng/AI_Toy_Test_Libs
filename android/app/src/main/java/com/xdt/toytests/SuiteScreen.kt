package com.xdt.toytests

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.util.UUID
import kotlin.math.roundToInt

internal val suiteVoices = listOf("female", "male", "boy", "girl", "senior", "soft", "fast")
internal val suiteLanguages = listOf("auto", "zh-CN", "zh-HK", "en-US", "en-GB", "en-AU")
internal val suiteRates = listOf(.75f, .8f, .9f, 1f, 1.1f, 1.2f, 1.25f, 1.3f, 1.4f, 1.5f)
internal val suiteScenes = listOf(
    "quiet", "city", "car", "metro", "station", "construction", "mall", "market", "cafe",
    "school", "office", "crowd", "home", "kitchen", "fan", "park", "shore", "rain",
)
private val suiteSaver = Saver<TestSuite, String>(
    save = { it.toJson().toString() },
    restore = { TestSuite.fromJson(JSONObject(it)) },
)

/**
 * 用法：由主页打开方案列表，或从题库传入一个已经选好题目的方案。编辑和预览只操作副本。
 * @param bank 当前完整题库，用于选题及核对方案中已移除的题目。
 * @param categories 题目分类编号与中文名称的对应关系。
 * @param suites 本机已成功保存的方案列表。
 * @param initial 不为空时直接进入该方案的编辑页，为空时显示列表。
 * @param onBack 返回打开方案页之前的页面。
 * @param onSave 接收待保存的方案，外层更新 suites 后再收起编辑页。
 * @param onDelete 用户二次确认后传出要删除的方案标识，不传题目标识。
 * @param onStart 预览确认后传出执行副本，由外层核对批次、固件及实际资源。
 * @return 无返回值，未确认的编辑不会改动已保存方案。
 */
@Composable
internal fun SuiteScreen(
    bank: QuestionBank,
    categories: Map<String, String>,
    suites: List<TestSuite>,
    initial: TestSuite?,
    onBack: () -> Unit,
    onSave: (TestSuite) -> Unit,
    onDelete: (String) -> Unit,
    onStart: (TestSuite) -> Unit,
) {
    val defaultName = tr("新方案", "New suite") + " ${suites.size + 1}"
    val copySuffix = tr(" 副本", " copy")
    var draft by rememberSaveable(initial?.id, stateSaver = suiteSaver) {
        mutableStateOf(initial?.let { it.copy(name = it.name.ifBlank { defaultName }) } ?: TestSuite())
    }
    var editing by rememberSaveable(initial?.id) { mutableStateOf(initial != null) }
    var dirty by rememberSaveable { mutableStateOf(false) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var preview by rememberSaveable { mutableStateOf(false) }
    var discard by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var requestedSave by rememberSaveable { mutableStateOf(false) }
    val editorScroll = key(draft.id) { rememberScrollState() }
    val libraryScroll = rememberLazyListState()
    val focus = LocalFocusManager.current
    val closeEditor: () -> Unit = {
        focus.clearFocus()
        requestedSave = false
        dirty = false
        editing = false
        if (initial != null) onBack()
    }
    val exit: () -> Unit = {
        when {
            preview -> preview = false
            editing && dirty -> discard = true
            editing -> closeEditor()
            else -> onBack()
        }
    }
    val update: (TestSuite) -> Unit = {
        if (draft != it) {
            draft = it
            dirty = true
            requestedSave = false
        }
    }
    BackHandler(enabled = !picking, onBack = exit)
    // 等保存结果实际回到列表再退出，写盘失败时保留编辑内容，用户可修改后重试。
    LaunchedEffect(suites, requestedSave) {
        if (requestedSave && draft in suites) closeEditor()
    }

    if (picking) {
        BankScreen(
            questions = bank.questions,
            records = bank.records,
            categories = categories,
            onOpen = { _, _ -> },
            onQueue = {
                update(draft.copy(ids = it))
                picking = false
            },
            initialQueue = draft.ids,
            onCancelPick = { picking = false },
            groups = bank.groups,
            onNew = { _, _ -> },
        )
        return
    }

    val exists = suites.any { it.id == draft.id }
    val error = if (editing || preview) suiteProblem(bank, draft) else null
    val recordingError = if ((editing || preview) && error == null && "own" in draft.speakers) {
        missingRecording(bank, draft.ids)
    } else null
    val title = when {
        preview -> tr("执行预览", "Preview")
        editing && exists -> tr("编辑方案", "Edit suite")
        editing -> tr("新建方案", "New suite")
        else -> tr("测试方案", "Test suites")
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = exit) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, tr("返回", "Back")) }
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            when {
                preview -> TextButton(onClick = {
                    preview = false
                    editing = true
                }) { Text(tr("修改", "Edit")) }
                editing -> TextButton(onClick = {
                    focus.clearFocus()
                    val value = draft.copy(name = draft.name.trim())
                    draft = value
                    requestedSave = true
                    onSave(value)
                }, enabled = error == null) { Text(tr("保存方案", "Save"), fontWeight = FontWeight.Bold) }
                else -> Button(
                    onClick = { draft = TestSuite(name = defaultName); editing = true },
                    shape = RoundedCornerShape(16.dp),
                    contentPadding = PaddingValues(horizontal = 15.dp, vertical = 10.dp),
                ) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(19.dp))
                    Text(tr("新建", "New"))
                }
            }
        }
        when {
            preview -> Box(Modifier.weight(1f)) { SuitePreview(bank, draft) }
            editing -> Column(
                Modifier.weight(1f).verticalScroll(editorScroll).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SuiteEditor(bank, draft, update, onPick = { focus.clearFocus(); picking = true })
                Spacer(Modifier.height(4.dp))
            }
            else -> LazyColumn(
                state = libraryScroll,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (suites.isEmpty()) item {
                    Column(
                        Modifier.fillMaxWidth().glass().padding(22.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(Icons.Rounded.Tune, null, Modifier.size(34.dp), tint = MaterialTheme.colorScheme.primary)
                        Text(tr("保存常用测试条件", "Reuse a test setup"), style = MaterialTheme.typography.titleLarge)
                        Text(tr("选好题目，再勾选语种、音色、语速和背景。每种组合都能按相同顺序复测。",
                            "Pick questions, languages, voices, speeds and scenes. Repeat each combination in the same order."),
                            style = MaterialTheme.typography.bodyMedium)
                        Button(onClick = { draft = TestSuite(name = defaultName); editing = true }) {
                            Text(tr("创建第一个方案", "Create a suite"))
                        }
                    }
                }
                item {
                    SuiteNote(tr("方案仅保存在本机，不随题库 JSON 导出。",
                        "Suites stay on this device and are excluded from JSON backups."))
                }
                items(suites, key = { it.id }) { suite ->
                    SuiteCard(
                        suite, suite.ids.count { it !in bank.byId },
                        onEdit = { draft = suite; editing = true },
                        onCopy = {
                            draft = suite.copy(id = UUID.randomUUID().toString(), name = suite.name.take(60 - copySuffix.length) + copySuffix)
                            editing = true
                            dirty = true
                        },
                        onDelete = { deleting = suite.id },
                        onPreview = { draft = suite; preview = true },
                    )
                }
            }
        }
        if (editing || preview) {
            SuiteFooter(draft, error ?: recordingError, preview) {
                focus.clearFocus()
                if (preview) onStart(draft.copy(name = draft.name.trim())) else preview = true
            }
        }
    }
    if (discard) {
        AlertDialog(
            onDismissRequest = { discard = false },
            title = { Text(tr("放弃本次修改？", "Discard changes?")) },
            text = { Text(tr("已保存的方案不会改变。", "Saved suites will stay unchanged.")) },
            confirmButton = { TextButton(onClick = { discard = false; closeEditor() }) { Text(tr("放弃", "Discard")) } },
            dismissButton = { TextButton(onClick = { discard = false }) { Text(tr("继续编辑", "Keep editing")) } },
        )
    }
    suites.firstOrNull { it.id == deleting }?.let { target ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(tr("删除测试方案？", "Delete suite?")) },
            text = { Text(tr("将从本机删除「${target.name}」。题目和历史记录会保留。",
                "Remove “${target.name}” from this device? Questions and past results will be kept.")) },
            confirmButton = {
                TextButton(onClick = { deleting = null; onDelete(target.id) }) {
                    Text(tr("删除", "Delete"), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(tr("取消", "Cancel")) } },
        )
    }
}

/**
 * 用法：在列表显示一张方案卡。suite 是已保存配置，missing 是失效的题目数。
 * onEdit、onCopy、onDelete、onPreview 分别打开编辑页、创建副本、请求删除确认及进入预览。
 * 无返回值，所有操作都不直接启动麦克风或播放器。
 */
@Composable
private fun SuiteCard(
    suite: TestSuite,
    missing: Int,
    onEdit: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
    onPreview: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().glass().padding(start = 16.dp, end = 10.dp, top = 8.dp, bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(suite.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, tr("方案操作", "Suite actions")) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(tr("复制方案", "Duplicate")) }, onClick = { menu = false; onCopy() })
                    DropdownMenuItem(text = { Text(tr("删除方案", "Delete"), color = MaterialTheme.colorScheme.error) },
                        onClick = { menu = false; onDelete() })
                }
            }
        }
        Text(suiteCountText(suite), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
        SuiteNote(suiteModeName(suite.mode))
        if (missing > 0) SuiteNote(tr("有 $missing 道题已移除，请编辑方案。", "$missing questions missing. Edit this suite."), true)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onEdit) { Text(tr("编辑", "Edit")) }
            FilledTonalButton(onClick = onPreview, shape = RoundedCornerShape(15.dp)) {
                Icon(Icons.Rounded.PlayArrow, null, Modifier.size(19.dp))
                Text(tr("预览并开始", "Preview run"))
            }
        }
    }
}

/** 用法：传入方案 suite，返回题数、组合数和每种组合重复次数的乘式，供卡片和预览复用。 */
@Composable
private fun suiteCountText(suite: TestSuite): String = tr(
    "${suite.ids.size} 题 × ${suite.combinations} 组合 × ${suite.repeats} 次",
    "${suite.ids.size} Q × ${suite.combinations} setups × ${suite.repeats} reps",
)

/** 用法：传入推进模式 mode，返回对应的本地化说明。 */
@Composable
private fun suiteModeName(mode: AdvanceMode): String = when (mode) {
    AdvanceMode.MANUAL -> tr("手动播放", "Manual playback")
    AdvanceMode.QUESTION -> tr("自动换轮，逐题人工判定", "Auto turns, grade each question")
    AdvanceMode.LIST -> tr("自动换轮和换题，最后集中判定", "Play all, grade at the end")
}

/**
 * 用法：固定在编辑或预览页底部。suite 为当前配置，error 为可选校验提示，preview 表示正在确认执行条件。
 * proceed 在条件有效时处理预览或启动。无返回值。
 */
@Composable
private fun SuiteFooter(suite: TestSuite, error: String?, preview: Boolean, proceed: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).glass(22).padding(horizontal = 14.dp, vertical = 8.dp)) {
        if (error != null) SuiteNote(error, true)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Text(
                    tr("共 ${suite.total} 题次", "Total runs · ${suite.total}"),
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                )
                Text(suiteCountText(suite), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button(onClick = proceed, enabled = error == null, shape = RoundedCornerShape(16.dp),
                contentPadding = PaddingValues(horizontal = 15.dp, vertical = 10.dp)) {
                Text(if (preview) tr("开始测试", "Start") else tr("预览", "Preview"))
            }
        }
    }
}

/**
 * 用法：保存或预览前核对当前题库 bank 与候选方案 suite。返回首个需修正的问题，空值表示配置完整。
 * 只提示失效题，不在这里静默删减清单或调整组合。
 */
@Composable
internal fun suiteProblem(bank: QuestionBank, suite: TestSuite): String? {
    val timing = suite.timing
    val cue = bank.byId[timing.interruptUid]
    return when {
        suite.name.isBlank() -> tr("请填写方案名称。", "Enter a suite name.")
        suite.name.length > 60 -> tr("方案名称最多 60 字。", "Use up to 60 characters for the name.")
        suite.ids.isEmpty() -> tr("请先选择测试题目。", "Choose questions to get started.")
        suite.ids.any { it !in bank.byId } -> tr("题目已失效，请移除或重新选题。", "Remove missing questions or edit the list.")
        suite.combinations == 0L -> tr("每种条件至少选一项。", "Choose at least one option per condition.")
        suite.repeats !in 1..100 -> tr("重复次数须为 1 至 100。", "Choose 1 to 100 repetitions.")
        suite.total > 10_000L -> tr("单次最多 10,000 题次，请减少题目、条件或重复次数。",
            "Maximum 10,000 runs. Reduce questions, options or repeats.")
        "own" in suite.speakers && suite.locales != listOf("auto") ->
            tr("使用「我的录音」时，语种只能选择「跟随题目」。", "For My recording, select only Match question.")
        suite.mode != AdvanceMode.MANUAL && timing.interruptUid.isNotEmpty() &&
            (cue == null || timing.interruptTurn !in suiteLines(cue).indices) ->
            tr("请重新选择打断话术，或关闭自动打断。", "Choose a valid interruption prompt or disable interruptions.")
        else -> null
    }
}

/**
 * 用法：选择我的录音时传入 bank 和已核对过的题目标识 ids。
 * 返回首个缺失录音的位置或空值，只查本机内存索引。最终文件可用性由启动流程再次检查。
 */
@Composable
private fun missingRecording(bank: QuestionBank, ids: List<String>): String? {
    val context = LocalContext.current
    val first = remember(bank, ids) {
        val recordings = LocalRecordings(context)
        ids.firstNotNullOfOrNull { uid ->
            val question = bank.byId.getValue(uid)
            val lang = question.getString("lang")
            val recorded = recordings.entries(uid)
            val lines = suiteLines(question)
            lines.indices.firstOrNull { recordingKey(lang, it, lines[it]) !in recorded }?.let { turn ->
                val code = (if (lang == "zh") "CN-" else "EN-") + question.getString("id")
                code to (turn + 1)
            }
        }
    } ?: return null
    return tr("${first.first} 第 ${first.second} 轮缺少录音。请先补录或取消「我的录音」。",
        "${first.first}, turn ${first.second} has no recording. Record it or deselect My recording.")
}

/**
 * 用法：将配置按题单、播放条件、混音和推进方式分组。bank 为当前题库，suite 为只读草稿。
 * update 接收每次修改后的副本，onPick 切换到题目多选页面。无返回值。
 */
@Composable
private fun SuiteEditor(bank: QuestionBank, suite: TestSuite, update: (TestSuite) -> Unit, onPick: () -> Unit) {
    val missing = remember(suite.ids, bank) { suite.ids.filterNot { it in bank.byId } }
    SuiteBlock(Icons.Rounded.Checklist, tr("方案与题目", "Suite and questions")) {
        OutlinedTextField(
            suite.name,
            onValueChange = { if (it.length <= 60) update(suite.copy(name = it)) },
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
            label = { Text(tr("方案名称", "Suite name")) },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            isError = suite.name.isBlank(),
        )
        SuiteField(
            tr("测试清单", "Question list"),
            if (suite.ids.isEmpty()) tr("从题库多选", "Select from library")
            else tr("${suite.ids.size} 题 · 修改选择和顺序", "${suite.ids.size} questions · Select and reorder"),
            onPick,
        )
        if (missing.isNotEmpty()) {
            SuiteNote(tr("当前题库缺少 ${missing.size} 题，保留其余题目的顺序。", "${missing.size} questions are missing."), true)
            TextButton(onClick = { update(suite.copy(ids = suite.ids.filter { it in bank.byId })) }) {
                Text(tr("从方案移除失效题", "Remove missing questions"))
            }
        }
    }
    SuiteBlock(Icons.Rounded.Tune, tr("组合条件", "Test combinations")) {
        SuiteNote(tr("每项可多选。每种组合按清单顺序测一遍，再重复整套测试。",
            "Select multiple options. Each setup runs the list in order, then the whole suite repeats."))
        SuiteChoice(tr("语言与口音", "Language and accent"), suiteLanguages, suite.locales, { localeLabel(it) }, true) {
            update(suite.copy(locales = it))
        }
        SuiteChoice(tr("说话人", "Voice"), suiteVoices + "own", suite.speakers, { speakerLabel(it) }, true) {
            update(suite.copy(speakers = it))
        }
        SuiteChoice(tr("语速", "Playback speed"), suiteRates, suite.speeds, { "$it×" }, true) {
            update(suite.copy(speeds = it))
        }
        SuiteChoice(tr("背景场景", "Background scene"), suiteScenes, suite.scenes, { sceneLabel(it) }, true) {
            update(suite.copy(scenes = it))
        }
        SuiteNumber(tr("整套重复次数", "Suite repetitions"), suite.repeats, 1..100) {
            update(suite.copy(repeats = it))
        }
    }
    SuiteBlock(Icons.Rounded.GraphicEq, tr("主音与背景", "Speech and noise")) {
        SuiteVolume(tr("主音", "Speech"), suite.speech) { update(suite.copy(speech = it)) }
        if (suite.scenes.any { it != "quiet" }) {
            SuiteChoice(
                tr("目标信噪比", "Target SNR"), listOf(null, 20, 10, 5, 0, -5), listOf(suite.snr),
                { ratio -> if (ratio == null) tr("手动调节", "Manual levels") else "$ratio dB" },
            ) { update(suite.copy(snr = it.single())) }
            if (suite.snr == null) {
                SuiteVolume(tr("背景音", "Noise"), suite.noise) { update(suite.copy(noise = it)) }
            } else {
                SuiteNote(tr("有背景音时自动配比。目标分贝越低，背景音相对越强。",
                    "Noise is mixed automatically. Lower dB values make it louder relative to speech."))
            }
        } else SuiteNote(tr("选择有声场景后可调背景音量或信噪比。", "Choose a noise scene to set its level or SNR."))
    }
    SuiteBlock(Icons.Rounded.PlayArrow, tr("测试方式", "Playback and grading")) {
        SuiteChoice(tr("推进方式", "Advance mode"), AdvanceMode.entries, listOf(suite.mode), { suiteModeName(it) }) {
            update(suite.copy(mode = it.single()))
        }
        if (suite.mode != AdvanceMode.MANUAL) {
            SuiteChoice(
                tr("回话后安静时长", "Silence after reply"), listOf(1000, 2000, 3000, 4000, 5000), listOf(suite.quietMs),
                { tr("${it / 1000} 秒", "${it / 1000} s") },
            ) { update(suite.copy(quietMs = it.single())) }
            SuiteNote(tr("播完提问后开启麦克风检测回话，不保存声音。旁人说话和背景音可能影响检测。",
                "The mic detects replies after each prompt without saving audio. Voices or noise may interfere."))
        }
    }
    if (suite.mode != AdvanceMode.MANUAL) {
        TimingEditor(bank, suite.timing) { update(suite.copy(timing = it)) }
    }
}

/**
 * 用法：在确认启动前传入 bank 和 suite。按执行器的条件索引逐行预览，每个题次单独展示，
 * 无需展开全部组合，也不访问设备或播放声音。无返回值。
 */
@Composable
private fun SuitePreview(bank: QuestionBank, suite: TestSuite) {
    LazyColumn(
        Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        item {
            SuiteBlock(Icons.Rounded.Tune, suite.name) {
                Text(suiteModeName(suite.mode), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                val voice = (suite.speech * 100).roundToInt()
                val noise = (suite.noise * 100).roundToInt()
                val mix = when {
                    suite.scenes.all { it == "quiet" } -> tr("安静", "Quiet")
                    suite.snr != null -> tr("信噪比 ${suite.snr} dB", "SNR ${suite.snr} dB")
                    else -> tr("背景音 $noise%", "Noise $noise%")
                }
                SuiteNote(tr("主音 $voice%", "Speech $voice%") + " · " + mix)
                if (suite.mode != AdvanceMode.MANUAL) {
                    val timing = suite.timing
                    val limits = mutableListOf(tr("安静 ${suite.quietMs / 1000} 秒", "Silence ${suite.quietMs / 1000} s"))
                    if (timing.firstLimitMs > 0) limits.add(tr("首响", "First response") + " ≤ ${suiteSeconds(timing.firstLimitMs)} s")
                    if (timing.replyLimitMs > 0) limits.add(tr("回复", "Reply") + " ≤ ${suiteSeconds(timing.replyLimitMs)} s")
                    SuiteNote(limits.joinToString(" · "))
                    bank.byId[timing.interruptUid]?.let { cue ->
                        val text = suiteLines(cue).getOrNull(timing.interruptTurn).orEmpty()
                        val delay = (if (timing.random) "0.2 – " else "") + suiteSeconds(timing.delayMs) + " s"
                        val count = tr("最多 ${timing.count} 次", "Up to ${timing.count} times")
                        Text(tr("打断话术", "Interruption") + " · " + text, style = MaterialTheme.typography.bodyMedium)
                        SuiteNote("$delay · $count · ${speakerLabel(timing.speaker)} · ${(timing.volume * 100).roundToInt()}%")
                    }
                }
                SuiteNote(tr("开始前核对每道题的操作准备，危险情境仅做模拟。开始测试不会自动保存对方案的修改。",
                    "Check setup before starting. Simulate hazards only. Starting won’t save edits to the suite."))
            }
        }
        // 逐项取当前应运行的条件，不能另写一套循环次序，否则预览可能和实际切换顺序不同。
        if (suite.total in 1L..10_000L) items(suite.total.toInt()) { index ->
            val question = bank.byId[suite.ids[index % suite.ids.size]]
            val condition = suite.condition(index)
            Column(
                Modifier.fillMaxWidth().glass(19).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                val repeat = tr("第 ${condition.repeat} 遍", "Repeat ${condition.repeat}")
                Text("${index + 1} / ${suite.total}   ·   $repeat", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                if (question == null) SuiteNote(tr("题目已失效", "Question missing"), true)
                else {
                    Text(suiteQuestionTitle(question), fontWeight = FontWeight.SemiBold)
                    val language = if (condition.locale == "auto") defaultLocale(question) else condition.locale
                    val voice = if (condition.speaker == "own") speakerLabel("own")
                        else localeLabel(language) + " · " + speakerLabel(condition.speaker)
                    Text("$voice · ${condition.speed}× · ${sceneLabel(condition.scene)}",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val setup = question.optString("setup")
                    if (setup.isNotBlank()) SuiteNote(setup)
                }
            }
        }
    }
}
