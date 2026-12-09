package com.aethersync.app.model

/** High-level phase of the local device inside a SwipeDrop session. */
enum class SessionPhase {
    /** Nothing happening. */
    IDLE,
    /** Host side: Wi-Fi Direct group + TCP server + pairing code ready. */
    HOSTING,
    /** Guest side: Wi-Fi Direct peer discovery running. */
    DISCOVERING,
    /** TCP connection / secure handshake in progress. */
    CONNECTING,
    /** Handshake done, waiting for the human to accept/decline. */
    AWAITING_APPROVAL,
    /** Mutual approval done; files can flow both ways. */
    CONNECTED,
    /** Tearing down. */
    DISCONNECTING,
    /** Something failed; message is in [SessionUiState.error]. */
    ERROR
}

enum class SessionRole { HOST, GUEST }

/** A nearby device shown in discovery lists. */
data class PeerInfo(
    val id: String,
    val name: String,
    val status: String,
    val isSelf: Boolean = false
)

/** A file the user picked on the Send screen, before it is transferred. */
data class SelectedFile(
    val uri: String,
    val name: String,
    val size: Long,
    val mime: String
)

/**
 * Immutable snapshot of everything the UI needs. The SessionManager exposes
 * this as a StateFlow; screens never invent progress values themselves.
 */
data class SessionUiState(
    val phase: SessionPhase = SessionPhase.IDLE,
    val role: SessionRole? = null,
    val deviceName: String = "Android device",
    val peerName: String? = null,
    /** One-time pairing code shown to the guest (host role only). */
    val pairingCode: String? = null,
    /** Epoch millis when [pairingCode] expires; 0 when not applicable. */
    val pairingExpiresAt: Long = 0L,
    /** Peers found by Wi-Fi Direct discovery. */
    val peers: List<PeerInfo> = emptyList(),
    /** Live transfers of this session. */
    val transfers: List<TransferSession> = emptyList(),
    /** Last file that finished receiving — used to trigger the landing animation. */
    val lastLandedFile: TransferSession? = null,
    /** Human-readable error, cleared when the user dismisses it. */
    val error: String? = null,
    /** Session expiry (epoch millis); 0 when unlimited. */
    val sessionExpiresAt: Long = 0L,
    /**
     * Host role: credentials of the temporary Wi-Fi Direct network the host
     * created. Embedded in the pairing QR so the joiner can join it silently
     * (no system invitation, no password typed). Never any IP/port info.
     */
    val groupSsid: String? = null,
    val groupPassphrase: String? = null,
    /**
     * Host role: true when the temporary network's credentials could NOT be
     * read — the QR then stays code-only and auto-join is unavailable.
     */
    val groupCredsFailed: Boolean = false,
    /** Guest role: human-readable progress of the silent join, step by step. */
    val joinStep: String? = null
)
