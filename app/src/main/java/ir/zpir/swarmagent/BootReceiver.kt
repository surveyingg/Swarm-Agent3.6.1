package ir.zpir.swarmagent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val prefs = context.getSharedPreferences("swarm_prefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("auto_start_boot", false)) return

        val svcIntent = Intent(context, AgentForegroundService::class.java).apply {
            action = AgentForegroundService.ACTION_START
        }
        ContextCompat.startForegroundService(context, svcIntent)
    }
}
