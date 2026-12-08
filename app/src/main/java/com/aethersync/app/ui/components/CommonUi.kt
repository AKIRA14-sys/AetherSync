package com.aethersync.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aethersync.app.ui.theme.AccentPurple
import com.aethersync.app.ui.theme.GlassWhite

/** The signature gradient button used across SwipeDrop screens. */
@Composable
fun FuturisticButton(
    text: String,
    color: Color = AccentPurple,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val base = if (enabled) color else color.copy(alpha = 0.35f)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(64.dp)
            .background(
                Brush.linearGradient(listOf(base, base.copy(alpha = 0.7f))),
                shape = RoundedCornerShape(20.dp)
            )
            .let { if (enabled) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = if (enabled) Color.White else Color.White.copy(alpha = 0.6f),
            fontWeight = FontWeight.Bold,
            fontSize = 17.sp,
            letterSpacing = 1.sp
        )
    }
}

/** Translucent glass card used for panels and list rows. */
@Composable
fun GlassPanel(
    modifier: Modifier = Modifier,
    cornerRadius: Int = 18,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier
            .background(GlassWhite, RoundedCornerShape(cornerRadius.dp))
            .padding(16.dp),
        content = content
    )
}

/** Standard header row with a back affordance and a screen title. */
@Composable
fun ScreenHeader(title: String, onBack: (() -> Unit)? = null, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        if (onBack != null) {
            Text(
                text = "‹ BACK",
                modifier = Modifier
                    .background(GlassWhite, RoundedCornerShape(12.dp))
                    .clickable(onClick = onBack)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        Text(
            text = title,
            modifier = Modifier.align(Alignment.Center),
            color = MaterialTheme.colorScheme.onBackground,
            fontSize = 20.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = 1.sp
        )
    }
}

/** Small uppercase caption text. */
@Composable
fun Caption(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(
        text = text,
        modifier = modifier,
        color = color,
        fontSize = 13.sp,
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyMedium
    )
}

fun formatSize(bytes: Long): String = when {
    bytes <= 0 -> "unknown size"
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(java.util.Locale.getDefault(), bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(java.util.Locale.getDefault(), bytes / (1024.0 * 1024))
    else -> "%.2f GB".format(java.util.Locale.getDefault(), bytes / (1024.0 * 1024 * 1024))
}
