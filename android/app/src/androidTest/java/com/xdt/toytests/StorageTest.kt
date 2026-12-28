package com.xdt.toytests

import android.app.Application
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.gson.JsonParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** 使用独立内存数据库和临时文件，绝不触碰当前用户的实际题库。 */
@RunWith(AndroidJUnit4::class)
class StorageTest {
    /** 用法：由安卓测试运行器无参调用。无返回值。验证预览、双向交换、备份轮换以及写入失败时事务回滚。 */
    @Test
    fun importKeepsOneRecoverableSnapshotAndRollsBackOnWriteFailure() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(app, ToyDatabase::class.java).build()
        val store = ToyStore(app, db)
        val temp = File.createTempFile("bank-test-", ".json", app.cacheDir)
        val uri = Uri.fromFile(temp)
        try {
            val initial = store.open()
            val question = initial.questions.first()
            val group = QuestionGroup(name = "回归", ids = listOf(question.getString("uid")))
            val first = initial.append(createTestRecord(question, JSONObject(), 1)).putGroup(group)
            store.write(first)
            store.export(uri, false)
            val restored = store.preview(uri)
            assertEquals(JsonParser.parseString(first.root.toString()), JsonParser.parseString(restored.root.toString()))
            assertTrue(!store.hasBackup)

            val second = first.withQuestions(first.questions.drop(1))
            temp.writeText(second.root.toString())
            val candidate = store.preview(uri)
            // 预览的文件删掉了首题，空分组仍须保留，确认前本机分组保持原样。
            assertEquals(listOf(group.copy(ids = emptyList())), candidate.groups)
            assertEquals(listOf(group), store.open().groups)
            assertEquals(first.questions.size, store.open().questions.size)
            store.write(candidate, importing = true)
            assertTrue(store.hasBackup)
            assertEquals(candidate.groups, store.open().groups)
            assertEquals(1, store.open().records.size)
            assertEquals(second.questions.size, store.open().questions.size)
            store.export(uri, true)
            assertEquals(JsonParser.parseString(first.root.toString()), JsonParser.parseString(temp.readText()))

            // 临时触发器在复制旧库后阻止写入主库，模拟空间耗尽等导致的写失败。
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER reject_insert BEFORE INSERT ON parts WHEN NEW.slot='active' BEGIN SELECT RAISE(ABORT, 'Write rejected'); END",
            )
            assertTrue(runCatching { store.write(initial, importing = true) }.isFailure)
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_insert")
            assertEquals(second.questions.size, store.open().questions.size)
            store.export(uri, true)
            assertEquals(JsonParser.parseString(first.root.toString()), JsonParser.parseString(temp.readText()))

            store.write(initial, importing = true)
            store.export(uri, true)
            assertEquals(JsonParser.parseString(second.root.toString()), JsonParser.parseString(temp.readText()))
            assertTrue(store.open().records.isEmpty())
        } finally {
            temp.delete()
            store.close()
        }
    }
}
