package com.tingshu.reader.book.mobi

import com.tingshu.reader.book.ParagraphChunker
import com.tingshu.reader.epub.BookChapter
import com.tingshu.reader.epub.BookMetadata
import com.tingshu.reader.epub.BookParseException
import com.tingshu.reader.epub.CoverImage
import com.tingshu.reader.epub.HtmlTextExtractor
import com.tingshu.reader.epub.ParsedBook
import com.tingshu.reader.epub.TocEntry
import org.jsoup.Jsoup
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset

/**
 * Parser for Mobipocket books: `.mobi`, `.azw`, `.prc`, plain PalmDOC `.pdb`, and `.azw3` (KF8).
 *
 * PalmDB header -> record 0 (PalmDOC header, MOBI header, EXTH metadata) -> text records
 * (trailing entries stripped, then decompressed: none, PalmDOC LZ77 or HUFF/CDIC) -> the book's
 * HTML, which is split into chapters and turned into text with [HtmlTextExtractor].
 *
 * Chapters come from `<mbp:pagebreak/>` (MOBI 6); without page breaks, from the `filepos` links
 * of the book's table of contents, then from `<h1>`–`<h3>` headings, and as a last resort by size.
 * KF8-only books (`.azw3`) are split at their internal file boundaries.
 *
 * DRM-protected books are rejected with [BookParseException.Reason.DRM]; nothing is decrypted.
 */
class MobiParser {

    fun parse(file: File): ParsedBook = PalmDb.open(file).use { parse(it) }

    private class Header(
        val compression: Int,
        val textLength: Long,
        val textRecordCount: Int,
        val encryption: Int,
        val isMobi: Boolean,
        val mobiVersion: Int,
        val charset: Charset,
        val fullName: String?,
        val firstImageRecord: Int,
        val huffRecord: Int,
        val huffCount: Int,
        val extraFlags: Int,
        val fdstRecord: Int,
        val exth: Map<Int, List<ByteArray>>,
    )

    private fun parse(db: PalmDb): ParsedBook {
        if (db.type !in PALM_DB_TYPES) throw BookParseException("Not a MOBI / PalmDOC file (${db.type.trim()})")
        val header = readHeader(db.record(0))
        if (header.encryption != 0) {
            throw BookParseException("The book is DRM-protected", reason = BookParseException.Reason.DRM)
        }
        if (header.textLength > MAX_TEXT_SIZE) {
            throw BookParseException("The book text is too large", reason = BookParseException.Reason.TOO_LARGE)
        }
        val raw = readText(db, header)
        val charset = header.charset

        val structure = if (header.mobiVersion >= 8) kf8Structure(db, header, raw) else mobi6Structure(raw, charset)
        val (chapters, toc) = buildChapters(structure, charset)
        if (chapters.isEmpty()) throw BookParseException("The book contains no readable text")

        val title = header.exth[EXTH_UPDATED_TITLE]?.firstOrNull()?.let { decode(it, charset) }
            ?: header.fullName
            ?: db.name.replace('_', ' ').trim().takeIf { it.isNotEmpty() }
        val author = header.exth[EXTH_AUTHOR]?.firstOrNull()?.let { decode(it, charset) }
        val language = header.exth[EXTH_LANGUAGE]?.firstOrNull()?.let { decode(it, charset) }
        val identifier = header.exth[EXTH_ASIN]?.firstOrNull()?.let { decode(it, charset) }
        return ParsedBook(
            metadata = BookMetadata(
                title = title,
                author = author,
                language = language,
                identifier = identifier,
                version = if (header.isMobi) header.mobiVersion else 1,
            ),
            chapters = chapters,
            toc = toc,
            cover = readCover(db, header),
        )
    }

    // ---------------------------------------------------------------- record 0

    private fun readHeader(record0: ByteArray): Header {
        if (record0.size < 16) throw BookParseException("Record 0 is too short")
        val compression = record0.u16(0)
        val textLength = record0.u32(4)
        val textRecordCount = record0.u16(8)
        val encryption = record0.u16(12)
        val isMobi = record0.ascii(16, 4) == "MOBI"
        if (!isMobi) {
            return Header(
                compression, textLength, textRecordCount, encryption, isMobi = false, mobiVersion = 0,
                charset = WINDOWS_1252, fullName = null, firstImageRecord = -1, huffRecord = -1, huffCount = 0,
                extraFlags = 0, fdstRecord = -1, exth = emptyMap(),
            )
        }
        val headerLength = record0.u32OrZero(20).toInt()
        val end = minOf(record0.size, 16 + headerLength)
        fun field(offset: Int): Long = if (offset + 4 <= end) record0.u32(offset) else NONE
        val charset = when (val code = field(28).toInt()) {
            65001 -> Charsets.UTF_8
            1252 -> WINDOWS_1252
            else -> runCatching { Charset.forName("windows-$code") }.getOrDefault(WINDOWS_1252)
        }
        val version = field(36).takeIf { it != NONE }?.toInt() ?: 0
        val fullName = run {
            val offset = field(84)
            val length = field(88)
            if (offset == NONE || length == NONE || length == 0L || offset + length > record0.size) {
                null
            } else {
                decode(record0.copyOfRange(offset.toInt(), (offset + length).toInt()), charset)
            }
        }
        val extraFlags = if (headerLength >= 0xE4 && version >= 5 && record0.size >= 0xF4) record0.u16(0xF2) else 0
        val exthFlags = field(128)
        val exth = if (exthFlags != NONE && exthFlags and 0x40 != 0L) readExth(record0, 16 + headerLength) else emptyMap()
        return Header(
            compression = compression,
            textLength = textLength,
            textRecordCount = textRecordCount,
            encryption = encryption,
            isMobi = true,
            mobiVersion = version,
            charset = charset,
            fullName = fullName?.takeIf { it.isNotBlank() },
            firstImageRecord = field(108).toRecordIndex(),
            huffRecord = field(112).toRecordIndex(),
            huffCount = field(116).takeIf { it != NONE }?.toInt() ?: 0,
            extraFlags = extraFlags,
            fdstRecord = if (version >= 8) field(192).toRecordIndex() else -1,
            exth = exth,
        )
    }

    private fun readExth(record0: ByteArray, start: Int): Map<Int, List<ByteArray>> {
        if (record0.ascii(start, 4) != "EXTH" || start + 12 > record0.size) return emptyMap()
        val count = record0.u32(start + 8)
        val result = linkedMapOf<Int, MutableList<ByteArray>>()
        var pos = start + 12
        var i = 0L
        while (i < count && pos + 8 <= record0.size) {
            val type = record0.u32(pos).toInt()
            val length = record0.u32(pos + 4).toInt()
            if (length < 8 || pos + length > record0.size) break
            result.getOrPut(type) { mutableListOf() } += record0.copyOfRange(pos + 8, pos + length)
            pos += length
            i++
        }
        return result
    }

    // ---------------------------------------------------------------- text records

    private fun readText(db: PalmDb, header: Header): ByteArray {
        val decompressor = when (header.compression) {
            COMPRESSION_NONE -> RecordDecompressor { it }
            COMPRESSION_PALMDOC -> PalmDocLz77
            COMPRESSION_HUFF_CDIC -> {
                if (header.huffRecord < 0 || header.huffCount < 1) {
                    throw BookParseException("HUFF/CDIC compression tables are missing")
                }
                val huff = db.record(header.huffRecord)
                val cdics = (1 until header.huffCount).map { db.record(header.huffRecord + it) }
                HuffCdicDecompressor(huff, cdics)
            }
            else -> throw BookParseException(
                "Unsupported compression type ${header.compression}",
                reason = BookParseException.Reason.UNSUPPORTED_COMPRESSION,
            )
        }
        val count = minOf(header.textRecordCount, db.recordCount - 1)
        val expected = header.textLength.toInt()
        val out = ByteArrayOutputStream(if (expected in 1..MAX_TEXT_SIZE) expected else 64 * 1024)
        for (i in 1..count) {
            val record = db.record(i)
            val size = record.size - trailingEntriesSize(record, header.extraFlags)
            if (size <= 0) continue
            out.write(decompressor.decompress(if (size == record.size) record else record.copyOf(size)))
            if (out.size() > MAX_TEXT_SIZE) {
                throw BookParseException("The book text is too large", reason = BookParseException.Reason.TOO_LARGE)
            }
        }
        val text = out.toByteArray()
        return if (expected > 0 && text.size > expected) text.copyOf(expected) else text
    }

    /**
     * Size of the trailing entries appended to a text record (MOBI "extra data flags"). Every
     * flag bit above bit 0 adds an entry that ends with its own size, stored as a backward
     * variable-length integer; bit 0 adds 1–4 bytes of multibyte-character overlap.
     */
    internal fun trailingEntriesSize(record: ByteArray, flags: Int): Int {
        var total = 0
        var bits = flags ushr 1
        while (bits != 0) {
            if (bits and 1 != 0) {
                var end = record.size - total
                var value = 0
                var shift = 0
                while (end > 0) {
                    val b = record[end - 1].toInt() and 0xFF
                    value = value or ((b and 0x7F) shl shift)
                    shift += 7
                    end--
                    if (b and 0x80 != 0 || shift >= 28) break
                }
                total += value
                if (total >= record.size) return record.size
            }
            bits = bits ushr 1
        }
        if (flags and 1 != 0 && total < record.size) {
            total += (record[record.size - total - 1].toInt() and 0x3) + 1
        }
        return minOf(total, record.size)
    }

    // ---------------------------------------------------------------- structure

    /** The raw book HTML, byte offsets where chapters start, and table-of-contents anchors. */
    private class Structure(val raw: ByteArray, val boundaries: List<Int>, val toc: List<Anchor>)

    private class Anchor(val title: String, val target: Int)

    private fun mobi6Structure(raw: ByteArray, charset: Charset): Structure {
        // ISO-8859-1 maps bytes 1:1 to chars, so regex positions are byte offsets in [raw].
        val markup = String(raw, Charsets.ISO_8859_1)
        val toc = tocAnchors(markup, raw, charset)
        val pageBreaks = PAGE_BREAK.findAll(markup).map { it.range.first }.toList()
        val boundaries = when {
            pageBreaks.isNotEmpty() -> pageBreaks
            toc.size >= 2 -> toc.map { snapToTag(markup, it.target) }
            else -> headingBoundaries(markup)
        }
        return Structure(raw, boundaries, toc)
    }

    private fun kf8Structure(db: PalmDb, header: Header, raw: ByteArray): Structure {
        // Only the first flow is text; later flows hold CSS and SVG.
        val text = header.fdstRecord.takeIf { it > 0 }?.let { db.recordOrNull(it) }
            ?.takeIf { it.ascii(0, 4) == "FDST" && it.size >= 20 && it.u32(8) > 1 }
            ?.let { fdst -> raw.copyOf(minOf(raw.size.toLong(), fdst.u32(16)).toInt()) }
            ?: raw
        val markup = String(text, Charsets.ISO_8859_1)
        // The text is the book's XHTML files one after another (each skeleton followed by its fragments).
        val files = KF8_FILE_START.findAll(markup).map { it.range.first }.filter { it > 0 }.toList()
        val boundaries = files.ifEmpty { headingBoundaries(markup) }
        return Structure(text, boundaries, emptyList())
    }

    /** Anchors of the HTML table of contents: the `<guide>` toc reference, or the densest cluster of filepos links. */
    private fun tocAnchors(markup: String, raw: ByteArray, charset: Charset): List<Anchor> {
        val links = FILEPOS_LINK.findAll(markup).mapNotNull { m ->
            val target = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
            val inner = raw.copyOfRange(m.groups[2]!!.range.first, m.groups[2]!!.range.last + 1)
            Triple(m.range.first, target, inner)
        }.toList()
        if (links.isEmpty()) return emptyList()
        // Group links that are close to each other in the text.
        val clusters = mutableListOf<MutableList<Triple<Int, Int, ByteArray>>>()
        for (link in links) {
            val last = clusters.lastOrNull()
            if (last != null && link.first - last.last().first <= CLUSTER_GAP) last += link else clusters += mutableListOf(link)
        }
        val guideTarget = GUIDE_TOC.find(markup)?.let { m -> FILEPOS_ATTR.find(m.value)?.groupValues?.get(1)?.toIntOrNull() }
        val chosen = guideTarget?.let { target ->
            clusters.firstOrNull { cluster -> cluster.last().first >= target && cluster.first().first >= target - CLUSTER_GAP }
        } ?: clusters.filter { it.size >= 3 }.maxByOrNull { it.size } ?: return emptyList()
        return chosen.mapNotNull { (_, target, inner) ->
            if (target < 0 || target >= raw.size) return@mapNotNull null
            val title = Jsoup.parse(decode(inner, charset)).text().trim()
            title.takeIf { it.isNotEmpty() && it.any(Char::isLetterOrDigit) }?.let { Anchor(it, target) }
        }
    }

    private fun headingBoundaries(markup: String): List<Int> {
        for (level in 1..3) {
            val positions = Regex("(?i)<h$level[\\s>]").findAll(markup).map { it.range.first }.toList()
            if (positions.size >= 2) return positions
        }
        return emptyList()
    }

    /** Moves [offset] back to the start of the tag it points into, if any. */
    private fun snapToTag(markup: String, offset: Int): Int {
        val o = offset.coerceIn(0, markup.length)
        val open = markup.lastIndexOf('<', o - 1)
        val close = markup.lastIndexOf('>', o - 1)
        return if (open > close) open else o
    }

    // ---------------------------------------------------------------- chapters

    private fun buildChapters(structure: Structure, charset: Charset): Pair<List<BookChapter>, List<TocEntry>> {
        val raw = structure.raw
        val starts = (listOf(0) + structure.boundaries).filter { it in 0 until raw.size }.distinct().sorted()
        val sectionToChapter = IntArray(starts.size) { -1 }
        val drafts = mutableListOf<Pair<String?, List<String>>>()
        starts.forEachIndexed { section, start ->
            val end = starts.getOrNull(section + 1) ?: raw.size
            val html = decode(raw.copyOfRange(start, end), charset).replace("\u0000", "")
            val extracted = HtmlTextExtractor.extract(html)
            if (extracted.paragraphs.isEmpty()) return@forEachIndexed
            sectionToChapter[section] = drafts.size
            drafts += extracted.headings.firstOrNull()?.takeIf { it.isNotBlank() } to extracted.paragraphs
        }

        fun chapterAt(offset: Int): Int? {
            var section = starts.indexOfLast { it <= offset }
            if (section < 0) section = 0
            return (section until starts.size).map { sectionToChapter[it] }.firstOrNull { it >= 0 }
        }

        val toc = structure.toc.mapNotNull { anchor ->
            chapterAt(anchor.target)?.let { TocEntry(anchor.title, it, 0) }
        }
        // A chapter is named after the first TOC entry pointing at it, else its first heading.
        val tocTitles = toc.groupBy { it.chapterIndex }.mapValues { it.value.first().title }

        var chapters = drafts.mapIndexed { index, (heading, paragraphs) ->
            BookChapter(index, "#$index", tocTitles[index] ?: heading, paragraphs.flatMap { ParagraphChunker.splitLong(it) })
        }
        // No structure at all: one huge section is cut by size, like a plain-text book.
        if (chapters.size == 1 && chapters[0].paragraphs.sumOf { it.length } > ParagraphChunker.CHAPTER_TARGET_CHARS * 2) {
            val only = chapters[0]
            chapters = ParagraphChunker.chunk(only.paragraphs).mapIndexed { index, chunk ->
                BookChapter(index, "#$index", if (index == 0) only.title else null, chunk)
            }
            return chapters to chapters.mapNotNull { c -> c.title?.let { TocEntry(it, c.index, 0) } }
        }
        val finalToc = toc.ifEmpty { chapters.mapNotNull { c -> c.title?.let { TocEntry(it, c.index, 0) } } }
        return chapters to finalToc
    }

    // ---------------------------------------------------------------- cover

    private fun readCover(db: PalmDb, header: Header): CoverImage? {
        val offset = header.exth[EXTH_COVER_OFFSET]?.firstOrNull()?.takeIf { it.size >= 4 }?.u32(0) ?: return null
        if (header.firstImageRecord < 0 || offset == NONE) return null
        val bytes = db.recordOrNull(header.firstImageRecord + offset.toInt()) ?: return null
        val mediaType = imageType(bytes) ?: return null
        return CoverImage(mediaType, bytes)
    }

    private fun imageType(bytes: ByteArray): String? = when {
        bytes.size > 3 && bytes.u8(0) == 0xFF && bytes.u8(1) == 0xD8 -> "image/jpeg"
        bytes.ascii(1, 3) == "PNG" -> "image/png"
        bytes.ascii(0, 3) == "GIF" -> "image/gif"
        bytes.ascii(0, 2) == "BM" -> "image/bmp"
        else -> null
    }

    companion object {
        /** PalmDB type + creator of Mobipocket books and of plain PalmDOC documents. */
        val PALM_DB_TYPES = setOf("BOOKMOBI", "TEXtREAd")

        private const val COMPRESSION_NONE = 1
        private const val COMPRESSION_PALMDOC = 2
        private const val COMPRESSION_HUFF_CDIC = 17480

        private const val EXTH_AUTHOR = 100
        private const val EXTH_ASIN = 113
        private const val EXTH_COVER_OFFSET = 201
        private const val EXTH_UPDATED_TITLE = 503
        private const val EXTH_LANGUAGE = 524

        private const val NONE = 0xFFFFFFFFL
        private const val MAX_TEXT_SIZE = 64 * 1024 * 1024
        private const val CLUSTER_GAP = 2_000

        private val WINDOWS_1252: Charset = Charset.forName("windows-1252")
        private val PAGE_BREAK = Regex("(?i)<mbp:pagebreak[^>]*>")
        private val KF8_FILE_START = Regex("(?i)(?:<\\?xml[^>]*>\\s*)?(?:<!DOCTYPE[^>]*>\\s*)?<html[\\s>]")
        private val FILEPOS_LINK = Regex("(?is)<a\\s[^>]*?filepos\\s*=\\s*[\"']?0*(\\d+)[\"']?[^>]*>(.*?)</a\\s*>")
        private val FILEPOS_ATTR = Regex("(?i)filepos\\s*=\\s*[\"']?0*(\\d+)")
        private val GUIDE_TOC = Regex("(?i)<reference\\s[^>]*type\\s*=\\s*[\"']?toc[\"']?[^>]*>")

        private fun decode(bytes: ByteArray, charset: Charset): String =
            String(bytes, charset).replace("\u0000", "").trim()

        private fun Long.toRecordIndex(): Int = if (this == NONE || this > Int.MAX_VALUE) -1 else toInt()

        private fun ByteArray.u32OrZero(offset: Int): Long = if (offset + 4 <= size) u32(offset) else 0
    }
}
