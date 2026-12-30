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
    var completedReport by mutableStateOf<String?>(null)
    var replaySelection by mutableStateOf<List<JSONObject>?>(null)

    private val writer = Dispatchers.IO.limitedParallelism(1)
    var suites by mutableStateOf<List<TestSuite>>(emptyList())
        private set
    var sessions by mutableStateOf<List<Checkpoint>>(emptyList())
        private set

    // 只在本机保存方案和实测进度，防止把整份 JSON 存入系统页面状态。
    var order by mutableStateOf<List<String>>(emptyList())
        private set
    var plan by mutableStateOf(TestPlan())
        private set
    var active by mutableStateOf<String?>(null)
        private set
    var editing by mutableStateOf(false)
        private set
    var editorSession by mutableIntStateOf(0)
        private set
    var editorRegion by mutableStateOf("CN")
        private set
    var editorGroups by mutableStateOf<Set<String>>(emptySet())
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
                val result = withContext(writer) { work() }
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
            Triple(store.open(), store.suites(), store.sessions() to store.hasBackup)
        }) { (data, plans, runs) ->
            categories = store.catalog.categories
            suites = plans
            sessions = runs.first
            hasBackup = runs.second
            bank = data
        }
    }

    /** 用法：传入新方案 suite，按唯一编号保存或更新。无返回值，失败时保留旧列表。 */
    fun saveSuite(suite: TestSuite) {
        execute("方案未能保存", { store.saveSuite(suite.id, suite) }) {
            suites = listOf(suite) + suites.filterNot { it.id == suite.id }
            notice = "方案已保存"
        }
    }

    /** 用法：用户确认后传入方案 id。无返回值，保留该方案已启动的测试和正式记录。 */
    fun deleteSuite(id: String) {
        execute("方案未能删除", { store.saveSuite(id, null) }) {
            suites = suites.filterNot { it.id == id }
        }
    }

    /** 用法：传入已完成存储变更 change，更新首页列表。无返回值，不把单题草稿加载到首页。 */
    private fun published(change: ProgressChange) {
        sessions = listOfNotNull(change.header) + sessions.filterNot { it.id == change.id }
    }

    /** 用法：确认放弃后传入指定任务 id。无返回值，不清除任何已判定的记录。 */
    fun discard(id: String) {
        val change = ProgressChange(id, null)
        execute("进度未能删除", { store.saveProgress(change) }) {
            published(change)
            if (id == plan.id) leave()
        }
    }

    /** 用法：从筛选结果 ids 打开 uid。无返回值，普通浏览不生成断点，播放或填写后才开始保存。 */
    fun open(ids: List<String>, uid: String) {
        plan = TestPlan(task = TaskSettings(checkOperations = true)).also { it.environment = bank?.environment ?: JSONObject() }
        order = ids
        active = uid
    }

    /** 用法：传入清单 ids、推进 mode、静音 quietMs、计时 timing、确认环境 environment、后测题号 deferred 与显示名 title。无返回值。 */
    fun openQueue(ids: List<String>, mode: AdvanceMode, quietMs: Int, timing: TimingPolicy,
                  environment: JSONObject, deferred: Set<String>, title: String) {
        val valid = ids.distinct().filter { bank?.byId?.containsKey(it) == true }
        if (valid.isEmpty()) return
        val task = TaskSettings(title, deferred, checkOperations = true)
        order = task.ordered(valid, null)
        active = order.first()
        plan = TestPlan(isQueue = true, task = task).also { it.environment = environment }
        start(mode, quietMs, timing)
    }

    /** 用法：传入核对后的复测项 items、模式 mode、目标环境 environment、后测题号 deferred 和名称 title。无返回值，保留同题不同条件。 */
    fun openReplay(items: List<ReplayItem>, mode: AdvanceMode, environment: JSONObject, deferred: Set<String>, title: String) {
        if (items.isEmpty() || items.any { it.turns.isEmpty() }) return
        val task = TaskSettings(title, deferred, items.map { it.key }, true)
        order = task.ordered(items.map { it.uid }, null)
        active = order.first()
        plan = TestPlan(isQueue = true, task = task, replay = items).also { it.environment = environment }
        start(mode, 2000, TimingPolicy())
    }

    /** 用法：传入已通过检查的方案 suite、首题环境 environment 与后测题号 deferred，生成独立的条件序列。无返回值。 */
    fun openSuite(suite: TestSuite, environment: JSONObject, deferred: Set<String>) {
        val task = TaskSettings(suite.name, deferred, checkOperations = true)
        order = task.ordered(suite.ids, suite)
        active = order.first()
        plan = TestPlan(isQueue = true, suite = suite, task = task).also { it.environment = environment }
        start(suite.mode, suite.quietMs, suite.timing)
    }

    /** 用法：设置本次执行方式 mode、安静时长 quiet 和计时 timing。无返回值，由用户点击开始触发。 */
    fun start(mode: AdvanceMode, quiet: Int, timing: TimingPolicy) {
        val slot = active ?: return
        plan.timing = timing
        plan.signature = ""
        plan.start(slot, mode, quiet)
        val step = plan.drafts[slot] ?: StepDraft()
        plan.drafts[slot] = step.copy(answered = false, guided = mode != AdvanceMode.MANUAL,
            pausedAtNode = false, manualControl = false, finishing = false)
        checkpoint()
    }

    /** 用法：表单、播放器或换轮时传入当前 slot 和草稿 draft。无返回值，忽略旧页面迟到的更新。 */
    fun update(slot: String, draft: StepDraft) {
        if (busy || slot != active || plan.drafts[slot] == draft) return
        plan.drafts[slot] = draft
        checkpoint()
    }

    /** 用法：传入当前槽 slot 和新快照 snapshot。无返回值，只修改最新的播放信息，保留同时填写的文本。 */
    fun played(slot: String, snapshot: String) {
        update(slot, (plan.drafts[slot] ?: StepDraft()).played(snapshot))
    }

    /** 用法：无参调用。写入当前槽及任务头，无返回值。主线程只采集不可变快照，串行写入防止旧草稿覆盖新记录。 */
    fun checkpoint() {
        val slot = active ?: return
        val draft = plan.drafts[slot]
        if (busy || (!plan.started && draft == null && plan.drafts.isEmpty())) return
        val ids = plan.sourceIds(order)
        if (plan.signature.isEmpty()) plan.signature = questionSignature(bank ?: return, ids, plan.timing, plan.task)
        val change = ProgressChange(plan.id, plan.checkpoint(order, slot, ids), slot, draft)
        viewModelScope.launch {
            try {
                withContext(writer) { store.saveProgress(change) }
                published(change)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "进度未保存，请检查存储空间"
            }
        }
    }

    /** 用法：用户选择保留并返回时调用，无参数，无返回值。等待落盘成功才关闭页面。 */
    fun saveAndLeave() {
        val slot = active ?: return
        val ids = plan.sourceIds(order)
        if (plan.signature.isEmpty()) plan.signature = questionSignature(bank ?: return, ids, plan.timing, plan.task)
        val change = ProgressChange(plan.id, plan.checkpoint(order, slot, ids), slot, plan.drafts[slot])
        execute("进度未保存，请检查存储空间", { store.saveProgress(change) }) {
            published(change)
            leave()
        }
    }

    /** 用法：用户确认恢复 head 后调用，无返回值。打开原题和轮次，保留表单与复核列表，等待再次点击才开麦。 */
    fun resume(head: Checkpoint) {
        val current = bank ?: return
        execute("题目或打断话术已变化，请检查题库后再继续", {
            require(head.valid(current))
            val replay = if (head.task.replayKeys.isEmpty()) emptyList() else {
                val lookup = current.records.associateBy { it.getString("key") }
                val rows = head.task.replayKeys.map { lookup.getValue(it) }
                checkReplays(getApplication(), current, rows).also { items ->
                    require(items.map { it.uid } == head.ids && items.all { it.problem.isEmpty() })
                }
            }
            store.steps(head.id) to replay
        }) { (steps, replay) ->
            order = head.order()
            plan = TestPlan.restore(head, steps, replay)
            active = order[head.position]
        }
    }

    /** 用法：在末轮收到有效回话后传入实际播放快照 snapshot。无返回值，绝不在此处写入测试成绩。 */
    fun answered(snapshot: String) {
        val slot = active ?: return
        val next = plan.answered(slot, snapshot, plan.nextAvailable(order, order.indexOf(slot)))
        checkpoint()
        if (next != null) {
            active = next
            checkpoint()
        }
    }

    /** 用法：在集中判定列表传入已播位置 uid，切回原题人工填写。无返回值。 */
    fun review(uid: String) {
        if (uid in plan.pending) {
            plan.showReview = false
            active = uid
            checkpoint()
        }
    }

    /** 用法：传入偏移量 delta，移动到相邻题。无返回值，越界时保持原题。 */
    fun move(delta: Int) {
        order.getOrNull(order.indexOf(active) + delta)?.let {
            active = it
            if (plan.isQueue) checkpoint()
        }
    }

    /** 用法：返回原有列表时调用。无参数，无返回值，已保存断点只在明确放弃或全部判定时清理。 */
    fun leave() {
        editing = false
        order = emptyList()
        plan = TestPlan()
        active = null
    }

    /** 用法：传入现有题目编辑开关 value。无返回值，打开编辑时按永久标识还原题目所属分组。 */
    fun edit(value: Boolean) {
        if (value) {
            val current = bank ?: return
            val uid = active ?: return
            editorGroups = current.memberships(uid)
            editorRegion = current.byId[uid]?.optString("region") ?: "CN"
            editorSession++
        }
        editing = value
    }

    /** 用法：用当前筛选语言地区 region 和默认所属分组 groups 开始写新题。无返回值，下一题使用全新录音和表单状态。 */
    fun newQuestion(region: String, groups: Set<String>) {
        if (active != null) return
        editorRegion = region
        editorGroups = groups
        editorSession++
        editing = true
    }

    /** 用法：确认保存分组 group，成功后执行 done 完成导航或选中。无返回值，失败时保留原题库与编辑状态。 */
    fun saveGroup(group: QuestionGroup, done: () -> Unit = {}) {
        val current = bank ?: return
        execute("题库分组未保存，请检查名称和剩余空间", {
            current.putGroup(group).also { store.write(it) }
        }) {
            bank = it
            done()
        }
    }

    /** 用法：用户确认删除后传入分组 id 和完成回调 done。无返回值，只删除分组，不修改题目和录音索引。 */
    fun deleteGroup(id: String, done: () -> Unit) {
        val current = bank ?: return
        execute("题库分组未能删除，原数据已保留", {
            current.removeGroup(id).also { store.write(it) }
        }) {
            bank = it
            done()
            notice = "已删除题库分组，原题和记录均已保留"
        }
    }

    /** 用法：传入人工填写的 record 以及是否前进 advance。无返回值，正式记录和断点进度一同提交。 */
    fun record(record: JSONObject, advance: Boolean) {
        val current = bank ?: return
        val slot = active ?: return
        val after = plan.forCommit()
        val next = after.graded(record, order, advance || after.isQueue, slot)
        after.environment = record.getJSONObject("env")
        val remaining = if (after.isQueue) order.indices.firstOrNull { it !in after.graded }?.let(order::get)
            else order.firstOrNull { it in after.drafts }
        val destination = next ?: remaining ?: slot
        val ids = after.sourceIds(order)
        if (after.isQueue) record.put("task", after.taskSnapshot(slot, order, remaining == null))
        val header = if (remaining == null) null else after.checkpoint(order, destination, ids)
        val change = ProgressChange(after.id, header, slot)
        execute("保存失败，未写入本次记录。请检查剩余空间后重试。", {
            current.append(record).also { store.write(it, progress = change) }
        }) {
            bank = it
            published(change)
            if (after.isQueue && remaining == null) {
                leave()
                completedReport = after.id
            } else {
                plan = after
                if (remaining == null) after.started = false
                active = if (after.isQueue) destination else next ?: slot
                notice = "已保存第 ${it.records.last().getInt("run")} 次测试"
            }
        }
    }

    /**
     * 用法：传入题目 item，确认删除时传空；recordings 为本机录音索引，again 表示保存后继续添加，groups 为所属题库。
     * 无返回值。题目、分组、录音索引一次提交。成功后才在后台调用 afterCommit 清理失效录音，继续添加时保留已选的地区及题库。
     */
    fun saveQuestion(
        item: JSONObject?, recordings: Map<String, String> = emptyMap(), again: Boolean = false, groups: Set<String> = emptySet(),
        afterCommit: () -> Unit = {},
    ) {
        val current = bank ?: return
        val id = active
        execute("题目保存失败，请检查题目内容和可用空间。", {
            val list = current.questions.toMutableList()
            if (id == null) list.add(requireNotNull(item))
            else if (item == null) list.removeAll { it.getString("uid") == id }
            else list[list.indexOfFirst { it.getString("uid") == id }] = item
            val uid = item?.getString("uid") ?: requireNotNull(id)
            val edited = current.withQuestions(list)
            val updated = if (item == null) edited else edited.withMemberships(uid, groups)
            LocalRecordings(getApplication()).update(uid, recordings) { index ->
                store.write(updated, recordings = index)
            }
            afterCommit()
            updated
        }) {
            bank = it
            when {
                item == null -> {
                    leave()
                    notice = "已删除题目，历史记录已保留"
                }
                again && id == null -> {
                    newQuestion(item.getString("region"), groups)
                    notice = "题目已保存，可以继续添加"
                }
                else -> {
                    editing = false
                    notice = "题目已保存"
                }
            }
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
            completedReport = null
            replaySelection = null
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
