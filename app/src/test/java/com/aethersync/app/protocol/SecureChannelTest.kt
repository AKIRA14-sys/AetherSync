package com.aethersync.app.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.DataOutputStream
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

class SecureChannelTest {

    private data class Link(val socket: Socket, val channel: SecureChannel)

    private fun socketPair(): Pair<Socket, Socket> {
        val listener = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        val client = Socket("127.0.0.1", listener.localPort)
        val accepted = listener.accept()
        listener.close()
        client.soTimeout = 15_000
        accepted.soTimeout = 15_000
        return client to accepted
    }

    private data class HandshakeResult(
        val client: Link?,
        val server: Link?,
        val clientError: Exception?,
        val serverError: Exception?
    )

    private fun handshakePair(
        clientCode: String = "111111",
        serverCode: String = "111111",
        clientName: String = "Alice",
        serverName: String = "Bob"
    ): HandshakeResult {
        val (clientSocket, serverSocket) = socketPair()
        var client: Link? = null
        var server: Link? = null
        var clientError: Exception? = null
        var serverError: Exception? = null
        val t1 = thread {
            try {
                client = Link(
                    clientSocket,
                    SecureChannel.handshake(clientSocket, HandshakeRole.CLIENT, clientName, clientCode)
                )
            } catch (e: Exception) {
                clientError = e
            }
        }
        val t2 = thread {
            try {
                server = Link(
                    serverSocket,
                    SecureChannel.handshake(serverSocket, HandshakeRole.SERVER, serverName, serverCode)
                )
            } catch (e: Exception) {
                serverError = e
            }
        }
        t1.join(10_000)
        t2.join(10_000)
        return HandshakeResult(client, server, clientError, serverError)
    }

    private fun bothOk(result: HandshakeResult): Pair<Link, Link> {
        assertNull("client handshake failed: ${result.clientError}", result.clientError)
        assertNull("server handshake failed: ${result.serverError}", result.serverError)
        assertNotNull("client channel missing", result.client)
        assertNotNull("server channel missing", result.server)
        return result.client!! to result.server!!
    }

    @Test
    fun handshake_succeedsAndBothSidesCanTalk() {
        val (client, server) = bothOk(handshakePair())

        server.channel.writeControl(ControlMessage("GREET", mapOf("from" to "server")))
        val message = client.channel.decodeControl(client.channel.readFrame())
        assertEquals("GREET", message?.type)
        assertEquals("server", message?.field("from"))

        client.channel.writeControl(ControlMessage("REPLY", mapOf("from" to "client")))
        val message2 = server.channel.decodeControl(server.channel.readFrame())
        assertEquals("REPLY", message2?.type)
        assertEquals("client", message2?.field("from"))
    }

    @Test
    fun handshake_wrongPairingCodeIsRejected() {
        val result = handshakePair(clientCode = "111111", serverCode = "222222")
        assertNull(result.client)
        assertNull(result.server)
        val errors = listOfNotNull(result.clientError, result.serverError)
        assertTrue("expected at least one handshake failure", errors.isNotEmpty())
    }

    @Test
    fun handshake_forgedHelloIsRejectedByServer() {
        val (clientSocket, serverSocket) = socketPair()
        var serverError: Exception? = null
        val t = thread {
            try {
                SecureChannel.handshake(serverSocket, HandshakeRole.SERVER, "Bob", "111111")
            } catch (e: Exception) {
                serverError = e
            }
        }
        val out = DataOutputStream(clientSocket.getOutputStream())
        val bogus = ControlMessage(
            "HELLO1",
            mapOf(
                "v" to "1",
                "name" to "Mallory",
                "nonce" to java.util.Base64.getEncoder().encodeToString(ByteArray(16)),
                "pub" to java.util.Base64.getEncoder().encodeToString(ByteArray(70)),
                "mac" to java.util.Base64.getEncoder().encodeToString(ByteArray(32))
            )
        ).encode().toByteArray(Charsets.UTF_8)
        out.writeInt(bogus.size)
        out.write(bogus)
        out.flush()
        t.join(10_000)
        assertNotNull("server must reject forged handshake", serverError)
        clientSocket.close()
        serverSocket.close()
    }

    @Test
    fun frames_tamperingIsDetected() {
        val (client, server) = bothOk(handshakePair())
        // Inject an unauthenticated frame straight onto the wire.
        val out = DataOutputStream(client.socket.getOutputStream())
        val nonce = ByteArray(12) { 0x42 }
        val garbage = ByteArray(32) { 0x07 }
        out.writeInt(garbage.size)
        out.write(nonce)
        out.write(garbage)
        out.flush()

        try {
            server.channel.readFrame()
            fail("tampered frame must be rejected")
        } catch (e: Exception) {
            // Expected: length/auth failure.
            assertNotNull(e.message)
        }
        // And the connection refuses to carry on silently.
        client.channel.writeControl(ControlMessage("AFTER"))
        try {
            server.channel.readFrame()
            fail("channel must not accept further traffic after tampering")
        } catch (e: Exception) {
            assertNotNull(e.message)
        }
    }

    @Test
    fun dataAndControlFrames_areDistinguishable() {
        val (client, server) = bothOk(handshakePair())

        val body = "binary-payload".toByteArray()
        client.channel.writeFrame(byteArrayOf(SecureChannel.DATA_BYTE) + body)
        val dataPayload = server.channel.readFrame()
        assertTrue(server.channel.isDataPayload(dataPayload))
        assertArrayEquals(body, server.channel.dataBody(dataPayload))

        client.channel.writeControl(ControlMessage("X"))
        val controlPayload = server.channel.readFrame()
        assertTrue(!server.channel.isDataPayload(controlPayload))
        assertEquals("X", server.channel.decodeControl(controlPayload)?.type)
    }

    @Test
    fun oversizedFrame_writeIsRejected() {
        val (client, server) = bothOk(handshakePair())
        try {
            client.channel.writeFrame(ByteArray(SecureChannel.MAX_FRAME_BYTES + 1))
            fail("oversized frame should be rejected")
        } catch (e: Exception) {
            assertTrue(e.message?.contains("too large") == true)
        }
        // Channel still healthy afterwards.
        client.channel.writeControl(ControlMessage("OK"))
        assertEquals("OK", server.channel.decodeControl(server.channel.readFrame())?.type)
    }
}
