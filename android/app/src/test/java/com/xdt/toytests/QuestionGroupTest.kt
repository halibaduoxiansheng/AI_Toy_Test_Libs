package com.xdt.toytests

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** 使用真实构建题库做整库往返，单独检查题库顺序、历史快照、升级和标签复用。 */
class QuestionGroupTest {
    private val seed = JSONObject(File(requireNotNull(System.getProperty("toy.bank"))).readText())
    private val catalog = Catalog(seed)
    private val original = catalog.initial
    private val first = original.questions.first().getString("uid")
    private val second = original.questions[1].getString("uid")
    private val memory = QuestionGroup("memory", "记忆回归", listOf(second, first))
    private val outdoor = QuestionGroup("outside", "Outdoor")

    /** 用法：测试运行器无参调用。无返回值。检查不含分组的旧库、有序多组和空组均能预览再保存。 */
    @Test
    fun legacyAndNewFilesRoundTripWithoutChangingQuestions() {
        val legacy = JSONObject(original.root.toString()).apply { remove("groups") }
        val old = catalog.preview(legacy.toString())
        assertTrue(old.groups.isEmpty())
        val data = old.putGroup(memory).putGroup(outdoor)
        val read = catalog.preview(data.root.toString())
        assertEquals(listOf(memory, outdoor), read.groups)
        val shared = read.withMemberships(first, setOf(memory.id, outdoor.id))
        assertSame(shared, shared.withMemberships(first, shared.memberships(first)))
        assertEquals(memory.ids, shared.groups.first().ids)
        assertEquals(listOf(first), shared.groups.last().ids)
        assertEquals(2, shared.memberships(first).size)
        val renamed = shared.putGroup(memory.copy(name = "新版回归", ids = memory.ids.reversed()))
        assertEquals(listOf(first, second), renamed.groups.first().ids)
        assertEquals(listOf(second), renamed.withMemberships(first, setOf(outdoor.id)).groups.first().ids)
        assertEquals(old.questions, data.questions)
        assertTrue(old.groups.isEmpty())
    }

    /** 用法：测试运行器无参调用。无返回值。验证删除分组不会影响其他组的题目、记录和本机录音所依附的永久标识。 */
    @Test
    fun deletingGroupKeepsMembersAndHistory() {
        val bank = original.append(createTestRecord(original.questions.first(), original.environment, 1))
            .putGroup(memory).putGroup(outdoor.copy(ids = listOf(first)))
        val removed = bank.removeGroup(memory.id)
        assertEquals(bank.questions, removed.questions)
        assertEquals(bank.records, removed.records)
        assertEquals(setOf(outdoor.id), removed.memberships(first))
        assertEquals(first, removed.records.single().getJSONObject("q").getString("uid"))
        assertEquals(2, bank.groups.size)
    }

    /** 用法：测试运行器无参调用。无返回值。模拟主动删题与覆盖安装移除内置题，只清理失效关联，保留空分组和快照。 */
    @Test
    fun upgradeAndManualDeletionKeepValidAssociations() {
        val current = original.append(createTestRecord(original.questions.first(), original.environment, 1))
            .putGroup(memory).putGroup(outdoor.copy(ids = listOf(first)))
        val manual = current.withQuestions(current.questions.drop(1))
        val nextSeed = JSONObject(seed.toString())
        nextSeed.getJSONObject("data").put("q", JSONArray(original.questions.drop(1)))
        val updated = requireNotNull(Catalog(nextSeed).upgrade(current, catalog.baseline())).bank
        for (bank in listOf(manual, updated)) {
            assertEquals(listOf(memory.copy(ids = listOf(second)), outdoor), bank.groups)
            assertEquals(first, bank.records.single().getJSONObject("q").getString("uid"))
            assertFalse(first in bank.byId)
            assertEquals(bank.groups, catalog.preview(bank.root.toString()).groups)
        }
    }

    /** 用法：测试运行器无参调用。无返回值。拒绝损坏、重复和引用未知题目的分组，不允许预览后覆盖。 */
    @Test
    fun invalidGroupsAreRejectedBeforeImport() {
        val invalid = listOf(
            JSONObject.NULL, "[]", JSONArray().put(123),
            JSONArray().put(memory.toJson().apply { remove("id") }),
            JSONArray().put(memory.toJson().put("id", "x y")),
            JSONArray().put(memory.toJson().put("name", "   ")),
            JSONArray().put(memory.toJson().put("name", "a".repeat(61))),
            JSONArray().put(memory.toJson().put("name", 1)),
            JSONArray().put(memory.toJson().put("ids", first)),
            JSONArray().put(memory.toJson().put("ids", JSONArray().put(3))),
            JSONArray().put(memory.copy(ids = listOf(first, first)).toJson()),
            JSONArray().put(memory.copy(ids = listOf("unknown-id")).toJson()),
            JSONArray().put(outdoor.toJson()).put(memory.copy(id = outdoor.id).toJson()),
            JSONArray().put(outdoor.toJson()).put(memory.copy(name = " outdoor ").toJson()),
        )
        val root = JSONObject(original.root.toString()).put("q", JSONArray(original.questions.take(2)))
        for ((index, groups) in invalid.withIndex()) {
            val file = root.put("groups", groups).toString()
            assertTrue("Invalid case $index accepted", runCatching { catalog.preview(file) }.isFailure)
        }
    }

    /** 用法：测试运行器无参调用。无返回值。优先推荐当前语种高频标签，英文忽略大小写，混合分隔符不生成重复标签。 */
    @Test
    fun tagsPreferCurrentLanguageAndReuseSpelling() {
        val zh = JSONObject().put("lang", "zh").put("tags", JSONArray(listOf("多轮", "记忆")))
        val en = JSONObject().put("lang", "en").put("tags", JSONArray(listOf("Memory", "多轮")))
        val tags = availableTags(listOf(en, zh, zh), "zh")
        assertEquals(listOf("多轮", "记忆", "Memory"), tags)
        assertEquals(listOf("Memory", "新词", "户外"),
            tagAdditions("memory, MEMORY，#新词；多轮、户外\n 新词 ", listOf("多轮"), tags))
        assertTrue(tagAdditions(" ；， # ", emptyList(), tags).isEmpty())
    }
}
