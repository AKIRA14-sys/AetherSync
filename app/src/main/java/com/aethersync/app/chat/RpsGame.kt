package com.aethersync.app.chat

/**
 * Pure Rock-Paper-Scissors logic (Stage 9), best of three (first to two
 * round wins). Picks are buffered on both devices: each phone shows its
 * own choice immediately but only REVEALS the pair once both are in —
 * so nobody can peek early. The host label 'X' style doesn't apply here:
 * wins are tracked per side (host/guest) and mapped to YOU/THEM in the UI.
 */
class RpsGame {

    var round: Int = 1
        private set
    var hostWins: Int = 0
        private set
    var guestWins: Int = 0
        private set

    /** null until that side locks a pick for the current round. */
    var hostPick: Char? = null
        private set
    var guestPick: Char? = null
        private set

    val matchOver: Boolean
        get() = hostWins >= WINS_NEEDED || guestWins >= WINS_NEEDED

    /** 'H' host, 'G' guest, 'D' draw, null while a pick is missing. */
    fun roundResult(): Char? {
        val h = hostPick ?: return null
        val g = guestPick ?: return null
        return when {
            h == g -> 'D'
            beats(h, g) -> 'H'
            else -> 'G'
        }
    }

    /**
     * Lock a pick for the current round. The SECOND pick to land resolves
     * the round and scores it — both devices take the same path, so the
     * tally can never diverge. False when already picked / match over.
     */
    fun pick(choice: Char, byHost: Boolean): Boolean {
        if (matchOver || choice !in CHOICES) return false
        if (byHost) {
            if (hostPick != null) return false
            hostPick = choice
        } else {
            if (guestPick != null) return false
            guestPick = choice
        }
        when (roundResult()) {
            'H' -> hostWins++
            'G' -> guestWins++
            else -> Unit // draw: nobody scores
        }
        return true
    }

    /** Advance to the next round once the current one is resolved. */
    fun nextRound(): Boolean {
        if (roundResult() == null || matchOver) return false
        round++
        hostPick = null
        guestPick = null
        return true
    }

    /** Full rematch (scores included). */
    fun reset() {
        round = 1
        hostWins = 0
        guestWins = 0
        hostPick = null
        guestPick = null
    }

    private fun beats(a: Char, b: Char): Boolean =
        (a == 'R' && b == 'S') || (a == 'P' && b == 'R') || (a == 'S' && b == 'P')

    companion object {
        const val WINS_NEEDED = 2
        val CHOICES = charArrayOf('R', 'P', 'S')

        fun label(c: Char?): String = when (c) {
            'R' -> "🪨"
            'P' -> "📄"
            'S' -> "✂️"
            else -> "…"
        }
    }
}
