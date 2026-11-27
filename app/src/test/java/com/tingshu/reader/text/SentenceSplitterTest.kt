package com.tingshu.reader.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SentenceSplitterTest {

    private fun split(text: String, max: Int = SentenceSplitter.DEFAULT_MAX_LENGTH) =
        SentenceSplitter.split(text, max)

    @Test
    fun splitsOnChineseTerminators() {
        assertEquals(
            listOf("春天来了。", "你去哪里？", "快跑！", "前面有人；", "后面也有人。"),
            split("春天来了。你去哪里？快跑！前面有人；后面也有人。"),
        )
    }

    @Test
    fun keepsEllipsisAndRepeatedTerminatorsTogether() {
        assertEquals(listOf("他沉默了……", "真的吗？！", "好吧。"), split("他沉默了……真的吗？！好吧。"))
        assertEquals(listOf("等等...", "好。"), split("等等...好。"))
    }

    @Test
    fun attachesClosingQuotesAndBrackets() {
        assertEquals(
            listOf("“你好吗？”", "他问道。", "（这是旁白。）", "「走吧。」", "她说。"),
            split("“你好吗？”他问道。（这是旁白。）「走吧。」她说。"),
        )
    }

    @Test
    fun lineBreaksAreHardBreaks() {
        assertEquals(listOf("第一行", "第二行"), split("第一行\n第二行"))
    }

    @Test
    fun splitsEnglishButNotAbbreviationsOrNumbers() {
        assertEquals(
            listOf("Mr. Smith paid 3.50 dollars.", "Was it worth it?", "Yes!"),
            split("Mr. Smith paid 3.50 dollars. Was it worth it? Yes!"),
        )
        assertEquals(listOf("See e.g. the docs at example.com today."), split("See e.g. the docs at example.com today."))
        assertEquals(listOf("He said \"Go.\"", "Then left."), split("He said \"Go.\" Then left."))
    }

    @Test
    fun mixedChineseAndEnglish() {
        assertEquals(listOf("我喜欢读 Harry Potter。", "It is great.", "你呢？"), split("我喜欢读 Harry Potter。It is great. 你呢？"))
    }

    @Test
    fun longSentencesAreCutAtCommas() {
        val long = "这是一个非常非常长的句子，它包含了很多很多的内容，还有更多更多的修饰成分，" +
            "以及一些顿号分隔的词语、比如苹果、香蕉、橘子，最后才终于结束。"
        val pieces = split(long, max = 20)
        assertTrue(pieces.size > 1)
        assertTrue(pieces.all { it.length <= 40 })
        assertEquals(long, pieces.joinToString(""))
        // Cuts happen right after a soft break.
        pieces.dropLast(1).forEach { assertTrue(it, it.last() in "，、") }
    }

    @Test
    fun textWithoutPunctuationIsHardCut() {
        val text = "字".repeat(130)
        val pieces = split(text, max = 50)
        assertEquals(listOf(50, 50, 30), pieces.map { it.length })
    }

    @Test
    fun dropsPunctuationOnlyFragmentsAndBlanks() {
        assertEquals(listOf("结束。”"), split("结束。 ”"))
        assertEquals(emptyList<String>(), split("* * *"))
        assertEquals(emptyList<String>(), split("   \n  "))
    }

    @Test
    fun splitParagraphsKeepsParagraphIndexes() {
        val sentences = SentenceSplitter.splitParagraphs(listOf("一。二。", "三！"))
        assertEquals(
            listOf(Sentence("一。", 0), Sentence("二。", 0), Sentence("三！", 1)),
            sentences,
        )
    }
}
