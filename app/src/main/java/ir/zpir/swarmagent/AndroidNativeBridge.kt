package ir.zpir.swarmagent

import android.app.NotificationChannel
import android.Manifest
import android.annotation.SuppressLint
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.location.Location
import android.location.LocationManager
import android.media.ImageReader
import android.net.wifi.WifiManager
import android.os.Environment
import android.os.HandlerThread
import android.provider.CalendarContract
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicReference
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AndroidNativeBridge(private val context: Context) {

    companion object {
        const val ALERT_CHANNEL_ID = "swarm_agent_alerts"

        @Volatile
        private var sharedTts: TextToSpeech? = null
        @Volatile
        private var ttsReady: Boolean = false
    }

    init {
        ensureAlertChannel()
    }

    private fun ensureAlertChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                ALERT_CHANNEL_ID,
                context.getString(R.string.notif_channel_alerts),
                NotificationManager.IMPORTANCE_DEFAULT
            )
            nm.createNotificationChannel(ch)
        }
    }

    private fun ensureTtsReady(langTag: String = "fa-IR"): TextToSpeech? {
        if (sharedTts == null) {
            val latch = CountDownLatch(1)
            Handler(Looper.getMainLooper()).post {
                try {
                    sharedTts = TextToSpeech(context.applicationContext) { status ->
                        ttsReady = (status == TextToSpeech.SUCCESS)
                        latch.countDown()
                    }
                } catch (_: Throwable) {
                    ttsReady = false
                    latch.countDown()
                }
            }
            latch.await(4, TimeUnit.SECONDS)
        }
        val tts = sharedTts
        if (tts != null && ttsReady) {
            try {
                val targetLocale = Locale.forLanguageTag(langTag.ifBlank { "fa-IR" })
                val res = tts.setLanguage(targetLocale)
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts.language = Locale.getDefault()
                }
            } catch (_: Throwable) {
            }
            return tts
        }
        return null
    }

    fun getBatteryJson(): String {
        return try {
            val batteryStatus = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = batteryStatus?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = batteryStatus?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
            val statusInt = batteryStatus?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val statusStr = when (statusInt) {
                BatteryManager.BATTERY_STATUS_CHARGING -> "CHARGING"
                BatteryManager.BATTERY_STATUS_FULL -> "FULL"
                BatteryManager.BATTERY_STATUS_DISCHARGING -> "DISCHARGING"
                BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "NOT_CHARGING"
                else -> "UNKNOWN"
            }
            val tempTenths = batteryStatus?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
            JSONObject()
                .put("available", pct >= 0)
                .put("percentage", pct)
                .put("status", statusStr)
                .put("temperature", tempTenths / 10.0)
                .toString()
        } catch (e: Throwable) {
            JSONObject().put("available", false).put("error", e.message ?: "battery_error").toString()
        }
    }

    private fun hasPerm(perm: String): Boolean {
        return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    fun getDeviceInfoJson(): String {
        val allFiles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            hasPerm(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        return JSONObject()
            .put("manufacturer", Build.MANUFACTURER ?: "Android")
            .put("model", Build.MODEL ?: "Device")
            .put("android_version", Build.VERSION.RELEASE ?: "")
            .put("sdk_int", Build.VERSION.SDK_INT.toString())
            .put("brand", Build.BRAND ?: "")
            .put("runtime_mode", "native_apk_chaquopy_v34_allperms")
            .put("accessibility_enabled", SwarmAccessibilityService.isEnabled())
            .put("notification_listener_enabled", SwarmNotificationListenerService.isConnected)
            .put("all_files_enabled", allFiles)
            .put("camera_granted", hasPerm(Manifest.permission.CAMERA))
            .put("location_granted", hasPerm(Manifest.permission.ACCESS_FINE_LOCATION) || hasPerm(Manifest.permission.ACCESS_COARSE_LOCATION))
            .put("contacts_granted", hasPerm(Manifest.permission.READ_CONTACTS))
            .put("sms_granted", hasPerm(Manifest.permission.SEND_SMS) && hasPerm(Manifest.permission.READ_SMS))
            .put("mic_granted", hasPerm(Manifest.permission.RECORD_AUDIO))
            .toString()
    }

    fun showNotification(title: String, content: String, notifId: Int): Boolean {
        return try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val notif = NotificationCompat.Builder(context, ALERT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_agent)
                .setContentTitle(title.ifBlank { "Swarm AI Agent" })
                .setContentText(content)
                .setStyle(NotificationCompat.BigTextStyle().bigText(content))
                .setAutoCancel(true)
                .build()
            val id = if (notifId > 0) notifId else (System.currentTimeMillis() % 100000).toInt() + 100
            nm.notify(id, notif)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun vibrate(durationMs: Long): Boolean {
        return try {
            val ms = durationMs.coerceIn(50L, 5000L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                val v = context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    v.vibrate(ms)
                }
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun getClipboard(): String {
        var result = ""
        val latch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            try {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = cm.primaryClip
                if (clip != null && clip.itemCount > 0) {
                    result = clip.getItemAt(0).coerceToText(context)?.toString() ?: ""
                }
            } catch (_: Throwable) {
            } finally {
                latch.countDown()
            }
        }
        latch.await(2, TimeUnit.SECONDS)
        return result
    }

    fun setClipboard(text: String): Boolean {
        var ok = false
        val latch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            try {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("SwarmAgent", text))
                ok = true
            } catch (_: Throwable) {
            } finally {
                latch.countDown()
            }
        }
        latch.await(2, TimeUnit.SECONDS)
        return ok
    }

    fun tapScreen(x: Double, y: Double, durationMs: Long): String {
        val svc = SwarmAccessibilityService.instance ?: return JSONObject()
            .put("ok", false)
            .put("error", "سرویس دسترسی‌پذیری (AccessibilityService) فعال نیست؛ آن را از صفحه اصلی برنامه روشن کنید.")
            .toString()
        val ok = svc.dispatchTap(x.toFloat(), y.toFloat(), durationMs)
        return JSONObject().put("ok", ok).put("x", x).put("y", y).toString()
    }

    fun swipeScreen(x1: Double, y1: Double, x2: Double, y2: Double, durationMs: Long): String {
        val svc = SwarmAccessibilityService.instance ?: return JSONObject()
            .put("ok", false)
            .put("error", "سرویس دسترسی‌پذیری فعال نیست.")
            .toString()
        val ok = svc.dispatchSwipe(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), durationMs)
        return JSONObject().put("ok", ok).put("from", "$x1,$y1").put("to", "$x2,$y2").toString()
    }

    fun dumpScreenJson(maxNodes: Int): String {
        val svc = SwarmAccessibilityService.instance ?: return JSONObject()
            .put("ok", false)
            .put("error", "سرویس دسترسی‌پذیری فعال نیست.")
            .toString()
        return svc.dumpScreenJson(maxNodes)
    }

    fun clickByText(query: String, exact: Boolean): String {
        val svc = SwarmAccessibilityService.instance ?: return JSONObject()
            .put("ok", false)
            .put("error", "سرویس دسترسی‌پذیری فعال نیست.")
            .toString()
        return svc.clickByText(query, exact)
    }

    fun typeText(newText: String, targetHint: String): String {
        val svc = SwarmAccessibilityService.instance ?: return JSONObject()
            .put("ok", false)
            .put("error", "سرویس دسترسی‌پذیری فعال نیست.")
            .toString()
        return svc.typeText(newText, targetHint)
    }

    fun globalAction(action: String): String {
        val svc = SwarmAccessibilityService.instance ?: return JSONObject()
            .put("ok", false)
            .put("error", "سرویس دسترسی‌پذیری فعال نیست.")
            .toString()
        val ok = svc.performSystemAction(action)
        return JSONObject().put("ok", ok).put("action", action).toString()
    }

    fun takeScreenshotJson(outputPath: String): String {
        val svc = SwarmAccessibilityService.instance ?: return JSONObject()
            .put("ok", false)
            .put("error", "سرویس دسترسی‌پذیری فعال نیست.")
            .toString()
        return svc.captureScreenshotToFile(outputPath)
    }

    fun listNotificationsJson(limit: Int, packageFilter: String): String {
        return SwarmNotificationListenerService.listRecentJson(limit, packageFilter)
    }

    fun replyNotificationJson(key: String, text: String): String {
        return SwarmNotificationListenerService.replyTo(context, key, text)
    }

    fun listAppsJson(query: String): String {
        return try {
            val pm = context.packageManager
            val q = query.trim().lowercase()
            val arr = JSONArray()
            val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
            for (info in apps) {
                pm.getLaunchIntentForPackage(info.packageName) ?: continue
                val label = pm.getApplicationLabel(info)?.toString() ?: info.packageName
                if (q.isEmpty() || label.lowercase().contains(q) || info.packageName.lowercase().contains(q)) {
                    arr.put(JSONObject().put("name", label).put("package", info.packageName))
                }
                if (arr.length() >= 150) break
            }
            JSONObject().put("ok", true).put("count", arr.length()).put("apps", arr).toString()
        } catch (e: Throwable) {
            JSONObject().put("ok", false).put("error", e.message ?: "list_apps_failed").toString()
        }
    }

    fun openAppJson(packageOrName: String, uriStr: String): String {
        return try {
            if (uriStr.isNotBlank()) {
                val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse(uriStr.trim())).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (packageOrName.contains(".")) {
                        setPackage(packageOrName.trim())
                    }
                }
                context.startActivity(viewIntent)
                return JSONObject().put("ok", true).put("opened_uri", uriStr).toString()
            }

            val q = packageOrName.trim().lowercase()
            val aliasPkg = when (q) {
                "instagram", "اینستاگرام", "اینستا" -> "com.instagram.android"
                "telegram", "تلگرام" -> "org.telegram.messenger"
                "whatsapp", "واتساپ", "واتس‌اپ" -> "com.whatsapp"
                "bale", "بله" -> "ir.nasim"
                "settings", "تنظیمات" -> "com.android.settings"
                else -> null
            }

            val pm = context.packageManager
            var pkg = aliasPkg ?: if (packageOrName.contains(".")) packageOrName.trim() else null
            if (pkg == null) {
                for (info in pm.getInstalledApplications(PackageManager.GET_META_DATA)) {
                    val label = pm.getApplicationLabel(info)?.toString()?.lowercase() ?: ""
                    if (label.contains(q) || info.packageName.lowercase().contains(q)) {
                        if (pm.getLaunchIntentForPackage(info.packageName) != null) {
                            pkg = info.packageName
                            break
                        }
                    }
                }
            }
            val launch = pkg?.let { pm.getLaunchIntentForPackage(it) }
                ?: return JSONObject().put("ok", false).put("error", "برنامه «$packageOrName» پیدا نشد.").toString()

            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launch)
            JSONObject().put("ok", true).put("package", pkg).toString()
        } catch (e: Throwable) {
            JSONObject().put("ok", false).put("error", e.message ?: "open_app_failed").toString()
        }
    }

    fun installApkJson(apkPath: String): String {
        return try {
            val file = File(apkPath)
            if (!file.exists() || !file.isFile) {
                return JSONObject().put("ok", false).put("error", "فایل APK پیدا نشد: $apkPath").toString()
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            JSONObject()
                .put("ok", true)
                .put("path", file.absolutePath)
                .put("note", "صفحه نصب سیستم اندروید باز شد. روی دستگاه‌های غیروت باید دکمه Install توسط کاربر تأیید شود.")
                .toString()
        } catch (e: Throwable) {
            JSONObject().put("ok", false).put("error", e.message ?: "install_apk_failed").toString()
        }
    }

    fun sendSmsJson(phone: String, message: String): String {
        return try {
            if (phone.isBlank() || message.isBlank()) {
                return JSONObject().put("ok", false).put("error", "شماره و متن پیامک نباید خالی باشند.").toString()
            }
            val smsManager: SmsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            }
            val parts = smsManager.divideMessage(message)
            smsManager.sendMultipartTextMessage(phone.trim(), null, parts, null, null)
            JSONObject().put("ok", true).put("to", phone.trim()).put("parts", parts.size).toString()
        } catch (e: Throwable) {
            JSONObject().put("ok", false).put("error", e.message ?: "send_sms_failed").toString()
        }
    }

    fun listSmsInboxJson(limit: Int): String {
        return try {
            val arr = JSONArray()
            val cur = context.contentResolver.query(
                Uri.parse("content://sms/inbox"),
                arrayOf("_id", "address", "body", "date"),
                null,
                null,
                "date DESC"
            )
            cur?.use {
                val max = limit.coerceIn(1, 50)
                while (it.moveToNext() && arr.length() < max) {
                    val tsMs = it.getLong(3)
                    val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(tsMs))
                    arr.put(
                        JSONObject()
                            .put("from", it.getString(1) ?: "")
                            .put("body", (it.getString(2) ?: "").take(500))
                            .put("time", dateStr)
                    )
                }
            }
            JSONObject().put("ok", true).put("messages", arr).toString()
        } catch (e: Throwable) {
            JSONObject().put("ok", false).put("error", e.message ?: "read_sms_failed").toString()
        }
    }

    fun listRecentReceivedSmsJson(limit: Int): String = SmsReceiver.getRecentJson(limit)

    fun popPendingSmsForHubJson(): String = SmsReceiver.popPendingForHubJson()

    fun callPhoneJson(phone: String, speakerphone: Boolean, speakText: String): String {
        return try {
            if (phone.isBlank()) {
                return JSONObject().put("ok", false).put("error", "شماره تلفن خالی است.").toString()
            }
            val callIntent = Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(phone.trim()))).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(callIntent)
            if (speakerphone) {
                Handler(Looper.getMainLooper()).postDelayed({
                    setSpeakerphone(true)
                }, 1500L)
            }
            if (speakText.isNotBlank()) {
                Handler(Looper.getMainLooper()).postDelayed({
                    speakText(speakText, "fa-IR")
                }, 3500L)
            }
            JSONObject()
                .put("ok", true)
                .put("phone", phone.trim())
                .put("speakerphone_requested", speakerphone)
                .put("speak_scheduled", speakText.isNotBlank())
                .put("note", "در اندروید غیروت، سیستم‌عامل تزریق دیجیتال صدای TTS مستقیم به خط صوتی تماس را مسدود می‌کند؛ پخش از اسپیکرفون کنار میکروفون انجام می‌شود.")
                .toString()
        } catch (e: Throwable) {
            JSONObject().put("ok", false).put("error", e.message ?: "call_failed").toString()
        }
    }

    fun setSpeakerphone(enabled: Boolean): Boolean {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = enabled
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun answerCallJson(): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return JSONObject().put("ok", false).put("error", "پاسخ خودکار به تماس نیازمند اندروید ۸+ است.").toString()
        }
        return try {
            val tm = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            tm.acceptRingingCall()
            JSONObject().put("ok", true).toString()
        } catch (e: Throwable) {
            JSONObject().put("ok", false).put("error", e.message ?: "answer_call_failed").toString()
        }
    }

    fun endCallJson(): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return JSONObject().put("ok", false).put("error", "قطع تماس برنامه‌ای نیازمند اندروید ۹+ است.").toString()
        }
        return try {
            val tm = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            @Suppress("DEPRECATION")
            val ok = tm.endCall()
            JSONObject().put("ok", ok).toString()
        } catch (e: Throwable) {
            JSONObject().put("ok", false).put("error", e.message ?: "end_call_failed").toString()
        }
    }

    fun callStateJson(): String {
        return try {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            @Suppress("DEPRECATION")
            val st = when (tm.callState) {
                TelephonyManager.CALL_STATE_RINGING -> "RINGING"
                TelephonyManager.CALL_STATE_OFFHOOK -> "OFFHOOK"
                else -> "IDLE"
            }
            JSONObject().put("ok", true).put("state", st).toString()
        } catch (e: Throwable) {
            JSONObject().put("ok", false).put("error", e.message ?: "call_state_failed").toString()
        }
    }

    fun speakText(text: String, lang: String = "fa-IR"): String {
        val tts = ensureTtsReady(lang) ?: return JSONObject()
            .put("ok", false)
            .put("error", "موتور TextToSpeech روی گوشی آماده نیست.")
            .toString()
        return try {
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "swarm_tts_${System.currentTimeMillis()}")
            JSONObject().put("ok", true).put("spoken_len", text.length).toString()
        } catch (e: Throwable) {
            JSONObject().put("ok", false).put("error", e.message ?: "tts_failed").toString()
        }
    }

    // ---------------- Camera2 Photo Capture & Flashlight Torch (v3.4) ----------------

    fun setTorchJson(state: String): String {
        val enable = state.trim().lowercase() in setOf("on", "true", "1", "enable")
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            var targetId: String? = null
            for (id in cm.cameraIdList) {
                val chars = cm.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                if (hasFlash) {
                    targetId = id
                    break
                }
            }
            if (targetId == null) {
                return JSONObject().put("ok", false).put("error", "فلش دوربین روی این دستگاه یافت نشد.").toString()
            }
            cm.setTorchMode(targetId, enable)
            JSONObject().put("ok", true).put("torch", if (enable) "on" else "off").put("camera_id", targetId).toString()
        } catch (e: Throwable) {
            JSONObject().put("ok", false).put("error", e.message ?: "torch_failed").toString()
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun takeCameraPhotoJson(outputPath: String, lensFacing: String): String {
        if (!hasPerm(Manifest.permission.CAMERA)) {
            return JSONObject().put("ok", false).put("error", "مجوز دوربین (CAMERA) داده نشده است؛ از دکمه «اعطای تمام مجوزها» در صفحه اصلی فعالش کنید.").toString()
        }
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val wantFront = lensFacing.trim().lowercase() in setOf("front", "selfie", "جلو", "سلفی")
        val targetFacing = if (wantFront) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK

        var chosenId: String? = null
        var imgWidth = 1280
        var imgHeight = 720
        try {
            for (id in cm.cameraIdList) {
                val chars = cm.getCameraCharacteristics(id)
                if (chars.get(CameraCharacteristics.LENS_FACING) == targetFacing) {
                    chosenId = id
                    val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                    val sizes = map?.getOutputSizes(ImageFormat.JPEG)
                    if (sizes != null && sizes.isNotEmpty()) {
                        val pick = sizes.firstOrNull { it.width in 800..1600 } ?: sizes[sizes.size / 2]
                        imgWidth = pick.width
                        imgHeight = pick.height
                    }
                    break
                }
            }
            if (chosenId == null && cm.cameraIdList.isNotEmpty()) {
                chosenId = cm.cameraIdList[0]
            }
        } catch (e: Throwable) {
            return JSONObject().put("ok", false).put("error", e.message ?: "camera_lookup_failed").toString()
        }
        if (chosenId == null) {
            return JSONObject().put("ok", false).put("error", "هیچ دوربینی روی دستگاه شناسایی نشد.").toString()
        }

        val done = CountDownLatch(1)
        val resultRef = AtomicReference<String>(
            JSONObject().put("ok", false).put("error", "زمان انتظار عکس‌برداری به پایان رسید (در اندروید جدید اگر برنامه در پس‌زمینه باشد ممکن است سیستم دسترسی دوربین را محدود کند).").toString()
        )
        val thread = HandlerThread("SwarmCameraThread").apply { start() }
        val handler = Handler(thread.looper)
        val reader = ImageReader.newInstance(imgWidth, imgHeight, ImageFormat.JPEG, 1)
        val openedCam = AtomicReference<CameraDevice?>(null)

        fun cleanup() {
            try { openedCam.get()?.close() } catch (_: Throwable) {}
            try { reader.close() } catch (_: Throwable) {}
            try { thread.quitSafely() } catch (_: Throwable) {}
            done.countDown()
        }

        reader.setOnImageAvailableListener({ r ->
            val img = r.acquireLatestImage()
            try {
                if (img != null && img.planes.isNotEmpty()) {
                    val buf = img.planes[0].buffer
                    val bytes = ByteArray(buf.remaining())
                    buf.get(bytes)
                    val outFile = File(outputPath)
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos -> fos.write(bytes) }
                    resultRef.set(
                        JSONObject()
                            .put("ok", true)
                            .put("path", outFile.absolutePath)
                            .put("bytes", outFile.length())
                            .put("width", imgWidth)
                            .put("height", imgHeight)
                            .put("lens", if (wantFront) "front" else "back")
                            .toString()
                    )
                } else {
                    resultRef.set(JSONObject().put("ok", false).put("error", "تصویر دوربین خالی بود.").toString())
                }
            } catch (e: Throwable) {
                resultRef.set(JSONObject().put("ok", false).put("error", e.message ?: "save_photo_failed").toString())
            } finally {
                try { img?.close() } catch (_: Throwable) {}
                cleanup()
            }
        }, handler)

        try {
            cm.openCamera(chosenId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    openedCam.set(camera)
                    try {
                        val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                            addTarget(reader.surface)
                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                            set(CaptureRequest.JPEG_QUALITY, 85.toByte())
                        }
                        camera.createCaptureSession(
                            listOf(reader.surface),
                            object : CameraCaptureSession.StateCallback() {
                                override fun onConfigured(session: CameraCaptureSession) {
                                    try {
                                        session.capture(
                                            req.build(),
                                            object : CameraCaptureSession.CaptureCallback() {
                                                override fun onCaptureCompleted(
                                                    s: CameraCaptureSession,
                                                    request: CaptureRequest,
                                                    result: TotalCaptureResult
                                                ) {
                                                    // Image saved in OnImageAvailableListener
                                                }
                                            },
                                            handler
                                        )
                                    } catch (e: Throwable) {
                                        resultRef.set(JSONObject().put("ok", false).put("error", e.message ?: "capture_failed").toString())
                                        cleanup()
                                    }
                                }
                                override fun onConfigureFailed(session: CameraCaptureSession) {
                                    resultRef.set(JSONObject().put("ok", false).put("error", "تنظیم نشست دوربین ناموفق بود.").toString())
                                    cleanup()
                                }
                            },
                            handler
                        )
                    } catch (e: Throwable) {
                        resultRef.set(JSONObject().put("ok", false).put("error", e.message ?: "session_error").toString())
                        cleanup()
                    }
                }
                override fun onDisconnected(camera: CameraDevice) {
                    resultRef.set(JSONObject().put("ok", false).put("error", "دوربین قطع شد.").toString())
                    cleanup()
                }
                override fun onError(camera: CameraDevice, error: Int) {
                    resultRef.set(JSONObject().put("ok", false).put("error", "خطای دوربین: code=$error").toString())
                    cleanup()
                }
            }, handler)
        } catch (e: Throwable) {
            resultRef.set(JSONObject().put("ok", false).put("error", e.message ?: "open_camera_failed").toString())
            cleanup()
        }

        done.await(12, TimeUnit.SECONDS)
        return resultRef.get()
    }

    // ---------------- Location, Contacts, Call Log, Calendar, Wi-Fi & Photos (v3.4) ----------------

    @SuppressLint("MissingPermission")
    fun getLocationJson(providerPref: String): String {
        if (!hasPerm(Manifest.permission.ACCESS_FINE_LOCATION) && !hasPerm(Manifest.permission.ACCESS_COARSE_LOCATION)) {
            return JSONObject().put("ok", false).put("error", "مجوز مکان (LOCATION) داده نشده است.").toString()
        }
        return try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val order = if (providerPref.trim().lowercase() == "gps") {
                listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            } else {
                listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            }
            var best: Location? = null
            for (p in order) {
                try {
                    val loc = lm.getLastKnownLocation(p)
                    if (loc != null && (best == null || loc.time > best.time)) {
                        best = loc
                    }
                } catch (_: Throwable) {}
            }
            if (best == null) {
                JSONObject().put("ok", false).put("error", "موقعیت مکانی اخیر در حافظه گوشی ثبت نشده است؛ GPS را روشن کنید.").toString()
            } else {
                JSONObject()
                    .put("ok", true)
                    .put("latitude", best.latitude)
                    .put("longitude", best.longitude)
                    .put("accuracy_m", best.accuracy)
                    .put("provider", best.provider ?: "")
                    .put("maps_url", "https://maps.google.com/?q=${best.latitude},${best.longitude}")
                    .toString()
            }
        } catch (e: Throwable) {
            JSONObject().put("ok", false).put("error", e.message ?: "location_failed").toString()
        }
    }

    fun listContactsJson(query: String, limit: Int): String {
        if (!hasPerm(Manifest.permission.READ_CONTACTS)) {
            return JSONObject().put("ok", false).put("error", "مجوز مخاطبین (READ_CONTACTS) داده نشده است.").toString()
        }
        return try {
            val q = query.trim().lowercase()
            val arr = JSONArray()
            val max = limit.coerceIn(1, 100)
            val cur = context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                null,
                null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
            )
            cur?.use {
                while (it.moveToNext() && arr.length() < max) {
                    val name = it.getString(0) ?: ""
                    val num = it.getString(1) ?: ""
                    if (q.isEmpty() || name.lowercase().contains(q) || num.contains(q)) {
                        arr.put(JSONObject().put("name", name).put("number", num))
                    }
                }
            }
            JSONObject().put("ok", true).put("count", arr.length()).put("contacts", arr).toString()
        } catch (e: Throwable) {
            JSONObject().put("ok", false).put("error", e.message ?: "contacts_failed").toString()
        }
    }

    @SuppressLint("MissingPermission")
    fun listCallLogJson(limit: Int): String {
        if (!hasPerm(Manifest.permission.READ_CALL_LOG)) {
            return JSONObject().put("ok", false).put("error", "مجوز تاریخچه تماس (READ_CALL_LOG) داده نشده است.").toString()
        }
        return try {
            val arr = JSONArray()
            val max = limit.coerceIn(1, 50)
            val cur = context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION),
                null,
                null,
                CallLog.Calls.DATE + " DESC"
            )
            cur?.use {
                val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                while (it.moveToNext() && arr.length() < max) {
                    val tStr = when (it.getInt(2)) {
                        CallLog.Calls.INCOMING_TYPE -> "INCOMING"
                        CallLog.Calls.OUTGOING_TYPE -> "OUTGOING"
                        CallLog.Calls.MISSED_TYPE -> "MISSED"
                        else -> "OTHER"
                    }
                    arr.put(
                        JSONObject()
                            .put("number", it.getString(0) ?: "")
                            .put("name", it.getString(1) ?: "")
                            .put("type", tStr)
                            .put("time", sdf.format(Date(it.getLong(3))))
                            .put("duration_sec", it.getLong(4))
                    )
                }
            }
            JSONObject().put("ok", true).put("calls", arr).toString()
        } catch (e: Throwable) {
            JSONObject().put("ok", false).put("error", e.message ?: "call_log_failed").toString()
        }
    }

    fun listCalendarEventsJson(limit: Int): String {
        if (!hasPerm(Manifest.permission.READ_CALENDAR)) {
            return JSONObject().put("ok", false).put("error", "مجوز تقویم (READ_CALENDAR) داده نشده است.").toString()
        }
        return try {
            val arr = JSONArray()
            val max = limit.coerceIn(1, 50)
            val nowMs = System.currentTimeMillis() - 86400_000L
            val cur = context.contentResolver.query(
                CalendarContract.Events.CONTENT_URI,
                arrayOf(CalendarContract.Events.TITLE, CalendarContract.Events.DTSTART, CalendarContract.Events.DTEND, CalendarContract.Events.EVENT_LOCATION),
                "${CalendarContract.Events.DTSTART} >= ?",
                arrayOf(nowMs.toString()),
                CalendarContract.Events.DTSTART + " ASC"
            )
            cur?.use {
                val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                while (it.moveToNext() && arr.length() < max) {
                    arr.put(
                        JSONObject()
                            .put("title", it.getString(0) ?: "")
                            .put("start", sdf.format(Date(it.getLong(1))))
                            .put("end", if (it.getLong(2) > 0) sdf.format(Date(it.getLong(2))) else "")
                            .put("location", it.getString(3) ?: "")
                    )
                }
            }
            JSONObject().put("ok", true).put("events", arr).toString()
        } catch (e: Throwable) {
            JSONObject().put("ok", false).put("error", e.message ?: "calendar_failed").toString()
        }
    }

    @Suppress("DEPRECATION")
    fun getWifiInfoJson(): String {
        return try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val info = wm.connectionInfo
            JSONObject()
                .put("ok", true)
                .put("wifi_enabled", wm.isWifiEnabled)
                .put("ssid", info?.ssid ?: "")
                .put("rssi_dbm", info?.rssi ?: 0)
                .put("link_speed_mbps", info?.linkSpeed ?: 0)
                .toString()
        } catch (e: Throwable) {
            JSONObject().put("ok", false).put("error", e.message ?: "wifi_failed").toString()
        }
    }

    fun listPhotosJson(limit: Int): String {
        val hasImg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasPerm(Manifest.permission.READ_MEDIA_IMAGES) || hasPerm(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        } else {
            hasPerm(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        if (!hasImg) {
            return JSONObject().put("ok", false).put("error", "مجوز تصاویر/رسانه داده نشده است.").toString()
        }
        return try {
            val arr = JSONArray()
            val max = limit.coerceIn(1, 50)
            @Suppress("DEPRECATION")
            val cur = context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.DATA, MediaStore.Images.Media.SIZE, MediaStore.Images.Media.DATE_ADDED),
                null,
                null,
                MediaStore.Images.Media.DATE_ADDED + " DESC"
            )
            cur?.use {
                val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                while (it.moveToNext() && arr.length() < max) {
                    arr.put(
                        JSONObject()
                            .put("name", it.getString(0) ?: "")
                            .put("path", it.getString(1) ?: "")
                            .put("size_bytes", it.getLong(2))
                            .put("date", sdf.format(Date(it.getLong(3) * 1000L)))
                    )
                }
            }
            JSONObject().put("ok", true).put("photos", arr).toString()
        } catch (e: Throwable) {
            JSONObject().put("ok", false).put("error", e.message ?: "photos_failed").toString()
        }
    }
}
