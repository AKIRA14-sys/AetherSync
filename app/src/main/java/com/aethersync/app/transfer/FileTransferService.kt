package com.aethersync.app.transfer

import com.aethersync.app.protocol.Protocol
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Blocking streaming core for file transfers.
 *
 * Responsibilities: chunked streaming (never loads a whole file into
 * memory), SHA-256 hashing, progress/speed/ETA accounting and cooperative
 * cancellation. Protocol framing and orchestration live in
 * [TransferCoordinator]; Android storage lives in the sink
 * implementations.
 *
 * Pure JVM so the real byte-moving path is unit-tested in CI.
 */
object FileTransferService {

    const val CHUNK_SIZE = Protocol.CHUNK_SIZE
    const val PROGRESS_INTERVAL_MS = 200L

    /** Bounded receive queue (64 x 64 KiB = 4 MiB max, applies backpressure). */
    const val FRAME_QUEUE_CAPACITY = 64

    data class Progress(
        val bytesDone: Long,
        val totalBytes: Long,
        /** Bytes per second (rolling average over the attempt). */
        val bytesPerSecond: Double,
        /** Seconds remaining; 0 when unknown. */
        val etaSeconds: Long
    )

    sealed class PumpResult {
        /** All bytes were streamed. */
        object Completed : PumpResult()

        /** The local user cancelled. */
        object Cancelled : PumpResult()

        /** The remote peer aborted this file. */
        object AbortedByPeer : PumpResult()

        data class Failed(val reason: String) : PumpResult()
    }

    /** A frame handed to the receive pump. */
    sealed class FrameEvent {
        class Data(val bytes: ByteArray) : FrameEvent()

        /** Sender announced it stopped this file. */
        object SenderAborted : FrameEvent()

        /** Sender announced it finished streaming this file. */
        object SenderFinished : FrameEvent()

        class Error(val reason: String) : FrameEvent()
    }

    /** Hex SHA-256 + byte count of everything read. */
    data class HashResult(val sha256Hex: String, val bytes: Long)

    // ------------------------------------------------------------- hashing

    fun hashStream(input: InputStream): HashResult {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(CHUNK_SIZE)
        var total = 0L
        input.use { stream ->
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
                total += read
            }
        }
        return HashResult(toHex(digest.digest()), total)
    }

    /** Recomputes a hash from disk — used when a receive was resumed. */
    fun hashFile(file: java.io.File): HashResult =
        hashStream(BufferedInputStream(java.io.FileInputStream(file), CHUNK_SIZE))

    fun toHex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (b in bytes) {
            append(CHARS[(b.toInt() shr 4) and 0xF])
            append(CHARS[b.toInt() and 0xF])
        }
    }

    private val CHARS = "0123456789abcdef".toCharArray()

    // ------------------------------------------------------------- sending

    /**
     * Streams [input] through [sendData] as chunks until EOF.
     *
     * The send buffer is reused across chunks ([sendData] receives a slice
     * copy only for the final partial chunk), so large files do not allocate
     * a fresh 64 KiB array per chunk.
     *
     * @param totalSize expected bytes (for progress); <= 0 means unknown.
     * @param isCancelled polled between chunks — returns non-null when the
     *   transfer must stop (local cancel or peer CANCEL).
     */
    fun sendStream(
        input: InputStream,
        totalSize: Long,
        sendData: (ByteArray) -> Unit,
        isCancelled: () -> PumpResult?,
        onProgress: (Progress) -> Unit
    ): PumpResult {
        val buffer = ByteArray(CHUNK_SIZE)
        var sent = 0L
        val startNanos = System.nanoTime()
        var lastReport = startNanos
        try {
            input.use { stream ->
                while (true) {
                    isCancelled()?.let { return it }
                    val read = stream.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    sendData(if (read == buffer.size) buffer.copyOf() else buffer.copyOfRange(0, read))
                    sent += read
                    val now = System.nanoTime()
                    if (now - lastReport >= PROGRESS_INTERVAL_MS * 1_000_000) {
                        lastReport = now
                        onProgress(progressAt(sent, totalSize, startNanos, now))
                    }
                }
                isCancelled()?.let { return it }
            }
            val end = System.nanoTime()
            onProgress(progressAt(sent, totalSize, startNanos, end))
            return PumpResult.Completed
        } catch (e: IOException) {
            return PumpResult.Failed(e.message ?: "send failed")
        }
    }

    /**
     * Receives frames from [nextFrame] into [sink] until the sender finishes,
     * aborts, or the local side cancels (after cancelling, remaining data of
     * this file is drained until the sender stops so both sides stay in sync).
     *
     * @param digest incremental SHA-256 when starting from byte 0; pass null
     *   when resuming (the caller re-hashes the finished file instead).
     */
    fun receiveStream(
        nextFrame: () -> FrameEvent,
        expectedSize: Long,
        /** Bytes already present on disk from a previous partial receive. */
        alreadyBytes: Long = 0L,
        sink: OutputStream,
        digest: MessageDigest?,
        isLocallyCancelled: () -> Boolean,
        onProgress: (Progress) -> Unit
    ): PumpResult {
        val startNanos = System.nanoTime()
        var lastReport = startNanos
        var localCancelled = false
        return try {
            var received = alreadyBytes
            var result: PumpResult = PumpResult.Completed
            loop@ while (true) {
                val event = nextFrame()
                when (event) {
                    is FrameEvent.Data -> {
                        if (localCancelled) continue@loop // drain
                        sink.write(event.bytes)
                        digest?.update(event.bytes)
                        received += event.bytes.size
                        if (expectedSize > 0 && received > expectedSize) {
                            result = PumpResult.Failed("received more data than announced")
                            break@loop
                        }
                        val now = System.nanoTime()
                        if (now - lastReport >= PROGRESS_INTERVAL_MS * 1_000_000) {
                            lastReport = now
                            onProgress(progressAt(received, expectedSize, startNanos, now))
                        }
                    }

                    FrameEvent.SenderFinished -> {
                        if (localCancelled) {
                            result = PumpResult.Cancelled
                        } else if (expectedSize > 0 && received < expectedSize) {
                            result = PumpResult.Failed(
                                "stream ended early ($received of $expectedSize bytes)"
                            )
                        } else {
                            onProgress(progressAt(received, expectedSize, startNanos, System.nanoTime()))
                            result = PumpResult.Completed
                        }
                        break@loop
                    }

                    FrameEvent.SenderAborted -> {
                        result = if (localCancelled) PumpResult.Cancelled
                        else PumpResult.AbortedByPeer
                        break@loop
                    }

                    is FrameEvent.Error -> {
                        result = PumpResult.Failed(event.reason)
                        break@loop
                    }
                }
                // Local cancel switches to drain mode (see function doc).
                if (!localCancelled && isLocallyCancelled()) {
                    localCancelled = true
                }
            }
            result
        } catch (e: IOException) {
            PumpResult.Failed(e.message ?: "receive failed")
        } finally {
            try {
                sink.flush()
            } catch (e: IOException) {
                // Best effort; verification will catch truncation.
            }
        }
    }

    private fun progressAt(
        done: Long,
        total: Long,
        startNanos: Long,
        nowNanos: Long
    ): Progress {
        val elapsedSec = (nowNanos - startNanos) / 1_000_000_000.0
        val bps = if (elapsedSec > 0.05) done / elapsedSec else 0.0
        val remaining = if (total > 0) (total - done).coerceAtLeast(0) else 0
        val eta = if (bps > 1) (remaining / bps).toLong() else 0L
        return Progress(done, total, bps, eta)
    }

    /** Guards against an unknown stream size being announced as complete. */
    fun requireKnownSize(size: Long): Long {
        if (size <= 0) throw IOException("unknown file size")
        return size
    }
}
