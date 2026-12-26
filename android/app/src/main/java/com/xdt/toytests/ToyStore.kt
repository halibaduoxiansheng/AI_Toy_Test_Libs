package com.xdt.toytests

import android.app.Application
import android.net.Uri
import androidx.room.Room
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

private const val ACTIVE = "active"
private const val ORIGINAL = "original"
private const val BEFORE_IMPORT = "before_import"
private const val RECORDINGS = "local_recordings"
private const val BLOCK = 128 * 1024

/** 用法：在工作线程读取用户选择的 input 流。返回严格解码的 UTF-8 文本，拒绝乱码和过大的非题库文件。 */
internal fun readBackup(input: InputStream): String {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        // 解析期间需要同时保留当前库、预览库和临时字符串，限制外部文件避免误选视频等导致进程退出。
        if (out.size() + count > 16 * 1024 * 1024) throw FileTooLarge()
        out.write(buffer, 0, count)
    }
    return Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(out.toByteArray())).toString()
}

internal class FileTooLarge : IOException()

/** 参数 app 为应用上下文，database 可在测试中传入隔离的内存库。仅在 IO 线程操作。 */
internal class ToyStore(
    private val app: Application,
    private val database: ToyDatabase = Room.databaseBuilder(app, ToyDatabase::class.java, "toy-tests.db").build(),
) {
    private val parts = database.parts()
    val catalog = app.assets.open("bank.json").bufferedReader().use { Catalog(JSONObject(it.readText())) }
    val hasBackup get() = parts.exists(BEFORE_IMPORT)

    /** 用法：启动应用时调用，无参数。首次初始化，之后按原题内容升级，返回已提交的当前库。 */
    fun open(): QuestionBank {
        LocalRecordings(app).load(if (parts.exists(RECORDINGS)) JSONObject(read(RECORDINGS)) else JSONObject())
        if (!parts.exists(ACTIVE)) {
            write(catalog.initial, catalog.baseline())
            return catalog.initial
        }
        val existing = catalog.validate(QuestionBank(JSONObject(read(ACTIVE))))
        val upgraded = catalog.upgrade(existing, JSONObject(read(ORIGINAL))) ?: return existing
        write(upgraded.bank, upgraded.baseline)
        return upgraded.bank
    }

    /** 用法：按顺序拼接 slot 内的分块。返回整份文本，在拼接后解码以免切断多字节字符。 */
    private fun read(slot: String): String {
        val out = ByteArrayOutputStream()
        parts.read(slot).forEachIndexed { index, part ->
            check(index == part.position)
            out.write(part.body)
        }
        check(out.size() > 0)
        return out.toString("UTF-8")
    }

    /** 用法：事务内用 text 替换 slot。无返回值；写入中断由外层统一回滚。 */
    private fun replace(slot: String, text: String) {
        val bytes = text.toByteArray()
        parts.clear(slot)
        for (start in bytes.indices step BLOCK) {
            parts.add(ToyDatabase.Part(slot, start / BLOCK, bytes.copyOfRange(start, minOf(start + BLOCK, bytes.size))))
        }
    }

    /**
     * 用法：传入新库 bank。仅安装与升级指定 baseline，仅确认导入时传入 importing。
     * recordings 仅在本机编辑题目时传入私有录音索引，绝不写入导出的题库。
     * 无返回值。导入前备份、当前库和升级基线一起提交，任一步失败均不改变旧库。
     */
    fun write(bank: QuestionBank, baseline: JSONObject? = null, importing: Boolean = false, recordings: JSONObject? = null) {
        val raw = catalog.validate(bank).root.toString()
        val original = if (importing) catalog.baseline() else baseline
        database.runInTransaction(Runnable {
            if (importing) {
                check(parts.exists(ACTIVE))
                parts.clear(BEFORE_IMPORT)
                parts.copy(ACTIVE, BEFORE_IMPORT)
            }
            replace(ACTIVE, raw)
            if (recordings != null) replace(RECORDINGS, recordings.toString())
            if (original != null) replace(ORIGINAL, original.toString())
        })
    }

    /** 用法：uri 为系统选择的文件。返回通过验证的候选库，取消预览无需还原数据库。 */
    fun preview(uri: Uri): QuestionBank {
        val stream = app.contentResolver.openInputStream(uri) ?: throw IOException()
        return catalog.preview(stream.use(::readBackup))
    }

    /** 用法：传入系统创建的目标 uri 和是否导出上次导入前副本 previous。无返回值，不会改动当前数据。 */
    fun export(uri: Uri, previous: Boolean) {
        val text = read(if (previous) BEFORE_IMPORT else ACTIVE)
        val output = app.contentResolver.openOutputStream(uri, "wt") ?: throw IOException()
        output.bufferedWriter(Charsets.UTF_8).use { it.write(text) }
    }

    /** 用法：界面模型释放时关闭数据库。无参数，无返回值。 */
    fun close() = database.close()
}
