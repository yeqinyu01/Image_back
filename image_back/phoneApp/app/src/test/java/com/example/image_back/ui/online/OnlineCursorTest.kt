package com.example.image_back.ui.online

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlineCursorTest {
    @Test
    fun `a first and final page with null next cursor ends cleanly`() {
        assertFalse(isRepeatedPaginationCursor(previous = null, next = null))
    }

    @Test
    fun `a non-null next cursor advances after a null first cursor`() {
        assertFalse(isRepeatedPaginationCursor(previous = null, next = "next-page"))
    }

    @Test
    fun `the same non-null cursor repeated is rejected`() {
        assertTrue(isRepeatedPaginationCursor(previous = "same-page", next = "same-page"))
    }

    @Test
    fun `a final null cursor after a non-null page ends cleanly`() {
        assertFalse(isRepeatedPaginationCursor(previous = "last-page", next = null))
    }
}
