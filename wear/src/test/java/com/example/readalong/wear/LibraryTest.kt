package com.example.readalong.wear

import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryTest {
    private val current = "one" to "Same title"
    private val other = "two" to "Same title"

    @Test fun pinsCurrentBookByIdWithoutDuplicatingIt() {
        assertEquals(listOf(current, other), currentFirst(current, listOf(other, current)))
    }

    @Test fun olderPhoneCanHaveACurrentBookOutsideItsStartedList() {
        assertEquals(listOf(current), currentFirst(current, emptyList()))
    }

    @Test fun noSelectionLeavesTheLibraryIntact() {
        assertEquals(listOf(other), currentFirst("" to "", listOf(other)))
    }
}
