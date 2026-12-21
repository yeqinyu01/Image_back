package com.example.image_back.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RestoreResponsePolicyTest {
    @Test
    fun `full response is accepted at zero and resets partial progress`() {
        assertEquals(RangeDecision.AcceptFull(8), decideRangeResponse(200, 0, 8, null))
        assertEquals(
            RangeDecision.AcceptFull(8),
            decideRangeResponse(200, 4, 8, null),
        )
    }

    @Test
    fun `complete single range appends at requested offset`() {
        assertEquals(
            RangeDecision.Append(4, 4),
            decideRangeResponse(206, 4, 8, "bytes 4-7/8"),
        )
    }

    @Test
    fun `partial or mismatched content ranges are rejected`() {
        val cases = listOf(
            decideRangeResponse(206, 4, 8, "bytes 5-7/8"),
            decideRangeResponse(206, 4, 8, "bytes 4-6/8"),
            decideRangeResponse(206, 4, 8, "bytes 4-7/9"),
            decideRangeResponse(206, 4, 8, "bytes 4-7/*"),
            decideRangeResponse(206, 4, 8, null),
            decideRangeResponse(206, 0, 8, "bytes 0-7/8"),
            decideRangeResponse(206, 8, 8, "bytes 8-7/8"),
        )
        assertTrue(cases.all { it is RangeDecision.Reject })
    }

    @Test
    fun `unknown status and impossible partial offsets are rejected`() {
        assertTrue(decideRangeResponse(304, 0, 8, null) is RangeDecision.Reject)
        assertTrue(decideRangeResponse(416, 4, 8, null) is RangeDecision.Reject)
        assertTrue(decideRangeResponse(200, 9, 8, null) is RangeDecision.Reject)
        assertTrue(decideRangeResponse(200, 0, 0, null) is RangeDecision.Reject)
    }

    @Test
    fun `resume offset trusts bounded actual bytes not unbounded arithmetic`() {
        assertEquals(4, safeResumeOffset(4, 8))
        assertEquals(8, safeResumeOffset(8, 8))
        assertEquals(0, safeResumeOffset(-1, 8))
        assertEquals(0, safeResumeOffset(9, 8))
        assertEquals(0, safeResumeOffset(0, 8))
    }
}
