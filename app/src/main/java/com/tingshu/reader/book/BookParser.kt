package com.tingshu.reader.book

import com.tingshu.reader.book.mobi.MobiParser
import com.tingshu.reader.book.txt.TxtParser
import com.tingshu.reader.epub.BookParseException
import com.tingshu.reader.epub.EpubParser
import com.tingshu.reader.epub.ParsedBook
import java.io.File
import java.io.RandomAccessFile

/** The book formats the app can read. [extension] is used for the private copy of the file. */
enum class BookFormat(val extension: String) {
    EPUB("epub"),
    MOBI("mobi"),
    TXT("txt"),
}

/**
 * Entry point for parsing any supported book file. The format is decided by the file content
 * (magic bytes) first and the file name second, because document pickers and other apps often
 * report `application/octet-stream` or a wrong MIME type.
 */
class BookParser(
    private val epubParser: EpubParser = EpubParser(),
    private val txtParser: TxtParser = TxtParser(),
    private val mobiParser: MobiParser = MobiParser(),
) {

    /**
     * @param fileName the user-visible file name (e.g. `三体.txt`), if known. It is used as a
     * format hint and, for formats without metadata (TXT), as the book title.
     * @param knownTitle the title already stored for the book; used by formats without metadata.
     * @throws BookParseException if the file is not a readable book
     */
    fun parse(file: File, fileName: String? = null, knownTitle: String? = null): ParsedBook =
        when (detect(file, fileName)) {
            BookFormat.EPUB -> epubParser.parse(file)
            BookFormat.MOBI -> mobiParser.parse(file)
            BookFormat.TXT -> txtParser.parse(file, fileName, knownTitle)
        }

    companion object {
        private val MOBI_EXTENSIONS = setOf("mobi", "azw", "azw3", "prc", "pdb")
        private const val HEADER_SIZE = 4096

        /** Decides the format of [file]. See [BookParser]. */
        fun detect(file: File, fileName: String? = null): BookFormat {
            val head = readHead(file)
            val extension = fileName?.substringAfterLast('.', "")?.lowercase().orEmpty()
            return when {
                head.startsWith(ZIP_MAGIC) -> BookFormat.EPUB
                head.size >= 68 && String(head, 60, 8, Charsets.ISO_8859_1) in MobiParser.PALM_DB_TYPES ->
                    BookFormat.MOBI
                head.startsWith(TOPAZ_MAGIC) -> throw BookParseException(
                    "Topaz (.azw/.tpz) books are not supported",
                    reason = BookParseException.Reason.UNSUPPORTED_FORMAT,
                )
                extension == "epub" -> throw BookParseException("Not a valid EPUB (zip) file")
                extension in MOBI_EXTENSIONS -> throw BookParseException("Not a valid MOBI / PalmDB file")
                extension == "txt" || TextEncodingDetector.looksLikeText(head) -> BookFormat.TXT
                else -> throw BookParseException(
                    "Unsupported file format",
                    reason = BookParseException.Reason.UNSUPPORTED_FORMAT,
                )
            }
        }

        private val ZIP_MAGIC = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
        private val TOPAZ_MAGIC = "TPZ".toByteArray(Charsets.ISO_8859_1)

        private fun readHead(file: File): ByteArray = RandomAccessFile(file, "r").use { raf ->
            val size = minOf(raf.length(), HEADER_SIZE.toLong()).toInt()
            ByteArray(size).also { raf.readFully(it) }
        }

        private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
            size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }
    }
}
