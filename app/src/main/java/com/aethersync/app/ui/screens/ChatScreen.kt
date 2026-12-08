package com.aethersync.app.ui.screens

import android.media.AudioManager
import android.media.ToneGenerator
import android.view.accessibility.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aethersync.app.chat.ChatManager
import com.aethersync.app.chat.ChatMessage
import com.aethersync.app.chat.ChatTick
import com.aethersync.app.chat.ChatUiState
import com.aethersync.app.model.SessionPhase
import com.aethersync.app.session.SessionManager
import com.aethersync.app.ui.components.Caption
import com.aethersync.app.ui.components.FuturisticButton
import com.aethersync.app.ui.components.GlassPanel
import com.aethersync.app.ui.components.ScreenHeader
import com.aethersync.app.ui.theme.AccentCyan
import com.aethersync.app.ui.theme.AccentPurple
import com.aethersync.app.ui.theme.DangerRed
import com.aethersync.app.ui.theme.GlassWhite
import com.aethersync.app.ui.theme.SuccessGreen
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * Stage 7 — "Bored Mode": disappearing text/emoji chat with swipe-up
 * send, plus a live Tic-Tac-Toe duel. Messages live only in memory:
 * leaving this screen wipes them (nothing is ever written to disk).
 * Everything rides the same encrypted session as file transfers.
 */
@Composable
fun ChatScreen(onBack: () -> Unit) {
    val sessionState by SessionManager.state.collectAsState()
    val chat by ChatManager.state.collectAsState()
    val connected = sessionState.phase == SessionPhase.CONNECTED && chat.connected

    val hostView = LocalView.current
    val tone = remember {
        runCatching { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70) }.getOrNull()
    }

    var viewMode by remember { mutableIntStateOf(0) } // 0 = chat, 1 = game
    var draft by remember { mutableStateOf("") }

    // Disappearing chat: leaving this screen clears everything.
    DisposableEffect(Unit) {
        onDispose {
            ChatManager.clearMessages()
            tone?.release()
        }
    }

    // Ticking clock for the session-age stats line.
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            now = System.currentTimeMillis()
        }
    }

    // Arrival feedback: haptic tick + pop sound, and mark as seen.
    var seenCount by remember { mutableIntStateOf(0) }
    LaunchedEffect(chat.messages.size, viewMode) {
        val msgs = chat.messages
        if (msgs.size < seenCount) seenCount = msgs.size // screen was cleared
        if (msgs.size > seenCount) {
            val newest = msgs.last()
            if (!newest.mine) {
                hostView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                tone?.startTone(ToneGenerator.TONE_PROP_ACK, 90)
            }
            seenCount = msgs.size
        }
        if (viewMode == 0) ChatManager.markSeen()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
    ) {
        ScreenHeader(title = "CHAT", onBack = onBack)
        Spacer(modifier = Modifier.height(6.dp))

        // Connection banner — never fakes signal strength, only real state.
        GlassPanel(modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (connected) "🔒" else "⚠",
                    fontSize = 18.sp,
                    modifier = Modifier.padding(end = 10.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (connected) {
                            "CONNECTED TO ${(chat.peerName ?: sessionState.peerName ?: "FRIEND").uppercase()}"
                        } else "NOT CONNECTED",
                        color = if (connected) SuccessGreen else DangerRed,
                        fontWeight = FontWeight.Black,
                        fontSize = 14.sp,
                        letterSpacing = 0.5.sp
                    )
                    Caption(
                        text = if (connected) {
                            "Private & offline · messages vanish when you leave"
                        } else "Connect with a friend to start chatting",
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (connected) {
                    val mins = (now - chat.startedAtMillis) / 60_000L
                    Text(
                        text = "${mins}m",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // View switch: chat ↔ game.
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SegButton(
                text = "💬 CHAT",
                selected = viewMode == 0,
                modifier = Modifier.weight(1f)
            ) { viewMode = 0 }
            SegButton(
                text = "⭕ TIC-TAC-TOE",
                selected = viewMode == 1,
                modifier = Modifier.weight(1f)
            ) { viewMode = 1 }
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (viewMode == 0) {
            ChatView(
                modifier = Modifier.weight(1f),
                chat = chat,
                connected = connected,
                now = now,
                draft = draft,
                onDraftChange = { text ->
                    draft = text
                    ChatManager.setTyping(text.isNotBlank())
                },
                onSend = {
                    if (ChatManager.sendText(draft)) {
                        draft = ""
                        hostView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    }
                },
                onRetry = { ChatManager.retry(it) }
            )
        } else {
            GameView(
                modifier = Modifier.weight(1f),
                chat = chat,
                connected = connected
            )
        }
    }
}

// ---------------------------------------------------------------- chat view

@Composable
private fun ChatView(
    modifier: Modifier,
    chat: ChatUiState,
    connected: Boolean,
    now: Long,
    draft: String,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    onRetry: (String) -> Unit
) {
    val listState = rememberLazyListState()
    val totalItems = chat.messages.size + if (chat.peerTyping) 1 else 0
    LaunchedEffect(totalItems) {
        if (totalItems > 0) listState.animateScrollToItem(totalItems - 1)
    }

    Column(modifier = modifier) {
    if (chat.messages.isEmpty() && !chat.peerTyping) {
        Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            Caption(
                text = if (connected) {
                    "Say hi! Type below and swipe up to send.\nEmoji work too 😄"
                } else "Not connected yet — pair with a friend first."
            )
        }
    } else {
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(chat.messages, key = { it.id }) { msg ->
                MessageBubble(msg = msg, onRetry = onRetry)
            }
            if (chat.peerTyping) {
                item(key = "typing") {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        GlassPanel(cornerRadius = 16) {
                            Text(
                                text = "${chat.peerName ?: "Peer"} is typing…",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 13.sp,
                                fontStyle = FontStyle.Italic
                            )
                        }
                    }
                }
            }
        }
    }

    // Session stats line (easy win): live count + age + score chip.
    if (chat.messages.isNotEmpty()) {
        Spacer(modifier = Modifier.height(6.dp))
        val mins = (now - chat.startedAtMillis) / 60_000L
        val score =
            if (chat.xWins + chat.oWins + chat.draws > 0) " · ⭕ ${chat.xWins}-${chat.oWins}-${chat.draws}"
            else ""
        Caption(
            text = "${chat.messages.size} message${if (chat.messages.size == 1) "" else "s"} · ${mins}m session$score",
            modifier = Modifier.fillMaxWidth()
        )
    }

    Spacer(modifier = Modifier.height(8.dp))
    ComposeCard(
        draft = draft,
        onDraftChange = onDraftChange,
        canSend = connected && draft.isNotBlank(),
        connected = connected,
        onSend = onSend
    )
    }
}

/**
 * Text input + swipe-up-to-send bar. The bar is the drag surface (so it
 * never fights the text field), and the whole card tosses upward and
 * springs back when the message fires — the input box itself never leaves.
 */
@Composable
private fun ComposeCard(
    draft: String,
    onDraftChange: (String) -> Unit,
    canSend: Boolean,
    connected: Boolean,
    onSend: () -> Unit
) {
    val density = LocalDensity.current
    val thresholdPx = with(density) { 110.dp.toPx() }

    var dragging by remember { mutableStateOf(false) }
    var rawY by remember { mutableStateOf(0f) }
    var flying by remember { mutableStateOf(false) }

    val animatedY by androidx.compose.animation.core.animateFloatAsState(
        targetValue = when {
            flying -> -with(density) { 150.dp.toPx() }
            dragging -> rawY
            else -> 0f
        },
        animationSpec = androidx.compose.animation.core.spring(
            dampingRatio = if (dragging) 1f
            else androidx.compose.animation.core.Spring.DampingRatioMediumBouncy,
            stiffness = if (dragging) androidx.compose.animation.core.Spring.StiffnessMediumLow
            else androidx.compose.animation.core.Spring.StiffnessMedium
        ),
        label = "chatSwipe"
    )

    LaunchedEffect(flying) {
        if (flying) {
            onSend()
            delay(300)
            flying = false
            rawY = 0f
        }
    }

    // Pulsing affordance on the hint bar.
    val transition = androidx.compose.runtime.rememberInfiniteTransition(label = "hint")
    val hintAlpha by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            androidx.compose.animation.core.tween(900),
            androidx.compose.animation.core.RepeatMode.Reverse
        ),
        label = "hintAlpha"
    )

    val hint = when {
        !connected -> "NOT CONNECTED — CHAT UNAVAILABLE"
        draft.isBlank() -> "TYPE SOMETHING, THEN SWIPE UP ↑"
        else -> "SWIPE UP TO SEND ↑"
    }
    val hintColor = when {
        !connected -> DangerRed
        draft.isNotBlank() -> AccentPurple
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                translationY = animatedY
                val progress = (-animatedY / thresholdPx).coerceIn(0f, 1f)
                alpha = 1f - progress * 0.2f
                rotationZ = -progress * 2f
            }
            .background(GlassWhite, RoundedCornerShape(18.dp))
            .padding(12.dp)
    ) {
        OutlinedTextField(
            value = draft,
            onValueChange = { text ->
                if (text.length <= ChatManager.MAX_TEXT) {
                    onDraftChange(text)
                }
            },
            modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp, max = 130.dp),
            placeholder = {
                Text(
                    text = "Type a message or emoji… 😄",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 15.sp
                )
            },
            textStyle = androidx.compose.ui.text.TextStyle(
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 15.sp
            ),
            maxLines = 4,
            colors = TextFieldDefaults.outlinedTextFieldColors(
                textColor = MaterialTheme.colorScheme.onSurface,
                cursorColor = AccentCyan,
                focusedBorderColor = Color.Transparent,
                unfocusedBorderColor = Color.Transparent,
                placeholderColor = MaterialTheme.colorScheme.onSurfaceVariant
            )
        )

        Spacer(modifier = Modifier.height(10.dp))

        // The swipe surface.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(canSend) {
                    detectDragGestures(
                        onDragStart = { dragging = true },
                        onDragEnd = {
                            dragging = false
                            if (rawY < -thresholdPx && canSend && !flying) {
                                flying = true
                            } else {
                                rawY = 0f
                            }
                        },
                        onDragCancel = {
                            dragging = false
                            rawY = 0f
                        },
                        onDrag = { change, amount ->
                            if (kotlin.math.abs(amount.x) <= kotlin.math.abs(amount.y)) {
                                change.consume()
                                rawY = (rawY + amount.y).coerceAtMost(0f)
                            }
                        }
                    )
                }
                .background(
                    if (draft.isNotBlank() && connected) AccentPurple.copy(alpha = 0.16f)
                    else GlassWhite,
                    RoundedCornerShape(12.dp)
                )
                .padding(vertical = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = hint,
                color = hintColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
                modifier = androidx.compose.ui.graphics.graphicsLayer {
                    alpha = if (canSend) hintAlpha else 0.9f
                }
            )
        }
    }
}

// ------------------------------------------------------------- message bubble

@Composable
private fun MessageBubble(msg: ChatMessage, onRetry: (String) -> Unit) {
    val timeFormat = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (msg.mine) Arrangement.End else Arrangement.Start
    ) {
        Column(
            horizontalAlignment = if (msg.mine) Alignment.End else Alignment.Start,
            modifier = Modifier
                .widthIn(max = 280.dp)
                .background(
                    if (msg.mine) AccentPurple else GlassWhite,
                    RoundedCornerShape(
                        topStart = 18.dp,
                        topEnd = 18.dp,
                        bottomStart = if (msg.mine) 18.dp else 4.dp,
                        bottomEnd = if (msg.mine) 4.dp else 18.dp
                    )
                )
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Text(
                text = msg.text,
                color = if (msg.mine) Color.White else MaterialTheme.colorScheme.onSurface,
                fontSize = 15.sp,
                lineHeight = 21.sp
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = timeFormat.format(Date(msg.atMillis)),
                    fontSize = 10.sp,
                    color = if (msg.mine) Color.White.copy(alpha = 0.7f)
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (msg.mine) {
                    Spacer(modifier = Modifier.width(6.dp))
                    TickLabel(tick = msg.tick, onRetry = { onRetry(msg.id) })
                }
            }
        }
    }
}

@Composable
private fun TickLabel(tick: ChatTick, onRetry: () -> Unit) {
    when (tick) {
        ChatTick.SENDING -> Text(
            text = "✓",
            fontSize = 11.sp,
            color = Color.White.copy(alpha = 0.6f)
        )

        ChatTick.DELIVERED -> Text(
            text = "✓✓",
            fontSize = 11.sp,
            color = AccentCyan
        )

        ChatTick.SEEN -> Text(
            text = "✓✓",
            fontSize = 11.sp,
            color = SuccessGreen,
            fontWeight = FontWeight.Bold
        )

        ChatTick.FAILED -> Text(
            text = "⚠ FAILED · TAP TO RETRY",
            fontSize = 10.sp,
            color = DangerRed,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .background(DangerRed.copy(alpha = 0.14f), RoundedCornerShape(8.dp))
                .clickable { onRetry() }
                .padding(horizontal = 6.dp, vertical = 3.dp)
        )
    }
}

// ----------------------------------------------------------------- game view

@Composable
private fun GameView(modifier: Modifier, chat: ChatUiState, connected: Boolean) {
    Column(modifier = modifier.fillMaxWidth()) {
        // Scoreboard (session-scoped — resets with the session).
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ScoreChip(label = "X WINS", value = chat.xWins, color = AccentPurple, modifier = Modifier.weight(1f))
            ScoreChip(label = "DRAWS", value = chat.draws, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            ScoreChip(label = "O WINS", value = chat.oWins, color = AccentCyan, modifier = Modifier.weight(1f))
        }

        Spacer(modifier = Modifier.height(14.dp))

        val status = when {
            !connected -> "CONNECT TO PLAY"
            chat.gameOver && chat.winner == null -> "DRAW! 🤝"
            chat.gameOver && chat.winner == chat.myMark -> "YOU WIN! 🎉"
            chat.gameOver -> "${(chat.peerName ?: "THEY").uppercase()} WINS"
            chat.turn == chat.myMark -> "YOUR TURN — you are ${chat.myMark}"
            else -> "THEIR TURN…"
        }
        Caption(
            text = status,
            color = when {
                !connected -> DangerRed
                chat.gameOver && chat.winner == chat.myMark -> SuccessGreen
                chat.turn == chat.myMark && connected -> AccentCyan
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
        )

        Spacer(modifier = Modifier.height(14.dp))

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            for (row in 0..2) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    for (col in 0..2) {
                        val idx = row * 3 + col
                        BoardCell(
                            mark = chat.board.getOrElse(idx) { '_' },
                            highlight = chat.winningLine?.contains(idx) == true,
                            enabled = connected && !chat.gameOver && chat.turn == chat.myMark,
                            modifier = Modifier.weight(1f),
                            onClick = { ChatManager.playMyMove(idx) }
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        FuturisticButton(
            text = if (chat.gameOver) "PLAY AGAIN" else "RESTART GAME",
            color = AccentPurple,
            enabled = connected,
            onClick = { ChatManager.resetGame() }
        )

        Spacer(modifier = Modifier.height(8.dp))
        Caption(
            text = "Host is X and moves first · every move syncs live between both phones."
        )
    }
}

@Composable
private fun ScoreChip(label: String, value: Int, color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .background(GlassWhite, RoundedCornerShape(14.dp))
            .padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(text = value.toString(), color = color, fontSize = 22.sp, fontWeight = FontWeight.Black)
        Text(
            text = label,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp
        )
    }
}

@Composable
private fun BoardCell(
    mark: Char,
    highlight: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .background(
                if (highlight) SuccessGreen.copy(alpha = 0.25f) else GlassWhite,
                RoundedCornerShape(16.dp)
            )
            .let { m ->
                if (enabled) m.clickable { onClick() } else m
            }
            .padding(8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = mark.toString(),
            fontSize = 44.sp,
            fontWeight = FontWeight.Black,
            color = when (mark) {
                'X' -> AccentPurple
                'O' -> AccentCyan
                else -> Color.Transparent
            }
        )
    }
}

// ------------------------------------------------------------- view switcher

@Composable
private fun SegButton(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .background(
                if (selected) AccentPurple.copy(alpha = 0.3f) else GlassWhite,
                RoundedCornerShape(12.dp)
            )
            .clickable { onClick() }
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = if (selected) AccentCyan else MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.5.sp
        )
    }
}
