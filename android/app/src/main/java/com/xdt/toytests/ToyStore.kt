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
     * progress 是人工判定后的断点变更，与正式记录在同一事务提交。
     * 无返回值。导入前备份、当前库和升级基线一起提交，任一步失败均不改变旧库。
     */
    fun write(bank: QuestionBank, baseline: JSONObject? = null, importing: Boolean = false, recordings: JSONObject? = null,
              progress: ProgressChange? = null) {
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
            if (progress != null) changeProgress(progress)
        })
    }

    /** 用法：启动时调用，无参数。返回本机保存的方案，排除题库和录音索引。 */
    fun suites(): List<TestSuite> = parts.localSlots("suite:").map { TestSuite.fromJson(JSONObject(read(it))) }

    /** 用法：保存指定 id 的方案 suite，确认删除时传空。无返回值，不改动已运行的独立任务。 */
    fun saveSuite(id: String, suite: TestSuite?) {
        database.runInTransaction(Runnable {
            if (suite == null) parts.clear("suite:$id") else replace("suite:$id", suite.toJson().toString())
        })
    }

    /** 用法：启动时调用，无参数。仅加载各次任务的断点头，返回按最近修改排序的列表。 */
    fun sessions(): List<Checkpoint> = parts.localSlots("run:").map { Checkpoint.fromJson(JSONObject(read(it))) }
        .sortedByDescending { it.updated }

    /** 用法：传入已确认恢复的任务 id，返回该次任务每个位置的草稿，其他任务不读入内存。 */
    fun steps(id: String): Map<String, StepDraft> {
        val prefix = "step:$id:"
        return parts.localSlots(prefix).associate { it.removePrefix(prefix) to StepDraft.fromJson(JSONObject(read(it))) }
    }

    /** 用法：在事务中应用单个位置的变更 change。无返回值，结束或主动放弃任务才清理其余草稿。 */
    private fun changeProgress(change: ProgressChange) {
        val head = "run:${change.id}"
        val prefix = "step:${change.id}:"
        if (change.header == null) {
            parts.clear(head)
            parts.localSlots(prefix).forEach(parts::clear)
        } else {
            replace(head, change.header.toJson().toString())
            val slot = prefix + change.slot
            if (change.draft == null) parts.clear(slot) else replace(slot, change.draft.toJson().toString())
        }
    }

    /** 用法：传入未正式判定时的进度 change。无返回值，草稿与位置一起更新，不重复写入题库。 */
    fun saveProgress(change: ProgressChange) {
        database.runInTransaction(Runnable { changeProgress(change) })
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
