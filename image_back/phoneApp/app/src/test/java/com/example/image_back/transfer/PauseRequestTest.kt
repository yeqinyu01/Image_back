package com.example.image_back.transfer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PauseRequestTest {
    @Test
    fun `an equal but distinct id clears the consumed stop request`() {
        val fromEngine = String(charArrayOf('o', 'p', '-', '4', '2')) // fresh object A
        val fromRoom = String(charArrayOf('o', 'p', '-', '4', '2'))   // fresh object B
        assertNotSame(fromEngine, fromRoom)
        val request = PauseRequest()
        request.request(fromEngine)
        assertTrue(request.isRequested(fromRoom))
        request.clear(fromRoom)
        assertFalse(request.isRequested(fromEngine))
        assertNull(request.snapshot())
    }

    @Test
    fun `a stop request for another operation does not pause the current one`() {
        val request = PauseRequest()
        request.request("op-current")
        request.clear("op-other")
        assertTrue(request.isRequested("op-current"))
        request.reset()
        assertFalse(request.isRequested("op-current"))
    }
}
