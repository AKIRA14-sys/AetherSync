package com.aethersync.app.chat

import com.aethersync.app.protocol.ControlMessage
import java.util.Base64
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Stage 8 — chat protocol behaviour: ticks, quotes, reactions, sketch
 * chunk assembly and the pocket-notification hook. Pure JVM: a fake pipe
 * captures everything the manager would put on the wire.
 */
class ChatManagerTest {

    private val sent = mutableListOf<ControlMessage>()

    private fun attach(host: Boolean = true, onIncoming: (() -> Unit)? = null) {
        sent.clear()
        ChatManager.attach(
            sendControl = { m -> sent.add(m); true },
            isHost = host,
            peerName = "Peer",
            onIncoming = onIncoming
        )
    }

    @After
    fun tearDown() {
        ChatManager.detach()
    }

    private fun last(type: String): ControlMessage? = sent.lastOrNull { it.type == type }

    private fun receive(msg: ControlMessage) {
        val consumed = ChatManager.onControl(msg)
        assertTrue("expected $msg to be consumed", consumed)
    }

    // ------------------------------------------------------------ basics

    @Test
    fun `sendText emits MSG and appends a SENDING bubble`() {
        attach()
        assertTrue(ChatManager.sendText("hello 😄"))
        val msg = last("MSG")!!
        assertEquals("hello 😄", msg.field("text"))
        val bubble = ChatManager.state.value.messages.single()
        assertTrue(bubble.mine)
        assertEquals(ChatTick.SENDING, bubble.tick)
        assertEquals(1, sent.count { it.type == "MSG" })
    }

    @Test
    fun `blank or capped text behaves honestly`() {
        attach()
        assertFalse(ChatManager.sendText("   "))
        assertEquals(0, sent.size)
        assertTrue(ChatManager.sendText("x".repeat(5000)))
        assertEquals(ChatManager.MAX_TEXT, ChatManager.state.value.messages.single().text.length)
    }

    @Test
    fun `delivery and seen ticks round-trip`() {
        attach()
        ChatManager.sendText("hi")
        val id = ChatManager.state.value.messages.single().id
        receive(ControlMessage("MSG_OK", mapOf("id" to id)))
        assertEquals(ChatTick.DELIVERED, ChatManager.state.value.messages.single().tick)
        receive(ControlMessage("MSG_SEEN", mapOf("id" to id)))
        assertEquals(ChatTick.SEEN, ChatManager.state.value.messages.single().tick)
    }

    @Test
    fun `inbound MSG is acked, deduped and pings the notification hook`() {
        var alerts = 0
        attach(onIncoming = { alerts++ })
        val inbound = ControlMessage(
            "MSG", mapOf("id" to "m1", "text" to "yo", "ts" to "1000")
        )
        receive(inbound)
        assertEquals(1, ChatManager.state.value.messages.size)
        assertFalse(ChatManager.state.value.messages.single().mine)
        assertEquals("m1", last("MSG_OK")!!.field("id"))
        assertEquals(1, alerts)
        receive(inbound) // duplicate delivery
        assertEquals(1, ChatManager.state.value.messages.size)
        assertEquals(1, alerts)
    }

    @Test
    fun `notification hook stays silent while the chat screen is open`() {
        var alerts = 0
        attach(onIncoming = { alerts++ })
        ChatManager.setScreenVisible(true)
        receive(ControlMessage("MSG", mapOf("id" to "m1", "text" to "hi", "ts" to "1")))
        assertEquals(0, alerts)
        ChatManager.setScreenVisible(false)
        receive(ControlMessage("MSG", mapOf("id" to "m2", "text" to "hi2", "ts" to "2")))
        assertEquals(1, alerts)
    }

    // ------------------------------------------------------------- typing

    @Test
    fun `typing flag only emits on transitions`() {
        attach()
        ChatManager.setTyping(true)
        ChatManager.setTyping(true)
        assertEquals(1, sent.count { it.type == "TYPING" })
        assertEquals("1", last("TYPING")!!.field("v"))
        ChatManager.setTyping(false)
        assertEquals(2, sent.count { it.type == "TYPING" })
        assertEquals("0", last("TYPING")!!.field("v"))
    }

    // ------------------------------------------------------------- quotes

    @Test
    fun `reply chip is included in MSG and then cleared`() {
        attach()
        ChatManager.sendText("first")
        val quoted = ChatManager.state.value.messages.single()
        ChatManager.setReplyTo(quoted)
        assertTrue(ChatManager.sendText("second"))
        val msg = last("MSG")!!
        assertEquals("first", msg.field("q"))
        assertEquals("1", msg.field("qmine"))
        assertEquals(null, ChatManager.state.value.replyTo)
        val bubble = ChatManager.state.value.messages.last()
        assertEquals("first", bubble.quote)
        assertTrue(bubble.quoteMine)
    }

    @Test
    fun `inbound MSG with quote renders ownership from both sides`() {
        attach()
        receive(
            ControlMessage(
                "MSG",
                mapOf("id" to "m1", "text" to "reply!", "ts" to "1",
                    "q" to "their earlier", "qmine" to "0")
            )
        )
        val bubble = ChatManager.state.value.messages.single()
        assertEquals("their earlier", bubble.quote)
        // qmine=0 → the quote belongs to the peer on BOTH devices.
        assertFalse(bubble.quoteMine)
    }

    // ---------------------------------------------------------- reactions

    @Test
    fun `double-tap reaction toggles live and syncs`() {
        attach()
        receive(ControlMessage("MSG", mapOf("id" to "m1", "text" to "heh", "ts" to "1")))
        ChatManager.sendReaction("m1")
        assertTrue(ChatManager.state.value.messages.single().reacted)
        val on = last("REACT")!!
        assertEquals("m1", on.field("id"))
        assertEquals("1", on.field("on"))
        ChatManager.sendReaction("m1")
        assertFalse(ChatManager.state.value.messages.single().reacted)
        assertEquals("0", last("REACT")!!.field("on"))
    }

    @Test
    fun `inbound REACT marks the right bubble`() {
        attach()
        receive(ControlMessage("MSG", mapOf("id" to "m1", "text" to "x", "ts" to "1")))
        receive(ControlMessage("REACT", mapOf("id" to "m1", "on" to "1")))
        assertTrue(ChatManager.state.value.messages.single().reacted)
    }

    // ------------------------------------------------------- sketch images

    private fun samplePng(bytes: Int) = ByteArray(bytes) { (it % 251).toByte() }

    @Test
    fun `sendImage chunks the PNG and records the bubble`() {
        attach()
        val png = samplePng(ChatManager.IMG_CHUNK * 2 + 500)
        assertTrue(ChatManager.sendImage(png))
        val imgs = sent.filter { it.type == "IMG" }
        assertEquals(3, imgs.size)
        imgs.forEachIndexed { i, part ->
            assertEquals(i.toString(), part.field("n"))
            assertEquals("3", part.field("total"))
        }
        // Chunks reassemble to the original bytes.
        val rebuilt = imgs.sortedBy { it.intField("n")!! }
            .map { Base64.getDecoder().decode(it.field("data")!!) }
            .reduce { acc, b -> acc + b }
        assertTrue(png.contentEquals(rebuilt))
        assertTrue(ChatManager.state.value.messages.single().imageBytes != null)
    }

    @Test
    fun `replying to an image quotes a photo label, not empty text`() {
        attach()
        assertTrue(ChatManager.sendImage(samplePng(600)))
        val image = ChatManager.state.value.messages.single()
        ChatManager.setReplyTo(image)
        assertTrue(ChatManager.sendText("look at this"))
        val msg = last("MSG")!!
        assertEquals("\ud83d\uddec\ufe0f image", msg.field("q"))
        assertEquals("\ud83d\uddec\ufe0f image", ChatManager.state.value.messages.last().quote)
    }

    @Test
    fun `inbound IMG parts assemble once and ack`() {
        attach()
        val png = samplePng(ChatManager.IMG_CHUNK + 100)
        val parts = listOf(0, 1).map { n ->
            val from = n * ChatManager.IMG_CHUNK
            val chunk = png.copyOfRange(from, minOf(from + ChatManager.IMG_CHUNK, png.size))
            ControlMessage(
                "IMG",
                mapOf(
                    "id" to "img1", "n" to n.toString(), "total" to "2",
                    "data" to Base64.getEncoder().encodeToString(chunk)
                )
            )
        }
        receive(parts[0]) // incomplete: no bubble yet
        assertTrue(ChatManager.state.value.messages.isEmpty())
        receive(parts[1])
        val bubble = ChatManager.state.value.messages.single()
        assertNotNull(bubble.imageBytes)
        assertTrue(png.contentEquals(bubble.imageBytes!!))
        assertEquals("img1", last("MSG_OK")!!.field("id"))
        receive(parts[0]) // retransmit must not duplicate
        assertEquals(1, ChatManager.state.value.messages.size)
    }

    @Test
    fun `oversized or nonsensical IMG parts are ignored`() {
        attach()
        receive(
            ControlMessage(
                "IMG",
                mapOf("id" to "bad", "n" to "0", "total" to "999", "data" to "AAAA")
            )
        )
        assertTrue(ChatManager.state.value.messages.isEmpty())
        receive(
            ControlMessage(
                "IMG",
                mapOf("id" to "bad2", "n" to "5", "total" to "2", "data" to "AAAA")
            )
        )
        assertTrue(ChatManager.state.value.messages.isEmpty())
    }

    // --------------------------------------------------- stage 10: duel/hm

    @Test
    fun `host duelBegin arms a random-delay DUEL_START`() {
        attach(host = true)
        ChatManager.duelBegin()
        val start = last("DUEL_START")!!
        val wait = start.intField("wait")!!
        assertTrue(wait in 1500..4500)
        assertEquals("wait", ChatManager.state.value.duelPhase)
        assertEquals(wait, ChatManager.state.value.duelWaitMs)
        // A second begin while armed must not restart or re-emit.
        ChatManager.duelBegin()
        assertEquals(1, sent.count { it.type == "DUEL_START" })
    }

    @Test
    fun `guest duelBegin asks the host instead of starting`() {
        attach(host = false)
        ChatManager.duelBegin()
        assertEquals("DUEL_BEGIN", last("DUEL_BEGIN")!!.type)
        assertEquals("idle", ChatManager.state.value.duelPhase)
    }

    @Test
    fun `host hangman guess applies locally and broadcasts full state`() {
        attach(host = true)
        ChatManager.hmNewWord()
        val idx = last("HM_NEW")!!.intField("i")!!
        assertEquals(idx, ChatManager.state.value.hmIdx)
        sent.clear()
        assertTrue(ChatManager.hmGuess('z')) // whatever the word is, z may or may not land
        val state = last("HM_STATE")!!
        assertEquals(idx.toString(), state.field("i"))
        assertEquals(ChatManager.state.value.hmWrong.toString(), state.field("w"))
        assertEquals(ChatManager.state.value.hmGuesses, state.field("g"))
    }

    @Test
    fun `guest hangman guess ships the letter only`() {
        attach(host = false)
        receive(
            ControlMessage(
                "HM_NEW",
                mapOf("i" to "0") // "android"
            )
        )
        assertTrue(ChatManager.hmGuess('a'))
        val guess = last("HM_GUESS")!!
        assertEquals("a", guess.field("c"))
        assertTrue(last("HM_STATE") == null) // guest never broadcasts
    }

    @Test
    fun `game picker accepts the stage-10 kinds`() {
        attach()
        ChatManager.setGameKind("duel")
        assertEquals("duel", ChatManager.state.value.gameKind)
        assertEquals("GAME_KIND", last("GAME_KIND")!!.type)
        ChatManager.setGameKind("nope")
        assertEquals("duel", ChatManager.state.value.gameKind) // rejected
        receive(ControlMessage("GAME_KIND", mapOf("k" to "hm")))
        assertEquals("hm", ChatManager.state.value.gameKind)
    }

    // --------------------------------------------------- stage 11: voice/canvas

    @Test
    fun `sendAudio chunks as AUD and records the bubble`() {
        attach()
        val amr = ByteArray(ChatManager.IMG_CHUNK + 300) { (it % 127).toByte() }
        assertTrue(ChatManager.sendAudio(amr))
        val parts = sent.filter { it.type == "AUD" }
        assertEquals(2, parts.size)
        val rebuilt = parts.sortedBy { it.intField("n")!! }
            .map { Base64.getDecoder().decode(it.field("data")!!) }
            .reduce { acc, b -> acc + b }
        assertTrue(amr.contentEquals(rebuilt))
        val bubble = ChatManager.state.value.messages.single()
        assertNotNull(bubble.audioBytes)
        assertEquals(null, bubble.imageBytes)
    }

    @Test
    fun `inbound AUD assembles into an audio message`() {
        attach()
        val amr = ByteArray(500) { 7 }
        val part = ControlMessage(
            "AUD",
            mapOf(
                "id" to "a1", "n" to "0", "total" to "1",
                "data" to Base64.getEncoder().encodeToString(amr)
            )
        )
        receive(part)
        val bubble = ChatManager.state.value.messages.single()
        assertNotNull(bubble.audioBytes)
        assertTrue(amr.contentEquals(bubble.audioBytes!!))
        assertEquals(null, bubble.imageBytes)
        assertEquals("a1", last("MSG_OK")!!.field("id"))
    }

    @Test
    fun `canvas strokes stream and clear on both sides`() {
        attach()
        val id = ChatManager.canvasStart("#FF8B5CF6")!!
        ChatManager.canvasPoint(id, 0.5f, 0.25f)
        ChatManager.canvasPoint(id, 0.6f, 0.3f)
        val local = ChatManager.strokes.value.single()
        assertEquals(id, local.id)
        assertEquals(2, local.points.size)
        // Wire traffic: one START + two PTs.
        assertEquals(1, sent.count { it.type == "CVS_START" })
        assertEquals(2, sent.count { it.type == "CVS_PT" })

        // Peer's stroke arrives.
        receive(ControlMessage("CVS_START", mapOf("id" to "peer1", "c" to "#FFFFFFFF")))
        receive(
            ControlMessage(
                "CVS_PT",
                mapOf("id" to "peer1", "x" to "0.100", "y" to "0.900")
            )
        )
        assertEquals(2, ChatManager.strokes.value.size)
        assertEquals(0.1f, ChatManager.strokes.value[1].points.single().first, 0.001f)

        ChatManager.canvasClear()
        assertTrue(ChatManager.strokes.value.isEmpty())
        receive(ControlMessage("CVS_CLEAR"))
        assertEquals(0, ChatManager.strokes.value.size)
    }

    @Test
    fun `points for unknown strokes are ignored`() {
        attach()
        receive(
            ControlMessage(
                "CVS_PT",
                mapOf("id" to "ghost", "x" to "0.5", "y" to "0.5")
            )
        )
        assertTrue(ChatManager.strokes.value.isEmpty())
    }

    @Test
    fun `detach wipes the shared canvas too`() {
        attach()
        val id = ChatManager.canvasStart("#FFFFFFFF")!!
        ChatManager.canvasPoint(id, 0.1f, 0.1f)
        ChatManager.detach()
        assertTrue(ChatManager.strokes.value.isEmpty())
    }

    // ------------------------------------------------------------ lifecycle

    @Test
    fun `detach wipes everything - disappearing chat`() {
        attach()
        ChatManager.sendText("secret")
        receive(ControlMessage("MSG", mapOf("id" to "m1", "text" to "other", "ts" to "1")))
        ChatManager.detach()
        val st = ChatManager.state.value
        assertTrue(st.messages.isEmpty())
        assertFalse(st.connected)
        assertEquals(null, st.replyTo)
    }
}
