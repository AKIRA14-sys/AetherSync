package com.aethersync.app.qr

import android.graphics.Bitmap
import com.aethersync.app.protocol.Pairing
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import com.google.zxing.common.BitMatrix

/**
 * QR pairing codes.
 *
 * The QR payload carries the short-lived one-time pairing code and — when
 * the host's temporary Wi-Fi network is already up — its SSID + passphrase,
 * so the joiner can join that network automatically (Xender-style, no
 * system invitation and no password typed). It never carries IP addresses,
 * ports or device identifiers; the TCP endpoint is derived from the
 * network itself.
 */
object QRManager {
    const val SCHEME = "swipedrop"
    const val HOST_AUTHORITY = "pair"

    private const val PARAM_CODE = "code"
    private const val PARAM_SSID = "ssid"
    private const val PARAM_PSK = "psk"

    /** Payload encoded into the QR image, e.g. `swipedrop://pair?code=483920`. */
    fun buildPayload(code: String, ssid: String? = null, psk: String? = null): String =
        buildString {
            append("$SCHEME://$HOST_AUTHORITY?$PARAM_CODE=$code")
            if (!ssid.isNullOrEmpty() && !psk.isNullOrEmpty()) {
                append("&$PARAM_SSID=").append(encode(ssid))
                append("&$PARAM_PSK=").append(encode(psk))
            }
        }

    fun generatePairingQR(
        code: String,
        ssid: String? = null,
        psk: String? = null,
        size: Int = 512
    ): Bitmap {
        require(Pairing.isWellFormed(code)) { "invalid pairing code" }
        val bitMatrix = MultiFormatWriter().encode(
            buildPayload(code, ssid, psk), BarcodeFormat.QR_CODE, size, size
        )
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565)
        for (x in 0 until size) {
            for (y in 0 until size) {
                bitmap.setPixel(
                    x, y,
                    if (bitMatrix[x, y]) android.graphics.Color.BLACK
                    else android.graphics.Color.WHITE
                )
            }
        }
        return bitmap
    }

    /**
     * Strictly parses a scanned string. Returns null for anything that is
     * not a well-formed SwipeDrop pairing payload.
     */
    fun parseQR(scannedText: String): PairingInfo? {
        val uri = try {
            java.net.URI(scannedText)
        } catch (e: Exception) {
            return null
        }
        if (!uri.scheme.equals(SCHEME, ignoreCase = true)) return null
        if (!uri.authority.equals(HOST_AUTHORITY, ignoreCase = true)) return null
        // RAW query: getQuery() would decode %26 etc. into literal '&' and
        // corrupt the parameter split for credentials with special chars.
        val query = uri.rawQuery ?: return null
        val params = query.split('&').associate { part ->
            val idx = part.indexOf('=')
            if (idx > 0) part.substring(0, idx) to part.substring(idx + 1) else part to ""
        }
        // Only the code plus optional Wi-Fi credentials may appear —
        // anything else (IPs, ports, ids) makes the payload invalid.
        if (!params.keys.all { it in setOf(PARAM_CODE, PARAM_SSID, PARAM_PSK) }) return null
        val code = params[PARAM_CODE] ?: return null
        if (!Pairing.isWellFormed(code)) return null
        val ssid = params[PARAM_SSID]?.let { decode(it) }.orEmpty().ifEmpty { null }
        val psk = params[PARAM_PSK]?.let { decode(it) }.orEmpty().ifEmpty { null }
        // Credentials are all-or-nothing: a half pair cannot join anything.
        if ((ssid == null) != (psk == null)) return null
        return PairingInfo(code = code, ssid = ssid, psk = psk)
    }

    private fun encode(value: String): String =
        java.net.URLEncoder.encode(value, Charsets.UTF_8.name())

    private fun decode(value: String): String =
        java.net.URLDecoder.decode(value, Charsets.UTF_8.name())

    data class PairingInfo(
        val code: String,
        /** Host's temporary network — the joiner connects to it silently. */
        val ssid: String? = null,
        val psk: String? = null
    )
}
