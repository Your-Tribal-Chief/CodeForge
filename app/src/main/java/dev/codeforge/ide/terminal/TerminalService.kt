package dev.codeforge.ide.terminal

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import dev.codeforge.ide.MainActivity
import dev.codeforge.ide.R

/**
 * Foreground service that keeps terminal processes alive while the app is in the background
 * (e.g. a long `apk add` or a compile). It holds no logic of its own.
 */
class TerminalService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_CODE_SERVER) {
            dev.codeforge.ide.core.CodeServerManager.stop()
        }
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Terminal sessions", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val running = TerminalHub.runningCount()
        val server = dev.codeforge.ide.core.CodeServerManager.status.value
        val serverText = when (server) {
            is dev.codeforge.ide.core.CodeServerManager.Status.Running -> "VS Code server running on :${server.port}"
            dev.codeforge.ide.core.CodeServerManager.Status.Starting -> "VS Code server starting"
            dev.codeforge.ide.core.CodeServerManager.Status.Installing -> "Installing VS Code server"
            else -> null
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_terminal)
            .setContentTitle("CodeForge")
            .setContentText(
                listOfNotNull(
                    serverText,
                    if (running == 0) null else if (running == 1) "1 terminal session" else "$running terminal sessions",
                ).joinToString(" · "),
            )
            .setContentIntent(open)
            .setOngoing(true)
            .apply {
                if (serverText != null) {
                    val stop = PendingIntent.getService(
                        this@TerminalService, 1,
                        Intent(this@TerminalService, TerminalService::class.java).setAction(ACTION_STOP_CODE_SERVER),
                        PendingIntent.FLAG_IMMUTABLE,
                    )
                    addAction(Notification.Action.Builder(null, "Stop VS Code server", stop).build())
                }
            }
            .build()
        startForeground(1, n)
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL = "terminal"
        private const val ACTION_STOP_CODE_SERVER = "dev.codeforge.ide.STOP_CODE_SERVER"

        fun sync(context: Context) {
            val intent = Intent(context, TerminalService::class.java)
            val active = TerminalHub.runningCount() > 0 || dev.codeforge.ide.core.CodeServerManager.isActive
            if (active) context.startForegroundService(intent) else context.stopService(intent)
        }
    }
}
