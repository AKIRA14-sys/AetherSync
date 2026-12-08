package com.aethersync.app.chat

/**
 * Shared offline word list (Stage 10). Bundled identically into both APKs
 * — the host only ever sends an INDEX, never the word itself, so the
 * answer can't leak on the wire.
 */
object WordList {

    val words: List<String> = listOf(
        "android", "battery", "bridge", "camera", "candle", "castle",
        "circle", "coffee", "comet", "dragon", "eagle", "engine",
        "forest", "galaxy", "garden", "guitar", "hammer", "island",
        "jungle", "kettle", "ladder", "lantern", "lemon", "liver",
        "magnet", "market", "meadow", "mirror", "monkey", "motor",
        "ocean", "orbit", "pencil", "piano", "pillow", "planet",
        "pocket", "python", "queue", "rabbit", "rocket", "router",
        "saddle", "shadow", "silver", "spider", "stone", "storm",
        "tiger", "ticket", "tunnel", "turtle", "unicorn", "velvet",
        "walnut", "whale", "window", "winter", "yellow", "zebra",
        "breeze", "canyon", "copper", "feather", "glacier", "harbor",
        "jacket", "marble", "pebble", "rainbow", "river", "summit",
        "thunder", "violet", "willow", "zephyr"
    )

    const val MAX_WRONG = 6

    fun wordAt(idx: Int): String = words.getOrElse(idx) { "" }

    fun isValidGuess(letter: Char, guesses: String): Boolean =
        letter in 'a'..'z' && letter !in guesses

    /** Revealed mask for a word given the letters tried so far. */
    fun mask(word: String, guesses: String): String =
        word.map { if (it == ' ' || it in guesses) it else '_' }.joinToString("")
}
