package com.aethersync.app.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.background
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.aethersync.app.model.SelectedFile
import com.aethersync.app.session.SessionManager
import com.aethersync.app.ui.screens.ChatScreen
import com.aethersync.app.ui.screens.GalleryScreen
import com.aethersync.app.ui.screens.HomeScreen
import com.aethersync.app.ui.screens.ReceiveScreen
import com.aethersync.app.ui.screens.SendScreen
import com.aethersync.app.ui.screens.SessionScreen
import com.aethersync.app.ui.screens.SettingsScreen
import com.aethersync.app.ui.screens.TutorialScreen
import com.aethersync.app.ui.theme.DarkBg
import com.aethersync.app.ui.theme.SwipeDropTheme

/** Navigation graph + app-level chrome (theme, error snackbar, permissions). */
@Composable
fun SwipeDropApp() {
    val navController = rememberNavController()
    val sessionState by SessionManager.state.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    // Stage 6: pick list hoisted above navigation so it survives a trip to
    // the gallery, plus first-run tutorial flag.
    val sendPicks = remember { mutableStateListOf<SelectedFile>() }
    val prefs = remember { context.getSharedPreferences("swipedrop_prefs", Context.MODE_PRIVATE) }
    val startDestination = remember {
        if (prefs.getBoolean("tutorial_seen", false)) "home" else "tutorial"
    }

    // One-time notification permission request (Android 13+) so transfer
    // progress can be shown when the app is backgrounded.
    val notifPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* granted or not — transfers still work, just without notifications */ }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // Surface session errors from any layer as a snackbar.
    LaunchedEffect(sessionState.error) {
        val message = sessionState.error ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        SessionManager.clearError()
    }

    // Mutual approval: both devices must accept before the session exists.
    if (sessionState.phase == com.aethersync.app.model.SessionPhase.AWAITING_APPROVAL) {
        SwipeDropTheme {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { SessionManager.declinePairing() },
                title = {
                    Text(
                        text = "Incoming connection",
                        color = MaterialTheme.colorScheme.onBackground,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                    )
                },
                text = {
                    Text(
                        text = "${sessionState.peerName ?: "A nearby device"} wants to pair with " +
                            "${sessionState.deviceName}.\n\nAccept to allow file transfers " +
                            "between the two devices?",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                confirmButton = {
                    androidx.compose.material3.TextButton(
                        onClick = { SessionManager.approvePairing() }
                    ) { Text("ACCEPT", color = MaterialTheme.colorScheme.primary) }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(
                        onClick = { SessionManager.declinePairing() }
                    ) { Text("DECLINE", color = MaterialTheme.colorScheme.error) }
                },
                containerColor = MaterialTheme.colorScheme.surface
            )
        }
    }

    SwipeDropTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = DarkBg) {
            Box(modifier = Modifier.fillMaxSize()) {
                @OptIn(androidx.compose.animation.ExperimentalAnimationApi::class)
                NavHost(
                    navController = navController,
                    startDestination = startDestination,
                    enterTransition = {
                        androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220))
                    },
                    exitTransition = {
                        androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(160))
                    }
                ) {
                    composable("home") {
                        HomeScreen(
                            onSend = { navController.navigate("send") },
                            onReceive = { navController.navigate("receive") },
                            onChat = { navController.navigate("chat") },
                            onSettings = { navController.navigate("settings") }
                        )
                    }
                    composable("chat") {
                        ChatScreen(onBack = { navController.popBackStack() })
                    }
                    composable("send") {
                        SendScreen(
                            onBack = { navController.popBackStack() },
                            onGoConnect = {
                                navController.navigate("receive") {
                                    popUpTo("home")
                                }
                            },
                            onOpenSession = { navController.navigate("session") },
                            onOpenGallery = { navController.navigate("gallery") },
                            selected = sendPicks
                        )
                    }
                    composable("gallery") {
                        GalleryScreen(
                            onBack = { navController.popBackStack() },
                            selected = sendPicks
                        )
                    }
                    composable("tutorial") {
                        TutorialScreen(
                            onFinished = {
                                prefs.edit().putBoolean("tutorial_seen", true).apply()
                                val fromSettings = navController.previousBackStackEntry
                                    ?.destination?.route == "settings"
                                if (fromSettings) {
                                    navController.popBackStack()
                                } else {
                                    navController.navigate("home") {
                                        popUpTo("tutorial") { inclusive = true }
                                    }
                                }
                            }
                        )
                    }
                    composable("receive") {
                        ReceiveScreen(
                            onBack = { navController.popBackStack() },
                            onSessionReady = {
                                navController.navigate("session") {
                                    popUpTo("home")
                                }
                            }
                        )
                    }
                    composable("session") {
                        SessionScreen(
                            onBack = { navController.popBackStack() },
                            onPickFiles = { navController.navigate("send") },
                            onChat = { navController.navigate("chat") }
                        )
                    }
                    composable("settings") {
                        SettingsScreen(
                            onBack = { navController.popBackStack() },
                            onHowItWorks = { navController.navigate("tutorial") }
                        )
                    }
                }

                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(16.dp)
                ) { data ->
                    Text(
                        text = data.visuals.message,
                        modifier = Modifier
                            .padding(4.dp)
                            .background(
                                MaterialTheme.colorScheme.surface,
                                MaterialTheme.shapes.medium
                            )
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                // Cinematic landing animation for received files (top-most).
                sessionState.lastLandedFile?.let { landed ->
                    com.aethersync.app.ui.components.LandingOverlay(
                        session = landed,
                        onDismiss = { SessionManager.clearLandedFile() }
                    )
                }
            }
        }
    }
}
