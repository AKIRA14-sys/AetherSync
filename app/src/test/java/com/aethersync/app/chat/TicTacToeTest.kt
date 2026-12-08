package com.aethersync.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Stage 7 — Tic-Tac-Toe rules. Both phones run this exact logic over the
 * same move list, so these tests protect the sync guarantee too: any
 * divergence in rules would desync the two boards.
 */
class TicTacToeTest {

    private fun hostWinRow(): TicTacToeGame {
        // Host (X): 0, guest (O): 3, X: 1, O: 4, X: 2 -> top row.
        val g = TicTacToeGame(hostIsX = true)
        assertTrue(g.play(0, byHost = true))
        assertTrue(g.play(3, byHost = false))
        assertTrue(g.play(1, byHost = true))
        assertTrue(g.play(4, byHost = false))
        assertTrue(g.play(2, byHost = true))
        return g
    }

    @Test
    fun `host wins with top row`() {
        val g = hostWinRow()
        assertEquals('X', g.winner())
        assertTrue(g.isOver)
        assertEquals(1, g.xWins)
        assertEquals(0, g.oWins)
        assertEquals(intArrayOf(0, 1, 2).toList(), g.winningLine()?.toList())
    }

    @Test
    fun `guest wins with diagonal`() {
        // O takes the anti-diagonal 2,4,6 while X builds elsewhere.
        val g = TicTacToeGame(hostIsX = true)
        assertTrue(g.play(0, byHost = true))
        assertTrue(g.play(2, byHost = false))
        assertTrue(g.play(1, byHost = true))
        assertTrue(g.play(4, byHost = false))
        assertTrue(g.play(8, byHost = true))
        assertTrue(g.play(6, byHost = false))
        assertEquals('O', g.winner())
        assertEquals(0, g.xWins)
        assertEquals(1, g.oWins)
        assertNull(g.turn)
    }

    @Test
    fun `full board without winner is a draw`() {
        // Legal alternating sequence ending full with no line:
        // final board  XOX / XOO / OXX
        val g = TicTacToeGame(hostIsX = true)
        val moves = listOf(
            0 to true, 1 to false, 2 to true, 4 to false, 3 to true,
            5 to false, 7 to true, 6 to false, 8 to true
        )
        for ((cell, host) in moves) {
            assertTrue("move $cell by host=$host", g.play(cell, byHost = host))
        }
        assertNull(g.winner())
        assertTrue(g.isOver)
        assertEquals(1, g.draws)
    }

    @Test
    fun `occupied cell is rejected`() {
        val g = TicTacToeGame(hostIsX = true)
        assertTrue(g.play(4, byHost = true))
        assertFalse(g.play(4, byHost = false))
        assertFalse(g.play(4, byHost = true)) // also not your turn
    }

    @Test
    fun `wrong turn is rejected`() {
        val g = TicTacToeGame(hostIsX = true)
        assertTrue(g.play(0, byHost = true))
        assertFalse(g.play(1, byHost = true)) // host moving twice
        assertTrue(g.play(1, byHost = false))
    }

    @Test
    fun `moves after game over are rejected`() {
        val g = hostWinRow()
        assertFalse(g.play(8, byHost = false))
        assertEquals('X', g.winner())
    }

    @Test
    fun `out of range cell is rejected`() {
        val g = TicTacToeGame(hostIsX = true)
        assertFalse(g.play(-1, byHost = true))
        assertFalse(g.play(9, byHost = true))
    }

    @Test
    fun `guest mark is O and turn starts with host`() {
        val host = TicTacToeGame(hostIsX = true)
        val guest = TicTacToeGame(hostIsX = false)
        assertEquals('X', host.myMark)
        assertEquals('O', guest.myMark)
        assertEquals('X', host.turn)
        assertEquals('X', guest.turn) // both agree: X (host) moves first
        assertTrue(host.myTurn)
        assertFalse(guest.myTurn)
    }

    @Test
    fun `rematch keeps scores and clears the board`() {
        val g = hostWinRow()
        g.reset()
        assertTrue(g.cells.all { it == TicTacToeGame.EMPTY })
        assertEquals(1, g.xWins)      // score carries over
        assertNull(g.winner())
        assertEquals('X', g.turn)     // host opens again
        assertTrue(g.play(0, byHost = true))
    }

    @Test
    fun `guest applies host moves identically`() {
        // Simulate both devices applying the same ordered move list:
        // host device and guest device must end in identical states.
        val moves = listOf(
            0 to true, 4 to false, 1 to true, 5 to false, 2 to true
        )
        val onHost = TicTacToeGame(hostIsX = true)
        val onGuest = TicTacToeGame(hostIsX = false)
        for ((cell, byHost) in moves) {
            assertTrue(onHost.play(cell, byHost))
            assertTrue(onGuest.play(cell, byHost))
        }
        assertTrue(onHost.cells.contentEquals(onGuest.cells))
        assertEquals(onHost.winner(), onGuest.winner())
        assertEquals(onHost.xWins, onGuest.xWins)
        assertEquals(onHost.oWins, onGuest.oWins)
    }
}
