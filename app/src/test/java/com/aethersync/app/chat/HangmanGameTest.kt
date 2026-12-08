package com.aethersync.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Stage 10 — Hangman rules + the shared word list contract. */
class HangmanGameTest {

    @Test
    fun `correct guess reveals letters without raising the gallows`() {
        val g = HangmanGame("rocket")
        assertTrue(g.guess('r'))
        assertTrue(g.guess('o'))
        assertEquals("ro____", g.mask)
        assertEquals(0, g.wrong)
    }

    @Test
    fun `wrong guess raises the gallows and repeats are rejected`() {
        val g = HangmanGame("comet")
        assertTrue(g.guess('z'))
        assertEquals(1, g.wrong)
        assertFalse(g.guess('z')) // already tried
        assertFalse(g.guess('1')) // not a letter
        assertEquals(1, g.wrong)
    }

    @Test
    fun `solving the word wins`() {
        val g = HangmanGame("sun")
        g.guess('s'); g.guess('u'); g.guess('n')
        assertTrue(g.over)
        assertTrue(g.won)
        assertEquals(0, g.wrong)
        assertFalse(g.guess('a')) // game over — no more guesses
    }

    @Test
    fun `six wrong guesses lose`() {
        val g = HangmanGame("ai")
        listOf('b', 'c', 'd', 'e', 'f', 'g').forEach { assertTrue(g.guess(it)) }
        assertTrue(g.over)
        assertFalse(g.won)
        assertEquals(WordList.MAX_WRONG, g.wrong)
    }

    @Test
    fun `case insensitive guesses`() {
        val g = HangmanGame("tiger")
        assertTrue(g.guess('T'))
        assertTrue(g.guess('I'))
        assertEquals("ti___", g.mask)
    }

    @Test
    fun `restore rebuilds state from a broadcast`() {
        val guest = HangmanGame("harbor")
        guest.restore("ha", 3)
        assertEquals("ha____", guest.mask)
        assertEquals(3, guest.wrong)
        assertTrue(guest.guess('r')) // still playable from restored state
    }

    // ------------------------------------------------------------ word list

    @Test
    fun `word list is a stable lowercase alphabet`() {
        assertTrue(WordList.words.size >= 60)
        WordList.words.forEach { w ->
            assertTrue("word '$w'", w.matches(Regex("[a-z]+")))
        }
        assertEquals(WordList.words[0], WordList.wordAt(0))
        assertEquals("", WordList.wordAt(99_999)) // out of range is safe
    }

    @Test
    fun `mask hides untried letters only`() {
        assertEquals("____", WordList.mask("java", ""))
        assertEquals("j_v_", WordList.mask("java", "jv"))
        assertEquals("java", WordList.mask("java", "java"))
        // banana: b? a✓ n? a✓ n? a✓ — every 'a' shows
        assertEquals("_a_a_a", WordList.mask("banana", "a"))
    }

    @Test
    fun `same index gives both devices the same word`() {
        val onHost = WordList.wordAt(17)
        val onGuest = WordList.wordAt(17)
        assertEquals(onHost, onGuest)
    }
}
