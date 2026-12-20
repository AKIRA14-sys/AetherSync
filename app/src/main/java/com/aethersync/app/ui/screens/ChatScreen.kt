package com.aethersync.app.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.media.ToneGenerator
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.Image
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aethersync.app.chat.ChatManager
import com.aethersync.app.chat.ChatMessage
import com.aethersync.app.chat.ChatTick
import com.aethersync.app.chat.ChatUiState
import com.aethersync.app.chat.PhotoEncoder
import com.aethersync.app.chat.RpsGame
import com.aethersync.app.chat.VoicePlayer
import com.aethersync.app.chat.VoiceRecorder
import com.aethersync.app.chat.WordList
import com.aethersync.app.ui.components.formatSize
import com.aethersync.app.model.SessionPhase
import com.aethersync.app.session.SessionManager
import com.aethersync.app.ui.components.Caption
import com.aethersync.app.ui.components.FuturisticButton
import com.aethersync.app.ui.components.GlassPanel
import com.aethersync.app.ui.components.ScreenHeader
import com.aethersync.app.ui.theme.AccentCyan
import com.aethersync.app.ui.theme.AccentPink
import com.aethersync.app.ui.theme.TextSecondary
import com.aethersync.app.ui.theme.AccentPurple
import com.aethersync.app.ui.theme.DangerRed
import com.aethersync.app.ui.theme.GlassWhite
import com.aethersync.app.ui.theme.SuccessGreen
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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

    // Stage 8: pocket notifications only fire while this screen is NOT resumed.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            ChatManager.setScreenVisible(event == Lifecycle.Event.ON_RESUME)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            ChatManager.setScreenVisible(true)
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            ChatManager.setScreenVisible(false)
        }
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

    var sketchOpen by remember { mutableStateOf(false) }
    var canvasOpen by remember { mutableStateOf(false) }

    // ---- Stage 11: voice notes ------------------------------------
    val context = LocalContext.current
    val recorder = remember { VoiceRecorder() }
    var recActive by remember { mutableStateOf(false) }
    var recStartAt by remember { mutableStateOf(0L) }
    var recHint by remember { mutableStateOf<String?>(null) }
    var pendingMic by remember { mutableStateOf(false) }

    // ---- Stage 8: chat photos ------------------------------------------
    var photoSending by remember { mutableStateOf(false) }
    var photoHint by remember { mutableStateOf<String?>(null) }
    var pendingCameraFile by remember { mutableStateOf<File?>(null) }
    val photoScope = rememberCoroutineScope()

    fun sendPhotoBytes(bytes: ByteArray?) {
        photoSending = false
        if (bytes == null) {
            photoHint = "Couldn't read that photo — try a different one."
            return
        }
        if (!ChatManager.sendImage(bytes)) {
            photoHint = "Photo not sent — check the connection and try again."
            return
        }
        photoHint = null
        hostView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    fun sendPhotoUri(uri: Uri) {
        if (photoSending) return
        photoSending = true
        photoHint = "Preparing photo…"
        photoScope.launch {
            val bytes = withContext(Dispatchers.IO) { PhotoEncoder.fromUri(context, uri) }
            sendPhotoBytes(bytes)
        }
    }

    fun sendPhotoFile(file: File) {
        if (photoSending) return
        photoSending = true
        photoHint = "Preparing photo…"
        photoScope.launch {
            val bytes = withContext(Dispatchers.IO) { PhotoEncoder.fromFile(file) }
            runCatching { file.delete() }
            sendPhotoBytes(bytes)
        }
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri -> if (uri != null) sendPhotoUri(uri) }

    val cameraLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { ok ->
        val file = pendingCameraFile
        pendingCameraFile = null
        if (ok && file != null) {
            sendPhotoFile(file)
        } else if (file != null) {
            runCatching { file.delete() }
            photoHint = null
        }
    }

    fun startCameraPhoto() {
        val file = try {
            val dir = File(context.cacheDir, "photos").apply { mkdirs() }
            File.createTempFile("chat_photo_", ".jpg", dir)
        } catch (e: Exception) {
            null
        }
        if (file == null) {
            photoHint = "Camera is unavailable on this device."
            return
        }
        val uri = try {
            FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        } catch (e: Exception) {
            null
        }
        if (uri == null) {
            runCatching { file.delete() }
            photoHint = "Camera is unavailable on this device."
            return
        }
        pendingCameraFile = file
        cameraLauncher.launch(uri)
    }

    LaunchedEffect(photoHint) {
        if (photoHint != null && !photoSending) {
            delay(4500)
            photoHint = null
        }
    }

    fun startRecording() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            pendingMic = true // LaunchedEffect below opens the system dialog
            return
        }
        try {
            recorder.start()
            recActive = true
            recStartAt = System.currentTimeMillis()
            recHint = null
        } catch (e: SecurityException) {
            recHint = "Microphone permission denied — voice notes stay off."
        } catch (e: Exception) {
            recHint = "Microphone unavailable right now."
        }
    }

    fun stopRecording(send: Boolean) {
        if (!recActive) return
        recActive = false
        if (!send) {
            recorder.cancel()
            return
        }
        val bytes = recorder.stop()
        if (bytes == null) {
            recHint = "Too short — hold it for at least a second."
        } else if (ChatManager.sendAudio(bytes)) {
            recHint = null
            hostView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        } else {
            recHint = "Not connected — voice note dropped."
        }
    }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        pendingMic = false
        if (granted) startRecording()
        else recHint = "Mic permission needed for voice notes — nothing is ever recorded without you pressing record."
    }

    LaunchedEffect(pendingMic) {
        if (!pendingMic) return@LaunchedEffect
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            pendingMic = false
            startRecording()
        } else {
            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    // Release a live recording if the screen goes away mid-sentence.
    DisposableEffect(recorder) {
        onDispose {
            if (recActive) recorder.cancel()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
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
                onRetry = { ChatManager.retry(it) },
                canSketch = connected,
                onOpenSketch = { sketchOpen = true },
                onOpenCanvas = { canvasOpen = true },
                onReply = { ChatManager.setReplyTo(it) },
                onReact = { ChatManager.sendReaction(it) },
                recActive = recActive,
                recElapsedSec = if (recActive) (now - recStartAt) / 1000 else 0L,
                recHint = recHint,
                onMicTap = {
                    if (recActive) stopRecording(send = true) else startRecording()
                },
                onCancelRec = { stopRecording(send = false) },
                photoHint = photoHint,
                photoBusy = photoSending,
                onPickPhoto = { galleryLauncher.launch("image/*") },
                onTakePhoto = { startCameraPhoto() }
            )
        } else {
            GameView(
                modifier = Modifier.weight(1f),
                chat = chat,
                connected = connected,
                now = now,
                onPickGame = { ChatManager.setGameKind(it) }
            )
        }
    }

    if (sketchOpen) {
        SketchOverlay(
            connected = connected,
            onClose = { sketchOpen = false },
            onSend = { png ->
                if (ChatManager.sendImage(png)) {
                    hostView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    true
                } else false
            }
        )
    }

    if (canvasOpen) {
        CanvasOverlay(
            connected = connected,
            onClose = { canvasOpen = false }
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
    onRetry: (String) -> Unit,
    canSketch: Boolean,
    onOpenSketch: () -> Unit,
    onOpenCanvas: () -> Unit,
    onReply: (ChatMessage) -> Unit,
    onReact: (String) -> Unit,
    recActive: Boolean,
    recElapsedSec: Long,
    recHint: String?,
    onMicTap: () -> Unit,
    onCancelRec: () -> Unit,
    photoHint: String?,
    photoBusy: Boolean,
    onPickPhoto: () -> Unit,
    onTakePhoto: () -> Unit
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
                MessageBubble(
                    msg = msg,
                    peerName = chat.peerName,
                    onRetry = onRetry,
                    onReply = onReply,
                    onReact = onReact
                )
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

    // Stage 8: reply-quote chip.
    chat.replyTo?.let { q ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(GlassWhite, RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = "↩", fontSize = 15.sp, modifier = Modifier.padding(end = 8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (q.mine) "Replying to your message"
                    else "Replying to ${(chat.peerName ?: "peer")}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp
                )
                Text(
                    text = if (q.imageBytes != null) "🖼️ image" else q.text,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 13.sp,
                    maxLines = 1
                )
            }
            Text(
                text = "✕",
                color = DangerRed,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .background(DangerRed.copy(alpha = 0.12f), RoundedCornerShape(8.dp))
                    .clickable { ChatManager.setReplyTo(null) }
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
    }

    // Stage 11: hint line for mic issues / recording rules.
    recHint?.let { hint ->
        Spacer(modifier = Modifier.height(6.dp))
        Caption(text = hint, color = DangerRed)
    }

    if (recActive) {
        // Recording panel replaces the compose card while the mic is hot.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(GlassWhite, RoundedCornerShape(18.dp))
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(14.dp)
                    .background(DangerRed, RoundedCornerShape(7.dp))
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = "REC %d:%02d".format(recElapsedSec / 60, recElapsedSec % 60),
                color = DangerRed,
                fontSize = 16.sp,
                fontWeight = FontWeight.Black,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "SEND",
                color = AccentCyan,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .background(AccentCyan.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                    .clickable { onMicTap() }
                    .padding(horizontal = 12.dp, vertical = 9.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "✕",
                color = DangerRed,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .background(DangerRed.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                    .clickable { onCancelRec() }
                    .padding(horizontal = 12.dp, vertical = 9.dp)
            )
        }
    } else {
        photoHint?.let { msg ->
            Text(
                text = msg,
                color = DangerRed,
                fontSize = 12.sp,
                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)
            )
        }
        // Pencil / mic / hands + swipe-up compose card share one row.
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SmallToolButton(emoji = "✏️", enabled = canSketch, onClick = onOpenSketch)
            Spacer(modifier = Modifier.width(8.dp))
            SmallToolButton(
                emoji = "🎤",
                enabled = connected,
                onClick = onMicTap
            )
            Spacer(modifier = Modifier.width(8.dp))
            SmallToolButton(emoji = "🤝", enabled = connected, onClick = onOpenCanvas)
            Spacer(modifier = Modifier.width(8.dp))
            ComposeCard(
                modifier = Modifier.weight(1f),
                draft = draft,
                onDraftChange = onDraftChange,
                canSend = connected && draft.isNotBlank(),
                connected = connected,
                onSend = onSend,
                photoBusy = photoBusy,
                onPickPhoto = onPickPhoto,
                onTakePhoto = onTakePhoto
            )
        }
    }
    }
}

/**
 * Text input + swipe-up-to-send bar. The bar is the drag surface (so it
 * never fights the text field), and the whole card tosses upward and
 * springs back when the message fires — the input box itself never leaves.
 */
@Composable
private fun ComposeCard(
    modifier: Modifier = Modifier,
    draft: String,
    onDraftChange: (String) -> Unit,
    canSend: Boolean,
    connected: Boolean,
    onSend: () -> Unit,
    photoBusy: Boolean,
    onPickPhoto: () -> Unit,
    onTakePhoto: () -> Unit
) {
    val density = LocalDensity.current
    val thresholdPx = with(density) { 110.dp.toPx() }

    var dragging by remember { mutableStateOf(false) }
    var rawY by remember { mutableStateOf(0f) }
    var flying by remember { mutableStateOf(false) }
    var photoMenuOpen by remember { mutableStateOf(false) }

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
    val transition = rememberInfiniteTransition(label = "hint")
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
        modifier = modifier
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
            trailingIcon = {
                Box {
                    Text(
                        text = "📷",
                        fontSize = 18.sp,
                        modifier = Modifier
                            .clickable(enabled = connected && !photoBusy) {
                                photoMenuOpen = true
                            }
                            .padding(4.dp)
                    )
                    DropdownMenu(
                        expanded = photoMenuOpen,
                        onDismissRequest = { photoMenuOpen = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Photo from gallery", fontSize = 14.sp) },
                            onClick = {
                                photoMenuOpen = false
                                onPickPhoto()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Take photo", fontSize = 14.sp) },
                            onClick = {
                                photoMenuOpen = false
                                onTakePhoto()
                            }
                        )
                    }
                }
            }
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
                modifier = Modifier.graphicsLayer {
                    alpha = if (canSend) hintAlpha else 0.9f
                }
            )
        }
    }
}

// ------------------------------------------------------------- message bubble

@Composable
private fun MessageBubble(
    msg: ChatMessage,
    peerName: String?,
    onRetry: (String) -> Unit,
    onReply: (ChatMessage) -> Unit,
    onReact: (String) -> Unit
) {
    val timeFormat = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val density = LocalDensity.current
    val replyRevealPx = with(density) { 40.dp.toPx() }
    var dragX by remember { mutableStateOf(0f) }
    val animatedX by androidx.compose.animation.core.animateFloatAsState(
        targetValue = dragX,
        animationSpec = androidx.compose.animation.core.spring(
            dampingRatio = if (dragX != 0f) 1f
            else androidx.compose.animation.core.Spring.DampingRatioMediumBouncy,
            stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow
        ),
        label = "replyDrag"
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (msg.mine) Arrangement.End else Arrangement.Start
    ) {
        Box(
            modifier = Modifier
                .graphicsLayer { translationX = animatedX }
                // Stage 8: swipe RIGHT on a received message to quote-reply.
                .pointerInput(msg.id, msg.mine) {
                    if (!msg.mine) {
                        detectDragGestures(
                            onDragStart = { dragX = 0f },
                            onDrag = { change, amount ->
                                if (amount.x >= 0 && kotlin.math.abs(amount.x) >= kotlin.math.abs(amount.y)) {
                                    change.consume()
                                    dragX = (dragX + amount.x).coerceAtMost(160.dp.toPx())
                                }
                            },
                            onDragEnd = {
                                if (dragX > 80.dp.toPx()) onReply(msg)
                                dragX = 0f
                            },
                            onDragCancel = { dragX = 0f }
                        )
                    }
                }
                // Stage 8: double-tap throws a live ❤️.
                .pointerInput(msg.id) {
                    detectTapGestures(onDoubleTap = { onReact(msg.id) })
                }
        ) {
            if (!msg.mine && dragX > replyRevealPx) {
                Text(
                    text = "↩",
                    fontSize = 16.sp,
                    color = AccentCyan,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 4.dp)
                )
            }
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
                // Stage 8: reply-quote block inside the bubble.
                msg.quote?.let { q ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                if (msg.mine) Color.White.copy(alpha = 0.16f)
                                else AccentPurple.copy(alpha = 0.14f),
                                RoundedCornerShape(8.dp)
                            )
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = if (msg.quoteMine) "You" else (peerName ?: "Peer"),
                            color = if (msg.mine) AccentCyan else AccentPurple,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = q,
                            color = if (msg.mine) Color.White.copy(alpha = 0.85f)
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.sp,
                            maxLines = 2
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }

                // Stage 8: sketch image (decoded off the main thread).
                msg.imageBytes?.let { bytes ->
                    var bmp by remember(msg.id) { mutableStateOf<Bitmap?>(null) }
                    var big by remember(msg.id) { mutableStateOf(false) }
                    LaunchedEffect(msg.id, bytes) {
                        bmp = withContext(Dispatchers.IO) {
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        }
                    }
                    val image = bmp
                    if (image != null) {
                        Image(
                            bitmap = image.asImageBitmap(),
                            contentDescription = "Image",
                            modifier = Modifier
                                .widthIn(max = 240.dp)
                                .heightIn(max = if (big) 380.dp else 190.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { big = !big },
                            contentScale = ContentScale.Fit
                        )
                    } else {
                        Text(
                            text = "🖼️ image…",
                            color = if (msg.mine) Color.White else MaterialTheme.colorScheme.onSurface,
                            fontSize = 14.sp
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }

                // Stage 11: voice note — plays from memory, no file.
                msg.audioBytes?.let { bytes ->
                    VoiceBubble(bytes = bytes, mine = msg.mine)
                    Spacer(modifier = Modifier.height(6.dp))
                }

                if (msg.text.isNotEmpty()) {
                    Text(
                        text = msg.text,
                        color = if (msg.mine) Color.White else MaterialTheme.colorScheme.onSurface,
                        fontSize = 15.sp,
                        lineHeight = 21.sp
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                }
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
                if (msg.reacted) {
                    Text(
                        text = "❤️",
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 4.dp)
                    )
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
private fun GameView(
    modifier: Modifier,
    chat: ChatUiState,
    connected: Boolean,
    now: Long,
    onPickGame: (String) -> Unit
) {
    Column(modifier = modifier.fillMaxWidth()) {
        // Game picker — switches on BOTH phones (two rows of segments).
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SegButton("⭕ TTT", chat.gameKind == "ttt", Modifier.weight(1f)) { onPickGame("ttt") }
            SegButton("🔴 C4", chat.gameKind == "c4", Modifier.weight(1f)) { onPickGame("c4") }
            SegButton("✊ RPS", chat.gameKind == "rps", Modifier.weight(1f)) { onPickGame("rps") }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SegButton("⚡ DUEL", chat.gameKind == "duel", Modifier.weight(1f)) { onPickGame("duel") }
            SegButton("🔤 WORD", chat.gameKind == "hm", Modifier.weight(1f)) { onPickGame("hm") }
        }

        Spacer(modifier = Modifier.height(12.dp))

        when (chat.gameKind) {
            "c4" -> C4View(chat = chat, connected = connected)
            "rps" -> RpsView(chat = chat, connected = connected)
            "duel" -> DuelView(chat = chat, connected = connected, now = now)
            "hm" -> HmView(chat = chat, connected = connected)
            else -> TttView(chat = chat, connected = connected)
        }
    }
}

@Composable
private fun TttView(chat: ChatUiState, connected: Boolean) {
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

// ------------------------------------------------------- stage 9: connect 4

@Composable
private fun C4View(chat: ChatUiState, connected: Boolean) {
    val myIsHost = chat.myMark == 'X'
    val myWins = if (myIsHost) chat.c4HostWins else chat.c4GuestWins
    val theirWins = if (myIsHost) chat.c4GuestWins else chat.c4HostWins

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ScoreChip(label = "YOU", value = myWins, color = AccentPurple, modifier = Modifier.weight(1f))
        ScoreChip(label = "DRAWS", value = chat.c4Draws, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        ScoreChip(label = "THEM", value = theirWins, color = AccentCyan, modifier = Modifier.weight(1f))
    }

    Spacer(modifier = Modifier.height(12.dp))

    val status = when {
        !connected -> "CONNECT TO PLAY"
        chat.c4Over && chat.c4Winner == null -> "DRAW! 🤝"
        chat.c4Over && (chat.c4Winner == chat.myMark) -> "FOUR IN A ROW — YOU WIN! 🎉"
        chat.c4Over -> "${(chat.peerName ?: "THEY").uppercase()} WINS"
        chat.c4Turn == chat.myMark -> "YOUR TURN — tap a column to drop"
        else -> "THEIR TURN…"
    }
    Caption(
        text = status,
        color = when {
            !connected -> DangerRed
            chat.c4Over && chat.c4Winner == chat.myMark -> SuccessGreen
            chat.c4Turn == chat.myMark && connected -> AccentCyan
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }
    )

    Spacer(modifier = Modifier.height(12.dp))

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        for (row in 0 until 6) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                for (col in 0 until 7) {
                    val idx = row * 7 + col
                    val mark = chat.c4.getOrElse(idx) { '_' }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .aspectRatio(1f)
                            .background(
                                when {
                                    chat.c4Line?.contains(idx) == true ->
                                        SuccessGreen.copy(alpha = 0.35f)
                                    mark == 'X' -> AccentPurple
                                    mark == 'O' -> AccentCyan
                                    else -> GlassWhite
                                },
                                RoundedCornerShape(50)
                            )
                            .let { m ->
                                val canDrop = connected && !chat.c4Over &&
                                    chat.c4Turn == chat.myMark
                                if (canDrop) m.clickable { ChatManager.dropC4(col) } else m
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (mark != '_') {
                            Text(
                                text = mark.toString(),
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Black
                            )
                        }
                    }
                }
            }
        }
    }

    Spacer(modifier = Modifier.height(14.dp))

    FuturisticButton(
        text = if (chat.c4Over) "PLAY AGAIN" else "RESTART",
        color = AccentPurple,
        enabled = connected,
        onClick = { ChatManager.resetC4() }
    )

    Spacer(modifier = Modifier.height(8.dp))
    Caption(text = "Tap anywhere in a column — gravity drops your disc. Four in a row wins.")
}

// ------------------------------------------------------- stage 9: RPS

@Composable
private fun RpsView(chat: ChatUiState, connected: Boolean) {
    val myIsHost = chat.myMark == 'X'
    val myWins = if (myIsHost) chat.rpsHostWins else chat.rpsGuestWins
    val theirWins = if (myIsHost) chat.rpsGuestWins else chat.rpsHostWins
    val myPick = if (myIsHost) chat.rpsHostPick else chat.rpsGuestPick
    val theirPick = if (myIsHost) chat.rpsGuestPick else chat.rpsHostPick
    val revealed = chat.rpsResult != null

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ScoreChip(label = "YOU", value = myWins, color = AccentPurple, modifier = Modifier.weight(1f))
        ScoreChip(label = "ROUND", value = chat.rpsRound, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        ScoreChip(label = "THEM", value = theirWins, color = AccentCyan, modifier = Modifier.weight(1f))
    }

    Spacer(modifier = Modifier.height(12.dp))

    val status = when {
        !connected -> "CONNECT TO PLAY"
        chat.rpsMatchOver && myWins > theirWins -> "MATCH OVER — YOU WIN! 🏆"
        chat.rpsMatchOver -> "MATCH OVER — THEY WIN"
        revealed && chat.rpsResult == 'D' -> "ROUND ${chat.rpsRound}: DRAW!"
        revealed && (chat.rpsResult == 'H') == myIsHost -> "ROUND ${chat.rpsRound}: YOU WIN! 🎉"
        revealed -> "ROUND ${chat.rpsRound}: THEY WIN"
        myPick != null -> "LOCKED IN — WAITING FOR THEM…"
        else -> "PICK ONE — NO TAKE-BACKS!"
    }
    Caption(
        text = status,
        color = when {
            !connected -> DangerRed
            chat.rpsMatchOver -> if (myWins > theirWins) SuccessGreen else DangerRed
            revealed && (chat.rpsResult == 'H') == myIsHost -> SuccessGreen
            revealed -> DangerRed
            myPick != null -> AccentCyan
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }
    )

    Spacer(modifier = Modifier.height(12.dp))

    // Reveal area: own pick shows instantly, theirs only after both lock.
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        RpsFace(
            label = "YOU",
            emoji = if (myPick != null) RpsGame.label(myPick) else "…",
            color = AccentPurple,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = "VS",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.Black,
            fontSize = 16.sp,
            modifier = Modifier.align(Alignment.CenterVertically)
        )
        RpsFace(
            label = "THEM",
            emoji = when {
                revealed -> RpsGame.label(theirPick)
                theirPick != null -> "🔒"
                else -> "…"
            },
            color = AccentCyan,
            modifier = Modifier.weight(1f)
        )
    }

    Spacer(modifier = Modifier.height(14.dp))

    if (chat.rpsMatchOver) {
        FuturisticButton(
            text = "NEW MATCH",
            color = AccentPurple,
            enabled = connected,
            onClick = { ChatManager.rpsReset() }
        )
    } else if (revealed) {
        FuturisticButton(
            text = "NEXT ROUND",
            color = AccentCyan,
            enabled = connected,
            onClick = { ChatManager.rpsNext() }
        )
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            RpsPickButton(emoji = "🪨", enabled = connected && myPick == null, modifier = Modifier.weight(1f)) { ChatManager.rpsPick('R') }
            RpsPickButton(emoji = "📄", enabled = connected && myPick == null, modifier = Modifier.weight(1f)) { ChatManager.rpsPick('P') }
            RpsPickButton(emoji = "✂️", enabled = connected && myPick == null, modifier = Modifier.weight(1f)) { ChatManager.rpsPick('S') }
        }
    }

    Spacer(modifier = Modifier.height(8.dp))
    Caption(text = "Best of three — first to 2 round wins. Both picks lock before either is shown.")
}

@Composable
private fun RpsFace(label: String, emoji: String, color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .background(GlassWhite, RoundedCornerShape(16.dp))
            .padding(vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(text = emoji, fontSize = 44.sp)
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = label,
            color = color,
            fontSize = 12.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = 1.sp
        )
    }
}

@Composable
private fun RpsPickButton(
    emoji: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .background(
                if (enabled) AccentPurple.copy(alpha = 0.2f) else GlassWhite,
                RoundedCornerShape(16.dp)
            )
            .let { if (enabled) it.clickable { onClick() } else it }
            .padding(vertical = 18.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = emoji,
            fontSize = 40.sp,
            modifier = Modifier.graphicsLayer { alpha = if (enabled) 1f else 0.45f }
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

// ------------------------------------------------------- stage 8: sketch pad

private data class SketchStroke(val color: Color, val points: List<Offset>)

/**
 * Full-screen finger-drawing overlay. Swipe-up bar sends the rendered
 * PNG through [ChatManager.sendImage] (chunked, in-memory — the drawing
 * never touches disk, honouring the disappearing-chat rule).
 */
@Composable
private fun SketchOverlay(
    connected: Boolean,
    onClose: () -> Unit,
    onSend: (ByteArray) -> Boolean
) {
    var strokes by remember { mutableStateOf(emptyList<SketchStroke>()) }
    var current by remember { mutableStateOf<SketchStroke?>(null) }
    var inkColor by remember { mutableStateOf(Color.White) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val palette = listOf(Color.White, AccentPurple, AccentCyan)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF08080C))
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "✏️ NEW SKETCH",
                    color = MaterialTheme.colorScheme.onBackground,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.sp,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "CLEAR",
                    color = AccentCyan,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .background(AccentCyan.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
                        .clickable {
                            strokes = emptyList()
                            current = null
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "✕",
                    color = DangerRed,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .background(DangerRed.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                        .clickable { onClose() }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color(0xFF0D0D14), RoundedCornerShape(18.dp))
                    .onSizeChanged { canvasSize = it }
                    .pointerInput(inkColor) {
                        detectDragGestures(
                            onDragStart = { start ->
                                current = SketchStroke(inkColor, listOf(start))
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                val pos = change.position
                                current = current?.let { st ->
                                    st.copy(points = st.points + pos)
                                }
                            },
                            onDragEnd = {
                                current?.let { strokes = strokes + it }
                                current = null
                            },
                            onDragCancel = { current = null }
                        )
                    }
            ) {
                fun paintStroke(st: SketchStroke) {
                    val pts = st.points
                    if (pts.isEmpty()) return
                    val path = Path().apply {
                        moveTo(pts.first().x, pts.first().y)
                        if (pts.size == 1) {
                            lineTo(pts.first().x + 0.5f, pts.first().y + 0.5f)
                        } else {
                            for (i in 1 until pts.size) lineTo(pts[i].x, pts[i].y)
                        }
                    }
                    drawPath(
                        path = path,
                        color = st.color,
                        style = Stroke(
                            width = 7f,
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round
                        )
                    )
                }
                strokes.forEach { paintStroke(it) }
                current?.let { paintStroke(it) }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                palette.forEach { c ->
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .padding(3.dp)
                            .background(c, RoundedCornerShape(17.dp))
                            .let {
                                if (inkColor == c) {
                                    it.background(
                                        AccentCyan.copy(alpha = 0.35f),
                                        RoundedCornerShape(17.dp)
                                    )
                                } else it
                            }
                            .clickable { inkColor = c },
                        contentAlignment = Alignment.Center
                    ) {
                        if (inkColor == c) {
                            Text(text = "●", color = Color(0xFF08080C), fontSize = 10.sp)
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            SwipeUpBar(
                text = if (!connected) "NOT CONNECTED"
                else if (strokes.isEmpty() && current == null) "DRAW SOMETHING, THEN SWIPE UP ↑"
                else "SWIPE UP TO SEND DRAWING ↑",
                enabled = connected && (strokes.isNotEmpty() || current != null),
                onSend = {
                    val size = canvasSize
                    if (size.width <= 0 || size.height <= 0) return@SwipeUpBar
                    val bmp = Bitmap.createBitmap(
                        size.width, size.height, Bitmap.Config.ARGB_8888
                    )
                    val cv = android.graphics.Canvas(bmp)
                    cv.drawColor(android.graphics.Color.rgb(13, 13, 20))
                    val paint = android.graphics.Paint().apply {
                        style = android.graphics.Paint.Style.STROKE
                        strokeWidth = 7f
                        strokeCap = android.graphics.Paint.Cap.ROUND
                        strokeJoin = android.graphics.Paint.Join.ROUND
                        isAntiAlias = true
                    }
                    for (st in strokes + listOfNotNull(current)) {
                        paint.color = st.color.toArgb()
                        val pts = st.points
                        if (pts.isEmpty()) continue
                        val path = android.graphics.Path()
                        path.moveTo(pts[0].x, pts[0].y)
                        if (pts.size == 1) {
                            path.lineTo(pts[0].x + 0.5f, pts[0].y + 0.5f)
                        } else {
                            for (i in 1 until pts.size) path.lineTo(pts[i].x, pts[i].y)
                        }
                        cv.drawPath(path, paint)
                    }
                    var out = java.io.ByteArrayOutputStream()
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                    if (out.size() > ChatManager.MAX_IMG_BYTES) {
                        // Extremely dense scribble: fall back to JPEG.
                        out = java.io.ByteArrayOutputStream()
                        bmp.compress(Bitmap.CompressFormat.JPEG, 75, out)
                    }
                    bmp.recycle()
                    if (out.size() > ChatManager.MAX_IMG_BYTES) return@SwipeUpBar
                    if (onSend(out.toByteArray())) {
                        strokes = emptyList()
                        current = null
                        onClose()
                    }
                }
            )
        }
    }
}

/** Small swipe-up-to-send bar (sketch overlay) — same gesture as chat. */
@Composable
private fun SwipeUpBar(text: String, enabled: Boolean, onSend: () -> Unit) {
    val density = LocalDensity.current
    val thresholdPx = with(density) { 110.dp.toPx() }
    var dragging by remember { mutableStateOf(false) }
    var rawY by remember { mutableStateOf(0f) }
    var flying by remember { mutableStateOf(false) }
    val animatedY by androidx.compose.animation.core.animateFloatAsState(
        targetValue = when {
            flying -> -with(density) { 140.dp.toPx() }
            dragging -> rawY
            else -> 0f
        },
        animationSpec = androidx.compose.animation.core.spring(
            dampingRatio = if (dragging) 1f
            else androidx.compose.animation.core.Spring.DampingRatioMediumBouncy,
            stiffness = if (dragging) androidx.compose.animation.core.Spring.StiffnessMediumLow
            else androidx.compose.animation.core.Spring.StiffnessMedium
        ),
        label = "barSwipe"
    )
    LaunchedEffect(flying) {
        if (flying) {
            onSend()
            delay(300)
            flying = false
            rawY = 0f
        }
    }
    val transition = rememberInfiniteTransition(label = "barHint")
    val hintAlpha by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            androidx.compose.animation.core.tween(900),
            androidx.compose.animation.core.RepeatMode.Reverse
        ),
        label = "barHintAlpha"
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                translationY = animatedY
                alpha = 1f - (-animatedY / thresholdPx).coerceIn(0f, 1f) * 0.2f
            }
            .pointerInput(enabled) {
                detectDragGestures(
                    onDragStart = { dragging = true },
                    onDragEnd = {
                        dragging = false
                        if (rawY < -thresholdPx && enabled && !flying) {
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
                if (enabled) AccentPurple.copy(alpha = 0.18f) else GlassWhite,
                RoundedCornerShape(14.dp)
            )
            .padding(vertical = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = when {
                !enabled && text.startsWith("NOT") -> DangerRed
                enabled -> AccentCyan
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp,
            modifier = Modifier.graphicsLayer { alpha = if (enabled) hintAlpha else 0.9f }
        )
    }
}

// --------------------------------------------------- stage 10: reaction duel

@Composable
private fun DuelView(chat: ChatUiState, connected: Boolean, now: Long) {
    val myWins = if (chat.myMark == 'X') chat.duelHostWins else chat.duelGuestWins
    val theirWins = if (chat.myMark == 'X') chat.duelGuestWins else chat.duelHostWins

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ScoreChip("YOU", myWins, AccentPurple, Modifier.weight(1f))
        ScoreChip("MS", chat.duelMyMs ?: 0, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.weight(1f))
        ScoreChip("THEM", theirWins, AccentCyan, Modifier.weight(1f))
    }

    Spacer(modifier = Modifier.height(14.dp))

    when (chat.duelPhase) {
        "idle" -> {
            Caption(text = if (connected) "Whoever taps faster wins the round."
            else "CONNECT TO PLAY")
            Spacer(modifier = Modifier.height(12.dp))
            FuturisticButton(
                text = if (connected) "START DUEL" else "CONNECT FIRST",
                color = AccentPurple,
                enabled = connected,
                onClick = { ChatManager.duelBegin() }
            )
            Spacer(modifier = Modifier.height(8.dp))
            Caption(text = "The screen arms after a random delay — no counting beats.")
        }

        "wait" -> {
            val remaining = chat.duelGoAt - now
            val armed = remaining <= 0 && connected
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(170.dp)
                    .background(
                        when {
                            chat.duelMyDone -> GlassWhite
                            armed -> AccentPink.copy(alpha = 0.3f)
                            else -> GlassWhite
                        },
                        RoundedCornerShape(20.dp)
                    )
                    .let { m ->
                        if (armed && !chat.duelMyDone) m.clickable { ChatManager.duelTap() } else m
                    },
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = when {
                            chat.duelMyDone -> "SENT ✓\nwaiting for them…"
                            remaining > 0 -> "GET READY…\n" +
                                "%.1fs".format(remaining / 1000.0)
                            else -> "TAP!!!"
                        },
                        color = when {
                            chat.duelMyDone -> AccentCyan
                            armed -> AccentPink
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        fontSize = if (armed && !chat.duelMyDone) 40.sp else 24.sp,
                        fontWeight = FontWeight.Black,
                        textAlign = TextAlign.Center,
                        lineHeight = 34.sp
                    )
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Caption(
                text = if (chat.duelMyDone) "Tapped in ${chat.duelMyMs ?: 0} ms — hold tight."
                else "Wait for TAP!!! — early taps don't count."
            )
        }

        "done" -> {
            val iWon = (chat.duelResult == "host") == (chat.myMark == 'X')
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(140.dp)
                    .background(
                        when {
                            chat.duelResult == "none" -> GlassWhite
                            iWon -> SuccessGreen.copy(alpha = 0.2f)
                            else -> DangerRed.copy(alpha = 0.16f)
                        },
                        RoundedCornerShape(20.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = when (chat.duelResult) {
                            "none" -> "TOO SLOW! 🐢"
                            else -> if (iWon) "YOU WIN! ⚡" else "THEY WIN ⚡"
                        },
                        color = when {
                            chat.duelResult == "none" -> MaterialTheme.colorScheme.onSurfaceVariant
                            iWon -> SuccessGreen
                            else -> DangerRed
                        },
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Black
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "your reaction: ${chat.duelMyMs ?: "—"} ms",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp
                    )
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            FuturisticButton(
                text = "PLAY AGAIN",
                color = AccentPurple,
                enabled = connected,
                onClick = { ChatManager.duelBegin() }
            )
        }
    }
}

// --------------------------------------------------------- stage 10: hangman

private val GALLOWS = arrayOf(
    "     ┌───┐\n     │   │\n     │\n     │\n     │\n ═════╧",
    "     ┌───┐\n     │   │\n     │   O\n     │\n     │\n ═════╧",
    "     ┌───┐\n     │   │\n     │   O\n     │   │\n     │\n ═════╧",
    "     ┌───┐\n     │   │\n     │   O\n     │  ╱│\n     │\n ═════╧",
    "     ┌───┐\n     │   │\n     │   O\n     │  ╱│╲\n     │\n ═════╧",
    "     ┌───┐\n     │   │\n     │   O\n     │  ╱│╲\n     │  ╱\n ═════╧",
    "     ┌───┐\n     │   │\n     │   O\n     │  ╱│╲\n     │  ╱ ╲\n ═════╧"
)

@Composable
private fun HmView(chat: ChatUiState, connected: Boolean) {
    val alphabet = "abcdefghijklmnopqrstuvwxyz"
    val word = if (chat.hmIdx >= 0) WordList.wordAt(chat.hmIdx) else ""
    val mask = if (chat.hmIdx >= 0) WordList.mask(word, chat.hmGuesses) else ""

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ScoreChip("SOLVED", chat.hmSolved, SuccessGreen, Modifier.weight(1f))
        ScoreChip(
            "WRONG", chat.hmWrong,
            if (chat.hmWrong >= WordList.MAX_WRONG) DangerRed
            else MaterialTheme.colorScheme.onSurfaceVariant,
            Modifier.weight(1f)
        )
        ScoreChip("HANGED", chat.hmHanged, DangerRed, Modifier.weight(1f))
    }

    Spacer(modifier = Modifier.height(12.dp))

    val status = when {
        !connected -> "CONNECT TO PLAY"
        chat.hmIdx < 0 && chat.myMark == 'X' -> "TAP NEW WORD TO START"
        chat.hmIdx < 0 -> "WAITING FOR THE HOST'S WORD…"
        chat.hmOver && chat.hmWrong < WordList.MAX_WRONG -> "SOLVED! 🎉"
        chat.hmOver -> "HANGED! 💀"
        else -> "GUESS A LETTER"
    }
    Caption(
        text = status,
        color = when {
            !connected -> DangerRed
            chat.hmOver && chat.hmWrong < WordList.MAX_WRONG -> SuccessGreen
            chat.hmOver -> DangerRed
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }
    )

    Spacer(modifier = Modifier.height(10.dp))

    // Gallows picture + word mask side by side.
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = GALLOWS[chat.hmWrong.coerceIn(0, GALLOWS.size - 1)],
            color = TextSecondary,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (mask.isEmpty()) "— — —"
                else mask.replace("_", "▁").toCharArray().joinToString(" "),
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 24.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 3.sp
            )
            if (chat.hmIdx >= 0) {
                Spacer(modifier = Modifier.height(4.dp))
                Caption(
                    text = "${word.length} letters · tried: " +
                        (chat.hmGuesses.ifEmpty { "none" }),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }

    Spacer(modifier = Modifier.height(12.dp))

    if (chat.hmIdx < 0) {
        FuturisticButton(
            text = if (chat.myMark == 'X') "NEW WORD"
            else "ASK HOST FOR A WORD",
            color = AccentPurple,
            enabled = connected,
            onClick = { ChatManager.hmNewWord() }
        )
    } else {
        FuturisticButton(
            text = if (chat.hmOver) "NEXT WORD" else "NEW WORD",
            color = AccentPurple,
            enabled = connected,
            onClick = { ChatManager.hmNewWord() }
        )
        Spacer(modifier = Modifier.height(10.dp))
        // Alphabet grid: tried letters dim out.
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            alphabet.chunked(7).forEach { rowLetters ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    rowLetters.forEach { ch ->
                        val tried = ch in chat.hmGuesses
                        val canTap = connected && !chat.hmOver && !tried && chat.hmIdx >= 0
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp)
                                .background(
                                    if (tried) GlassWhite.copy(alpha = 0.4f)
                                    else if (canTap) AccentPurple.copy(alpha = 0.22f)
                                    else GlassWhite,
                                    RoundedCornerShape(10.dp)
                                )
                                .let { m ->
                                    if (canTap) m.clickable { ChatManager.hmGuess(ch) } else m
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = ch.uppercase(),
                                color = when {
                                    tried -> MaterialTheme.colorScheme.onSurfaceVariant
                                    canTap -> MaterialTheme.colorScheme.onSurface
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.graphicsLayer {
                                    alpha = if (tried) 0.4f else 1f
                                }
                            )
                        }
                    }
                    // Pad the last row so weights stay even.
                    repeat(7 - rowLetters.length) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }

    Spacer(modifier = Modifier.height(8.dp))
    Caption(
        text = if (chat.myMark == 'X') {
            "You pick the word — only its index travels; both phones share every guess."
        } else {
            "The host picks the word — every guess syncs live."
        }
    )
}

/** Stage 11: playable voice-note bubble (AMR held in memory). */
@Composable
private fun VoiceBubble(bytes: ByteArray, mine: Boolean) {
    var playing by remember { mutableStateOf(false) }
    var player by remember { mutableStateOf<VoicePlayer?>(null) }
    DisposableEffect(bytes) {
        onDispose {
            player?.release()
            player = null
        }
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .background(
                if (mine) Color.White.copy(alpha = 0.16f) else AccentPurple.copy(alpha = 0.14f),
                RoundedCornerShape(12.dp)
            )
            .clickable {
                if (playing) {
                    player?.stop()
                    playing = false
                } else {
                    try {
                        val p = player ?: VoicePlayer(bytes).also { player = it }
                        p.play { playing = false }
                        playing = true
                    } catch (e: Exception) {
                        playing = false
                    }
                }
            }
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Text(
            text = if (playing) "⏸" else "▶",
            fontSize = 18.sp,
            color = if (mine) Color.White else AccentPurple
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column {
            Text(
                text = if (playing) "Playing…" else "Voice note",
                color = if (mine) Color.White else MaterialTheme.colorScheme.onSurface,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "🎤 ${formatSize(bytes.size.toLong())}",
                color = if (mine) Color.White.copy(alpha = 0.7f)
                else MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp
            )
        }
    }
}

/**
 * Stage 11: live shared canvas — every stroke streams to the other phone
 * as it is drawn (normalized points, so any screen size matches). All
 * memory-only; cleared on session end or the CLEAR button.
 */
@Composable
private fun CanvasOverlay(connected: Boolean, onClose: () -> Unit) {
    val strokes by ChatManager.strokes.collectAsState()
    var inkColor by remember { mutableStateOf(Color.White) }
    val palette = listOf(Color.White, AccentPurple, AccentCyan)
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }

    fun colorHex(c: Color): String =
        "#%08X".format(java.util.Locale.US, c.toArgb().toLong() and 0xFFFFFFFFL)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF08080C))
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "🤝 LIVE CANVAS",
                    color = MaterialTheme.colorScheme.onBackground,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.sp,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "CLEAR",
                    color = AccentCyan,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .background(AccentCyan.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
                        .clickable { ChatManager.canvasClear() }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "✕",
                    color = DangerRed,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .background(DangerRed.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                        .clickable { onClose() }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            Caption(
                text = if (connected) {
                    "Both phones draw here live · nothing is ever saved"
                } else "Not connected — drawing stays on this screen only.",
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(10.dp))

            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color(0xFF0D0D14), RoundedCornerShape(18.dp))
                    .onSizeChanged { canvasSize = it }
                    .pointerInput(connected, inkColor) {
                        var currentId: String? = null
                        var lastSentX = -999f
                        var lastSentY = -999f
                        val minStepPx = 9f
                        detectDragGestures(
                            onDragStart = { start ->
                                lastSentX = -999f
                                lastSentY = -999f
                                currentId =
                                    if (connected) ChatManager.canvasStart(colorHex(inkColor))
                                    else null
                                currentId?.let { id ->
                                    if (size.width > 0 && size.height > 0) {
                                        lastSentX = start.x
                                        lastSentY = start.y
                                        ChatManager.canvasPoint(
                                            id,
                                            start.x / size.width,
                                            start.y / size.height
                                        )
                                    }
                                }
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                val id = currentId ?: return@detectDragGestures
                                val pos = change.position
                                val moved = kotlin.math.hypot(
                                    pos.x - lastSentX, pos.y - lastSentY
                                )
                                if (moved >= minStepPx && size.width > 0 && size.height > 0) {
                                    lastSentX = pos.x
                                    lastSentY = pos.y
                                    ChatManager.canvasPoint(
                                        id,
                                        pos.x / size.width,
                                        pos.y / size.height
                                    )
                                }
                            },
                            onDragEnd = { currentId = null },
                            onDragCancel = { currentId = null }
                        )
                    }
            ) {
                fun drawStroke(st: com.aethersync.app.chat.CanvasStroke) {
                    if (st.points.isEmpty()) return
                    val w = size.width
                    val h = size.height
                    val path = Path().apply {
                        moveTo(st.points.first().first * w, st.points.first().second * h)
                        if (st.points.size == 1) {
                            lineTo(st.points.first().first * w + 0.5f, st.points.first().second * h + 0.5f)
                        } else {
                            for (i in 1 until st.points.size) {
                                lineTo(st.points[i].first * w, st.points[i].second * h)
                            }
                        }
                    }
                    val col = try {
                        Color(st.color.removePrefix("#").toLong(16))
                    } catch (e: Exception) {
                        Color.White
                    }
                    drawPath(
                        path = path,
                        color = col,
                        style = Stroke(width = 7f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                }
                strokes.forEach { drawStroke(it) }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                palette.forEach { c ->
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .padding(3.dp)
                            .background(c, RoundedCornerShape(17.dp))
                            .let {
                                if (inkColor == c) {
                                    it.background(
                                        AccentCyan.copy(alpha = 0.35f),
                                        RoundedCornerShape(17.dp)
                                    )
                                } else it
                            }
                            .clickable { inkColor = c },
                        contentAlignment = Alignment.Center
                    ) {
                        if (inkColor == c) {
                            Text(text = "●", color = Color(0xFF08080C), fontSize = 10.sp)
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                }
            }
        }
    }
}

/** Compact round tool button used in the chat input row. */
@Composable
private fun SmallToolButton(emoji: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .background(
                if (enabled) GlassWhite else GlassWhite.copy(alpha = 0.4f),
                RoundedCornerShape(14.dp)
            )
            .let { if (enabled) it.clickable { onClick() } else it },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = emoji,
            fontSize = 19.sp,
            modifier = Modifier.graphicsLayer { alpha = if (enabled) 1f else 0.4f }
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
