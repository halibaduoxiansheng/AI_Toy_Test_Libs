package com.xdt.toytests

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 验证手改题与 APK 资源的边界。构造两轮固定样例，避免真实内置题增删导致测试失效。 */
class ReaderTest {
    private val q = JSONObject("""{"uid":"sample","lang":"zh","region":"CN","prompt":"第一轮\n第二轮"}""")
    private val catalog = JSONObject("""{"sample":[
        {"source":"第一轮","zh":"第一轮","en":"First","yue":"第一回","clips":{"zh-CN-f":"a","zh-CN-m":"b"}},
        {"source":"第二轮","zh":"第二轮","en":"Second","yue":"第二回","clips":{"zh-HK-m":"c","en-GB-f":"d"}}
    ]}""")

    /** 用法：JUnit 无参执行，验证三语、性别、地区、轮次索引和非话术修改仍能命中原音，返回值为空。 */
    @Test
    fun selectVoiceAndAccent() {
        q.put("title", "改过的标题")
        assertEquals(SpeechLine("第一轮", "zh-CN", "voice/a.mp3", 1), resolveSpeech(catalog, q, 0, defaultLocale(q), "girl"))
        assertEquals("voice/b.mp3", resolveSpeech(catalog, q, 0, "zh-CN", "boy").asset)
        assertEquals(SpeechLine("第二回", "zh-HK", "voice/c.mp3", 2), resolveSpeech(catalog, q, 1, "zh-HK", "senior"))
        assertEquals(SpeechLine("Second", "en-GB", "voice/d.mp3", 2), resolveSpeech(catalog, q, 1, "en-GB", "soft"))
        assertEquals("en-GB", defaultLocale(q.put("region", "UK")))
        assertEquals("en-AU", defaultLocale(q.put("region", "AU")))
    }

    /** 用法：JUnit 无参执行，改掉第一轮后第二轮也不能自动套用旧译文或旧音频，返回值为空。 */
    @Test
    fun differentOriginalStopsAutomaticTranslation() {
        q.put("prompt", "新开头\n第二轮")
        assertEquals(SpeechLine("新开头", "zh-CN", null, 1), resolveSpeech(catalog, q, 0, "zh-CN", "female"))
        assertEquals("", resolveSpeech(catalog, q, 1, "en-GB", "female").text)
        q.put("spoken", JSONObject().put("en", "New\nFollow up"))
        assertEquals(SpeechLine("Follow up", "en-GB", null, 2), resolveSpeech(catalog, q, 1, "en-GB", "female"))
    }

    /** 用法：JUnit 无参执行，验证自填译文优先、缺轮拒播、改译文只影响所改语种和轮次，返回值为空。 */
    @Test
    fun manualScriptWins() {
        val spoken = JSONObject().put("yue", "自填")
        q.put("spoken", spoken)
        assertEquals("", resolveSpeech(catalog, q, 0, "zh-HK", "male").text)
        spoken.put("yue", "自填\n另外一句")
        assertEquals(SpeechLine("另外一句", "zh-HK", null, 2), resolveSpeech(catalog, q, 1, "zh-HK", "male"))
        assertEquals("voice/d.mp3", resolveSpeech(catalog, q, 1, "en-GB", "female").asset)
    }

    /** 用法：JUnit 无参执行，验证英文自建题沿用中文对照和英文原文，无内置音频，返回值为空。 */
    @Test
    fun customQuestionUsesOfflineTts() {
        q.put("lang", "en").put("uid", "custom").put("prompt", "Hi").put("cn", JSONObject().put("prompt", "你好"))
        assertEquals(SpeechLine("你好", "zh-CN", null, 1), resolveSpeech(catalog, q, 0, "zh-CN", "female"))
        assertNull(resolveSpeech(catalog, q, 0, "en-US", "male").asset)
    }
}
