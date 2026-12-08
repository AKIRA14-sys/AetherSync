package com.aethersync.app.transfer

import com.aethersync.app.model.SessionStatus
import com.aethersync.app.model.TransferDirection
import com.aethersync.app.model.TransferSession
import com.aethersync.app.protocol.ControlMessage
import java.io.File
import java.io.OutputStream
import java.util.ArrayDeque
import java.util.concurrent.LinkedBlockingQueue

/** One file the user asked to send. */
data class OutgoingRequest(val session: TransferSession, val source: FileSource)

/** Metadata received in an OFFER. */
data class OfferedFile(
    val fileId: String,
    val name: String,
    val size: Long,
    val mime: String,
    val sha256: String
)

/** Byte source for outgoing files (content URI on Android, File in tests). */
interface FileSource {
    val name: String
    val mime: String
    fun open(): java.io.InputStream
}

/** Destination for one incoming file (part file + publish step). */
interface IncomingSink {
    val partFile: File

    /** Bytes already on disk for this fileId (0 for a fresh receive). */
    fun existingBytes(): Long

    /** Moves the finished file to its final location; returns a display path. */
    fun publish(finalName: String): String

    /** Removes the part file (integrity failure). */
    fun discard()
}

/**
 * Owns the transfer half of one established session: the outgoing queue and
 * the incoming pipeline, speaking the OFFER / FILE_HEAD / DATA / FILE_END /
 * FILE_ACK / CANCEL / FILE_ABORT protocol over an already-authenticated
 * [com.aethersync.app.protocol.SecureChannel] (via callbacks).
 *
 * Pure JVM: reader-thread callbacks ([onControl], [onData]) coordinate with
 * worker threads through a monitor + a bounded blocking queue (which also
 * provides TCP backpressure while receiving).
 */
class TransferCoordinator(
    private val peerName: String?,
    private val sendControl: (ControlMessage) -> Unit,
    private val sendData: (ByteArray) -> Unit,
    private val openSink: (OfferedFile) -> IncomingSink,
    private val onUpdate: (TransferSession) -> Unit,
    private val onLanded: (TransferSession) -> Unit,
    private val onProtocolViolation: (String) -> Unit,
    private val headTimeoutMillis: Long = HEAD_TIMEOUT_MS,
    private val ackTimeoutMillis: Long = ACK_TIMEOUT_MS,
    private val frameTimeoutMillis: Long = FRAME_TIMEOUT_MS
) {

    private val lock = Object()
    private var closed = false

    // ------------------------------------------------------------- outgoing
    private val sendQueue = ArrayDeque<OutgoingRequest>()
    private var currentOutgoing: OutgoingState? = null
    private var sendWorkerRunning = false
    private val peerCancelledIds = HashSet<String>()

    /** Recently offered files so retries/resumes can re-send them. */
    private val history = LinkedHashMap<String, OutgoingRequest>()

    private class OutgoingState(val request: OutgoingRequest) {
        @Volatile var localCancel = false
        @Volatile var peerCancel = false
        var headReceived = false
        var resumeBytes = 0L
        var ackReceived = false
        var ackOk = false
        var ackReason: String? = null
    }

    // ------------------------------------------------------------- incoming
    private var receiveWorkerRunning = false
    private val pendingOffers = ArrayDeque<OfferedFile>()
    @Volatile private var currentIncoming: IncomingState? = null
    private val peerAbortedIds = HashSet<String>()

    private class IncomingState(val file: OfferedFile, val sink: IncomingSink) {
        @Volatile var localCancel = false
        @Volatile var queue: LinkedBlockingQueue<FileTransferService.FrameEvent>? = null
        var sawSenderFinished = false

        /** Incremental digest for fresh receives; null when resuming. */
        var freshDigest: java.security.MessageDigest? = null
    }

    // -------------------------------------------------------------- public API

    /** Adds files to the outgoing queue; starts the worker when idle. */
    fun enqueue(requests: List<OutgoingRequest>) {
        if (requests.isEmpty()) return
        synchronized(lock) {
            if (closed) {
                requests.forEach {
                    it.session.status = SessionStatus.FAILED
                    onUpdate(it.session)
                }
                return
            }
            for (req in requests) {
                val id = req.session.fileId
                val alreadyQueued = sendQueue.any { it.session.fileId == id } ||
                    currentOutgoing?.request?.session?.fileId == id
                if (!alreadyQueued) sendQueue.add(req)
            }
            if (!sendWorkerRunning) {
                sendWorkerRunning = true
                startWorker("swipedrop-send") { sendWorker() }
            }
        }
    }

    /** Cancels one file wherever it is (queued, streaming, receiving). */
    fun cancel(fileId: String) {
        var wire: ControlMessage? = null
        synchronized(lock) {
            if (closed) return
            val outgoing = currentOutgoing
            if (outgoing != null && outgoing.request.session.fileId == fileId) {
                outgoing.localCancel = true
                lock.notifyAll()
                wire = ControlMessage("FILE_ABORT", mapOf("id" to fileId))
                mark(outgoing.request.session, SessionStatus.CANCELLED)
            } else {
                val queued = sendQueue.find { it.session.fileId == fileId }
                if (queued != null) {
                    // Not offered yet — the receiver never heard of it.
                    sendQueue.remove(queued)
                    mark(queued.session, SessionStatus.CANCELLED)
                } else {
                    val incoming = currentIncoming
                    if (incoming != null && incoming.file.fileId == fileId) {
                        incoming.localCancel = true
                        mark(
                            TransferSession(
                                sessionId = fileId,
                                fileName = incoming.file.name,
                                fileSize = incoming.file.size,
                                fileType = incoming.file.mime,
                                direction = TransferDirection.RECEIVE,
                                fileId = fileId,
                                peerName = peerName,
                                status = SessionStatus.CANCELLED
                            ),
                            SessionStatus.CANCELLED
                        )
                        wire = ControlMessage("CANCEL", mapOf("id" to fileId))
                    }
                }
            }
        }
        // Wire messages are sent outside the monitor: a blocked socket write
        // must never stop the reader thread from taking the lock.
        wire?.let { sendControlQuietly(it) }
    }

    /** Cancels every queued and in-flight file. */
    fun cancelAll() {
        val ids = synchronized(lock) {
            sendQueue.map { it.session.fileId } +
                listOfNotNull(currentOutgoing?.request?.session?.fileId) +
                listOfNotNull(currentIncoming?.file?.fileId)
        }
        ids.forEach { cancel(it) }
    }

    /** Re-sends a previously offered file (sender-side RETRY). */
    fun retry(fileId: String) {
        val request = synchronized(lock) {
            if (closed) return
            history[fileId] ?: return
        }
        request.session.progress = 0f
        request.session.speed = 0.0
        request.session.remainingTime = 0L
        request.session.status = SessionStatus.PENDING
        onUpdate(request.session)
        enqueue(listOf(request))
    }

    /** Asks the peer to re-send a file we failed to receive (RETRY). */
    fun requestResume(fileId: String) {
        synchronized(lock) { if (closed) return }
        sendControlQuietly(ControlMessage("RESUME", mapOf("id" to fileId)))
    }

    /** Tears the coordinator down (session ended). */
    fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            sendQueue.forEach { mark(it.session, SessionStatus.CANCELLED) }
            sendQueue.clear()
            currentOutgoing?.let {
                it.localCancel = true
                mark(it.request.session, SessionStatus.CANCELLED)
            }
            currentIncoming?.let { state ->
                state.localCancel = true
                state.queue?.offer(FileTransferService.FrameEvent.Error("session ended"))
            }
            pendingOffers.clear()
            lock.notifyAll()
        }
    }

    // ------------------------------------------------------- protocol inbound

    fun onControl(message: ControlMessage) {
        when (message.type) {
            "OFFER" -> handleOffer(message)
            "FILE_HEAD" -> handleFileHead(message)
            "FILE_ACK" -> handleFileAck(message)
            "FILE_END" -> handleFileEnd(message)
            "FILE_ABORT" -> handleFileAbort(message)
            "CANCEL" -> handlePeerCancel(message)
            "RESUME" -> handleResumeRequest(message)
            else -> {
                // Unknown control types are ignored for forward compatibility.
            }
        }
    }

    fun onData(payload: ByteArray) {
        val state = currentIncoming ?: run {
            // No active receive. DATA frames carry no file id, so this is
            // either a straggler already in flight when a transfer was
            // cancelled/finished, or data for a file we never agreed to.
            // Dropping is safe: the sender's ack/verification timeout and
            // the receiver's SHA-256 check catch genuine confusion.
            return
        }
        if (state.localCancel) return // draining — discard payload
        try {
            state.queue?.put(FileTransferService.FrameEvent.Data(payload))
                ?: onProtocolViolation("data frame for a finished receive")
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun handleOffer(message: ControlMessage) {
        val file = try {
            OfferedFile(
                fileId = message.requireField("id"),
                name = message.requireField("name"),
                size = message.longField("size") ?: -1L,
                mime = message.field("mime") ?: "application/octet-stream",
                sha256 = message.requireField("sha")
            )
        } catch (e: Exception) {
            onProtocolViolation("malformed OFFER: ${e.message}")
            return
        }
        if (file.fileId.isEmpty() || file.size <= 0 || file.sha256.length != 64) {
            onProtocolViolation("invalid OFFER metadata")
            return
        }
        synchronized(lock) {
            if (closed) return
            // A fresh OFFER supersedes a stale abort for this id: after a
            // cancel, duplicate FILE_ABORTs can arrive once our receive
            // state is gone, and a later retry legitimately re-offers the
            // same fileId.
            peerAbortedIds.remove(file.fileId)
            if (currentIncoming == null && !receiveWorkerRunning && pendingOffers.isEmpty()) {
                receiveWorkerRunning = true
                startWorker("swipedrop-receive") { receiveWorker(file) }
            } else {
                pendingOffers.add(file)
            }
        }
    }

    private fun handleFileHead(message: ControlMessage) {
        val id = message.field("id") ?: return
        synchronized(lock) {
            val state = currentOutgoing ?: return
            if (state.request.session.fileId != id) {
                onProtocolViolation("FILE_HEAD for unexpected file $id")
                return
            }
            state.resumeBytes = (message.longField("resume") ?: 0L).coerceAtLeast(0L)
            state.headReceived = true
            lock.notifyAll()
        }
    }

    private fun handleFileAck(message: ControlMessage) {
        val id = message.field("id") ?: return
        synchronized(lock) {
            val state = currentOutgoing ?: return
            if (state.request.session.fileId != id) return
            state.ackOk = message.field("ok") == "1"
            state.ackReason = message.field("reason")
            state.ackReceived = true
            lock.notifyAll()
        }
    }

    private fun handleFileEnd(message: ControlMessage) {
        val id = message.field("id") ?: return
        val state = currentIncoming ?: return
        if (state.file.fileId != id) {
            onProtocolViolation("FILE_END for unexpected file $id")
            return
        }
        state.sawSenderFinished = true
        state.queue?.offer(FileTransferService.FrameEvent.SenderFinished)
    }

    private fun handleFileAbort(message: ControlMessage) {
        val id = message.field("id") ?: return
        val state = currentIncoming
        if (state != null && state.file.fileId == id) {
            state.queue?.offer(FileTransferService.FrameEvent.SenderAborted)
            return
        }
        synchronized(lock) { peerAbortedIds.add(id) }
    }

    private fun handleResumeRequest(message: ControlMessage) {
        val id = message.field("id") ?: return
        val request = synchronized(lock) {
            if (closed) return
            history[id] ?: return
        }
        request.session.progress = 0f
        request.session.speed = 0.0
        request.session.remainingTime = 0L
        request.session.status = SessionStatus.PENDING
        onUpdate(request.session)
        enqueue(listOf(request))
    }

    private fun handlePeerCancel(message: ControlMessage) {
        val id = message.field("id") ?: return
        synchronized(lock) {
            val state = currentOutgoing
            if (state != null && state.request.session.fileId == id) {
                state.peerCancel = true
                lock.notifyAll()
                return
            }
            val queued = sendQueue.find { it.session.fileId == id }
            if (queued != null) {
                sendQueue.remove(queued)
                mark(queued.session, SessionStatus.CANCELLED)
            }
        }
    }

    // -------------------------------------------------------- outgoing worker

    private fun sendWorker() {
        while (true) {
            val request = synchronized(lock) {
                if (closed || sendQueue.isEmpty()) {
                    sendWorkerRunning = false
                    return
                }
                sendQueue.removeFirst()
            }
            processOutgoing(request)
        }
    }

    private fun processOutgoing(request: OutgoingRequest) {
        val session = request.session
        val id = session.fileId
        synchronized(lock) {
            history[id] = request
            while (history.size > MAX_HISTORY) {
                val oldest = history.keys.firstOrNull() ?: break
                history.remove(oldest)
            }
        }
        val state = OutgoingState(request)

        synchronized(lock) {
            if (closed) {
                mark(session, SessionStatus.CANCELLED)
                return
            }
            if (peerCancelledIds.remove(id)) {
                mark(session, SessionStatus.CANCELLED)
                return
            }
            currentOutgoing = state
        }

        try {
            // 1) Pre-hash (also resolves the authoritative size).
            session.status = SessionStatus.CONNECTING
            onUpdate(session)
            val hash = try {
                FileTransferService.hashStream(request.source.open())
            } catch (e: Exception) {
                mark(session, SessionStatus.FAILED, e.message ?: "cannot read file")
                clearCurrent(state)
                return
            }
            if (hash.bytes <= 0) {
                mark(session, SessionStatus.FAILED, "file is empty")
                clearCurrent(state)
                return
            }
            if (session.fileSize != hash.bytes) session.fileSize = hash.bytes

            // 2) OFFER this file.
            sendControlQuietly(
                ControlMessage(
                    "OFFER",
                    mapOf(
                        "id" to id,
                        "name" to session.fileName,
                        "size" to hash.bytes.toString(),
                        "mime" to session.fileType,
                        "sha" to hash.sha256Hex
                    )
                )
            )

            // 3) Wait for the receiver's FILE_HEAD (resume offset). The
            // receiver may also answer with FILE_ACK first when it already
            // holds a complete copy (or must reject the file).
            val ready = await(
                { state.headReceived || state.ackReceived },
                headTimeoutMillis,
                { state.localCancel || state.peerCancel || closed }
            )
            when {
                state.localCancel || state.peerCancel -> {
                    sendControlQuietly(ControlMessage("FILE_ABORT", mapOf("id" to id)))
                    mark(session, SessionStatus.CANCELLED)
                    clearCurrent(state)
                    return
                }

                state.ackReceived -> {
                    // Completed/rejected before any data moved.
                    if (state.ackOk) {
                        session.progress = 1f
                        mark(session, SessionStatus.COMPLETED)
                    } else {
                        mark(session, SessionStatus.FAILED, state.ackReason ?: "rejected by receiver")
                    }
                    clearCurrent(state)
                    return
                }

                !ready -> {
                    sendControlQuietly(ControlMessage("FILE_ABORT", mapOf("id" to id)))
                    mark(session, SessionStatus.FAILED, "receiver did not start the file")
                    clearCurrent(state)
                    return
                }
            }
            val resume = state.resumeBytes.coerceAtMost(hash.bytes)

            // 4) Stream the (remaining) bytes.
            session.status = SessionStatus.TRANSFERRING
            onUpdate(session)
            val input = try {
                val stream = request.source.open()
                var skipped = 0L
                while (skipped < resume) {
                    val n = stream.skip(resume - skipped)
                    if (n <= 0) break
                    skipped += n
                }
                if (skipped < resume) {
                    stream.close()
                    throw java.io.IOException("cannot resume — source shorter than offset")
                }
                stream
            } catch (e: Exception) {
                sendControlQuietly(ControlMessage("FILE_ABORT", mapOf("id" to id)))
                mark(session, SessionStatus.FAILED, e.message ?: "cannot open file")
                clearCurrent(state)
                return
            }

            val result = FileTransferService.sendStream(
                input = input,
                totalSize = hash.bytes,
                sendData = { chunk -> sendData(chunk) },
                isCancelled = {
                    when {
                        state.localCancel -> FileTransferService.PumpResult.Cancelled
                        state.peerCancel || closed -> FileTransferService.PumpResult.AbortedByPeer
                        else -> null
                    }
                },
                onProgress = { p ->
                    session.progress =
                        if (hash.bytes > 0) (resume + p.bytesDone).toFloat() / hash.bytes else 0f
                    session.speed = p.bytesPerSecond / (1024.0 * 1024.0)
                    session.remainingTime = p.etaSeconds
                    onUpdate(session)
                }
            )

            when (result) {
                is FileTransferService.PumpResult.Completed -> {
                    // 5) Ask the receiver to verify.
                    sendControlQuietly(ControlMessage("FILE_END", mapOf("id" to id)))
                    val acked = await({ state.ackReceived }, ackTimeoutMillis, { state.localCancel || closed })
                    when {
                        !acked -> mark(session, SessionStatus.FAILED, "no verification from receiver")
                        state.ackOk -> {
                            session.progress = 1f
                            mark(session, SessionStatus.COMPLETED)
                        }

                        else -> mark(
                            session,
                            SessionStatus.FAILED,
                            state.ackReason ?: "rejected by receiver"
                        )
                    }
                }

                FileTransferService.PumpResult.Cancelled -> {
                    sendControlQuietly(ControlMessage("FILE_ABORT", mapOf("id" to id)))
                    mark(session, SessionStatus.CANCELLED)
                }

                FileTransferService.PumpResult.AbortedByPeer -> {
                    sendControlQuietly(ControlMessage("FILE_ABORT", mapOf("id" to id)))
                    mark(session, SessionStatus.CANCELLED)
                }

                is FileTransferService.PumpResult.Failed -> {
                    sendControlQuietly(ControlMessage("FILE_ABORT", mapOf("id" to id)))
                    mark(session, SessionStatus.FAILED, result.reason)
                }
            }
        } finally {
            clearCurrent(state)
        }
    }

    private fun clearCurrent(state: OutgoingState) {
        synchronized(lock) {
            if (currentOutgoing === state) currentOutgoing = null
            lock.notifyAll()
        }
    }

    // ------------------------------------------------------- incoming worker

    private fun receiveWorker(first: OfferedFile) {
        var next: OfferedFile? = first
        while (next != null) {
            processIncoming(next)
            next = synchronized(lock) {
                val polled = if (closed) null else pendingOffers.poll()
                if (polled == null) receiveWorkerRunning = false
                polled
            }
        }
    }

    private fun processIncoming(file: OfferedFile) {
        val id = file.fileId
        synchronized(lock) {
            if (closed || peerAbortedIds.remove(id)) {
                // Sender cancelled this file before we started.
                return
            }
        }

        val session = TransferSession(
            sessionId = id,
            fileName = file.name,
            fileSize = file.size,
            fileType = file.mime,
            direction = TransferDirection.RECEIVE,
            fileId = id,
            peerName = peerName,
            status = SessionStatus.PENDING
        )
        onUpdate(session)

        val sink = try {
            openSink(file)
        } catch (e: Exception) {
            sendControlQuietly(
                ControlMessage(
                    "FILE_ACK",
                    mapOf("id" to id, "ok" to "0", "reason" to (e.message ?: "storage"))
                )
            )
            mark(session, SessionStatus.FAILED, e.message ?: "cannot store file")
            return
        }

        val existing = sink.existingBytes().coerceIn(0L, file.size)
        val fresh = existing == 0L
        val digest = if (fresh) java.security.MessageDigest.getInstance("SHA-256") else null
        val state = IncomingState(file, sink)
        state.freshDigest = digest
        state.queue = LinkedBlockingQueue(FileTransferService.FRAME_QUEUE_CAPACITY)
        synchronized(lock) {
            if (closed) {
                sink.discard()
                return
            }
            currentIncoming = state
        }

        if (existing >= file.size) {
            // Already fully on disk (e.g. a retry after the ack was lost):
            // go straight to verification/publication.
            session.status = SessionStatus.TRANSFERRING
            session.progress = 1f
            onUpdate(session)
            synchronized(lock) {
                if (currentIncoming === state) currentIncoming = null
            }
            finishIncoming(state, session, fresh = false)
            return
        }

        sendControlQuietly(
            ControlMessage("FILE_HEAD", mapOf("id" to id, "resume" to existing.toString()))
        )

        session.status = SessionStatus.TRANSFERRING
        onUpdate(session)

        val result = try {
            val out: OutputStream = java.io.FileOutputStream(sink.partFile, existing > 0)
            try {
                FileTransferService.receiveStream(
                    nextFrame = { nextIncomingFrame(state) },
                    expectedSize = file.size,
                    alreadyBytes = existing,
                    sink = out,
                    digest = digest,
                    isLocallyCancelled = { state.localCancel || closed },
                    onProgress = { p ->
                        val absolute = existing + p.bytesDone
                        session.progress =
                            if (file.size > 0) absolute.toFloat() / file.size else 0f
                        session.speed = p.bytesPerSecond / (1024.0 * 1024.0)
                        session.remainingTime = p.etaSeconds
                        onUpdate(session)
                    }
                )
            } finally {
                out.close()
            }
        } catch (e: Exception) {
            FileTransferService.PumpResult.Failed(e.message ?: "receive failed")
        } finally {
            synchronized(lock) {
                if (currentIncoming === state) currentIncoming = null
            }
        }

        when (result) {
            is FileTransferService.PumpResult.Completed -> {
                session.progress = 1f
                finishIncoming(state, session, fresh)
            }

            FileTransferService.PumpResult.Cancelled -> {
                // Keep the part file so a retry can resume it.
                if (state.sawSenderFinished) {
                    sendControlQuietly(
                        ControlMessage(
                            "FILE_ACK",
                            mapOf("id" to id, "ok" to "0", "reason" to "cancelled")
                        )
                    )
                }
                mark(session, SessionStatus.CANCELLED)
            }

            FileTransferService.PumpResult.AbortedByPeer -> {
                mark(session, SessionStatus.CANCELLED)
            }

            is FileTransferService.PumpResult.Failed -> {
                sendControlQuietly(
                    ControlMessage(
                        "FILE_ACK",
                        mapOf("id" to id, "ok" to "0", "reason" to (result.reason ?: "receive failed"))
                    )
                )
                mark(session, SessionStatus.FAILED, result.reason)
            }
        }
    }

    /** Verifies size + SHA-256, publishes on success, acks the sender. */
    private fun finishIncoming(state: IncomingState, session: TransferSession, fresh: Boolean) {
        val file = state.file
        val sink = state.sink
        val id = file.fileId
        val digest = state.freshDigest
        val verified = try {
            val onDisk = sink.partFile.length()
            val actual = if (fresh && digest != null) {
                FileTransferService.toHex(digest.digest())
            } else {
                FileTransferService.hashFile(sink.partFile).sha256Hex
            }
            onDisk == file.size && actual == file.sha256
        } catch (e: Exception) {
            false
        }
        if (verified) {
            val finalPath = try {
                sink.publish(file.name)
            } catch (e: Exception) {
                mark(session, SessionStatus.FAILED, e.message ?: "cannot save file")
                sendControlQuietly(
                    ControlMessage(
                        "FILE_ACK",
                        mapOf("id" to id, "ok" to "0", "reason" to "storage")
                    )
                )
                return
            }
            session.status = SessionStatus.COMPLETED
            session.destinationPath = finalPath
            onUpdate(session)
            onLanded(session)
            sendControlQuietly(
                ControlMessage("FILE_ACK", mapOf("id" to id, "ok" to "1", "path" to finalPath))
            )
        } else {
            sink.discard()
            mark(session, SessionStatus.FAILED, "integrity check failed")
            sendControlQuietly(
                ControlMessage(
                    "FILE_ACK",
                    mapOf("id" to id, "ok" to "0", "reason" to "integrity check failed")
                )
            )
        }
    }

    /** Blocks the receive worker until the next frame for the current file. */
    private fun nextIncomingFrame(state: IncomingState): FileTransferService.FrameEvent {
        val queue = state.queue ?: return FileTransferService.FrameEvent.Error("no queue")
        return try {
            queue.poll(frameTimeoutMillis, java.util.concurrent.TimeUnit.MILLISECONDS)
                ?: FileTransferService.FrameEvent.Error("timed out waiting for data")
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            FileTransferService.FrameEvent.Error("interrupted")
        }
    }

    // ------------------------------------------------------------------ utils

    private fun mark(session: TransferSession, status: SessionStatus, reason: String? = null) {
        session.status = status
        if (status == SessionStatus.FAILED && reason != null) {
            // Surface the reason via the session's fileType? No — keep model
            // clean; SessionManager maps failures to user-visible messages.
            lastFailureReason = reason
        }
        onUpdate(session)
    }

    @Volatile
    var lastFailureReason: String? = null
        private set

    private fun sendControlQuietly(message: ControlMessage) {
        try {
            sendControl(message)
        } catch (e: Exception) {
            // Connection is gone; the link layer will surface it.
        }
    }

    /**
     * Waits until [condition] is true, [timeout] passes, or [abort] says stop.
     * Returns true when the condition became true.
     */
    private fun await(
        condition: () -> Boolean,
        timeout: Long,
        abort: () -> Boolean
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeout
        synchronized(lock) {
            while (!condition() && !abort() && !closed) {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0) return condition()
                lock.wait(remaining.coerceAtMost(500))
            }
            return condition()
        }
    }

    private fun startWorker(name: String, body: () -> Unit) {
        Thread({
            try {
                body()
            } catch (e: Exception) {
                onProtocolViolation("worker crashed: ${e.message}")
            }
        }, name).apply { isDaemon = true }.start()
    }

    companion object {
        const val HEAD_TIMEOUT_MS = 60_000L
        const val ACK_TIMEOUT_MS = 120_000L
        const val FRAME_TIMEOUT_MS = 60_000L
        const val MAX_HISTORY = 50
    }
}
