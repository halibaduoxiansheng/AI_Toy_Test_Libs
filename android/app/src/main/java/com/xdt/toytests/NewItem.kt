package com.xdt.toytests

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * 用法：首页和题库共用的创建面板。current 为当前筛选的题库，close 关闭，write 写题，group 建分组，
 * suite 创建可执行方案，manage 管理已有分组。无返回值，先用实际需求区分三个相近的入口。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NewItemMenu(
    current: QuestionGroup?, close: () -> Unit, write: () -> Unit,
    group: () -> Unit, suite: () -> Unit, manage: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(tr("想新建什么？", "What would you like to create?"),
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            if (current != null) Text(tr("当前题库 · ${current.name}", "Collection · ${current.name}"),
                color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            NewAction(Icons.Rounded.Edit, tr("写新题", "New question"),
                tr("写下要问玩具的话，以及怎样算通过。可以分轮录音。",
                    "Write what to ask and how to tell if it passes. Record each turn if you like."), write)
            NewAction(Icons.Rounded.CreateNewFolder, tr("新建题库", "New collection"),
                tr("像建文件夹一样整理题目，例如「展厅演示」。同一题可放进多个题库。",
                    "Organize questions in folders like “Demo”. A question can belong to several collections."), group)
            NewAction(Icons.Rounded.Layers, tr("新建测试方案", "New test suite"),
                if (current != null && current.ids.isNotEmpty())
                    tr("带入当前题库的 ${current.ids.size} 道题，再选语音、背景和测试顺序。",
                        "Start with all ${current.ids.size} questions here. Set voices, scenes and order.")
                else tr("挑选已有题目，设置播放条件，以后按同样的方式复测。",
                    "Pick existing questions and playback settings for repeatable tests."), suite)
            TextButton(onClick = manage, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Text(tr("管理我的题库", "Manage collections"))
                Spacer(Modifier.width(6.dp))
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(18.dp))
            }
        }
    }
}

/** 用法：传入操作图标 icon、名称 label、用途 hint 和点击回调 action。无返回值，整行可点。 */
@Composable
internal fun NewAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, hint: String, action: () -> Unit) {
    Row(Modifier.fillMaxWidth().glass(20).clickable(onClick = action).padding(15.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(15.dp)) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.padding(11.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium)
            Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp))
    }
}

/**
 * 用法：传入用于读取和保存题库的 model 和待改名的 original，新增时 original 为空。
 * dismiss 取消，saved 在写入完成后传出新分组或改名副本。无返回值，仅需填写名称。
 */
@Composable
internal fun GroupNameDialog(
    model: ToyModel, original: QuestionGroup? = null,
    dismiss: () -> Unit, saved: (QuestionGroup) -> Unit,
) {
    val groups = model.bank?.groups.orEmpty()
    var pendingId by rememberSaveable(original?.id) { mutableStateOf<String?>(null) }
    var name by rememberSaveable(original?.id) { mutableStateOf(original?.name.orEmpty()) }
    val trimmed = name.trim()
    // 写入时旋转屏幕会替换界面实例。在当前界面核实写入结果，避免选中状态回传给已销毁的编辑页。
    LaunchedEffect(pendingId, model.busy, groups) {
        val id = pendingId ?: return@LaunchedEffect
        if (!model.busy) {
            pendingId = null
            groups.firstOrNull { it.id == id && it.name == trimmed }?.let(saved)
        }
    }
    val duplicate = groups.any { it.id != original?.id && it.name.lowercase() == trimmed.lowercase() }
    AlertDialog(onDismissRequest = dismiss,
        title = { Text(if (original == null) tr("新建题库", "New collection") else tr("重命名题库", "Rename collection")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(tr("按测试用途取个好记的名字。题库分组会随 JSON 一起同步。",
                    "Choose a name that describes the test. Collections transfer with your JSON backup."))
                OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true,
                    label = { Text(tr("题库名称 · 必填", "Collection name · Required")) },
                    placeholder = { Text(tr("例如「展厅演示」或「户外拾音」", "Outdoor voice tests")) },
                    modifier = Modifier.fillMaxWidth(), isError = duplicate || trimmed.length > 60,
                    supportingText = {
                        Text(when {
                            duplicate -> tr("已有同名题库，请换个名字。", "This name is taken. Try another.")
                            trimmed.length > 60 -> tr("名称最多 60 个字符。", "Use at most 60 characters.")
                            else -> tr("创建后可以写新题，也可以选已有题目。", "Add new or existing questions after creation.")
                        })
                    })
            }
        },
        confirmButton = {
            Button(onClick = {
                val group = original?.copy(name = trimmed) ?: QuestionGroup(name = trimmed)
                pendingId = group.id
                model.saveGroup(group)
            }, enabled = pendingId == null && !duplicate && trimmed.length in 1..60 && trimmed != original?.name) {
                Text(if (original == null) tr("创建题库", "Create") else tr("保存", "Save"))
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(tr("取消", "Cancel")) } })
}

/**
 * 用法：写题时传入当前整库 bank、模型 model、已选分组 selected 和更新回调 change。
 * 无返回值。勾选项随题目一起保存，只有主动点击创建题库时才立即写入一个独立的空分组。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditorGroups(bank: QuestionBank, model: ToyModel, selected: Set<String>, change: (Set<String>) -> Unit) {
    var picking by rememberSaveable { mutableStateOf(false) }
    var creating by rememberSaveable { mutableStateOf(false) }
    val names = bank.groups.filter { it.id in selected }.joinToString("、") { it.name }
    Row(Modifier.fillMaxWidth().glass(18).clickable { picking = true }.padding(horizontal = 15.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(Icons.Rounded.FolderOpen, null, tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(tr("所属题库（选填）", "Collections (optional)"), fontWeight = FontWeight.SemiBold)
            Text(names.ifEmpty { tr("不选也能保存。点这里选择或新建题库。", "Skip or tap to choose or create a collection.") },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Rounded.ExpandMore, null)
    }
    if (picking) {
        ModalBottomSheet(onDismissRequest = { picking = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("选题库", "Collections"), modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    TextButton(onClick = { picking = false }) { Text(tr("完成", "Done")) }
                }
                Text(tr("可以多选。取消勾选只移出分组，题目仍保留在「全部题库」。",
                    "Select any number. Removing a question from a collection keeps it in the library."),
                    style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = { creating = true }, modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                    Icon(Icons.Rounded.Add, null)
                    Text(tr("新建题库", "New collection"))
                }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp), contentPadding = PaddingValues(bottom = 18.dp)) {
                    items(bank.groups, key = { it.id }) { group ->
                        val checked = group.id in selected
                        Row(Modifier.fillMaxWidth().clickable { change(if (checked) selected - group.id else selected + group.id) }
                            .heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Checkbox(checked, onCheckedChange = null)
                            Text(group.name, Modifier.weight(1f))
                            Text(tr("${group.ids.size} 题", "${group.ids.size} items"), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
    if (creating) GroupNameDialog(model, dismiss = { creating = false }) { group ->
        change(selected + group.id)
        creating = false
        picking = false
    }
}
