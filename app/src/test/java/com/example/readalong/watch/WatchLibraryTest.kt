package com.example.readalong.watch

import com.example.readalong.domain.model.Book
import org.junit.Assert.assertEquals
import org.junit.Test

class WatchLibraryTest {
    @Test fun includesEveryShelfAndKeepsRecentBooksFirst() {
        val started = (1L..15L).map { Book("$it", "Book $it", positionMs = 1, lastPlayedAt = it) }
        val books = started + listOf(
            Book("done", "Finished", isFinished = true),
            Book("demo", "Sample", isDemo = true),
            Book("new", "Unstarted"),
        )
        assertEquals(started.map { it.id }.reversed() + listOf("new", "done"), watchLibrary(books).map { it.id })
    }
}
