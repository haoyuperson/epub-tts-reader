package com.tingshu.reader.epub

/** A fully parsed EPUB book, reduced to what a read-aloud app needs. */
data class EpubBook(
    val metadata: EpubMetadata,
    /** Readable spine documents in reading order; documents without any text are dropped. */
    val chapters: List<EpubChapter>,
    /** Flattened table of contents. Entries always point at a valid index of [chapters]. */
    val toc: List<TocEntry>,
    val cover: CoverImage?,
)

data class EpubMetadata(
    val title: String?,
    val author: String?,
    val language: String?,
    val identifier: String?,
    /** 2 or 3, from the OPF `version` attribute. */
    val version: Int,
)

data class EpubChapter(
    val index: Int,
    /** Archive path of the XHTML document, e.g. `OEBPS/text/ch1.xhtml`. */
    val href: String,
    /** Title from the table of contents, or the first heading of the document. */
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
            else -> "jpg"
        }
}

class EpubParseException(message: String, cause: Throwable? = null) : Exception(message, cause)
