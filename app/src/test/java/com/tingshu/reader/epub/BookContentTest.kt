package com.tingshu.reader.epub

import com.tingshu.reader.data.ReadingPosition
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.kxml2.io.KXmlParser
import org.xmlpull.v1.XmlPullParser

class BookContentTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun splitsParsedChaptersIntoSentences() {
        val parser = EpubParser {
            KXmlParser().apply { setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true) }
        }
        val content = BookContent.from(parser.parse(EpubFixtures.epub3(temp.root)), "未命名") { "第${it + 1}章" }

        assertEquals("夏夜故事集", content.title)
        assertEquals(
            listOf("第一章 春天", "春天来了，万物复苏。", "小草从地下探出头来！", "“你好吗？”", "他问道。", "我很好。"),
            content.chapters[0].sentences.map { it.text },
        )
        assertEquals(listOf(0, 1, 1, 2, 2, 2), content.chapters[0].sentences.map { it.paragraphIndex })
        assertEquals(
            listOf("第二章 夏天", "夏天的雨说来就来……", "我们在树下躲雨；", "雨停了，又继续赶路。"),
            content.chapters[1].sentences.map { it.text },
        )
        assertEquals(10, content.progress.totalSentences)
        assertEquals(ReadingPosition(1, 0), content.progress.next(ReadingPosition(0, 5)))
        assertEquals("我很好。", content.sentence(0, 5)?.text)
    }
}
