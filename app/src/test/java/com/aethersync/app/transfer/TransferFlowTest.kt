package com.aethersync.app.transfer

import com.aethersync.app.model.SessionStatus
import com.aethersync.app.model.TransferSession
import com.aethersync.app.protocol.ControlMessage
import com.aethersync.app.protocol.HandshakeRole
import com.aethersync.app.protocol.PeerLink
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.fail
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * End-to-end transfer tests over a real loopback socket pair with the real
 * PeerLink handshake, SecureChannel encryption and TransferCoordinator
 * protocol — the same code paths used on device, minus Android storage.
 */
class TransferFlowTest {

    // ------------------------------------------------------------ test doubles

    private class BytesSource(
        private val bytes: ByteArray,
        override val name: String,
        override val mime: String
    ) : FileSource {
        override fun open(): InputStream = ByteArrayInputStream(bytes)
    }

    /** Source that trickles bytes so cancellation tests can win the race. */
    private class SlowSource(
        private val bytes: ByteArray,
        override val name: String,
        override val mime: String,
        private val delayMs: Long
    ) : FileSource {
        override fun open(): InputStream = object : InputStream() {
            private var pos = 0
            override fun read(): Int {
                if (pos >= bytes.size) return -1
                return bytes[pos++].toInt() and 0xFF
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (pos >= bytes.size) return -1
                Thread.sleep(delayMs)
                val n = minOf(len, bytes.size - pos, 64 * 1024)
                System.arraycopy(bytes, pos, b, off, n)
                pos += n
                return n
            }
        }
    }

    private class TestSink(private val dir: File, file: OfferedFile) : IncomingSink {
        private val incomingDir = File(dir, "incoming").apply { mkdirs() }
        override val partFile = File(incomingDir, file.fileId + ".part")

        override fun existingBytes(): Long =
            if (partFile.exists()) partFile.length() else 0L

        override fun publish(finalName: String): String {
            val existing = dir.listFiles()?.map { it.name }?.toSet() ?: emptySet()
            val target = File(dir, uniqueName(existing, File(finalName).name))
            partFile.copyTo(target, overwrite = true)
            partFile.delete()
            return target.absolutePath
        }

        override fun discard() {
            partFile.delete()
        }
    }

    private class Bridge(
        private val coordinator: TransferCoordinator,
        val ready: CountDownLatch = CountDownLatch(1),
        val established: CountDownLatch = CountDownLatch(1),
        val ended: CountDownLatch = CountDownLatch(1)
    ) : PeerLink.Listener {
        @Volatile var endReason: String? = null

        override fun onLinkReady(peerName: String) {
            ready.countDown()
        }

        override fun onSessionEstablished(peerName: String) {
            established.countDown()
        }

        override fun onSessionEnded(reason: String) {
            endReason = reason
            coordinator.close()
            ended.countDown()
        }

        override fun onControl(message: ControlMessage) {
            coordinator.onControl(message)
        }

        override fun onData(payload: ByteArray) {
            coordinator.onData(payload)
        }
    }

    private class Endpoint(
        val dir: File,
        val name: String,
        val role: HandshakeRole,
        val code: String,
        /** Optional hook to pre-seed the first incoming part file. */
        val preSeed: ((OfferedFile) -> Unit)? = null
    ) {
        val sessions = mutableMapOf<String, TransferSession>()
        lateinit var coordinator: TransferCoordinator
        lateinit var bridge: Bridge
        @Volatile var link: PeerLink? = null
        val violations = mutableListOf<String>()

        fun build() {
            coordinator = TransferCoordinator(
                peerName = null,
                sendControl = { m -> link?.sendControl(m) },
                sendData = { b -> link?.sendData(b) },
                openSink = { file ->
                    preSeed?.invoke(file)
                    TestSink(dir, file)
                },
                onUpdate = { s ->
                    synchronized(sessions) { sessions[s.fileId] = s }
                },
                onLanded = { },
                onProtocolViolation = { reason ->
                    synchronized(violations) { violations.add(reason) }
                }
            )
            bridge = Bridge(coordinator)
        }
    }

    private class Fixture(
        bPreSeed: ((File, OfferedFile) -> Unit)? = null
    ) {
        val dirA: File = Files.createTempDirectory("sd-a").toFile()
        val dirB: File = Files.createTempDirectory("sd-b").toFile()
        val a = Endpoint(dirA, "DeviceA", HandshakeRole.CLIENT, CODE)
        val b = Endpoint(
            dirB, "DeviceB", HandshakeRole.SERVER, CODE,
            preSeed = bPreSeed?.let { hook -> { file: OfferedFile -> hook(dirB, file) } }
        )
        private val threads = mutableListOf<Thread>()

        @Volatile private var socketA: Socket? = null
        @Volatile private var socketB: Socket? = null

        fun start() {
            a.build()
            b.build()
            val listener = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
            val client = Socket("127.0.0.1", listener.localPort)
            val accepted = listener.accept()
            listener.close()
            socketA = client
            socketB = accepted

            val linkA = PeerLink(client, HandshakeRole.CLIENT, a.name, CODE, a.bridge)
            val linkB = PeerLink(accepted, HandshakeRole.SERVER, b.name, CODE, b.bridge)
            a.link = linkA
            b.link = linkB

            threads += thread { runCatching { linkA.start() } }
            threads += thread { runCatching { linkB.start() } }

            // 15s: the real PeerLink handshake runs PBKDF2 (600k) per side.
            assertTrue("A ready", a.bridge.ready.await(15, TimeUnit.SECONDS))
            assertTrue("B ready", b.bridge.ready.await(15, TimeUnit.SECONDS))
            linkA.approve()
            linkB.approve()
            assertTrue("A established", a.bridge.established.await(15, TimeUnit.SECONDS))
            assertTrue("B established", b.bridge.established.await(15, TimeUnit.SECONDS))
        }

        fun send(from: Endpoint, vararg sources: FileSource): List<String> {
            val requests = sources.map { src ->
                val id = Random.nextLong().toULong().toString(16) + "-" + src.name.hashCode()
                OutgoingRequest(
                    session = TransferSession(
                        sessionId = id,
                        fileName = src.name,
                        fileSize = 0L,
                        fileType = src.mime,
                        fileId = id
                    ),
                    source = src
                )
            }
            from.coordinator.enqueue(requests)
            return requests.map { it.session.fileId }
        }

        fun awaitStatus(
            endpoint: Endpoint,
            fileId: String,
            vararg expected: SessionStatus,
            timeoutMs: Long = 20_000
        ) {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val status = synchronized(endpoint.sessions) { endpoint.sessions[fileId]?.status }
                if (status != null && expected.contains(status)) return
                Thread.sleep(20)
            }
            val status = synchronized(endpoint.sessions) { endpoint.sessions[fileId]?.status }
            fail(
                "timed out waiting for ${expected.joinToString()} — last status was $status"
            )
        }

        fun session(endpoint: Endpoint, fileId: String): TransferSession =
            synchronized(endpoint.sessions) { endpoint.sessions[fileId]!! }

        fun assertNoViolations() {
            synchronized(a.violations) { assertTrue(a.violations.toString(), a.violations.isEmpty()) }
            synchronized(b.violations) { assertTrue(b.violations.toString(), b.violations.isEmpty()) }
        }

        fun close() {
            runCatching { a.link?.close("test done") }
            runCatching { b.link?.close("test done") }
            threads.forEach { it.join(2_000) }
            runCatching { socketA?.close() }
            runCatching { socketB?.close() }
        }

        companion object {
            const val CODE = "424242"
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun withFixture(block: (Fixture) -> Unit) {
        val fixture = Fixture()
        try {
            fixture.start()
            block(fixture)
        } finally {
            fixture.close()
        }
    }

    // ------------------------------------------------------------------ tests

    @Test
    fun singleFile_roundTrip_deliversExactBytesAndProgress() {
        withFixture { f ->
            val payload = Random.nextBytes(512 * 1024)
            val ids = f.send(f.a, BytesSource(payload, "photo.jpg", "image/jpeg"))
            val fileId = ids[0]

            f.awaitStatus(f.b, fileId, SessionStatus.COMPLETED)
            f.awaitStatus(f.a, fileId, SessionStatus.COMPLETED)
            f.assertNoViolations()

            // Exact bytes, published under the original name.
            val published = File(f.dirB, "photo.jpg")
            assertTrue("published file exists", published.exists())
            assertArrayEquals(payload, published.readBytes())

            // Progress values are real.
            val sent = f.session(f.a, fileId)
            assertEquals(1f, sent.progress, 0.0001f)
            assertTrue(sent.speed >= 0.0)
            val received = f.session(f.b, fileId)
            assertEquals(payload.size.toLong(), received.fileSize)
            assertEquals(1f, received.progress, 0.0001f)
        }
    }

    @Test
    fun multipleFiles_allArriveWithOriginalNames() {
        withFixture { f ->
            val files = listOf(
                Random.nextBytes(80_000) to "notes.txt",
                Random.nextBytes(120_000) to "report.pdf",
                Random.nextBytes(60_000) to "clip.mp4"
            )
            val ids = f.send(
                f.a,
                *files.map { (bytes, name) ->
                    BytesSource(bytes, name, "application/octet-stream")
                }.toTypedArray()
            )

            for ((i, id) in ids.withIndex()) {
                f.awaitStatus(f.b, id, SessionStatus.COMPLETED)
                f.awaitStatus(f.a, id, SessionStatus.COMPLETED)
                val published = File(f.dirB, files[i].second)
                assertArrayEquals("file ${files[i].second}", files[i].first, published.readBytes())
            }
            f.assertNoViolations()
        }
    }

    @Test
    fun cancelMidTransfer_thenRetryResumesToCompletion() {
        withFixture { f ->
            val payload = Random.nextBytes(2 * 1024 * 1024)
            val slow = SlowSource(payload, "movie.mp4", "video/mp4", delayMs = 12)
            val ids = f.send(f.a, slow)
            val fileId = ids[0]

            // Wait until real progress is visible, then cancel.
            val deadline = System.currentTimeMillis() + 10_000
            var sawProgress = false
            while (System.currentTimeMillis() < deadline && !sawProgress) {
                val s = synchronized(f.a.sessions) { f.a.sessions[fileId] }
                sawProgress = s != null && s.progress > 0.05f
                if (!sawProgress) Thread.sleep(10)
            }
            assertTrue("expected some progress before cancel", sawProgress)
            f.a.coordinator.cancel(fileId)

            f.awaitStatus(f.a, fileId, SessionStatus.CANCELLED)
            f.awaitStatus(f.b, fileId, SessionStatus.CANCELLED)

            // Partial data must be kept on the receiver for resume…
            val partActual = File(f.dirB, "incoming").listFiles()
                ?.firstOrNull { it.name.contains(fileId) }
            assertNotNull("partial file kept for resume", partActual)
            val partialBytes = partActual!!.length()
            assertTrue("partial bytes $partialBytes > 0", partialBytes > 0)
            assertTrue("partial is smaller than the file", partialBytes < payload.size)

            // Retry resumes and finishes with identical content.
            f.a.coordinator.retry(fileId)
            f.awaitStatus(f.a, fileId, SessionStatus.COMPLETED)
            f.awaitStatus(f.b, fileId, SessionStatus.COMPLETED)

            val published = File(f.dirB, "movie.mp4")
            assertArrayEquals(payload, published.readBytes())
            f.assertNoViolations()
        }
    }

    @Test
    fun integrityCheck_rejectsCorruptedResume() {
        // Pre-seed the receiver's part file with wrong bytes so the
        // assembled file fails SHA-256 verification after the resume.
        val payload = Random.nextBytes(64 * 1024)
        val fixture = Fixture { dir, offered ->
            // Leave 100 bytes missing; fill the rest with garbage.
            val garbage = Random.nextBytes((offered.size - 100).toInt())
            File(File(dir, "incoming"), offered.fileId + ".part").apply {
                parentFile?.mkdirs()
                writeBytes(garbage)
            }
        }
        try {
            fixture.start()
            val ids = fixture.send(fixture.a, BytesSource(payload, "doc.pdf", "application/pdf"))
            val fileId = ids[0]

            fixture.awaitStatus(fixture.a, fileId, SessionStatus.FAILED)
            fixture.awaitStatus(fixture.b, fileId, SessionStatus.FAILED)

            val reason = fixture.a.coordinator.lastFailureReason
            assertNotNull(reason)
            assertTrue("reason mentions integrity: $reason", reason!!.contains("integrity"))
            // Corrupted part is discarded so a clean retry can start over.
            val leftover = File(fixture.dirB, "incoming").listFiles()
            assertTrue(
                "corrupted part discarded",
                leftover == null || leftover.none { it.name.contains(fileId) }
            )
            fixture.assertNoViolations()
        } finally {
            fixture.close()
        }
    }

    @Test
    fun duplicateNames_publishedWithSuffix() {
        val dir = Files.createTempDirectory("sd-dup").toFile()
        File(dir, "report.pdf").writeBytes(byteArrayOf(1))
        File(dir, "report (1).pdf").writeBytes(byteArrayOf(1))
        assertEquals("report (2).pdf", uniqueName(dir.listFiles()!!.map { it.name }, "report.pdf"))
        assertEquals("data.bin", uniqueName(emptySet(), "data.bin"))
        assertEquals("archive (1)", uniqueName(setOf("archive"), "archive"))
    }

    @Test
    fun twoWayTransfer_bothDirectionsSimultaneously() {
        withFixture { f ->
            val up = Random.nextBytes(300 * 1024)
            val down = Random.nextBytes(300 * 1024)
            val upIds = f.send(f.a, BytesSource(up, "up.bin", "application/octet-stream"))
            val downIds = f.send(f.b, BytesSource(down, "down.bin", "application/octet-stream"))

            f.awaitStatus(f.b, upIds[0], SessionStatus.COMPLETED)
            f.awaitStatus(f.a, upIds[0], SessionStatus.COMPLETED)
            f.awaitStatus(f.a, downIds[0], SessionStatus.COMPLETED)
            f.awaitStatus(f.b, downIds[0], SessionStatus.COMPLETED)

            assertArrayEquals(up, File(f.dirB, "up.bin").readBytes())
            assertArrayEquals(down, File(f.dirA, "down.bin").readBytes())
            f.assertNoViolations()
        }
    }
}
