package com.aethersync.app.network

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Local-only hotspot helper for Xender-style hosting.
 *
 * API 26+ [WifiManager.startLocalOnlyHotspot]. The reservation is held until
 * [close] so the hotspot stays up for the whole session. A generation token
 * invalidates callbacks from an older start request; this matters when the
 * user stops hosting while Android is still starting the hotspot.
 */
class HotspotManager(context: Context) {

    private val appContext = context.applicationContext
    private val wifiManager =
        appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val reservationRef =
        AtomicReference<WifiManager.LocalOnlyHotspotReservation?>(null)
    private var generation = 0L

    data class Credentials(val ssid: String, val passphrase: String)

    /**
     * Starts a local-only hotspot. [onResult] receives credentials on success
     * and null on failure. Callbacks are posted to the main thread.
     */
    @SuppressLint("MissingPermission") // CHANGE_WIFI_STATE is in the manifest
    fun start(onResult: (Credentials?) -> Unit) {
        val terminal = AtomicBoolean(false)
        val attempt = invalidateAndRelease()

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            Log.w(TAG, "startLocalOnlyHotspot requires API 26+")
            deliver(attempt, terminal, null, onResult)
            return
        }

        try {
            wifiManager.startLocalOnlyHotspot(
                object : WifiManager.LocalOnlyHotspotCallback() {
                    override fun onStarted(
                        reservation: WifiManager.LocalOnlyHotspotReservation
                    ) {
                        // Stop/End may have happened while Android was starting.
                        // In that case this reservation belongs to a dead host
                        // attempt and must be closed immediately.
                        if (!acceptReservation(attempt, reservation)) {
                            closeReservation(reservation)
                            return
                        }
                        val creds = readCredentials(reservation)
                        if (creds == null) {
                            Log.w(TAG, "hotspot started but credentials unreadable")
                            if (releaseReservation(attempt, reservation)) {
                                closeReservation(reservation)
                                deliver(attempt, terminal, null, onResult)
                            } else {
                                closeReservation(reservation)
                            }
                        } else {
                            Log.i(TAG, "hotspot started ssid=${creds.ssid}")
                            deliver(attempt, terminal, creds, onResult)
                        }
                    }

                    override fun onFailed(reason: Int) {
                        Log.w(TAG, "startLocalOnlyHotspot failed reason=$reason")
                        deliver(attempt, terminal, null, onResult)
                    }

                    override fun onStopped() {
                        synchronized(lock) {
                            if (attempt == generation) reservationRef.set(null)
                        }
                        Log.i(TAG, "local-only hotspot stopped")
                    }
                },
                mainHandler
            )
        } catch (e: Exception) {
            Log.e(TAG, "startLocalOnlyHotspot exception: ${e.message}")
            deliver(attempt, terminal, null, onResult)
        }
    }

    /** Stops the hotspot and invalidates any pending start callback. */
    fun close() {
        invalidateAndRelease()
    }

    fun isActive(): Boolean = reservationRef.get() != null

    /** Invalidates pending callbacks and releases the current reservation. */
    private fun invalidateAndRelease(): Long {
        val old: WifiManager.LocalOnlyHotspotReservation?
        val attempt: Long
        synchronized(lock) {
            generation += 1
            attempt = generation
            old = reservationRef.getAndSet(null)
        }
        if (old != null) closeReservation(old)
        return attempt
    }

    private fun acceptReservation(
        attempt: Long,
        reservation: WifiManager.LocalOnlyHotspotReservation
    ): Boolean = synchronized(lock) {
        if (attempt != generation) {
            false
        } else {
            reservationRef.set(reservation)
            true
        }
    }

    private fun releaseReservation(
        attempt: Long,
        reservation: WifiManager.LocalOnlyHotspotReservation
    ): Boolean = synchronized(lock) {
        if (attempt != generation) {
            false
        } else {
            if (reservationRef.get() === reservation) reservationRef.set(null)
            true
        }
    }

    private fun isCurrent(attempt: Long): Boolean = synchronized(lock) {
        attempt == generation
    }

    private fun deliver(
        attempt: Long,
        terminal: AtomicBoolean,
        result: Credentials?,
        onResult: (Credentials?) -> Unit
    ) {
        mainHandler.post {
            if (!terminal.compareAndSet(false, true) || !isCurrent(attempt)) return@post
            onResult(result)
        }
    }

    private fun closeReservation(reservation: WifiManager.LocalOnlyHotspotReservation) {
        try {
            reservation.close()
            Log.i(TAG, "hotspot reservation closed")
        } catch (e: Exception) {
            Log.w(TAG, "reservation.close failed: ${e.message}")
        }
    }

    /** Reads credentials without changing their significant whitespace. */
    @Suppress("DEPRECATION")
    private fun readCredentials(
        reservation: WifiManager.LocalOnlyHotspotReservation
    ): Credentials? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val soft = reservation.softApConfiguration ?: return null
                val ssid = cleanCredential(soft.ssid) ?: return null
                val psk = cleanCredential(soft.passphrase) ?: return null
                Credentials(ssid, psk)
            } else {
                val conf = reservation.wifiConfiguration ?: return null
                val ssid = cleanCredential(conf.SSID) ?: return null
                val psk = cleanCredential(conf.preSharedKey) ?: return null
                Credentials(ssid, psk)
            }
        } catch (e: Exception) {
            Log.w(TAG, "readCredentials: ${e.message}")
            null
        }
    }

    private fun cleanCredential(value: String?): String? =
        value?.removeSurrounding("\"")?.takeIf { it.isNotEmpty() }

    companion object {
        private const val TAG = "SwipeDrop_Hotspot"
        /** Common SoftAP gateway; dial this in addition to 192.168.49.1. */
        const val HOTSPOT_GO_FALLBACK = "192.168.43.1"
    }
}
