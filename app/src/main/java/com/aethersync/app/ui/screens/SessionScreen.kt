package com.aethersync.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aethersync.app.model.SessionPhase
import com.aethersync.app.model.TransferSession
import com.aethersync.app.session.SessionManager
import com.aethersync.app.ui.components.Caption
import com.aethersync.app.ui.components.FuturisticButton
import com.aethersync.app.ui.components.GlassPanel
import com.aethersync.app.ui.components.ScreenHeader
import com.aethersync.app.ui.components.formatSize
import com.aethersync.app.ui.theme.AccentPurple
import com.aethersync.app.ui.theme.DangerRed
import com.aethersync.app.ui.theme.SuccessGreen

/**
 * Live session + transfer screen. Every progress value rendered here comes
 * from [SessionManager.state] — nothing on this screen is decorative.
 */
@Composable
fun SessionScreen(
    onBack: () -> Unit,
    onPickFiles: () -> Unit,
    onChat: () -> Unit
) {
    val sessionState by SessionManager.state.collectAsState()
    val connected = sessionState.phase == SessionPhase.CONNECTED

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
    ) {
        ScreenHeader(title = "SESSION", onBack = onBack)
        Spacer(modifier = Modifier.height(8.dp))

        GlassPanel(modifier = Modifier.fillMaxWidth()) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = if (connected) "CONNECTED" else sessionState.phase.name.replace('_', ' '),
                        color = if (connected) SuccessGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.Black,
                        fontSize = 15.sp,
                        letterSpacing = 1.sp,
                        modifier = Modifier.weight(1f)
                    )
                    sessionState.peerName?.let { peer ->
                        Text(
                            text = peer,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                            modifier = Modifier.padding(end = 10.dp)
                        )
                    }
                    if (connected) {
                        Text(
                            text = "END",
                            color = DangerRed,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            modifier = Modifier
                                .background(
                                    DangerRed.copy(alpha = 0.14f),
                                    RoundedCornerShape(10.dp)
                                )
                                .clickable { SessionManager.endSession() }
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }
                if (sessionState.peerName != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Caption(
                        text = "Session with ${sessionState.peerName} — both devices approved.",
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        if (sessionState.transfers.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Caption(text = "No transfers yet.")
                Spacer(modifier = Modifier.height(14.dp))
                FuturisticButton(
                    text = if (connected) "PICK FILES" else "CONNECT A DEVICE FIRST",
                    color = AccentPurple,
                    enabled = connected,
                    onClick = onPickFiles
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(sessionState.transfers, key = { it.fileId }) { transfer ->
                    TransferRow(transfer)
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        FuturisticButton(
            text = if (connected) "OPEN CHAT" else "CONNECT TO CHAT",
            color = com.aethersync.app.ui.theme.AccentPink,
            enabled = connected,
            onClick = onChat
        )
        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun TransferRow(transfer: TransferSession) {
    GlassPanel(modifier = Modifier.fillMaxWidth(), cornerRadius = 16) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = if (transfer.direction == com.aethersync.app.model.TransferDirection.SEND) "↑" else "↓",
                    color = if (transfer.direction == com.aethersync.app.model.TransferDirection.SEND) {
                        AccentPurple
                    } else {
                        MaterialTheme.colorScheme.secondary
                    },
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Black,
                    modifier = Modifier.padding(end = 10.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = transfer.fileName,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                        maxLines = 1
                    )
                    Text(
                        text = statusLine(transfer),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        maxLines = 1
                    )
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = transfer.progress.coerceIn(0f, 1f),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp),
                color = when (transfer.status) {
                    com.aethersync.app.model.SessionStatus.COMPLETED -> SuccessGreen
                    com.aethersync.app.model.SessionStatus.FAILED -> DangerRed
                    com.aethersync.app.model.SessionStatus.CANCELLED -> MaterialTheme.colorScheme.onSurfaceVariant
                    else -> AccentPurple
                },
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )
            if (transfer.status == com.aethersync.app.model.SessionStatus.TRANSFERRING) {
                Spacer(modifier = Modifier.height(6.dp))
                Caption(
                    text = "${transfer.percent}%  ·  ${"%.1f".format(transfer.speed)} MB/s  ·  " +
                        if (transfer.remainingTime > 0) "${transfer.remainingTime}s left" else "calculating…",
                    modifier = Modifier.fillMaxWidth()
                )
            }
            when (transfer.status) {
                com.aethersync.app.model.SessionStatus.TRANSFERRING,
                com.aethersync.app.model.SessionStatus.PENDING,
                com.aethersync.app.model.SessionStatus.CONNECTING -> {
                    Spacer(modifier = Modifier.height(8.dp))
                    TransferAction(
                        label = "CANCEL",
                        color = DangerRed,
                        onClick = { SessionManager.cancelTransfer(transfer.fileId) }
                    )
                }

                com.aethersync.app.model.SessionStatus.FAILED,
                com.aethersync.app.model.SessionStatus.CANCELLED -> {
                    Spacer(modifier = Modifier.height(8.dp))
                    TransferAction(
                        label = "RETRY",
                        color = AccentPurple,
                        onClick = { SessionManager.retryTransfer(transfer.fileId) }
                    )
                }

                else -> Unit
            }
        }
    }
}

@Composable
private fun TransferAction(label: String, color: androidx.compose.ui.graphics.Color, onClick: () -> Unit) {
    Text(
        text = label,
        color = color,
        fontWeight = FontWeight.Bold,
        fontSize = 13.sp,
        modifier = Modifier
            .background(color.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp)
    )
}

private fun statusLine(transfer: TransferSession): String {
    val size = formatSize(transfer.fileSize)
    return when (transfer.status) {
        com.aethersync.app.model.SessionStatus.PENDING -> "Queued · $size"
        com.aethersync.app.model.SessionStatus.CONNECTING -> "Connecting…"
        com.aethersync.app.model.SessionStatus.TRANSFERRING -> "Transferring · $size"
        com.aethersync.app.model.SessionStatus.COMPLETED -> "Completed · $size"
        com.aethersync.app.model.SessionStatus.FAILED -> "Failed"
        com.aethersync.app.model.SessionStatus.CANCELLED -> "Cancelled"
    }
}
