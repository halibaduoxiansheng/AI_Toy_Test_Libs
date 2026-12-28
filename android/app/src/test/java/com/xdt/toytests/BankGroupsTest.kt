package com.xdt.toytests

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 只核对题库页的分组筛选与新建地区，不读取真实题库、录音或存档。 */
class BankGroupsTest {
    private val ids = linkedSetOf("zh-a", "en-a", "zh-b", "en-b", "zh-c")
    private val first = QuestionGroup("first", "混合测试", listOf("en-b", "zh-a", "en-a"))
    private val second = QuestionGroup("second", "复测", listOf("en-a", "zh-b"))

    /** 用法：JUnit 无参调用，无返回值。同一题可以进入两个组，全部和未分组均保留题库原顺序。 */
    @Test
    fun overlappingGroupsKeepIndependentOrderWithoutDuplicatingQuestions() {
        val index = BankGroupIndex(ids, listOf(first, second))
        assertEquals(ids.toList(), index.ids(null))
        assertEquals(first.ids, index.ids("first"))
        assertEquals(second.ids, index.ids("second"))
        assertEquals(listOf("zh-c"), index.ids(""))
        assertEquals(listOf("en-b", "en-a"), index.ids("first").filter { it.startsWith("en-") })
        assertEquals(first.ids, index.ids("first"))
    }

    /** 用法：JUnit 无参调用，无返回值。改名保留原选择，删除组后选择回到全部，其他组仍可包含同一题。 */
    @Test
    fun renamedAndRemovedGroupsResolveByStableId() {
        val renamed = BankGroupIndex(ids, listOf(first.copy(name = "新名称"), second))
        assertEquals("first", renamed.resolve(first.id))
        assertEquals(first.ids, renamed.ids(first.id))
        val afterRemoval = BankGroupIndex(ids, listOf(second))
        assertNull(afterRemoval.resolve(first.id))
        assertEquals(ids.toList(), afterRemoval.ids(first.id))
        assertEquals(listOf("zh-a", "en-b", "zh-c"), afterRemoval.ids(""))
        assertEquals(second.ids, afterRemoval.ids(second.id))
    }

    /** 用法：JUnit 无参调用，无返回值。空组、未分组和全部三个状态各自独立，缺题或过期关联不会增加计数。 */
    @Test
    fun emptyGroupIsDistinctFromAllAndUngrouped() {
        val empty = QuestionGroup("empty", "待整理")
        val index = BankGroupIndex(ids, listOf(empty, first.copy(ids = listOf("missing", "en-a", "en-a"))))
        assertTrue(index.ids(empty.id).isEmpty())
        assertEquals(listOf("en-a"), index.ids(first.id))
        assertEquals("", index.resolve(""))
        assertNull(index.resolve(null))
        assertEquals(listOf("zh-a", "zh-b", "en-b", "zh-c"), index.ids(""))
        assertEquals(ids.toList(), BankGroupIndex(ids, emptyList()).ids(""))
        assertTrue(BankGroupIndex(emptySet(), listOf(first)).ids(null).isEmpty())
    }

    /** 用法：JUnit 无参调用，无返回值。核对新建题目的默认地区及英文筛选中明确指定的不同地区。 */
    @Test
    fun newQuestionUsesTheCurrentRegionOrTheLanguageDefault() {
        assertEquals("CN", bankNewRegion("", ""))
        assertEquals("CN", bankNewRegion("zh", ""))
        assertEquals("CN", bankNewRegion("", "CN"))
        assertEquals("US", bankNewRegion("en", ""))
        for (region in listOf("US", "UK", "AU")) {
            assertEquals(region, bankNewRegion("en", region))
            assertEquals(region, bankNewRegion("", region))
        }
    }
}
