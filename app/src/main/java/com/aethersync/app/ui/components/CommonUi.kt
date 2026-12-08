package com.aethersync.app.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aethersync.app.ui.theme.AccentPurple
import com.aethersync.app.ui.theme.GlassWhite
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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

/** Emoji icon for a MIME type (shared by cards, previews and grids). */
fun mimeIcon(mime: String): String = when {
    mime.startsWith("image/") -> "🖼󾀏" // framed picture
    mime.startsWith("video/") -> "🎬" // clapper board
    mime.startsWith("audio/") -> "🎵" // musical note
    mime == "application/pdf" -> "📄" // page
    mime.contains("zip") || mime.contains("compressed") -> "🗜" // clamp
    mime.contains("android.package-archive") -> "🤖" // robot
    else -> "📎" // paperclip
}

fun formatDuration(ms: Long): String {
    val totalSeconds = ms / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%d:%02d".format(java.util.Locale.US, minutes, seconds)
}

/**
 * Large preview of a picked file: real pixels for images, a real video frame
 * plus duration chip for videos, and a friendly icon card for everything
 * else (audio, documents, APKs — shown as name/size by the caller).
 * Decoding happens off the main thread; failures fall back to the icon.
 */
@Composable
fun FilePreview(
    uri: Uri,
    mime: String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var bitmap by remember(uri) { mutableStateOf<Bitmap?>(null) }
    var duration by remember(uri) { mutableStateOf<String?>(null) }

    LaunchedEffect(uri, mime) {
        val loaded = withContext(Dispatchers.IO) { loadPreview(context, uri, mime) }
        bitmap = loaded.first
        duration = loaded.second
    }

    Box(
        modifier = modifier.background(GlassWhite, RoundedCornerShape(18.dp)),
        contentAlignment = Alignment.Center
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(text = mimeIcon(mime), fontSize = 56.sp)
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = if (duration != null) duration!! else mime,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp
                )
            }
        }
        if (duration != null && bitmap != null) {
            Text(
                text = duration!!,
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(10.dp)
                    .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
    }
}

private fun loadPreview(context: Context, uri: Uri, mime: String): Pair<Bitmap?, String?> = try {
    when {
        mime.startsWith("video/") -> {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                val frame = retriever
                    .getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST)
                    ?.scaled(768)
                val durMs = retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()
                frame to durMs?.let { formatDuration(it) }
            } finally {
                retriever.release()
            }
        }

        mime.startsWith("image/") -> decodeSampled(context, uri, 768) to null
        else -> null to null
    }
} catch (e: Exception) {
    null to null
}

private fun decodeSampled(context: Context, uri: Uri, maxDim: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, bounds)
    }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
    while (maxSide / sample > maxDim * 2) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, opts)
    }
}

private fun Bitmap.scaled(maxDim: Int): Bitmap {
    val maxSide = maxOf(width, height)
    if (maxSide <= maxDim || maxSide == 0) return this
    val factor = maxDim.toFloat() / maxSide
    val w = (width * factor).toInt().coerceAtLeast(1)
    val h = (height * factor).toInt().coerceAtLeast(1)
    return Bitmap.createScaledBitmap(this, w, h, true)
}
