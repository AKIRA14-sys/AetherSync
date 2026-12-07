package com.aethersync.app.ui.screens

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aethersync.app.session.SessionManager
import com.aethersync.app.ui.components.Caption
import com.aethersync.app.ui.components.FuturisticButton
import com.aethersync.app.ui.components.GlassPanel
import com.aethersync.app.ui.components.ScreenHeader
import com.aethersync.app.ui.theme.AccentCyan
import com.aethersync.app.ui.theme.AccentPurple

/**
 * Stage 1: connection screen shell. Stage 2 fills in Wi-Fi Direct discovery,
 * QR/manual pairing and mutual approval — the controls below become live then.
 */
@Composable
fun ReceiveScreen(
    onBack: () -> Unit,
    onSessionReady: () -> Unit
) {
    val sessionState by SessionManager.state.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
            .verticalScroll(rememberScrollState())
    ) {
        ScreenHeader(title = "CONNECT", onBack = onBack)
        Spacer(modifier = Modifier.height(12.dp))

        GlassPanel(modifier = Modifier.fillMaxWidth()) {
            Column {
                Text(
                    text = "PAIRING",
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Black,
                    fontSize = 14.sp,
                    letterSpacing = 1.5.sp
                )
                Spacer(modifier = Modifier.height(8.dp))
                Caption(
                    text = "Device discovery, QR pairing and manual pairing codes are being enabled in this build. " +
                        "Both devices must approve the connection before any file moves.",
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FuturisticButton(
                        text = "HOST A SESSION",
                        color = AccentPurple,
                        modifier = Modifier.weight(1f),
                        enabled = false,
                        onClick = {}
                    )
                    FuturisticButton(
                        text = "JOIN A SESSION",
                        color = AccentCyan,
                        modifier = Modifier.weight(1f),
                        enabled = false,
                        onClick = {}
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        GlassPanel(modifier = Modifier.fillMaxWidth()) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth()
            ) {
                RadarStage()
                Spacer(modifier = Modifier.height(12.dp))
                Caption(
                    text = "Searching for the pairing layer…",
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
        Caption(
            text = "Current status: ${sessionState.phase.name.lowercase().replace('_', ' ')}",
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(24.dp))
    }
}

/** Pulsing radar used on the connect screen. */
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
            .height(160.dp)
            .fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(140.dp)
                .graphicsLayer {
                    scaleX = pulse
                    scaleY = pulse
                    alpha = pulse
                }
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f), CircleShape)
        )
        Box(
            modifier = Modifier
                .size(64.dp)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.55f), CircleShape)
        )
    }
}
