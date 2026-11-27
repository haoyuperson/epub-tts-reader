package com.tingshu.reader.book

/**
 * Size-based fallbacks for text without usable structure: splitting oversized paragraphs and
 * grouping paragraphs into chapters of a manageable length.
 */
object ParagraphChunker {

    /** Target chapter length for books without any detectable chapter structure (characters). */
    const val CHAPTER_TARGET_CHARS = 6_000

    /** Paragraphs longer than this are cut, preferably after a sentence terminator. */
    const val MAX_PARAGRAPH_CHARS = 2_000

    private const val TERMINATORS = "。！？!?…；;"

    /** Groups [paragraphs] into chunks of roughly [targetChars], only cutting between paragraphs. */
    fun chunk(paragraphs: List<String>, targetChars: Int = CHAPTER_TARGET_CHARS): List<List<String>> {
        val chunks = mutableListOf<List<String>>()
        var current = mutableListOf<String>()
        var length = 0
        for (paragraph in paragraphs) {
            current += paragraph
            length += paragraph.length
            if (length >= targetChars) {
                chunks += current
                current = mutableListOf()
                length = 0
            }
        }
        if (current.isNotEmpty()) {
            // A short tail is merged into the previous chunk rather than becoming its own chapter.
            if (chunks.isNotEmpty() && length < targetChars / 4) {
                chunks[chunks.lastIndex] = chunks.last() + current
            } else {
                chunks += current
            }
        }
        return chunks
    }

    /** Cuts [paragraph] into pieces of at most [maxChars], preferably after a sentence terminator. */
    fun splitLong(paragraph: String, maxChars: Int = MAX_PARAGRAPH_CHARS): List<String> {
        if (paragraph.length <= maxChars) return listOf(paragraph)
        val pieces = mutableListOf<String>()
        var start = 0
        while (paragraph.length - start > maxChars) {
            val limit = start + maxChars
            var cut = -1
            // Search backwards from the limit, but not further back than half the window.
            var i = limit - 1
            while (i > start + maxChars / 2) {
                val c = paragraph[i]
                if (c in TERMINATORS || c == '\n' || (c == '.' && i + 1 < paragraph.length && paragraph[i + 1] == ' ')) {
                    cut = i + 1
                    break
                }
                i--
            }
            if (cut < 0) {
                cut = paragraph.lastIndexOf(' ', limit).takeIf { it > start + maxChars / 2 } ?: limit
                // Never cut between the halves of a surrogate pair.
                if (cut < paragraph.length && paragraph[cut].isLowSurrogate()) cut--
            }
            paragraph.substring(start, cut).trim().takeIf { it.isNotEmpty() }?.let { pieces += it }
            start = cut
        }
        paragraph.substring(start).trim().takeIf { it.isNotEmpty() }?.let { pieces += it }
        return pieces
    }
}
