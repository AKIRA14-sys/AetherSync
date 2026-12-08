package com.aethersync.app.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aethersync.app.model.SelectedFile
import com.aethersync.app.ui.theme.AccentCyan
import com.aethersync.app.ui.theme.AccentPurple
import com.aethersync.app.ui.theme.DangerRed
import com.aethersync.app.ui.theme.GlassWhite
import kotlinx.coroutines.delay

/**
 * The signature SwipeDrop interaction: a file card the user throws upward.
 * Crossing the threshold starts the REAL transfer immediately ([onSend]),
 * the card flies away, then leaves the list ([onRemove]).
 * When [canSend] is false the card springs back and nothing is sent.
 */
@Composable
fun SwipeToSendCard(
    file: SelectedFile,
    canSend: Boolean,
    blockedHint: String,
    onSend: () -> Unit,
    onRemove: () -> Unit
) {
    val density = LocalDensity.current
    val thresholdPx = with(density) { 130.dp.toPx() }

    var dragging by remember { mutableStateOf(false) }
    var rawY by remember { mutableStateOf(0f) }
    var flying by remember { mutableStateOf(false) }

    val animatedY by animateFloatAsState(
        targetValue = when {
            flying -> -with(density) { 1600.dp.toPx() }
            dragging -> rawY
            else -> 0f
        },
        animationSpec = spring(
            dampingRatio = if (dragging) 1f else Spring.DampingRatioMediumBouncy,
            stiffness = if (dragging) Spring.StiffnessMediumLow else Spring.StiffnessMedium
        ),
        label = "swipeY"
    )
    val progress = (-animatedY / thresholdPx).coerceIn(0f, 1f)

    // Fire the transfer the moment the threshold is crossed, then clean up.
    LaunchedEffect(flying) {
        if (flying) {
            onSend()
            delay(420)
            onRemove()
        }
    }

    // Gentle pulsing affordance while idle.
    val transition = rememberInfiniteTransition(label = "hint")
    val hintAlpha by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "hintAlpha"
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                translationY = animatedY
                val shrink = progress * 0.06f
                scaleX = 1f - shrink
                scaleY = 1f - shrink
                alpha = 1f - progress * 0.25f
                // Slight depth: the card tilts back as it lifts off.
                rotationZ = -progress * 3f
            }
            .pointerInput(file.uri, canSend) {
                detectDragGestures(
                    onDragStart = { dragging = true },
                    onDragEnd = {
                        dragging = false
                        if (rawY < -thresholdPx && canSend && !flying) {
                            flying = true // real transfer starts in LaunchedEffect
                        } else {
                            rawY = 0f
                        }
                    },
                    onDragCancel = {
                        dragging = false
                        rawY = 0f
                    },
                    onDrag = { change, amount ->
                        // Vertical intent drives the send gesture; horizontal
                        // intent is left unconsumed so the Send-page carousel
                        // pager underneath can scroll between files.
                        if (kotlin.math.abs(amount.x) <= kotlin.math.abs(amount.y)) {
                            change.consume()
                            rawY = (rawY + amount.y).coerceAtMost(0f)
                        }
                    }
                )
            }
            .background(GlassWhite, RoundedCornerShape(18.dp))
            .padding(16.dp)
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .background(
                            if (canSend) AccentPurple.copy(alpha = 0.25f) else GlassWhite,
                            RoundedCornerShape(12.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = iconFor(file.mime),
                        fontSize = 20.sp
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = file.name,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                        maxLines = 1
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "${formatSize(file.size)}  ·  ${file.mime}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        maxLines = 1
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "✕",
                    color = DangerRed,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .background(DangerRed.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
                        .clickable { onRemove() }
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            val hintColor = when {
                !canSend -> MaterialTheme.colorScheme.onSurfaceVariant
                progress > 0.6f -> AccentCyan
                else -> AccentPurple
            }
            Text(
                text = if (!canSend) blockedHint
                else if (progress > 0.6f) "RELEASE TO SEND"
                else "SWIPE UP TO SEND ↑",
                color = hintColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .graphicsLayer { alpha = if (canSend) hintAlpha else 0.8f }
            )
        }
    }
}

private fun iconFor(mime: String): String = when {
    mime.startsWith("image/") -> "🖼"
    mime.startsWith("video/") -> "🎬"
    mime.startsWith("audio/") -> "🎵"
    mime == "application/pdf" -> "📄"
    mime.contains("zip") || mime.contains("compressed") -> "🗜"
    else -> "📎"
}
