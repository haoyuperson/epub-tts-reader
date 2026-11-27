package com.tingshu.reader.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.tingshu.reader.R
import com.tingshu.reader.epub.BookContent
import com.tingshu.reader.epub.EpubParseException
import com.tingshu.reader.epub.EpubParser
import com.tingshu.reader.text.SentenceSplitter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

sealed interface ImportResult {
    data class Imported(val bookId: Long) : ImportResult
    data class AlreadyExists(val bookId: Long) : ImportResult
}

class BookRepository(
    private val context: Context,
    private val dao: BookDao,
    private val parser: EpubParser = EpubParser(),
) {
    private val booksDir = File(context.filesDir, "books").apply { mkdirs() }
    private val coversDir = File(context.filesDir, "covers").apply { mkdirs() }

    private val cacheLock = Mutex()
    private val contentCache = object : LinkedHashMap<Long, BookContent>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, BookContent>?): Boolean = size > 2
    }

    fun observeShelf(): Flow<List<BookWithProgress>> = dao.observeShelf()

    fun observeBook(id: Long): Flow<BookWithProgress?> = dao.observeWithProgress(id)

    suspend fun getBook(id: Long): BookWithProgress? = dao.getWithProgress(id)

    /**
     * Copies the document behind [uri] into private storage, parses it and adds it to the shelf.
     * @throws EpubParseException if the file is not a readable EPUB
     * @throws IOException if it cannot be read
     */
    suspend fun import(uri: Uri): ImportResult = withContext(Dispatchers.IO) {
        val temp = File(booksDir, "import-${UUID.randomUUID()}.tmp")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IOException("Cannot open $uri")
            input.use { source ->
                temp.outputStream().use { sink ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        digest.update(buffer, 0, read)
                        sink.write(buffer, 0, read)
                    }
                }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            dao.findByHash(hash)?.let { return@withContext ImportResult.AlreadyExists(it.id) }

            val epub = parser.parse(temp)
            val target = File(booksDir, "$hash.epub")
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
            }
            val coverPath = epub.cover?.let { cover ->
                val file = File(coversDir, "$hash.${cover.fileExtension}")
                file.writeBytes(cover.bytes)
                file.absolutePath
            }
            val counts = epub.chapters.map { SentenceSplitter.splitParagraphs(it.paragraphs).size }
            val title = epub.metadata.title ?: displayName(uri)?.removeSuffix(".epub")
                ?: context.getString(R.string.untitled_book)
            val id = dao.insert(
                BookEntity(
                    title = title,
                    author = epub.metadata.author,
                    filePath = target.absolutePath,
                    coverPath = coverPath,
                    contentHash = hash,
                    chapterSentenceCounts = counts,
                    addedAt = System.currentTimeMillis(),
                ),
            )
            ImportResult.Imported(id)
        } finally {
            temp.delete()
        }
    }

    suspend fun delete(book: BookEntity) = withContext(Dispatchers.IO) {
        dao.delete(book.id)
        File(book.filePath).delete()
        book.coverPath?.let { File(it).delete() }
        cacheLock.withLock { contentCache.remove(book.id) }
    }

    /** Parses the book's EPUB into sentences. Results for the last couple of books are cached. */
    suspend fun loadContent(book: BookEntity): BookContent {
        cacheLock.withLock { contentCache[book.id] }?.let { return it }
        val content = withContext(Dispatchers.IO) {
            val epub = parser.parse(File(book.filePath))
            BookContent.from(epub, book.title) { index -> context.getString(R.string.chapter_fallback_title, index + 1) }
        }
        cacheLock.withLock { contentCache[book.id] = content }
        return content
    }

    suspend fun saveProgress(bookId: Long, position: ReadingPosition, fraction: Float, finished: Boolean) {
        // The book may have been deleted while it was playing; its progress row is then meaningless.
        if (dao.getWithProgress(bookId) == null) return
        dao.saveProgress(
            ProgressEntity(
                bookId = bookId,
                chapterIndex = position.chapter,
                sentenceIndex = position.sentence,
                fraction = fraction,
                finished = finished,
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    private fun displayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment
}
