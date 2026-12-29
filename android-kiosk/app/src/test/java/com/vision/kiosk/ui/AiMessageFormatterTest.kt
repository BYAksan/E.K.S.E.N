package com.vision.kiosk.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiMessageFormatterTest {

    @Test
    fun splitThinking_handlesClosedThinkBlockAndCleanTtsAnswer() {
        val raw = "<think>İlk önce 2+2 hesaplayayım.</think>\nSonuç **4** eder."
        val split = AiMessageFormatter.splitThinkingAndAnswer(raw, isStreaming = false)
        assertEquals("İlk önce 2+2 hesaplayayım.", split.thinkingText)
        assertEquals("Sonuç **4** eder.", split.answerText)
        assertFalse(split.isThinkingInProgress)
        assertFalse(split.answerText.contains("<think>"))
    }

    @Test
    fun splitThinking_handlesUnclosedStreamingThinkBlock() {
        val raw = "<think>Henüz düşünüyorum"
        val split = AiMessageFormatter.splitThinkingAndAnswer(raw, isStreaming = true)
        assertEquals("Henüz düşünüyorum", split.thinkingText)
        assertEquals("", split.answerText)
        assertTrue(split.isThinkingInProgress)
    }

    @Test
    fun splitThinking_mergesExtraReasoningAndMultipleBlocks() {
        val raw = "<think>Adım 1</think>Merhaba <THINK>Adım 2</THINK>dünya"
        val split = AiMessageFormatter.splitThinkingAndAnswer(
            rawContent = raw,
            extraReasoning = "SSE reasoning",
            isStreaming = false
        )
        assertEquals("SSE reasoning\n\nAdım 1\n\nAdım 2", split.thinkingText)
        assertEquals("Merhaba dünya", split.answerText)
        assertFalse(split.isThinkingInProgress)
    }

    @Test
    fun parseMarkdownForSpans_extractsFenceInlineCodeAndBold() {
        val input = "Merhaba **dünya**, `x=1`:\n```kotlin\nval a = 1\n```"
        val (plain, spans) = AiMessageFormatter.parseMarkdownForSpans(input)
        assertEquals("Merhaba dünya, x=1:\nval a = 1", plain)
        assertEquals(3, spans.size)
        assertEquals(FormatSpanKind.BOLD, spans[0].kind)
        assertEquals("dünya", plain.substring(spans[0].start, spans[0].end))
        assertEquals(FormatSpanKind.INLINE_CODE, spans[1].kind)
        assertEquals("x=1", plain.substring(spans[1].start, spans[1].end))
        assertEquals(FormatSpanKind.FENCE_CODE, spans[2].kind)
        assertEquals("val a = 1", plain.substring(spans[2].start, spans[2].end))
    }

    @Test
    fun parseMarkdownForSpans_handlesUnclosedFenceGracefully() {
        val input = "```py\nprint(1)"
        val (plain, spans) = AiMessageFormatter.parseMarkdownForSpans(input)
        assertEquals("print(1)", plain)
        assertEquals(1, spans.size)
        assertEquals(FormatSpanKind.FENCE_CODE, spans[0].kind)
    }
}
