package com.tingshu.reader.epub

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser

/**
 * Turns an XHTML content document into plain-text paragraphs.
 *
 * Block-level elements start a new paragraph, `<br>` starts a new line inside the current
 * paragraph (which the sentence splitter treats as a hard break), and non-spoken content
 * such as scripts, styles and ruby annotations is skipped.
 */
object HtmlTextExtractor {

    data class Result(val headings: List<String>, val paragraphs: List<String>)

    private val blockTags = setOf(
        "address", "article", "aside", "blockquote", "caption", "dd", "details", "dialog", "div",
        "dl", "dt", "fieldset", "figcaption", "figure", "footer", "form", "h1", "h2", "h3", "h4",
        "h5", "h6", "header", "hgroup", "hr", "li", "main", "nav", "ol", "p", "pre", "section",
        "summary", "table", "tbody", "td", "tfoot", "th", "thead", "tr", "ul",
    )
    private val skippedTags = setOf(
        "script", "style", "head", "title", "rt", "rp", "noscript", "svg", "math", "template",
        "object", "audio", "video", "iframe",
    )
    private val headingTags = setOf("h1", "h2", "h3", "h4", "h5", "h6")
    private val whitespace = Regex("[\\s\\u00A0\\u3000\\u200B\\uFEFF]+")
    private const val CJK = "\\u2E80-\\u9FFF\\uF900-\\uFAFF\\uFF00-\\uFFEF\\u3000-\\u303F\\u2018-\\u201D\\u2026"

    /** Line breaks in the XHTML source are formatting, not content. */
    private val sourceLineBreak = Regex("[ \\t\\u00A0\\u3000]*[\\r\\n][\\s\\u00A0\\u3000]*")
    private const val SOFT_JOIN = "\u0001"

    /** A wrapped source line between two CJK characters joins without a space. */
    private val softJoinBetweenCjk = Regex("(?<=[$CJK])\u0001(?=[$CJK])")

    fun extract(html: String, baseUri: String = ""): Result {
        val document = Jsoup.parse(html, baseUri, Parser.htmlParser())
        val body = document.body()
        val collector = Collector()
        collector.walk(body)
        collector.flush()
        return Result(collector.headings, collector.paragraphs)
    }

    private class Collector {
        val paragraphs = mutableListOf<String>()
        val headings = mutableListOf<String>()
        private val current = StringBuilder()

        fun walk(node: Node) {
            when (node) {
                is TextNode -> current.append(
                    node.wholeText.replace(sourceLineBreak, SOFT_JOIN).replace(whitespace, " "),
                )
                is Element -> {
                    val tag = node.normalName()
                    if (tag in skippedTags) return
                    if (tag == "br") {
                        current.append('\n')
                        return
                    }
                    if (tag == "img") {
                        return
                    }
                    val isBlock = tag in blockTags
                    if (isBlock) flush()
                    node.childNodes().forEach { walk(it) }
                    if (isBlock) {
                        val text = flush()
                        if (tag in headingTags && text != null) headings += text.replace('\n', ' ')
                    }
                }
                else -> Unit
            }
        }

        /** Emits the buffered text as a paragraph. Returns the paragraph, or null if blank. */
        fun flush(): String? {
            if (current.isEmpty()) return null
            val lines = current.split('\n')
                .map {
                    it.replace(softJoinBetweenCjk, "").replace(SOFT_JOIN, " ")
                        .replace(whitespace, " ").trim()
                }
                .filter { it.isNotEmpty() }
            current.setLength(0)
            if (lines.isEmpty()) return null
            val text = lines.joinToString("\n")
            paragraphs += text
            return text
        }
    }
}
