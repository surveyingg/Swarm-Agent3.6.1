package ir.zpir.swarmagent

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SwarmNotificationListenerService : NotificationListenerService() {

    data class ReplyTarget(
        val pendingIntent: PendingIntent,
        val remoteInputs: Array<RemoteInput>
    )

    companion object {
        private const val MAX_NOTIFS = 120
        private val notifHistory = ArrayDeque<JSONObject>()
        private val replyTargets = LinkedHashMap<String, ReplyTarget>()

        @Volatile
        var isConnected: Boolean = false
            private set

        @Synchronized
        fun listRecentJson(limit: Int = 20, packageFilter: String = ""): String {
            val out = JSONArray()
            val filter = packageFilter.trim().lowercase()
            val iter = notifHistory.reversed()
            for (item in iter) {
                if (out.length() >= limit.coerceIn(1, 100)) break
                val pkg = item.optString("package", "").lowercase()
                if (filter.isEmpty() || pkg.contains(filter)) {
                    out.put(item)
                }
            }
            return JSONObject().put("ok", true).put("connected", isConnected).put("notifications", out).toString()
        }

        @Synchronized
        fun replyTo(context: android.content.Context, key: String, text: String): String {
            val target = replyTargets[key] ?: return JSONObject()
                .put("ok", false)
                .put("error", "امکان پاسخ مستقیم برای این اعلان موجود نیست یا منقضی شده است.")
                .toString()
            return try {
                val fill = Intent()
                val bundle = Bundle()
                for (ri in target.remoteInputs) {
                    bundle.putCharSequence(ri.resultKey, text)
                }
                RemoteInput.addResultsToIntent(target.remoteInputs, fill, bundle)
                target.pendingIntent.send(context, 0, fill)
                JSONObject().put("ok", true).put("key", key).put("replied_text", text.take(120)).toString()
            } catch (e: Throwable) {
                JSONObject().put("ok", false).put("error", e.message ?: "reply_failed").toString()
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        isConnected = true
        AgentStateStore.appendLog("INFO", "NotificationListenerService connected (Telegram/Instagram/SMS reader ready).")
    }

    override fun onListenerDisconnected() {
        isConnected = false
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (sbn.packageName == packageName) return
        val n = sbn.notification ?: return
        val extras = n.extras ?: Bundle()
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: ""
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim() ?: ""
        val text = if (bigText.isNotEmpty()) bigText else (extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim() ?: "")
        if (title.isEmpty() && text.isEmpty()) return

        var canReply = false
        val actions = n.actions
        if (actions != null) {
            for (act in actions) {
                val ris = act.remoteInputs
                if (ris != null && ris.isNotEmpty() && act.actionIntent != null) {
                    synchronized(SwarmNotificationListenerService::class.java) {
                        if (replyTargets.size >= 60) {
                            val firstKey = replyTargets.keys.firstOrNull()
                            if (firstKey != null) replyTargets.remove(firstKey)
                        }
                        replyTargets[sbn.key] = ReplyTarget(act.actionIntent, ris)
                    }
                    canReply = true
                    break
                }
            }
        }

        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(sbn.postTime))
        val entry = JSONObject()
            .put("key", sbn.key)
            .put("package", sbn.packageName ?: "")
            .put("title", title.take(160))
            .put("text", text.take(600))
            .put("time", ts)
            .put("can_reply", canReply)

        synchronized(SwarmNotificationListenerService::class.java) {
            notifHistory.addLast(entry)
            while (notifHistory.size > MAX_NOTIFS) {
                notifHistory.removeFirst()
            }
        }
    }
}
