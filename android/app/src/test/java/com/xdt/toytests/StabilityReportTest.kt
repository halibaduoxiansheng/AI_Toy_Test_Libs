package com.xdt.toytests

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 覆盖稳定性、原条件复测及旧记录回退。样本均为内存对象，不访问手机音源。 */
class StabilityReportTest {
    /** 用法：传入固件 firmware、结果 score、场景 scene 与题目标识 uid。返回只有一轮的独立模拟记录。 */
    private fun run(firmware: String, score: Int, scene: String = "quiet", uid: String = "q") = JSONObject().apply {
        put("q", JSONObject().put("uid", uid).put("lang", "zh").put("prompt", "你好"))
        put("env", JSONObject().put("firmware", firmware).put("batch", "run-$firmware"))
        put("score", score)
        put("playback", JSONObject().put("turn", 1).put("locale", "zh-CN").put("text", "你好").put("source", "asset")
            .put("speaker", "female").put("speed", 1).put("speech", .85).put("scene", scene).put("noise", .25))
    }

    /** 用法：按保存顺序传入所有 records，返回仅有原题 q 的题库，其他题模拟已删除。 */
    private fun bank(vararg records: JSONObject) = QuestionBank(JSONObject()
        .put("q", JSONArray().put(JSONObject().put("uid", "q").put("lang", "zh").put("prompt", "你好")))
        .put("env", JSONObject()).put("r", JSONArray(records.toList())))

    /** 用法：由 JUnit 调用。无参数，无返回值。末次通过不能掩盖相同条件下此前的偶发失败。 */
    @Test
    fun intermittentFailuresStayVisibleAfterLastPass() {
        val old = List(10) { run("A", 1) }
        val current = List(10) { run("B", if (it < 3) 3 else 1) }
        val data = bank(*(old + current).toTypedArray())
        assertEquals(ComparisonStatus.PASSED, compareFirmware(data, "firmware", "A", "B").entries.single().status)
        val report = compareStability(data, "firmware", "A", "B")
        assertEquals(StabilityMetric(1, 10, 10, 100.0, 70.0), report.metrics.getValue("pass"))
        assertEquals(StabilityCounts(7, 0, 3), report.b)
        assertEquals(ComparisonStatus.REGRESSION, report.entries.single().status)
        assertSame(current[2], report.retest.single())
        assertEquals(0, report.smallSamples)
        assertEquals(0, pendingFailureCount(data))
        assertEquals(FailureStatus.RESOLVED, failureHistory(data).single().status)
    }

    /** 用法：由 JUnit 调用。无参数，无返回值。不同条件独立，按保存顺序标注其他固件的后续验证。 */
    @Test
    fun failureIsScopedToFirmwareAndSetup() {
        val city = run("A", 3, "city")
        val other = run("A", 3, "city")
        other.getJSONObject("playback").put("speaker", "male")
        val data = bank(city, run("A", 1), other, run("B", 1, "city"), run("A", 4, "city"), run("A", 5, "city"))
        val issues = failureHistory(data)
        assertEquals(2, pendingFailureCount(data))
        assertEquals(2, issues.size)
        assertTrue(issues.all { it.status == FailureStatus.PENDING })
        assertSame(other, issues.first().latest)
        assertNull(issues.first().verifiedIn)
        assertEquals("B", issues.last().verifiedIn)
        assertSame(city, issues.last().latest)
        val reopened = failureHistory(bank(city, run("B", 1, "city"), run("B", 3, "city")))
        assertTrue(reopened.all { it.verifiedIn == null })
    }

    /** 用法：由 JUnit 调用。无参数，无返回值。部分通过单列，按真实顺序记录解决及重新失败。 */
    @Test
    fun partialIsSeparateAndBlockedCannotClearIt() {
        val samples = listOf(run("A", 3), run("A", 2), run("A", 4))
        val pending = failureHistory(bank(*samples.toTypedArray())).single()
        assertEquals(FailureStatus.PARTIAL, pending.status)
        assertEquals(1, pending.failures)
        assertEquals(2, pending.history.size)
        val resolved = samples + run("A", 1)
        assertEquals(FailureStatus.RESOLVED, failureHistory(bank(*resolved.toTypedArray())).single().status)
        assertEquals(FailureStatus.PENDING, failureHistory(bank(*resolved.toTypedArray(), run("A", 3))).single().status)
    }

    /** 用法：由 JUnit 调用。无参数，无返回值。未知条件不可用于假定问题已修复，原题删除时仍能查阅。 */
    @Test
    fun missingDeletedAndEditedQuestionsAreIdentified() {
        val unknown = run("A", 3).apply { remove("playback") }
        val manual = run("A", 1).apply { remove("playback") }
        val changed = run("A", 3).apply { getJSONObject("q").put("prompt", "旧题") }
        val data = bank(unknown, manual, run("A", 3, uid = "removed"), changed, run("A", 1))
        val issues = failureHistory(data)
        assertEquals(3, issues.size)
        assertTrue(issues[0].changed)
        assertFalse(issues[1].available)
        assertTrue(issues[2].missing)
        assertEquals(2, pendingFailureCount(data))
    }

    /** 用法：由 JUnit 调用。无参数，无返回值。原话相同而通过标准改变时，不把新标准的通过记为已解决。 */
    @Test
    fun changedCriteriaDoNotResolveOlderFailures() {
        val old = run("A", 3).apply { getJSONObject("q").put("expected", "说明理由") }
        val issues = failureHistory(bank(old, run("A", 1), run("B", 1)))
        assertEquals(FailureStatus.PENDING, issues.single().status)
        assertTrue(issues.single().changed)
        assertNull(issues.single().verifiedIn)
    }

    /** 用法：由 JUnit 调用。无参数，无返回值。两个条件测试次数不同，比例和时长均按条件等权。 */
    @Test
    fun unequalCountsDoNotOverweightRepeatedConditions() {
        val many = List(19) { run("A", 1).put("first", "1") }
        val data = bank(*many.toTypedArray(), run("A", 3, "city").put("first", "5"),
            run("B", 1).put("first", "0"), run("B", 2, "city").put("first", "4"),
            run("B", 4), run("A", 5), run("A", 3, "bus").put("first", "100"), run("B", 3).apply { remove("playback") })
        val report = compareStability(data, "batch", "run-A", "run-B")
        assertEquals(2, report.pairs)
        assertEquals(2, report.smallSamples)
        assertEquals(2, report.excluded)
        assertEquals(4, report.entries.size)
        assertEquals(StabilityCounts(19, 0, 1), report.a)
        assertEquals(StabilityCounts(1, 1, 0), report.b)
        assertEquals(StabilityMetric(2, 20, 2, 50.0, 50.0), report.metrics["pass"])
        assertEquals(StabilityMetric(2, 20, 2, 3.0, 2.0), report.metrics["first"])
        assertEquals(StabilityMetric(2, 20, 2, 5.0, 4.0), report.metrics["maxFirst"])
        assertEquals(StabilityMetric(2, 20, 2, 5.0, 4.0), report.metrics["p95First"])
        assertTrue(report.entries.any { it.status == ComparisonStatus.CHANGED })
        assertTrue(report.entries.any { it.status == ComparisonStatus.INCOMPLETE })
    }

    /** 用法：由 JUnit 调用。无参数，无返回值。百分位按排序后顺位取值，无计时和无人工打断判定不计入样本。 */
    @Test
    fun metricsUseIndependentDenominatorsAndNearestRank() {
        val a = (1..20).map { run("A", 1).put("first", it.toString()) }
        val b = (1..40).map { run("B", 1).put("first", it.toString()) }
        a.first().put("interruptResult", "success").put("stop", "1").put("length", "1")
        b.first().put("interruptResult", "failed").put("stop", "0")
        a.first().getJSONObject("playback").put("timing", JSONObject().put("timeout", false))
        b.first().getJSONObject("playback").put("timing", JSONObject().put("timeout", true))
        val report = compareStability(bank(*(a + b).toTypedArray()), "firmware", "A", "B")
        assertEquals(StabilityMetric(1, 20, 40, 19.0, 38.0), report.metrics["p95First"])
        assertEquals(StabilityMetric(1, 1, 1, 100.0, 0.0), report.metrics["interrupt"])
        assertEquals(StabilityMetric(1, 1, 1, 0.0, 100.0), report.metrics["timeout"])
        assertEquals(StabilityMetric(1, 1, 1, 1.0, 0.0), report.metrics["stop"])
        assertNull(report.metrics["length"])
    }

    /** 用法：由 JUnit 调用。无参数，无返回值。同题多个退步条件分别复测，人工插话播放不可混入普通模式。 */
    @Test
    fun retestUsesEveryRegressedSetupAndRespectsManualInterruption() {
        val quiet = run("B", 3)
        val city = run("B", 3, "city")
        val manual = run("A", 1).apply { getJSONObject("playback").put("manualInterrupt", true) }
        val data = bank(run("A", 1), run("A", 1, "city"), quiet, city, manual)
        val latest = compareFirmware(data, "firmware", "A", "B")
        assertEquals(listOf(quiet, city), latest.regressionRecords)
        assertEquals(2, latest.pairs)
        val stability = compareStability(data, "firmware", "A", "B")
        assertEquals(listOf(quiet, city), stability.retest)
        assertEquals(3, stability.entries.size)
        assertEquals(2, stability.a.total)
        assertTrue(compareStability(data, "firmware", "B", "A").retest.isEmpty())
        manual.getJSONObject("playback").put("manualInterrupt", "true")
        assertNull(comparisonKey(manual))
    }
}
