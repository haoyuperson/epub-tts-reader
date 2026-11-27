package com.tingshu.reader.book.mobi

import com.tingshu.reader.book.BookFormat
import com.tingshu.reader.book.BookParser
import com.tingshu.reader.epub.BookParseException
import com.tingshu.reader.epub.TocEntry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MobiParserTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val parser = MobiParser()

    /** Long enough to span several 4 KB text records, so multi-byte characters cross record boundaries. */
    private val filler = (1..60).joinToString("") { "<p>第${it}段：春天来了，万物复苏，小草从地下探出头来，燕子从南方飞回来了。</p>" }

    private val pagebreakHtml = "<html><head><guide></guide></head><body>" +
        "<h1>第一章 春天</h1><p>春天来了，万物复苏。</p><p>“你好吗？”他问道。</p>$filler" +
        "<mbp:pagebreak/>" +
        "<h2>第二章 夏天</h2><p>夏天的雨说来就来……</p><script>不应读出</script>" +
        "<mbp:pagebreak />" +
        "<p height=\"1em\"> </p>" + // a page with no text is not a chapter
        "<mbp:pagebreak/>" +
        "<h2>第三章 秋天</h2><p>秋天的的确确很美。</p>" +
        "</body></html>"

    private fun write(options: MobiFixtures.Options, name: String = "book.mobi") =
        MobiFixtures.write(temp.root, name, options)

    @Test
    fun parsesUncompressedMobiWithExthAndPageBreaks() {
        val file = write(
            MobiFixtures.Options(
                html = pagebreakHtml,
                title = "四季随笔",
                author = "张三",
                cover = MobiFixtures.JPEG_BYTES,
            ),
        )
        val book = parser.parse(file)

        assertEquals("四季随笔", book.metadata.title)
        assertEquals("张三", book.metadata.author)
        assertEquals("zh", book.metadata.language)
        assertEquals(6, book.metadata.version)
        assertEquals(listOf("第一章 春天", "第二章 夏天", "第三章 秋天"), book.chapters.map { it.title })
        assertEquals(listOf("第一章 春天", "春天来了，万物复苏。", "“你好吗？”他问道。"), book.chapters[0].paragraphs.take(3))
        assertEquals(63, book.chapters[0].paragraphs.size)
        assertEquals("第60段：春天来了，万物复苏，小草从地下探出头来，燕子从南方飞回来了。", book.chapters[0].paragraphs.last())
        assertEquals(listOf("第二章 夏天", "夏天的雨说来就来……"), book.chapters[1].paragraphs)
        assertEquals(listOf("第三章 秋天", "秋天的的确确很美。"), book.chapters[2].paragraphs)
        assertEquals(
            listOf(TocEntry("第一章 春天", 0, 0), TocEntry("第二章 夏天", 1, 0), TocEntry("第三章 秋天", 2, 0)),
            book.toc,
        )
        assertNotNull(book.cover)
        val cover = book.cover!!
        assertEquals("image/jpeg", cover.mediaType)
        assertArrayEquals(MobiFixtures.JPEG_BYTES, cover.bytes)
    }

    @Test
    fun palmDocCompressedTextWithTrailingEntriesMatchesUncompressed() {
        val plain = parser.parse(write(MobiFixtures.Options(html = pagebreakHtml), "plain.mobi"))
        for (flags in listOf(0, 1, 2, 3)) {
            val file = write(
                MobiFixtures.Options(html = pagebreakHtml, compression = MobiFixtures.PALMDOC, extraFlags = flags),
                "palmdoc-$flags.mobi",
            )
            assertTrue("fixture must actually be compressed", file.length() < pagebreakHtml.toByteArray().size)
            val book = parser.parse(file)
            assertEquals("flags $flags", plain.chapters, book.chapters)
        }
    }

    @Test
    fun huffCdicCompressedTextIsDecoded() {
        val plain = parser.parse(write(MobiFixtures.Options(html = pagebreakHtml), "plain.mobi"))
        val book = parser.parse(
            write(MobiFixtures.Options(html = pagebreakHtml, compression = MobiFixtures.HUFF_CDIC, extraFlags = 3), "huff.mobi"),
        )
        assertEquals(plain.chapters, book.chapters)
    }

    @Test
    fun titleFallsBackToFullNameAndCp1252IsDecoded() {
        val html = "<html><body><h1>Chapter 1</h1><p>A café — naïve “quotes”.</p>" +
            "<mbp:pagebreak/><h1>Chapter 2</h1><p>The end of the story, the end of the story.</p></body></html>"
        val book = parser.parse(
            write(
                MobiFixtures.Options(
                    html = html,
                    encoding = 1252,
                    compression = MobiFixtures.PALMDOC,
                    fullName = "Café Stories",
                    author = "Jane Doe",
                ),
            ),
        )
        assertEquals("Café Stories", book.metadata.title)
        assertEquals("Jane Doe", book.metadata.author)
        assertEquals(listOf("Chapter 1", "A café — naïve “quotes”."), book.chapters[0].paragraphs)
        assertEquals("Chapter 2", book.chapters[1].title)
        assertNull(book.cover)
    }

    @Test
    fun withoutPageBreaksChaptersFollowFileposTableOfContents() {
        // Offsets are written as fixed-width placeholders and filled in once the positions are known.
        val template = "<html><head><guide><reference type=\"toc\" title=\"目录\" filepos=@@@@@@@@@@ /></guide></head><body>" +
            "<p>目录</p>" +
            "<p><a filepos=##########>楔子</a></p>" +
            "<p><a filepos=$$$$$$$$$$>第一回 风雪山神庙</a></p>" +
            "<p><a filepos=%%%%%%%%%%>第二回 智取生辰纲</a></p>" +
            "<div><p>夜里下起了大雪，四下一片寂静。</p></div>" +
            "<div><b>第一回</b><p>林冲踏着雪，往山神庙走去。</p></div>" +
            "<div><b>第二回</b><p>晁盖等人扮作贩枣的客商。</p></div>" +
            "</body></html>"
        fun offsetOf(marker: String) = template.toByteArray().let { bytes ->
            String(bytes, Charsets.ISO_8859_1).indexOf(String(marker.toByteArray(), Charsets.ISO_8859_1))
        }
        val tocPos = offsetOf("<p>目录</p>")
        val p0 = offsetOf("<div><p>夜里")
        val p1 = offsetOf("<div><b>第一回")
        val p2 = offsetOf("<div><b>第二回")
        val html = template
            .replace("@@@@@@@@@@", "%010d".format(tocPos))
            .replace("##########", "%010d".format(p0))
            .replace("$$$$$$$$$$", "%010d".format(p1))
            .replace("%%%%%%%%%%", "%010d".format(p2))
        val book = parser.parse(write(MobiFixtures.Options(html = html, compression = MobiFixtures.PALMDOC)))

        assertEquals(listOf("楔子", "第一回 风雪山神庙", "第二回 智取生辰纲"), book.toc.map { it.title })
        // The table of contents page itself is the first chapter; each entry starts a chapter.
        assertEquals(listOf(1, 2, 3), book.toc.map { it.chapterIndex })
        assertEquals(listOf("夜里下起了大雪，四下一片寂静。"), book.chapters[1].paragraphs)
        assertEquals("第一回 风雪山神庙", book.chapters[2].title)
        assertEquals(listOf("第二回", "晁盖等人扮作贩枣的客商。"), book.chapters[3].paragraphs)
    }

    @Test
    fun kf8OnlyBookIsSplitAtFileBoundariesAndIgnoresStyleFlow() {
        val text = "<?xml version=\"1.0\"?><html><head><title>t</title></head><body><h1>第一章</h1><p>甲乙丙。</p></body></html>" +
            "<?xml version=\"1.0\"?><html><head></head><body aid=\"0\"></body></html><p>第二章的片段内容。</p>"
        val css = "p { color: red; } .hidden { display: none }"
        val file = write(
            MobiFixtures.Options(
                html = text + css,
                version = 8,
                firstFlowLength = text.toByteArray().size,
                title = "KF8 书",
            ),
            "book.azw3",
        )
        val book = parser.parse(file)
        assertEquals("KF8 书", book.metadata.title)
        assertEquals(8, book.metadata.version)
        assertEquals(listOf(listOf("第一章", "甲乙丙。"), listOf("第二章的片段内容。")), book.chapters.map { it.paragraphs })
        assertFalse(book.chapters.any { chapter -> chapter.paragraphs.any { "color" in it } })
    }

    @Test
    fun drmProtectedBookIsRejected() {
        for (encryption in listOf(1, 2)) {
            val file = write(MobiFixtures.Options(html = pagebreakHtml, encryption = encryption), "drm-$encryption.azw")
            try {
                BookParser().parse(file, "drm.azw")
                fail("DRM-protected book must be rejected")
            } catch (e: BookParseException) {
                assertEquals(BookParseException.Reason.DRM, e.reason)
            }
        }
    }

    @Test
    fun unknownCompressionIsReportedAsUnsupported() {
        val file = write(MobiFixtures.Options(html = pagebreakHtml, compression = 3))
        try {
            parser.parse(file)
            fail("unknown compression must be rejected")
        } catch (e: BookParseException) {
            assertEquals(BookParseException.Reason.UNSUPPORTED_COMPRESSION, e.reason)
        }
    }

    @Test
    fun truncatedFileIsInvalid() {
        val bytes = MobiFixtures.build(MobiFixtures.Options(html = pagebreakHtml))
        val file = temp.newFile("broken.mobi").apply { writeBytes(bytes.copyOf(120)) }
        try {
            parser.parse(file)
            fail("truncated file must be rejected")
        } catch (e: BookParseException) {
            assertEquals(BookParseException.Reason.INVALID, e.reason)
        }
    }

    @Test
    fun formatIsDetectedFromContentNotName() {
        val file = write(MobiFixtures.Options(html = pagebreakHtml), "download.bin")
        assertEquals(BookFormat.MOBI, BookParser.detect(file, "download.bin"))
        assertEquals(BookFormat.MOBI, BookParser.detect(file, null))
        assertEquals(3, BookParser().parse(file, "download.bin").chapters.size)
    }

    @Test
    fun trailingEntrySizes() {
        val record = byteArrayOf(1, 2, 3, 0x01, 9, 9, 0x83.toByte())
        // Bit 1: 3 bytes ("9 9 0x83"); bit 0: (0x01 & 3) + 1 = 2 bytes.
        assertEquals(5, parser.trailingEntriesSize(record, 3))
        assertEquals(3, parser.trailingEntriesSize(record, 2))
        assertEquals(0, parser.trailingEntriesSize(record, 0))
    }
}
