package com.aethersync.app.protocol

import java.io.IOException
import java.net.Socket
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One authenticated peer connection: handshake -> mutual human approval ->
 * established session -> encrypted traffic.
 *
 * Pure JVM (java.net) so the full lifecycle is unit-testable; Android glue
 * lives in SessionManager. The reader loop runs on a daemon thread and
 * dispatches control messages to [Listener].
 */
class PeerLink(
    private val socket: Socket,
    private val role: HandshakeRole,
    private val localName: String,
    private val pairingCode: String,
    private val listener: Listener,
    private val expiresAtMillis: Long = Long.MAX_VALUE,
    private val approvalTimeoutMillis: Long = APPROVAL_TIMEOUT_MS
) {
    interface Listener {
        /** Handshake succeeded; the peer's name is known — ask the human. */
        fun onLinkReady(peerName: String)

        /** Both humans accepted; the session is live. */
        fun onSessionEstablished(peerName: String)

        /** The link is gone (peer left, decline, timeout, IO error). */
        fun onSessionEnded(reason: String)

        /** Any encrypted control message not consumed internally. */
        fun onControl(message: ControlMessage)

        /** Encrypted file-data frame (Stage 3 transfer pipeline). */
        fun onData(payload: ByteArray)
    }

    @Volatile var peerName: String? = null
        private set

    @Volatile var established: Boolean = false
        private set

    @Volatile var closed: Boolean = false
        private set

    private val localAccepted = AtomicBoolean(false)
    private val remoteAccepted = AtomicBoolean(false)
    private val ended = AtomicBoolean(false)
    private var channel: SecureChannel? = null
    private var approvalTimer: ScheduledExecutorService? = null
    private var approvalTimerTask: java.util.concurrent.ScheduledFuture<*>? = null

    /**
     * Blocking: performs the handshake then starts the reader loop.
     * Call from a background thread. Throws on handshake failure.
     */
    fun start() {
        if (role == HandshakeRole.SERVER && System.currentTimeMillis() >= expiresAtMillis) {
            // Reject expired pairing codes before any crypto work.
            throw HandshakeException("pairing code expired")
        }
        try {
            val establishedChannel = SecureChannel.handshake(socket, role, localName, pairingCode)
            synchronized(this) { channel = establishedChannel }
            startApprovalTimer()
            // Both sides announce themselves; the human approval happens on top.
            sendControl(ControlMessage("PAIR", mapOf("name" to localName)))
            Thread({ readerLoop(establishedChannel) }, "swipedrop-reader").also {
                it.isDaemon = true
                it.start()
            }
        } catch (e: Exception) {
            // Handshake failed before the channel/timer existed: tear down the
            // socket and timer so nothing leaks.
            cancelApprovalTimer()
            try {
                socket.close()
            } catch (ignored: IOException) {
                // ignore
            }
            if (!ended.getAndSet(true)) {
                listener.onSessionEnded("handshake failed: ${e.message}")
            }
            throw e
        }
    }

    /** The human accepted the peer. */
    fun approve() {
        if (closed || !localAccepted.compareAndSet(false, true)) return
        sendControl(ControlMessage("ACCEPT", mapOf("name" to localName)))
        maybeEstablish()
    }

    /**
     * The human declined (or we time out / hit an error). If the handshake
     * has not produced a channel yet the decline cannot be sent over the
     * wire; the socket is still closed so the peer sees the drop.
     */
    fun decline(reason: String = "declined") {
        if (ended.get()) return
        sendControl(ControlMessage("DECLINE", mapOf("reason" to reason)))
        close(reason)
    }

    /** Sends an encrypted control message. No-op after close. */
    fun sendControl(message: ControlMessage) {
        val c = synchronized(this) { channel } ?: return
        if (closed) return
        try {
            c.writeControl(message)
        } catch (e: IOException) {
            close("write failed: ${e.message}")
        }
    }

    /** Sends one encrypted file-data frame (Stage 3 transfer pipeline). */
    fun sendData(payload: ByteArray) {
        val c = synchronized(this) { channel } ?: return
        if (closed) return
        try {
            c.writeFrame(byteArrayOf(SecureChannel.DATA_BYTE) + payload)
        } catch (e: IOException) {
            close("write failed: ${e.message}")
        }
    }

    /** Ends the session locally (user pressed "end session" or cleanup). */
    fun close(reason: String) {
        if (!ended.compareAndSet(false, true)) return
        closed = true
        cancelApprovalTimer()
        try {
            socket.close()
        } catch (e: IOException) {
            // ignore
        }
        listener.onSessionEnded(reason)
    }

    // -------------------------------------------------------------- internals

    private fun readerLoop(c: SecureChannel) {
        try {
            while (!closed) {
                val payload = c.readFrame()
                if (c.isDataPayload(payload)) {
                    listener.onData(c.dataBody(payload))
                    continue
                }
                val message = c.decodeControl(payload) ?: continue
                handleControl(message)
            }
        } catch (e: IOException) {
            if (!closed) {
                close(if (e.message.isNullOrEmpty()) "connection lost" else e.message!!)
            }
        } catch (e: Exception) {
            if (!closed) {
                close("protocol error: ${e.message}")
            }
        }
    }

    private fun handleControl(message: ControlMessage) {
        when (message.type) {
            "PAIR" -> {
                val name = message.field("name") ?: "Unknown device"
                if (peerName == null) {
                    peerName = name
                    listener.onLinkReady(name)
                }
            }

            "ACCEPT" -> {
                remoteAccepted.set(true)
                maybeEstablish()
            }

            "DECLINE" -> {
                close(message.field("reason") ?: "peer declined")
            }

            "PING" -> sendControl(ControlMessage("PONG"))

            "SESSION_END" -> close(message.field("reason") ?: "peer ended session")

            else -> listener.onControl(message)
        }
    }

    private fun maybeEstablish() {
        if (established || closed) return
        if (localAccepted.get() && remoteAccepted.get()) {
            established = true
            cancelApprovalTimer()
            val name = peerName ?: "peer"
            listener.onSessionEstablished(name)
        }
    }

    private fun startApprovalTimer() {
        val executor: ScheduledExecutorService =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
                Thread(r, "swipedrop-approval-timer").apply { isDaemon = true }
            }
        synchronized(timerLock) {
            approvalTimer = executor
            approvalTimerTask = executor.schedule(
                {
                    if (!established && !closed) {
                        sendControl(ControlMessage("DECLINE", mapOf("reason" to "approval timeout")))
                        close("approval timeout")
                    }
                },
                approvalTimeoutMillis,
                TimeUnit.MILLISECONDS
            )
        }
    }

    private fun cancelApprovalTimer() {
        synchronized(timerLock) {
            approvalTimerTask?.cancel(false)
            approvalTimer?.shutdown()
            approvalTimerTask = null
            approvalTimer = null
        }
    }

    private val timerLock = Any()

    companion object {
        const val APPROVAL_TIMEOUT_MS = 45_000L
    }
}
