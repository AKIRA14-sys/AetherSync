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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aethersync.app.model.SelectedFile
import com.aethersync.app.session.SessionManager
import com.aethersync.app.ui.components.Caption
import com.aethersync.app.ui.components.FilePreview
import com.aethersync.app.ui.components.FuturisticButton
import com.aethersync.app.ui.components.formatSize
import com.aethersync.app.ui.components.GlassPanel
import com.aethersync.app.ui.components.ScreenHeader
import com.aethersync.app.ui.theme.AccentCyan
import com.aethersync.app.ui.theme.AccentPurple
import com.aethersync.app.ui.theme.GlassWhite
import com.aethersync.app.ui.theme.SuccessGreen

/**
 * Stage 1: real Android file pickers (photos/videos + any file), multi-select,
 * accurate name/size/MIME resolution, removal. Sending is enabled once a
 * session is connected (Stage 3 wires the transfer, Stage 4 the swipe).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SendScreen(
    onBack: () -> Unit,
    onGoConnect: () -> Unit,
    onOpenSession: () -> Unit,
    onOpenGallery: () -> Unit,
    selected: MutableList<SelectedFile>
) {
    val context = LocalContext.current
    val sessionState by SessionManager.state.collectAsState()
    val isConnected = sessionState.phase == com.aethersync.app.model.SessionPhase.CONNECTED
    val pagerState = rememberPagerState()
    LaunchedEffect(selected.size) { pagerState.pageCount = selected.size }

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

        FuturisticButton(
            text = "GALLERY — BROWSE & PREVIEW",
            color = AccentCyan,
            onClick = onOpenGallery
        )
        Spacer(modifier = Modifier.height(10.dp))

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
            // Stage 6: swipe LEFT/RIGHT through the picked files with a big
            // preview of each; swipe the card UP to send the one on screen.
            Column(modifier = Modifier.weight(1f)) {
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) { page ->
                    val file = selected.getOrNull(page) ?: return@HorizontalPager
                    Column(modifier = Modifier.fillMaxSize()) {
                        FilePreview(
                            uri = android.net.Uri.parse(file.uri),
                            mime = file.mime,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .clip(RoundedCornerShape(18.dp))
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        com.aethersync.app.ui.components.SwipeToSendCard(
                            file = file,
                            canSend = isConnected,
                            blockedHint = "CONNECT A DEVICE TO SEND",
                            onSend = { SessionManager.sendFiles(listOf(file)) },
                            onRemove = { selected.remove(file) }
                        )
                    }
                }

                // Page indicator: "2 / 5" plus dots.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${(pagerState.currentPage + 1).coerceIn(1, selected.size)} / ${selected.size}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (selected.size <= 12) {
                        Spacer(modifier = Modifier.width(10.dp))
                        repeat(selected.size) { i ->
                            Box(
                                modifier = Modifier
                                    .padding(horizontal = 3.dp)
                                    .size(if (i == pagerState.currentPage) 8.dp else 6.dp)
                                    .background(
                                        if (i == pagerState.currentPage) AccentCyan else GlassWhite,
                                        CircleShape
                                    )
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (isConnected && selected.isNotEmpty()) {
            FuturisticButton(
                text = "SEND ALL ${selected.size} FILE${if (selected.size > 1) "S" else ""}",
                color = SuccessGreen,
                onClick = {
                    SessionManager.sendFiles(selected.toList())
                    selected.clear()
                    onOpenSession()
                }
            )
        } else if (isConnected && sessionState.transfers.isNotEmpty()) {
            FuturisticButton(
                text = "VIEW TRANSFERS",
                color = AccentPurple,
                onClick = onOpenSession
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
