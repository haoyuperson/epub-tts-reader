package com.tingshu.reader.book.txt

import com.tingshu.reader.book.BookFormat
import com.tingshu.reader.book.BookParser
import com.tingshu.reader.book.ParagraphChunker
import com.tingshu.reader.book.TextEncodingDetector
import com.tingshu.reader.epub.BookContent
import com.tingshu.reader.epub.BookParseException
import com.tingshu.reader.epub.EpubFixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.Charset

class TxtParserTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val parser = TxtParser()

    private val simplified = listOf(
        "斗转星移",
        "作者：李四",
        "",
        "第一章 少年",
        "　　春天来了，万物复苏。小草从地下探出头来！",
        "　　“你好吗？”他问道。我很好。",
        "",
        "第二章　出发",
        "　　夏天的雨说来就来……我们在树下躲雨；雨停了，又继续赶路。",
        "第十二回 智取生辰纲",
        "　　晁盖等人扮作贩枣的客商，在黄泥岗上等候。",
        "尾声",
        "　　故事到这里就结束了。",
    ).joinToString("\r\n")

    private val traditional = listOf(
        "第一章 開始",
        "　　這是一個關於學習與愛的故事。我們從這裡開始說起。",
        "第二章 結束",
        "　　時間過得很快，他們終於見面了。後來的事，誰也說不清楚。",
    ).joinToString("\n")

    private fun write(name: String, text: String, charset: Charset, bom: ByteArray = ByteArray(0)): File =
        File(temp.root, name).apply { writeBytes(bom + text.toByteArray(charset)) }

    private fun assertSimplifiedBook(file: File) {
        val book = parser.parse(file, "斗转星移.txt")
        assertEquals("斗转星移", book.metadata.title)
        assertEquals(listOf("斗转星移", "第一章 少年", "第二章 出发", "第十二回 智取生辰纲", "尾声"), book.chapters.map { it.title })
        assertEquals(listOf("斗转星移", "作者：李四"), book.chapters[0].paragraphs)
        assertEquals(
            listOf("第一章 少年", "春天来了，万物复苏。小草从地下探出头来！", "“你好吗？”他问道。我很好。"),
            book.chapters[1].paragraphs,
        )
        assertEquals("第二章 出发", book.chapters[2].paragraphs[0])
        assertEquals(listOf("尾声", "故事到这里就结束了。"), book.chapters[4].paragraphs)
        assertEquals(book.chapters.map { it.title }, book.toc.map { it.title })
        assertEquals((0..4).toList(), book.toc.map { it.chapterIndex })
    }

    @Test
    fun utf8WithoutBom() = assertSimplifiedBook(write("a.txt", simplified, Charsets.UTF_8))

    @Test
    fun utf8WithBom() {
        val file = write("a.txt", simplified, Charsets.UTF_8, byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
        assertEquals(3, TextEncodingDetector.detect(file).bomLength)
        assertSimplifiedBook(file)
    }

    @Test
    fun gbk() {
        val file = write("a.txt", simplified, Charset.forName("GBK"))
        assertEquals("GB18030", TextEncodingDetector.detect(file).charset.name())
        assertSimplifiedBook(file)
    }

    @Test
    fun gb18030() = assertSimplifiedBook(write("a.txt", simplified, Charset.forName("GB18030")))

    @Test
    fun utf16LittleEndianWithBom() {
        val file = write("a.txt", simplified, Charsets.UTF_16LE, byteArrayOf(0xFF.toByte(), 0xFE.toByte()))
        assertEquals(Charsets.UTF_16LE, TextEncodingDetector.detect(file).charset)
        assertSimplifiedBook(file)
    }

    @Test
    fun utf16BigEndianWithBom() = assertSimplifiedBook(
        write("a.txt", simplified, Charsets.UTF_16BE, byteArrayOf(0xFE.toByte(), 0xFF.toByte())),
    )

    @Test
    fun utf16WithoutBom() {
        for (charset in listOf(Charsets.UTF_16LE, Charsets.UTF_16BE)) {
            val file = write("a.txt", simplified, charset)
            assertEquals(charset, TextEncodingDetector.detect(file).charset)
            assertSimplifiedBook(file)
        }
    }

    @Test
    fun big5() {
        val file = write("b.txt", traditional, Charset.forName("Big5"))
        assertEquals(TextEncodingDetector.BIG5, TextEncodingDetector.detect(file).charset)
        val book = parser.parse(file, "故事.txt")
        assertEquals(listOf("第一章 開始", "第二章 結束"), book.chapters.map { it.title })
        assertEquals("這是一個關於學習與愛的故事。我們從這裡開始說起。", book.chapters[0].paragraphs[1])
    }

    @Test
    fun traditionalTextInGbkIsNotMistakenForBig5() {
        val file = write("b.txt", traditional, Charset.forName("GBK"))
        assertEquals("GB18030", TextEncodingDetector.detect(file).charset.name())
        assertEquals("第二章 結束", parser.parse(file).chapters[1].title)
    }

    @Test
    fun latinTextInWindows1252() {
        val file = write("c.txt", "Chapter 1\nA café in Zürich.\nChapter 2\nThe end.", Charset.forName("windows-1252"))
        assertEquals(TextEncodingDetector.WINDOWS_1252, TextEncodingDetector.detect(file).charset)
        assertEquals("A café in Zürich.", parser.parse(file).chapters[0].paragraphs[1])
    }

    @Test
    fun tableOfContentsLinesAreNotChapters() {
        val text = listOf(
            "目录", "第一章 风起", "第二章 云涌", "第三章 雷动",
            "第一章 风起", "风从山那边吹来。",
            "第二章 云涌", "云层越来越厚。",
            "第三章 雷动", "一声惊雷。",
        ).joinToString("\n")
        val book = parser.parse(write("t.txt", text, Charsets.UTF_8), "风云.txt")
        assertEquals(listOf("风云", "第一章 风起", "第二章 云涌", "第三章 雷动"), book.chapters.map { it.title })
        assertEquals(listOf("目录", "第一章 风起", "第二章 云涌", "第三章 雷动"), book.chapters[0].paragraphs)
    }

    @Test
    fun englishHeadingsAndHardWrappedParagraphs() {
        val text = """
            PROLOGUE

            It was a dark and stormy night; the rain fell in torrents, except at
            occasional intervals, when it was checked by a violent gust of wind
            which swept up the streets.

            CHAPTER I. The Beginning

            Call me Ishmael. Some years ago, never mind how long precisely, having
            little or no money in my purse, I thought I would sail about a little
            and see the watery part of the world.

            It is a way I have of driving off the spleen, and regulating the
            circulation.

            Chapter 2: Onwards

            Whenever I find myself growing grim about the mouth, I account it high
            time to get to sea as soon as I can.
        """.trimIndent()
        val book = parser.parse(write("e.txt", text, Charsets.UTF_8), "Moby Dick.txt")
        assertEquals("Moby Dick", book.metadata.title)
        assertEquals(listOf("PROLOGUE", "CHAPTER I. The Beginning", "Chapter 2: Onwards"), book.chapters.map { it.title })
        assertEquals(
            listOf(
                "CHAPTER I. The Beginning",
                "Call me Ishmael. Some years ago, never mind how long precisely, having little or no money in my purse, " +
                    "I thought I would sail about a little and see the watery part of the world.",
                "It is a way I have of driving off the spleen, and regulating the circulation.",
            ),
            book.chapters[1].paragraphs,
        )
    }

    @Test
    fun withoutHeadingsTextIsChunkedAtParagraphBoundaries() {
        val paragraphs = (1..400).map { i -> "这是第${i}段。" + "天气很好，我们去公园散步，看见了许多花。".repeat(5) }
        val book = parser.parse(write("n.txt", paragraphs.joinToString("\n"), Charsets.UTF_8), "随笔.txt")

        assertTrue("expected several chunks, got ${book.chapters.size}", book.chapters.size in 3..10)
        assertEquals(paragraphs, book.chapters.flatMap { it.paragraphs })
        book.chapters.dropLast(1).forEach { chapter ->
            assertTrue(chapter.paragraphs.sumOf { it.length } >= ParagraphChunker.CHAPTER_TARGET_CHARS)
        }
        book.chapters.forEach { assertNull(it.title) }
        // Untitled chunks get the app's fallback chapter names.
        val content = BookContent.from(book, "随笔") { "第 ${it + 1} 章" }
        assertEquals("第 2 章", content.chapters[1].title)
    }

    @Test
    fun singleHugeLineIsSplitIntoParagraphs() {
        val text = "很长的一句话，没有换行。".repeat(2_000)
        val book = parser.parse(write("h.txt", text, Charsets.UTF_8))
        val all = book.chapters.flatMap { it.paragraphs }
        assertTrue(all.all { it.length <= ParagraphChunker.MAX_PARAGRAPH_CHARS })
        assertEquals(text, all.joinToString(""))
        assertTrue(book.chapters.size > 1)
    }

    @Test
    fun multiMegabyteFileParsesQuickly() {
        val chapter = (1..200).joinToString("\n") { "　　他走在长长的街道上，心里想着很多事情，一直走到了天黑。" }
        val text = (1..400).joinToString("\n") { "第${it}章 第${it}天\n$chapter" }
        val file = write("big.txt", text, Charset.forName("GBK"))
        assertTrue(file.length() > 4_000_000)
        val start = System.nanoTime()
        val book = parser.parse(file, "big.txt")
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertEquals(400, book.chapters.size)
        assertEquals(201, book.chapters[399].paragraphs.size)
        assertTrue("parsing took $elapsedMs ms", elapsedMs < 15_000)
    }

    @Test
    fun emptyFileIsRejected() {
        val file = temp.newFile("empty.txt")
        try {
            BookParser().parse(file, "empty.txt")
            fail("empty file must be rejected")
        } catch (e: BookParseException) {
            assertEquals(BookParseException.Reason.INVALID, e.reason)
        }
    }

    @Test
    fun titleAndAuthorFromFileName() {
        assertEquals("三体" to "刘慈欣", TxtParser.titleFromFileName("《三体》作者：刘慈欣.txt"))
        assertEquals("三体" to null, TxtParser.titleFromFileName("三体.txt"))
        assertEquals("Mr. Smith" to null, TxtParser.titleFromFileName("Mr. Smith.txt"))
        assertEquals(null to null, TxtParser.titleFromFileName(null))
    }

    @Test
    fun formatDetection() {
        val txt = write("x.bin", simplified, Charset.forName("GBK"))
        assertEquals(BookFormat.TXT, BookParser.detect(txt, "x.bin"))
        assertEquals(BookFormat.TXT, BookParser.detect(write("y", simplified, Charsets.UTF_16LE), null))
        assertEquals(BookFormat.EPUB, BookParser.detect(EpubFixtures.epub2(temp.root), "book.octet-stream"))

        val binary = File(temp.root, "image.png").apply { writeBytes(ByteArray(512) { (it % 7).toByte() }) }
        try {
            BookParser.detect(binary, "image.png")
            fail("binary file must be rejected")
        } catch (e: BookParseException) {
            assertEquals(BookParseException.Reason.UNSUPPORTED_FORMAT, e.reason)
        }
        try {
            BookParser.detect(txt, "fake.mobi")
            fail("a .mobi that is not a PalmDB file must be rejected")
        } catch (e: BookParseException) {
            assertEquals(BookParseException.Reason.INVALID, e.reason)
        }
    }
}
