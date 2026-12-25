package com.signalradar.app.root

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import com.signalradar.app.scan.ScanEngine
import com.signalradar.app.ui.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow

/** Holds the app awake while a root tool runs, so you can use another app meanwhile. Closing the app stops the tools. */
class KeepRunning : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { RootTools.stopAll(); return START_NOT_STICKY }
        val names = lasting()
        val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
            // Background scanning needs to be allowed to know where it is. Android hides nearby devices otherwise.
            if (background.value && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
        try { startForeground(1, notification(names), type) } catch (_: RuntimeException) { stopSelf() }
        if (names.isEmpty()) stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() { asked = false; super.onDestroy() }

    override fun onTaskRemoved(rootIntent: Intent?) {
        RootTools.stopAll()
        ScanEngine.stop()
        stopSelf()
    }

    private fun notification(names: List<String>): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("tools", "Running root tools", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, KeepRunning::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "tools")
            .setSmallIcon(com.signalradar.app.R.drawable.ic_launcher_foreground)
            .setContentTitle(names.joinToString().ifEmpty { "Finishing" }).setContentText("Running. Tap to open.")
            .setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    companion object {
        private const val STOP = "stop"
        @Volatile private var asked = false
        /** True while scanning should carry on with the app in the background or the screen off. */
        val background = MutableStateFlow(false)

        private fun lasting() = listOf(Tool.SCAN, Tool.BLUETOOTH, Tool.LISTEN, Tool.TRAFFIC).filter { RootTools.running(it) }.map { it.title }

        fun update(ctx: Context) {
            val i = Intent(ctx, KeepRunning::class.java)
            try {
                // Asking again, even to finish, keeps Android's rule that a started service must show itself first.
                if (lasting().isNotEmpty() || asked) { asked = true; ctx.startForegroundService(i) }
            } catch (_: RuntimeException) {
                // Android refuses this when the app isn't on screen. The tool still runs while the app does.
            }
        }
    }
}
