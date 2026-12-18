package ir.zpir.swarmagent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class SwarmAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: SwarmAccessibilityService? = null
            private set

        fun isEnabled(): Boolean = instance != null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        AgentStateStore.appendLog("INFO", "AccessibilityService connected (Tap/Swipe/Dump/Screenshot ready).")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    }

    override fun onInterrupt() {
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    fun dispatchTap(x: Float, y: Float, durationMs: Long = 80L): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(40L, 5000L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val done = CountDownLatch(1)
        val ok = AtomicBoolean(false)
        val started = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    ok.set(true)
                    done.countDown()
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    ok.set(false)
                    done.countDown()
                }
            },
            null
        )
        if (!started) return false
        done.await(durationMs + 2000L, TimeUnit.MILLISECONDS)
        return ok.get()
    }

    fun dispatchSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 350L): Boolean {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(80L, 5000L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val done = CountDownLatch(1)
        val ok = AtomicBoolean(false)
        val started = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    ok.set(true)
                    done.countDown()
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    ok.set(false)
                    done.countDown()
                }
            },
            null
        )
        if (!started) return false
        done.await(durationMs + 2500L, TimeUnit.MILLISECONDS)
        return ok.get()
    }

    fun performSystemAction(action: String): Boolean {
        val code = when (action.trim().lowercase()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents", "recent" -> GLOBAL_ACTION_RECENTS
            "notifications", "notification" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            "power_dialog" -> GLOBAL_ACTION_POWER_DIALOG
            "lock_screen" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_LOCK_SCREEN else return false
            "screenshot" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_TAKE_SCREENSHOT else return false
            else -> return false
        }
        return performGlobalAction(code)
    }

    fun dumpScreenJson(maxNodes: Int = 140): String {
        val root = rootInActiveWindow ?: return JSONObject()
            .put("ok", false)
            .put("error", "پنجره فعال قابل خواندن نیست.")
            .toString()

        val nodes = JSONArray()
        val activePkg = root.packageName?.toString() ?: ""

        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 18 || nodes.length() >= maxNodes) return
            val txt = node.text?.toString()?.trim() ?: ""
            val desc = node.contentDescription?.toString()?.trim() ?: ""
            val vid = node.viewIdResourceName?.toString() ?: ""
            val interesting = txt.isNotEmpty() || desc.isNotEmpty() || node.isClickable || node.isEditable || node.isScrollable
            if (interesting) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val obj = JSONObject()
                if (txt.isNotEmpty()) obj.put("text", txt.take(180))
                if (desc.isNotEmpty()) obj.put("desc", desc.take(180))
                if (vid.isNotEmpty()) obj.put("id", vid)
                obj.put("cls", node.className?.toString()?.substringAfterLast('.') ?: "")
                obj.put("x", rect.centerX())
                obj.put("y", rect.centerY())
                obj.put("w", rect.width())
                obj.put("h", rect.height())
                if (node.isClickable) obj.put("clickable", true)
                if (node.isEditable) obj.put("editable", true)
                if (node.isScrollable) obj.put("scrollable", true)
                nodes.put(obj)
            }
            for (i in 0 until node.childCount) {
                walk(node.getChild(i), depth + 1)
                if (nodes.length() >= maxNodes) break
            }
        }

        walk(root, 0)
        return JSONObject()
            .put("ok", true)
            .put("package", activePkg)
            .put("count", nodes.length())
            .put("nodes", nodes)
            .toString()
    }

    fun clickByText(query: String, exact: Boolean = false): String {
        val root = rootInActiveWindow ?: return JSONObject()
            .put("ok", false)
            .put("error", "پنجره فعال در دسترس نیست.")
            .toString()
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) {
            return JSONObject().put("ok", false).put("error", "متن جستجو خالی است.").toString()
        }

        fun matches(node: AccessibilityNodeInfo): Boolean {
            val t = node.text?.toString()?.trim()?.lowercase() ?: ""
            val d = node.contentDescription?.toString()?.trim()?.lowercase() ?: ""
            val v = node.viewIdResourceName?.toString()?.trim()?.lowercase() ?: ""
            return if (exact) (t == needle || d == needle || v == needle)
            else (t.contains(needle) || d.contains(needle) || v.endsWith(needle))
        }

        fun find(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
            if (node == null || depth > 18) return null
            if (matches(node)) return node
            for (i in 0 until node.childCount) {
                val res = find(node.getChild(i), depth + 1)
                if (res != null) return res
            }
            return null
        }

        val target = find(root, 0) ?: return JSONObject()
            .put("ok", false)
            .put("error", "المان «$query» روی صفحه پیدا نشد.")
            .toString()

        var cur: AccessibilityNodeInfo? = target
        var clicks = 0
        while (cur != null && clicks < 6) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return JSONObject().put("ok", true).put("clicked", query).put("method", "node_click").toString()
            }
            cur = cur.parent
            clicks++
        }
        val r = Rect()
        target.getBoundsInScreen(r)
        val tapped = dispatchTap(r.centerX().toFloat(), r.centerY().toFloat(), 80L)
        return JSONObject()
            .put("ok", tapped)
            .put("clicked", query)
            .put("method", "gesture_tap")
            .put("x", r.centerX())
            .put("y", r.centerY())
            .toString()
    }

    fun typeText(newText: String, targetHint: String = ""): String {
        val root = rootInActiveWindow ?: return JSONObject()
            .put("ok", false)
            .put("error", "پنجره فعال در دسترس نیست.")
            .toString()
        val hint = targetHint.trim().lowercase()

        fun findEditable(node: AccessibilityNodeInfo?, depth: Int, matchHint: Boolean): AccessibilityNodeInfo? {
            if (node == null || depth > 18) return null
            val cls = node.className?.toString()?.lowercase() ?: ""
            val isEdit = node.isEditable || cls.contains("edittext")
            if (isEdit) {
                if (!matchHint || hint.isEmpty()) return node
                val t = node.text?.toString()?.lowercase() ?: ""
                val d = node.contentDescription?.toString()?.lowercase() ?: ""
                val v = node.viewIdResourceName?.toString()?.lowercase() ?: ""
                if (t.contains(hint) || d.contains(hint) || v.contains(hint)) return node
            }
            for (i in 0 until node.childCount) {
                val res = findEditable(node.getChild(i), depth + 1, matchHint)
                if (res != null) return res
            }
            return null
        }

        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val node = if (hint.isNotEmpty()) {
            findEditable(root, 0, true) ?: findEditable(root, 0, false)
        } else {
            focused ?: findEditable(root, 0, false)
        } ?: return JSONObject().put("ok", false).put("error", "فیلد متنی قابل ویرایش روی صفحه پیدا نشد.").toString()

        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText)
        }
        val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        return JSONObject().put("ok", ok).put("typed_len", newText.length).toString()
    }

    fun captureScreenshotToFile(outputPath: String): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return JSONObject()
                .put("ok", false)
                .put("error", "گرفتن اسکرین‌شات مستقیم از AccessibilityService روی اندروید ۱۱+ (API 30) پشتیبانی می‌شود. روی اندروید ۷ تا ۱۰ از android_accessibility_dump برای خواندن ساختار و متن صفحه استفاده کنید.")
                .toString()
        }
        return Api30ScreenshotHelper.capture(this, outputPath)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private object Api30ScreenshotHelper {
        fun capture(service: AccessibilityService, outputPath: String): String {
            val done = CountDownLatch(1)
            val resultRef = AtomicReference<String>(
                JSONObject().put("ok", false).put("error", "زمان انتظار اسکرین‌شات به پایان رسید.").toString()
            )
            service.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                service.mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        var hwBmp: Bitmap? = null
                        var softBmp: Bitmap? = null
                        val hb = screenshot.hardwareBuffer
                        try {
                            hwBmp = Bitmap.wrapHardwareBuffer(hb, screenshot.colorSpace)
                            softBmp = hwBmp?.copy(Bitmap.Config.ARGB_8888, false)
                            if (softBmp == null) {
                                resultRef.set(JSONObject().put("ok", false).put("error", "تبدیل تصویر اسکرین‌شات ناموفق بود.").toString())
                                return
                            }
                            val target = File(outputPath)
                            target.parentFile?.mkdirs()
                            FileOutputStream(target).use { fos ->
                                softBmp.compress(Bitmap.CompressFormat.PNG, 90, fos)
                            }
                            resultRef.set(
                                JSONObject()
                                    .put("ok", true)
                                    .put("path", target.absolutePath)
                                    .put("bytes", target.length())
                                    .put("width", softBmp.width)
                                    .put("height", softBmp.height)
                                    .toString()
                            )
                        } catch (e: Throwable) {
                            resultRef.set(JSONObject().put("ok", false).put("error", e.message ?: "screenshot_io_error").toString())
                        } finally {
                            try { hb.close() } catch (_: Throwable) {}
                            softBmp?.recycle()
                            hwBmp?.recycle()
                            done.countDown()
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        resultRef.set(
                            JSONObject().put("ok", false).put("error", "takeScreenshot failed with errorCode=$errorCode").toString()
                        )
                        done.countDown()
                    }
                }
            )
            done.await(10, TimeUnit.SECONDS)
            return resultRef.get()
        }
    }
}
