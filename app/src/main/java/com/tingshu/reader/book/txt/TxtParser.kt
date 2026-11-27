package com.tingshu.reader.book.txt

import com.tingshu.reader.book.ParagraphChunker
import com.tingshu.reader.book.TextEncodingDetector
import com.tingshu.reader.epub.BookChapter
import com.tingshu.reader.epub.BookMetadata
import com.tingshu.reader.epub.BookParseException
import com.tingshu.reader.epub.ParsedBook
import com.tingshu.reader.epub.TocEntry
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.nio.charset.CodingErrorAction

/**
 * Parser for plain-text books.
 *
 * The encoding is detected by [TextEncodingDetector]; the file is then streamed line by line
 * (never decoded into one giant string). Chapters are split at heading lines recognised by
 * [ChapterHeadings]; without any heading the text is cut into chunks of about
 * [ParagraphChunker.CHAPTER_TARGET_CHARS] characters at paragraph boundaries.
 *
 * Paragraphs are normally one per line (the usual layout of Chinese web novels). Hard-wrapped
 * text with blank lines between paragraphs (e.g. Project Gutenberg) is recognised and its lines
 * are joined back into paragraphs.
 */
class TxtParser {

    /**
     * @param fileName the user-visible file name; the title (and author, for names such as
     * `《书名》作者：某某.txt`) is derived from it, as plain text has no metadata.
     * @param knownTitle the title already stored for this book, which takes precedence.
     */
    fun parse(file: File, fileName: String? = null, knownTitle: String? = null): ParsedBook {
        if (file.length() > MAX_FILE_SIZE) {
            throw BookParseException("Text file is too large", reason = BookParseException.Reason.TOO_LARGE)
        }
        val detection = TextEncodingDetector.detect(file)
        val lines = readLines(file, detection)
        val (nameTitle, author) = titleFromFileName(fileName)
        val title = knownTitle ?: nameTitle
        val paragraphs = buildParagraphs(lines)
        val chapters = buildChapters(paragraphs, title)
        if (chapters.isEmpty()) throw BookParseException("The text file contains no readable text")
        val toc = chapters.mapNotNull { chapter -> chapter.title?.let { TocEntry(it, chapter.index, 0) } }
        return ParsedBook(
            metadata = BookMetadata(title = title, author = author, version = 1),
            chapters = chapters,
            toc = toc,
            cover = null,
        )
    }

    // ---------------------------------------------------------------- reading

    private class Line(val text: String, val indented: Boolean)

    private fun readLines(file: File, detection: TextEncodingDetector.Detection): List<Line> {
        val decoder = detection.charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        val lines = ArrayList<Line>()
        file.inputStream().use { stream ->
            var skip = detection.bomLength.toLong()
            while (skip > 0) {
                val skipped = stream.skip(skip)
                if (skipped <= 0) break
                skip -= skipped
            }
            val reader = BufferedReader(InputStreamReader(stream, decoder), 64 * 1024)
            var first = true
            while (true) {
                var raw = reader.readLine() ?: break
                if (first) {
                    raw = raw.removePrefix("\uFEFF")
                    first = false
                }
                val indented = raw.isNotEmpty() && (raw[0] == ' ' || raw[0] == '\t' || raw[0] == '\u3000')
                lines += Line(clean(raw), indented)
            }
        }
        return lines
    }

    private fun clean(raw: String): String {
        val text = raw.replace(CONTROL, "").replace(WHITESPACE, " ").trim()
        // Lines without any letter or digit ("*****", "======") are decoration, not speech.
        return if (text.none { it.isLetterOrDigit() }) "" else text
    }

    // ---------------------------------------------------------------- paragraphs

    /** One paragraph of the book; [heading] marks a chapter heading line. */
    private class Paragraph(val text: String, val heading: Boolean)

    private fun buildParagraphs(lines: List<Line>): List<Paragraph> {
        val headings = BooleanArray(lines.size) { ChapterHeadings.match(lines[it].text) != null }
        val result = ArrayList<Paragraph>()
        fun add(text: String, heading: Boolean) {
            if (heading) {
                result += Paragraph(ChapterHeadings.match(text) ?: text, true)
            } else {
                ParagraphChunker.splitLong(text).forEach { result += Paragraph(it, false) }
            }
        }
        if (!isHardWrapped(lines, headings)) {
            lines.forEachIndexed { i, line -> if (line.text.isNotEmpty()) add(line.text, headings[i]) }
            return result
        }
        val block = StringBuilder()
        fun flushBlock() {
            if (block.isNotEmpty()) add(block.toString(), false)
            block.setLength(0)
        }
        lines.forEachIndexed { i, line ->
            when {
                line.text.isEmpty() -> flushBlock()
                headings[i] -> {
                    flushBlock()
                    add(line.text, true)
                }
                else -> {
                    if (block.isNotEmpty() && !(isCjk(block.last()) && isCjk(line.text.first()))) block.append(' ')
                    block.append(line.text)
                }
            }
        }
        flushBlock()
        return result
    }

    /**
     * Hard-wrapped text: paragraphs separated by blank lines, most blocks spanning several lines,
     * few indented lines, and lines inside a block that mostly do not end a sentence.
     */
    private fun isHardWrapped(lines: List<Line>, headings: BooleanArray): Boolean {
        var blankLines = 0
        var textLines = 0
        var indented = 0
        var blocks = 0
        var multiLineBlocks = 0
        var innerLines = 0
        var innerLinesEndingSentence = 0
        var blockLength = 0
        for (i in lines.indices) {
            val line = lines[i]
            if (line.text.isEmpty() || headings[i]) {
                if (line.text.isEmpty()) blankLines++
                if (blockLength > 0) {
                    blocks++
                    if (blockLength > 1) multiLineBlocks++
                }
                blockLength = 0
                continue
            }
            textLines++
            if (line.indented) indented++
            val next = lines.getOrNull(i + 1)
            if (next != null && next.text.isNotEmpty() && !headings[i + 1]) {
                innerLines++
                if (line.text.last() in SENTENCE_END) innerLinesEndingSentence++
            }
            blockLength++
        }
        if (blockLength > 0) {
            blocks++
            if (blockLength > 1) multiLineBlocks++
        }
        if (blankLines == 0 || blocks == 0 || innerLines == 0) return false
        return multiLineBlocks * 10 >= blocks * 3 &&
            indented * 10 < textLines * 3 &&
            innerLinesEndingSentence * 2 < innerLines
    }

    // ---------------------------------------------------------------- chapters

    private class Draft(val title: String?, val paragraphs: MutableList<String>)

    private fun buildChapters(paragraphs: List<Paragraph>, bookTitle: String?): List<BookChapter> {
        if (paragraphs.none { it.heading }) {
            return ParagraphChunker.chunk(paragraphs.map { it.text }).mapIndexed { index, chunk ->
                BookChapter(index = index, href = "#$index", title = null, paragraphs = chunk)
            }
        }
        // Text before the first heading (title page, author, blurb) becomes a chapter named after the book.
        val drafts = mutableListOf<Draft>()
        var title: String? = bookTitle
        var body = mutableListOf<String>()
        var bodyCount = 0
        var isHeading = false
        fun finish() {
            when {
                body.isEmpty() -> Unit
                isHeading && bodyCount == 0 -> {
                    // A heading directly followed by another heading: a table of contents line, not a chapter.
                    val previous = drafts.lastOrNull()
                    if (previous != null) previous.paragraphs += body else drafts += Draft(bookTitle, body)
                }
                else -> drafts += Draft(title, body)
            }
        }
        for (paragraph in paragraphs) {
            if (paragraph.heading) {
                finish()
                title = paragraph.text
                body = mutableListOf(paragraph.text)
                bodyCount = 0
                isHeading = true
            } else {
                body += paragraph.text
                bodyCount++
            }
        }
        finish()
        return drafts.mapIndexed { index, draft ->
            BookChapter(index = index, href = "#$index", title = draft.title, paragraphs = draft.paragraphs)
        }
    }

    companion object {
        /** Plain text is held in memory as sentences; refuse files that could not reasonably fit. */
        const val MAX_FILE_SIZE = 100L * 1024 * 1024

        private val CONTROL = Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F\\uFFFD\\uFEFF]")
        private val WHITESPACE = Regex("[\\s\\u00A0\\u3000\\u200B]+")
        private const val SENTENCE_END = "。！？!?.…”\"』」;；:："

        private fun isCjk(c: Char) = c in '⺀'..'鿿' || c in '豈'..'﫿' || c in '＀'..'￯'

        /** `《三体》作者：刘慈欣.txt` -> (三体, 刘慈欣); `Moby Dick.txt` -> (Moby Dick, null). */
        fun titleFromFileName(fileName: String?): Pair<String?, String?> {
            val base = fileName?.substringAfterLast('/')?.let {
                if (it.contains('.')) it.substringBeforeLast('.') else it
            }?.trim()
            if (base.isNullOrEmpty()) return null to null
            val bracketed = Regex("《([^》]+)》").find(base)?.groupValues?.get(1)?.trim()
            val author = Regex("作者\\s*[：:]\\s*([^\\s（(【\\[]+)").find(base)?.groupValues?.get(1)?.trim()
            val title = bracketed ?: base.substringBefore("作者").trim().trimEnd('-', '_', ' ').ifEmpty { base }
            return title to author?.takeIf { it.isNotEmpty() }
        }
    }
}
