package com.tingshu.reader.epub

/**
 * A fully parsed book, reduced to what a read-aloud app needs. Every supported format
 * (EPUB, TXT, MOBI/AZW3) is parsed into this one model; see [com.tingshu.reader.book.BookParser].
 */
data class ParsedBook(
    val metadata: BookMetadata,
    /** Readable documents / sections in reading order; sections without any text are dropped. */
    val chapters: List<BookChapter>,
    /** Flattened table of contents. Entries always point at a valid index of [chapters]. */
    val toc: List<TocEntry>,
    val cover: CoverImage?,
)

data class BookMetadata(
    val title: String?,
    val author: String?,
    val language: String? = null,
    val identifier: String? = null,
    /** Format version: 2 or 3 for EPUB (from the OPF `version` attribute), 6 or 8 for MOBI, 1 for TXT. */
    val version: Int,
)

data class BookChapter(
    val index: Int,
    /**
     * Where the chapter comes from inside the file: the archive path of the XHTML document for EPUB
     * (e.g. `OEBPS/text/ch1.xhtml`), a `#section` reference for TXT and MOBI.
     */
    val href: String,
    /** Title from the table of contents, a detected heading, or null when unknown. */
    val title: String?,
    /** Plain-text paragraphs, in document order. Never empty. */
    val paragraphs: List<String>,
)

data class TocEntry(
    val title: String,
    val chapterIndex: Int,
    /** Nesting level, 0 for top-level entries. */
    val depth: Int,
)

class CoverImage(
    val mediaType: String,
    val bytes: ByteArray,
) {
    val fileExtension: String
        get() = when (mediaType.lowercase()) {
            "image/png" -> "png"
            "image/gif" -> "gif"
            "image/webp" -> "webp"
            "image/svg+xml" -> "svg"
            "image/bmp" -> "bmp"
            else -> "jpg"
        }
}

/** The file cannot be turned into a book. [reason] selects the message shown to the user. */
class BookParseException(
    message: String,
    cause: Throwable? = null,
    val reason: Reason = Reason.INVALID,
) : Exception(message, cause) {
    enum class Reason {
        /** Damaged or not the format it claims to be; the message has the details. */
        INVALID,

        /** Neither EPUB, TXT nor MOBI/AZW3. */
        UNSUPPORTED_FORMAT,

        /** DRM-protected (encrypted) e-book. These are rejected, never decrypted. */
        DRM,

        /** A MOBI compression scheme this app does not implement. */
        UNSUPPORTED_COMPRESSION,

        /** Larger than the app is willing to load into memory. */
        TOO_LARGE,
    }
}
