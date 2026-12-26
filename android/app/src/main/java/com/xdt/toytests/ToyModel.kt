package com.xdt.toytests

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** 参数 app 为应用实例。旋转屏幕时沿用同一份库与待确认的导入预览，避免反复读外部文件。 */
internal class ToyModel(app: Application) : AndroidViewModel(app) {
    private val storage = lazy { ToyStore(app) }
    private val store by storage
    var bank by mutableStateOf<QuestionBank?>(null)
        private set
    var categories by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    var preview by mutableStateOf<QuestionBank?>(null)
        private set
    var hasBackup by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var notice by mutableStateOf<String?>(null)
    var error by mutableStateOf<String?>(null)

    // 仅在内存保留实测题单，防止把整份 JSON 存入系统页面状态。
    var order by mutableStateOf<List<String>>(emptyList())
        private set
    var plan by mutableStateOf(TestPlan())
        private set
    var active by mutableStateOf<String?>(null)
        private set
    var editing by mutableStateOf(false)
        private set
    var generation by mutableIntStateOf(0)
        private set

    init {
        load()
    }

    /**
     * 用法：传入失败文案 message、后台任务 work 及主线程完成动作 done。无返回值。
     * 写入中拒绝重复操作。仅提交成功后更新界面，失败仍显示之前的题目和记录。
     */
    private fun <T> execute(message: String, work: () -> T, done: (T) -> Unit) {
        if (busy) return
        busy = true
        error = null
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { work() }
                done(result)
            } catch (e: CancellationException) {
                throw e
            } catch (_: FileTooLarge) {
                error = "文件超过 16 MB，请选择本题库导出的 JSON 文件。"
            } catch (_: Exception) {
                error = message
            } finally {
                busy = false
            }
        }
    }

    /** 用法：启动或点击重试时调用。无参数，无返回值。异常时禁止使用空库覆盖原记录。 */
    fun load() {
        execute("本机题库未能打开，原数据已保留。请检查剩余空间或安装兼容版本。", {
            Triple(store.open(), store.catalog.categories, store.hasBackup)
        }) { (data, names, backup) ->
            categories = names
            hasBackup = backup
            bank = data
        }
    }

    /** 用法：从筛选结果 ids 中打开 uid。无返回值，实测期间固定顺序。 */
    fun open(ids: List<String>, uid: String) {
        plan = TestPlan()
        order = ids
        active = uid
    }

    /** 用法：由用户确认清单 ids、执行方式 mode 和等待毫秒数 quietMs 后调用。无返回值，忽略已失效题号。 */
    fun openQueue(ids: List<String>, mode: AdvanceMode, quietMs: Int) {
        val valid = ids.distinct().filter { bank?.byId?.containsKey(it) == true }
        val first = valid.firstOrNull() ?: return
        open(valid, first)
        plan = TestPlan(isQueue = true)
        plan.start(first, mode, quietMs)
    }

    /** 用法：在末轮收到有效回话后传入实际播放快照 snapshot。无返回值，绝不在此处写入测试成绩。 */
    fun answered(snapshot: String) {
        val uid = active ?: return
        plan.answered(uid, snapshot, order.getOrNull(order.indexOf(uid) + 1))?.let { active = it }
    }

    /** 用法：在集中判定列表传入已播题号 uid，切回原题人工填写。无返回值。 */
    fun review(uid: String) {
        if (uid in plan.pending) {
            plan.showReview = false
            active = uid
        }
    }

    /** 用法：传入偏移量 delta，向前或向后移动一题。无返回值，越界时保持原题。 */
    fun move(delta: Int) {
        order.getOrNull(order.indexOf(active) + delta)?.let { active = it }
    }

    /** 用法：返回原有列表时调用。无参数，无返回值。 */
    fun leave() {
        editing = false
        order = emptyList()
        plan = TestPlan()
        active = null
    }

    /** 用法：传入 value 切换题目编辑界面。无返回值，未选题时表示新增。 */
    fun edit(value: Boolean) {
        editing = value
    }

    /** 用法：传入表单生成的 record 及是否前进 advance。无返回值，提交失败不前进。 */
    fun record(record: JSONObject, advance: Boolean) {
        val current = bank ?: return
        execute("保存失败，未写入本次记录。请检查剩余空间后重试。", {
            current.append(record).also { store.write(it) }
        }) {
            bank = it
            plan.graded(record, order, advance)?.let { next -> active = next }
            notice = "已保存第 ${it.records.last().getInt("run")} 次测试"
        }
    }

    /** 用法：传入保存的题目 item，确认删除时传 null，recordings 是当前有效的本机录音映射。无返回值。历史记录不参与删除。 */
    fun saveQuestion(item: JSONObject?, recordings: Map<String, String> = emptyMap()) {
        val current = bank ?: return
        val id = active
        execute("题目保存失败，请检查题目内容和可用空间。", {
            val list = current.questions.toMutableList()
            if (id == null) list.add(requireNotNull(item))
            else if (item == null) list.removeAll { it.getString("uid") == id }
            else list[list.indexOfFirst { it.getString("uid") == id }] = item
            val uid = item?.getString("uid") ?: requireNotNull(id)
            val updated = current.withQuestions(list)
            LocalRecordings(getApplication()).update(uid, recordings) { index ->
                store.write(updated, recordings = index)
            }
            updated
        }) {
            bank = it
            editing = false
            if (item == null) leave()
            else if (id == null) open(it.byId.keys.toList(), item.getString("uid"))
            notice = if (item == null) "已删除题目，历史记录已保留" else "题目已保存"
        }
    }

    /** 用法：系统文档选择器返回 uri 后调用。无返回值，仅准备预览。 */
    fun inspect(uri: Uri) {
        execute("无法读取备份，请检查格式、版本及文件权限。当前数据未改变。", {
            store.preview(uri)
        }) { preview = it }
    }

    /** 用法：预览确认时传 accept 为真，取消为假。无返回值，成功后重置旧筛选与详情状态。 */
    fun confirm(accept: Boolean) {
        val data = preview ?: return
        preview = null
        if (!accept) return
        execute("替换失败，当前题库和原有备份均已保留。请检查可用空间。", {
            store.write(data, importing = true)
        }) {
            bank = data
            hasBackup = true
            generation++
            leave()
            notice = "已替换整库，导入前的副本可在文件同步中导出"
        }
    }

    /** 用法：传入目标文件 uri 和是否导出上次副本 previous。无返回值，取消系统选择不触发导出。 */
    fun export(uri: Uri, previous: Boolean) {
        execute("导出失败，请检查文件权限和可用空间。", { store.export(uri, previous) }) {
            notice = if (previous) "已导出上次导入前的备份" else "已导出完整 JSON 备份"
        }
    }

    /** 用法：系统销毁模型时调用。无参数，无返回值。 */
    override fun onCleared() {
        if (storage.isInitialized()) store.close()
    }
}
