package com.xdt.toytests

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 只验证题单推进和人工判定边界。这里用三道模拟题，不读写本机数据库。 */
class TestPlanTest {
    private val ids = listOf("b", "a", "c")

    /** 用法：传入题号 uid，返回模拟已由用户判定且存储成功的记录。 */
    private fun result(uid: String) = JSONObject().put("q", JSONObject().put("uid", uid)).put("score", 3)

    /** 用法：JUnit 无参执行。验证全自动播完后只进入未判定列表，任意顺序判定时均不漏题，无返回值。 */
    @Test
    fun playThenReview() {
        val plan = TestPlan(AdvanceMode.LIST, isQueue = true)
        plan.start("b")
        assertEquals("b", plan.requested)
        assertEquals("a", plan.answered("b", "snapshot-b", "a"))
        assertEquals("c", plan.answered("a", "snapshot-a", "c"))
        assertNull(plan.answered("c", "snapshot-c", null))
        assertTrue(plan.review && plan.showReview)
        assertNull(plan.requested)
        assertEquals(3, plan.pending.size)
        assertEquals("snapshot-b", plan.pending["b"])
        assertEquals("b", plan.graded(result("a"), ids, true))
        assertEquals("c", plan.graded(result("b"), ids, false))
        assertNull(plan.graded(result("c"), ids, false))
        assertTrue(plan.pending.isEmpty())
        assertFalse(plan.review)
    }

    /** 用法：JUnit 无参执行。逐题模式收到回话不能前进，只有成功保存后方可启动下一题，无返回值。 */
    @Test
    fun questionModeWaitsForGrading() {
        val plan = TestPlan(AdvanceMode.QUESTION, isQueue = true)
        plan.start("b")
        assertNull(plan.answered("b", "b", "a"))
        assertNull(plan.requested)
        assertTrue(plan.pending.isEmpty())
        assertEquals("a", plan.graded(result("b"), ids, false))
        assertEquals("a", plan.requested)
        plan.stop()
        assertNull(plan.requested)
        assertNull(plan.graded(result("a"), ids, false))
    }

    /** 用法：JUnit 无参执行。验证手动清单和普通单题不会因自动模式残留而意外开麦，无返回值。 */
    @Test
    fun manualAndStandaloneNeverStartNextMicrophone() {
        for (plan in listOf(TestPlan(isQueue = true), TestPlan(AdvanceMode.QUESTION))) {
            assertNull(plan.answered("a", "a", "c"))
            assertEquals("c", plan.graded(result("a"), ids, true))
            assertNull(plan.requested)
        }
    }

    /** 用法：JUnit 无参执行。验证清单中途退出自动时保留待判定内容，不追加虚构结果，无返回值。 */
    @Test
    fun stoppingKeepsCompletedItemsOnly() {
        val plan = TestPlan(AdvanceMode.LIST, isQueue = true)
        plan.answered("b", "snapshot", "a")
        plan.stop()
        assertNull(plan.requested)
        assertEquals(setOf("b"), plan.pending.keys.toSet())
        plan.openReview()
        assertTrue(plan.review)
    }
}
