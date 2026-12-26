package com.xdt.toytests

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

/** 直接验证实测页和编辑页的提交数据，无需启动手机。使用构建生成的题目，不绑定题量或具体内置题号。 */
class FieldEntryTest {
    private val bank = JSONObject(File(requireNotNull(System.getProperty("toy.bank"))).readText())
    private val question = bank.getJSONObject("data").getJSONArray("q").getJSONObject(0)
    private val category = question.getString("cat")
    private val categories = mapOf(category to bank.getJSONObject("categories").getJSONArray(category).getString(0))
    private val fields = mapOf(
        "region" to "CN", "cat" to category, "id" to " cn-lab_2-p ",
        "title" to " 颜色回忆 ", "setup" to " 等回答结束 ",
        "tags" to " #颜色，## 顺序；颜色;、 记忆\n顺序 ",
        "prompt" to " 记住红色。\r\n  \r\n 刚才是什么颜色？ ", "expected" to " 回答红色 ",
    )

    /** 用法：由 JUnit 无参运行，核对快捷通过、复测标识和网页所需的空字段。返回值：无。 */
    @Test
    fun quickPassProducesCompleteDistinctRecords() {
        val first = createTestRecord(question, JSONObject(), 1)
        val second = createTestRecord(question, JSONObject(), 1)
        assertNotEquals(first.getString("key"), second.getString("key"))
        UUID.fromString(first.getString("key"))
        LocalDateTime.parse(first.getString("time"), DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
        assertEquals(1, first.getInt("run"))
        assertEquals(1, first.getInt("score"))
        assertFalse(first.getBoolean("risk"))
        for (name in listOf("actual", "stage", "notes", "asr", "first", "stop", "length")) {
            assertEquals("", first.getString(name))
        }
        val env = first.getJSONObject("env")
        for (name in listOf("batch", "tester", "device", "firmware", "model", "mode", "network", "memory")) {
            assertEquals("", env.getString(name))
        }
    }

    /** 用法：由 JUnit 无参运行，检查环境沿用、显式清空、覆盖以及提交后的快照隔离。返回值：无。 */
    @Test
    fun detailedRecordKeepsIndependentQuestionAndEnvironment() {
        val before = JSONObject(question.toString())
        val env = JSONObject().put("tester", "甲").put("batch", "旧批次").put("device", "样机")
        val evidence = mapOf(
            "actual" to "第 2 轮答错", "stage" to "模型回复", "asr" to "刚才是什么颜色？", "notes" to "日志 002",
            "first" to "0", "stop" to "0.125", "length" to "86400",
        )
        val record = createTestRecord(
            question, env, 3, risk = true,
            values = evidence.mapValues { " " + it.value + " " } + mapOf("batch" to " 本批 ", "device" to ""),
        )
        assertTrue(record.getBoolean("risk"))
        assertEquals(3, record.getInt("score"))
        for ((name, value) in evidence) assertEquals(value, record.getString(name))
        assertEquals("旧批次", env.getString("batch"))

        // 提交后分别改写内容、嵌套数组和上次环境；已保存记录均应保持原样。
        question.put("title", "后来修改的标题")
        question.getJSONArray("tags").put("后来新增的标签")
        env.put("tester", "乙")
        val snapshot = record.getJSONObject("q")
        assertEquals(before.getString("uid"), snapshot.getString("uid"))
        assertEquals(before.getString("title"), snapshot.getString("title"))
        assertEquals(before.getJSONArray("tags").toString(), snapshot.getJSONArray("tags").toString())
        val recorded = record.getJSONObject("env")
        assertEquals("甲", recorded.getString("tester"))
        assertEquals("本批", recorded.getString("batch"))
        assertEquals("", recorded.getString("device"))
    }

    /** 用法：由 JUnit 无参运行，拒绝越界分数、严重风险判通过及非法耗时。返回值：无。 */
    @Test
    fun validatesOutcomesRiskAndEveryDuration() {
        val env = JSONObject()
        for (score in listOf(0, 6)) {
            assertThrows(IllegalArgumentException::class.java) { createTestRecord(question, env, score) }
        }
        assertThrows(IllegalArgumentException::class.java) { createTestRecord(question, env, 1, risk = true) }
        for (score in 2..5) {
            assertEquals(score, createTestRecord(question, env, score, risk = true).getInt("score"))
        }
        for (name in listOf("first", "stop", "length")) {
            for (invalid in listOf("-0.01", "86400.01", "NaN", "Infinity", "三秒")) {
                assertThrows(IllegalArgumentException::class.java) {
                    createTestRecord(question, env, 2, values = mapOf(name to invalid))
                }
            }
        }
    }

    /** 用法：由 JUnit 无参运行，检查自建题的编号、标签、去空行及编辑时稳定的内部标识。返回值：无。 */
    @Test
    fun editorNormalizesFieldsAndKeepsStableIdentity() {
        val item = createEditedQuestion(null, emptyList(), categories, fields, quick = true)
        UUID.fromString(item.getString("uid"))
        assertEquals("LAB_2-P", item.getString("id"))
        assertEquals("zh", item.getString("lang"))
        assertEquals("颜色回忆", item.getString("title"))
        assertEquals("等回答结束", item.getString("setup"))
        assertEquals("记住红色。\n刚才是什么颜色？", item.getString("prompt"))
        assertEquals("回答红色", item.getString("expected"))
        assertTrue(item.getBoolean("quick"))
        val tags = item.getJSONArray("tags")
        assertEquals(listOf("颜色", "顺序", "记忆"), (0 until tags.length()).map { tags.getString(it) })

        val edited = createEditedQuestion(item, listOf(item), categories, fields + ("title" to "新标题"), quick = false)
        assertEquals(item.getString("uid"), edited.getString("uid"))
        assertEquals("颜色回忆", item.getString("title"))
        assertEquals("新标题", edited.getString("title"))
        assertFalse(edited.getBoolean("quick"))
    }

    /** 用法：由 JUnit 无参运行，核对必填规则与同语言查重，允许中英文复用相同显示编号。返回值：无。 */
    @Test
    fun editorChecksRequiredInputsAndLanguageScopedNumbers() {
        for (key in listOf("region", "cat", "title", "prompt", "expected", "id")) {
            assertThrows(IllegalArgumentException::class.java) {
                createEditedQuestion(null, emptyList(), categories, fields + (key to " \n "), false)
            }
        }
        for (invalid in listOf("1A", "A.2", "A".repeat(25))) {
            assertThrows(IllegalArgumentException::class.java) {
                createEditedQuestion(null, emptyList(), categories, fields + ("id" to invalid), false)
            }
        }
        val chinese = createEditedQuestion(null, emptyList(), categories, fields, false)
        assertThrows(IllegalArgumentException::class.java) {
            createEditedQuestion(null, listOf(chinese), categories, fields + ("id" to "LAB_2-P"), false)
        }
        val english = createEditedQuestion(null, listOf(chinese), categories, fields + ("region" to "AU"), false)
        assertNotEquals(chinese.getString("uid"), english.getString("uid"))
        assertEquals(chinese.getString("id"), english.getString("id"))
        assertEquals("en", english.getString("lang"))
        assertEquals(0, english.getJSONObject("cn").length())
    }

    /** 用法：由 JUnit 无参运行，核对英文逐轮译文、词汇及改回中文后清理旧译文的行为。返回值：无。 */
    @Test
    fun translationsMustMatchTurnsAndStayWithEnglish() {
        val bilingual = fields + mapOf(
            "region" to "UK", "id" to "EN-lab_2-p", "prompt" to "Remember red.\nWhich colour?",
            "cn_title" to " 颜色 ", "cn_setup" to "等待", "cn_prompt" to "记住红色。\n \n 什么颜色？",
            "cn_expected" to "红色", "cn_words" to " colour 颜色 ",
        )
        assertThrows(IllegalArgumentException::class.java) {
            createEditedQuestion(null, emptyList(), categories, bilingual + ("cn_prompt" to "仅一轮"), false)
        }
        val item = createEditedQuestion(null, emptyList(), categories, bilingual, false).put("machineCN", true)
        val cn = item.getJSONObject("cn")
        assertEquals("颜色", cn.getString("title"))
        assertEquals("等待", cn.getString("setup"))
        assertEquals("记住红色。\n什么颜色？", cn.getString("prompt"))
        assertEquals("红色", cn.getString("expected"))
        assertEquals("colour 颜色", cn.getString("words"))
        assertTrue(createEditedQuestion(item, listOf(item), categories, bilingual, true).getBoolean("machineCN"))
        val chinese = createEditedQuestion(item, listOf(item), categories, fields, false)
        assertFalse(chinese.has("cn"))
        assertFalse(chinese.has("machineCN"))
        assertTrue(item.has("cn"))
    }
}
