package com.aethersync.app.qr

import android.graphics.Bitmap
import com.aethersync.app.protocol.Pairing
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import com.google.zxing.common.BitMatrix

/**
 * QR pairing codes.
 *
 * The QR payload carries ONLY the short-lived one-time pairing code —
 * no IP addresses, ports, device identifiers or other network information
 * (the TCP endpoint is discovered over Wi-Fi Direct instead).
 */
object QRManager {
    const val SCHEME = "swipedrop"
    const val HOST_AUTHORITY = "pair"

    /** Payload encoded into the QR image, e.g. `swipedrop://pair?code=483920`. */
    fun buildPayload(code: String): String = "$SCHEME://$HOST_AUTHORITY?code=$code"

    fun generatePairingQR(code: String, size: Int = 512): Bitmap {
        require(Pairing.isWellFormed(code)) { "invalid pairing code" }
        val bitMatrix = MultiFormatWriter().encode(
            buildPayload(code), BarcodeFormat.QR_CODE, size, size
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
        val query = uri.query ?: return null
        val params = query.split('&').associate { part ->
            val idx = part.indexOf('=')
            if (idx > 0) part.substring(0, idx) to part.substring(idx + 1) else part to ""
        }
        if (params.size != 1) return null
        val code = params["code"] ?: return null
        if (!Pairing.isWellFormed(code)) return null
        return PairingInfo(code = code)
    }

    data class PairingInfo(val code: String)
}
