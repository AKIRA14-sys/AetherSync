package com.aethersync.app.protocol

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * One-time pairing codes: generation, format checks, expiry, attempt
 * rate-limiting and handshake throttling. Pure JVM for unit testing.
 */
object Pairing {
    const val CODE_LENGTH = 6
    const val TTL_MILLIS = 120_000L        // codes are short-lived
    const val MAX_ATTEMPTS = 5             // failed attempts before lockout
    const val LOCKOUT_MILLIS = 60_000L
    /** Handshake failures allowed per window before the host stops accepting. */
    const val MAX_HANDSHAKE_FAILURES = 5
    const val HANDSHAKE_WINDOW_MILLIS = 60_000L

    private val random = SecureRandom()

    /** A fresh numeric one-time code, e.g. "483920". */
    fun generateCode(): String = buildString {
        repeat(CODE_LENGTH) { append(('0'.code + random.nextInt(10)).toChar()) }
    }

    fun isWellFormed(code: String?): Boolean =
        code != null && code.length == CODE_LENGTH && code.all { it in '0'..'9' }

    /** Constant-time equality for secrets. */
    fun secretEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
}
