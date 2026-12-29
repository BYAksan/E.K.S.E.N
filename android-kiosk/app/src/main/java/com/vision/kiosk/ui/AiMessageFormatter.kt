package com.vision.kiosk.ui

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan

/** `<think>...</think>` ve `reasoning_content` ayrıştırma sonucu. */
data class SplitAiContent(
    val thinkingText: String,
    val answerText: String,
    val isThinkingInProgress: Boolean
)

internal enum class FormatSpanKind { FENCE_CODE, INLINE_CODE, BOLD }

internal data class FormatSpan(val start: Int, val end: Int, val kind: FormatSpanKind)

/**
 * Sıfır bağımlılıklı AI mesaj biçimlendiricisi:
 * - Qwen/DeepSeek `<think>...</think>` bloklarını ve `reasoning_content` metnini ayırır
 * - TTS için yalnızca temiz `answerText` üretir
 * - ```kod```, `` `inline` `` ve `**kalın**` işaretlerini `SpannableStringBuilder` ile biçimlendirir
 */
object AiMessageFormatter {

    private val THINK_OPEN_REGEX = Regex("<think>", RegexOption.IGNORE_CASE)
    private val THINK_CLOSE_REGEX = Regex("</think>", RegexOption.IGNORE_CASE)

    /**
     * Ham asistan içeriğini düşünme (`thinkingText`) ve asıl yanıt (`answerText`)
     * olarak ayırır. Akış sırasında kapanmamış `<think>` bloğu güvenle ele alınır.
     */
    fun splitThinkingAndAnswer(
        rawContent: String,
        extraReasoning: String = "",
        isStreaming: Boolean = false
    ): SplitAiContent {
        val thinkingParts = mutableListOf<String>()
        if (extraReasoning.isNotBlank()) {
            thinkingParts.add(extraReasoning.trim())
        }

        val answerBuilder = StringBuilder()
        var cursor = 0
        var inProgress = false

        while (cursor < rawContent.length) {
            val openMatch = THINK_OPEN_REGEX.find(rawContent, cursor)
            if (openMatch == null) {
                answerBuilder.append(rawContent.substring(cursor))
                break
            }
            if (openMatch.range.first > cursor) {
                answerBuilder.append(rawContent.substring(cursor, openMatch.range.first))
            }
            val bodyStart = openMatch.range.last + 1
            val closeMatch = THINK_CLOSE_REGEX.find(rawContent, bodyStart)
            if (closeMatch == null) {
                val partial = rawContent.substring(bodyStart).trim()
                if (partial.isNotEmpty()) {
                    thinkingParts.add(partial)
                }
                inProgress = isStreaming
                break
            } else {
                val closedThink = rawContent.substring(bodyStart, closeMatch.range.first).trim()
                if (closedThink.isNotEmpty()) {
                    thinkingParts.add(closedThink)
                }
                cursor = closeMatch.range.last + 1
            }
        }

        // Artık kapanış etiketi varsa temizle.
        val cleanedAnswer = THINK_CLOSE_REGEX.replace(answerBuilder.toString(), "").trim()
        val combinedThinking = thinkingParts.joinToString("\n\n").trim()
        val thinkingActive = inProgress || (isStreaming && combinedThinking.isNotEmpty() && cleanedAnswer.isEmpty())

        return SplitAiContent(
            thinkingText = combinedThinking,
            answerText = cleanedAnswer,
            isThinkingInProgress = thinkingActive
        )
    }

    /**
     * Saf Kotlin Markdown ayrıştırıcısı (JVM birim testleriyle doğrudan doğrulanır).
     * Döner: (işaretleri temizlenmiş düz metin, uygulanacak span aralıkları).
     */
    internal fun parseMarkdownForSpans(text: String): Pair<String, List<FormatSpan>> {
        val out = StringBuilder()
        val spans = mutableListOf<FormatSpan>()
        var i = 0

        while (i < text.length) {
            // Fenced code block: ```lang\n...\n```
            if (text.startsWith("```", i)) {
                val afterTicks = i + 3
                val firstNewline = text.indexOf('\n', afterTicks)
                val contentStart = if (firstNewline >= 0 && firstNewline - afterTicks <= 24) {
                    firstNewline + 1
                } else {
                    afterTicks
                }
                val closeIdx = text.indexOf("```", contentStart)
                val codeContent = if (closeIdx >= 0) {
                    text.substring(contentStart, closeIdx).trimEnd('\n')
                } else {
                    text.substring(contentStart)
                }
                val startPos = out.length
                out.append(codeContent)
                val endPos = out.length
                if (endPos > startPos) {
                    spans.add(FormatSpan(startPos, endPos, FormatSpanKind.FENCE_CODE))
                }
                i = if (closeIdx >= 0) closeIdx + 3 else text.length
                continue
            }

            // Bold: **text**
            if (text.startsWith("**", i)) {
                val closeIdx = text.indexOf("**", i + 2)
                if (closeIdx > i + 2) {
                    val inner = text.substring(i + 2, closeIdx)
                    if (!inner.contains('\n')) {
                        val startPos = out.length
                        out.append(inner)
                        spans.add(FormatSpan(startPos, out.length, FormatSpanKind.BOLD))
                        i = closeIdx + 2
                        continue
                    }
                }
            }

            // Inline code: `code`
            if (text[i] == '`') {
                val closeIdx = text.indexOf('`', i + 1)
                if (closeIdx > i + 1) {
                    val inner = text.substring(i + 1, closeIdx)
                    if (!inner.contains('\n')) {
                        val startPos = out.length
                        out.append(inner)
                        spans.add(FormatSpan(startPos, out.length, FormatSpanKind.INLINE_CODE))
                        i = closeIdx + 1
                        continue
                    }
                }
            }

            out.append(text[i])
            i++
        }

        return out.toString() to spans
    }

    /** Android TextView için biçimlendirilmiş `CharSequence` üretir. */
    fun formatMarkdown(
        text: String,
        codeBgColor: Int,
        codeTextColor: Int,
        boldColor: Int? = null
    ): CharSequence {
        val (plain, spans) = parseMarkdownForSpans(text)
        if (spans.isEmpty()) return plain
        val ssb = SpannableStringBuilder(plain)
        for (span in spans) {
            if (span.start < 0 || span.end > ssb.length || span.end <= span.start) continue
            when (span.kind) {
                FormatSpanKind.FENCE_CODE, FormatSpanKind.INLINE_CODE -> {
                    ssb.setSpan(TypefaceSpan("monospace"), span.start, span.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(BackgroundColorSpan(codeBgColor), span.start, span.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(ForegroundColorSpan(codeTextColor), span.start, span.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                FormatSpanKind.BOLD -> {
                    ssb.setSpan(StyleSpan(Typeface.BOLD), span.start, span.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (boldColor != null) {
                        ssb.setSpan(ForegroundColorSpan(boldColor), span.start, span.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
            }
        }
        return ssb
    }
}
