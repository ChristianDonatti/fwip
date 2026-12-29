package io.github.christiandonatti.fwip.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingProgressTest {
    private val read = ReadingProgress(page = 19, pageCount = 20, lastRead = 1)

    @Test
    fun openingAReadComicKeepsItRead() {
        val opened = read.movedTo(0, 20, 2)
        assertTrue(opened.finished)
        assertFalse(opened.inProgress)
        assertEquals(1f, opened.fraction)
        assertEquals(0, opened.resumePage)
    }

    @Test
    fun readingItAgainShowsWhereYouAre() {
        val again = read.movedTo(8, 20, 2)
        assertTrue(again.finished)
        assertTrue(again.inProgress)
        assertEquals(8, again.resumePage)
        assertTrue(again.fraction < 1f)
    }

    @Test
    fun theLastPageFinishesIt() {
        val halfway = ReadingProgress(5, 20, 1)
        assertFalse(halfway.finished)
        assertTrue(halfway.inProgress)
        assertTrue(halfway.movedTo(19, 20, 2).finished)
    }

    @Test
    fun readSurvivesTheSyncFile() {
        val state = SyncState(mapOf("a" to read.movedTo(8, 20, 2)), emptyMap(), emptyList(), emptyMap())
        val back = SyncState.fromJson(state.toJson()).progress.getValue("a")
        assertTrue(back.finished)
        assertEquals(8, back.page)
    }
}
