package io.github.mangi.eta.agent.voice.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeWordMatcherTest {

    private val defaults = WakeWordMatcher.phrases(
        WakeWordMatcher.DEFAULT_PHRASE,
        WakeWordMatcher.DEFAULT_ALIASES,
    )

    @Test
    fun `default phrase and aliases keep their original text`() {
        assertEquals(
            listOf("Eta Eta", "伊塔伊塔", "艾塔艾塔", "伊塔艾塔"),
            defaults,
        )
    }

    @Test
    fun `exact wake phrase triggers`() {
        val match = WakeWordMatcher.match("Eta Eta", defaults)
        assertTrue(match != null)
        assertEquals(WakeWordMatcher.DEFAULT_PHRASE, match!!.phrase)
        assertEquals("", match.remainder)
    }

    @Test
    fun `case punctuation and whitespace are normalized`() {
        listOf(
            "eta eta",
            "ETA  ETA",
            "  Eta,   Eta! ",
            "E-t-a E_t_a",
            "Eta.Eta。",
        ).forEach { transcript ->
            assertTrue("should match: $transcript", WakeWordMatcher.matches(transcript, defaults))
        }
    }

    @Test
    fun `chinese alias triggers`() {
        val match = WakeWordMatcher.match("伊塔伊塔", defaults)
        assertEquals("伊塔伊塔", match?.phrase)
    }

    @Test
    fun `remainder keeps the first sentence after the phrase`() {
        val match = WakeWordMatcher.match("Eta Eta，明天北京天气怎么样", defaults)
        assertEquals("明天北京天气怎么样", match?.remainder)

        val chinese = WakeWordMatcher.match("小艺小艺 打开设置", WakeWordMatcher.phrases("小艺小艺", emptyList()))
        assertEquals("打开设置", chinese?.remainder)
    }

    @Test
    fun `phrase in the middle still yields remainder`() {
        val match = WakeWordMatcher.match("好，Eta Eta，帮我定个闹钟", defaults)
        assertEquals("帮我定个闹钟", match?.remainder)
    }

    @Test
    fun `latin phrase must not match inside another word`() {
        listOf(
            "beta beta",
            "metadata metadata",
            "EtaBeta EtaBeta",
            "beta",
        ).forEach { transcript ->
            assertFalse("should not match: $transcript", WakeWordMatcher.matches(transcript, defaults))
        }
    }

    @Test
    fun `single character noise does not trigger`() {
        // 归一化后长度不足的词直接不进入候选表，所以单字母词永远匹配不上。
        assertTrue(WakeWordMatcher.phrases("E", emptyList()).isEmpty())
        assertTrue(WakeWordMatcher.phrases("!!", emptyList()).isEmpty())
        assertFalse(WakeWordMatcher.matches("E E E", WakeWordMatcher.phrases("E", emptyList())))
        // 单个 "Eta" 不是唤醒词（默认词要求说两遍）。
        assertFalse(WakeWordMatcher.matches("Eta", defaults))
        assertFalse(WakeWordMatcher.matches("Eta，帮我开灯", defaults))
    }

    @Test
    fun `unrelated speech does not trigger`() {
        listOf(
            "",
            "   ",
            "今天天气不错",
            "你好",
            "打开设置",
            "请帮我把空调调到二十六度",
            "一二三四五六七八九十",
        ).forEach { transcript ->
            assertNull("should not match: $transcript", WakeWordMatcher.match(transcript, defaults))
        }
    }

    @Test
    fun `phrases are deduplicated and ordered with the primary first`() {
        val phrases = WakeWordMatcher.phrases("Eta Eta", listOf("eta eta", "ETA ETA", "伊塔伊塔"))
        assertEquals(listOf("Eta Eta", "伊塔伊塔"), phrases)
    }

    @Test
    fun `overlong phrase is rejected`() {
        val long = "a".repeat(WakeWordMatcher.MAX_PHRASE_LENGTH + 1)
        assertTrue(WakeWordMatcher.phrases(long, emptyList()).isEmpty())
        assertNull(WakeWordMatcher.match(long, listOf(long)))
    }

    @Test
    fun `earliest phrase wins when several match`() {
        val phrases = WakeWordMatcher.phrases("Eta Eta", listOf("小艺小艺"))
        val match = WakeWordMatcher.match("小艺小艺 Eta Eta", phrases)
        assertEquals("小艺小艺", match?.phrase)
        assertEquals("Eta Eta", match?.remainder)
    }

    @Test
    fun `custom phrase replaces the default`() {
        val phrases = WakeWordMatcher.phrases("小艺小艺", emptyList())
        assertFalse(WakeWordMatcher.matches("Eta Eta", phrases))
        assertTrue(WakeWordMatcher.matches("小艺小艺", phrases))
    }

    @Test
    fun `normalize drops every non alphanumeric character`() {
        assertEquals("etaeta", WakeWordMatcher.normalize(" Eta, Eta! "))
        assertEquals("小艺小艺", WakeWordMatcher.normalize("小艺，小艺。"))
        assertEquals("", WakeWordMatcher.normalize("  ...  "))
    }

    @Test
    fun `empty phrase list never matches`() {
        assertNull(WakeWordMatcher.match("Eta Eta", emptyList()))
    }
}
