package ir.zpir.swarmagent

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.os.Environment
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ProjectInfo(
    val id: String,
    val name: String,
    val description: String,
    val folderPath: String,
    val storageType: String,
    val createdAt: String,
    val updatedAt: String
) {
    fun inputCount(): Int {
        val d = File(folderPath, "input")
        return d.listFiles()?.count { it.isFile } ?: 0
    }

    fun outputCount(): Int {
        val d = File(folderPath, "output")
        return d.listFiles()?.count { it.isFile } ?: 0
    }
}

object ProjectManager {

    private const val COPYRIGHT_FOOTER = "\n---\n© 2026 Mostafa Abbasi | Phone: +989125123036 | Email: surveyigngg@gmail.com\n"

    private fun indexFile(context: Context): File {
        val dir = File(context.filesDir, "agent_runtime/projects")
        dir.mkdirs()
        return File(dir, "projects_index.json")
    }

    fun downloadsAgentRoot(): File {
        @Suppress("DEPRECATION")
        val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        return File(dl, "agent")
    }

    private fun canWriteDownloads(): Boolean {
        return try {
            val root = downloadsAgentRoot()
            if (!root.exists() && !root.mkdirs()) return false
            val probe = File(root, ".write_test")
            probe.writeText("ok", Charsets.UTF_8)
            val ok = probe.exists()
            probe.delete()
            ok
        } catch (_: Throwable) {
            false
        }
    }

    fun sanitizeFolderName(name: String): String {
        val badChars = Regex("""[\\/:*?"<>|\r\n\t]+""")
        val spaces = Regex("""\s+""")
        val cleaned = name.trim()
            .replace(badChars, "_")
            .replace(spaces, " ")
            .trim('.', ' ')
        return cleaned.ifEmpty { "project_${System.currentTimeMillis() / 1000L}" }.take(64)
    }

    private fun loadIndex(context: Context): JSONObject {
        val f = indexFile(context)
        if (!f.exists()) {
            return JSONObject().put("active_id", "").put("projects", JSONArray())
        }
        return try {
            JSONObject(f.readText(Charsets.UTF_8))
        } catch (_: Throwable) {
            JSONObject().put("active_id", "").put("projects", JSONArray())
        }
    }

    private fun saveIndex(context: Context, idx: JSONObject) {
        indexFile(context).writeText(idx.toString(2), Charsets.UTF_8)
    }

    fun getActiveId(context: Context): String = loadIndex(context).optString("active_id", "")

    fun setActiveProject(context: Context, id: String) {
        val idx = loadIndex(context)
        idx.put("active_id", id)
        saveIndex(context, idx)
    }

    fun listProjects(context: Context): List<ProjectInfo> {
        val idx = loadIndex(context)
        val arr = idx.optJSONArray("projects") ?: return emptyList()
        val out = mutableListOf<ProjectInfo>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                ProjectInfo(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    description = o.optString("description"),
                    folderPath = o.optString("folder_path"),
                    storageType = o.optString("storage_type", "downloads"),
                    createdAt = o.optString("created_at"),
                    updatedAt = o.optString("updated_at")
                )
            )
        }
        return out
    }

    fun getActiveProject(context: Context): ProjectInfo? {
        val aid = getActiveId(context)
        if (aid.isBlank()) return null
        return listProjects(context).firstOrNull { it.id == aid }
    }

    fun createProject(context: Context, rawName: String, description: String): Pair<ProjectInfo, String> {
        val displayName = rawName.trim().ifEmpty { "پروژه جدید" }
        val safeName = sanitizeFolderName(displayName)
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

        val usingDownloads = canWriteDownloads()
        val baseDir = if (usingDownloads) {
            File(downloadsAgentRoot(), safeName)
        } else {
            File(context.filesDir, "agent_runtime/projects/$safeName")
        }
        val inputDir = File(baseDir, "input")
        val outputDir = File(baseDir, "output")
        baseDir.mkdirs()
        inputDir.mkdirs()
        outputDir.mkdirs()

        val memFile = File(baseDir, "PROJECT_MEMORY.md")
        if (!memFile.exists()) {
            val content = buildString {
                append("# فایل یادآوری کامل پروژه: $displayName\n\n")
                append("- **نام پوشه:** `$safeName`\n")
                append("- **مسیر اصلی:** `${baseDir.absolutePath}`\n")
                append("- **تاریخ شروع:** $now\n")
                append("- **هدف / شرح پروژه:** ${description.trim().ifEmpty { "توضیح اولیه ثبت نشده است." }}\n\n")
                append("## ساختار پوشه‌ها\n")
                append("- `input/` — داده‌ها و فایل‌های ورودی این پروژه\n")
                append("- `output/` — نتایج، گزارش‌ها و خروجی‌های ایجنت برای این پروژه\n\n")
                append("## دستورالعمل ایزوله‌سازی برای ایجنت\n")
                append("1. پیش از هر اقدام، محتوای همین فایل و لیست فایل‌های پوشه `input/` را بررسی کن.\n")
                append("2. تمام خروجی‌ها و فایل‌های نتیجه را فقط در پوشه `output/` همین پروژه ذخیره کن.\n")
                append("3. اطلاعات این پروژه را با هیچ پروژه دیگری ترکیب نکن.\n\n")
                append("## تاریخچه و گزارش‌های پروژه\n")
                append("- **[$now] شروع پروژه:** پوشه‌های پروژه، `input` و `output` ایجاد شدند.\n")
                append(COPYRIGHT_FOOTER)
            }
            memFile.writeText(content, Charsets.UTF_8)
        }

        val id = "prj_${System.currentTimeMillis()}"
        val storageType = if (usingDownloads) "downloads" else "internal_fallback"
        val info = ProjectInfo(id, displayName, description.trim(), baseDir.absolutePath, storageType, now, now)

        val idx = loadIndex(context)
        val arr = idx.optJSONArray("projects") ?: JSONArray()
        val obj = JSONObject()
            .put("id", info.id)
            .put("name", info.name)
            .put("description", info.description)
            .put("folder_path", info.folderPath)
            .put("storage_type", info.storageType)
            .put("created_at", info.createdAt)
            .put("updated_at", info.updatedAt)
        arr.put(obj)
        idx.put("projects", arr)
        idx.put("active_id", info.id)
        saveIndex(context, idx)

        val note = if (usingDownloads) {
            "✅ پروژه در مسیر Download/agent/$safeName ساخته شد (همراه با PROJECT_MEMORY.md، input و output)."
        } else {
            "⚠️ مجوز «همه فایل‌ها» هنوز فعال نیست؛ پروژه موقتاً در حافظه داخلی ساخته شد. پس از دادن مجوز روی «اسکن Download/agent» بزنید."
        }
        return info to note
    }

    fun scanDownloadsAgentFolders(context: Context): Int {
        if (!canWriteDownloads()) return -1
        val root = downloadsAgentRoot()
        val dirs = root.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") } ?: return 0
        val idx = loadIndex(context)
        val arr = idx.optJSONArray("projects") ?: JSONArray()
        val existingPaths = mutableSetOf<String>()
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.optString("folder_path")?.let { existingPaths.add(it) }
        }
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        var added = 0
        for (d in dirs) {
            File(d, "input").mkdirs()
            File(d, "output").mkdirs()
            val mem = File(d, "PROJECT_MEMORY.md")
            if (!mem.exists()) {
                mem.writeText("# فایل یادآوری پروژه: ${d.name}\n\n- **مسیر:** `${d.absolutePath}`\n- **واردشده در:** $now\n$COPYRIGHT_FOOTER", Charsets.UTF_8)
            }
            if (!existingPaths.contains(d.absolutePath)) {
                arr.put(
                    JSONObject()
                        .put("id", "prj_${System.currentTimeMillis()}_$added")
                        .put("name", d.name)
                        .put("description", "وارد شده از پوشه Download/agent")
                        .put("folder_path", d.absolutePath)
                        .put("storage_type", "downloads")
                        .put("created_at", now)
                        .put("updated_at", now)
                )
                added++
            }
        }
        idx.put("projects", arr)
        saveIndex(context, idx)
        return added
    }

    fun readMemory(proj: ProjectInfo): String {
        val f = File(proj.folderPath, "PROJECT_MEMORY.md")
        return if (f.exists()) f.readText(Charsets.UTF_8) else ""
    }

    fun saveMemory(proj: ProjectInfo, text: String) {
        val f = File(proj.folderPath, "PROJECT_MEMORY.md")
        f.parentFile?.mkdirs()
        f.writeText(text, Charsets.UTF_8)
    }

    fun removeFromList(context: Context, id: String) {
        val idx = loadIndex(context)
        val arr = idx.optJSONArray("projects") ?: return
        val next = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id") != id) next.put(o)
        }
        idx.put("projects", next)
        if (idx.optString("active_id") == id) idx.put("active_id", "")
        saveIndex(context, idx)
    }

    fun resolveInputDir(context: Context, activeProj: ProjectInfo?): File {
        if (activeProj != null) {
            return File(activeProj.folderPath, "input").apply { mkdirs() }
        }
        val base = if (canWriteDownloads()) {
            File(downloadsAgentRoot(), "عمومی/input")
        } else {
            File(context.filesDir, "agent_runtime/workspace/input")
        }
        base.mkdirs()
        return base
    }

    private fun uniqueFile(dir: File, rawFileName: String): File {
        val safe = sanitizeFolderName(rawFileName).ifEmpty { "file_${System.currentTimeMillis()}" }
        var target = File(dir, safe)
        if (!target.exists()) return target
        val dot = safe.lastIndexOf('.')
        val stem = if (dot > 0) safe.substring(0, dot) else safe
        val ext = if (dot > 0) safe.substring(dot) else ""
        val stamp = SimpleDateFormat("HHmmss", Locale.US).format(Date())
        target = File(dir, "${stem}_${stamp}$ext")
        return target
    }

    fun getDisplayName(context: Context, uri: Uri): String {
        var name: String? = null
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0)
            }
        } catch (_: Throwable) {
        }
        if (name.isNullOrBlank()) {
            name = uri.lastPathSegment?.substringAfterLast('/') ?: "attachment_${System.currentTimeMillis()}"
        }
        return name ?: "attachment_${System.currentTimeMillis()}"
    }

    fun copyUriToInput(context: Context, uri: Uri, activeProj: ProjectInfo?): File {
        val dir = resolveInputDir(context, activeProj)
        val rawName = getDisplayName(context, uri)
        val dest = uniqueFile(dir, rawName)
        context.contentResolver.openInputStream(uri)?.use { inp ->
            dest.outputStream().use { out -> inp.copyTo(out) }
        } ?: throw IllegalStateException("امکان خواندن فایل انتخاب‌شده وجود ندارد.")
        return dest
    }

    fun copyFileToInput(context: Context, sourceFile: File, activeProj: ProjectInfo?, preferredName: String): File {
        val dir = resolveInputDir(context, activeProj)
        val dest = uniqueFile(dir, preferredName)
        sourceFile.inputStream().use { inp ->
            dest.outputStream().use { out -> inp.copyTo(out) }
        }
        return dest
    }
}
