package com.abhinavxt.novelforge.data.ai.siteanalyzer

import org.jsoup.Jsoup
import org.jsoup.nodes.Comment
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node

/**
 * Compacts raw webpage HTML into a small structural DOM snapshot (~12–20 KB)
 * suitable for [AiSiteAnalyzer] without wasting tokens on scripts, styles, or
 * thousands of repetitive chapter list links.
 */
object DomSnapshotSanitizer {

    private const val MAX_OUTPUT_CHARS = 18_000
    private const val MAX_SIBLING_ITEMS = 6 // Keep first 4 + last 2 of repetitive lists
    private const val KEEP_HEAD = 4
    private const val KEEP_TAIL = 2
    private const val MAX_TEXT_NODE_CHARS = 180

    private val STRIP_TAGS = setOf(
        "script", "style", "svg", "noscript", "iframe", "canvas", "video", "audio", "source", "path"
    )

    private val KEEP_ATTRS = setOf("id", "class", "href", "src", "data-src", "rel", "name", "property", "content")

    fun sanitize(rawHtml: String, baseUrl: String = "", maxChars: Int = MAX_OUTPUT_CHARS): String {
        val doc = Jsoup.parse(rawHtml, baseUrl)
        doc.outputSettings().prettyPrint(false)

        // Strip noise elements
        doc.select(STRIP_TAGS.joinToString(",")).remove()
        removeComments(doc)

        // Trim attributes & repetitive lists
        val body = doc.body() ?: return doc.outerHtml().take(maxChars)
        pruneElement(body)

        // Preserve <title> and <meta charset / og:image> context
        val headerBits = buildString {
            val title = doc.title().trim()
            if (title.isNotEmpty()) append("<title>").append(title).append("</title>\n")
            doc.select("meta[charset], meta[http-equiv=Content-Type], meta[property=og:image]").forEach {
                append(it.outerHtml()).append('\n')
            }
        }

        val combined = headerBits + body.outerHtml()
        return if (combined.length <= maxChars) combined else combined.take(maxChars) + "\n<!-- truncated -->"
    }

    private fun removeComments(node: Node) {
        val children = node.childNodes().toList()
        for (child in children) {
            if (child is Comment) {
                child.remove()
            } else {
                removeComments(child)
            }
        }
    }

    private fun pruneElement(el: Element) {
        // Keep only structurally useful attributes
        val toRemove = el.attributes().map { it.key }.filter { it !in KEEP_ATTRS }
        for (key in toRemove) el.removeAttr(key)
        if (el.attr("src").startsWith("data:")) el.removeAttr("src")

        // Trim long text nodes inside leaf elements so prose doesn't blow up token budget
        for (tn in el.textNodes()) {
            val t = tn.text().trim()
            if (t.length > MAX_TEXT_NODE_CHARS) {
                tn.text(t.take(MAX_TEXT_NODE_CHARS) + "…")
            }
        }

        // Collapse repetitive sibling lists (e.g. 2000 <li> / <dd> / <a> chapter links)
        val children = el.children().toList()
        if (children.size > MAX_SIBLING_ITEMS) {
            val sameTagCount = children.groupingBy { it.tagName() }.eachCount()
            val dominantTag = sameTagCount.maxByOrNull { it.value }
            if (dominantTag != null && dominantTag.value > MAX_SIBLING_ITEMS) {
                val matching = children.filter { it.tagName() == dominantTag.key }
                val keepSet = (matching.take(KEEP_HEAD) + matching.takeLast(KEEP_TAIL)).toSet()
                for (child in matching) {
                    if (child !in keepSet) child.remove()
                }
            }
        }

        for (child in el.children().toList()) {
            pruneElement(child)
        }
    }
}
