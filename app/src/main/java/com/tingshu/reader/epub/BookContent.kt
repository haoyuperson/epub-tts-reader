package com.tingshu.reader.epub

import com.tingshu.reader.data.BookProgress
import com.tingshu.reader.text.Sentence
import com.tingshu.reader.text.SentenceSplitter

/** A book prepared for reading aloud: every chapter split into sentences. */
class BookContent(
    val title: String,
    val chapters: List<ChapterContent>,
    val toc: List<TocEntry>,
) {
    val progress: BookProgress by lazy { BookProgress(chapters.map { it.sentences.size }) }

    fun sentence(chapter: Int, sentence: Int): Sentence? =
        chapters.getOrNull(chapter)?.sentences?.getOrNull(sentence)

    companion object {
        fun from(book: ParsedBook, fallbackTitle: String, chapterTitle: (Int) -> String): BookContent {
            val chapters = book.chapters.map { chapter ->
                ChapterContent(
                    title = chapter.title ?: chapterTitle(chapter.index),
                    sentences = SentenceSplitter.splitParagraphs(chapter.paragraphs),
                )
            }
            val toc = book.toc.ifEmpty {
                chapters.mapIndexed { index, chapter -> TocEntry(chapter.title, index, 0) }
            }
            return BookContent(book.metadata.title ?: fallbackTitle, chapters, toc)
        }
    }
}

class ChapterContent(
    val title: String,
    val sentences: List<Sentence>,
)
