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
import com.example.MainActivity
import com.example.R
import com.example.SaeStudioApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class SaeRuntimeService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var monitorJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as SaeStudioApplication

        when (intent?.action) {
            ACTION_STOP_SERVER -> {
                serviceScope.launch {
                    app.httpServer.stop()
                    stopIfIdle(app)
                }
                return START_NOT_STICKY
            }
            ACTION_STOP_GENERATION -> {
                app.coordinator.stopGeneration()
            }
            ACTION_STOP_SERVICE -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }

        val initialNotif = buildNotification(app)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                initialNotif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, initialNotif)
        }

        if (monitorJob == null) {
            monitorJob = serviceScope.launch {
                combine(
                    app.coordinator.status,
                    app.httpServer.state,
                    app.repository.downloads
                ) { rt, srv, downloads ->
                    Triple(rt, srv, downloads.count { it.status == "DOWNLOADING" })
                }.collect { (rt, srv, activeDl) ->
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.notify(NOTIFICATION_ID, buildNotification(app))
                    if (!srv.isRunning && !rt.isGenerating && activeDl == 0) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        }

        return START_STICKY
    }

    private fun stopIfIdle(app: SaeStudioApplication) {
        val rt = app.coordinator.status.value
        val srv = app.httpServer.state.value
        if (!srv.isRunning && !rt.isGenerating && !app.downloadManager.hasActiveDownloads()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun buildNotification(app: SaeStudioApplication): Notification {
        val rt = app.coordinator.status.value
        val srv = app.httpServer.state.value
        val openIntent = PendingIntent.getActivity(
            this,
            100,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val title = when {
            srv.isRunning && rt.isGenerating -> "Serving & Generating (${rt.activeChatModel?.name ?: "Model"})"
            srv.isRunning -> "API Server Active • :${srv.port}"
            rt.isGenerating -> "Generating • ${rt.activeChatModel?.name ?: "Local Model"}"
            else -> "Sae Runtime Active"
        }

        val text = buildString {
            append(rt.activeChatModel?.let { "Model: ${it.name}" } ?: "No chat model loaded")
            if (srv.isRunning) append(" • ${srv.displayBaseUrl}")
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_RUNTIME_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)

        if (rt.isGenerating) {
            val stopGenPi = PendingIntent.getService(
                this,
                101,
                Intent(this, SaeRuntimeService::class.java).apply { action = ACTION_STOP_GENERATION },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(0, getString(R.string.action_stop_generation), stopGenPi)
        }

        if (srv.isRunning) {
            val stopSrvPi = PendingIntent.getService(
                this,
                102,
                Intent(this, SaeRuntimeService::class.java).apply { action = ACTION_STOP_SERVER },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(0, getString(R.string.action_stop_server), stopSrvPi)
        }

        return builder.build()
    }

    override fun onDestroy() {
        monitorJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_RUNTIME_ID = "sae_runtime_channel"
        const val NOTIFICATION_ID = 1515
        const val ACTION_START = "com.example.action.START_RUNTIME"
        const val ACTION_STOP_SERVER = "com.example.action.STOP_SERVER"
        const val ACTION_STOP_GENERATION = "com.example.action.STOP_GENERATION"
        const val ACTION_STOP_SERVICE = "com.example.action.STOP_SERVICE"

        fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val runtimeChannel = NotificationChannel(
                    CHANNEL_RUNTIME_ID,
                    context.getString(R.string.notif_channel_runtime_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = context.getString(R.string.notif_channel_runtime_desc)
                }
                nm.createNotificationChannel(runtimeChannel)
            }
        }

        fun ensureRunning(context: Context) {
            ensureChannels(context)
            val intent = Intent(context, SaeRuntimeService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
