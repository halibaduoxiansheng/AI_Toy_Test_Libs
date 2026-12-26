package com.xdt.toytests

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 仅用模拟话术和判定验证逐题、集中复核、断点恢复及首页过滤，不操作麦克风。 */
class SessionFlowTest {
    private val suite = TestSuite(ids = listOf("a"), speakers = listOf("female", "male"), repeats = 2)
    private val order = suite.slots()

    /** 用法：传入模拟判定 score 和题号 uid，返回最小的测试记录。 */
    private fun record(score: Int, uid: String = "a") = JSONObject()
        .put("q", JSONObject().put("uid", uid)).put("score", score)

    /** 用法：JUnit 无参执行，验证同题四次播放独立复核、乱序判定和失败回滚。无返回值。 */
    @Test
    fun duplicateQuestionReviewsAreIndependent() {
        val plan = TestPlan(AdvanceMode.LIST, isQueue = true, suite = suite)
        plan.start(order.first())
        order.forEachIndexed { index, slot ->
            val snapshot = JSONObject().put("turn", 1).put("speaker", suite.condition(index).speaker).toString()
            plan.drafts[slot] = StepDraft().played(snapshot)
            plan.answered(slot, snapshot, order.getOrNull(index + 1))
        }
        val head = plan.checkpoint(order, order.last(), suite.ids)
        val restored = TestPlan.restore(Checkpoint.fromJson(head.toJson()), plan.drafts)
        assertTrue(restored.review && restored.showReview)
        assertEquals(4, restored.pending.size)
        val after = restored.forCommit()
        assertEquals(order.first(), after.graded(record(1), order, true, order[2]))
        assertEquals(4, restored.pending.size)
        assertEquals(3, after.drafts.size)
        assertEquals("male", JSONObject(after.pending.getValue(order[1])).getString("speaker"))
        assertEquals(order[1], after.graded(record(2), order, true, order[0]))
        assertEquals(order[3], after.graded(record(3), order, true, order[1]))
        assertNull(after.graded(record(1), order, true, order[3]))
        assertTrue(after.pending.isEmpty() && after.drafts.isEmpty())
        assertEquals(order.indices.toSet(), after.graded)
    }

    /** 用法：JUnit 无参执行。恢复表单后保存判定不可开麦，要等再次主动开始。无返回值。 */
    @Test
    fun resumeIsSilentEvenAfterSavingDraft() {
        val plan = TestPlan(AdvanceMode.QUESTION, isQueue = true, suite = suite)
        plan.start(order.first())
        plan.drafts[order.first()] = StepDraft(turn = 2, form = true, score = 2, values = mapOf("notes" to "example"))
        val head = plan.checkpoint(order, order.first(), suite.ids)
        val restored = TestPlan.restore(head, plan.drafts)
        assertNull(restored.requested)
        assertEquals(AdvanceMode.MANUAL, restored.mode)
        assertEquals(AdvanceMode.QUESTION, restored.preferredMode)
        assertEquals(2, restored.drafts[order.first()]?.turn)
        val next = restored.forCommit()
        assertEquals(order[1], next.graded(record(2), order, true, order.first()))
        assertNull(next.requested)
        next.start(order[1], next.preferredMode)
        assertEquals(order[1], next.requested)
        assertEquals(order[2], next.graded(record(2), order, true, order[1]))
        assertEquals(order[2], next.requested)
    }

    /** 用法：JUnit 无参执行。首页按最后一次有效判定筛选，排除已删除以及后来通过的题。无返回值。 */
    @Test
    fun retestsRespectLatestGradeAndQuestionRemoval() {
        val questions = listOf("a", "b", "c").map { JSONObject().put("uid", it) }
        val records = listOf(record(3), record(3, "b"), record(3, "c"), record(4), record(5, "b"),
            record(1, "c"), record(3, "removed"))
        val bank = QuestionBank(JSONObject().put("env", JSONObject()).put("q", JSONArray(questions)).put("r", JSONArray(records)))
        assertEquals(listOf("b", "a"), failedQuestions(bank))
    }
}
