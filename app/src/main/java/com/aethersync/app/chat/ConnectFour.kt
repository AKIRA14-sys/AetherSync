package com.aethersync.app.chat

/**
 * Pure Connect Four logic (Stage 9). 7 columns x 6 rows, row 0 is the
 * TOP row — gravity finds the lowest empty cell. Host plays 'X', guest
 * 'O', exactly like Tic-Tac-Toe, so both devices apply the same column
 * drops and always reach identical boards.
 */
class ConnectFour {

    /** 42 cells row-major (row * 7 + col); '_' empty. */
    val cells: CharArray = CharArray(ROWS * COLS) { EMPTY }

    var hostWins: Int = 0
        private set
    var guestWins: Int = 0
        private set
    var draws: Int = 0
        private set

    val turn: Char?
        get() = if (isOver) null else if (moveCount % 2 == 0) 'X' else 'O'

    val moveCount: Int
        get() = cells.count { it != EMPTY }

    val isOver: Boolean
        get() = winningLine() != null || cells.all { it != EMPTY }

    /** The lowest empty row for [col], or -1 when full. */
    fun landingRow(col: Int): Int {
        if (col !in 0 until COLS) return -1
        for (row in ROWS - 1 downTo 0) {
            if (cells[row * COLS + col] == EMPTY) return row
        }
        return -1
    }

    /** Four-in-a-row indices from the last drop, or null. */
    fun winningLine(): IntArray? {
        // Only the cell that just changed can complete a line; scanning the
        // whole board is cheap enough (42 cells) and immune to bookkeeping
        // bugs — scan everything.
        for (row in 0 until ROWS) {
            for (col in 0 until COLS) {
                val mark = cells[row * COLS + col]
                if (mark == EMPTY) continue
                for ((dr, dc) in DIRS) {
                    val line = IntArray(4)
                    var ok = true
                    for (i in 0 until 4) {
                        val r = row + dr * i
                        val c = col + dc * i
                        if (r !in 0 until ROWS || c !in 0 until COLS ||
                            cells[r * COLS + c] != mark
                        ) {
                            ok = false
                            break
                        }
                        line[i] = r * COLS + c
                    }
                    if (ok) return line
                }
            }
        }
        return null
    }

    /**
     * Drop [byHost]'s disc into [col]. False when the column is full,
     * it is not that side's turn, or the game is already over.
     */
    fun drop(col: Int, byHost: Boolean): Boolean {
        if (isOver) return false
        val mark = if (byHost) 'X' else 'O'
        if (turn != mark) return false
        val row = landingRow(col)
        if (row < 0) return false
        cells[row * COLS + col] = mark
        when (winner()) {
            'X' -> hostWins++
            'O' -> guestWins++
            else -> if (isOver) draws++
        }
        return true
    }

    fun winner(): Char? = winningLine()?.let { cells[it[0]] }

    fun reset() {
        for (i in cells.indices) cells[i] = EMPTY
    }

    companion object {
        const val EMPTY = '_'
        const val COLS = 7
        const val ROWS = 6
        private val DIRS = listOf(0 to 1, 1 to 0, 1 to 1, 1 to -1)
    }
}
