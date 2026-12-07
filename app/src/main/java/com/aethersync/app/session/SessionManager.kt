package com.aethersync.app.session

import android.content.Context
import android.provider.Settings
import com.aethersync.app.model.SessionPhase
import com.aethersync.app.model.SessionRole
import com.aethersync.app.model.SessionUiState
import com.aethersync.app.model.TransferSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Process-wide owner of the SwipeDrop session state.
 *
 * Stage 1 provides identity + the state container the UI renders.
 * Stages 2 and 3 attach Wi-Fi Direct discovery, pairing and the transfer
 * engine to the same object so the UI never has to be rewired.
 */
object SessionManager {

    private const val PREFS = "swipedrop"
    private const val KEY_DEVICE_NAME = "device_name"

    private lateinit var appContext: Context

    private val _state = MutableStateFlow(SessionUiState())
    val state: StateFlow<SessionUiState> = _state.asStateFlow()

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_DEVICE_NAME, null)
        val fallback = Settings.Global.getString(appContext.contentResolver, Settings.Global.DEVICE_NAME)
        _state.update {
            it.copy(deviceName = saved ?: fallback ?: "Android device")
        }
    }

    private val context: Context
        get() = if (::appContext.isInitialized) appContext
        else error("SessionManager.init(context) must be called before use")

    // ---------------------------------------------------------------- identity

    fun setDeviceName(name: String) {
        val trimmed = name.trim().take(40).ifBlank { "Android device" }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_DEVICE_NAME, trimmed).apply()
        _state.update { it.copy(deviceName = trimmed) }
    }

    // ------------------------------------------------------------------- phase

    fun setPhase(phase: SessionPhase, role: SessionRole? = null) {
        _state.update { it.copy(phase = phase, role = role ?: it.role) }
    }

    fun setError(message: String?) {
        _state.update { it.copy(error = message) }
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    // --------------------------------------------------------------- transfers

    fun upsertTransfer(session: TransferSession) {
        _state.update { s ->
            val idx = s.transfers.indexOfFirst { it.fileId == session.fileId }
            val list = if (idx >= 0) {
                s.transfers.toMutableList().apply { set(idx, session) }
            } else {
                s.transfers + session
            }
            s.copy(transfers = list)
        }
    }

    fun landTransfer(session: TransferSession) {
        _state.update { it.copy(lastLandedFile = session) }
    }

    fun clearLandedFile() {
        _state.update { it.copy(lastLandedFile = null) }
    }

    fun clearFinishedTransfers() {
        _state.update { s -> s.copy(transfers = s.transfers.filterNot { it.isFinished }) }
    }

    /** Reset everything back to a clean idle state (used by disconnect). */
    fun resetToIdle() {
        _state.update {
            SessionUiState(deviceName = it.deviceName)
        }
    }
}
