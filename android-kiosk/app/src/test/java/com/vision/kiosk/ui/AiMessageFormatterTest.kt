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

    @Test
    fun buildFormattedMarkdown_plainTextMatchesFormatMarkdown() {
        val input = "Düz metin yanıtı: biçimlendirme işareti yok."
        val parsed = AiMessageFormatter.parseMarkdownForSpans(input)
        val fromPreparsed = AiMessageFormatter.buildFormattedMarkdown(
            parsed = parsed,
            codeBgColor = 0x111111,
            codeTextColor = 0x222222,
            boldColor = 0x333333
        )
        val fromDirect = AiMessageFormatter.formatMarkdown(
            text = input,
            codeBgColor = 0x111111,
            codeTextColor = 0x222222,
            boldColor = 0x333333
        )
        assertEquals(fromDirect, fromPreparsed)
        assertEquals(input, fromPreparsed.toString())
    }

    @Test
    fun resolveSpanApplications_preparsedMatchesDirectParseAndFiltersInvalidBounds() {
        val input = "Başlık **önemli** ve `satirIci`:\n```kotlin\nval x = 42\n```"
        val parsed = AiMessageFormatter.parseMarkdownForSpans(input)
        val (plainA, spansA) = AiMessageFormatter.resolveSpanApplications(
            parsed = parsed,
            codeBgColor = 0x101010,
            codeTextColor = 0x202020,
            boldColor = 0x303030
        )
        val (plainB, spansB) = AiMessageFormatter.resolveSpanApplications(
            parsed = AiMessageFormatter.parseMarkdownForSpans(input),
            codeBgColor = 0x101010,
            codeTextColor = 0x202020,
            boldColor = 0x303030
        )
        assertEquals(plainB, plainA)
        assertEquals(spansB, spansA)
        assertEquals(3, spansA.size)
        assertEquals(FormatSpanKind.BOLD, spansA[0].kind)
        assertEquals(0x303030, spansA[0].fgColor)
        assertEquals(null, spansA[0].bgColor)
        assertEquals(FormatSpanKind.INLINE_CODE, spansA[1].kind)
        assertEquals(0x101010, spansA[1].bgColor)
        assertEquals(0x202020, spansA[1].fgColor)
        assertEquals(FormatSpanKind.FENCE_CODE, spansA[2].kind)
        assertEquals(0x101010, spansA[2].bgColor)
        assertEquals(0x202020, spansA[2].fgColor)

        // Geçersiz aralıklı spanlar güvenle elenmeli.
        val corrupted = plainA to (parsed.second + listOf(
            FormatSpan(-1, 2, FormatSpanKind.BOLD),
            FormatSpan(5, 5, FormatSpanKind.INLINE_CODE),
            FormatSpan(0, plainA.length + 10, FormatSpanKind.FENCE_CODE)
        ))
        val (_, filtered) = AiMessageFormatter.resolveSpanApplications(
            parsed = corrupted,
            codeBgColor = 0x101010,
            codeTextColor = 0x202020,
            boldColor = null
        )
        assertEquals(3, filtered.size)
        assertEquals(null, filtered[0].fgColor)
    }

    @Test
    fun streamingUnclosedThinkAndCodeFence_finalizeCleanlyWhenStreamEnds() {
        val unclosedThink = "<think>Analiz adımı"
        val duringStream = AiMessageFormatter.splitThinkingAndAnswer(unclosedThink, isStreaming = true)
        assertTrue(duringStream.isThinkingInProgress)
        assertEquals("Analiz adımı", duringStream.thinkingText)
        assertEquals("", duringStream.answerText)

        val afterFinish = AiMessageFormatter.splitThinkingAndAnswer(unclosedThink, isStreaming = false)
        assertFalse(afterFinish.isThinkingInProgress)
        assertEquals("Analiz adımı", afterFinish.thinkingText)
        assertEquals("", afterFinish.answerText)

        val unclosedFenceAnswer = "<think>Tamam</think>Açıklama **hazır**:\n```kotlin\nprintln(1)"
        val finalSplit = AiMessageFormatter.splitThinkingAndAnswer(unclosedFenceAnswer, isStreaming = false)
        assertEquals("Tamam", finalSplit.thinkingText)
        assertFalse(finalSplit.isThinkingInProgress)
        val (plain, spans) = AiMessageFormatter.parseMarkdownForSpans(finalSplit.answerText)
        assertEquals("Açıklama hazır:\nprintln(1)", plain)
        assertEquals(2, spans.size)
        assertEquals(FormatSpanKind.BOLD, spans[0].kind)
        assertEquals(FormatSpanKind.FENCE_CODE, spans[1].kind)
    }

    @Test
    fun longMultiBlockStreamParsing_scalesLinearlyAndStaysFast() {
        fun buildMultiBlockMessage(blockCount: Int): String {
            val sb = StringBuilder("<think>")
            repeat(blockCount / 4) { i -> sb.append("Düşünme adımı $i. ") }
            sb.append("</think>\n")
            repeat(blockCount) { i ->
                sb.append("Bölüm **$i**: `deger_$i` hesaplandı.\n")
                sb.append("```kotlin\nval sonuc$i = $i * 2\n```\n")
            }
            return sb.toString()
        }

        val small = buildMultiBlockMessage(40)
        val large = buildMultiBlockMessage(160)

        // Warmup
        repeat(5) {
            val s = AiMessageFormatter.splitThinkingAndAnswer(small, isStreaming = true)
            AiMessageFormatter.parseMarkdownForSpans(s.answerText)
        }

        val t0 = System.nanoTime()
        val smallSplit = AiMessageFormatter.splitThinkingAndAnswer(small, isStreaming = false)
        val (_, smallSpans) = AiMessageFormatter.parseMarkdownForSpans(smallSplit.answerText)
        val smallElapsedNs = (System.nanoTime() - t0).coerceAtLeast(1L)

        val t1 = System.nanoTime()
        val largeSplit = AiMessageFormatter.splitThinkingAndAnswer(large, isStreaming = false)
        val (_, largeSpans) = AiMessageFormatter.parseMarkdownForSpans(largeSplit.answerText)
        val largeElapsedNs = (System.nanoTime() - t1).coerceAtLeast(1L)

        // 4 kat blok sayısı tam olarak 4 kat span üretmeli (her blokta 3 span: bold, inline, fence).
        assertEquals(40 * 3, smallSpans.size)
        assertEquals(160 * 3, largeSpans.size)

        // Birleştirilmiş 20 akış yenilemesinin toplam maliyeti hızlı kalmalı (< 500 ms).
        val flushStartNs = System.nanoTime()
        val flushes = 20
        for (step in 1..flushes) {
            val end = (large.length * step) / flushes
            val partial = large.substring(0, end)
            val split = AiMessageFormatter.splitThinkingAndAnswer(partial, isStreaming = step < flushes)
            AiMessageFormatter.parseMarkdownForSpans(split.answerText)
        }
        val flushTotalMs = (System.nanoTime() - flushStartNs) / 1_000_000L
        assertTrue(
            "20 coalesced flushes on 160-block stream took too long: ${flushTotalMs}ms (small=${smallElapsedNs}ns, large=${largeElapsedNs}ns)",
            flushTotalMs < 500L
        )
    }
}
