package com.xdt.toytests

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 编辑页独立逻辑测试。仅使用临时字符串和 JSON，不需要界面、录音权限或本机文件。 */
class EditorTurnsTest {
    /** 用法：JUnit 无参执行，无返回值。验证示例仅用于空白新题，已有任何正文、翻译、标签或录音均不会被替换。 */
    @Test
    fun exampleNeverOverwritesAnExistingDraft() {
        val blank = mapOf("region" to "UK", "id" to "C08", "cat" to "C", "prompt" to "", "expected" to "")
        assertTrue(canFillExample(blank, false, false))
        assertFalse(canFillExample(blank, true, false))
        assertFalse(canFillExample(blank, false, true))
        for (field in listOf("prompt", "expected", "title", "setup", "tags", "cn_prompt", "spoken_yue")) {
            assertFalse(canFillExample(blank + (field to "Existing"), false, false))
        }
        assertFalse(canFillExample(blank + ("prompt" to "\n"), false, false))
    }

    /** 用法：JUnit 无参执行，无返回值。中英文示例均能按现有保存契约生成题目，地区、原话和标准各自匹配。 */
    @Test
    fun twoTurnExamplesProduceValidQuestionsForEachRegion() {
        for (region in listOf("CN", "US", "UK", "AU")) {
            val sample = editorExample(region)
            val prompt = sample.first + "\n" + sample.second
            val fields = mapOf("region" to region, "cat" to "C", "id" to "C01", "prompt" to prompt,
                "title" to suggestedTitle(sample.first), "expected" to sample.expected)
            val item = createEditedQuestion(null, emptyList(), mapOf("C" to "conversation"), fields, false)
            val name = if (region == "CN") "小雨" else "Sam"
            assertTrue(name in sample.first && name in item.getString("expected"))
            assertEquals(region, item.getString("region"))
            assertEquals(if (region == "CN") "zh" else "en", item.getString("lang"))
            assertEquals(sample.first, item.getString("title"))
            assertEquals(listOf(sample.first, sample.second), item.getString("prompt").lines())
        }
    }

    /** 用法：JUnit 无参执行，无返回值。多行粘贴只替换当前轮，过滤空行和多种行尾，单行输入允许保留草稿空格。 */
    @Test
    fun multilinePasteKeepsNeighboursAndEmptyCards() {
        val before = listOf("A", "", "D")
        assertEquals(listOf("A", "B", "C", "D"), editedTurns(before, 1, " B \r\n   \n C\r"))
        assertEquals(listOf("A", " B ", "D"), editedTurns(before, 1, " B "))
        assertEquals(before, editedTurns(before, 1, "\n\n"))
        assertEquals(listOf("A", "", "D"), before)
    }

    /** 用法：JUnit 无参执行，无返回值。相同原话的不同录音在删轮或批量插入后不会相互顶替。 */
    @Test
    fun repeatedPromptsDoNotInheritShiftedRecordings() {
        val before = listOf("hi", "again", "again")
        val old = recordingKey("en", 1, "again")
        val shifted = displacedKeys("en", before, listOf("hi", "again"), 1)
        assertEquals(setOf(old), shifted)
        assertNotEquals(old, recordingKey("en", 2, "again"))
        assertTrue(displacedKeys("en", before, before + "", before.size).isEmpty())
        assertTrue(displacedKeys("en", before, listOf("hi", "different"), 1).isEmpty())
        assertEquals(setOf(old, recordingKey("en", 2, "again")),
            displacedKeys("en", before, listOf("hi", "again", "again", "again"), 1))
    }

    /** 用法：JUnit 无参执行，无返回值。自动标题只截短显示文字，不截断表情的代理对，也不影响原话。 */
    @Test
    fun titleTruncationPreservesSupplementaryCharacters() {
        assertEquals("Hello", suggestedTitle(" Hello "))
        val title = suggestedTitle("a".repeat(38) + "🌈" + "b".repeat(5))
        assertEquals("a".repeat(38) + "🌈…", title)
        assertEquals(40, title.codePointCount(0, title.length))
    }
}
