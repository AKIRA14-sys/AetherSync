package com.aethersync.app.model

/**
 * One tracked file transfer inside a SwipeDrop session.
 *
 * The original fields (progress / speed / remainingTime / status) are kept
 * stable so existing callers and unit tests continue to work; direction and
 * fileId were added for two-way, resumable transfers.
 */
data class TransferSession(
    val sessionId: String,
    val fileName: String,
    var fileSize: Long,
    val fileType: String,
    var progress: Float = 0f,
    var speed: Double = 0.0,
    var remainingTime: Long = 0L,
    var status: SessionStatus = SessionStatus.PENDING,
    val direction: TransferDirection = TransferDirection.SEND,
    val fileId: String = sessionId,
    val peerName: String? = null,
    /** Final location of a received file (set once published). */
    var destinationPath: String? = null
) {
    /** Whole-percent progress, 0..100. */
    val percent: Int
        get() = (progress * 100).toInt().coerceIn(0, 100)

    val isFinished: Boolean
        get() = status == SessionStatus.COMPLETED ||
            status == SessionStatus.FAILED ||
            status == SessionStatus.CANCELLED
}

enum class SessionStatus {
    PENDING,
    CONNECTING,
    TRANSFERRING,
    COMPLETED,
    FAILED,
    CANCELLED
}

enum class TransferDirection {
    SEND,
    RECEIVE
}
