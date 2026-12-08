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

    // ------------------------------------------- stage 12: silent Wi-Fi join

    @Test
    fun parseQR_withWifiCredentials_returnsThem() {
        val payload = QRManager.buildPayload("483920", "DIRECT-xy-ABC123", "hunter2secret")
        val info = QRManager.parseQR(payload)
        assertNotNull(info)
        assertEquals("483920", info?.code)
        assertEquals("DIRECT-xy-ABC123", info?.ssid)
        assertEquals("hunter2secret", info?.psk)
    }

    @Test
    fun parseQR_wifiCredentialsWithSpecialCharacters_roundTrip() {
        val ssid = "DIRECT-xy A+B/C"
        val psk = "pass word+with&symbols"
        val info = QRManager.parseQR(QRManager.buildPayload("111222", ssid, psk))
        assertEquals(ssid, info?.ssid)
        assertEquals(psk, info?.psk)
    }

    @Test
    fun parseQR_ssidWithoutPsk_isRejected() {
        // A half pair cannot join anything — reject rather than guess.
        assertNull(QRManager.parseQR("swipedrop://pair?code=123456&ssid=DIRECT-xy-ABC"))
        assertNull(QRManager.parseQR("swipedrop://pair?code=123456&psk=secretpass"))
    }

    @Test
    fun parseQR_unknownParametersStillRejected_evenWithWifiPair() {
        assertNull(
            QRManager.parseQR(
                "swipedrop://pair?code=123456&ssid=DIRECT-xy-ABC&psk=secretpass&ip=10.0.0.1"
            )
        )
    }

    @Test
    fun parseQR_wifiParamsWithoutCode_areRejected() {
        assertNull(QRManager.parseQR("swipedrop://pair?ssid=DIRECT-xy-ABC&psk=secretpass"))
    }
}
