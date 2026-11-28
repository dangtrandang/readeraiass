package com.abhinavxt.novelforge.util

import org.jsoup.Jsoup

/**
 * NovelForge's reader consumes plain text with paragraphs separated by blank
 * lines (see the native sources), while JS plugins return chapter HTML. This converts one to the other.
 */
object ReaderText {

    private const val BREAK_SENTINEL = "\u0000NF_BR\u0000"

    private fun cleanLine(text: String): String =
        text.replace('\u00A0', ' ')
            .replace('\u3000', ' ')
            .trim()

    fun fromHtml(html: String): String {
        val document = Jsoup.parse(html)
        document.select("script, style, noscript, iframe, ins, .ads, .advertisement").remove()

        val body = document.body()
        val pElements = document.select("p")
        val hasBareTextOutsideP = body != null && pElements.isNotEmpty() && run {
            val probe = body.clone()
            probe.select("p").remove()
            cleanLine(probe.text()).isNotEmpty()
        }

        if (pElements.isNotEmpty() && !hasBareTextOutsideP) {
            val paragraphs = pElements.flatMap { p ->
                val pClone = p.clone()
                pClone.select("br").append(BREAK_SENTINEL)
                pClone.wholeText()
                    .replace(BREAK_SENTINEL, "\n")
                    .split("\n")
                    .map(::cleanLine)
                    .filter { it.isNotBlank() }
            }
            if (paragraphs.isNotEmpty()) {
                return paragraphs.joinToString("\n\n")
            }
        }

        // Handles bare text / <br>-separated content (including mixed <br> + stray <p> tags
        // common on Chinese novel sites).
        document.select("br").append(BREAK_SENTINEL)
        document.select("p, div, h1, h2, h3, h4, h5, h6, li, blockquote").forEach { el ->
            el.prepend(BREAK_SENTINEL)
            el.append(BREAK_SENTINEL)
        }
        val text = body?.wholeText() ?: document.wholeText()
        return text
            .replace(BREAK_SENTINEL, "\n")
            .split("\n")
            .map(::cleanLine)
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
    }
}
