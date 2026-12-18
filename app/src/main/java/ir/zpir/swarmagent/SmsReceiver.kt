package ir.zpir.swarmagent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SmsReceiver : BroadcastReceiver() {

    companion object {
        private const val MAX_SMS = 80
        private val recentSms = ArrayDeque<JSONObject>()
        private val pendingForHub = ArrayDeque<JSONObject>()

        @Synchronized
        fun getRecentJson(limit: Int = 15): String {
            val out = JSONArray()
            for (item in recentSms.reversed()) {
                if (out.length() >= limit.coerceIn(1, 80)) break
                out.put(item)
            }
            return JSONObject().put("ok", true).put("messages", out).toString()
        }

        @Synchronized
        fun popPendingForHubJson(): String {
            val out = JSONArray()
            while (pendingForHub.isNotEmpty() && out.length() < 10) {
                out.put(pendingForHub.removeFirst())
            }
            return out.toString()
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val msgs = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (msgs.isEmpty()) return

        val sender = msgs[0].displayOriginatingAddress ?: "unknown"
        val body = buildString {
            for (m in msgs) {
                append(m.messageBody ?: "")
            }
        }
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val obj = JSONObject()
            .put("from", sender)
            .put("body", body.take(1000))
            .put("time", ts)

        synchronized(SmsReceiver::class.java) {
            recentSms.addLast(obj)
            while (recentSms.size > MAX_SMS) recentSms.removeFirst()

            val prefs = context.getSharedPreferences("swarm_prefs", Context.MODE_PRIVATE)
            if (prefs.getBoolean("auto_forward_sms", false)) {
                pendingForHub.addLast(obj)
            }
        }

        try {
            val logFile = File(context.filesDir, "agent_runtime/logs/incoming_sms.jsonl")
            logFile.parentFile?.mkdirs()
            logFile.appendText(obj.toString() + "\n", Charsets.UTF_8)
        } catch (_: Throwable) {
        }

        AgentStateStore.appendLog("SMS", "From $sender: ${body.take(100)}")
    }
}
