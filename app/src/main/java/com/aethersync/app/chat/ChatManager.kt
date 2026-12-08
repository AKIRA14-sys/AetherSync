package com.aethersync.app.chat

import com.aethersync.app.protocol.ControlMessage
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Delivery state of a message the local user sent. */
enum class ChatTick { SENDING, DELIVERED, SEEN, FAILED }

data class ChatMessage(
    val id: String,
    val text: String,
    val mine: Boolean,
    val atMillis: Long,
    val tick: ChatTick = ChatTick.SENDING,
    /** Stage 8: in-memory sketch PNG (never written to disk). */
    val imageBytes: ByteArray? = null,
    /** Stage 8: double-tap heart, live only. */
    val reacted: Boolean = false,
    /** Stage 8: quoted snippet of an earlier message + who owned it. */
    val quote: String? = null,
    val quoteMine: Boolean = false
)

/**
 * Everything the chat UI needs, as an immutable snapshot. Messages are
 * held IN MEMORY ONLY — nothing is ever written to disk (disappearing
 * chat). The board/scores mirror the pure [TicTacToeGame] so Compose
 * recomposes on every move.
 */
data class ChatUiState(
    val connected: Boolean = false,
    val isHost: Boolean = false,
    val peerName: String? = null,
    val startedAtMillis: Long = 0L,
    val messages: List<ChatMessage> = emptyList(),
    val peerTyping: Boolean = false,
    val replyTo: ChatMessage? = null,
    val board: List<Char> = List(9) { TicTacToeGame.EMPTY },
    val turn: Char? = null,
    val gameOver: Boolean = false,
    val winner: Char? = null,
    val winningLine: List<Int>? = null,
    val xWins: Int = 0,
    val oWins: Int = 0,
    val draws: Int = 0,
    val myMark: Char = 'X',
    /** Stage 9: which game the picker shows — "ttt", "c4" or "rps". */
    val gameKind: String = "ttt",
    // ---- Connect Four (42 cells, row 0 = top) ----
    val c4: List<Char> = List(ConnectFour.ROWS * ConnectFour.COLS) { ConnectFour.EMPTY },
    val c4Turn: Char? = 'X',
    val c4Over: Boolean = false,
    val c4Winner: Char? = null,
    val c4Line: List<Int>? = null,
    val c4HostWins: Int = 0,
    val c4GuestWins: Int = 0,
    val c4Draws: Int = 0,
    // ---- Rock-Paper-Scissors (best of 3) ----
    val rpsRound: Int = 1,
    val rpsHostWins: Int = 0,
    val rpsGuestWins: Int = 0,
    val rpsHostPick: Char? = null,
    val rpsGuestPick: Char? = null,
    val rpsMatchOver: Boolean = false,
    /** 'H' / 'G' / 'D' once both picks are in, else null. */
    val rpsResult: Char? = null
)

/**
 * Stage-7 "Bored Mode" hub: disappearing text/emoji chat plus a
 * Tic-Tac-Toe duel, riding the same encrypted control channel as file
 * transfers. Pure Kotlin — no Android imports — so the protocol logic is
 * unit-testable. SessionManager attaches the send pipe when a session is
 * established and detaches (clearing everything) when it ends.
 *
 * Wire types (all ride the existing SDP1 line codec):
 *   MSG {id,text,ts}  -> auto MSG_OK {id}; visible screen replies MSG_SEEN {id}
 *   TYPING {v}
 *   GAME_MOVE {n} / GAME_RESET
 */
object ChatManager {

    const val MAX_TEXT = 2000
    val GAME_KINDS = setOf("ttt", "c4", "rps")
    /** Stage 8 sketch limits: PNG chunks ride the 16 KiB control line
     *  (the codec base64s once, we base64 the chunk once → 8 KiB raw). */
    const val IMG_CHUNK = 8 * 1024
    const val MAX_IMG_BYTES = 300 * 1024
    const val MAX_IMG_PARTS = 40

    private val _state = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = _state.asStateFlow()

    // sendPipe/detach are touched from the reader thread while the UI
    // sends — volatile/concurrent structures keep that honest.
    @Volatile private var sendPipe: ((ControlMessage) -> Boolean)? = null
    private var game: TicTacToeGame? = null
    private var c4Game: ConnectFour? = null
    private var rpsGame: RpsGame? = null
    private val gameLock = Any()
    private val seenSent: MutableSet<String> =
        java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile private var lastTypingSent = false
    @Volatile private var screenVisible = false
    @Volatile private var onIncoming: (() -> Unit)? = null
    private val imgLock = Any()
    private val imgParts = HashMap<String, Array<ByteArray?>>()
    private val imgTotals = HashMap<String, Int>()

    // ------------------------------------------------------------- lifecycle

    /** Called by SessionManager once both humans approved the session. */
    fun attach(
        sendControl: (ControlMessage) -> Boolean,
        isHost: Boolean,
        peerName: String?,
        onIncoming: (() -> Unit)? = null
    ) {
        sendPipe = sendControl
        this.onIncoming = onIncoming
        synchronized(gameLock) {
            game = TicTacToeGame(hostIsX = isHost)
            c4Game = ConnectFour()
            rpsGame = RpsGame()
        }
        synchronized(imgLock) {
            imgParts.clear()
            imgTotals.clear()
        }
        seenSent.clear()
        lastTypingSent = false
        screenVisible = false
        _state.value = ChatUiState(
            connected = true,
            isHost = isHost,
            peerName = peerName,
            startedAtMillis = System.currentTimeMillis(),
            myMark = if (isHost) 'X' else 'O'
        )
    }

    /** Session ended — everything disappears (nothing was ever saved). */
    fun detach() {
        sendPipe = null
        onIncoming = null
        synchronized(gameLock) {
            game = null
            c4Game = null
            rpsGame = null
        }
        synchronized(imgLock) {
            imgParts.clear()
            imgTotals.clear()
        }
        seenSent.clear()
        lastTypingSent = false
        screenVisible = false
        _state.value = ChatUiState()
    }

    /** Stage 8: true only while the chat screen is composed AND resumed. */
    fun setScreenVisible(v: Boolean) {
        screenVisible = v
    }

    /** Stage 8: quote chip / cancel. */
    fun setReplyTo(msg: ChatMessage?) {
        _state.update { it.copy(replyTo = msg) }
    }

    /** Leaving the chat screen — the spec: close the chat, it's gone. */
    fun clearMessages() {
        _state.update { it.copy(messages = emptyList(), peerTyping = false, replyTo = null) }
    }

    // -------------------------------------------------------------- sending

    /** Swipe-up send. Returns false when blank / not connected / link gone. */
    fun sendText(raw: String): Boolean {
        val text = raw.take(MAX_TEXT)
        if (text.isBlank()) return false
        val s = _state.value
        if (!s.connected) return false
        val id = UUID.randomUUID().toString()
        val ts = System.currentTimeMillis()
        val reply = s.replyTo
        _state.update {
            it.copy(
                messages = it.messages + ChatMessage(
                    id = id, text = text, mine = true, atMillis = ts,
                    quote = reply?.let { q -> quoteText(q) },
                    quoteMine = reply?.mine == true
                ),
                replyTo = null
            )
        }
        val fields = mutableMapOf("id" to id, "text" to text, "ts" to ts.toString())
        reply?.let {
            fields["q"] = quoteText(it)
            fields["qmine"] = if (it.mine) "1" else "0"
        }
        val ok = emit(ControlMessage("MSG", fields))
        if (!ok) markTick(id, ChatTick.FAILED)
        else setTyping(false)
        return ok
    }

    private fun quoteText(q: ChatMessage): String =
        (if (q.imageBytes != null) "✏️ drawing" else q.text).take(120)

    /** Tap-to-retry on a failed bubble. */
    fun retry(id: String) {
        val msg = _state.value.messages.find { it.id == id && it.mine } ?: return
        markTick(id, ChatTick.SENDING)
        val ok = if (msg.imageBytes != null) {
            emitImageParts(msg.id, msg.imageBytes)
        } else {
            emit(
                ControlMessage(
                    "MSG",
                    mapOf("id" to msg.id, "text" to msg.text, "ts" to msg.atMillis.toString())
                )
            )
        }
        if (!ok) markTick(id, ChatTick.FAILED)
    }

    /** Local typing flag; only emits on transitions. */
    fun setTyping(v: Boolean) {
        if (!_state.value.connected || v == lastTypingSent) return
        lastTypingSent = v
        emit(ControlMessage("TYPING", mapOf("v" to if (v) "1" else "0")))
    }

    /**
     * Stage 8: send a sketch as ordered IMG chunks (base64 twice: once by
     * us for UTF-8 safety, once by the codec). The peer reassembles and
     * acks with MSG_OK — ticks reuse the message plumbing.
     */
    fun sendImage(png: ByteArray): Boolean {
        if (png.isEmpty() || png.size > MAX_IMG_BYTES) return false
        val s = _state.value
        if (!s.connected) return false
        val id = UUID.randomUUID().toString()
        val ts = System.currentTimeMillis()
        _state.update {
            it.copy(
                messages = it.messages + ChatMessage(
                    id = id, text = "", mine = true, atMillis = ts,
                    imageBytes = png
                )
            )
        }
        if (!emitImageParts(id, png)) {
            markTick(id, ChatTick.FAILED)
            return false
        }
        return true
    }

    private fun emitImageParts(id: String, png: ByteArray): Boolean {
        val total = (png.size + IMG_CHUNK - 1) / IMG_CHUNK
        val b64 = java.util.Base64.getEncoder()
        for (n in 0 until total) {
            val from = n * IMG_CHUNK
            val chunk = png.copyOfRange(from, minOf(from + IMG_CHUNK, png.size))
            val ok = emit(
                ControlMessage(
                    "IMG",
                    mapOf(
                        "id" to id,
                        "n" to n.toString(),
                        "total" to total.toString(),
                        "data" to b64.encodeToString(chunk)
                    )
                )
            )
            if (!ok) return false
        }
        return true
    }

    /** Stage 8: double-tap toggles a live ❤️ on either side. */
    fun sendReaction(id: String) {
        val msg = _state.value.messages.find { it.id == id } ?: return
        if (!_state.value.connected) return
        val on = !msg.reacted
        _state.update { st ->
            st.copy(
                messages = st.messages.map { if (it.id == id) it.copy(reacted = on) else it }
            )
        }
        emit(ControlMessage("REACT", mapOf("id" to id, "on" to if (on) "1" else "0")))
    }

    /** Tell the peer everything on screen has been read. */
    fun markSeen() {
        val s = _state.value
        if (!s.connected) return
        for (m in s.messages) {
            if (!m.mine && seenSent.add(m.id)) {
                emit(ControlMessage("MSG_SEEN", mapOf("id" to m.id)))
            }
        }
    }

    // ---------------------------------------------------------------- game

    /** Board tap from the local player; false when not allowed. */
    fun playMyMove(cell: Int): Boolean {
        var applied = false
        synchronized(gameLock) {
            val g = game ?: return false
            if (!_state.value.connected) return false
            if (g.play(cell, byHost = _state.value.isHost)) {
                pushGameLocked(g)
                applied = true
            }
        }
        if (applied) emit(ControlMessage("GAME_MOVE", mapOf("n" to cell.toString())))
        return applied
    }

    /** Rematch: fresh board, scores carry over, peer is told. */
    fun resetGame() {
        synchronized(gameLock) {
            val g = game ?: return
            g.reset()
            pushGameLocked(g)
        }
        emit(ControlMessage("GAME_RESET"))
    }

    // ----------------------------------------------------- stage 9: picker

    /** Switch the visible game on both phones. */
    fun setGameKind(kind: String) {
        if (kind !in GAME_KINDS) return
        if (!_state.value.connected) return
        if (_state.value.gameKind == kind) return
        _state.update { it.copy(gameKind = kind) }
        emit(ControlMessage("GAME_KIND", mapOf("k" to kind)))
    }

    // --------------------------------------------------- stage 9: connect4

    fun dropC4(col: Int): Boolean {
        var applied = false
        synchronized(gameLock) {
            val g = c4Game ?: return false
            if (!_state.value.connected) return false
            if (g.drop(col, byHost = _state.value.isHost)) {
                pushC4Locked(g)
                applied = true
            }
        }
        if (applied) emit(ControlMessage("C4_DROP", mapOf("col" to col.toString())))
        return applied
    }

    fun resetC4() {
        synchronized(gameLock) {
            val g = c4Game ?: return
            g.reset()
            pushC4Locked(g)
        }
        emit(ControlMessage("C4_RESET"))
    }

    // --------------------------------------------------------- stage 9: rps

    fun rpsPick(choice: Char): Boolean {
        var applied = false
        synchronized(gameLock) {
            val g = rpsGame ?: return false
            if (!_state.value.connected) return false
            if (g.pick(choice, byHost = _state.value.isHost)) {
                pushRpsLocked(g)
                applied = true
            }
        }
        if (applied) {
            emit(
                ControlMessage(
                    "RPS_PICK",
                    mapOf("r" to rpsRoundNow().toString(), "c" to choice.toString())
                )
            )
        }
        return applied
    }

    fun rpsNext() {
        synchronized(gameLock) {
            val g = rpsGame ?: return
            if (!g.nextRound()) return
            pushRpsLocked(g)
        }
        emit(ControlMessage("RPS_NEXT"))
    }

    fun rpsReset() {
        synchronized(gameLock) {
            val g = rpsGame ?: return
            g.reset()
            pushRpsLocked(g)
        }
        emit(ControlMessage("RPS_RESET"))
    }

    private fun rpsRoundNow(): Int = _state.value.rpsRound

    // ------------------------------------------------------------ inbound

    /** Returns true when the message was a chat/game type (consumed). */
    fun onControl(message: ControlMessage): Boolean {
        when (message.type) {
            "MSG" -> {
                val id = message.field("id") ?: return true
                val text = message.field("text") ?: return true
                val ts = message.longField("ts") ?: System.currentTimeMillis()
                if (_state.value.messages.none { it.id == id }) {
                    val quote = message.field("q")
                    _state.update {
                        it.copy(
                            messages = it.messages + ChatMessage(
                                id = id, text = text.take(MAX_TEXT),
                                mine = false, atMillis = ts, tick = ChatTick.DELIVERED,
                                quote = quote,
                                quoteMine = message.field("qmine") == "1"
                            ),
                            peerTyping = false
                        )
                    }
                    notifyIncoming()
                }
                emit(ControlMessage("MSG_OK", mapOf("id" to id)))
                return true
            }

            "MSG_OK" -> {
                message.field("id")?.let { markTick(it, ChatTick.DELIVERED) }
                return true
            }

            "MSG_SEEN" -> {
                message.field("id")?.let { markTick(it, ChatTick.SEEN) }
                return true
            }

            "TYPING" -> {
                val v = message.field("v") == "1"
                _state.update { it.copy(peerTyping = v) }
                return true
            }

            "IMG" -> {
                val id = message.field("id") ?: return true
                val n = message.intField("n") ?: return true
                val total = message.intField("total") ?: return true
                val data = message.field("data") ?: return true
                if (total !in 1..MAX_IMG_PARTS || n !in 0 until total) return true
                val chunk = try {
                    java.util.Base64.getDecoder().decode(data)
                } catch (e: IllegalArgumentException) {
                    return true
                }
                synchronized(imgLock) {
                    if (imgTotals[id] == null) {
                        imgTotals[id] = total
                        imgParts[id] = arrayOfNulls(total)
                    }
                    if (imgTotals[id] != total || n >= total) return true
                    imgParts[id]?.set(n, chunk)
                    val parts = imgParts[id] ?: return true
                    if (parts.any { it == null }) return true
                    val assembled = java.io.ByteArrayOutputStream()
                    var size = 0
                    for (p in parts) {
                        val bytes = p ?: return true
                        size += bytes.size
                        if (size > MAX_IMG_BYTES) {
                            imgParts.remove(id)
                            imgTotals.remove(id)
                            return true
                        }
                        assembled.write(bytes)
                    }
                    imgParts.remove(id)
                    imgTotals.remove(id)
                    val png = assembled.toByteArray()
                    if (_state.value.messages.none { it.id == id }) {
                        _state.update {
                            it.copy(
                                messages = it.messages + ChatMessage(
                                    id = id, text = "", mine = false,
                                    atMillis = System.currentTimeMillis(),
                                    tick = ChatTick.DELIVERED, imageBytes = png
                                )
                            )
                        }
                        notifyIncoming()
                    }
                    emit(ControlMessage("MSG_OK", mapOf("id" to id)))
                }
                return true
            }

            "REACT" -> {
                val id = message.field("id") ?: return true
                val on = message.field("on") == "1"
                _state.update { st ->
                    st.copy(
                        messages = st.messages.map {
                            if (it.id == id) it.copy(reacted = on) else it
                        }
                    )
                }
                return true
            }

            "GAME_KIND" -> {
                val k = message.field("k") ?: return true
                if (k in GAME_KINDS) {
                    _state.update { it.copy(gameKind = k) }
                }
                return true
            }

            "C4_DROP" -> {
                val col = message.intField("col")
                synchronized(gameLock) {
                    val g = c4Game ?: return true
                    if (col != null && g.drop(col, byHost = !_state.value.isHost)) {
                        pushC4Locked(g)
                    }
                }
                return true
            }

            "C4_RESET" -> {
                synchronized(gameLock) {
                    val g = c4Game ?: return true
                    g.reset()
                    pushC4Locked(g)
                }
                return true
            }

            "RPS_PICK" -> {
                val r = message.intField("r")
                val c = message.field("c")?.firstOrNull()
                synchronized(gameLock) {
                    val g = rpsGame ?: return true
                    // Stale pick from an already-finished round: ignore.
                    if (r != g.round || c == null) return true
                    if (g.pick(c, byHost = !_state.value.isHost)) pushRpsLocked(g)
                }
                return true
            }

            "RPS_NEXT" -> {
                synchronized(gameLock) {
                    val g = rpsGame ?: return true
                    if (g.nextRound()) pushRpsLocked(g)
                }
                return true
            }

            "RPS_RESET" -> {
                synchronized(gameLock) {
                    val g = rpsGame ?: return true
                    g.reset()
                    pushRpsLocked(g)
                }
                return true
            }

            "GAME_MOVE" -> {
                val n = message.intField("n")
                synchronized(gameLock) {
                    val g = game ?: return true
                    if (n != null && g.play(n, byHost = !_state.value.isHost)) pushGameLocked(g)
                }
                return true
            }

            "GAME_RESET" -> {
                synchronized(gameLock) {
                    val g = game ?: return true
                    g.reset()
                    pushGameLocked(g)
                }
                return true
            }

            else -> return false
        }
    }

    // ------------------------------------------------------------ internals

    /** Pocket alert: fires only when the chat screen is not in front. */
    private fun notifyIncoming() {
        if (!screenVisible) {
            try {
                onIncoming?.invoke()
            } catch (e: Exception) {
                // notifications are best-effort; chat still works
            }
        }
    }

    private fun emit(msg: ControlMessage): Boolean = try {
        sendPipe?.invoke(msg) == true
    } catch (e: Exception) {
        false
    }

    private fun markTick(id: String, tick: ChatTick) {
        _state.update { s ->
            s.copy(
                messages = s.messages.map { if (it.id == id) it.copy(tick = tick) else it }
            )
        }
    }

    private fun pushGameLocked(g: TicTacToeGame) {
        _state.update {
            it.copy(
                board = g.cells.toList(),
                turn = g.turn,
                gameOver = g.isOver,
                winner = g.winner(),
                winningLine = g.winningLine()?.toList(),
                xWins = g.xWins,
                oWins = g.oWins,
                draws = g.draws,
                myMark = g.myMark
            )
        }
    }

    private fun pushC4Locked(g: ConnectFour) {
        _state.update {
            it.copy(
                c4 = g.cells.toList(),
                c4Turn = g.turn,
                c4Over = g.isOver,
                c4Winner = g.winner(),
                c4Line = g.winningLine()?.toList(),
                c4HostWins = g.hostWins,
                c4GuestWins = g.guestWins,
                c4Draws = g.draws
            )
        }
    }

    private fun pushRpsLocked(g: RpsGame) {
        _state.update {
            it.copy(
                rpsRound = g.round,
                rpsHostWins = g.hostWins,
                rpsGuestWins = g.guestWins,
                rpsHostPick = g.hostPick,
                rpsGuestPick = g.guestPick,
                rpsMatchOver = g.matchOver,
                rpsResult = g.roundResult()
            )
        }
    }
}
