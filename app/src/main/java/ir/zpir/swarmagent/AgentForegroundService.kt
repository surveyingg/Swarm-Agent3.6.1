package ir.zpir.swarmagent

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
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.chaquo.python.Python
import java.io.File

class AgentForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "swarm_agent_service_channel"
        const val NOTIF_ID = 1001
        const val ACTION_START = "ir.zpir.swarmagent.ACTION_START"
        const val ACTION_STOP = "ir.zpir.swarmagent.ACTION_STOP"
    }

    private var workerThread: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createServiceChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopAgentRuntime()
            stopSelf()
            return START_NOT_STICKY
        }

        val notif = buildNotification("در حال اتصال به هاب مرکزی...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        startAgentRuntime()
        return START_STICKY
    }

    private fun startAgentRuntime() {
        if (workerThread?.isAlive == true) {
            return
        }

        acquireWakeLock()
        val runtimeDir = File(filesDir, "agent_runtime").apply { mkdirs() }
        val bridge = AndroidNativeBridge(applicationContext)
        val sink = object : PythonLogSink {
            override fun onLog(level: String, message: String) {
                AgentStateStore.appendLog(level, message)
            }

            override fun onStatus(status: String, skillsCount: Int) {
                AgentStateStore.updateStatus(true, status, skillsCount)
                updateNotification(status)
            }
        }

        AgentStateStore.updateStatus(true, "در حال راه‌اندازی پایتون...")
        AgentStateStore.appendLog("INFO", "Starting Swarm Agent Foreground Service...")

        workerThread = Thread {
            try {
                val py = Python.getInstance()
                val mod = py.getModule("apk_runner")
                mod.callAttr("run_agent_loop", runtimeDir.absolutePath, bridge, sink)
            } catch (e: Throwable) {
                AgentStateStore.appendLog("ERROR", "Agent loop crashed: ${e.message}")
            } finally {
                releaseWakeLock()
                AgentStateStore.updateStatus(false, "متوقف")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }.apply {
            name = "SwarmPythonWorker"
            isDaemon = true
            start()
        }
    }

    private fun stopAgentRuntime() {
        AgentStateStore.appendLog("INFO", "Stopping Swarm Agent...")
        try {
            val py = Python.getInstance()
            py.getModule("apk_runner").callAttr("request_stop")
        } catch (_: Throwable) {
        }
        releaseWakeLock()
        AgentStateStore.updateStatus(false, "متوقف")
    }

    override fun onDestroy() {
        stopAgentRuntime()
        super.onDestroy()
    }

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SwarmAgent::RuntimeWakeLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Throwable) {
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Throwable) {
        }
    }

    private fun createServiceChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_service),
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(ch)
        }
    }

    private fun updateNotification(text: String) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification(text))
        } catch (_: Throwable) {
        }
    }

    private fun buildNotification(statusText: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, AgentForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_agent)
            .setContentTitle("Swarm AI Agent فعال است")
            .setContentText(statusText)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "توقف", stopIntent)
            .build()
    }
}
