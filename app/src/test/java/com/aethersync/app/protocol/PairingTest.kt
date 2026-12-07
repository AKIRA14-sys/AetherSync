package com.aethersync.app.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingTest {

    @Test
    fun generatedCodes_areSixDigits() {
        repeat(200) {
            val code = Pairing.generateCode()
            assertEquals(Pairing.CODE_LENGTH, code.length)
            assertTrue(code.all { it in '0'..'9' })
        }
    }

    @Test
    fun generatedCodes_vary() {
        val seen = (0 until 50).map { Pairing.generateCode() }.toSet()
        //50 draws from a 10^6 space colliding entirely would be absurd.
        assertTrue(seen.size > 40)
    }

    @Test
    fun wellFormed_checks() {
        assertTrue(Pairing.isWellFormed("123456"))
        assertFalse(Pairing.isWellFormed("12345"))
        assertFalse(Pairing.isWellFormed("1234567"))
        assertFalse(Pairing.isWellFormed("12345a"))
        assertFalse(Pairing.isWellFormed(null))
        assertFalse(Pairing.isWellFormed(""))
    }

    @Test
    fun secretEquals_works() {
        assertTrue(Pairing.secretEquals("483920", "483920"))
        assertFalse(Pairing.secretEquals("483920", "483921"))
    }

    // ------------------------------------------------------------ throttle

    @Test
    fun throttle_allowsUpToMaxFailures_thenBlocks() {
        var clock = 0L
        val t = FailureThrottle(maxFailures = 3, windowMillis = 10_000, now = { clock })
        assertTrue(t.allow())
        t.recordFailure(); clock += 100
        t.recordFailure(); clock += 100
        assertTrue(t.allow())
        t.recordFailure()
        assertFalse(t.allow())
        // Window slides: old failures expire and access is restored.
        clock += 10_001
        assertTrue(t.allow())
    }

    @Test
    fun throttle_successClearsHistory() {
        var clock = 0L
        val t = FailureThrottle(maxFailures = 2, windowMillis = 10_000, now = { clock })
        t.recordFailure()
        t.recordFailure()
        assertFalse(t.allow())
        t.recordSuccess()
        assertTrue(t.allow())
    }
}
