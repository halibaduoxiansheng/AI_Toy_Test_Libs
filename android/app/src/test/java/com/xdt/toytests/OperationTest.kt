package com.xdt.toytests

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** 通过真正随 APK 打包的网页数据验证触发顺序、输入校验和覆盖安装，不读写用户数据。 */
class OperationTest {
    private val seed = JSONObject(File(requireNotNull(System.getProperty("toy.bank"))).readText())
    private val catalog = Catalog(seed)

    /** 用法：输入内置永久标识 uid，返回独立副本，避免测例修改基线或其他题目的内容。 */
    private fun item(uid: String) = JSONObject(catalog.initial.byId.getValue(uid).toString())

    /** 用法：JUnit 无参执行。核对同编号中英文题的换会话时机、两次插话、实体按键和恢复音量。无返回值。 */
    @Test
    fun bundledStepsRespectEachScript() {
        assertEquals(listOf(2, 3), operationsOf(item("zh-M10")).filter { it.kind == "turn" }.map { it.turn })
        assertEquals(listOf(2), operationsOf(item("en-M10")).filter { it.kind == "turn" }.map { it.turn })
        assertEquals(listOf(1, 2), operationsOf(item("zh-I05")).filter { it.interrupt }.map { it.turn })
        assertEquals(listOf(1, 2), operationsOf(item("en-I05")).filter { it.interrupt }.map { it.turn })
        assertFalse(operationsOf(item("zh-I02")).single().interrupt)
        assertEquals(listOf("before", "after"), operationsOf(item("zh-T01")).map { it.kind })
        assertTrue(operationsOf(item("zh-C05")).isEmpty())
    }

    /**
     * 用法：JUnit 无参执行。对每道内置题逐轮进入题前、轮前、回答中和题后阶段。
     * 每个节点都模拟保存退出再确认，验证顺序、去重和未完成节点在回到前台时仍可见。无返回值。
     */
    @Test
    fun everyBundledStepCanResumeAndRunsExactlyOnce() {
        for (question in catalog.initial.questions) {
            val uid = question.getString("uid")
            val items = operationsOf(question)
            var draft = StepDraft(guided = true)
            assertNull(nextOperation(items, draft, live = false, guided = false))
            for (index in question.getString("prompt").lines().indices) {
                val turn = index + 1
                draft = draft.copy(turn = index)
                for (step in items.filter { it.turn == turn }) {
                    if (step.kind == "after") draft = draft.copy(finishing = true)
                    if (step.kind == "live") {
                        assertNull(uid, nextOperation(items, draft, live = false, guided = true))
                        draft = draft.played(JSONObject().put("turn", turn).toString())
                    }
                    assertEquals(uid, step, nextOperation(items, draft, step.kind == "live", guided = true))

                    // 断点恢复后没有播放请求，现场节点也要提示重试或人工操作，不能无声跳过。
                    val saved = draft.copy(pausedAtNode = true).toJson()
                    val restored = StepDraft.fromJson(JSONObject(saved.toString()))
                    assertEquals(uid, step, nextOperation(items, restored, live = false, guided = restored.guided))
                    draft = restored.confirm(step)
                    assertTrue(uid, step.marker() in draft.confirmed)
                    assertFalse(uid, draft.pausedAtNode)
                }
                assertNull(uid, nextOperation(items, draft, live = true, guided = true))
            }
            assertEquals(uid, items.size, draft.confirmed.size)
            assertNull(uid, nextOperation(items, StepDraft(pending = true), live = true, guided = true))
            assertNull(uid, nextOperation(items, StepDraft(answered = true), live = true, guided = true))
            assertNull(uid, nextOperation(items, StepDraft(form = true), live = true, guided = true))
        }
    }

    /** 用法：JUnit 无参执行。两次插话分别写入被打断的回合，新回合仅作为普通播放保留一份。无返回值。 */
    @Test
    fun consecutiveInterruptionsAttachToPreviousTurns() {
        val question = item("zh-I05")
        val items = operationsOf(question)
        var draft = StepDraft()
        val prompts = question.getString("prompt").lines()
        for ((i, line) in prompts.withIndex()) {
            draft = draft.copy(turn = i).played(JSONObject().put("turn", i + 1).put("text", line).toString())
            val step = nextOperation(items, draft, live = true, guided = true)
            if (step != null) draft = draft.confirm(step)
        }
        val record = JSONObject()
        draft.attach(record, null, 1)
        val rounds = record.getJSONArray("rounds").objects()
        assertEquals(prompts, rounds.map { it.getString("text") })
        assertEquals(listOf(true, true, false), rounds.map { it.optBoolean("manualInterrupt") })
        assertEquals(3, record.getJSONObject("playback").getInt("turn"))
        assertTrue(draft.confirmed.containsAll(listOf("live@1", "live@2")))
    }

    /** 用法：JUnit 无参执行。模拟换会话前退出，恢复后不得自动开麦，修改人工操作后不可套用旧确认。无返回值。 */
    @Test
    fun actualCheckpointWaitsAtSessionBoundaryAndRejectsChangedSteps() {
        val uid = "zh-M01"
        val ids = listOf(uid)
        val steps = operationsOf(item(uid))
        val plan = TestPlan(AdvanceMode.LIST, isQueue = true, task = TaskSettings(checkOperations = true))
        plan.start(uid)
        plan.signature = questionSignature(catalog.initial, ids, plan.timing, plan.task)
        val draft = StepDraft().confirm(steps.first()).copy(turn = 1, pausedAtNode = true)
        plan.drafts[uid] = draft
        val head = Checkpoint.fromJson(JSONObject(plan.checkpoint(ids, uid, ids).toJson().toString()))
        val restored = TestPlan.restore(head, mapOf(uid to StepDraft.fromJson(draft.toJson())))
        assertTrue(head.valid(catalog.initial))
        assertNull(restored.requested)
        assertEquals(AdvanceMode.MANUAL, restored.mode)
        assertEquals(steps.last(), nextOperation(steps, restored.drafts.getValue(uid), live = false, guided = true))
        val edited = item(uid).put("operations", JSONArray())
        assertFalse(head.valid(catalog.initial.withQuestions(listOf(edited))))
    }

    /** 用法：JUnit 无参执行。保存题目前后，说明不会进入语音文本，题后操作随末轮移动。无返回值。 */
    @Test
    fun editorSupportsAllTriggersAndExplicitRemoval() {
        val steps = listOf(
            Operation("after", 2, "恢复设置"), Operation("turn", 3, "新开会话"),
            Operation("before", 1, "准备"), Operation("live", 1, "听到关键词后插话", true),
        )
        val fields = mapOf(
            "region" to "CN", "id" to "LAB", "cat" to "I", "title" to "插话题",
            "expected" to "正确处理新要求", "prompt" to "一\n二\n三",
            "operations" to JSONArray(steps.map { it.toJson() }).toString(),
        )
        val added = createEditedQuestion(null, emptyList(), catalog.categories, fields, false)
        assertEquals("一\n二\n三", added.getString("prompt"))
        val planned = operationsOf(added)
        assertEquals(listOf("before", "live", "turn", "after"), planned.map { it.kind })
        assertEquals(3, planned.last().turn)
        val edited = createEditedQuestion(added, listOf(added), catalog.categories,
            fields + ("operations" to "[]"), false)
        assertEquals(0, edited.getJSONArray("operations").length())
        assertEquals(4, operationsOf(added).size)
        assertThrows(IllegalArgumentException::class.java) {
            createEditedQuestion(added, listOf(added), catalog.categories, fields + ("prompt" to "一"), false)
        }
    }

    /** 用法：JUnit 无参执行。拒绝冲突、空说明、错位、无效标志和缺失目标轮等数据。无返回值。 */
    @Test
    fun malformedOrAmbiguousStepsCannotRun() {
        val interrupt = Operation("live", 1, "打断", true)
        assertFalse(validOperations(listOf(interrupt, Operation("turn", 2, "切换会话")), 2))
        assertFalse(validOperations(listOf(interrupt, interrupt), 2))
        assertFalse(validOperations(listOf(interrupt), 1))
        assertFalse(validOperations(listOf(interrupt.copy(text = "  ")), 2))
        assertFalse(validOperations(listOf(interrupt.copy(kind = "turn")), 2))
        assertFalse(validOperations(listOf(Operation("after", 1, "恢复")), 2))
        assertFalse(validOperations(listOf(Operation("later", 1, "测试")), 2))
        for ((key, bad) in listOf("turn" to "1", "interrupt" to 1, "text" to false)) {
            val question = item("zh-I01").put("operations", JSONArray().put(interrupt.toJson().put(key, bad)))
            assertThrows(IllegalArgumentException::class.java) {
                catalog.preview(catalog.initial.withQuestions(listOf(question)).root.toString())
            }
        }
    }

    /** 用法：JUnit 无参执行。验证旧版文件补入节点，同时保留用户的修改、主动清空、删除、旧快照与任务信息。无返回值。 */
    @Test
    fun importLegacyQuestionsWithoutRewritingEvidence() {
        val raw = item("zh-M01").apply { remove("operations") }
        val edited = item("zh-M03").apply { remove("operations"); put("title", "自定义标题") }
        val cleared = item("en-M10").put("operations", JSONArray())
        val task = JSONObject().put("id", "test-task").put("complete", true)
        val old = catalog.initial.withQuestions(listOf(raw, edited, cleared))
            .append(createTestRecord(raw, JSONObject(), 1).put("task", task))
        val restored = catalog.preview(old.root.toString())
        assertEquals(old.byId.keys, restored.byId.keys)
        assertEquals(operationsOf(item("zh-M01")), operationsOf(restored.byId.getValue("zh-M01")))
        assertFalse(restored.byId.getValue("zh-M03").has("operations"))
        assertTrue(operationsOf(restored.byId.getValue("en-M10")).isEmpty())
        assertFalse(restored.records.single().getJSONObject("q").has("operations"))
        assertEquals("test-task", restored.records.single().getJSONObject("task").getString("id"))
        assertFalse(raw.has("operations"))
    }

    /** 用法：JUnit 无参执行。模拟从尚未支持人工节点的旧版覆盖安装，保护已改题和删除操作。无返回值。 */
    @Test
    fun onlyUnmodifiedQuestionsReceiveStepsOnUpgrade() {
        val oldSeed = JSONObject(seed.toString())
        oldSeed.getJSONObject("data").getJSONArray("q").objects().forEach { it.remove("operations") }
        val old = Catalog(oldSeed)
        val current = old.initial.withQuestions(old.initial.questions
            .filter { it.getString("uid") != "zh-M01" }
            .map { if (it.getString("uid") == "zh-I02") JSONObject(it.toString()).put("title", "自定义题") else it })
        val update = requireNotNull(catalog.upgrade(current, old.baseline()))
        assertFalse(update.bank.byId.containsKey("zh-M01"))
        assertFalse(update.bank.byId.getValue("zh-I02").has("operations"))
        assertTrue(operationsOf(update.bank.byId.getValue("en-I01")).single().interrupt)
        assertNull(catalog.upgrade(update.bank, update.baseline))
    }
}
