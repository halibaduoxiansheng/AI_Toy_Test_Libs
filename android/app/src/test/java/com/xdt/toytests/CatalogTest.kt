package com.xdt.toytests

import com.google.gson.JsonParser
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 用真实构建产物验证兼容性，再用独立副本模拟多次发版，不依赖仓库当前的具体题号或题数。 */
class CatalogTest {
    /** 用法：对照待测对象与 other，忽略 JSON 字段顺序。返回结构和内容是否一致。 */
    private fun JSONObject.sameContent(other: JSONObject): Boolean =
        JsonParser.parseString(toString()) == JsonParser.parseString(other.toString())

    private val seed = JSONObject(File(requireNotNull(System.getProperty("toy.bank"))).readText())
    private val sample = seed.getJSONObject("data").getJSONArray("q").getJSONObject(0)

    /**
     * 用法：以真实题目为模板构造测试用中文题，保证修改副本不会影响上一版本。
     * @param uid 测试场景中的稳定标识。
     * @param code 本次发版的可变题号。
     * @param title 用于辨别修改前后内容的标题，默认采用稳定标识。
     * @return 与网页题目结构一致的独立副本。
     */
    private fun question(uid: String, code: String, title: String = uid): JSONObject =
        JSONObject(sample.toString()).apply {
            put("uid", uid)
            put("id", code)
            put("title", title)
            put("lang", "zh")
            put("region", "CN")
            put("prompt", "第一轮\n第二轮")
            remove("cn")
        }

    /**
     * 用法：按指定次序组装一个小型发布版本，沿用真实分类、数据版本和初始环境。
     * @param items 此次发布包含的内置题。
     * @return 独立目录，后续可获取该版本首次安装时的题目和基线。
     */
    private fun catalog(vararg items: JSONObject): Catalog {
        val data = JSONObject(seed.getJSONObject("data").toString()).put("q", JSONArray(items.toList()))
        return Catalog(JSONObject().put("data", data).put("categories", seed.getJSONObject("categories")))
    }

    /**
     * 用法：在改题或删题之前生成一条网页可识别的测试记录。
     * @param q 测试时的完整题目，按当时内容复制。
     * @param key 本条记录的唯一标识。
     * @return 具备证据、环境和题目快照的记录，复测次数交给追加逻辑分配。
     */
    private fun record(q: JSONObject, key: String) = JSONObject().apply {
        put("key", key)
        put("q", JSONObject(q.toString()))
        put("run", 1)
        put("time", "2026-01-02 03:04:05")
        put("score", 3)
        put("risk", true)
        put("env", JSONObject().put("batch", "样机回归").put("firmware", "1.0"))
        put("stage", "模型回复")
        put("actual", "第二轮答非所问")
        put("notes", "保留换行\n以及引号 \"示例\"")
        for (field in listOf("asr", "first", "stop", "length")) put(field, "")
    }

    /** 用法：由 JUnit 调用。无参数，无返回值。真实题库与复测记录经过 JSON 往返后应保持一致。 */
    @Test
    fun bundledBankRoundTripsWithRetestsAndExtraFields() {
        val catalog = Catalog(seed)
        val bank = catalog.initial.append(record(sample, "test-run-1")).append(record(sample, "test-run-2"))
        val exported = JSONObject(bank.root.toString()).put("extra", JSONObject().put("custom", true))
        val restored = catalog.preview("\uFEFF$exported")

        assertTrue(exported.sameContent(restored.root))
        assertTrue(exported.sameContent(catalog.preview(restored.root.toString()).root))
        assertEquals(listOf(1, 2), restored.records.map { it.getInt("run") })
        assertEquals("样机回归", restored.environment.getString("batch"))
        assertTrue(catalog.initial.records.isEmpty())
        assertNull(catalog.upgrade(restored, catalog.baseline()))
    }

    /** 用法：由 JUnit 调用。无参数，无返回值。验证官方新增、改题号、重排和删除不改变历史证据。 */
    @Test
    fun upgradeRefreshesOnlyTheCurrentQuestionsAndKeepsHistory() {
        val original = question("original", "Q01", "原题")
        val removed = question("removed", "Q02")
        val old = catalog(original, removed)
        val current = old.initial.append(record(original, "r1")).append(record(removed, "r2"))
        val before = current.root.toString()
        val revised = question("original", "Q03", "新标题").put("prompt", "新版话术")
        val new = catalog(question("added", "Q01"), revised)

        val update = requireNotNull(new.upgrade(current, old.baseline()))
        assertEquals(listOf("added", "original"), update.bank.questions.map { it.getString("uid") })
        assertTrue(revised.sameContent(update.bank.byId.getValue("original")))
        assertFalse(update.bank.byId.containsKey("removed"))
        assertTrue(original.sameContent(update.bank.records[0].getJSONObject("q")))
        assertTrue(removed.sameContent(update.bank.records[1].getJSONObject("q")))
        assertTrue(current.environment.sameContent(update.bank.environment))
        assertEquals(before, current.root.toString())
        assertNull(new.upgrade(update.bank, update.baseline))
    }

    /** 用法：由 JUnit 调用。无参数，无返回值。验证手改、手删、自建题遇到连续两次发版时仍受保护。 */
    @Test
    fun localEditsAndDeletionsSurviveRemovalAndReintroduction() {
        val old = catalog(question("edited", "Q01"), question("deleted", "Q02"), question("withdrawn", "Q03"))
        val edited = question("edited", "Q01", "我的标题")
        val withdrawn = question("withdrawn", "Q03").put("expected", "我的通过条件")
        val custom = question("custom", "Q04")
        val current = old.initial.withQuestions(listOf(edited, withdrawn, custom))

        val middle = catalog(question("edited", "Q01", "新版标题"))
        val first = requireNotNull(middle.upgrade(current, old.baseline()))
        val next = catalog(question("edited", "Q01", "再次修改"), question("deleted", "Q02", "重新发布"))
        val second = requireNotNull(next.upgrade(first.bank, first.baseline))

        for (update in listOf(first, second)) {
            assertEquals(current.byId.keys, update.bank.byId.keys)
            for ((id, local) in current.byId) assertTrue(local.sameContent(update.bank.byId.getValue(id)))
            assertFalse(update.bank.byId.containsKey("deleted"))
        }
    }

    /** 用法：由 JUnit 调用。无参数，无返回值。内置题顺延后，下次升级仍须辨认出它是未手改的内置题。 */
    @Test
    fun renumberedBuiltinStillFollowsLaterUpdates() {
        val existing = question("existing", "Q01")
        val old = catalog(existing)
        val custom = question("custom", "Q20")
        val extra = question("extra", sample.getString("cat") + "11")
        val current = old.initial.withQuestions(listOf(existing, custom, extra))
        val incoming = question("incoming", "Q20")
        val first = requireNotNull(catalog(existing, incoming).upgrade(current, old.baseline()))
        val assigned = first.bank.byId.getValue("incoming").getString("id")
        assertFalse(current.questions.any { it.getString("id") == assigned })
        assertEquals("Q20", incoming.getString("id"))

        // 模拟基线经过数据库持久化，再次启动时从 JSON 恢复。
        val next = catalog(existing, question("incoming", "Q20", "第二版内置题"))
        val second = requireNotNull(next.upgrade(first.bank, JSONObject(first.baseline.toString())))
        val revised = second.bank.byId.getValue("incoming")
        assertEquals(assigned, revised.getString("id"))
        assertEquals("第二版内置题", revised.getString("title"))
        assertTrue(custom.sameContent(second.bank.byId.getValue("custom")))
        assertTrue(extra.sameContent(second.bank.byId.getValue("extra")))
        assertNull(next.upgrade(second.bank, second.baseline))
    }

    /** 用法：由 JUnit 调用。无参数，无返回值。模拟旧版网页备份，区分旧题的手动删除和未曾发放的新题。 */
    @Test
    fun olderBackupsOnlyReceiveQuestionsFromMissingReleases() {
        val catalog = catalog(question("early", "Q01"), question("middle", "Q06"), question("late", "Q11"))
        val deleted = catalog.initial.withQuestions(emptyList())
        val earliest = JSONObject(deleted.root.toString()).apply { remove("library") }
        val second = JSONObject(deleted.root.toString()).put("library", 2)
        assertEquals(setOf("middle", "late"), catalog.preview(earliest.toString()).byId.keys)
        assertEquals(setOf("late"), catalog.preview(second.toString()).byId.keys)
        assertTrue(catalog.preview(deleted.root.toString()).questions.isEmpty())
    }

    /** 用法：由 JUnit 调用。无参数，无返回值。模拟 library 3 旧库升级到 4：只补新增类别 N、Q、H，旧类别不补题也不复活已删题。 */
    @Test
    fun versionThreeOnlyReceivesNewCategories() {
        val old = question("old", "Q01")
        val newcat = question("newcat", "N01").put("cat", "N")
        val catalog = catalog(old, newcat, question("added", "Q13"))
        val deleted = catalog.initial.withQuestions(listOf(old))
        deleted.root.put("library", 3)
        val upgraded = catalog.preview(deleted.root.toString())
        assertEquals(setOf("old", "newcat"), upgraded.byId.keys)
        assertEquals(4, upgraded.root.optInt("library"))
    }

    /** 用法：由 JUnit 调用。无参数，无返回值。拒绝异常语法、重复标识、错误译文或损坏记录，确保原库不变。 */
    @Test
    fun invalidFilesAreRejectedWithoutTouchingLiveData() {
        val q = question("entry", "Q01")
        val catalog = catalog(q)
        val current = catalog.initial.append(record(q, "record"))
        val valid = current.root.toString()
        val malformed = listOf(
            valid.dropLast(1),
            "$valid {}",
            "/* comment */$valid",
            JSONObject(valid).put("version", 99).toString(),
            JSONObject(valid).put("library", 99).toString(),
            current.withQuestions(listOf(q, question("entry", "Q02"))).root.toString(),
            current.withQuestions(listOf(q, question("second", "Q01"))).root.toString(),
            current.withQuestions(listOf(q, question("record", "Q02"))).root.toString(),
            JSONObject(valid).apply {
                getJSONArray("q").getJSONObject(0).put("cn", JSONObject().put("prompt", "只翻译一轮"))
            }.toString(),
            JSONObject(valid).apply { getJSONArray("r").getJSONObject(0).put("score", 0) }.toString(),
            JSONObject(valid).apply { getJSONArray("r").getJSONObject(0).remove("notes") }.toString(),
        )
        for ((index, text) in malformed.withIndex()) {
            assertThrows("Invalid input at index $index was accepted", Exception::class.java) { catalog.preview(text) }
        }
        assertEquals(valid, current.root.toString())
    }
}
