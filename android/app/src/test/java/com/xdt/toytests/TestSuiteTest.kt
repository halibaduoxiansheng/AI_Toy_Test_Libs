package com.xdt.toytests

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 本地单元测试只使用内存中的题目、方案及播放快照，不读取本机数据，也不启动录音和播放。 */
class TestSuiteTest {
    private val policy = TimingPolicy(
        firstLimitMs = 1250, replyLimitMs = 89000, interruptUid = "cue", interruptTurn = 1,
        delayMs = 2750, random = true, count = 4, speaker = "boy", volume = .63f,
    )
    private val suite = TestSuite(
        id = "suite-a", name = "跨语种测试 · A", ids = listOf("b", "a", "c"),
        locales = listOf("zh-HK", "en-AU"), speakers = listOf("senior", "male"),
        speeds = listOf(.8f, 1f, 1.3f), scenes = listOf("city", "quiet"),
        speech = .82f, noise = .27f, snr = -5, repeats = 3,
        mode = AdvanceMode.LIST, quietMs = 4000, timing = policy,
    )

    /** 用法：JUnit 无参执行，无返回值。以嵌套循环独立核对每个组合、每次重复及非字母顺序的题号。 */
    @Test
    fun combinationsRunTheEntireOrderedListBeforeChangingConditions() {
        assertEquals(24L, suite.combinations)
        assertEquals(216L, suite.total)
        val slots = suite.slots()
        assertEquals(216, slots.size)
        assertEquals(216, slots.toSet().size)
        assertEquals("plain-id", questionUid("plain-id"))

        var index = 0
        for (repeat in 1..3) {
            for (language in suite.locales) for (speaker in suite.speakers) {
                for (rate in suite.speeds) for (scene in suite.scenes) {
                    val expected = RunCondition(language, speaker, rate, scene, .82f, .27f, -5, repeat)
                    for (uid in suite.ids) {
                        assertEquals(uid, questionUid(slots[index]))
                        assertEquals(expected, suite.condition(index))
                        index++
                    }
                }
            }
        }
        assertEquals(slots.size, index)
        assertThrows(IllegalArgumentException::class.java) { suite.condition(-1) }
        assertThrows(IllegalArgumentException::class.java) { suite.condition(index) }
    }

    /** 用法：JUnit 无参执行，无返回值。核对精确上限、每个维度空选择以及超额拒绝，防止误启动空任务。 */
    @Test
    fun slotLimitsApplyBeforeExpandingTheTask() {
        val limit = TestSuite(ids = List(100) { "q-$it" }, repeats = 100)
        val slots = limit.slots()
        assertEquals(10_000, slots.size)
        assertEquals("q-99", questionUid(slots.last()))
        assertEquals(100, limit.condition(9999).repeat)
        val invalid = listOf(
            limit.copy(ids = limit.ids + "extra"),
            limit.copy(ids = listOf("single"), repeats = 101),
            limit.copy(repeats = 0),
            limit.copy(ids = emptyList()),
            limit.copy(locales = emptyList()),
            limit.copy(speakers = emptyList()),
            limit.copy(speeds = emptyList()),
            limit.copy(scenes = emptyList()),
        )
        for (item in invalid) assertThrows(IllegalArgumentException::class.java) { item.slots() }
    }

    /** 用法：JUnit 无参执行，无返回值。串行化再重新解析，覆盖空草稿、手动混音、零分贝、随机插话及所有推进模式。 */
    @Test
    fun configurationRoundTripsWithoutLosingOrderOrNullableSnr() {
        val variants = listOf(
            suite,
            suite.copy(snr = 0, mode = AdvanceMode.QUESTION),
            suite.copy(locales = listOf("auto"), speakers = listOf("own"), snr = null, mode = AdvanceMode.MANUAL),
            TestSuite(),
            TestSuite(locales = emptyList(), speakers = emptyList(), speeds = emptyList(), scenes = emptyList()),
        )
        for (value in variants) {
            val restored = TestSuite.fromJson(JSONObject(value.toJson().toString()))
            assertEquals(value, restored)
            assertEquals(value.total, restored.total)
            if (value.total > 0) {
                assertEquals(value.slots(), restored.slots())
                assertEquals(value.condition(0), restored.condition(0))
            }
        }
        assertEquals(TimingPolicy(), TimingPolicy.fromJson(JSONObject()))
        assertEquals(policy, TimingPolicy.fromJson(JSONObject(policy.toJson().toString())))
    }

    /** 用法：无参调用。返回包含测试原题、打断题和未选题的最小内存题库，仅用于校验恢复时的话术匹配。 */
    private fun sampleBank(): QuestionBank {
        val rows = JSONArray()
        for (uid in suite.ids + listOf("cue", "unused")) {
            rows.put(JSONObject().put("uid", uid).put("lang", "zh").put("region", "CN")
                .put("prompt", "$uid 开始\n$uid 继续").put("expected", "$uid 结束")
                .put("spoken", JSONObject().put("en", "Start\nContinue").put("yue", "開始\n繼續")))
        }
        return QuestionBank(JSONObject().put("q", rows).put("r", JSONArray()).put("env", JSONObject()))
    }

    /** 用法：JUnit 无参执行，无返回值。恢复第二遍中间位置，检查相关题变更时拒绝错位续测，未选题改动不阻断。 */
    @Test
    fun checkpointRestoresTheCorrectOccurrenceAndRejectsChangedPrompts() {
        val bank = sampleBank()
        val header = Checkpoint(
            id = "run-a", updated = 42L, suite = suite, ids = suite.ids, signature = questionSignature(bank, suite.ids, policy),
            position = 73, turn = 1, queue = true, mode = suite.mode, quietMs = suite.quietMs,
            timing = policy, review = true, graded = setOf(0, 3, 72), environment = JSONObject().put("firmware", "fw-a"),
        )
        val restored = Checkpoint.fromJson(JSONObject(header.toJson().toString()))
        assertEquals(header.suite, restored.suite)
        assertEquals(216, restored.total)
        assertEquals("a", restored.uid)
        assertEquals(1, restored.turn)
        assertEquals(2, suite.condition(restored.position).repeat)
        assertEquals(suite.slots(), restored.order())
        assertEquals(header.graded, restored.graded)
        assertTrue(restored.review)
        assertEquals("fw-a", restored.environment.getString("firmware"))
        assertTrue(restored.valid(bank))

        for (uid in listOf("b", "cue")) {
            val missing = bank.withQuestions(bank.questions.filterNot { it.getString("uid") == uid })
            assertFalse(restored.valid(missing))
            for (field in listOf("prompt", "expected", "region", "lang")) {
                val changed = sampleBank()
                changed.byId.getValue(uid).put(field, "changed")
                assertFalse(restored.valid(changed))
            }
            val translated = sampleBank()
            translated.byId.getValue(uid).getJSONObject("spoken").put("yue", "改咗")
            assertFalse(restored.valid(translated))
        }
        bank.byId.getValue("unused").put("prompt", "unrelated")
        assertTrue(restored.valid(bank))

        val plain = header.copy(suite = null, position = 1)
        val plainRestored = Checkpoint.fromJson(JSONObject(plain.toJson().toString()))
        assertNull(plainRestored.suite)
        assertEquals(suite.ids, plainRestored.order())
        assertEquals(3, plainRestored.total)
    }

    /** 用法：JUnit 无参执行，无返回值。重播同一轮替换条件，人工判定只带正式字段，留空的人工耗时不会被估算覆盖。 */
    @Test
    fun replayKeepsTheLatestConditionsWithoutDuplicatingRoundsOrOverwritingManualValues() {
        val first = JSONObject().put("turn", 1).put("text", "start")
        val second = JSONObject().put("turn", 2).put("text", "continue")
        val timing = JSONObject().put("firstMs", 350).put("replyMs", 2125)
        val replay = JSONObject(first.toString()).put("text", "replayed").put("timing", timing)
        val draft = StepDraft(turn = 1, form = true, score = 3, risk = true, answered = true, pending = true,
            values = mapOf("first" to "", "interruptResult" to "success", "notes" to "local-draft"))
            .played(first.toString()).played(second.toString()).played(replay.toString())
        val saved = StepDraft.fromJson(JSONObject(draft.toJson().toString()))
        assertEquals(2, saved.rounds.size)
        assertEquals(1, saved.latest)
        assertEquals(draft.values, saved.values)
        assertTrue(saved.pending && saved.risk && saved.form && saved.answered)
        assertEquals(mapOf("first" to "0.35", "length" to "2.125"), saved.estimates())

        val record = JSONObject().put("first", "").put("score", 3)
        saved.attach(record, suite, 73)
        assertEquals("", record.getString("first"))
        assertEquals("2.125", record.getString("length"))
        assertEquals("success", record.getString("interruptResult"))
        assertEquals("replayed", record.getJSONObject("playback").getString("text"))
        val rounds = record.getJSONArray("rounds").objects()
        assertEquals(listOf(1, 2), rounds.map { it.getInt("turn") })
        assertEquals(listOf("replayed", "continue"), rounds.map { it.getString("text") })
        val metadata = record.getJSONObject("suite")
        assertEquals(suite.name, metadata.getString("name"))
        assertEquals(2, metadata.getInt("repeat"))
        assertEquals(73, metadata.getInt("index"))
        assertEquals(216L, metadata.getLong("total"))
        assertFalse(record.toString().contains("local-draft"))
        assertFalse(record.has("pending"))

        val manual = JSONObject().put("first", "1.75")
        saved.copy(values = emptyMap()).attach(manual, null, 1)
        assertEquals("1.75", manual.getString("first"))
        assertFalse(manual.has("suite"))
        assertFalse(manual.has("interruptResult"))
        assertTrue(StepDraft().estimates().isEmpty())
    }
}
