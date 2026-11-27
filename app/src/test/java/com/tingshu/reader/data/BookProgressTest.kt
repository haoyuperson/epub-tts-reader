package com.tingshu.reader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BookProgressTest {

    // Chapter 1 is empty and must be skipped by navigation.
    private val progress = BookProgress(listOf(3, 0, 2, 5))

    private fun pos(c: Int, s: Int) = ReadingPosition(c, s)

    @Test
    fun nextMovesThroughChaptersSkippingEmptyOnes() {
        assertEquals(pos(0, 1), progress.next(pos(0, 0)))
        assertEquals(pos(2, 0), progress.next(pos(0, 2)))
        assertEquals(pos(3, 0), progress.next(pos(2, 1)))
        assertNull(progress.next(pos(3, 4)))
        assertTrue(progress.isLast(pos(3, 4)))
        assertFalse(progress.isLast(pos(3, 3)))
    }

    @Test
    fun previousMovesBackAcrossChapters() {
        assertEquals(pos(2, 1), progress.previous(pos(3, 0)))
        assertEquals(pos(0, 2), progress.previous(pos(2, 0)))
        assertNull(progress.previous(pos(0, 0)))
    }

    @Test
    fun chapterNavigation() {
        assertEquals(pos(2, 0), progress.nextChapter(pos(0, 1)))
        assertNull(progress.nextChapter(pos(3, 2)))
        // Far enough into a chapter: restart it.
        assertEquals(pos(3, 0), progress.previousChapter(pos(3, 3)))
        // At its start: go to the previous non-empty chapter.
        assertEquals(pos(0, 0), progress.previousChapter(pos(2, 0)))
        assertNull(progress.previousChapter(pos(0, 0)))
        assertEquals(pos(0, 0), progress.previousChapter(pos(0, 1)))
    }

    @Test
    fun clampFixesStalePositions() {
        assertEquals(pos(0, 2), progress.clamp(pos(0, 99)))
        assertEquals(pos(2, 0), progress.clamp(pos(1, 0)))
        assertEquals(pos(3, 4), progress.clamp(pos(10, 0)))
        assertEquals(pos(0, 0), progress.clamp(pos(-1, 5)))
        assertEquals(pos(0, 0), progress.clamp(pos(0, -3)))
        assertEquals(ReadingPosition.START, BookProgress(emptyList()).clamp(pos(4, 4)))
    }

    @Test
    fun globalIndexAndFraction() {
        assertEquals(10, progress.totalSentences)
        assertEquals(0, progress.globalIndex(pos(0, 0)))
        assertEquals(3, progress.globalIndex(pos(2, 0)))
        assertEquals(9, progress.globalIndex(pos(3, 4)))
        assertEquals(0.5f, progress.fraction(pos(3, 0)), 0.0001f)
        assertEquals(1f, progress.fraction(pos(3, 4), finished = true), 0f)
        assertEquals(0f, BookProgress(emptyList()).fraction(pos(0, 0)), 0f)
    }

    @Test
    fun positionAtIsInverseOfGlobalIndex() {
        for (i in 0 until progress.totalSentences) {
            assertEquals(i, progress.globalIndex(progress.positionAt(i)))
        }
        assertEquals(pos(3, 4), progress.positionAt(1000))
    }
}
