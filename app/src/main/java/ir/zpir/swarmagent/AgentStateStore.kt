package ir.zpir.swarmagent

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

interface PythonLogSink {
    fun onLog(level: String, message: String)
    fun onStatus(status: String, skillsCount: Int)
}

object AgentStateStore {
    private const val MAX_LINES = 250
    private val logs = ArrayDeque<String>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    var isRunning: Boolean = false

    @Volatile
    var statusText: String = "متوقف"

    @Volatile
    var skillsCount: Int = 0

    @Synchronized
    fun appendLog(level: String, message: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        logs.addLast("[$ts][$level] $message")
        while (logs.size > MAX_LINES) {
            logs.removeFirst()
        }
        notifyListeners()
    }

    @Synchronized
    fun clearLogs() {
        logs.clear()
        notifyListeners()
    }

    @Synchronized
    fun getLogsText(): String {
        return if (logs.isEmpty()) "No logs yet." else logs.joinToString("\n")
    }

    fun updateStatus(running: Boolean, text: String, skills: Int = skillsCount) {
        isRunning = running
        statusText = text
        skillsCount = skills
        notifyListeners()
    }

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners() {
        for (l in listeners) {
            try {
                l.invoke()
            } catch (_: Throwable) {
            }
        }
    }
}
