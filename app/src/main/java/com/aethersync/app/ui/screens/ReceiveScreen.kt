package com.aethersync.app.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.aethersync.app.model.SessionPhase
import com.aethersync.app.model.SessionRole
import com.aethersync.app.protocol.Pairing
import com.aethersync.app.qr.QRManager
import com.aethersync.app.session.SessionManager
import com.aethersync.app.ui.components.Caption
import com.aethersync.app.ui.components.FuturisticButton
import com.aethersync.app.ui.components.GlassPanel
import com.aethersync.app.ui.components.ScreenHeader
import com.aethersync.app.ui.theme.AccentCyan
import com.aethersync.app.ui.theme.AccentPurple
import com.aethersync.app.ui.theme.DangerRed
import com.google.zxing.integration.android.IntentIntegrator
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Connect screen: host a session (pairing code + QR) or join one
 * (scan QR / enter code, discover nearby devices, connect).
 * Mutual approval is handled by the global dialog in App.kt.
 */
@Composable
fun ReceiveScreen(
    onBack: () -> Unit,
    onSessionReady: () -> Unit
) {
    val sessionState by SessionManager.state.collectAsState()
    val context = LocalContext.current

    LaunchedEffect(sessionState.phase) {
        if (sessionState.phase == SessionPhase.CONNECTED) onSessionReady()
    }

    // ---- runtime permission plumbing -------------------------------------
    val discoveryPermissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
    } else {
        // Android 12-: FINE must be requested together with COARSE.
        arrayOf(
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_FINE_LOCATION
        )
    }

    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val discoveryPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val allGranted = results.isNotEmpty() && results.all { it.value }
        if (allGranted) {
            pendingAction?.invoke()
        } else {
            SessionManager.setError(
                "Nearby-device permission is required to find SwipeDrop devices."
            )
        }
        pendingAction = null
    }
    fun withDiscoveryPermissions(action: () -> Unit) {
        val missing = discoveryPermissions.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) action()
        else {
            pendingAction = action
            discoveryPermissionLauncher.launch(missing.toTypedArray())
        }
    }

    // ---- QR scanning ------------------------------------------------------
    val activity = context.findActivity()
    var pendingScanAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            pendingScanAction?.invoke()
        } else {
            SessionManager.setError("Camera permission is required to scan pairing QR codes.")
        }
        pendingScanAction = null
    }
    val scanLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val parsed = IntentIntegrator.parseActivityResult(result.resultCode, result.data)
        val contents = parsed?.contents
        if (contents != null) {
            val info = QRManager.parseQR(contents)
            if (info != null) {
                // QR may carry the host network's credentials (silent join).
                withDiscoveryPermissions {
                    SessionManager.beginJoin(info.code, info.ssid, info.psk)
                }
            } else {
                SessionManager.setError("That QR code is not a SwipeDrop pairing code.")
            }
        }
    }
    fun launchScanner() {
        if (activity == null) {
            SessionManager.setError("Scanning is unavailable right now.")
            return
        }
        val start = {
            val intent = IntentIntegrator(activity).apply {
                setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
                setBeepEnabled(false)
                setOrientationLocked(true)
            }.createScanIntent()
            scanLauncher.launch(intent)
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            start()
        } else {
            pendingScanAction = start
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    var showDiagnostics by remember { mutableStateOf(false) }

    // ---- screen state -----------------------------------------------------
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
            .verticalScroll(rememberScrollState())
    ) {
        ScreenHeader(title = "CONNECT", onBack = onBack)
        Spacer(modifier = Modifier.height(12.dp))

        when (sessionState.phase) {
            SessionPhase.IDLE -> IdleChoice(
                onHost = { withDiscoveryPermissions { SessionManager.startHost() } },
                onJoin = { code ->
                    withDiscoveryPermissions { SessionManager.beginJoin(code) }
                },
                onScan = ::launchScanner,
                requiredPerms = discoveryPermissions,
                onFixWifi = {
                    runCatching { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
                },
                onFixLocation = {
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                    }
                },
                onRequestPerms = { withDiscoveryPermissions {} },
                onDiagnostics = { showDiagnostics = true }
            )

            SessionPhase.HOSTING -> HostPanel(
                code = sessionState.pairingCode,
                ssid = sessionState.groupSsid,
                psk = sessionState.groupPassphrase,
                credsFailed = sessionState.groupCredsFailed,
                expiresAt = sessionState.pairingExpiresAt,
                peers = sessionState.peers.size,
                onRegenerate = { SessionManager.regeneratePairingCode() },
                onStop = { SessionManager.stopHosting() }
            )

            SessionPhase.DISCOVERING -> JoinPanel(
                onRefresh = { SessionManager.refreshDiscovery() },
                onCancel = { SessionManager.cancelJoin() },
                onScan = { launchScanner() },
                onConnect = { peer ->
                    withDiscoveryPermissions { SessionManager.connectToPeer(peer) }
                }
            )

            SessionPhase.CONNECTING -> ConnectingPanel()

            SessionPhase.AWAITING_APPROVAL -> AwaitingApprovalPanel()

            SessionPhase.CONNECTED -> ConnectedPanel()

            SessionPhase.DISCONNECTING, SessionPhase.ERROR -> Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth()
            ) {
                Caption(text = sessionState.error ?: "Something went wrong.")
                Spacer(modifier = Modifier.height(12.dp))
                FuturisticButton(
                    text = "BACK TO START",
                    color = AccentPurple,
                    onClick = { SessionManager.cancelJoin() }
                )
            }
        }

        if (showDiagnostics) {
            DiagnosticsDialog(onClose = { showDiagnostics = false })
        }

        Spacer(modifier = Modifier.height(24.dp))
    }
}

// ---------------------------------------------------------------- idle choice

@Composable
private fun IdleChoice(
    onHost: () -> Unit,
    onJoin: (String) -> Unit,
    onScan: () -> Unit,
    requiredPerms: Array<String>,
    onFixWifi: () -> Unit,
    onFixLocation: () -> Unit,
    onRequestPerms: () -> Unit,
    onDiagnostics: () -> Unit
) {
    var codeDraft by remember { mutableStateOf("") }
    val codeValid = Pairing.isWellFormed(codeDraft)

    // Pre-flight status, refreshed every 2s so flipping a system toggle
    // updates the checklist without leaving the screen.
    val preflight by produceState(
        initialValue = PreflightStatus(
            wifi = SessionManager.isWifiOn(),
            location = SessionManager.isLocationOn(),
            perms = requiredPerms.all { SessionManager.isPermissionGranted(it) },
            camera = SessionManager.isPermissionGranted(Manifest.permission.CAMERA)
        )
    ) {
        while (true) {
            value = PreflightStatus(
                wifi = SessionManager.isWifiOn(),
                location = SessionManager.isLocationOn(),
                perms = requiredPerms.all { SessionManager.isPermissionGranted(it) },
                camera = SessionManager.isPermissionGranted(Manifest.permission.CAMERA)
            )
            delay(2000)
        }
    }

    GlassPanel(modifier = Modifier.fillMaxWidth()) {
        Column {
            PanelLabel("HOST A SESSION", AccentPurple)
            Spacer(modifier = Modifier.height(8.dp))
            Caption(
                text = "Create a pairing code and QR. The other device scans or types it. " +
                    "Codes are one-time and expire in 2 minutes.",
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(14.dp))
            FuturisticButton(text = "START HOSTING", color = AccentPurple, onClick = onHost)
        }
    }

    Spacer(modifier = Modifier.height(16.dp))

    GlassPanel(modifier = Modifier.fillMaxWidth()) {
        Column {
            PanelLabel("JOIN A SESSION", AccentCyan)
            Spacer(modifier = Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = codeDraft,
                    onValueChange = { input ->
                        codeDraft = input.filter { it in '0'..'9' }.take(Pairing.CODE_LENGTH)
                    },
                    label = { Text("6-digit code") },
                    singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword
                    ),
                    modifier = Modifier.weight(1f),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = AccentCyan,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline
                    )
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "SCAN",
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    modifier = Modifier
                        .background(AccentCyan.copy(alpha = 0.18f), RoundedCornerShape(14.dp))
                        .clickable(onClick = onScan)
                        .padding(horizontal = 16.dp, vertical = 18.dp)
                )
            }
            Spacer(modifier = Modifier.height(14.dp))
            FuturisticButton(
                text = "FIND DEVICES",
                color = AccentCyan,
                enabled = codeValid,
                onClick = { onJoin(codeDraft) }
            )
            if (!codeValid) {
                Spacer(modifier = Modifier.height(8.dp))
                Caption(
                    text = "Enter the host's code or scan its QR code first. " +
                        "Scanning is recommended — it connects automatically.",
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                Spacer(modifier = Modifier.height(8.dp))
                Caption(
                    text = "Tip: SCAN connects automatically; typing the code needs " +
                        "the other phone to accept an invitation.",
                    modifier = Modifier.fillMaxWidth(),
                    color = AccentCyan
                )
            }
        }
    }

    Spacer(modifier = Modifier.height(16.dp))
    PreflightChecklist(
        wifiOn = preflight.wifi,
        locationOn = preflight.location,
        permsGranted = preflight.perms,
        cameraOk = preflight.camera,
        onFixWifi = onFixWifi,
        onFixLocation = onFixLocation,
        onRequestPerms = onRequestPerms,
        onScan = onScan
    )

    Spacer(modifier = Modifier.height(10.dp))
    Text(
        text = "DIAGNOSTICS",
        fontSize = 12.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        letterSpacing = 3.sp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onDiagnostics() }
            .padding(vertical = 10.dp)
    )
}

/** Snapshot of the four things that must be true before connecting works. */
private data class PreflightStatus(
    val wifi: Boolean,
    val location: Boolean,
    val perms: Boolean,
    val camera: Boolean
)

@Composable
private fun PreflightChecklist(
    wifiOn: Boolean,
    locationOn: Boolean,
    permsGranted: Boolean,
    cameraOk: Boolean,
    onFixWifi: () -> Unit,
    onFixLocation: () -> Unit,
    onRequestPerms: () -> Unit,
    onScan: () -> Unit
) {
    GlassPanel(modifier = Modifier.fillMaxWidth()) {
        Column {
            PanelLabel("BEFORE YOU START", AccentCyan)
            Spacer(modifier = Modifier.height(8.dp))
            ChecklistRow("Wi-Fi", wifiOn, "TURN ON", onFixWifi)
            ChecklistRow("Location services", locationOn, "TURN ON", onFixLocation)
            ChecklistRow("Nearby-devices permission", permsGranted, "GRANT", onRequestPerms)
            ChecklistRow("Camera (to scan QR)", cameraOk, "SCAN QR", onScan)
        }
    }
}

@Composable
private fun ChecklistRow(label: String, ok: Boolean, action: String, onAction: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
    ) {
        Text(
            text = if (ok) "\u2713" else "\u2717",
            color = if (ok) androidx.compose.ui.graphics.Color(0xFF34D399) else DangerRed,
            fontWeight = FontWeight.Black,
            fontSize = 16.sp
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = label,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f)
        )
        if (ok) {
            Text(
                text = "OK",
                color = androidx.compose.ui.graphics.Color(0xFF34D399),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
        } else {
            Text(
                text = action,
                color = DangerRed,
                fontSize = 12.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.sp,
                modifier = Modifier
                    .background(DangerRed.copy(alpha = 0.14f), RoundedCornerShape(8.dp))
                    .clickable { onAction() }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            )
        }
    }
}

// ---------------------------------------------------------------- host panel

@Composable
private fun HostPanel(
    code: String?,
    ssid: String?,
    psk: String?,
    credsFailed: Boolean,
    expiresAt: Long,
    peers: Int,
    onRegenerate: () -> Unit,
    onStop: () -> Unit
) {
    // Live countdown for the code TTL.
    val secondsLeft by produceState(initialValue = 0L, expiresAt) {
        while (true) {
            value = ((expiresAt - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
            delay(1000)
        }
    }
    // The QR is only shown once it can do its job: full (code + network
    // credentials → silent auto-join) when the host network is ready, or
    // code-only when the OEM refused to share credentials (guest then uses
    // the classic invitation flow). No blind timer — an early scan must
    // never capture a half-ready QR.
    val credsReady = !ssid.isNullOrEmpty() && !psk.isNullOrEmpty()
    val qrReady = credsReady || credsFailed
    val qrBitmap = remember(code, ssid, psk, qrReady) {
        if (!qrReady) null
        else code?.let { runCatching { QRManager.generatePairingQR(it, ssid, psk) }.getOrNull() }
    }

    GlassPanel(modifier = Modifier.fillMaxWidth()) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
            PanelLabel("HOSTING — WAITING FOR A DEVICE", AccentPurple)

            Spacer(modifier = Modifier.height(16.dp))
            if (code != null) {
                Text(
                    text = code,
                    fontSize = 44.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 10.sp,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Spacer(modifier = Modifier.height(6.dp))
                Caption(
                    text = if (secondsLeft > 0) {
                        "expires in ${secondsLeft / 60}:${String.format(Locale.US, "%02d", secondsLeft % 60)}"
                    } else {
                        "code expired — generate a new one"
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
            if (qrBitmap != null) {
                Image(
                    bitmap = qrBitmap.asImageBitmap(),
                    contentDescription = "Pairing QR code",
                    modifier = Modifier
                        .size(200.dp)
                        .background(androidx.compose.ui.graphics.Color.White, RoundedCornerShape(12.dp))
                        .padding(8.dp)
                )
            } else {
                Caption(
                    text = "Preparing the host network…",
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            when {
                credsReady -> Caption(
                    text = "✓ Network ready — scanning this QR joins automatically",
                    modifier = Modifier.fillMaxWidth(),
                    color = AccentCyan
                )

                credsFailed -> Caption(
                    text = "⚠ AUTO-JOIN UNAVAILABLE — Other phone: enter the 6-digit " +
                        "code above. THIS phone: accept the Wi-Fi Direct invitation " +
                        "(popup or notification) when it appears.",
                    modifier = Modifier.fillMaxWidth(),
                    color = DangerRed
                )

                else -> Caption(
                    text = "Almost ready — do not scan yet.",
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            Caption(
                text = "If a \'Wi-Fi Direct invitation\' popup or notification appears " +
                    "on THIS phone, accept it — that's the other phone joining.",
                modifier = Modifier.fillMaxWidth(),
                color = AccentPurple
            )

            Spacer(modifier = Modifier.height(10.dp))
            Caption(
                text = "The other device scans this code (or types the number). " +
                    "Both devices must accept the connection.",
                modifier = Modifier.fillMaxWidth()
            )
            if (peers > 0) {
                Spacer(modifier = Modifier.height(6.dp))
                Caption(
                    text = "$peers device(s) nearby",
                    modifier = Modifier.fillMaxWidth(),
                    color = AccentCyan
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
            FuturisticButton(
                text = "NEW CODE",
                color = MaterialTheme.colorScheme.surface,
                onClick = onRegenerate
            )
            Spacer(modifier = Modifier.height(10.dp))
            FuturisticButton(text = "STOP HOSTING", color = DangerRed, onClick = onStop)
        }
    }
}

// ---------------------------------------------------------------- join panel

@Composable
private fun JoinPanel(
    onRefresh: () -> Unit,
    onCancel: () -> Unit,
    onScan: () -> Unit,
    onConnect: (com.aethersync.app.model.PeerInfo) -> Unit
) {
    val sessionState by SessionManager.state.collectAsState()

    GlassPanel(modifier = Modifier.fillMaxWidth()) {
        Column {
            // The reliable path first: scanning carries the network
            // credentials and joins without any system invitation.
            FuturisticButton(
                text = "SCAN QR — JOINS AUTOMATICALLY",
                color = AccentCyan,
                onClick = onScan
            )
            Spacer(modifier = Modifier.height(6.dp))
            Caption(
                text = "Scanning is the reliable way to connect: the QR carries " +
                    "the host's temporary network, so no invitation popup is needed.",
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(14.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                PanelLabel("OR CONNECT BY CODE (INVITATION)", AccentCyan, modifier = Modifier.weight(1f))
                Text(
                    text = "REFRESH",
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    modifier = Modifier
                        .background(AccentCyan.copy(alpha = 0.15f), RoundedCornerShape(10.dp))
                        .clickable(onClick = onRefresh)
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
            Spacer(modifier = Modifier.height(10.dp))

            Caption(
                text = "Connecting by code asks the other phone to accept a system " +
                    "Wi-Fi Direct invitation. If nothing pops up over there, " +
                    "go back and scan the QR instead.",
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(10.dp))

            if (sessionState.peers.isEmpty()) {
                RadarStage()
                Spacer(modifier = Modifier.height(8.dp))
                Caption(text = "Searching…", modifier = Modifier.fillMaxWidth())
            } else {
                Spacer(modifier = Modifier.height(4.dp))
                Caption(
                    text = "Searching for more… tap a device to connect.",
                    modifier = Modifier.fillMaxWidth()
                )
            }

            sessionState.peers.forEach { peer ->
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            MaterialTheme.colorScheme.surface,
                            RoundedCornerShape(14.dp)
                        )
                        .clickable { onConnect(peer) }
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = peer.name,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp,
                            maxLines = 1
                        )
                        Text(
                            text = peer.status,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.sp
                        )
                    }
                    Text(
                        text = "CONNECT",
                        color = AccentCyan,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            FuturisticButton(text = "CANCEL", color = DangerRed, onClick = onCancel)
        }
    }
}

// ------------------------------------------------------------- other states

@Composable
private fun ConnectingPanel() {
    val sessionState by SessionManager.state.collectAsState()
    GlassPanel(modifier = Modifier.fillMaxWidth()) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
            RadarStage()
            Spacer(modifier = Modifier.height(12.dp))
            PanelLabel("CONNECTING…", AccentCyan)
            Spacer(modifier = Modifier.height(6.dp))
            Caption(
                text = sessionState.joinStep
                    ?: when (sessionState.role) {
                        SessionRole.HOST -> "Handshake with the joining phone (about 1 second)…"
                        else -> "Joining the host's temporary network automatically…"
                    },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun AwaitingApprovalPanel() {
    val sessionState by SessionManager.state.collectAsState()
    GlassPanel(modifier = Modifier.fillMaxWidth()) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
            RadarStage()
            Spacer(modifier = Modifier.height(12.dp))
            PanelLabel("WAITING FOR APPROVAL", AccentPurple)
            Spacer(modifier = Modifier.height(6.dp))
            Caption(
                text = "Approve the connection on both devices to start the session.",
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun ConnectedPanel() {
    val sessionState by SessionManager.state.collectAsState()
    GlassPanel(modifier = Modifier.fillMaxWidth()) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
            PanelLabel("SESSION ACTIVE", androidx.compose.ui.graphics.Color(0xFF34D399))
            Spacer(modifier = Modifier.height(8.dp))
            Caption(
                text = "Connected to ${sessionState.peerName ?: "peer"} — you can send and receive files.",
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

// ------------------------------------------------------------- diagnostics

@Composable
private fun DiagnosticsDialog(onClose: () -> Unit) {
    var dump by remember { mutableStateOf(SessionManager.diagnostics()) }
    AlertDialog(
        onDismissRequest = onClose,
        title = {
            Text(
                text = "CONNECTION DIAGNOSTICS",
                fontWeight = FontWeight.Black,
                fontSize = 15.sp
            )
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = dump,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = { dump = SessionManager.diagnostics() }) {
                    Text("REFRESH", color = AccentCyan, fontWeight = FontWeight.Bold)
                }
                TextButton(onClick = onClose) {
                    Text("CLOSE", color = AccentPurple, fontWeight = FontWeight.Bold)
                }
            }
        },
        containerColor = MaterialTheme.colorScheme.surface
    )
}

// ----------------------------------------------------------------- shared bits

@Composable
private fun PanelLabel(text: String, color: androidx.compose.ui.graphics.Color, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        color = color,
        fontWeight = FontWeight.Black,
        fontSize = 14.sp,
        letterSpacing = 1.2.sp
    )
}

/** Pulsing radar used while searching. */
@Composable
private fun RadarStage() {
    val transition = rememberInfiniteTransition(label = "radar")
    val pulse by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1400), RepeatMode.Reverse),
        label = "pulse"
    )
    Box(
        modifier = Modifier
            .height(150.dp)
            .fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(130.dp)
                .graphicsLayer {
                    scaleX = pulse
                    scaleY = pulse
                    alpha = pulse
                }
                .background(AccentCyan.copy(alpha = 0.16f), CircleShape)
        )
        Box(
            modifier = Modifier
                .size(60.dp)
                .background(AccentCyan.copy(alpha = 0.5f), CircleShape)
        )
    }
}

private fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
