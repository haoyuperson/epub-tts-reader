package com.tingshu.reader.text

/**
 * Splits paragraphs into sentences suitable for speech synthesis and highlighting.
 *
 * Rules:
 * - Chinese terminators `。！？；` and ellipses (`…`, `……`, `...`) end a sentence; a line break
 *   is always a hard break.
 * - English `.` `!` `?` end a sentence when followed by whitespace or the end of the text, except
 *   after common abbreviations ("Mr.", "e.g.") and inside numbers ("3.14").
 * - Closing quotes and brackets directly after a terminator stay with the sentence they close.
 * - Sentences longer than [maxLength] are cut again after `，、,：:` (and as a last resort at
 *   spaces or at a fixed length) so the engine never receives an overly long input.
 * - Fragments without any letter or digit (e.g. a lone `”` or `* * *`) are attached to the previous
 *   sentence or dropped.
 *
 * The output is deterministic for a given input: reading positions are stored as sentence
 * indexes, so changing these rules shifts saved positions.
 */
object SentenceSplitter {

    const val DEFAULT_MAX_LENGTH = 60

    private const val CJK_TERMINATORS = "。！？；!?｡"
    private const val CLOSERS = "”’\"'」』）)】》〉]｝}〕〗"
    private const val SOFT_BREAKS = "，、,：:;"
    private val abbreviations = setOf(
        "mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st", "vs", "etc", "e.g", "i.e", "no", "fig",
        "inc", "ltd", "co", "mt", "jan", "feb", "mar", "apr", "jun", "jul", "aug", "sep", "sept",
        "oct", "nov", "dec", "u.s", "a.m", "p.m",
    )

    fun splitParagraphs(paragraphs: List<String>, maxLength: Int = DEFAULT_MAX_LENGTH): List<Sentence> =
        paragraphs.flatMapIndexed { index, paragraph ->
            split(paragraph, maxLength).map { Sentence(it, index) }
        }

    fun split(text: String, maxLength: Int = DEFAULT_MAX_LENGTH): List<String> {
        require(maxLength >= 8) { "maxLength too small" }
        val result = mutableListOf<String>()
        for (line in text.split('\n', '\r')) {
            for (sentence in splitLine(line)) {
                for (piece in splitLong(sentence, maxLength)) {
                    appendPiece(result, piece)
                }
            }
        }
        return result
    }

    private fun appendPiece(result: MutableList<String>, piece: String) {
        val trimmed = piece.trim()
        if (trimmed.isEmpty()) return
        if (trimmed.none { it.isLetterOrDigit() }) {
            // Punctuation-only fragment: keep it with the previous sentence if there is one.
            if (result.isNotEmpty()) result[result.lastIndex] = result.last() + trimmed
            return
        }
        result += trimmed
    }

    /** Splits one line at sentence terminators. */
    private fun splitLine(line: String): List<String> {
        val sentences = mutableListOf<String>()
        val current = StringBuilder()
        var i = 0
        val n = line.length
        while (i < n) {
            val c = line[i]
            current.append(c)
            var boundary = false
            when {
                c in CJK_TERMINATORS || c == '…' || c == '⋯' -> {
                    // Swallow runs such as "！？", "……" or "。。".
                    while (i + 1 < n && (line[i + 1] in CJK_TERMINATORS || line[i + 1] == '…' || line[i + 1] == '⋯')) {
                        i++
                        current.append(line[i])
                    }
                    boundary = true
                }
                c == '.' -> boundary = isEnglishPeriodBoundary(line, i, current)
                    .also { end ->
                        if (end) {
                            while (i + 1 < n && line[i + 1] == '.') {
                                i++
                                current.append(line[i])
                            }
                        }
                    }
            }
            if (boundary) {
                while (i + 1 < n && line[i + 1] in CLOSERS) {
                    i++
                    current.append(line[i])
                }
                sentences += current.toString()
                current.setLength(0)
            }
            i++
        }
        if (current.isNotBlank()) sentences += current.toString()
        return sentences
    }

    private fun isEnglishPeriodBoundary(line: String, index: Int, current: StringBuilder): Boolean {
        // "..." ellipsis
        if (index + 1 < line.length && line[index + 1] == '.') return true
        val next = line.getOrNull(index + 1)
        val prev = line.getOrNull(index - 1)
        // Decimal numbers and version strings: 3.14, v1.2
        if (prev != null && prev.isDigit() && next != null && next.isDigit()) return false
        // A period glued to a following letter (URLs, "e.g") is not a boundary.
        if (next != null && !next.isWhitespace() && next !in CLOSERS && !isCjk(next)) return false
        val word = current.dropLast(1).toString().takeLastWhile { it.isLetter() || it == '.' }.lowercase()
        if (word in abbreviations) return false
        // Single capital letter initials: "J. K. Rowling"
        if (word.length == 1 && prev != null && prev.isUpperCase()) return false
        return true
    }

    private fun isCjk(c: Char): Boolean = c in '⺀'..'鿿' || c in '豈'..'﫿' || c in '＀'..'￯'

    /** Cuts an overly long sentence at soft breaks, then at spaces, then hard. */
    private fun splitLong(sentence: String, maxLength: Int): List<String> {
        if (sentence.trim().length <= maxLength) return listOf(sentence)
        // Split into clauses that end with a soft break character.
        val clauses = mutableListOf<String>()
        val current = StringBuilder()
        for ((i, c) in sentence.withIndex()) {
            current.append(c)
            val nextIsCloser = sentence.getOrNull(i + 1)?.let { it in CLOSERS } == true
            if (c in SOFT_BREAKS && !nextIsCloser && !(c == ',' && isDigitAround(sentence, i))) {
                clauses += current.toString()
                current.setLength(0)
            }
        }
        if (current.isNotEmpty()) clauses += current.toString()

        // Greedily pack clauses up to maxLength.
        val packed = mutableListOf<String>()
        val buffer = StringBuilder()
        for (clause in clauses) {
            if (buffer.isNotEmpty() && buffer.length + clause.length > maxLength) {
                packed += buffer.toString()
                buffer.setLength(0)
            }
            buffer.append(clause)
        }
        if (buffer.isNotEmpty()) packed += buffer.toString()

        // Anything still too long (no punctuation at all) is cut at spaces or hard.
        val hardLimit = maxLength * 2
        return packed.flatMap { if (it.length <= hardLimit) listOf(it) else hardCut(it, maxLength) }
    }

    private fun isDigitAround(s: String, i: Int): Boolean =
        s.getOrNull(i - 1)?.isDigit() == true && s.getOrNull(i + 1)?.isDigit() == true

    private fun hardCut(text: String, maxLength: Int): List<String> {
        val pieces = mutableListOf<String>()
        var rest = text
        while (rest.length > maxLength) {
            val window = rest.substring(0, maxLength)
            val space = window.lastIndexOf(' ')
            val cut = if (space > maxLength / 2) space + 1 else maxLength
            pieces += rest.substring(0, cut)
            rest = rest.substring(cut)
        }
        if (rest.isNotEmpty()) pieces += rest
        return pieces
    }
}

/** One spoken unit. [paragraphIndex] lets the reader re-assemble sentences into paragraphs. */
data class Sentence(val text: String, val paragraphIndex: Int)
