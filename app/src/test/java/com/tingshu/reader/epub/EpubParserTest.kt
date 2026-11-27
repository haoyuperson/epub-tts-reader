package com.tingshu.reader.epub

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.kxml2.io.KXmlParser
import org.xmlpull.v1.XmlPullParser

class EpubParserTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val parser = EpubParser {
        KXmlParser().apply { setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true) }
    }

    @Test
    fun parsesEpub2WithNcx() {
        val book = parser.parse(EpubFixtures.epub2(temp.root))

        assertEquals("四季随笔", book.metadata.title)
        assertEquals("张三", book.metadata.author)
        assertEquals("zh-CN", book.metadata.language)
        assertEquals(2, book.metadata.version)

        // The image-only cover page is not a chapter.
        assertEquals(2, book.chapters.size)
        assertEquals("OEBPS/text/chapter 1.xhtml", book.chapters[0].href)
        assertEquals("第一章 春天", book.chapters[0].title)
        assertEquals("第二章 夏天", book.chapters[1].title)

        assertEquals(
            listOf("第一章 春天", "春天来了，万物复苏。小草从地下探出头来！", "“你好吗？”他问道。我很好。"),
            book.chapters[0].paragraphs,
        )
        val chapter2 = book.chapters[1].paragraphs
        assertEquals(listOf("第二章 夏天", "夏天的雨说来就来……", "我们在树下躲雨；雨停了，又继续赶路。"), chapter2)
        assertFalse("script content must be skipped", chapter2.any { "不应读出" in it })

        // NCX with nesting; the cover entry maps to the first readable chapter.
        assertEquals(
            listOf(
                TocEntry("封面", 0, 0),
                TocEntry("第一章 春天", 0, 0),
                TocEntry("第一节 小草", 0, 1),
                TocEntry("第二章 夏天", 1, 0),
            ),
            book.toc,
        )

        val cover = assertNotNullCover(book)
        assertEquals("image/png", cover.mediaType)
        assertArrayEquals(EpubFixtures.PNG_BYTES, cover.bytes)
    }

    @Test
    fun parsesEpub3WithNav() {
        val book = parser.parse(EpubFixtures.epub3(temp.root))

        assertEquals("夏夜故事集", book.metadata.title)
        assertEquals("李四", book.metadata.author)
        assertEquals(3, book.metadata.version)

        // linear="no" documents are skipped.
        assertEquals(2, book.chapters.size)
        assertEquals("OEBPS/xhtml/c1.xhtml", book.chapters[0].href)
        assertTrue(book.chapters.none { chapter -> chapter.paragraphs.any { "注释" in it } })

        // Only the toc nav is used, not landmarks.
        assertEquals(
            listOf(
                TocEntry("第一章 春天", 0, 0),
                TocEntry("对话", 0, 1),
                TocEntry("第二章 夏天", 1, 0),
            ),
            book.toc,
        )

        val cover = assertNotNullCover(book)
        assertEquals("png", cover.fileExtension)
        assertArrayEquals(EpubFixtures.PNG_BYTES, cover.bytes)
    }

    @Test
    fun fallsBackToHeadingsWhenThereIsNoToc() {
        val file = EpubFixtures.writeZip(
            temp.newFile("notoc.epub"),
            linkedMapOf(
                "META-INF/container.xml" to """<?xml version="1.0"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
<rootfiles><rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>""".toByteArray(),
                "content.opf" to """<?xml version="1.0"?>
<package xmlns="http://www.idpf.org/2007/opf" version="2.0">
<metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>无目录</dc:title></metadata>
<manifest><item id="a" href="a.html" media-type="application/xhtml+xml"/></manifest>
<spine><itemref idref="a"/></spine>
</package>""".toByteArray(),
                "a.html" to "<html><body><h3>序言</h3><p>第一行<br/>第二行</p></body></html>".toByteArray(),
            ),
        )
        val book = parser.parse(file)
        assertEquals("序言", book.chapters.single().title)
        assertEquals(listOf("序言", "第一行\n第二行"), book.chapters.single().paragraphs)
        assertEquals(listOf(TocEntry("序言", 0, 0)), book.toc)
        assertEquals(null, book.cover)
    }

    @Test
    fun rejectsInvalidFiles() {
        val notZip = temp.newFile("bad.epub").apply { writeText("这不是压缩包") }
        assertThrowsParse { parser.parse(notZip) }

        val noContainer = EpubFixtures.writeZip(temp.newFile("empty.epub"), emptyMap())
        assertThrowsParse { parser.parse(noContainer) }
    }

    @Test
    fun resolvesRelativeAndEncodedPaths() {
        assertEquals("OEBPS/text/a b.xhtml", EpubParser.resolvePath("OEBPS", "text/a%20b.xhtml#frag"))
        assertEquals("OEBPS/images/c.png", EpubParser.resolvePath("OEBPS/text", "../images/c.png"))
        assertEquals("root.xhtml", EpubParser.resolvePath("", "./root.xhtml"))
        assertEquals("abs/x.xhtml", EpubParser.resolvePath("OEBPS", "/abs/x.xhtml"))
    }

    @Test
    fun extractorSplitsBlocksAndRemovesSpacesBetweenChineseCharacters() {
        val result = HtmlTextExtractor.extract(
            """<html><body><p>这是
               一段被换行的文字。</p><ul><li>第一项</li><li>Second item</li></ul></body></html>""",
        )
        assertEquals(listOf("这是一段被换行的文字。", "第一项", "Second item"), result.paragraphs)
    }

    private fun assertNotNullCover(book: ParsedBook): CoverImage {
        assertNotNull("cover expected", book.cover)
        return book.cover!!
    }

    private fun assertThrowsParse(block: () -> Unit) {
        try {
            block()
            fail("Expected BookParseException")
        } catch (_: BookParseException) {
        }
    }
}
