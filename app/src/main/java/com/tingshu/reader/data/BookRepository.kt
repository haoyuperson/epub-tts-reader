package com.tingshu.reader.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.tingshu.reader.R
import com.tingshu.reader.book.BookFormat
import com.tingshu.reader.book.BookParser
import com.tingshu.reader.epub.BookContent
import com.tingshu.reader.epub.BookParseException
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
    private val parser: BookParser = BookParser(),
) {
    private val booksDir = File(context.filesDir, "books").apply { mkdirs() }
    private val coversDir = File(context.filesDir, "covers").apply { mkdirs() }

    /**
     * Reading progress of deleted books, keyed by the file's content hash, so that importing the
     * same file again continues where it left off: "chapter,sentence,fraction,finished".
     */
    private val deletedProgress = context.getSharedPreferences("deleted_book_progress", Context.MODE_PRIVATE)

    private val cacheLock = Mutex()
    private val contentCache = object : LinkedHashMap<Long, BookContent>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, BookContent>?): Boolean = size > 2
    }

    fun observeShelf(): Flow<List<BookWithProgress>> = dao.observeShelf()

    fun observeBook(id: Long): Flow<BookWithProgress?> = dao.observeWithProgress(id)

    suspend fun getBook(id: Long): BookWithProgress? = dao.getWithProgress(id)

    /**
     * Copies the document behind [uri] into private storage, parses it and adds it to the shelf.
     * The format (EPUB, TXT, MOBI/AZW3) is detected from the content, not from the MIME type.
     * @throws BookParseException if the file is not a readable book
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

            val name = displayName(uri)
            val format = BookParser.detect(temp, name)
            val book = parser.parse(temp, name)
            val target = File(booksDir, "$hash.${format.extension}")
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
            }
            val coverPath = book.cover?.let { cover ->
                val file = File(coversDir, "$hash.${cover.fileExtension}")
                file.writeBytes(cover.bytes)
                file.absolutePath
            }
            val counts = book.chapters.map { SentenceSplitter.splitParagraphs(it.paragraphs).size }
            val title = book.metadata.title ?: name?.let(::stripExtension)
                ?: context.getString(R.string.untitled_book)
            val id = dao.insert(
                BookEntity(
                    title = title,
                    author = book.metadata.author,
                    filePath = target.absolutePath,
                    coverPath = coverPath,
                    contentHash = hash,
                    chapterSentenceCounts = counts,
                    addedAt = System.currentTimeMillis(),
                ),
            )
            restoreProgress(id, hash, counts)
            ImportResult.Imported(id)
        } finally {
            temp.delete()
        }
    }

    suspend fun delete(book: BookEntity) = withContext(Dispatchers.IO) {
        dao.getWithProgress(book.id)?.progress?.let { p ->
            deletedProgress.edit()
                .putString(book.contentHash, "${p.chapterIndex},${p.sentenceIndex},${p.fraction},${p.finished}")
                .apply()
        }
        dao.delete(book.id)
        File(book.filePath).delete()
        book.coverPath?.let { File(it).delete() }
        cacheLock.withLock { contentCache.remove(book.id) }
    }

    /** Brings back the progress a deleted copy of the same file had. */
    private suspend fun restoreProgress(bookId: Long, hash: String, sentenceCounts: List<Int>) {
        val saved = deletedProgress.getString(hash, null) ?: return
        val parts = saved.split(',')
        val chapter = parts.getOrNull(0)?.toIntOrNull() ?: return
        val sentence = parts.getOrNull(1)?.toIntOrNull() ?: return
        val position = BookProgress(sentenceCounts).clamp(ReadingPosition(chapter, sentence))
        dao.saveProgress(
            ProgressEntity(
                bookId = bookId,
                chapterIndex = position.chapter,
                sentenceIndex = position.sentence,
                fraction = parts.getOrNull(2)?.toFloatOrNull() ?: 0f,
                finished = parts.getOrNull(3)?.toBooleanStrictOrNull() ?: false,
                updatedAt = System.currentTimeMillis(),
            ),
        )
        deletedProgress.edit().remove(hash).apply()
    }

    /** Parses the book's file into sentences. Results for the last couple of books are cached. */
    suspend fun loadContent(book: BookEntity): BookContent {
        cacheLock.withLock { contentCache[book.id] }?.let { return it }
        val content = withContext(Dispatchers.IO) {
            val file = File(book.filePath)
            val parsed = parser.parse(file, fileName = file.name, knownTitle = book.title)
            BookContent.from(parsed, book.title) { index -> context.getString(R.string.chapter_fallback_title, index + 1) }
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

    private fun stripExtension(name: String): String {
        val extension = name.substringAfterLast('.', "").lowercase()
        return if (BookFormat.entries.any { it.extension == extension } || extension in setOf("azw", "azw3", "prc")) {
            name.substringBeforeLast('.')
        } else {
            name
        }
    }

    private fun displayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment
}
