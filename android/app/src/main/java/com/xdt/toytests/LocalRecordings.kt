package com.xdt.toytests

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * 用法：传入题库语种 lang、从零开始的轮次 turn 和单轮原话 prompt。
 * 返回本题内的索引键。仅改标题或分类时继续匹配，原话或轮次变化后不能误播旧录音。
 */
internal fun recordingKey(lang: String, turn: Int, prompt: String): String {
    val text = "$lang\n$turn\n${prompt.trim()}"
    return MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
}

/**
 * 录音与导出题库分开存放。context 用于定位应用私有目录，文件名只来自本地录制或导入。
 * 录音索引随题目共用 Room 事务，内存视图只在提交成功后更新。
 */
internal class LocalRecordings(context: Context) {
    private val dir = File(context.applicationContext.noBackupFilesDir, "question-audio")

    companion object {
        @Volatile private var saved: Map<String, Map<String, String>> = emptyMap()
        private val filename = Regex("clip-[0-9a-zA-Z_-]+\\.audio")
    }

    /** 用法：传入永久题号 uid。返回这道题全部已保存的录音键与私有文件名，不包含目录或文件内容。 */
    fun entries(uid: String): Map<String, String> = saved[uid].orEmpty()

    /** 用法：传入内部生成的 name。返回本机私有文件，不接受外部路径、目录分隔符或网页里的任意字段。 */
    fun file(name: String): File {
        require(filename.matches(name))
        return File(dir, name)
    }

    /** 用法：录音或复制导入文件前调用。无参数，返回唯一且可写的空文件，保存成功前不覆盖旧录音。 */
    fun draft(): File {
        check(dir.isDirectory || dir.mkdirs())
        return File.createTempFile("clip-", ".audio", dir)
    }

    /** 用法：启动时传入数据库私有索引 index。无返回值。只加载文件名，缺失文件回退到普通朗读。 */
    fun load(index: JSONObject) {
        saved = index.keys().asSequence().associateWith { uid ->
            val names = index.getJSONObject(uid)
            names.keys().asSequence().associateWith { names.getString(it) }
                .filterValues { filename.matches(it) && file(it).isFile }
        }
    }

    /**
     * 用法：保存题目时传入 uid 和当前仍有效的录音 items。commit 在文件检查完成后一次提交数据库。
     * 无返回值。任何写入失败均保留旧文件和索引，在事务成功前不得清理原文件。
     */
    fun update(uid: String, items: Map<String, String>, commit: (JSONObject) -> Unit) {
        val previous = entries(uid)
        for (name in items.values) check(file(name).length() in 1L..(32L * 1024 * 1024))
        val next = if (items.isEmpty()) saved - uid else saved + (uid to items.toMap())
        val index = JSONObject()
        next.forEach { (id, names) -> index.put(id, JSONObject(names)) }
        commit(index)
        saved = next
        val keep = next.values.flatMap { it.values }.toSet()
        for (name in previous.values) {
            if (name !in keep) file(name).delete()
        }
    }
}
