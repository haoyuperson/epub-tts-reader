package com.tingshu.reader.book.txt

/**
 * Recognises chapter heading lines in plain-text books.
 *
 * Chinese: 第X章 / 回 / 卷 / 节 / 篇 / 部 / 集 / 幕 with Chinese (一二三…十百千, 两, 〇, 壹贰叁…) or
 * Arabic (also full-width) numerals, optionally prefixed with 正文; 卷X; 序章, 序言, 楔子, 引子, 前言,
 * 尾声, 后记, 番外, 终章 and similar special sections.
 * English: "Chapter 12", "CHAPTER IV", "Chapter One", "Part 2", "Book III", "Prologue", "Epilogue" …
 *
 * A heading must be a short line of its own, and lines that read like prose (containing a full
 * stop, or a comma right after a number glued to the text, as in "第三节课上，…") are rejected.
 */
object ChapterHeadings {

    private const val MAX_LENGTH = 40
    private const val MAX_ENGLISH_LENGTH = 60
    private val whitespace = Regex("[\\s\\u3000]+")
    private const val CN_NUM = "0-9０-９零〇一二两三四五六七八九十百千万壹贰贰叁肆伍陆柒捌玖拾佰仟"
    private const val SEPARATOR = "\\s\\u3000:：、.．·・,，\\-—_|（(【\\[「『"

    private val chineseNumbered = Regex(
        "^(?:正文\\s*)?(?:第[$CN_NUM]{1,9}[章回卷节節篇部集幕话話]|卷[$CN_NUM]{1,6}(?=[$SEPARATOR]|$))(.*)$",
    )
    private val chineseSpecial = Regex(
        "^(?:序章|序言|序幕|序|楔子|引子|引言|前言|自序|尾声|尾聲|后记|後記|终章|終章|大结局|大結局|" +
            "完本感言|番外(?:篇)?[$CN_NUM]*|附录|附錄)(?=[$SEPARATOR]|$)(.*)$",
    )
    private const val EN_NUM = "(?:\\d{1,4}|[IVXLCDM]{1,8}|one|two|three|four|five|six|seven|eight|nine|ten|" +
        "eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty)" +
        "(?:[- ](?:one|two|three|four|five|six|seven|eight|nine))?"
    private val englishNumbered = Regex(
        "^(?:chapter|chap\\.|part|book)\\s+$EN_NUM(?=$|[\\s:.\\-—])(.*)$",
        RegexOption.IGNORE_CASE,
    )
    private val englishSpecial = Regex(
        "^(?:prologue|epilogue|preface|foreword|afterword|introduction|interlude)(?=$|[\\s:.\\-—])(.*)$",
        RegexOption.IGNORE_CASE,
    )

    /** Returns the normalised heading if [line] (already trimmed) is a chapter heading, else null. */
    fun match(line: String): String? {
        if (line.isEmpty() || line.length > MAX_ENGLISH_LENGTH) return null
        if ('。' in line) return null
        val normalized = line.replace(whitespace, " ")
        if (line.length <= MAX_LENGTH) chineseHeading(normalized)?.let { return it }
        englishNumbered.find(normalized)?.let { return normalized }
        englishSpecial.find(normalized)?.let { m ->
            if (m.groupValues[1].trim().length > 40) return null
            return normalized
        }
        return null
    }

    private fun chineseHeading(normalized: String): String? {
        chineseNumbered.find(normalized)?.let { m ->
            val rest = m.groupValues[1]
            // Title glued to the number ("第一章风起") is fine, glued prose with a comma is not.
            val separated = rest.isEmpty() || rest[0] in SEPARATOR_CHARS
            if (!separated && ('，' in rest || ',' in rest || rest.length > 25)) return null
            return normalized
        }
        chineseSpecial.find(normalized)?.let { m ->
            if (m.groupValues[1].length > 30) return null
            return normalized
        }
        return null
    }

    private val SEPARATOR_CHARS = " \u3000:：、.．·・,，-—_|（(【[「『"
}
