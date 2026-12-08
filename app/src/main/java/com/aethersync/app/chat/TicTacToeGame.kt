package com.aethersync.app.chat

/**
 * Pure Tic-Tac-Toe logic for the Stage-7 chat game. No Android, no
 * networking — both devices run the same deterministic rules over the
 * same move list, so the boards can never disagree.
 *
 * Marks: the HOST device is always X and moves first; the guest is O.
 * Scores survive rematches (session-scoped only — nothing is persisted).
 */
class TicTacToeGame(val hostIsX: Boolean) {

    /** 9 cells: '_' empty, 'X' or 'O'. Indexed row-major. */
    val cells: CharArray = CharArray(9) { EMPTY }

    var xWins: Int = 0
        private set
    var oWins: Int = 0
        private set
    var draws: Int = 0
        private set

    /** 'X' / 'O' whose turn it is, or null once the game is over. */
    val turn: Char?
        get() = if (isOver) null else if (moveCount % 2 == 0) 'X' else 'O'

    val isOver: Boolean
        get() = winner() != null || cells.all { it != EMPTY }

    val moveCount: Int
        get() = cells.count { it != EMPTY }

    /** The mark this device plays ('X' on the host, 'O' on the guest). */
    val myMark: Char get() = if (hostIsX) 'X' else 'O'

    val myTurn: Boolean
        get() = !isOver && turn == myMark

    /** Winner line indices (for highlighting), or null. */
    fun winningLine(): IntArray? {
        for (line in LINES) {
            val a = cells[line[0]]
            if (a != EMPTY && a == cells[line[1]] && a == cells[line[2]]) {
                return line
            }
        }
        return null
    }

    fun winner(): Char? = winningLine()?.let { cells[it[0]] }

    /**
     * Apply a move for [byHost]'s mark. Returns false (and changes
     * nothing) when the cell is taken, it is not that side's turn, or
     * the game is already over.
     */
    fun play(cell: Int, byHost: Boolean): Boolean {
        if (cell !in 0..8) return false
        if (isOver) return false
        val mark = if (byHost) 'X' else 'O'
        if (turn != mark) return false
        if (cells[cell] != EMPTY) return false
        cells[cell] = mark
        when (winner()) {
            'X' -> xWins++
            'O' -> oWins++
            else -> if (isOver) draws++
        }
        return true
    }

    /** Clear the board for a rematch; scores carry over. */
    fun reset() {
        for (i in cells.indices) cells[i] = EMPTY
    }

    companion object {
        const val EMPTY = '_'
        private val LINES = arrayOf(
            intArrayOf(0, 1, 2), intArrayOf(3, 4, 5), intArrayOf(6, 7, 8),
            intArrayOf(0, 3, 6), intArrayOf(1, 4, 7), intArrayOf(2, 5, 8),
            intArrayOf(0, 4, 8), intArrayOf(2, 4, 6)
        )
    }
}
