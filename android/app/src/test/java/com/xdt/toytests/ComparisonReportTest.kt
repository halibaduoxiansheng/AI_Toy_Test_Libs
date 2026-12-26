package com.xdt.toytests

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 只使用内存中的历史记录，覆盖配对、分母、缺项、旧快照和退步题去重，不调用设备。 */
class ComparisonReportTest {
    /** 用法：传入固件组 group、判定 score 和可选永久题号 uid。返回独立的模拟实测记录。 */
    private fun record(group: String, score: Int, uid: String = "q") = JSONObject().apply {
        put("q", JSONObject().put("uid", uid).put("lang", "zh").put("prompt", "你好"))
        put("env", JSONObject().put("firmware", group).put("batch", "batch-$group"))
        put("score", score)
        put("playback", JSONObject().put("turn", 1).put("locale", "zh-CN").put("text", "你好")
            .put("source", "asset").put("speaker", "female").put("speed", 1).put("speech", .85).put("scene", "quiet"))
    }

    /** 用法：传入按保存顺序排列的样本 records。返回仅有题号 q 仍在库内的模拟整库。 */
    private fun bank(vararg records: JSONObject) = QuestionBank(JSONObject()
        .put("q", JSONArray().put(JSONObject().put("uid", "q")))
        .put("env", JSONObject()).put("r", JSONArray(records.toList())))

    /** 用法：传入两份记录 a、b。返回按固件 A、B 执行对比后的结果。 */
    private fun compare(a: JSONObject, b: JSONObject) = compareFirmware(bank(a, b), "firmware", "A", "B")

    /** 用法：JUnit 无参执行。验证最近有效记录、阻塞与不适用、分类和方向交换。无返回值。 */
    @Test
    fun latestValidResultWins() {
        val data = bank(
            record("A", 3), record("A", 1), record("A", 4), record("B", 1), record("B", 2), record("B", 5),
            record("A", 2, "fixed"), record("B", 1, "fixed"),
            record("A", 3, "still"), record("B", 3, "still"),
            record("A", 1, "pass"), record("B", 1, "pass"),
        )
        val result = compareFirmware(data, "batch", "batch-A", "batch-B")
        assertEquals(4, result.pairs)
        assertEquals(2, result.excluded)
        assertEquals(listOf("q"), result.retest)
        assertEquals(PairedMeasure(4, 50.0, 50.0), result.metrics["pass"])
        assertEquals(
            listOf(ComparisonStatus.REGRESSION, ComparisonStatus.IMPROVED, ComparisonStatus.STILL_FAILING, ComparisonStatus.PASSED),
            result.entries.map { it.status },
        )
        assertTrue(compareFirmware(data, "firmware", "B", "A").retest.isEmpty())
    }

    /** 用法：JUnit 无参执行。修改不同的播放字段或原话必须无法配对，缺失播放条件不猜测。无返回值。 */
    @Test
    fun strictPlaybackAndScriptMatching() {
        val a = record("A", 1)
        for ((field, value) in mapOf("text" to "别的内容", "speaker" to "boy", "speed" to 1.25, "locale" to "zh-HK",
            "speech" to 0, "source" to "recording")) {
            val b = record("B", 3)
            b.getJSONObject("playback").put(field, value)
            val result = compare(a, b)
            assertEquals(field, 0, result.pairs)
            assertTrue(result.entries.all { it.status == ComparisonStatus.CHANGED })
            assertTrue(result.retest.isEmpty())
        }
        val b = record("B", 3)
        b.getJSONObject("q").put("prompt", "内容已改变")
        assertEquals(0, compare(a, b).pairs)
        b.remove("playback")
        assertTrue(compare(a, b).entries.any { it.status == ComparisonStatus.INCOMPLETE })
        assertTrue(compare(a, record("B", 3, "other")).entries.all { it.status == ComparisonStatus.ONE_SIDE })
    }

    /** 用法：JUnit 无参执行。验证固定信噪比、背景手动音量、重复题组以及官方已删除的问题。无返回值。 */
    @Test
    fun separateConfigurationsRetestOnce() {
        val a = record("A", 1)
        val b = record("B", 3)
        a.getJSONObject("playback").put("scene", "city").put("noise", .4)
        b.getJSONObject("playback").put("scene", "city").put("noise", .6)
        assertEquals(0, compare(a, b).pairs)
        a.getJSONObject("playback").put("snr", 0)
        b.getJSONObject("playback").put("snr", 0.0)
        assertEquals(1, compare(a, b).pairs)
        val data = bank(a, b, record("A", 1), record("B", 3), record("A", 1, "deleted"), record("B", 3, "deleted"))
        val report = compareFirmware(data, "firmware", "A", "B")
        assertEquals(3, report.pairs)
        assertEquals(listOf("q"), report.retest)
    }

    /** 用法：JUnit 无参执行。相同插话配置不受实测触发次数和阈值变化影响；配置变化或前轮变化不配对。无返回值。 */
    @Test
    fun matchAllTurnsAndPlannedInterruptionsOnly() {
        val a = record("A", 1)
        val b = record("B", 1)
        for (r in listOf(a, b)) {
            r.getJSONObject("q").put("prompt", "你好\n再见")
            val first = r.getJSONObject("playback")
            val timing = JSONObject().put("interruptCount", 2).put("interruptDelayMs", 400).put("interruptRandom", true)
                .put("interruptText", "等等").put("interruptVolume", .5).put("interruptSpeaker", "boy")
            val last = JSONObject(first.toString()).put("turn", 2).put("text", "再见")
            first.put("timing", timing)
            r.put("rounds", JSONArray().put(first).put(last)).put("playback", last)
        }
        val firstB = b.getJSONArray("rounds").getJSONObject(0)
        val timingB = firstB.getJSONObject("timing")
        timingB.put("firstLimitMs", 1500).put("interruptions", 1).put("interruptActualMs", JSONArray().put(800))
        assertEquals(1, compare(a, b).pairs)
        timingB.put("interruptDelayMs", 500)
        assertEquals(0, compare(a, b).pairs)
        timingB.put("interruptDelayMs", 400)
        firstB.put("text", "第一轮改了")
        assertEquals(0, compare(a, b).pairs)
    }

    /** 用法：JUnit 无参执行。验证分指标只统计两侧均有值的样本，零值与缺项分开，未确认打断不计失败。无返回值。 */
    @Test
    fun metricsUseSharedSamples() {
        val a = record("A", 1).put("first", "0").put("stop", "2").put("interruptResult", "success")
        val b = record("B", 3).put("first", "1.2").put("stop", "").put("interruptResult", "failed")
        a.getJSONObject("playback").put("timing", JSONObject().put("timeout", false))
        b.getJSONObject("playback").put("timing", JSONObject().put("timeout", true))
        val c = record("A", 2, "old").put("first", "3").put("length", "NaN")
        val d = record("B", 1, "old").put("length", "5").put("interruptResult", "success")
        val result = compareFirmware(bank(a, b, c, d), "firmware", "A", "B")
        assertEquals(PairedMeasure(1, 0.0, 1.2), result.metrics["first"])
        assertEquals(PairedMeasure(1, 0.0, 100.0), result.metrics["timeout"])
        assertEquals(PairedMeasure(1, 100.0, 0.0), result.metrics["interrupt"])
        assertFalse("stop" in result.metrics)
        assertFalse("length" in result.metrics)
        assertEquals(2, result.metrics.getValue("pass").count)
    }

    /** 用法：JUnit 无参执行。轮次明细相同但最近重播的轮次不同，避免比较来自不同话术的耗时。无返回值。 */
    @Test
    fun replayingDifferentTurnsChangesComparison() {
        val a = record("A", 1)
        val b = record("B", 3)
        for (r in listOf(a, b)) {
            r.getJSONObject("q").put("prompt", "你好\n再见")
            val first = r.getJSONObject("playback")
            val last = JSONObject(first.toString()).put("turn", 2).put("text", "再见")
            r.put("rounds", JSONArray().put(first).put(last))
            if (r === a) r.put("playback", last)
        }
        assertEquals(0, compare(a, b).pairs)
        b.put("playback", b.getJSONArray("rounds").getJSONObject(1))
        assertEquals(1, compare(a, b).pairs)
    }

    /** 用法：JUnit 无参执行。验证自动估值按秒换算、无打断配置不误用附加字段，未知超时状态不冒充正常。无返回值。 */
    @Test
    fun automaticMetricsKeepUnitsAndUnknowns() {
        val a = record("A", 1)
        val b = record("B", 1)
        a.getJSONObject("playback").put("timing", JSONObject().put("promptMs", 1200).put("totalMs", 3000)
            .put("interruptions", 0).put("interruptDelayMs", 350))
        b.getJSONObject("playback").put("timing", JSONObject().put("promptMs", 1200).put("totalMs", 4020)
            .put("timeout", false))
        val result = compare(a, b)
        assertEquals(PairedMeasure(1, 1.2, 1.2), result.metrics["promptMs"])
        assertEquals(PairedMeasure(1, 3.0, 4.02), result.metrics["totalMs"])
        assertFalse("timeout" in result.metrics)
        assertFalse("interrupt" in result.metrics)
    }
}
