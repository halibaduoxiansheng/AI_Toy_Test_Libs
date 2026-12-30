package com.xdt.toytests

import androidx.core.content.edit

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import org.json.JSONObject
import androidx.core.view.WindowCompat
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.automirrored.filled.FactCheck
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val model: ToyModel by viewModels()

    /** 用法：由系统启动或重建时调用。savedInstanceState 为系统保存的页面状态，可为空。无返回值。 */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val prefs = remember { preferences(this) }
            var mode by remember { mutableStateOf(prefs.getString("theme", "system") ?: "system") }
            var english by remember { mutableStateOf(prefs.getBoolean("english", false)) }
            GlassTheme(mode, english) {
                val night = LocalNight.current
                SideEffect {
                    val controller = WindowCompat.getInsetsController(window, window.decorView)
                    controller.isAppearanceLightStatusBars = !night
                    controller.isAppearanceLightNavigationBars = !night
                }
                ToyApplication(model) {
                    SettingsScreen(mode, english, {
                        mode = it
                        prefs.edit { putString("theme", it) }
                    }, {
                        english = it
                        prefs.edit { putBoolean("english", it) }
                    })
                }
            }
        }
    }
}

/** 用法：传入应用模型 model 和设置页 settings 作为页面入口。无返回值，统一处理导航、进度和失败提示。 */
@Composable
private fun ToyApplication(model: ToyModel, settings: @Composable () -> Unit) {
    val snack = remember { SnackbarHostState() }
    val bank = model.bank
    var page by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf(tr("首页", "Home"), tr("题库", "Library"), tr("方案", "Suites"), tr("记录", "Records"), tr("设置", "Settings"))
    val icons = listOf(Icons.Rounded.Home, Icons.AutoMirrored.Filled.LibraryBooks, Icons.Rounded.Layers, Icons.AutoMirrored.Filled.FactCheck, Icons.Rounded.Tune)
    val inList = model.active == null && !model.editing
    BackHandler(enabled = inList && page != 0) { page = 0 }
    val message = model.notice?.let { translated(it) }
    LaunchedEffect(message) {
        message?.let {
            snack.showSnackbar(it, duration = SnackbarDuration.Short)
            model.notice = null
        }
    }

    Scaffold(
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        snackbarHost = { SnackbarHost(snack, Modifier.padding(bottom = if (inList) 0.dp else 92.dp)) },
        bottomBar = {
            if (bank != null && inList && page in tabs.indices) {
                NavigationBar(
                    modifier = Modifier.navigationBarsPadding().padding(horizontal = 12.dp, vertical = 7.dp).glass(30),
                    containerColor = Color.Transparent,
                    windowInsets = WindowInsets(0, 0, 0, 0),
                ) {
                    tabs.forEachIndexed { index, label ->
                        NavigationBarItem(
                            selected = page == index,
                            onClick = { page = index },
                            icon = { Icon(icons[index], null) },
                            label = { Text(label) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            if (bank != null) {
                // 导入替换整库后不再应用之前库里的题号、筛选和滚动位置。
                key(model.generation) {
                    Screens(model, bank, page, settings) { page = it }
                }
            } else if (!model.busy) {
                Button(onClick = model::load, modifier = Modifier.align(Alignment.Center)) { Text(tr("重试打开题库", "Retry opening library")) }
            }
        }
    }
    // 读写未完成时拦截重复点击，避免同一条结果被重复提交。
    if (model.busy) {
        Dialog(onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)) {
            CircularProgressIndicator(color = Color.White)
        }
    }
    model.error?.let { error ->
        AlertDialog(
            onDismissRequest = { model.error = null },
            title = { Text(tr("操作未完成", "Action failed")) },
            text = { Text(translated(error)) },
            confirmButton = { TextButton(onClick = { model.error = null }) { Text(tr("知道了", "OK")) } },
        )
    }
}

/** 用法：传入 model、当前整库 bank 、页签号 page、设置页 settings 与切换页签回调 navigate。无返回值，返回列表时恢复上次筛选和位置。 */
@Composable
private fun Screens(model: ToyModel, bank: QuestionBank, page: Int, settings: @Composable () -> Unit, navigate: (Int) -> Unit) {
    val holder = rememberSaveableStateHolder()
    val slot = model.active
    val selected = slot?.let { bank.byId[questionUid(it)] }
    var reportId by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(model.completedReport) {
        model.completedReport?.let {
            reportId = it
            navigate(3)
            model.completedReport = null
        }
    }
    val retest: (List<JSONObject>) -> Unit = { rows -> model.replaySelection = rows }
    var queue by rememberSaveable { mutableStateOf<List<String>?>(null) }
    var seed by rememberSaveable { mutableStateOf<String?>(null) }
    var launching by rememberSaveable { mutableStateOf<String?>(null) }
    var newMenu by rememberSaveable { mutableStateOf(false) }
    var naming by rememberSaveable { mutableStateOf(false) }
    var contextGroup by rememberSaveable { mutableStateOf<String?>(null) }
    var region by rememberSaveable { mutableStateOf("CN") }
    var groupId by rememberSaveable { mutableStateOf<String?>(null) }
    var groupOrigin by rememberSaveable { mutableIntStateOf(1) }
    var suiteOrigin by rememberSaveable { mutableIntStateOf(2) }
    val newItem: (String?, String) -> Unit = { group, area ->
        contextGroup = group
        region = area
        newMenu = true
    }
    val manage: (String?) -> Unit = { id ->
        groupOrigin = page
        groupId = id
        navigate(8)
    }
    val openSuite: (TestSuite) -> Unit = {
        // 每次从入口启动的都是独立编辑副本，不能让上次未保存的选项套用到新题库。
        holder.removeState(7)
        suiteOrigin = if (page == 7) 2 else page
        seed = it.toJson().toString()
        navigate(7)
    }
    if (newMenu) {
        val current = bank.groups.firstOrNull { it.id == contextGroup }
        NewItemMenu(current, close = { newMenu = false },
            write = {
                newMenu = false
                model.newQuestion(region, setOfNotNull(current?.id))
            },
            group = { newMenu = false; naming = true },
            suite = {
                newMenu = false
                openSuite(TestSuite(name = current?.name.orEmpty(), ids = current?.ids.orEmpty()))
            },
            manage = { newMenu = false; manage(current?.id) })
    }
    if (naming) GroupNameDialog(model, dismiss = { naming = false }) { group ->
        naming = false
        manage(group.id)
    }
    val launch: (TestSuite) -> Unit = { launching = it.toJson().toString() }
    val choose: (List<String>) -> Unit = { queue = ArrayList(it) }
    val queueTitle = if (page == 0) tr("快速测试", "Quick test") else tr("测试清单", "Playlist")
    val replayTitle = tr("按原条件复测", "Original settings retest")
    model.replaySelection?.let { rows ->
        ConfirmReplay(rows, bank, dismiss = { model.replaySelection = null }, ordinary = { ids ->
            model.replaySelection = null
            choose(ids)
        }) { items, mode, environment, deferred ->
            model.replaySelection = null
            model.openReplay(items, mode, environment, deferred, replayTitle)
        }
    }
    queue?.let { ids ->
        RunOptions(ids.size, bank, { queue = null }, ids = ids, save = { mode, quietMs, timing ->
            queue = null
            openSuite(TestSuite(ids = ids, mode = mode, quietMs = quietMs, timing = timing))
        }) { mode, quietMs, timing, environment, deferred ->
            queue = null
            model.openQueue(ids, mode, quietMs, timing, environment, deferred, queueTitle)
        }
    }
    launching?.let { json ->
        val suite = remember(json) { TestSuite.fromJson(JSONObject(json)) }
        ConfirmSuite(bank, suite, { launching = null }) { environment, deferred ->
            launching = null
            model.openSuite(suite, environment, deferred)
        }
    }
    if (selected != null && model.plan.showReview) PendingReview(model, bank)
    when {
        model.editing -> key(model.editorSession) {
            EditorScreen(
                original = selected,
                questions = bank.questions,
                categories = model.categories,
                onCancel = { model.edit(false) },
                onSave = model::saveQuestion,
                records = bank.records,
                onDelete = { afterCommit -> model.saveQuestion(null, afterCommit = afterCommit) },
                initialRegion = model.editorRegion,
                initialGroups = model.editorGroups,
                groupPicker = { groups, change -> EditorGroups(bank, model, groups, change) },
            )
        }
        selected != null -> TestScreen(
            model = model,
            bank = bank,
            slot = slot,
            question = selected,
            category = model.categories.getValue(selected.getString("cat")),
            latest = bank.records.lastOrNull { it.getJSONObject("q").getString("uid") == questionUid(slot) },
            environment = model.plan.environment,
            position = model.order.indexOf(model.active) + 1,
            total = model.order.size,
            plan = model.plan,
            onAnswered = model::answered,
            onBack = model::leave,
            onMove = model::move,
            onSubmit = model::record,
            onEdit = { model.edit(true) },
        )
        else -> holder.SaveableStateProvider(page) {
            when (page) {
                0 -> HomeScreen(model, bank, navigate, choose, openSuite, launch) { newItem(null, "CN") }
                1 -> BankScreen(bank.questions, bank.records, model.categories, model::open, choose,
                    groups = bank.groups, onManageGroups = { manage(null) }, onNew = newItem)
                2, 7 -> {
                    val initial = remember(page, seed) { if (page == 7) seed?.let { TestSuite.fromJson(JSONObject(it)) } else null }
                    key(initial?.id) {
                        SuiteScreen(bank, model.categories, model.suites, initial,
                            { navigate(if (page == 7) suiteOrigin else 0) }, model::saveSuite, model::deleteSuite, launch)
                    }
                }
                3 -> RecordsScreen(bank.records, bank.byId.keys, { model.open(listOf(it), it) }, model.categories,
                    reportId, { reportId = it }, retest, { navigate(6) })
                5 -> Column {
                    IconButton(onClick = { navigate(0) }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, tr("返回首页", "Back to home"))
                    }
                    TransferScreen(model, bank)
                }
                6 -> FirmwareComparison(bank, { navigate(0) }, retest)
                9 -> FailureScreen(bank, { navigate(0) }, retest)
                8 -> GroupsScreen(model, bank, groupId, { groupId = it }, { navigate(groupOrigin) }, openSuite)
                else -> settings()
            }
        }
    }
}

/** 用法：传入导出类型 previous，true 表示上次导入前的副本。返回带时间戳的 JSON 建议文件名。 */
private fun backupName(previous: Boolean): String {
    val prefix = if (previous) "AI玩具题库导入前备份" else "AI玩具题库备份"
    val time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.ROOT))
    return "${prefix}_$time.json"
}

/**
 * 用法：文件同步页传入 model 和正在使用的 bank。无返回值。
 * 两个导出入口各自持有结果回调，避免系统在选择文件期间重建进程后导出错误版本。
 */
@Composable
private fun TransferScreen(model: ToyModel, bank: QuestionBank) {
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.inspect(uri)
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) model.export(uri, false)
    }
    val previous = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) model.export(uri, true)
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(tr("文件同步", "File sync"), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.primary,
            shape = MaterialTheme.shapes.extraLarge,
        ) {
            Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("当前手机题库", "Library on this device"), style = MaterialTheme.typography.labelLarge)
                Text(tr("${bank.questions.size} 题   ·   ${bank.records.size} 条记录", "${bank.questions.size} questions · ${bank.records.size} records"),
                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Text(tr("我的题库 · ${bank.groups.size} 个分组", "My collections · ${bank.groups.size}"))
                val zh = bank.questions.count { it.optString("lang") == "zh" }
                Text(tr("中文 $zh", "Chinese $zh") + "   /   English ${bank.questions.size - zh}")
                bank.environment.optString("batch").takeIf { it.isNotBlank() }?.let { Text(tr("最近批次   $it", "Last batch   $it")) }
            }
        }
        Text(tr("与电脑交换数据", "Transfer to or from a computer"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(tr("在电脑打开「备份与恢复」。通过 JSON 传递题目、分组、记录与测试环境，换设备前先导出。", "Use Backup & Restore on the web. Transfer questions, collections, records and test settings in one JSON file. Export before switching devices."))
        Button(onClick = { save.launch(backupName(false)) }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.FileUpload, null)
            Spacer(Modifier.width(8.dp))
            Text(tr("导出完整 JSON", "Export library as JSON"))
        }
        OutlinedButton(onClick = { choose.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.FileDownload, null)
            Spacer(Modifier.width(8.dp))
            Text(tr("选择 JSON 并预览", "Choose JSON and preview"))
        }
        HorizontalDivider()
        Text(tr("导入前备份", "Previous library"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(tr("仅保留上次导入前的副本。恢复时先导出副本，再选中它导入。", "Only the library before the last import is retained. Export that copy, then import it to restore."))
        if (model.hasBackup) {
            OutlinedButton(onClick = { previous.launch(backupName(true)) }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.Restore, null)
                Spacer(Modifier.width(8.dp))
                Text(tr("导出上次导入前的 JSON", "Export previous library"))
            }
        } else Text(tr("尚无导入前副本", "No previous library yet"), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(tr("文件包含内部测试数据。请妥善保存，卸载或清除应用数据前先导出。", "Keep these files private. Export before removing the app or clearing its data."),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    model.preview?.let { candidate ->
        AlertDialog(
            onDismissRequest = { model.confirm(false) },
            title = { Text(tr("确认替换整库？", "Replace the library?")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(tr("本机   ${bank.questions.size} 题 · ${bank.records.size} 条记录", "Device   ${bank.questions.size} questions · ${bank.records.size} records"))
                    Text(tr("文件   ${candidate.questions.size} 题 · ${candidate.records.size} 条记录", "File   ${candidate.questions.size} questions · ${candidate.records.size} records"),
                        fontWeight = FontWeight.Bold)
                    Text(tr("题库分组 · 本机 ${bank.groups.size} 个，文件 ${candidate.groups.size} 个",
                        "Collections · ${bank.groups.size} on device, ${candidate.groups.size} in file"))
                    if (bank.groups.isNotEmpty() && candidate.groups.isEmpty()) {
                        Text(tr("文件没有分组，替换后本机分组将清空。", "This file has no collections. Replacing will clear the current collections."),
                            color = MaterialTheme.colorScheme.error)
                    }
                    candidate.environment.optString("batch").takeIf { it.isNotBlank() }?.let { Text(tr("文件最近批次   $it", "Last batch in file   $it")) }
                    Text(tr("题目、分组、记录和测试环境将全部替换，不会合并。当前数据会自动备份，覆盖上次导入前的副本。", "This replaces all questions, collections, records and settings without merging. The current library will become your only pre-import backup."))
                }
            },
            confirmButton = {
                Button(onClick = { model.confirm(true) },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) {
                    Text(tr("备份并替换", "Back up and replace"))
                }
            },
            dismissButton = { TextButton(onClick = { model.confirm(false) }) { Text(tr("取消", "Cancel")) } },
        )
    }
}
