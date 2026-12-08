package com.aethersync.app.ui.screens

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.aethersync.app.model.SelectedFile
import com.aethersync.app.ui.components.Caption
import com.aethersync.app.ui.components.FilePreview
import com.aethersync.app.ui.components.FuturisticButton
import com.aethersync.app.ui.components.GlassPanel
import com.aethersync.app.ui.components.ScreenHeader
import com.aethersync.app.ui.components.formatSize
import com.aethersync.app.ui.components.mimeIcon
import com.aethersync.app.ui.theme.AccentCyan
import com.aethersync.app.ui.theme.AccentPurple
import com.aethersync.app.ui.theme.DangerRed
import com.aethersync.app.ui.theme.SuccessGreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class GalleryItem(
    val uri: Uri,
    val id: Long,
    val mime: String,
    val isVideo: Boolean
)

/**
 * Stage 6: in-app gallery. Browse the phone's photos and videos, tap one to
 * open a full preview, add it to the Send page pick list, then return and
 * send with the swipe gesture (or Send all).
 *
 * Reads media only — never uploads anything; the app has no network backend.
 */
@Composable
fun GalleryScreen(
    onBack: () -> Unit,
    selected: MutableList<SelectedFile>
) {
    val context = LocalContext.current
    var hasPermission by remember { mutableStateOf(hasGalleryPermission(context)) }
    var items by remember { mutableStateOf<List<GalleryItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var preview by remember { mutableStateOf<GalleryItem?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        hasPermission = results.values.any { it } || hasGalleryPermission(context)
    }

    LaunchedEffect(hasPermission) {
        if (hasPermission) {
            loading = true
            items = withContext(Dispatchers.IO) { queryGallery(context) }
            loading = false
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp)
        ) {
            ScreenHeader(title = "GALLERY", onBack = onBack)
            Spacer(modifier = Modifier.height(4.dp))

            if (!hasPermission) {
                GlassPanel(modifier = Modifier.fillMaxWidth()) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                        Text(text = "📱", fontSize = 40.sp)
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Photo access needed",
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Caption(
                            text = "SwipeDrop needs permission to show your photos and videos here. " +
                                "They are read on this phone only — nothing is uploaded anywhere.",
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        FuturisticButton(
                            text = "ALLOW PHOTO ACCESS",
                            color = AccentCyan,
                            onClick = { permissionLauncher.launch(galleryPermissions()) }
                        )
                    }
                }
            } else {
                val selectedOrder = remember(selected.toList()) {
                    selected.map { it.uri }
                }

                if (items.isEmpty() && !loading) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Caption(text = "No photos or videos found on this device.")
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 108.dp),
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(items, key = { it.uri.toString() }) { item ->
                            ThumbnailCell(
                                item = item,
                                pickIndex = selectedOrder.indexOf(item.uri.toString()),
                                onClick = { preview = item }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Caption(
                        text = "${selected.size} selected",
                        modifier = Modifier.weight(1f)
                    )
                    FuturisticButton(
                        text = "DONE — GO TO SEND",
                        color = if (selected.isEmpty()) AccentPurple else SuccessGreen,
                        modifier = Modifier.weight(2f),
                        onClick = onBack
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
            }
        }

        // Full-screen preview: tap a thumbnail → see it big → add to send.
        preview?.let { item ->
            PreviewOverlay(
                item = item,
                selected = selected,
                onClose = { preview = null }
            )
        }
    }
}

@Composable
private fun ThumbnailCell(
    item: GalleryItem,
    pickIndex: Int,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    var thumb by remember(item.uri) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(item.uri) {
        thumb = withContext(Dispatchers.IO) { loadThumbnail(context, item) }
    }

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
    ) {
        val bmp = thumb
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(text = mimeIcon(item.mime), fontSize = 28.sp)
            }
        }

        if (item.isVideo) {
            Text(
                text = "🎬",
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp)
                    .background(
                        androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.55f),
                        RoundedCornerShape(6.dp)
                    )
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                fontSize = 12.sp
            )
        }

        if (pickIndex >= 0) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(24.dp)
                    .background(AccentCyan, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "${pickIndex + 1}",
                    color = MaterialTheme.colorScheme.onPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Black
                )
            }
        }
    }
}

@Composable
private fun PreviewOverlay(
    item: GalleryItem,
    selected: MutableList<SelectedFile>,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val key = item.uri.toString()
    val isPicked = selected.any { it.uri == key }
    val resolved = remember(item.uri) { resolveFile(context, item.uri) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.94f))
            .padding(20.dp)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "✕",
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .background(GlassPanelColor, RoundedCornerShape(10.dp))
                        .clickable(onClick = onClose)
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                )
                Text(
                    text = if (isPicked) "SELECTED ✓" else "PREVIEW",
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.5.sp
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            FilePreview(
                uri = item.uri,
                mime = item.mime,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            )

            Spacer(modifier = Modifier.height(14.dp))

            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = resolved.name,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    maxLines = 2
                )
                Text(
                    text = "${formatSize(resolved.size)}  ·  ${resolved.mime}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    maxLines = 1
                )
            }
            Spacer(modifier = Modifier.height(14.dp))

            FuturisticButton(
                text = if (isPicked) "REMOVE FROM SEND" else "ADD TO SEND",
                color = if (isPicked) DangerRed else SuccessGreen,
                onClick = {
                    if (isPicked) {
                        selected.removeAll { it.uri == key }
                    } else {
                        selected.add(resolveFile(context, item.uri))
                    }
                    onClose()
                }
            )
        }
    }
}

private val GlassPanelColor = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.14f)

private fun galleryPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

private fun hasGalleryPermission(context: Context): Boolean =
    galleryPermissions().all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

/** Loads every photo/video on the device, newest first (capped). */
private fun queryGallery(context: Context): List<GalleryItem> {
    val resolver = context.contentResolver
    val projection = arrayOf(
        "_id",
        MediaStore.MediaColumns.MIME_TYPE,
        MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.SIZE,
        MediaStore.MediaColumns.DATE_ADDED
    )
    val selection =
        "${MediaStore.MediaColumns.MIME_TYPE} LIKE ? OR ${MediaStore.MediaColumns.MIME_TYPE} LIKE ?"
    val args = arrayOf("image/%", "video/%")
    val out = ArrayList<GalleryItem>(256)
    try {
        resolver.query(
            MediaStore.Files.getContentUri("external"),
            projection,
            selection,
            args,
            "${MediaStore.MediaColumns.DATE_ADDED} DESC"
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndex("_id")
            val mimeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
            while (cursor.moveToNext() && out.size < 2000) {
                if (idIdx < 0 || mimeIdx < 0) break
                val id = cursor.getLong(idIdx)
                val mime = cursor.getString(mimeIdx) ?: continue
                val isVideo = mime.startsWith("video/")
                val base = if (isVideo) {
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                } else {
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                }
                out += GalleryItem(
                    uri = ContentUris.withAppendedId(base, id),
                    id = id,
                    mime = mime,
                    isVideo = isVideo
                )
            }
        }
    } catch (_: SecurityException) {
        // Permission revoked mid-flight; the UI re-checks and re-prompts.
    }
    return out
}

private fun loadThumbnail(context: Context, item: GalleryItem): Bitmap? = try {
    val resolver = context.contentResolver
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        resolver.loadThumbnail(item.uri, android.util.Size(256, 256), null)
    } else if (item.isVideo) {
        @Suppress("DEPRECATION")
        MediaStore.Video.Thumbnails.getThumbnail(
            resolver, item.id, MediaStore.Video.Thumbnails.MINI_KIND, null
        )
    } else {
        @Suppress("DEPRECATION")
        MediaStore.Images.Thumbnails.getThumbnail(
            resolver, item.id, MediaStore.Images.Thumbnails.MINI_KIND, null
        )
    }
} catch (e: Exception) {
    null
}
