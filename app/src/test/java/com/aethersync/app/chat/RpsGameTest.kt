package com.aethersync.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Stage 9 — Rock-Paper-Scissors best-of-three rules. */
class RpsGameTest {

    @Test
    fun `second pick resolves and scores the round`() {
        val g = RpsGame()
        assertTrue(g.pick('R', byHost = true))
        assertNull(g.roundResult()) // buffered: nothing shows yet
        assertEquals(0, g.hostWins)
        assertTrue(g.pick('S', byHost = false)) // rock beats scissors
        assertEquals('H', g.roundResult())
        assertEquals(1, g.hostWins)
        assertEquals(0, g.guestWins)
    }

    @Test
    fun `guest win and draw score correctly`() {
        val guestWins = RpsGame()
        guestWins.pick('S', byHost = true)
        guestWins.pick('R', byHost = false)
        assertEquals('G', guestWins.roundResult())
        assertEquals(1, guestWins.guestWins)

        val draw = RpsGame()
        draw.pick('P', byHost = true)
        draw.pick('P', byHost = false)
        assertEquals('D', draw.roundResult())
        assertEquals(0, draw.hostWins)
        assertEquals(0, draw.guestWins)
    }

    @Test
    fun `double pick from one side is rejected`() {
        val g = RpsGame()
        assertTrue(g.pick('R', byHost = true))
        assertFalse(g.pick('P', byHost = true))
        assertEquals('R', g.hostPick)
    }

    @Test
    fun `next round only after resolution and clears picks`() {
        val g = RpsGame()
        assertFalse(g.nextRound()) // no result yet
        g.pick('R', byHost = true)
        assertFalse(g.nextRound()) // still one pick missing
        g.pick('S', byHost = false)
        assertTrue(g.nextRound())
        assertEquals(2, g.round)
        assertNull(g.hostPick)
        assertNull(g.guestPick)
        assertEquals(1, g.hostWins) // score survives the round change
    }

    @Test
    fun `match ends at two wins and locks further play`() {
        val g = RpsGame()
        // Round 1: host
        g.pick('R', byHost = true); g.pick('S', byHost = false); g.nextRound()
        // Round 2: host again (scissors cut paper) → match over
        g.pick('S', byHost = true); g.pick('P', byHost = false)
        assertTrue(g.matchOver)
        assertEquals(2, g.hostWins)
        assertFalse(g.pick('R', byHost = true)) // locked
        assertFalse(g.nextRound())
    }

    @Test
    fun `reset wipes everything`() {
        val g = RpsGame()
        g.pick('R', byHost = true); g.pick('P', byHost = false); g.nextRound()
        g.reset()
        assertEquals(1, g.round)
        assertEquals(0, g.hostWins)
        assertEquals(0, g.guestWins)
        assertNull(g.hostPick)
        assertFalse(g.matchOver)
    }

    @Test
    fun `invalid choice is rejected`() {
        val g = RpsGame()
        assertFalse(g.pick('X', byHost = true))
        assertNull(g.hostPick)
    }

    @Test
    fun `both devices reach identical tallies from the same wire traffic`() {
        val seq = listOf(
            'R' to true, 'S' to false,   // round1 host
            'P' to true, 'R' to false,   // round2 host (2-0 match)
        )
        val onHost = RpsGame()
        val onGuest = RpsGame()
        for ((c, byHost) in seq) {
            assertEquals(onHost.pick(c, byHost), onGuest.pick(c, byHost))
            assertEquals(onHost.roundResult(), onGuest.roundResult())
            if (onHost.roundResult() != null && !onHost.matchOver) {
                onHost.nextRound()
                onGuest.nextRound()
            }
        }
        assertEquals(onHost.hostWins, onGuest.hostWins)
        assertEquals(onHost.guestWins, onGuest.guestWins)
        assertEquals(onHost.matchOver, onGuest.matchOver)
    }
}
