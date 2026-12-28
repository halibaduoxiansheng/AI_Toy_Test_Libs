package com.xdt.toytests

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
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
 * 用法：传入模型 model、当前题库 bank、选中分组编号 id、切换分组 select、退出 back 和创建方案 suite。
 * 无返回值。所有分组共用同一份题目；从分组生成测试方案时，只带入当时的有序题号。
 */
@Composable
internal fun GroupsScreen(
    model: ToyModel, bank: QuestionBank, id: String?, select: (String?) -> Unit,
    back: () -> Unit, suite: (TestSuite) -> Unit,
) {
    val group = bank.groups.firstOrNull { it.id == id }
    var naming by rememberSaveable(id) { mutableStateOf(false) }
    var choosing by rememberSaveable(id) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var deleting by rememberSaveable(id) { mutableStateOf(false) }
    var remove by rememberSaveable(id) { mutableStateOf<String?>(null) }
    val exit: () -> Unit = { if (group == null) back() else select(null) }

    if (group != null && choosing) {
        key(group.id) {
            BankScreen(questions = bank.questions, records = bank.records, categories = model.categories,
                onOpen = { _, _ -> }, onQueue = { ids ->
                    model.saveGroup(group.copy(ids = ids)) { choosing = false }
                }, initialQueue = group.ids, onCancelPick = { choosing = false }, groups = bank.groups,
                pickTitle = group.name, onNew = { _, _ -> })
        }
        return
    }
    BackHandler(onBack = exit)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = exit) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, tr("返回", "Back")) }
            Text(group?.name ?: tr("我的题库", "My collections"), Modifier.weight(1f),
                fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (group == null) {
                TextButton(onClick = { naming = true }) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(20.dp))
                    Text(tr("新建题库", "New collection"))
                }
            } else {
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, tr("更多操作", "More actions")) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text(tr("重命名", "Rename")) }, onClick = { menu = false; naming = true })
                        DropdownMenuItem(text = { Text(tr("删除题库分组", "Delete collection"), color = MaterialTheme.colorScheme.error) },
                            onClick = { menu = false; deleting = true })
                    }
                }
            }
        }
        key(id) {
            LazyColumn(modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (group == null) {
                    item {
                        Text(tr("把常用题目放在一起，方便下次找到。可以重复选入不同题库，原题和历史记录只有一份。",
                            "Group questions for easy access. The same question can join several collections without duplicating its history."),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 8.dp))
                    }
                    if (bank.groups.isEmpty()) item {
                        NewAction(Icons.Rounded.CreateNewFolder, tr("创建第一个题库", "Create your first collection"),
                            tr("先取个名字，例如「户外测试」，再挑选题目或写新题。", "Give it a name like “Outdoors”, then add questions.")) { naming = true }
                    }
                    items(bank.groups, key = { it.id }) { item ->
                        NewAction(Icons.Rounded.Folder, item.name,
                            tr("${item.ids.size} 题 · 查看、加题或创建方案", "${item.ids.size} items · Open, add or make a suite")) { select(item.id) }
                    }
                } else {
                    item {
                        Column(Modifier.fillMaxWidth().glass().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(if (group.ids.isEmpty()) tr("题库建好了，接下来添加题目", "Ready for questions")
                            else tr("共 ${group.ids.size} 题", "${group.ids.size} questions"),
                                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(tr("想自己写就选「写新题」。已有题目可以直接选进来，无需重新填写。",
                                "Write a question here or pick ones you already have."),
                                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                            Button(onClick = { model.newQuestion("CN", setOf(group.id)) }, modifier = Modifier.fillMaxWidth()) {
                                Icon(Icons.Rounded.Edit, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(tr("写新题", "New question"))
                            }
                            OutlinedButton(onClick = { choosing = true }, modifier = Modifier.fillMaxWidth()) {
                                Icon(Icons.Rounded.Checklist, null, Modifier.size(19.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(tr("从已有题目中选择", "Choose existing questions"))
                            }
                            if (group.ids.isNotEmpty()) {
                                TextButton(onClick = { suite(TestSuite(name = group.name, ids = group.ids)) },
                                    modifier = Modifier.fillMaxWidth()) {
                                    Text(tr("用这组题建方案", "Create a suite from this collection"))
                                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                    items(group.ids, key = { it }) { uid ->
                        val question = bank.byId.getValue(uid)
                        Row(Modifier.fillMaxWidth().glass(19).clickable { model.open(group.ids, uid) }
                            .padding(start = 15.dp, end = 4.dp, top = 9.dp, bottom = 9.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(recordCode(question) + " · " + translated(model.categories.getValue(question.getString("cat"))),
                                    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                                Text(question.getString("title"), fontWeight = FontWeight.SemiBold,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            IconButton(onClick = { remove = uid }) {
                                Icon(Icons.Rounded.RemoveCircleOutline, tr("移出本题库", "Remove from collection"))
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(12.dp)) }
            }
        }
    }
    if (naming) GroupNameDialog(model, group, { naming = false }) { result ->
        naming = false
        select(result.id)
    }
    if (group == null) return
    val question = remove?.let { bank.byId[it] }
    if (deleting || question != null) {
        val cancel: () -> Unit = { deleting = false; remove = null }
        AlertDialog(onDismissRequest = cancel, title = {
            Text(if (deleting) tr("删除「${group.name}」分组？", "Delete “${group.name}”?")
            else tr("移出本题库？", "Remove from this collection?"))
        }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (question != null) Text(suiteQuestionTitle(question))
                Text(tr("只移除分组关系。原题、录音、历史记录和已有方案都会保留。",
                    "This only removes the association. Questions, recordings, results and existing suites are kept."))
            }
        }, confirmButton = {
            TextButton(onClick = {
                if (deleting) model.deleteGroup(group.id) { cancel(); select(null) }
                else model.saveGroup(group.copy(ids = group.ids.filterNot { it == remove }), cancel)
            }) { Text(if (deleting) tr("删除分组", "Delete collection") else tr("确认移出", "Remove"),
                color = MaterialTheme.colorScheme.error) }
        }, dismissButton = { TextButton(onClick = cancel) { Text(tr("取消", "Cancel")) } })
    }
}
