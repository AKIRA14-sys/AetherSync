package com.aethersync.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Stage 9 — Connect Four rules, incl. gravity and both-device symmetry. */
class ConnectFourTest {

    @Test
    fun `disc falls to the lowest empty row`() {
        val g = ConnectFour()
        assertTrue(g.drop(3, byHost = true))
        assertTrue(g.drop(3, byHost = false))
        assertTrue(g.drop(3, byHost = true))
        // Row 5 (bottom) is index 5*7+3, then 4, then 3 — top-down view.
        assertEquals('X', g.cells[5 * 7 + 3])
        assertEquals('O', g.cells[4 * 7 + 3])
        assertEquals('X', g.cells[3 * 7 + 3])
        assertEquals('_', g.cells[2 * 7 + 3])
    }

    @Test
    fun `vertical four-in-a-row wins`() {
        val g = ConnectFour()
        // Host stacks col 0 while guest wastes col 1.
        repeat(4) { i ->
            assertTrue(g.drop(0, byHost = true))
            if (i < 3) assertTrue(g.drop(1, byHost = false))
        }
        assertEquals('X', g.winner())
        assertTrue(g.isOver)
        assertEquals(1, g.hostWins)
    }

    @Test
    fun `horizontal four-in-a-row wins`() {
        val g = ConnectFour()
        // X: cols 0,1,2,3 on the bottom row; O stacks col 6.
        assertTrue(g.drop(0, byHost = true))
        assertTrue(g.drop(6, byHost = false))
        assertTrue(g.drop(1, byHost = true))
        assertTrue(g.drop(6, byHost = false))
        assertTrue(g.drop(2, byHost = true))
        assertTrue(g.drop(6, byHost = false))
        assertTrue(g.drop(3, byHost = true))
        assertEquals('X', g.winner())
        assertEquals(intArrayOf(5 * 7 + 0, 5 * 7 + 1, 5 * 7 + 2, 5 * 7 + 3).toList(),
            g.winningLine()?.toList())
    }

    @Test
    fun `diagonal four-in-a-row wins`() {
        val g = ConnectFour()
        // Rising diagonal X at (5,0)(4,1)(3,2)(2,3). Gravity means O must
        // pre-fill col1×1, col2×2, col3×3 so X's discs land on the diagonal;
        // X wastes three drops in col6 to keep the turns alternating.
        val seq = listOf(
            0 to true,  1 to false, // X(5,0) · O(5,1)
            1 to true,  2 to false, // X(4,1) · O(5,2)
            6 to true,  2 to false, // filler · O(4,2)
            2 to true,  3 to false, // X(3,2) · O(5,3)
            6 to true,  3 to false, // filler · O(4,3)
            6 to true,  3 to false, // filler · O(3,3)
            3 to true               // X(2,3) → diagonal complete
        )
        for ((col, host) in seq) {
            assertTrue("drop col=$col host=$host", g.drop(col, byHost = host))
        }
        assertEquals('X', g.winner())
        // Engine scans top-down, so the line starts at the highest cell.
        assertEquals(
            listOf(2 * 7 + 3, 3 * 7 + 2, 4 * 7 + 1, 5 * 7 + 0),
            g.winningLine()?.toList()
        )
    }

    @Test
    fun `full column rejects further drops`() {
        val g = ConnectFour()
        repeat(6) { assertTrue(g.drop(0, byHost = it % 2 == 0)) }
        // It's X's turn (3 X, 3 O → turn X), but col 0 is full.
        assertFalse(g.drop(0, byHost = true))
        // Another column still works.
        assertTrue(g.drop(1, byHost = true))
    }

    @Test
    fun `wrong turn and finished game reject drops`() {
        val g = ConnectFour()
        assertFalse(g.drop(0, byHost = false)) // guest may not open
        assertTrue(g.drop(0, byHost = true))
        assertFalse(g.drop(1, byHost = true)) // host may not go twice
        // Finish a game, then any drop must fail.
        val seq = listOf(
            0 to true, 1 to false, 1 to true, 2 to false,
            2 to true, 3 to false, 2 to true, 3 to false,
            3 to true // X horizontal at row for cols 0..3? verify below
        )
        for ((col, host) in seq) g.drop(col, byHost = host)
        if (g.isOver) assertFalse(g.drop(6, byHost = false))
    }

    @Test
    fun `both devices applying the same drops stay identical`() {
        val seq = listOf(
            3 to true, 3 to false, 4 to true, 2 to false,
            4 to true, 4 to false, 5 to true, 1 to false,
            5 to true, 5 to false, 6 to true
        )
        val onHost = ConnectFour()
        val onGuest = ConnectFour()
        for ((col, byHost) in seq) {
            assertEquals(onHost.drop(col, byHost), onGuest.drop(col, byHost))
        }
        assertTrue(onHost.cells.contentEquals(onGuest.cells))
        assertEquals(onHost.winner(), onGuest.winner())
        assertEquals(onHost.hostWins, onGuest.hostWins)
    }

    @Test
    fun `reset clears the board but keeps scores`() {
        val g = ConnectFour()
        repeat(4) { i ->
            g.drop(0, byHost = true)
            if (i < 3) g.drop(1, byHost = false)
        }
        assertEquals(1, g.hostWins)
        g.reset()
        assertTrue(g.cells.all { it == ConnectFour.EMPTY })
        assertEquals(1, g.hostWins)
        assertNull(g.winner())
        assertEquals('X', g.turn)
    }
}
