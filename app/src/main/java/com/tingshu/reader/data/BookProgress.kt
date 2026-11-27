package com.tingshu.reader.data

/** A reading position: chapter index plus sentence index inside that chapter. */
data class ReadingPosition(val chapter: Int, val sentence: Int) {
    companion object {
        val START = ReadingPosition(0, 0)
    }
}

/**
 * Navigation and progress arithmetic over a book whose chapters contain
 * [sentenceCounts] sentences each. Chapters with zero sentences are skipped.
 */
class BookProgress(private val sentenceCounts: List<Int>) {

    val chapterCount: Int get() = sentenceCounts.size
    val totalSentences: Int = sentenceCounts.sum()

    fun sentencesIn(chapter: Int): Int = sentenceCounts.getOrElse(chapter) { 0 }

    /** Brings a possibly stale position (e.g. from an older parse) back inside the book. */
    fun clamp(position: ReadingPosition): ReadingPosition {
        if (totalSentences == 0) return ReadingPosition.START
        if (position.chapter < 0) return firstPosition()!!
        if (position.chapter >= chapterCount) return lastPosition()!!
        val count = sentencesIn(position.chapter)
        if (count == 0) {
            return firstPositionFrom(position.chapter) ?: lastPosition()!!
        }
        return ReadingPosition(position.chapter, position.sentence.coerceIn(0, count - 1))
    }

    fun next(position: ReadingPosition): ReadingPosition? {
        val p = clamp(position)
        if (p.sentence + 1 < sentencesIn(p.chapter)) return ReadingPosition(p.chapter, p.sentence + 1)
        return firstPositionFrom(p.chapter + 1)
    }

    fun previous(position: ReadingPosition): ReadingPosition? {
        val p = clamp(position)
        if (p.sentence > 0) return ReadingPosition(p.chapter, p.sentence - 1)
        for (chapter in p.chapter - 1 downTo 0) {
            val count = sentencesIn(chapter)
            if (count > 0) return ReadingPosition(chapter, count - 1)
        }
        return null
    }

    /** Start of the next non-empty chapter, or null at the last chapter. */
    fun nextChapter(position: ReadingPosition): ReadingPosition? = firstPositionFrom(clamp(position).chapter + 1)

    /**
     * Start of the current chapter if we are past its first few sentences,
     * otherwise the start of the previous non-empty chapter (like a music player's "previous").
     */
    fun previousChapter(position: ReadingPosition, restartThreshold: Int = 2): ReadingPosition? {
        val p = clamp(position)
        if (p.sentence >= restartThreshold) return ReadingPosition(p.chapter, 0)
        for (chapter in p.chapter - 1 downTo 0) {
            if (sentencesIn(chapter) > 0) return ReadingPosition(chapter, 0)
        }
        return if (p.sentence > 0) ReadingPosition(p.chapter, 0) else null
    }

    /** Number of sentences before [position] in the whole book. */
    fun globalIndex(position: ReadingPosition): Int {
        val p = clamp(position)
        var index = 0
        for (chapter in 0 until p.chapter) index += sentencesIn(chapter)
        return index + p.sentence
    }

    fun positionAt(globalIndex: Int): ReadingPosition {
        if (totalSentences == 0) return ReadingPosition.START
        var remaining = globalIndex.coerceIn(0, totalSentences - 1)
        for ((chapter, count) in sentenceCounts.withIndex()) {
            if (remaining < count) return ReadingPosition(chapter, remaining)
            remaining -= count
        }
        return lastPosition()!!
    }

    /** Fraction of the book already read when [position] is the sentence being read, 0..1. */
    fun fraction(position: ReadingPosition, finished: Boolean = false): Float {
        if (totalSentences == 0) return 0f
        if (finished) return 1f
        return globalIndex(position).toFloat() / totalSentences
    }

    fun isLast(position: ReadingPosition): Boolean = next(position) == null

    private fun firstPosition(): ReadingPosition? = firstPositionFrom(0)

    private fun lastPosition(): ReadingPosition? {
        for (chapter in chapterCount - 1 downTo 0) {
            val count = sentencesIn(chapter)
            if (count > 0) return ReadingPosition(chapter, count - 1)
        }
        return null
    }

    private fun firstPositionFrom(chapter: Int): ReadingPosition? {
        for (c in chapter.coerceAtLeast(0) until chapterCount) {
            if (sentencesIn(c) > 0) return ReadingPosition(c, 0)
        }
        return null
    }
}
