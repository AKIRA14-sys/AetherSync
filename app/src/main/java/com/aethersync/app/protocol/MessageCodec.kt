package com.aethersync.app.protocol

import java.util.Base64

/**
 * Wire format for control messages.
 *
 * A message is one UTF-8 line:  `SDP1 <TYPE> key=<base64 value> ...`
 * Base64 values keep arbitrary bytes (file names, reasons) safe inside the
 * space-separated format. This codec is pure JVM so it is unit-testable
 * without the Android framework.
 */
data class ControlMessage(
    val type: String,
    val fields: Map<String, String> = emptyMap()
) {
    fun encode(): String = buildString {
        append(PREFIX)
        append(' ')
        append(type)
        for ((key, value) in fields) {
            append(' ')
            append(key)
            append('=')
            append(BASE64.encodeToString(value.toByteArray(Charsets.UTF_8)))
        }
    }

    fun field(name: String): String? = fields[name]

    fun requireField(name: String): String =
        fields[name] ?: throw IllegalArgumentException("missing field '$name' in $type")

    fun intField(name: String): Int? = fields[name]?.toIntOrNull()

    fun longField(name: String): Long? = fields[name]?.toLongOrNull()

    companion object {
        const val PREFIX = "SDP1"
        private val BASE64: Base64.Encoder = Base64.getEncoder()
        private val BASE64_DECODER: Base64.Decoder = Base64.getDecoder()

        /** Maximum length of one encoded control line (bytes). */
        const val MAX_LINE_BYTES = 16 * 1024

        /** Maximum number of key=value fields per line (hostile-input bound). */
        const val MAX_FIELDS = 32

        fun decode(line: String): ControlMessage? {
            val parts = line.split(' ')
            if (parts.size < 2) return null
            if (parts[0] != PREFIX) return null
            val type = parts[1]
            if (type.isEmpty() || type.length > 32) return null
            if (parts.size == 2) return ControlMessage(type)
            if (parts.size - 2 > MAX_FIELDS) return null

            val fields = LinkedHashMap<String, String>(parts.size - 2)
            for (i in 2 until parts.size) {
                val token = parts[i]
                val idx = token.indexOf('=')
                if (idx <= 0) return null
                val key = token.substring(0, idx)
                if (key !in fields) {
                    // First occurrence wins; duplicates are ignored instead of
                    // silently overwriting (last-wins is attacker-friendly).
                    val raw = token.substring(idx + 1)
                    val value = try {
                        String(BASE64_DECODER.decode(raw), Charsets.UTF_8)
                    } catch (e: IllegalArgumentException) {
                        return null
                    }
                    fields[key] = value
                }
            }
            return ControlMessage(type, fields)
        }
    }
}
