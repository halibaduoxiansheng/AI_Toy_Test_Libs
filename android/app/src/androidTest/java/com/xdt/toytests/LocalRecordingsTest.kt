package com.xdt.toytests

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.mutableStateOf
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File

/** 使用独立的 Room 内存库与每例专用的临时目录，不打开实际题库、麦克风或用户录音目录。 */
@RunWith(AndroidJUnit4::class)
class LocalRecordingsTest {
    private val target = ApplicationProvider.getApplicationContext<Application>()
    @get:Rule val sandbox = TemporaryFolder(target.cacheDir)
    private lateinit var app: Application
    private lateinit var db: ToyDatabase
    private lateinit var store: ToyStore
    private lateinit var audio: LocalRecordings
    private lateinit var bank: QuestionBank
    private lateinit var question: JSONObject

    private val uid = "recording-test"
    private val prompt = "你还记得我吗？"
    private val key = recordingKey("zh", 0, prompt)

    /** 用法：JUnit 每例前无参调用，无返回值。保留 APK 资源访问，重定向录音专用目录和数据库。 */
    @Before
    fun setUp() {
        val root = sandbox.newFolder("test-private")
        app = object : Application() {
            init {
                attachBaseContext(target)
            }

            /** 用法：系统查询应用上下文，无参数。返回测试应用，使存储层始终使用隔离的录音目录。 */
            override fun getApplicationContext(): Context = this

            /** 用法：存储层查询私有根目录，无参数。返回当前用例的临时目录。 */
            override fun getNoBackupFilesDir(): File = root
        }
        db = Room.inMemoryDatabaseBuilder(target, ToyDatabase::class.java).build()
        store = ToyStore(app, db)
        audio = LocalRecordings(app)
        val initial = store.open()
        // 同一句话在两轮重复，专门验证按原文匹配时不会忽略轮次。分类随当前 APK 的题库变化。
        question = JSONObject(initial.questions.first().toString()).apply {
            put("uid", uid)
            put("lang", "zh")
            put("region", "CN")
            put("prompt", "$prompt\n$prompt")
            remove("cn")
        }
        bank = initial.withQuestions(listOf(question))
    }

    /** 用法：JUnit 每例结束后无参调用。无返回值，丢弃进程内测试索引，文件由临时目录规则统一回收。 */
    @After
    fun tearDown() {
        if (::audio.isInitialized) audio.load(JSONObject())
        if (::db.isInitialized) db.close()
    }

    /** 用法：传入便于辨认的内容 marker。返回测试自行创建的非空私有文件，存储测试不执行音频解码。 */
    private fun clip(marker: String): File = audio.draft().apply { writeText(marker) }

    /** 用法：传入待提交题库 next 及本题映射 names。无返回值，与题目编辑页共用同一更新和事务路径。 */
    private fun save(next: QuestionBank, names: Map<String, String>) {
        audio.update(uid, names) { index -> store.write(next, recordings = index) }
    }

    /** 用法：无参调用。先清空进程内映射，返回新建仓库从原内存数据库重新加载的整库，排除误读缓存。 */
    private fun reopen(): QuestionBank {
        audio.load(JSONObject())
        assertTrue(audio.entries(uid).isEmpty())
        store = ToyStore(app, db)
        return store.open()
    }

    /** 用法：传入无参的保存或删除操作 write。无返回值，强制私有录音索引写入失败并验证失败原因，随后允许重试。 */
    private fun rejectIndexWrite(write: () -> Unit) {
        val sql = db.openHelper.writableDatabase
        sql.execSQL(
            "CREATE TRIGGER reject_index BEFORE INSERT ON parts WHEN NEW.slot='local_recordings' " +
                "BEGIN SELECT RAISE(ABORT, 'Recording index rejected'); END",
        )
        val failure = try {
            runCatching(write).exceptionOrNull()
        } finally {
            sql.execSQL("DROP TRIGGER reject_index")
        }
        assertTrue(generateSequence(failure) { it.cause }.any { it.message.orEmpty().contains("Recording index rejected") })
    }

    /** 用法：由测试运行器无参执行。无返回值，验证题库先写、索引后写失败时两者同时回滚且旧文件仍可读。 */
    @Test
    fun failedIndexWriteRollsBackQuestionAndKeepsOldClip() {
        val old = clip("original")
        val prior = mapOf(key to old.name)
        save(bank, prior)
        val title = question.getString("title")
        assertEquals(title, reopen().questions.single().getString("title"))
        assertEquals(prior, audio.entries(uid))

        val replacement = clip("replacement")
        val edited = JSONObject(question.toString()).put("title", "$title *")
        val next = bank.withQuestions(listOf(edited))
        val revised = mapOf(key to replacement.name)
        rejectIndexWrite { save(next, revised) }
        assertEquals(prior, audio.entries(uid))
        assertEquals("original", old.readText())
        assertEquals(title, reopen().questions.single().getString("title"))
        assertEquals(prior, audio.entries(uid))

        // 失败后允许直接用原草稿重试。只有这次提交成功，旧文件才可以回收。
        save(next, revised)
        assertFalse(old.exists())
        assertEquals("$title *", reopen().questions.single().getString("title"))
        assertEquals(revised, audio.entries(uid))
        assertEquals("replacement", replacement.readText())
    }

    /** 用法：由测试运行器无参执行。无返回值，验证改写原话后保存失败可恢复全部重录，成功重试只清理失效草稿。 */
    @Test
    fun failedEditorSaveKeepsBothValidAndUnmatchedDraftsUntilRetry() {
        val old = clip("saved")
        val prior = mapOf(key to old.name)
        save(bank, prior)
        val first = clip("draft-first")
        val second = clip("draft-second")
        val later = recordingKey("zh", 1, prompt)
        val edited = JSONObject(question.toString()).put("prompt", "另一句原话\n$prompt")
        val next = bank.withQuestions(listOf(edited))
        val scope = CoroutineScope(Dispatchers.Main)
        try {
            val drafts = RecordingDrafts(app, scope, audio, prior, mutableStateOf(prior))
            drafts.replace(key, first.name)
            drafts.replace(later, second.name)
            val retained = drafts.submit(edited)
            assertEquals(mapOf(later to second.name), retained)
            val cleanup = drafts.cleanupAfterCommit(retained)
            rejectIndexWrite {
                save(next, retained)
                cleanup()
            }
            assertEquals(prior, audio.entries(uid))
            assertEquals("saved", old.readText())
            assertEquals("draft-first", first.readText())
            assertEquals("draft-second", second.readText())
            assertEquals(mapOf(key to first.name, later to second.name), drafts.submit(question))

            val retry = drafts.submit(edited)
            val afterRetry = drafts.cleanupAfterCommit(retry)
            save(next, retry)
            assertTrue(first.exists())
            afterRetry()
            assertFalse(first.exists())
            assertFalse(old.exists())
            reopen()
            assertEquals(retained, audio.entries(uid))
            assertEquals("draft-second", second.readText())
        } finally {
            scope.cancel()
        }
    }

    /** 用法：由测试运行器无参执行。无返回值，验证删题失败保留重录，重试成功后分别清理原文件及未提交的重录。 */
    @Test
    fun failedEditorDeleteKeepsRetakeUntilRetry() {
        val old = clip("saved")
        val prior = mapOf(key to old.name)
        save(bank, prior)
        val retake = clip("retake")
        val removed = bank.withQuestions(emptyList())
        val scope = CoroutineScope(Dispatchers.Main)
        try {
            val drafts = RecordingDrafts(app, scope, audio, prior, mutableStateOf(prior))
            drafts.replace(key, retake.name)
            val cleanup = drafts.cleanupAfterCommit(emptyMap())
            rejectIndexWrite {
                save(removed, emptyMap())
                cleanup()
            }
            assertEquals(uid, reopen().questions.single().getString("uid"))
            assertEquals(prior, audio.entries(uid))
            assertEquals("saved", old.readText())
            assertEquals(mapOf(key to retake.name), drafts.submit(question))
            assertEquals("retake", retake.readText())

            val afterRetry = drafts.cleanupAfterCommit(emptyMap())
            save(removed, emptyMap())
            assertFalse(old.exists())
            assertTrue(retake.exists())
            afterRetry()
            assertFalse(retake.exists())
            assertTrue(reopen().questions.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    /** 用法：传入记录或备份正文 text 与私有录音 file，无返回值。检查相对文件名、路径、私有键及索引。 */
    private fun assertPrivate(text: String, file: File) {
        for (marker in listOf(file.name, file.absolutePath, "question-audio", "local_recordings", key)) {
            assertFalse("Private recording reference leaked into JSON", text.contains(marker))
        }
    }

    /** 用法：由测试运行器无参执行。无返回值，验证记录和两份导出只含播放信息，删除题目不会删除历史。 */
    @Test
    fun recordAndExportsKeepPlaybackDetailsWithoutPrivateMapping() {
        val file = clip("local")
        save(bank, mapOf(key to file.name))
        val loaded = reopen()
        val snapshot = JSONObject().put("source", "recording").put("speaker", "own")
            .put("locale", "zh-CN").put("turn", 1).put("text", prompt)
            .put("scene", "quiet").put("speed", 1.0).put("speech", .85)
        val record = createTestRecord(loaded.questions.single(), JSONObject(), 1).put("playback", snapshot)
        val recorded = loaded.append(record)
        store.write(recorded)
        assertPrivate(reopen().records.single().toString(), file)
        assertEquals(file.name, audio.entries(uid)[key])

        // 导入前备份和当前库都含该历史记录，录音索引只能出现在单独的数据库槽内。
        store.write(recorded, importing = true)
        val output = sandbox.newFile("export.json")
        val uri = Uri.fromFile(output)
        for (previous in listOf(false, true)) {
            store.export(uri, previous)
            assertPrivate(output.readText(), file)
            val exported = store.preview(uri)
            val playback = exported.records.single().getJSONObject("playback")
            assertEquals("recording", playback.getString("source"))
            assertEquals("own", playback.getString("speaker"))
            assertEquals(prompt, playback.getString("text"))
        }
        assertEquals(file.name, audio.entries(uid)[key])
        save(recorded.withQuestions(emptyList()), emptyMap())
        assertFalse(file.exists())
        val removed = reopen()
        assertTrue(removed.questions.isEmpty())
        assertTrue(audio.entries(uid).isEmpty())
        assertEquals(uid, removed.records.single().getJSONObject("q").getString("uid"))
    }

    /** 用法：由测试运行器无参执行。无返回值，验证编辑器排除被改写轮次，且只删除失效的录音文件。 */
    @Test
    fun changedTextDoesNotReuseAudioFromAnotherLanguageOrTurn() {
        val first = clip("first")
        val second = clip("second")
        val later = recordingKey("zh", 1, prompt)
        val names = mapOf(key to first.name, later to second.name)
        save(bank, names)
        reopen()
        val original = audio.entries(uid)
        assertEquals(first.name, original[recordingKey("zh", 0, " $prompt ")])
        assertEquals(second.name, original[later])
        assertNull(original[recordingKey("en", 0, prompt)])
        assertNull(original[recordingKey("zh", 0, "另一句原话")])
        assertTrue(audio.entries("another-question").isEmpty())

        val edited = JSONObject(question.toString()).put("prompt", "另一句原话\n$prompt")
        val scope = CoroutineScope(Dispatchers.Main)
        val retained = try {
            val drafts = RecordingDrafts(app, scope, audio, original, mutableStateOf(original))
            drafts.submit(edited)
        } finally {
            scope.cancel()
        }
        assertEquals(mapOf(later to second.name), retained)
        assertTrue(first.exists())
        save(bank.withQuestions(listOf(edited)), retained)
        assertFalse(first.exists())
        assertEquals(edited.getString("prompt"), reopen().questions.single().getString("prompt"))
        assertEquals(retained, audio.entries(uid))
        assertEquals("second", second.readText())
        // 文件被外部清理时，启动加载必须忽略悬空引用，以便界面回退普通朗读。
        assertTrue(second.delete())
        reopen()
        assertTrue(audio.entries(uid).isEmpty())
    }
}
