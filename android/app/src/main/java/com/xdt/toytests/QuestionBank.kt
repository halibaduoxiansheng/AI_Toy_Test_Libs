package com.xdt.toytests

import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.StringReader

/** 用法：将题目或记录数组按保存顺序展开。无额外参数，返回原对象组成的新列表。 */
internal fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

/** 用法：根据网页 lang 与 id 检测题号冲突。参数 q 为一题，返回带语种前缀的内部题号。 */
private fun codeOf(q: JSONObject) = q.getString("lang") + "-" + q.getString("id")

/** library 4 新增的能力类别代码：噪声与多人对话、澄清与追问、人设与一致性。升级旧库时整类补入。 */
private val NEW_CATEGORIES = setOf("N", "Q", "H")

/** 用法：传入题目 q 和占用集合 used。返回已登记的题目，冲突时仅为内置题复制并顺延编号。 */
private fun reserveCode(q: JSONObject, used: MutableSet<String>): JSONObject {
    if (used.add(codeOf(q))) return q
    val copy = JSONObject(q.toString())
    var n = 11
    do {
        copy.put("id", q.getString("cat") + n++)
    } while (!used.add(codeOf(copy)))
    return copy
}

/** 用法：浅复制整库的顶层字段后再换数组。无额外参数，返回新对象，保留网页扩展字段。 */
private fun JSONObject.copyFields() = JSONObject().also { out ->
    for (key in keys()) out.put(key, get(key))
}

/** 参数 root 是通过验证的网页完整数据集。发布给界面后只读，确保写入失败时不会污染当前库。 */
internal class QuestionBank(val root: JSONObject) {
    val questions = root.getJSONArray("q").objects()
    val records = root.getJSONArray("r").objects()
    val environment = root.getJSONObject("env")
    val byId = questions.associateBy { it.getString("uid") }

    val groups = readQuestionGroups(root, byId.keys)

    /** 用法：传入最新完整分组列表 items。返回包含分组信息的副本，保留题目、记录和网页扩展字段。 */
    fun withGroups(items: List<QuestionGroup>): QuestionBank =
        QuestionBank(root.copyFields().put("groups", JSONArray(items.map { it.toJson() })))

    /** 用法：将增删改后的完整题目列表 items 写入副本。返回新库，删除题目或升级移除内置题时同步移除关联。 */
    fun withQuestions(items: List<JSONObject>): QuestionBank {
        val data = root.copyFields().put("q", JSONArray(items))
        if (groups.isNotEmpty()) {
            val valid = items.mapTo(hashSetOf()) { it.getString("uid") }
            data.put("groups", JSONArray(groups.map { group -> group.copy(ids = group.ids.filter { it in valid }).toJson() }))
        }
        return QuestionBank(data)
    }

    /** 用法：传入表单新建的 record。按永久标识分配复测次数，返回追加快照并更新最近环境的新库。 */
    fun append(record: JSONObject): QuestionBank {
        val id = record.getJSONObject("q").getString("uid")
        require(id in byId)
        val last = records.asSequence().filter { it.getJSONObject("q").getString("uid") == id }
            .maxOfOrNull { it.getInt("run") } ?: 0
        val entry = record.copyFields().put("run", Math.addExact(last, 1))
        return QuestionBank(root.copyFields().put("r", JSONArray(records + entry)).put("env", entry.getJSONObject("env")))
    }
}

/** 参数 bank 为升级后的库，baseline 为下次升级时用于区分用户编辑与官方变更的本地基线。 */
internal data class Upgrade(val bank: QuestionBank, val baseline: JSONObject)

/** 参数 seed 来自 APK 中由 HTML 自动生成的 bank.json，不能用导入文件冒充内置版本。 */
internal class Catalog(private val seed: JSONObject) {
    private val categoryData = seed.getJSONObject("categories")
    val categories = categoryData.keys().asSequence().associateWith { categoryData.getJSONArray(it).getString(0) }
    private val uidPattern = Regex("[A-Za-z0-9_-]{1,90}")
    private val codePattern = Regex("[A-Z][A-Z0-9_-]{0,23}")
    private val fields = listOf("title", "prompt", "setup", "expected")
    val initial = validate(QuestionBank(seed.getJSONObject("data")))

    /** 用法：校验候选题目 q 或历史快照。无返回值，类型、地区或译文轮数不符时抛出异常。 */
    private fun checkQuestion(q: JSONObject) {
        require((q.opt("uid") as? String)?.matches(uidPattern) == true)
        require((q.opt("id") as? String)?.matches(codePattern) == true)
        require(q.opt("cat") in categories.keys && q.opt("quick") is Boolean)
        require(fields.all { q.opt(it) is String && (it == "setup" || q.getString(it).isNotBlank()) })
        require((q.opt("lang") == "zh" && q.opt("region") == "CN") ||
            (q.opt("lang") == "en" && q.opt("region") in listOf("US", "UK", "AU")))
        val tags = q.getJSONArray("tags")
        require((0 until tags.length()).all { tags.get(it) is String })
        // 中文题往往没有 cn，必须在提前返回前检查节点；历史快照同样遵循当时的轮数。
        operationsOf(q)
        if (!q.has("cn")) return
        val cn = q.getJSONObject("cn")
        require((fields + "words").all { !cn.has(it) || cn.get(it) is String })
        val translated = cn.optString("prompt")
        require(translated.isEmpty() || translated.lines().count(String::isNotBlank) ==
            q.getString("prompt").lines().count(String::isNotBlank))
    }

    /** 用法：读文件及写库前传入 bank。返回校验通过的整库；拒绝重复标识、缺项和未知格式。 */
    fun validate(bank: QuestionBank): QuestionBank {
        val data = bank.root
        require(data.opt("version") == 1 && (!data.has("library") || data.opt("library") in listOf(1, 2, 3, 4)))
        require(bank.environment.keys().asSequence().all { bank.environment.get(it) is String })
        val ids = mutableSetOf<String>()
        val codes = mutableSetOf<String>()
        for (q in bank.questions) {
            checkQuestion(q)
            require(ids.add(q.getString("uid")) && codes.add(codeOf(q)))
        }
        for (r in bank.records) {
            checkQuestion(r.getJSONObject("q"))
            val key = r.get("key")
            require(key is String && key.matches(uidPattern) && ids.add(key))
            require(r.get("score") is Int && r.getInt("score") in 1..5)
            require(r.get("run") is Int && r.getInt("run") > 0 && r.get("risk") is Boolean)
            val env = r.getJSONObject("env")
            require(env.keys().asSequence().all { env.get(it) is String })
            require(listOf("time", "stage", "actual", "asr", "first", "stop", "length", "notes")
                .all { r.opt(it) is String })
        }
        return bank
    }

    /**
     * 用法：导入旧文件时传入已校验的候选库 bank。返回只为原样内置题补齐人工操作的新库。
     * 空数组表示用户已明确移除所有节点；改题、删题、自建题和历史记录均保留原样。
     * 仍用 library 4，避免旧端因为无法识别新库版本而拒绝整个 JSON。
     */
    private fun restoreBuiltinOperations(bank: QuestionBank): QuestionBank {
        val items = bank.questions.map { local ->
            val fresh = initial.byId[local.getString("uid")]
            if (local.has("operations") || fresh == null || !fresh.has("operations")) return@map local
            val before = JsonParser.parseString(fresh.toString()).asJsonObject.apply { remove("operations") }
            if (before == JsonParser.parseString(local.toString())) JSONObject(fresh.toString()) else local
        }
        return if (items.indices.none { items[it] !== bank.questions[it] }) bank else bank.withQuestions(items)
    }

    /**
     * 用法：选择外部文件后传入 UTF-8 文本 text。返回待确认的独立数据集，不写数据库。
     * 安卓原生 JSON 解析允许注释和尾随内容，先严格检查语法，确保导出后网页也能读取。
     */
    fun preview(text: String): QuestionBank {
        val raw = text.removePrefix("\uFEFF")
        JsonReader(StringReader(raw)).use { reader ->
            reader.strictness = Strictness.STRICT
            require(JsonParser.parseReader(reader).isJsonObject && reader.peek() == JsonToken.END_DOCUMENT)
        }
        val bank = validate(QuestionBank(JSONObject(raw)))
        val version = bank.root.optInt("library")
        if (version >= 4) return restoreBuiltinOperations(bank)

        // 旧库与网页保持同一升级顺序。只替换未被手改的早期英文题，不能重新补回旧库主动删掉的题。
        val items = bank.questions.toMutableList()
        val known = bank.byId.keys.toMutableSet()
        val occupied = (items + bank.records.map { it.getJSONObject("q") }).mapTo(mutableSetOf(), ::codeOf)
        if (version < 2) {
            for (q in items) {
                val id = q.getString("uid")
                val before = seed.optJSONObject("legacy")?.optJSONObject(id) ?: continue
                val fresh = initial.byId[id] ?: continue
                if (q.getString("lang") == "en" && !q.has("cn") && fields.all { q.opt(it) == before.opt(it) }) {
                    for (field in fields + "cn") q.put(field, fresh.opt(field))
                }
            }
        }
        for (q in initial.questions) {
            val number = q.getString("id").drop(1).toIntOrNull()
            // 按库版本决定补哪些题：旧库补旧版新增编号，library 3 只补本版新增的 N、Q、H 三个类别。
            val eligible = when {
                q.getString("cat") in NEW_CATEGORIES -> true
                version < 2 -> number != null && number >= 6
                version == 2 -> number != null && number >= 11
                else -> false
            }
            if (!eligible || !known.add(q.getString("uid"))) continue
            val last = items.indexOfLast { it.opt("lang") == q.opt("lang") && it.opt("cat") == q.opt("cat") }
            items.add(if (last < 0) items.size else last + 1, reserveCode(q, occupied))
        }
        bank.root.put("library", 4)
        return restoreBuiltinOperations(validate(bank.withQuestions(items)))
    }

    /** 用法：首次安装或整库替换时调用，无参数。返回当前原题和实际编号，独立保存，不进入网页备份。 */
    fun baseline(): JSONObject = JSONObject().put("source", initial.root.getJSONArray("q"))
        .put("effective", initial.root.getJSONArray("q"))

    /**
     * 用法：覆盖安装后传入 current 本机库和 previous 上一次构建保存的基线。
     * 返回升级结果，内置题源没有变化时返回 null。按永久 uid 比对，不用可改题号或数组下标。
     * 对象字段顺序不参与比较。保留本机编辑、自建题和删除记录，只替换或移除未编辑的内置题。
     */
    fun upgrade(current: QuestionBank, previous: JSONObject): Upgrade? {
        if (previous.getJSONArray("source").toString() == initial.root.getJSONArray("q").toString()) return null
        val old = previous.getJSONArray("effective").objects().associateBy { it.getString("uid") }
        val custom = current.byId.filter { (uid, local) ->
            val before = old[uid]
            before == null || JsonParser.parseString(before.toString()) != JsonParser.parseString(local.toString())
        }
        val used = custom.values.mapTo(mutableSetOf(), ::codeOf)
        val result = mutableListOf<JSONObject>()
        val next = mutableListOf<JSONObject>()
        for ((id, fresh) in initial.byId) {
            // 上次存在的原题在本机缺失，代表本机曾经删除；即使官方修改内容也不恢复。
            if (id in old && id !in current.byId) {
                next.add(fresh)
                continue
            }
            if (id in custom) {
                result.add(custom.getValue(id))
                next.add(fresh)
            } else {
                val assigned = reserveCode(fresh, used)
                result.add(assigned)
                next.add(assigned)
            }
        }
        // 官方移除过的手改题仍在本机作为自建题保留。历史快照无需重新编号。
        result.addAll(custom.filterKeys { it !in initial.byId }.values)
        next.addAll(old.filterKeys { it !in initial.byId && it !in current.byId }.values)
        return Upgrade(validate(current.withQuestions(result)), baseline().put("effective", JSONArray(next)))
    }
}
