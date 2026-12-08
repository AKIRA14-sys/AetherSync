package com.aethersync.app.chat

/**
 * Pure Hangman rules (Stage 10). The HOST device owns the game object
 * and broadcasts full state after every guess; the guest only renders —
 * so the two screens can never drift.
 */
class HangmanGame(val word: String) {

    var guesses: String = ""
        private set
    var wrong: Int = 0
        private set

    val mask: String
        get() = WordList.mask(word, guesses)

    val over: Boolean
        get() = wrong >= WordList.MAX_WRONG || !mask.contains('_')

    val won: Boolean
        get() = over && wrong < WordList.MAX_WRONG

    /**
     * Try a letter. Returns false when invalid (repeat, non-letter, or
     * the game is already over). Correct guesses change only the mask;
     * wrong ones raise the gallows.
     */
    fun guess(letter: Char): Boolean {
        if (over) return false
        val c = letter.lowercaseChar()
        if (!WordList.isValidGuess(c, guesses)) return false
        guesses += c
        if (c !in word) wrong++
        return true
    }

    /** Restore from a broadcast STATE message (guest side / re-sync). */
    fun restore(guesses: String, wrong: Int) {
        this.guesses = guesses.filter { it in 'a'..'z' }
        this.wrong = wrong.coerceIn(0, WordList.MAX_WRONG)
    }
}
