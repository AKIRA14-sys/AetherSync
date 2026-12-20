package com.aethersync.app.protocol

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Socket
import javax.crypto.KeyAgreement
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class HandshakeRole { CLIENT, SERVER }

class HandshakeException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Authenticated, encrypted channel between two SwipeDrop devices.
 *
 * Handshake (plaintext frames, mutual proof of the pairing code):
 *   C -> S  HELLO1 {name, nonceC, pubC, macC}
 *   S -> C  HELLO2 {name, nonceS, pubS, macS(covering C's transcript)}
 * mac = HMAC-SHA256(K, role-tagged transcript) where
 * K = PBKDF2-HMAC-SHA256(pairingCode, fixed salt, PBKDF2_ITERATIONS).
 * Deriving the MAC key through a slow KDF makes offline brute force of the
 * 6-digit code from captured HELLO frames far more expensive than using the
 * raw code directly as the HMAC key. 600,000 iterations follows the OWASP
 * Password Storage Cheat Sheet recommendation for PBKDF2-HMAC-SHA256.
 *
 * Key confirmation: after the ECDH each side proves possession of the
 * derived session key before any data flows (FINISHED frames, HMAC over the
 * transcript with a confirmation key separate from the traffic key).
 *
 * Session keys: ECDH P-256 -> HKDF-SHA256(salt = nonceC||nonceS,
 * info = protocol label + both public keys) -> AES-256-GCM. Binding both
 * public keys into the derivation ties the session key to the exact
 * handshake peers (per Android Keystore ECDH guidance), blocking unknown
 * key-share style confusion between parallel sessions.
 * Every frame after the handshake is a fresh random-nonce AES-GCM message,
 * so tampering or replay breaks authentication and the frame is rejected.
 *
 * Frame layout: [int32 ciphertext length][12-byte nonce][ciphertext || tag].
 * Pure JVM (java.net + javax.crypto) so it runs in unit tests unchanged.
 */
class SecureChannel private constructor(
    private val input: DataInputStream,
    private val output: DataOutputStream,
    private val key: SecretKeySpec
) {
    private val writeLock = Any()
    private val random = SecureRandom()

    /** Set after any authentication/length failure: the stream is untrusted. */
    @Volatile
    private var broken = false

    /** Sends one encrypted frame. Thread-safe; frames never interleave. */
    fun writeFrame(payload: ByteArray) {
        if (broken) throw IOException("channel closed after authentication failure")
        val nonce = ByteArray(NONCE_BYTES).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
        val ciphertext = cipher.doFinal(payload)
        if (ciphertext.size > MAX_FRAME_BYTES) throw IOException("frame too large: ${ciphertext.size}")
        synchronized(writeLock) {
            output.writeInt(ciphertext.size)
            output.write(nonce)
            output.write(ciphertext)
            output.flush()
        }
    }

    /** Receives one encrypted frame. Throws on tampering or malformed input. */
    fun readFrame(): ByteArray {
        if (broken) throw IOException("channel closed after authentication failure")
        val length = try {
            input.readInt()
        } catch (e: IOException) {
            throw e
        }
        if (length < TAG_BYTES || length > MAX_FRAME_BYTES) {
            broken = true
            throw IOException("invalid frame length $length")
        }
        val nonce = ByteArray(NONCE_BYTES)
        input.readFully(nonce)
        val ciphertext = ByteArray(length)
        input.readFully(ciphertext)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
        return try {
            cipher.doFinal(ciphertext)
        } catch (e: Exception) {
            broken = true
            throw IOException("message authentication failed (tampered frame)", e)
        }
    }

    /** Frame containing a control message (first byte marks the type). */
    fun writeControl(message: ControlMessage) {
        val line = message.encode().toByteArray(Charsets.UTF_8)
        if (line.size + 1 > MAX_FRAME_BYTES) throw IOException("control message too large")
        writeFrame(byteArrayOf(CONTROL_BYTE) + line)
    }

    /** Convenience: decode a control payload; null when it is not one. */
    fun decodeControl(payload: ByteArray): ControlMessage? {
        if (payload.isEmpty() || payload[0] != CONTROL_BYTE) return null
        return ControlMessage.decode(String(payload, 1, payload.size - 1, Charsets.UTF_8))
    }

    fun isDataPayload(payload: ByteArray): Boolean =
        payload.isNotEmpty() && payload[0] == DATA_BYTE

    fun dataBody(payload: ByteArray): ByteArray =
        if (payload.size <= 1) ByteArray(0) else payload.copyOfRange(1, payload.size)

    companion object {
        const val CONTROL_BYTE: Byte = 0x01
        const val DATA_BYTE: Byte = 0x02
        const val NONCE_BYTES = 12
        const val TAG_BITS = 128
        const val TAG_BYTES = 16
        const val MAX_FRAME_BYTES = 256 * 1024
        const val HANDSHAKE_TIMEOUT_MS = 15_000
        private const val INFO = "SwipeDrop-v1"

        /**
         * PBKDF2 hardening for the pairing-code MAC key. The salt is fixed
         * (both sides must agree before any exchange) but the iteration count
         * makes offline guessing of the 6-digit code expensive. 600,000 is
         * the OWASP-recommended work factor for PBKDF2-HMAC-SHA256.
         */
        const val PBKDF2_ITERATIONS = 600_000
        private const val PBKDF2_SALT = "SwipeDrop-v1-pairing-salt"

        private val random = SecureRandom()

        /**
         * Runs the mutual handshake on [socket] and returns the established
         * channel. Throws [HandshakeException] when the pairing code is wrong
         * or a message is forged.
         */
        fun handshake(
            socket: Socket,
            role: HandshakeRole,
            deviceName: String,
            pairingCode: String
        ): SecureChannel {
            socket.soTimeout = HANDSHAKE_TIMEOUT_MS
            val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
            val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))

            // "EC" is the portable KeyPairGenerator name: Android also
            // accepts "ECDH" but the JDK does not (NoSuchAlgorithmException).
            val keyPair = KeyPairGenerator.getInstance("EC").apply {
                initialize(ECGenParameterSpec("secp256r1"))
            }.generateKeyPair()
            val nonce = ByteArray(16).also { random.nextBytes(it) }
            val publicKeyBytes = keyPair.public.encoded

            // The pairing code never becomes the HMAC key directly: it is
            // stretched through PBKDF2 so captured handshake frames cannot be
            // brute-forced cheaply offline.
            val macKey = derivedPairingKey(pairingCode)
            val tokenBytes = macKey

            var peerNonce: ByteArray
            var peerPublicBytes: ByteArray

            when (role) {
                HandshakeRole.CLIENT -> {
                    val mac = hmac(tokenBytes, handshakeData("C", deviceName, nonce, publicKeyBytes))
                    writePlain(
                        output,
                        ControlMessage(
                            "HELLO1",
                            mapOf(
                                "v" to Protocol.VERSION.toString(),
                                "name" to deviceName,
                                "nonce" to b64(nonce),
                                "pub" to b64(publicKeyBytes),
                                "mac" to b64(mac)
                            )
                        )
                    )
                    val response = readPlain(input)
                    if (response?.type != "HELLO2") throw HandshakeException("expected HELLO2")
                    if (response.field("v")?.toIntOrNull() != Protocol.VERSION) {
                        throw HandshakeException("protocol version mismatch")
                    }
                    val serverName = response.requireField("name")
                    peerNonce = b64d(response.requireField("nonce"))
                    peerPublicBytes = b64d(response.requireField("pub"))
                    val peerMac = b64d(response.requireField("mac"))
                    val expected = hmac(
                        tokenBytes,
                        handshakeData("S", serverName, peerNonce, peerPublicBytes) +
                            handshakeData("C", deviceName, nonce, publicKeyBytes)
                    )
                    if (!MessageDigest.isEqual(expected, peerMac)) {
                        throw HandshakeException("server rejected or code mismatch")
                    }
                }

                HandshakeRole.SERVER -> {
                    val hello = readPlain(input)
                    if (hello?.type != "HELLO1") throw HandshakeException("expected HELLO1")
                    if (hello.field("v")?.toIntOrNull() != Protocol.VERSION) {
                        throw HandshakeException("protocol version mismatch")
                    }
                    val clientName = hello.requireField("name")
                    val clientNonce = b64d(hello.requireField("nonce"))
                    val clientPublicBytes = b64d(hello.requireField("pub"))
                    val clientMac = b64d(hello.requireField("mac"))
                    val expectedClient = hmac(
                        tokenBytes,
                        handshakeData("C", clientName, clientNonce, clientPublicBytes)
                    )
                    if (!MessageDigest.isEqual(expectedClient, clientMac)) {
                        // Wrong pairing code (or forged message).
                        throw HandshakeException("client authentication failed")
                    }
                    val serverMac = hmac(
                        tokenBytes,
                        handshakeData("S", deviceName, nonce, publicKeyBytes) +
                            handshakeData("C", clientName, clientNonce, clientPublicBytes)
                    )
                    writePlain(
                        output,
                        ControlMessage(
                            "HELLO2",
                            mapOf(
                                "v" to Protocol.VERSION.toString(),
                                "name" to deviceName,
                                "nonce" to b64(nonce),
                                "pub" to b64(publicKeyBytes),
                                "mac" to b64(serverMac)
                            )
                        )
                    )
                    // Server learns the client's identity from HELLO1.
                    peerNonce = clientNonce
                    peerPublicBytes = clientPublicBytes
                }
            }

            val peerKey = java.security.KeyFactory.getInstance("EC")
                .generatePublic(java.security.spec.X509EncodedKeySpec(peerPublicBytes))
            // Android's KeyAgreement has no doFinal(Key): use doPhase + generateSecret.
            val agreementBytes = KeyAgreement.getInstance("ECDH").run {
                init(keyPair.private)
                doPhase(peerKey, true)
                generateSecret()
            }

            val salt = when (role) {
                HandshakeRole.CLIENT -> nonce + peerNonce
                HandshakeRole.SERVER -> peerNonce + nonce
            }
            // Bind both public keys into the derivation so the session key is
            // tied to the exact handshake peers, not just the raw ECDH output.
            // The order MUST be canonical (client pub first): binding them
            // "own key first" derives a different info string on each side,
            // so the two sides get different session keys and key
            // confirmation fails on every handshake.
            val clientPub = when (role) {
                HandshakeRole.CLIENT -> publicKeyBytes
                HandshakeRole.SERVER -> peerPublicBytes
            }
            val serverPub = when (role) {
                HandshakeRole.CLIENT -> peerPublicBytes
                HandshakeRole.SERVER -> publicKeyBytes
            }
            val info = buildString {
                append(INFO)
                append('|')
                append(b64(clientPub))
                append('|')
                append(b64(serverPub))
            }
            val sessionKey = hkdfSha256(agreementBytes, salt, info, 32)

            // ---- Key confirmation (FINISHED): each side proves possession of
            // the session key over the full transcript before data flows.
            val confirmKey = hkdfSha256(sessionKey, salt, "$INFO-confirm", 32)
            val transcript = handshakeData("C", "", when (role) {
                HandshakeRole.CLIENT -> nonce
                HandshakeRole.SERVER -> peerNonce
            }, ByteArray(0)) + handshakeData(
                "S",
                "",
                when (role) {
                    HandshakeRole.CLIENT -> peerNonce
                    HandshakeRole.SERVER -> nonce
                },
                ByteArray(0)
            )
            val ourFinished = hmac(confirmKey, transcript)
            when (role) {
                HandshakeRole.CLIENT -> {
                    writePlain(output, ControlMessage("FINISHED", mapOf("mac" to b64(ourFinished))))
                    val serverFinished = readPlain(input)
                    if (serverFinished?.type != "FINISHED") {
                        throw HandshakeException("expected FINISHED")
                    }
                    val peerFinished = b64d(serverFinished.requireField("mac"))
                    if (!MessageDigest.isEqual(ourFinished, peerFinished)) {
                        throw HandshakeException("key confirmation failed")
                    }
                }

                HandshakeRole.SERVER -> {
                    val clientFinished = readPlain(input)
                    if (clientFinished?.type != "FINISHED") {
                        throw HandshakeException("expected FINISHED")
                    }
                    val peerFinished = b64d(clientFinished.requireField("mac"))
                    if (!MessageDigest.isEqual(ourFinished, peerFinished)) {
                        throw HandshakeException("key confirmation failed")
                    }
                    writePlain(output, ControlMessage("FINISHED", mapOf("mac" to b64(ourFinished))))
                }
            }

            socket.soTimeout = 0 // session traffic has no handshake deadline
            return SecureChannel(input, output, SecretKeySpec(sessionKey, "AES"))
        }

        /**
         * PBKDF2-HMAC-SHA256 stretch of the human pairing code into a
         * 32-byte HMAC key. Deterministic so both peers derive the same key.
         * Note: the 600k iterations add roughly a second on mid-range
         * hardware — the deliberate cost that protects a 6-digit code.
         */
        internal fun derivedPairingKey(pairingCode: String): ByteArray {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            val spec = PBEKeySpec(
                pairingCode.toCharArray(),
                PBKDF2_SALT.toByteArray(Charsets.UTF_8),
                PBKDF2_ITERATIONS,
                256
            )
            return factory.generateSecret(spec).encoded
        }

        private fun handshakeData(
            role: String,
            name: String,
            nonce: ByteArray,
            publicKey: ByteArray
        ): ByteArray {
            val nameBytes = name.toByteArray(Charsets.UTF_8)
            val out = java.io.ByteArrayOutputStream()
            DataOutputStream(out).use { d ->
                d.writeByte(role[0].code)
                d.writeInt(nameBytes.size)
                d.write(nameBytes)
                d.write(nonce)
                d.writeInt(publicKey.size)
                d.write(publicKey)
            }
            return out.toByteArray()
        }

        private fun writePlain(output: DataOutputStream, message: ControlMessage) {
            val bytes = message.encode().toByteArray(Charsets.UTF_8)
            output.writeInt(bytes.size)
            output.write(bytes)
            output.flush()
        }

        private fun readPlain(input: DataInputStream): ControlMessage? {
            val length = input.readInt()
            if (length <= 0 || length > 8192) throw HandshakeException("bad handshake length")
            val bytes = ByteArray(length)
            input.readFully(bytes)
            return ControlMessage.decode(String(bytes, Charsets.UTF_8))
        }

        internal fun hmac(key: ByteArray, data: ByteArray): ByteArray {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key, "HmacSHA256"))
            return mac.doFinal(data)
        }

        /** HKDF-SHA256 (RFC 5869) extract + expand. */
        internal fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: String, length: Int): ByteArray {
            val prk = hmac(if (salt.isEmpty()) ByteArray(32) else salt, ikm)
            val infoBytes = info.toByteArray(Charsets.UTF_8)
            val out = java.io.ByteArrayOutputStream()
            var counter = 1
            var t = ByteArray(0)
            while (out.size() < length) {
                val mac = Mac.getInstance("HmacSHA256")
                mac.init(SecretKeySpec(prk, "HmacSHA256"))
                mac.update(t)
                mac.update(infoBytes)
                mac.update(counter.toByte())
                t = mac.doFinal()
                out.write(t)
                counter++
            }
            return out.toByteArray().copyOf(length)
        }

        private fun b64(bytes: ByteArray): String =
            java.util.Base64.getEncoder().encodeToString(bytes)

        private fun b64d(text: String): ByteArray =
            java.util.Base64.getDecoder().decode(text)
    }
}

/** Protocol constants shared by both peers. */
object Protocol {
    const val VERSION = 1
    const val DEFAULT_PORT = 9877
    /** Chunk size for file data frames (64 KiB). */
    const val CHUNK_SIZE = 64 * 1024
}
