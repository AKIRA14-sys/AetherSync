package com.aethersync.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.aethersync.app.MainActivity
import com.aethersync.app.model.SessionPhase
import com.aethersync.app.model.SessionStatus
import com.aethersync.app.model.TransferSession
import com.aethersync.app.session.SessionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Foreground service that keeps transfer state visible while the app is
 * backgrounded: a persistent low-priority notification with live progress,
 * plus completion/failure summary notifications and a cancel action.
 * It starts when a session is established and stops itself when the
 * session ends and no transfer is running.
 */
class TransferForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var notificationManager: NotificationManager
    private val previousStatuses = mutableMapOf<String, SessionStatus>()
    private var foreground = false

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        createChannels()

        // startForegroundService() requires startForeground() within a few
        // seconds even when there is nothing to show yet — promote immediately
        // with a neutral notification, then refine it from state.
        if (!foreground) {
            enterForeground()
        }

        scope.launch {
            SessionManager.state.collectLatest { state ->
                val active = state.transfers.any {
                    it.status == SessionStatus.TRANSFERRING ||
                        it.status == SessionStatus.CONNECTING ||
                        it.status == SessionStatus.PENDING
                }
                val sessionAlive = state.phase == SessionPhase.CONNECTED ||
                    state.phase == SessionPhase.AWAITING_APPROVAL ||
                    state.phase == SessionPhase.CONNECTING ||
                    state.phase == SessionPhase.HOSTING ||
                    state.phase == SessionPhase.DISCOVERING

                if (!foreground && (sessionAlive || active)) {
                    enterForeground()
                }

                if (foreground) {
                    notificationManager.notify(NOTIFICATION_ID, buildProgressNotification(state))
                    publishSummaries(state.transfers)
                }

                if (!sessionAlive && !active && foreground) {
                    delay(1_500)
                    ServiceCompat.stopForeground(
                        this@TransferForegroundService,
                        ServiceCompat.STOP_FOREGROUND_REMOVE
                    )
                    foreground = false
                    stopSelf()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Re-assert foreground status on every start (startForegroundService
        // contract) — no-op when already foreground.
        if (!foreground) {
            enterForeground()
        }
        when (intent?.action) {
            ACTION_CANCEL_ALL -> {
                SessionManager.state.value.transfers
                    .filter {
                        it.status == SessionStatus.TRANSFERRING ||
                            it.status == SessionStatus.PENDING ||
                            it.status == SessionStatus.CONNECTING
                    }
                    .forEach { SessionManager.cancelTransfer(it.fileId) }
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    // ------------------------------------------------------------- internals

    private fun enterForeground() {
        foreground = true
        val notification = buildProgressNotification(SessionManager.state.value)
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            }
        )
    }

    private fun publishSummaries(transfers: List<TransferSession>) {
        for (transfer in transfers) {
            val previous = previousStatuses[transfer.fileId]
            previousStatuses[transfer.fileId] = transfer.status
            if (previous == null || previous == transfer.status) continue
            if (transfer.status == SessionStatus.COMPLETED) {
                notificationManager.notify(
                    summaryTag(transfer.fileId),
                    SUMMARY_NOTIFICATION_ID,
                    summaryNotification(
                        title = if (transfer.direction == com.aethersync.app.model.TransferDirection.SEND) {
                            "Sent ${transfer.fileName}"
                        } else {
                            "Received ${transfer.fileName}"
                        },
                        text = "${transfer.peerName ?: "Peer"} · ${transfer.percent}% · done",
                        ongoing = false
                    )
                )
            } else if (transfer.status == SessionStatus.FAILED ||
                transfer.status == SessionStatus.CANCELLED
            ) {
                notificationManager.notify(
                    summaryTag(transfer.fileId),
                    SUMMARY_NOTIFICATION_ID,
                    summaryNotification(
                        title = if (transfer.status == SessionStatus.FAILED) {
                            "Transfer failed: ${transfer.fileName}"
                        } else {
                            "Transfer cancelled: ${transfer.fileName}"
                        },
                        text = if (transfer.status == SessionStatus.FAILED) {
                            "Open SwipeDrop to retry"
                        } else {
                            "Cancelled"
                        },
                        ongoing = false
                    )
                )
            }
        }
        // Bound the tracker.
        if (previousStatuses.size > 64) {
            val live = transfers.map { it.fileId }.toSet()
            previousStatuses.keys.retainAll(live)
        }
    }

    private fun buildProgressNotification(state: com.aethersync.app.model.SessionUiState): Notification {
        val inFlight = state.transfers.filter {
            it.status == SessionStatus.TRANSFERRING ||
                it.status == SessionStatus.CONNECTING ||
                it.status == SessionStatus.PENDING
        }
        val current = inFlight.firstOrNull { it.status == SessionStatus.TRANSFERRING }
            ?: inFlight.firstOrNull()

        val builder = NotificationCompat.Builder(this, CHANNEL_TRANSFERS)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(
                if (state.phase == SessionPhase.CONNECTED) {
                    "SwipeDrop · ${state.peerName ?: "device"}"
                } else {
                    "SwipeDrop · preparing transfer"
                }
            )
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent())
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)

        if (current != null) {
            val direction =
                if (current.direction == com.aethersync.app.model.TransferDirection.SEND) "Sending"
                else "Receiving"
            builder.setContentText("$direction ${current.fileName} · ${current.percent}%")
            if (current.status == SessionStatus.TRANSFERRING && current.fileSize > 0) {
                builder.setProgress(100, current.percent, false)
            } else {
                builder.setProgress(0, 0, true)
            }
        } else {
            builder.setContentText("Session active — waiting for transfers")
            builder.setProgress(0, 0, true)
        }

        builder.addAction(
            0,
            "CANCEL ALL",
            PendingIntent.getService(
                this,
                1,
                Intent(this, TransferForegroundService::class.java).setAction(ACTION_CANCEL_ALL),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        )
        return builder.build()
    }

    private fun summaryNotification(title: String, text: String, ongoing: Boolean): Notification =
        NotificationCompat.Builder(this, CHANNEL_ALERTS)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setOngoing(ongoing)
            .setContentIntent(openAppIntent())
            .build()

    private fun openAppIntent(): PendingIntent =
        PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    /**
     * Per-file tag keeps distinct transfers in distinct notification slots
     * (no hash-collision overwrites); they share one numeric id since the
     * tag disambiguates.
     */
    private fun summaryTag(fileId: String): String = "summary_$fileId"

    private fun createChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            notificationManager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_TRANSFERS,
                    "Transfers",
                    NotificationManager.IMPORTANCE_LOW
                ).apply { description = "Ongoing transfer progress" }
            )
            notificationManager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ALERTS,
                    "Transfer results",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply { description = "Completion and failure alerts" }
            )
        }
    }

    companion object {
        private const val NOTIFICATION_ID = 42
        private const val SUMMARY_NOTIFICATION_ID = 44
        private const val CHANNEL_TRANSFERS = "swipedrop_transfers"
        const val CHANNEL_ALERTS = "swipedrop_alerts"
        /** Single alert slot for new-message notifications (updated in place). */
        private const val NEW_MESSAGE_NOTIFICATION_ID = 43
        private const val NEW_MESSAGE_TAG = "swipedrop_chat"

        /**
         * Stage 8 pocket alert: tells you a message arrived WITHOUT ever
         * showing its text (disappearing chat stays private — the lock
         * screen only learns that a message exists).
         */
        fun notifyNewMessage(context: Context, peerName: String?) {
            try {
                val nm = context.getSystemService(android.app.NotificationManager::class.java)
                    ?: return
                // Channel is created with the service; recreate is idempotent
                // and uses the SAME description as createChannels().
                nm.createNotificationChannel(
                    android.app.NotificationChannel(
                        CHANNEL_ALERTS,
                        "Transfer results",
                        android.app.NotificationManager.IMPORTANCE_DEFAULT
                    ).apply { description = "Completion and failure alerts" }
                )
                val openIntent = PendingIntent.getActivity(
                    context, 99,
                    Intent(context, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val notification = NotificationCompat.Builder(context, CHANNEL_ALERTS)
                    .setSmallIcon(android.R.drawable.stat_notify_chat)
                    .setContentTitle("New message")
                    .setContentText("From ${peerName ?: "your friend"} — open SwipeDrop to read")
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setAutoCancel(true)
                    .setContentIntent(openIntent)
                    .build()
                nm.notify(NEW_MESSAGE_TAG, NEW_MESSAGE_NOTIFICATION_ID, notification)
            } catch (e: Exception) {
                // Missing POST_NOTIFICATIONS or a weird OEM — never crash chat.
            }
        }
        const val ACTION_CANCEL_ALL = "com.aethersync.app.action.CANCEL_ALL"

        fun start(context: Context) {
            val intent = Intent(context, TransferForegroundService::class.java)
            context.startForegroundService(intent)
        }
    }
}
