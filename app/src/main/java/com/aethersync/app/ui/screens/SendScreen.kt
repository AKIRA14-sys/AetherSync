package com.aethersync.app.ui.screens

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.clickable
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aethersync.app.model.SelectedFile
import com.aethersync.app.session.SessionManager
import com.aethersync.app.ui.components.Caption
import com.aethersync.app.ui.components.FuturisticButton
import com.aethersync.app.ui.components.GlassPanel
import com.aethersync.app.ui.components.ScreenHeader
import com.aethersync.app.ui.theme.AccentCyan
import com.aethersync.app.ui.theme.AccentPurple
import com.aethersync.app.ui.theme.SuccessGreen
import java.util.Locale

/**
 * Stage 1: real Android file pickers (photos/videos + any file), multi-select,
 * accurate name/size/MIME resolution, removal. Sending is enabled once a
 * session is connected (Stage 3 wires the transfer, Stage 4 the swipe).
 */
@Composable
fun SendScreen(
    onBack: () -> Unit,
    onGoConnect: () -> Unit,
    onOpenSession: () -> Unit
) {
    val context = LocalContext.current
    val sessionState by SessionManager.state.collectAsState()
    val isConnected = sessionState.phase == com.aethersync.app.model.SessionPhase.CONNECTED
    val selected = remember { mutableStateListOf<SelectedFile>() }

    val photoVideoLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(50)
    ) { uris -> addUris(context, uris, selected) }

    val anyFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> addUris(context, uris, selected) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
    ) {
        ScreenHeader(title = "SEND", onBack = onBack)
        Spacer(modifier = Modifier.height(8.dp))

        if (!isConnected) {
            GlassPanel(modifier = Modifier.fillMaxWidth()) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "No connected device",
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Caption(
                        text = "Pair with a nearby SwipeDrop device to enable sending.",
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    FuturisticButton(text = "CONNECT TO A DEVICE", color = AccentCyan, onClick = onGoConnect)
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            FuturisticButton(
                text = "PHOTOS & VIDEOS",
                color = AccentPurple,
                modifier = Modifier.weight(1f),
                onClick = {
                    photoVideoLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                    )
                }
            )
            FuturisticButton(
                text = "ANY FILE",
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.weight(1f),
                onClick = { anyFileLauncher.launch(arrayOf("*/*")) }
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        if (selected.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Caption(text = "Nothing selected yet.\nPick photos, videos or any file — originals are sent untouched.")
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(selected, key = { it.uri }) { file ->
                    SelectedFileRow(
                        file = file,
                        onRemove = { selected.remove(file) }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (isConnected && selected.isNotEmpty()) {
            FuturisticButton(
                text = "SEND ${selected.size} FILE${if (selected.size > 1) "S" else ""}",
                color = SuccessGreen,
                onClick = {
                    SessionManager.sendFiles(selected.toList())
                    selected.clear()
                    onOpenSession()
                }
            )
        } else if (selected.isNotEmpty()) {
            Caption(
                text = "Connect a device to send these ${selected.size} file(s).",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
    }
}

private fun addUris(
    context: Context,
    uris: List<Uri>,
    target: MutableList<SelectedFile>
) {
    val existing = target.map { it.uri }.toMutableSet()
    for (uri in uris) {
        val key = uri.toString()
        if (key in existing) continue
        existing += key
        target += resolveFile(context, uri)
    }
}

internal fun resolveFile(context: Context, uri: Uri): SelectedFile {
    var name = uri.lastPathSegment ?: "file"
    var size = 0L
    try {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (cursor.moveToFirst()) {
                if (nameIdx >= 0 && !cursor.isNull(nameIdx)) name = cursor.getString(nameIdx)
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
            }
        }
    } catch (_: Exception) {
        // Keep fallbacks; size 0 is handled by the transfer layer (streams until EOF).
    }
    val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
    return SelectedFile(uri = uri.toString(), name = name, size = size, mime = mime)
}

@Composable
private fun SelectedFileRow(file: SelectedFile, onRemove: () -> Unit) {
    GlassPanel(modifier = Modifier.fillMaxWidth(), cornerRadius = 16) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = file.name,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    maxLines = 1
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = "${formatSize(file.size)}  ·  ${file.mime}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    maxLines = 1
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "REMOVE",
                color = MaterialTheme.colorScheme.error,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .background(
                        MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                        RoundedCornerShape(10.dp)
                    )
                    .clickable(onClick = onRemove)
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            )
        }
    }
}

fun formatSize(bytes: Long): String = when {
    bytes <= 0 -> "unknown size"
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(Locale.getDefault(), bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(Locale.getDefault(), bytes / (1024.0 * 1024))
    else -> "%.2f GB".format(Locale.getDefault(), bytes / (1024.0 * 1024 * 1024))
}
