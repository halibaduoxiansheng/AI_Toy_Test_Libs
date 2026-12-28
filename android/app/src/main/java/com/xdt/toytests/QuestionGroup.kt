package com.xdt.toytests

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** 每个分组有独立标识 id、展示名称 name 和按选题顺序保存的题目 uid 列表 ids，不持有题目或录音副本。 */
internal data class QuestionGroup(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val ids: List<String> = emptyList(),
) {
    /** 用法：无参调用。返回网页和手机共享的分组对象，允许空题库先命名、后选题。 */
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("ids", JSONArray(ids))
}

/** 用法：传入整库 root 和现有题号 known。返回校验通过的分组，旧版缺少字段时返回空列表，损坏的关联不参与覆盖。 */
internal fun readQuestionGroups(root: JSONObject, known: Set<String>): List<QuestionGroup> {
    if (!root.has("groups")) return emptyList()
    val keys = mutableSetOf<String>()
    val names = mutableSetOf<String>()
    val validId = Regex("[A-Za-z0-9_-]{1,90}")
    return root.getJSONArray("groups").objects().map { entry ->
        val id = entry.get("id")
        val label = entry.get("name")
        require(id is String && validId.matches(id) && keys.add(id))
        require(label is String && label.trim().length in 1..60 && names.add(label.trim().lowercase()))
        val members = entry.getJSONArray("ids")
        val seen = mutableSetOf<String>()
        val selected = List(members.length()) { index ->
            val uid = members.get(index)
            require(uid is String && uid in known && seen.add(uid))
            uid
        }
        QuestionGroup(id, label.trim(), selected)
    }
}

/** 用法：传入题目 uid，返回该题所在的分组标识；没有分组的旧题也可直接编辑。 */
internal fun QuestionBank.memberships(uid: String): Set<String> =
    groups.filter { uid in it.ids }.mapTo(linkedSetOf()) { it.id }

/** 用法：传入待保存的 group，返回新增或更新后的整库。改名和重新选题均保留分组的永久标识和顺序。 */
internal fun QuestionBank.putGroup(group: QuestionGroup): QuestionBank {
    val existing = groups.any { it.id == group.id }
    return withGroups(if (existing) groups.map { if (it.id == group.id) group else it } else groups + group)
}

/** 用法：传入已确认要删除的分组 id。返回移除该分组后的新库，不触及题目、历史、其他分组和本机录音。 */
internal fun QuestionBank.removeGroup(id: String): QuestionBank = withGroups(groups.filterNot { it.id == id })

/**
 * 用法：传入本次修改的题号 uid 和用户勾选的所属分组 selected。返回更新关联后的整库。
 * 旧成员保留在原位置，只把新成员追加到末尾。重复保存不会打乱题序或生成重复项。
 */
internal fun QuestionBank.withMemberships(uid: String, selected: Set<String>): QuestionBank {
    require(uid in byId && selected.all { key -> groups.any { it.id == key } })
    if (memberships(uid) == selected) return this
    return withGroups(groups.map { group ->
        when {
            group.id in selected && uid !in group.ids -> group.copy(ids = group.ids + uid)
            group.id !in selected && uid in group.ids -> group.copy(ids = group.ids - uid)
            else -> group
        }
    })
}
