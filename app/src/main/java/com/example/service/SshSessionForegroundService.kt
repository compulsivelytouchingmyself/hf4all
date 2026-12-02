package com.example.service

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
import com.example.Hf4AllContainer
import com.example.MainActivity
import com.example.R
import com.example.model.ActiveSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground service keeping the SSH transport and local Gradio/Files port forwards alive
 * while the app is backgrounded, with a persistent Disconnect notification action.
 */
class SshSessionForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val container = Hf4AllContainer.getInstance(applicationContext)
        serviceScope.launch {
            container.sessionCoordinator.session.collect { state ->
                val notif = buildNotification(state)
                val manager = getSystemService(NotificationManager::class.java)
                manager?.notify(NOTIFICATION_ID, notif)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = Hf4AllContainer.getInstance(applicationContext)
        if (intent?.action == ACTION_DISCONNECT) {
            container.sessionCoordinator.disconnectLocalOnly()
            stopSelf()
            return START_NOT_STICKY
        }

        val notif = buildNotification(container.sessionCoordinator.session.value)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notif)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_desc)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(state: ActiveSession): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            100,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val disconnectIntent = Intent(this, SshSessionForegroundService::class.java).apply {
            action = ACTION_DISCONNECT
        }
        val disconnectPending = PendingIntent.getService(
            this,
            101,
            disconnectIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val tunnelInfo = buildList {
            state.gradioForward?.takeIf { it.active }?.let { add("Space :${it.localPort}") }
            state.filesForward?.takeIf { it.active }?.let { add("Files :${it.localPort}") }
        }.joinToString(" • ")

        val contentText = buildString {
            append(state.phase.displayLabel)
            if (state.remoteHost.isNotBlank()) append(" • ${state.remoteHost}")
            if (tunnelInfo.isNotBlank()) append(" • $tunnelInfo")
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.notif_title_active))
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.notif_action_disconnect),
                disconnectPending
            )
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "hf4all_ssh_tunnels"
        private const val NOTIFICATION_ID = 4401
        const val ACTION_DISCONNECT = "com.example.action.DISCONNECT_SSH"

        fun start(context: Context) {
            val intent = Intent(context, SshSessionForegroundService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, SshSessionForegroundService::class.java))
        }
    }
}
