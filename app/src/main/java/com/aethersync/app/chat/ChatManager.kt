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
    val tick: ChatTick = ChatTick.SENDING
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
    val board: List<Char> = List(9) { TicTacToeGame.EMPTY },
    val turn: Char? = null,
    val gameOver: Boolean = false,
    val winner: Char? = null,
    val winningLine: List<Int>? = null,
    val xWins: Int = 0,
    val oWins: Int = 0,
    val draws: Int = 0,
    val myMark: Char = 'X'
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

    private val _state = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = _state.asStateFlow()

    // sendPipe/detach are touched from the reader thread while the UI
    // sends — volatile/concurrent structures keep that honest.
    @Volatile private var sendPipe: ((ControlMessage) -> Boolean)? = null
    private var game: TicTacToeGame? = null
    private val gameLock = Any()
    private val seenSent: MutableSet<String> =
        java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile private var lastTypingSent = false

    // ------------------------------------------------------------- lifecycle

    /** Called by SessionManager once both humans approved the session. */
    fun attach(sendControl: (ControlMessage) -> Boolean, isHost: Boolean, peerName: String?) {
        sendPipe = sendControl
        synchronized(gameLock) {
            game = TicTacToeGame(hostIsX = isHost)
        }
        seenSent.clear()
        lastTypingSent = false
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
        synchronized(gameLock) { game = null }
        seenSent.clear()
        lastTypingSent = false
        _state.value = ChatUiState()
    }

    /** Leaving the chat screen — the spec: close the chat, it's gone. */
    fun clearMessages() {
        _state.update { it.copy(messages = emptyList(), peerTyping = false) }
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
        _state.update {
            it.copy(messages = it.messages + ChatMessage(id, text, mine = true, atMillis = ts))
        }
        val ok = emit(
            ControlMessage("MSG", mapOf("id" to id, "text" to text, "ts" to ts.toString()))
        )
        if (!ok) markTick(id, ChatTick.FAILED)
        else setTyping(false)
        return ok
    }

    /** Tap-to-retry on a failed bubble. */
    fun retry(id: String) {
        val msg = _state.value.messages.find { it.id == id && it.mine } ?: return
        markTick(id, ChatTick.SENDING)
        val ok = emit(
            ControlMessage(
                "MSG",
                mapOf("id" to msg.id, "text" to msg.text, "ts" to msg.atMillis.toString())
            )
        )
        if (!ok) markTick(id, ChatTick.FAILED)
    }

    /** Local typing flag; only emits on transitions. */
    fun setTyping(v: Boolean) {
        if (!_state.value.connected || v == lastTypingSent) return
        lastTypingSent = v
        emit(ControlMessage("TYPING", mapOf("v" to if (v) "1" else "0")))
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

    // ------------------------------------------------------------ inbound

    /** Returns true when the message was a chat/game type (consumed). */
    fun onControl(message: ControlMessage): Boolean {
        when (message.type) {
            "MSG" -> {
                val id = message.field("id") ?: return true
                val text = message.field("text") ?: return true
                val ts = message.longField("ts") ?: System.currentTimeMillis()
                if (_state.value.messages.none { it.id == id }) {
                    _state.update {
                        it.copy(
                            messages = it.messages + ChatMessage(
                                id = id, text = text.take(MAX_TEXT),
                                mine = false, atMillis = ts, tick = ChatTick.DELIVERED
                            ),
                            peerTyping = false
                        )
                    }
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
}
