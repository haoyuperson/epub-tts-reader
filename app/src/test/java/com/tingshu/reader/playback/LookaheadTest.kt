package com.tingshu.reader.playback

import com.tingshu.reader.data.BookProgress
import com.tingshu.reader.data.ReadingPosition
import com.tingshu.reader.epub.BookContent
import com.tingshu.reader.epub.ChapterContent
import com.tingshu.reader.text.Sentence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LookaheadTest {

    @Test
    fun windowCrossesChapterBoundariesAndStopsAtTheEnd() {
        val progress = BookProgress(listOf(2, 0, 1))
        assertEquals(
            listOf(ReadingPosition(0, 1), ReadingPosition(2, 0)),
            Lookahead.window(progress, ReadingPosition(0, 1), 2),
        )
        assertEquals(
            listOf(ReadingPosition(0, 0), ReadingPosition(0, 1), ReadingPosition(2, 0)),
            Lookahead.window(progress, ReadingPosition(0, 0), 2),
        )
    }

    @Test
    fun gapsAreLongerAtParagraphAndChapterEndsAndShrinkWithSpeed() {
        val content = BookContent(
            title = "测试",
            chapters = listOf(
                ChapterContent("一", listOf(Sentence("第一句。", 0), Sentence("第二句。", 0), Sentence("第三句。", 1))),
            ),
            toc = emptyList(),
        )
        val sentence = Lookahead.gapAfterMs(content, ReadingPosition(0, 0), 1f)
        val paragraph = Lookahead.gapAfterMs(content, ReadingPosition(0, 1), 1f)
        val chapter = Lookahead.gapAfterMs(content, ReadingPosition(0, 2), 1f)
        assertTrue(sentence < paragraph && paragraph < chapter)
        assertEquals(sentence / 2, Lookahead.gapAfterMs(content, ReadingPosition(0, 0), 2f))
    }
}
