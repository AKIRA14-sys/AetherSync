package com.aethersync.app.ui.components

import android.graphics.BitmapFactory
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aethersync.app.model.TransferSession
import com.aethersync.app.ui.theme.AccentCyan
import com.aethersync.app.ui.theme.AccentPurple
import com.aethersync.app.ui.theme.SuccessGreen
import kotlinx.coroutines.delay
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * Cinematic 3D landing shown when a file finishes arriving: the card flies
 * in from "above the screen" with depth (rotationX), scale, tilt and a
 * spring settle, then stamps a completion check. Photos get a real
 * thumbnail, videos/documents get type-specific treatments.
 *
 * Respects the system animator scale (reduced motion): when animations are
 * disabled the card simply appears and fades out.
 */
@Composable
fun LandingOverlay(session: TransferSession, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val reducedMotion = remember {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) == 0f
        }.getOrDefault(false)
    }

    // Auto-dismiss; tapping skips ahead.
    LaunchedEffect(Unit) {
        delay(if (reducedMotion) 1_400 else 2_400)
        onDismiss()
    }

    val entrance = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (reducedMotion) {
            entrance.snapTo(1f)
        } else {
            entrance.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 0.72f,
                    stiffness = Spring.StiffnessLow
                )
            )
        }
    }
    val check = remember { Animatable(0f) }
    val landed = entrance.value >= 0.98f
    LaunchedEffect(landed) {
        if (landed) {
            if (reducedMotion) check.snapTo(1f)
            else check.animateTo(1f, tween(260))
        }
    }

    val t = entrance.value.coerceIn(0f, 1f)
    val thumbnail = remember(session.fileId, session.destinationPath) {
        session.destinationPath
            ?.takeIf { session.fileType.startsWith("image/") }
            ?.let { decodeThumbnail(it) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f * t))
            .clickable(enabled = t > 0.2f, onClick = onDismiss),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(32.dp)
        ) {
            // ---- the landing card (3D flight) ----
            Box(contentAlignment = Alignment.Center) {
                // Glow ring that blooms as the card lands.
                Box(
                    modifier = Modifier
                        .size(240.dp)
                        .graphicsLayer {
                            alpha = 0.35f * t
                            scaleX = 0.6f + 0.4f * t
                            scaleY = 0.6f + 0.4f * t
                        }
                        .background(
                            AccentPurple.copy(alpha = 0.25f),
                            RoundedCornerShape(120.dp)
                        )
                )

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .graphicsLayer {
                            // Depth flight: starts far above, tilted back.
                            translationY = (-620f) * (1f - t)
                            rotationX = 70f * (1f - t)
                            rotationZ = -10f * (1f - t)
                            val s = 0.35f + 0.65f * t
                            scaleX = s
                            scaleY = s
                            alpha = min(1f, t * 2.2f)
                            // Fake depth shadow while airborne.
                            shadowElevation = 24f * (1f - t) + 4f
                            cameraDistance = 12f * density
                            shape = RoundedCornerShape(22.dp)
                        }
                        .background(
                            MaterialTheme.colorScheme.surface,
                            RoundedCornerShape(22.dp)
                        )
                        .padding(horizontal = 28.dp, vertical = 24.dp)
                ) {
                    when {
                        thumbnail != null -> Image(
                            bitmap = thumbnail.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier
                                .size(150.dp)
                                .graphicsLayer { rotationZ = 2f * (1f - t) }
                                .clip(RoundedCornerShape(14.dp))
                        )

                        session.fileType.startsWith("video/") -> TypeTile(
                            glyph = "🎬",
                            label = "VIDEO",
                            color = AccentPurple
                        )

                        else -> TypeTile(
                            glyph = if (session.fileType == "application/pdf") "📄" else "📎",
                            label = labelFor(session.fileType),
                            color = AccentCyan
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = session.fileName,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        textAlign = TextAlign.Center,
                        maxLines = 2
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "${formatSize(session.fileSize)}  ·  received",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp
                    )

                    Spacer(modifier = Modifier.height(12.dp))
                    // Completion stamp.
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .graphicsLayer {
                                scaleX = check.value
                                scaleY = check.value
                                alpha = check.value
                            }
                            .background(SuccessGreen, RoundedCornerShape(23.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "✓",
                            color = Color.White,
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Black
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(28.dp))
            Text(
                text = if (reducedMotion) "Received" else "Tap to continue",
                color = Color.White.copy(alpha = 0.7f),
                fontSize = 13.sp,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun TypeTile(glyph: String, label: String, color: Color) {
    Box(
        modifier = Modifier
            .size(150.dp)
            .background(color.copy(alpha = 0.18f), RoundedCornerShape(14.dp)),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text = glyph, fontSize = 44.sp)
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = label,
                color = color,
                fontWeight = FontWeight.Black,
                fontSize = 13.sp,
                letterSpacing = 2.sp
            )
        }
    }
}

private fun labelFor(mime: String): String = when {
    mime.startsWith("image/") -> "IMAGE"
    mime.startsWith("video/") -> "VIDEO"
    mime.startsWith("audio/") -> "AUDIO"
    mime == "application/pdf" -> "PDF"
    mime.startsWith("text/") -> "TEXT"
    else -> "FILE"
}

private fun decodeThumbnail(path: String): android.graphics.Bitmap? {
    return try {
        val file = File(path)
        if (!file.exists()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val maxDim = max(bounds.outWidth, bounds.outHeight)
        while (maxDim / (sample * 2) >= 256) sample *= 2
        BitmapFactory.decodeFile(
            path,
            BitmapFactory.Options().apply { inSampleSize = sample }
        )
    } catch (e: Exception) {
        null
    }
}
