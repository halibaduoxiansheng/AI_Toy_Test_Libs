package com.xdt.toytests

import android.app.Application
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.JsonParser
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** 方案、草稿和正式记录只写入独立的内存库。临时文件仅用于验证本次测试导出的内容。 */
@RunWith(AndroidJUnit4::class)
class SuiteStorageTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    @get:Rule val files = TemporaryFolder(app.cacheDir)
    private lateinit var db: ToyDatabase
    private lateinit var store: ToyStore
    private lateinit var bank: QuestionBank
    private lateinit var suite: TestSuite

    /** 用法：每例开始前由 JUnit 无参调用，无返回值。从安装包取一道题，在隔离题库中重复测两次。 */
    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(app, ToyDatabase::class.java).build()
        store = ToyStore(app, db)
        val initial = store.open()
        bank = initial.withQuestions(initial.questions.take(1))
        store.write(bank)
        suite = TestSuite(
            id = "private-suite", name = "重复测试", ids = bank.byId.keys.toList(), repeats = 2,
            mode = AdvanceMode.LIST, quietMs = 3000, timing = TimingPolicy(firstLimitMs = 1500),
        )
    }

    /** 用法：JUnit 在每例结束后无参调用。无返回值，释放该例的内存数据库及临时触发器。 */
    @After
    fun tearDown() {
        if (::db.isInitialized) db.close()
    }

    /** 用法：传入独立任务编号 id 与更新时间 time，返回固定当前执行配置和题目内容的断点头。 */
    private fun header(id: String, time: Long): Checkpoint = Checkpoint(
        id = id, updated = time, suite = suite, ids = suite.ids,
        signature = questionSignature(bank, suite.ids, suite.timing), position = 0, turn = 0,
        queue = true, mode = suite.mode, quietMs = suite.quietMs, timing = suite.timing,
        review = false, graded = emptySet(), environment = JSONObject().put("batch", "private-run-batch"),
    )

    /**
     * 用法：传入期望的正式题库 expected，previous 指定是否核对导入前副本。
     * 返回重新读取的导出对象。整库比较能发现意外混入的本机方案、断点、草稿和播放路径等扩展字段。
     */
    private fun exported(expected: QuestionBank, previous: Boolean = false): JSONObject {
        val file = files.newFile()
        val uri = Uri.fromFile(file)
        store.export(uri, previous)
        val raw = file.readText()
        assertEquals(JsonParser.parseString(expected.root.toString()), JsonParser.parseString(raw))
        assertEquals(JsonParser.parseString(raw), JsonParser.parseString(store.preview(uri).root.toString()))
        assertFalse(raw.contains("private-suite"))
        assertFalse(raw.contains("private-run"))
        assertFalse(raw.contains("draft-only"))
        return JSONObject(raw)
    }

    /** 用法：JUnit 无参执行，无返回值。验证同前缀任务隔离、按最近时间排序、删除模板不影响已启动任务。 */
    @Test
    fun editingOrDeletingASuiteDoesNotChangeAnExistingRun() {
        val first = header("private-run-1", 10L)
        val second = header("private-run-10", 20L)
        val slots = suite.slots()
        val earlier = StepDraft(pending = true, answered = true, values = mapOf("notes" to "draft-only-a"))
        val later = StepDraft(form = true, score = 3, values = mapOf("notes" to "draft-only-b"))
        store.saveSuite(suite.id, suite)
        store.saveProgress(ProgressChange(first.id, first, slots[0], earlier))
        store.saveProgress(ProgressChange(first.id, first.copy(position = 1), slots[1], later))
        store.saveProgress(ProgressChange(second.id, second, slots[0], later))
        val revised = suite.copy(name = "改名", speakers = listOf("male"), repeats = 4)
        store.saveSuite(suite.id, revised)

        // 重新建立存储对象后只从同一隔离数据库取数据，排除读取上一次界面内存的可能性。
        store = ToyStore(app, db)
        assertEquals(revised, store.suites().single())
        val sessions = store.sessions()
        assertEquals(listOf(second.id, first.id), sessions.map { it.id })
        assertEquals(suite, sessions.last().suite)
        assertEquals(1, sessions.last().position)
        assertEquals(slots, sessions.last().order())
        assertTrue(sessions.last().valid(store.open()))
        assertEquals(mapOf(slots[0] to earlier, slots[1] to later), store.steps(first.id))
        assertEquals(mapOf(slots[0] to later), store.steps(second.id))

        store.saveSuite(suite.id, null)
        assertTrue(store.suites().isEmpty())
        assertEquals(2, store.sessions().size)
        store.saveProgress(ProgressChange(first.id, null))
        assertTrue(store.steps(first.id).isEmpty())
        assertEquals(second.id, store.sessions().single().id)
        assertEquals(mapOf(slots[0] to later), store.steps(second.id))
        exported(bank)
    }

    /** 用法：JUnit 无参执行，无返回值。模拟跨分块改写失败，验证方案、进度头和原草稿都能回滚。 */
    @Test
    fun partialWritesLeaveThePreviousSuiteAndDraftIntact() {
        val session = header("private-run", 5L)
        val slot = suite.slots().first()
        val original = StepDraft(form = true, values = mapOf("notes" to "draft-only"))
        store.saveSuite(suite.id, suite)
        store.saveProgress(ProgressChange(session.id, session, slot, original))
        val large = suite.copy(ids = List(2500) { "question-${"x".repeat(55)}-$it" })
        val expanded = original.copy(values = mapOf("notes" to "重复文本".repeat(15_000)))
        val sql = db.openHelper.writableDatabase
        // 仅阻断第二块的写入，此时原槽已清空且第一块已插入，必须依靠事务恢复。
        sql.execSQL(
            "CREATE TRIGGER reject_second BEFORE INSERT ON parts " +
                "WHEN NEW.position=1 AND (instr(NEW.slot, 'suite:')=1 OR instr(NEW.slot, 'step:')=1) " +
                "BEGIN SELECT RAISE(ABORT, 'Second block rejected'); END",
        )
        assertTrue(runCatching { store.saveSuite(suite.id, large) }.isFailure)
        val change = ProgressChange(session.id, session.copy(updated = 6L, position = 1), slot, expanded)
        assertTrue(runCatching { store.saveProgress(change) }.isFailure)
        sql.execSQL("DROP TRIGGER reject_second")
        assertEquals(suite, store.suites().single())
        assertEquals(5L, store.sessions().single().updated)
        assertEquals(0, store.sessions().single().position)
        assertEquals(original, store.steps(session.id)[slot])

        store.saveSuite(suite.id, large)
        store.saveProgress(change)
        assertEquals(large, store.suites().single())
        assertEquals(6L, store.sessions().single().updated)
        assertEquals(expanded, store.steps(session.id)[slot])
        exported(bank)
    }

    /**
     * 用法：JUnit 无参执行，无返回值。模拟正式记录已写但删除待判草稿失败，核对数据库的原子性。
     * 重试后仅导出人工保存的记录与实际播放信息，第二次测试仍独立待判，最终完成时清除整个任务。
     */
    @Test
    fun gradingAndCheckpointCommitTogetherAndOnlySavedResultsAreExported() {
        val session = header("private-run", 100L).copy(review = true)
        val slots = session.order()
        val pending = StepDraft(answered = true, pending = true, values = mapOf("notes" to "draft-only"))
        val spoken = pending.played(JSONObject().put("turn", 1).put("locale", "zh-CN")
            .put("source", "asset").put("timing", JSONObject().put("firstMs", 420)).toString())
        store.saveSuite(suite.id, suite)
        store.saveProgress(ProgressChange(session.id, session, slots[0], spoken))
        store.saveProgress(ProgressChange(session.id, session, slots[1], pending))
        assertTrue(exported(bank).getJSONArray("r").length() == 0)

        val record = createTestRecord(bank.questions.first(), JSONObject().put("batch", "saved-batch"), 2)
        spoken.attach(record, suite, 1)
        val graded = bank.append(record)
        val next = session.copy(updated = 110L, position = 1, graded = setOf(0))
        val progress = ProgressChange(session.id, next, slots[0])
        val sql = db.openHelper.writableDatabase
        sql.execSQL(
            "CREATE TRIGGER reject_grade BEFORE DELETE ON parts WHEN instr(OLD.slot, 'step:')=1 " +
                "BEGIN SELECT RAISE(ABORT, 'Keep previous draft'); END",
        )
        assertTrue(runCatching { store.write(graded, progress = progress) }.isFailure)
        sql.execSQL("DROP TRIGGER reject_grade")
        assertTrue(store.open().records.isEmpty())
        assertTrue(store.sessions().single().graded.isEmpty())
        assertEquals(2, store.steps(session.id).size)
        exported(bank)

        store.write(graded, progress = progress)
        assertEquals(setOf(0), store.sessions().single().graded)
        assertEquals(1, store.sessions().single().position)
        assertEquals(mapOf(slots[1] to pending), store.steps(session.id))
        val saved = exported(graded).getJSONArray("r").getJSONObject(0)
        assertEquals("saved-batch", saved.getJSONObject("env").getString("batch"))
        assertEquals("0.42", saved.getString("first"))
        assertEquals(1, saved.getJSONObject("suite").getInt("repeat"))
        assertEquals(1, saved.getJSONArray("rounds").length())
        assertEquals("asset", saved.getJSONObject("playback").getString("source"))
        assertFalse(saved.has("pending"))

        val second = createTestRecord(bank.questions.first(), JSONObject(), 1)
        pending.attach(second, suite, 2)
        val completed = graded.append(second)
        store.write(completed, progress = ProgressChange(session.id, null))
        assertTrue(store.sessions().isEmpty())
        assertTrue(store.steps(session.id).isEmpty())
        val records = exported(completed).getJSONArray("r").objects()
        assertEquals(listOf(1, 2), records.map { it.getInt("run") })
        assertEquals(listOf(1, 2), records.map { it.getJSONObject("suite").getInt("repeat") })
        assertEquals(suite, store.suites().single())
    }

    /** 用法：JUnit 无参执行，无返回值。导入改题的整库，断点需拒绝错位恢复，本机方案与草稿不进入任一 JSON。 */
    @Test
    fun importingTheLibraryKeepsLocalConfigurationSeparateAndInvalidatesChangedQuestions() {
        val session = header("private-run", 25L)
        val draft = StepDraft(form = true, score = 2, values = mapOf("notes" to "draft-only"))
        val slot = session.order().first()
        store.saveSuite(suite.id, suite)
        store.saveProgress(ProgressChange(session.id, session, slot, draft))
        val updated = JSONObject(bank.questions.first().toString()).apply {
            put("prompt", "替换后的原话")
            remove("cn")
        }
        val incoming = bank.withQuestions(listOf(updated))
        store.write(incoming, importing = true)
        assertTrue(store.hasBackup)
        assertEquals(suite, store.suites().single())
        assertEquals(draft, store.steps(session.id)[slot])
        assertFalse(store.sessions().single().valid(store.open()))
        exported(incoming)
        exported(bank, previous = true)

        store.write(bank, importing = true)
        assertTrue(store.sessions().single().valid(store.open()))
        assertEquals(suite, store.suites().single())
        assertEquals(draft, store.steps(session.id)[slot])
        exported(incoming, previous = true)
    }
}
