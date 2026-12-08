package com.aethersync.app.qr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QRManagerTest {

    @Test
    fun parseQR_validPairingPayload_returnsCode() {
        val info = QRManager.parseQR("swipedrop://pair?code=483920")
        assertNotNull(info)
        assertEquals("483920", info?.code)
    }

    @Test
    fun parseQR_isCaseInsensitiveOnSchemeAndAuthority() {
        val info = QRManager.parseQR("SwipeDrop://Pair?code=123456")
        assertEquals("123456", info?.code)
    }

    @Test
    fun parseQR_wrongScheme_returnsNull() {
        // The old AetherSync payload (which leaked IP/port) must not parse.
        assertNull(QRManager.parseQR("aethersync://192.168.1.50:8888/session_123"))
        assertNull(QRManager.parseQR("http://swipedrop/pair?code=123456"))
    }

    @Test
    fun parseQR_missingCode_returnsNull() {
        assertNull(QRManager.parseQR("swipedrop://pair"))
        assertNull(QRManager.parseQR("swipedrop://pair?code="))
    }

    @Test
    fun parseQR_malformedCode_returnsNull() {
        assertNull(QRManager.parseQR("swipedrop://pair?code=12345"))
        assertNull(QRManager.parseQR("swipedrop://pair?code=1234567"))
        assertNull(QRManager.parseQR("swipedrop://pair?code=abcdef"))
    }

    @Test
    fun parseQR_extraParametersAreRejected() {
        // Nothing beyond the code may be smuggled into the payload.
        assertNull(QRManager.parseQR("swipedrop://pair?code=123456&ip=10.0.0.1"))
    }

    @Test
    fun parseQR_garbage_returnsNull() {
        assertNull(QRManager.parseQR("not a url at all"))
        assertNull(QRManager.parseQR(""))
    }

    @Test
    fun buildPayload_containsOnlyTheCode() {
        val payload = QRManager.buildPayload("654321")
        assertEquals("swipedrop://pair?code=654321", payload)
        // No network info in the payload: the authority must carry no
        // host, port or IP (only the fixed "pair" marker).
        assertTrue(!payload.contains("192.168"))
        val authority = payload.substringAfter("//").substringBefore('?')
        assertTrue(!authority.contains(":"))
        assertTrue(!authority.contains("."))
        val parsed = QRManager.parseQR(payload)
        assertEquals("654321", parsed?.code)
    }
}
