package com.aethersync.app.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class PeerLinkTest {

    private class RecordingListener : PeerLink.Listener {
        val ready = CountDownLatch(1)
        val established = CountDownLatch(1)
        val ended = CountDownLatch(1)
        @Volatile var peerName: String? = null
        @Volatile var endReason: String? = null
        val controls = mutableListOf<ControlMessage>()
        val dataFrames = mutableListOf<ByteArray>()

        override fun onLinkReady(peerName: String) {
            this.peerName = peerName
            ready.countDown()
        }

        override fun onSessionEstablished(peerName: String) {
            established.countDown()
        }

        override fun onSessionEnded(reason: String) {
            endReason = reason
            ended.countDown()
        }

        override fun onControl(message: ControlMessage) {
            synchronized(controls) { controls.add(message) }
        }

        override fun onData(payload: ByteArray) {
            synchronized(dataFrames) { dataFrames.add(payload) }
        }
    }

    private fun socketPair(): Pair<Socket, Socket> {
        val listener = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        val client = Socket("127.0.0.1", listener.localPort)
        val accepted = listener.accept()
        listener.close()
        client.soTimeout = 15_000
        accepted.soTimeout = 15_000
        return client to accepted
    }

    private fun await(latch: CountDownLatch, what: String) {
        if (!latch.await(15, TimeUnit.SECONDS)) fail("timed out waiting for $what")
    }

    private class Established(
        val clientLink: PeerLink,
        val serverLink: PeerLink,
        val clientListener: RecordingListener,
        val serverListener: RecordingListener,
        val threads: List<Thread>
    )

    private fun establish(
        clientCode: String = "555000",
        serverCode: String = "555000",
        expiresAt: Long = Long.MAX_VALUE
    ): Established {
        val (clientSocket, serverSocket) = socketPair()
        val clientListener = RecordingListener()
        val serverListener = RecordingListener()
        val clientLink = PeerLink(
            clientSocket, HandshakeRole.CLIENT, "GuestPhone", clientCode, clientListener
        )
        val serverLink = PeerLink(
            serverSocket, HandshakeRole.SERVER, "HostPhone", serverCode, serverListener,
            expiresAtMillis = expiresAt
        )
        val threads = listOf(
            thread {
                try {
                    clientLink.start()
                } catch (e: Exception) {
                    // failure surfaces via listener/exception below
                }
            },
            thread {
                try {
                    serverLink.start()
                } catch (e: Exception) {
                    // failure surfaces via listener/exception below
                }
            }
        )
        return Established(clientLink, serverLink, clientListener, serverListener, threads)
    }

    @Test
    fun mutualApproval_establishesSession() {
        val pair = establish()
        await(pair.clientListener.ready, "client ready")
        await(pair.serverListener.ready, "server ready")
        assertEquals("HostPhone", pair.clientListener.peerName)
        assertEquals("GuestPhone", pair.serverListener.peerName)

        pair.clientLink.approve()
        pair.serverLink.approve()
        await(pair.clientListener.established, "client established")
        await(pair.serverListener.established, "server established")

        // Cleanup.
        pair.serverLink.close("test done")
        await(pair.clientListener.ended, "client ended")
    }

    @Test
    fun decline_endsSessionOnBothSides() {
        val pair = establish()
        await(pair.clientListener.ready, "client ready")
        await(pair.serverListener.ready, "server ready")

        pair.clientLink.decline("user declined")
        await(pair.serverListener.ended, "server ended")
        assertTrue(pair.serverListener.endReason?.contains("declined") == true)
        await(pair.clientListener.ended, "client ended")
    }

    @Test
    fun wrongCode_failsHandshakeAndNeverBecomesReady() {
        val pair = establish(clientCode = "111111", serverCode = "222222")
        pair.threads.forEach { it.join(15_000) }
        assertTrue(pair.clientListener.ready.count > 0)
        assertTrue(pair.serverListener.ready.count > 0)
        assertTrue(pair.clientListener.established.count > 0)
        pair.clientLink.socketClosedForTest()
        pair.serverLink.socketClosedForTest()
    }

    @Test
    fun expiredCode_isRejectedBeforeHandshake() {
        val past = System.currentTimeMillis() - 1
        val pair = establish(expiresAt = past)
        pair.threads.forEach { it.join(15_000) }
        assertTrue(pair.serverListener.ready.count > 0)
        assertTrue(pair.serverListener.established.count > 0)
        pair.clientLink.socketClosedForTest()
        pair.serverLink.socketClosedForTest()
    }

    @Test
    fun unknownControlMessagesAreForwarded() {
        val pair = establish()
        await(pair.clientListener.ready, "client ready")
        await(pair.serverListener.ready, "server ready")

        pair.clientLink.sendControl(ControlMessage("OFFER", mapOf("count" to "1")))
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline) {
            val seen = synchronized(pair.serverListener.controls) {
                pair.serverListener.controls.any { it.type == "OFFER" }
            }
            if (seen) break
            Thread.sleep(20)
        }
        synchronized(pair.serverListener.controls) {
            assertTrue(pair.serverListener.controls.any { it.type == "OFFER" })
        }

        pair.serverLink.close("done")
        await(pair.clientListener.ended, "client ended")
    }

    @Test
    fun dataFramesReachListener() {
        val pair = establish()
        await(pair.clientListener.ready, "client ready")
        await(pair.serverListener.ready, "server ready")

        pair.clientLink.sendData("chunk".toByteArray())
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline) {
            val seen = synchronized(pair.serverListener.dataFrames) {
                pair.serverListener.dataFrames.isNotEmpty()
            }
            if (seen) break
            Thread.sleep(20)
        }
        synchronized(pair.serverListener.dataFrames) {
            assertEquals(1, pair.serverListener.dataFrames.size)
            assertEquals("chunk", String(pair.serverListener.dataFrames[0]))
        }

        pair.serverLink.close("done")
        await(pair.clientListener.ended, "client ended")
    }
}

/** Test hook: force-close the underlying socket of a link. */
private fun PeerLink.socketClosedForTest() {
    // Closing twice is safe; used to release resources in failure tests.
    close("test cleanup")
}
