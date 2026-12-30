package com.xdt.toytests

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 复测条件从历史记录恢复，不启动播放引擎、不访问个人文件。 */
class ReplayTaskTest {
    private val q = JSONObject().put("uid", "a").put("lang", "zh").put("region", "CN")
        .put("prompt", "第一轮\n第二轮").put("expected", "记得第一轮")
    private val other = JSONObject(q.toString()).put("uid", "b").put("prompt", "请停下")
    private val bank = QuestionBank(JSONObject().put("q", JSONArray(listOf(q, other))).put("env", JSONObject()).put("r", JSONArray()))

    /** 用法：传入一基轮数 number、背景 scene 和说话人 speaker，返回可独立改动的模拟播放记录。 */
    private fun play(number: Int, scene: String, speaker: String) = JSONObject()
        .put("turn", number).put("locale", "zh-CN").put("text", suiteLines(q)[number - 1]).put("source", "tts")
        .put("speaker", speaker).put("speech", .85).put("speed", 1.25).put("scene", scene).put("noise", .45)

    /** 用法：传入两轮独立的播放条件 first 和 second，返回含原始题目快照的历史判定。 */
    private fun row(first: JSONObject, second: JSONObject) = JSONObject()
        .put("key", "event").put("q", JSONObject(q.toString()))
        .put("rounds", JSONArray(listOf(first, second))).put("playback", second)
        .put("task", JSONObject().put("quietMs", 5000))

    /** 用法：JUnit 无参执行，校验逐轮切换、固定信噪比和按原计划打断，返回值为空。 */
    @Test
    fun preserveDistinctTurnsAndInterruption() {
        val cue = JSONObject().put("interruptUid", "b").put("interruptTurn", 1)
            .put("interruptText", "请停下").put("interruptCount", 2).put("interruptDelayMs", 800)
            .put("interruptSpeaker", "boy").put("interruptVolume", .9).put("interruptRandom", true)
        val first = play(1, "city", "male").put("snr", -5).put("timing", cue)
        val second = play(2, "metro", "girl")
        val record = row(first, second)
        val result = replayItem(record, bank, JSONObject()) { _, _, _ -> false }
        assertEquals("", result.problem)
        assertEquals(2, result.turns.size)
        val start = result.turns.first()
        assertEquals(RunCondition("zh-CN", "male", 1.25f, "city", .85f, 0f, -5, 1), start.condition)
        assertEquals(TimingPolicy(0, 0, "b", 0, 800, true, 2, "boy", .9f), start.timing)
        assertEquals(5000, start.quietMs)
        assertEquals(.45f, result.turns.last().condition.noise)
        assertEquals("girl", result.turns.last().condition.speaker)
        cue.put("interruptText", "已改动")
        assertTrue(replayItem(record, bank, JSONObject()) { _, _, _ -> true }.turns.isEmpty())
    }

    /** 用法：JUnit 无参执行，验证不完整、无效、改动、个人录音缺失、已删题都不可直接还原。无返回值。 */
    @Test
    fun changedSourcesAndMissingTurnsDoNotSilentlyFallBack() {
        val first = play(1, "quiet", "female")
        val second = play(2, "park", "own").put("source", "recording")
        val sample = row(first, second)
        assertEquals("own", replayItem(sample, bank, JSONObject()) { _, _, _ -> false }.problem)
        assertEquals("", replayItem(sample, bank, JSONObject()) { _, _, _ -> true }.problem)
        second.put("snr", 10.5)
        assertEquals("missing", replayItem(sample, bank, JSONObject()) { _, _, _ -> true }.problem)
        second.put("snr", 10)
        sample.remove("rounds")
        assertEquals("missing", replayItem(sample, bank, JSONObject()) { _, _, _ -> true }.problem)
        sample.getJSONObject("q").put("expected", "另一标准")
        assertEquals("changed", replayItem(sample, bank, JSONObject()) { _, _, _ -> true }.problem)
        assertEquals("deleted", replayItem(sample, bank.withQuestions(emptyList()), JSONObject()) { _, _, _ -> true }.problem)
    }

    /** 用法：JUnit 无参执行，验证人工插话不能在操作规则改变后直接按普通的两轮测试还原。无返回值。 */
    @Test
    fun changedInterruptIsNotEquivalent() {
        val record = row(play(1, "quiet", "female").put("manualInterrupt", true), play(2, "quiet", "female"))
        assertEquals("changed", replayItem(record, bank, JSONObject()) { _, _, _ -> false }.problem)
        val steps = JSONArray().put(Operation("live", 1, "立即插话", true).toJson())
        q.put("operations", steps)
        record.getJSONObject("q").put("operations", steps)
        assertTrue(replayItem(record, bank, JSONObject()) { _, _, _ -> false }.turns.first().manualInterrupt)
    }

    /** 用法：JUnit 无参执行，验证推迟操作后同题多次复测与方案重复项不串位，恢复断点保留任务和原有安静时长。无返回值。 */
    @Test
    fun deferredDuplicateRetestsSurviveResume() {
        val items = listOf("a", "b", "a").mapIndexed { i, id ->
            val condition = RunCondition("zh-CN", "male", 1f, "city", .8f, .2f, i, 1)
            ReplayItem("record$i", id, listOf(ReplayTurn(condition, TimingPolicy(), 5000, false)))
        }
        val config = TaskSettings("复测", setOf("a"), items.map { it.key }, true)
        val plan = TestPlan(isQueue = true, task = config, replay = items)
        val order = config.ordered(plan.sourceIds(emptyList()), null)
        assertEquals(listOf("b@1", "a@0", "a@2"), order)
        plan.start(order[0], AdvanceMode.LIST)
        val head = plan.checkpoint(order, order.last(), plan.sourceIds(order))
        val saved = Checkpoint.fromJson(JSONObject(head.toJson().toString()))
        assertEquals(order, saved.order())
        val restored = TestPlan.restore(saved, emptyMap(), items)
        assertNull(restored.requested)
        assertEquals(2, restored.replayTurn(order.last(), 0)?.condition?.snr)
        val result = restored.taskSnapshot(order[1], order, false)
        assertEquals(2, result.getInt("index"))
        assertEquals(plan.id, result.getString("id"))
        assertEquals("record0", result.getString("retestOf"))
        assertEquals(5000, result.getInt("quietMs"))
        assertFalse(result.getBoolean("complete"))
        val suite = TestSuite(ids = listOf("a", "b"), scenes = listOf("quiet", "city"), repeats = 2)
        val reordered = config.copy(replayKeys = emptyList()).ordered(suite.ids, suite)
        assertEquals(listOf("b@1", "b@3", "b@5", "b@7", "a@0", "a@2", "a@4", "a@6"), reordered)
        assertEquals("city", suite.condition(sourceIndex(reordered[1], 1)).scene)
    }

    /** 用法：JUnit 无参执行。使用可控时钟验证暂停、重复通知、后台与断点间隔不算有效测试耗时，无返回值。 */
    @Test
    fun elapsedTimeExcludesWaitAndRestarts() {
        var now = 1000L
        val clock = TaskClock { now }
        clock.track(true)
        now += 100
        clock.track(true)
        now += 500
        clock.track(false)
        now += 8000
        clock.track(false)
        assertEquals(600L, clock.elapsed())
        val resumed = TaskClock(clock.elapsed()) { now }
        now += 900
        resumed.track(true)
        now += 200
        assertEquals(800L, resumed.elapsed())
    }
}
