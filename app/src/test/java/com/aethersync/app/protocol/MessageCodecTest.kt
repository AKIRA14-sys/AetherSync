package com.aethersync.app.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageCodecTest {

    @Test
    fun roundTrip_simpleFields() {
        val original = ControlMessage(
            "OFFER",
            mapOf("id" to "abc-123", "count" to "3")
        )
        val decoded = ControlMessage.decode(original.encode())
        assertEquals(original, decoded)
    }

    @Test
    fun roundTrip_hostileValues() {
        // Spaces, '=', newlines and unicode in values must survive.
        val original = ControlMessage(
            "FILE_HEAD",
            mapOf(
                "name" to "my file = v2 (final).jpg",
                "note" to "line1\nline2\ttab",
                "emoji" to "drop ✦ 文件"
            )
        )
        val decoded = ControlMessage.decode(original.encode())
        assertEquals(original, decoded)
    }

    @Test
    fun decode_rejectsWrongPrefix() {
        assertNull(ControlMessage.decode("NOPE TYPE a=1"))
        assertNull(ControlMessage.decode(""))
        assertNull(ControlMessage.decode("SDP1"))
    }

    @Test
    fun decode_rejectsBadBase64() {
        assertNull(ControlMessage.decode("SDP1 OFFER key=!!!not-base64!!!"))
    }

    @Test
    fun decode_rejectsMissingKey() {
        // '=value' has an empty key.
        assertNull(ControlMessage.decode("SDP1 OFFER =value"))
    }

    @Test
    fun decode_noFieldsIsAllowed() {
        val decoded = ControlMessage.decode("SDP1 ACCEPT")
        assertEquals("ACCEPT", decoded?.type)
        assertTrue(decoded?.fields.isNullOrEmpty())
    }

    @Test
    fun decode_valueWithEmbeddedEqualsSurvives() {
        val original = ControlMessage("X", mapOf("v" to "a=b=c"))
        val decoded = ControlMessage.decode(original.encode())
        assertEquals("a=b=c", decoded?.field("v"))
    }

    @Test
    fun encode_isSingleLine() {
        val encoded = ControlMessage("X", mapOf("v" to "with space")).encode()
        assertTrue(encoded.none { it == '\n' || it == '\r' })
    }
}
