package com.xdt.toytests

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderCopy
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * 用法：题库或分组有变化时构造一次。uids 按完整题库原顺序传入，groups 为用户创建的全部题库分组。
 * 只索引有效标识，不复制题目或记录。一个标识可以同时出现在多个组，未分组按所有组的并集排除。
 */
internal class BankGroupIndex(uids: Set<String>, val groups: List<QuestionGroup>) {
    private val all = uids.toList()
    private val grouped = groups.associate { group ->
        group.id to group.ids.filter { it in uids }.distinct()
    }
    private val ungrouped = run {
        val used = buildSet { for (members in grouped.values) addAll(members) }
        all.filterNot { it in used }
    }

    /** 用法：传入保存的筛选标识 id。返回仍有效的选择，空串代表未分组，已删除的分组回到全部题库。 */
    fun resolve(id: String?): String? = id?.takeIf { it.isEmpty() || it in grouped }

    /** 用法：传入题库分组标识 id，空串取未分组，空值取全部。返回可见题目的初始顺序，后续再叠加其他筛选。 */
    fun ids(id: String?): List<String> = when (id) {
        null -> all
        "" -> ungrouped
        else -> grouped[id] ?: all
    }
}

/**
 * 用法：从题库点击新建时传入当前题目语种 language 和地区 region。
 * 返回新题编辑器使用的地区代码。已选有效地区优先，英语默认美国，中文或不限语种默认中国大陆。
 */
internal fun bankNewRegion(language: String, region: String): String = when {
    language == "zh" -> "CN"
    region == "US" || region == "UK" || region == "AU" -> region
    language == "en" -> "US"
    else -> "CN"
}

/** 用法：传入题库分组标识 id，返回区分全部、未分组及命名题库的文件夹图标。 */
private fun groupIcon(id: String?) = when (id) {
    null -> Icons.Rounded.FolderCopy
    "" -> Icons.Rounded.FolderOpen
    else -> Icons.Rounded.Folder
}

/**
 * 用法：在语种筛选上方显示一行题库切换入口。底部面板独立检索分组名称，不修改题目搜索框。
 * @param index 当前完整分组索引，用于显示叠加语种和搜索条件之前的题数。
 * @param selected 当前分组标识，空值为全部，空串为未分组。
 * @param onSelect 用户确认后传出选中的稳定标识。
 * @param onManage 打开题库管理，当前场景不提供管理入口时传空。
 * @return 无返回值，关闭面板不会改变题库或已勾选清单。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BankGroupSelector(
    index: BankGroupIndex,
    selected: String?,
    onSelect: (String?) -> Unit,
    onManage: (() -> Unit)?,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val allLabel = tr("全部题库", "All questions")
    val ungroupedLabel = tr("未分组", "Ungrouped")
    val currentName = if (selected == "") ungroupedLabel else index.groups.firstOrNull { it.id == selected }?.name ?: allLabel
    val colors = MaterialTheme.colorScheme
    val count = index.ids(selected).size
    val focus = LocalFocusManager.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button) {
                focus.clearFocus()
                expanded = true
            }
                .heightIn(min = 46.dp).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Icon(groupIcon(selected), null, Modifier.size(20.dp), tint = colors.primary)
            Text(
                currentName, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(tr("共 $count 题", "$count total"), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            Icon(Icons.Rounded.ExpandMore, tr("切换题库", "Choose collection"), Modifier.size(18.dp), tint = colors.primary)
        }
        if (onManage != null) {
            VerticalDivider(Modifier.height(17.dp), color = colors.onSurface.copy(alpha = .13f))
            TextButton(onClick = onManage, contentPadding = PaddingValues(horizontal = 12.dp)) {
                Text(tr("管理题库", "Manage"), fontWeight = FontWeight.SemiBold)
            }
        }
    }
    if (!expanded) return

    var query by rememberSaveable { mutableStateOf("") }
    val options = remember(index, query, allLabel, ungroupedLabel) {
        val names = listOf(null to allLabel, "" to ungroupedLabel) + index.groups.map { it.id to it.name }
        names.filter { (_, name) -> name.contains(query.trim(), ignoreCase = true) }
    }
    ModalBottomSheet(
        onDismissRequest = { expanded = false },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).imePadding()) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(tr("切换题库", "Collections"), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold)
                if (onManage != null) {
                    TextButton(onClick = { expanded = false; onManage() }) { Text(tr("管理题库", "Manage")) }
                }
            }
            Text(
                tr("切换后显示全部语种和地区，保留其他筛选。", "Switching resets language and region. Other filters stay on."),
                Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
            )
            if (index.groups.size > 6 || query.isNotEmpty()) {
                BankSearchField(query, tr("搜索题库名称", "Search collections")) { query = it }
            }
            LazyColumn(
                modifier = Modifier.weight(1f, fill = false).selectableGroup(),
                contentPadding = PaddingValues(vertical = 12.dp),
            ) {
                if (options.isEmpty()) item {
                    Text(tr("没有匹配的题库。", "No matching collections."), Modifier.padding(12.dp), color = colors.onSurfaceVariant)
                }
                items(options, key = { (id, _) -> if (id == null) "all" else "bank/$id" }) { (id, name) ->
                    val active = id == selected
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                            .background(if (active) colors.primary.copy(alpha = .11f) else Color.Transparent)
                            .selectable(active, role = Role.RadioButton) {
                                expanded = false
                                onSelect(id)
                            }.heightIn(min = 54.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(groupIcon(id), null, Modifier.size(21.dp), tint = if (active) colors.primary else colors.onSurfaceVariant)
                        Text(name, Modifier.weight(1f), fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                            color = if (active) colors.primary else colors.onSurface)
                        Text(index.ids(id).size.toString(), color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
                        if (active) Icon(Icons.Rounded.Check, null, Modifier.size(19.dp), tint = colors.primary)
                    }
                }
            }
        }
    }
}
