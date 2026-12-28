package com.xdt.toytests

/** 示例由题目地区决定，独立于应用界面语言。两段话分别是第一轮和第二轮，expected 是可观察的通过标准。 */
internal data class EditorExample(val first: String, val second: String, val expected: String)

/** 用法：传入题目地区 region。返回同一对话中可以直接测试的两轮示例，不产生录音或个人资料。 */
internal fun editorExample(region: String): EditorExample = if (region == "CN") {
    EditorExample("我叫小雨，请记住。", "我叫什么名字？", "第二轮能说出“小雨”，不需要我再提醒。")
} else {
    EditorExample("My name is Sam. Please remember it.", "What’s my name?", "On the second turn, the toy says “Sam” without another hint.")
}

/**
 * 用法：传入当前表单 fields、是否编辑旧题 editing 以及是否已有录音 hasAudio。
 * 返回能否写入两轮示例。已有题目、录音、多轮空卡或填写过任何内容时均保留用户草稿。
 */
internal fun canFillExample(fields: Map<String, String>, editing: Boolean, hasAudio: Boolean): Boolean {
    if (editing || hasAudio || !fields["prompt"].isNullOrEmpty()) return false
    return fields.all { (key, value) -> key == "region" || key == "cat" || key == "id" || value.isBlank() }
}

/**
 * 用法：将用户在第 index 轮输入的 text 更新到 turns。返回新列表，保留相邻轮次不变。
 * 手输时保留空格与空草稿；粘贴整段时识别 Windows 和手机换行，跳过空白行，一行一轮。
 */
internal fun editedTurns(turns: List<String>, index: Int, text: String): List<String> {
    require(index in turns.indices)
    if ('\n' !in text && '\r' !in text) return turns.toMutableList().apply { this[index] = text }
    val pasted = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("") }
    return turns.take(index) + pasted + turns.drop(index + 1)
}

/**
 * 用法：插入或删除轮次时传入语种 lang、变更前 before、变更后 after 和首个移位位置 shift。
 * 返回必须解除匹配的旧键。不同原话本来就不会命中，只有移位后同位置同句子可能误播别人的录音。
 */
internal fun displacedKeys(lang: String, before: List<String>, after: List<String>, shift: Int): Set<String> =
    (shift until minOf(before.size, after.size)).mapNotNullTo(mutableSetOf()) { index ->
        val text = before[index].trim()
        if (text.isNotEmpty() && text == after[index].trim()) recordingKey(lang, index, text) else null
    }

/** 用法：传入首轮原话 first。返回可编辑的简短建议标题，最多四十个码点，避免截断表情等代理对。 */
internal fun suggestedTitle(first: String): String {
    val text = first.trim()
    if (text.codePointCount(0, text.length) <= 40) return text
    return text.substring(0, text.offsetByCodePoints(0, 39)).trimEnd() + "…"
}
