package com.aethersync.app.chat

import android.media.MediaDataSource
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.ParcelFileDescriptor
import java.io.ByteArrayOutputStream
import java.io.FileInputStream

/**
 * Stage 11 — records a short voice note straight into memory using a
 * pipe (no file ever touches disk, honouring the disappearing rule) and
 * plays AMR bytes back through [MediaPlayer].
 *
 * Format: AMR-NB in a 3GP container — tiny (~2 KB/s), supported on every
 * device from API 1 onward, perfect for chat-quality voice.
 */
class VoiceRecorder {

    private var recorder: MediaRecorder? = null
    private var readEnd: FileInputStream? = null
    private var pipeRead: ParcelFileDescriptor? = null
    private var pipeWrite: ParcelFileDescriptor? = null
    private var collector: Thread? = null
    private val buffer = ByteArrayOutputStream()
    @Volatile private var running = false

    val isRunning: Boolean get() = running
    val elapsedMs: Long
        get() = startedAt?.let { System.currentTimeMillis() - it } ?: 0L
    private var startedAt: Long? = null

    /**
     * Begin recording. The caller must hold RECORD_AUDIO. Throws
     * [SecurityException] when the permission is missing and
     * [IllegalStateException] when the mic is unavailable.
     */
    fun start() {
        check(!running) { "already recording" }
        val pipe = ParcelFileDescriptor.createPipe()
        pipeRead = pipe[0]
        pipeWrite = pipe[1]
        readEnd = FileInputStream(pipe[0].fileDescriptor)

        @Suppress("DEPRECATION")
        val rec = MediaRecorder()
        rec.apply {
            setAudioSource(MediaRecorder.AudioSource.MIC)
            setOutputFormat(MediaRecorder.OutputFormat.THREE_GPP)
            setAudioEncoder(MediaRecorder.AudioEncoder.AMR_NB)
            setOutputFile(pipe[1].fileDescriptor)
            prepare()
            start()
        }
        recorder = rec
        startedAt = System.currentTimeMillis()
        running = true
        collector = Thread({
            try {
                val input = readEnd ?: return@Thread
                val tmp = ByteArray(8192)
                // Drain until EOF (write end closed) so no tail bytes are
                // lost between stop() and the pipe closing.
                while (true) {
                    val n = input.read(tmp)
                    if (n <= 0) break
                    synchronized(buffer) { buffer.write(tmp, 0, n) }
                }
            } catch (e: Exception) {
                // pipe closed — normal end of recording
            }
        }, "swipedrop-voice-collector").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * Stop and return the recorded bytes (null when too short — nobody
     * wants a 100 ms squeak — or when nothing was captured). Always
     * releases the microphone.
     */
    fun stop(): ByteArray? {
        if (!running) return null
        running = false
        val wasTooShort = elapsedMs < 800
        val rec = recorder
        recorder = null
        try {
            rec?.stop()
        } catch (e: RuntimeException) {
            // stop() throws when nothing meaningful was captured — treat
            // exactly like a too-short note.
        } finally {
            try {
                rec?.release()
            } catch (e: Exception) {
                // ignore
            }
        }
        // Write end first → collector drains to EOF, THEN we close the
        // read side (closing early would drop the tail of the recording).
        closeWriteEnd()
        collector?.join(700)
        collector = null
        closeReadEnd()
        startedAt = null
        synchronized(buffer) {
            val bytes = if (wasTooShort) null else buffer.toByteArray()
            buffer.reset()
            return bytes
        }
    }

    private fun closeWriteEnd() {
        try {
            pipeWrite?.close()
        } catch (e: Exception) {
            // ignore
        }
        pipeWrite = null
    }

    private fun closeReadEnd() {
        try {
            readEnd?.close()
        } catch (e: Exception) {
            // ignore
        }
        readEnd = null
        try {
            pipeRead?.close()
        } catch (e: Exception) {
            // ignore
        }
        pipeRead = null
    }

    /** Abort without producing anything (cancel button). */
    fun cancel() {
        if (!running) return
        running = false
        try {
            recorder?.stop()
        } catch (e: RuntimeException) {
            // ignore
        }
        try {
            recorder?.release()
        } catch (e: Exception) {
            // ignore
        }
        recorder = null
        closeWriteEnd()
        collector?.join(300)
        collector = null
        closeReadEnd()
        synchronized(buffer) { buffer.reset() }
        startedAt = null
    }
}

/** Plays a voice note held entirely in memory. */
class VoicePlayer(bytes: ByteArray) {

    private val player = MediaPlayer()
    @Volatile private var released = false

    init {
        player.setDataSource(object : MediaDataSource() {
            override fun readAt(
                position: Long,
                buffer: ByteArray,
                offset: Int,
                size: Int
            ): Int {
                if (position < 0 || position >= bytes.size) return -1
                val len = minOf(size.toLong(), bytes.size - position).toInt()
                System.arraycopy(bytes, position.toInt(), buffer, offset, len)
                return len
            }

            override fun getSize(): Long = bytes.size.toLong()

            override fun close() {
                // no-op: the backing array is managed by the chat state
            }
        })
        player.prepare()
    }

    fun play(onDone: () -> Unit) {
        if (released) return
        player.setOnCompletionListener { onDone() }
        player.start()
    }

    fun stop() {
        if (released) return
        try {
            if (player.isPlaying) player.stop()
        } catch (e: Exception) {
            // ignore
        }
    }

    val isPlaying: Boolean
        get() = try {
            !released && player.isPlaying
        } catch (e: Exception) {
            false
        }

    fun release() {
        released = true
        try {
            player.release()
        } catch (e: Exception) {
            // ignore
        }
    }
}
