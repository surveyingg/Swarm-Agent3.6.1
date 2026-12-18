package ir.zpir.swarmagent

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.FileProvider
import org.json.JSONArray
import android.text.method.ScrollingMovementMethod
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.chaquo.python.Python
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.switchmaterial.SwitchMaterial
import org.json.JSONObject
import java.io.File

class MainActivity : AppCompatActivity() {

    private data class LlmPresetItem(
        val key: String,
        val label: String,
        val defaultModel: String,
        val defaultBaseUrl: String
    )

    private val llmPresets = listOf(
        LlmPresetItem("gemini", "Google Gemini", "gemini-3.5-flash-lite", ""),
        LlmPresetItem("openai", "OpenAI (ChatGPT)", "gpt-4o-mini", "https://api.openai.com/v1"),
        LlmPresetItem("anthropic", "Anthropic (Claude)", "claude-3-5-haiku-latest", "https://api.anthropic.com/v1"),
        LlmPresetItem("openrouter", "OpenRouter", "google/gemini-2.0-flash-001", "https://openrouter.ai/api/v1"),
        LlmPresetItem("deepseek", "DeepSeek", "deepseek-chat", "https://api.deepseek.com/v1"),
        LlmPresetItem("groq", "Groq", "llama-3.3-70b-versatile", "https://api.groq.com/openai/v1"),
        LlmPresetItem("mistral", "Mistral AI", "mistral-small-latest", "https://api.mistral.ai/v1"),
        LlmPresetItem("xai", "xAI (Grok)", "grok-2-latest", "https://api.x.ai/v1"),
        LlmPresetItem("ollama", "Ollama (محلی)", "qwen2.5:7b", "http://127.0.0.1:11434/v1"),
        LlmPresetItem("jan", "Jan (محلی)", "Qwen3_8-2B-Q4_K_M", "http://127.0.0.1:1337/v1"),
        LlmPresetItem("custom", "سفارشی (OpenAI-Compatible)", "model-name", "https://api.example.com/v1")
    )

    private lateinit var layoutOnboarding: View
    private lateinit var layoutMainApp: View
    private lateinit var bottomNav: BottomNavigationView
    private lateinit var tabProjects: View
    private lateinit var tabChat: View
    private lateinit var tabStatus: View
    private lateinit var tabSettings: View
    private lateinit var txtHeaderStatus: TextView

    private lateinit var edtOnbHubUrl: EditText
    private lateinit var edtOnbAgentUid: EditText
    private lateinit var edtOnbSecretKey: EditText
    private lateinit var spnOnbProvider: Spinner
    private lateinit var edtOnbApiKey: EditText

    private lateinit var txtActiveProjectBanner: TextView
    private lateinit var edtProjectName: EditText
    private lateinit var edtProjectDesc: EditText
    private lateinit var edtProjectCommand: EditText
    private lateinit var txtProjectOutput: TextView
    private lateinit var projectsListContainer: LinearLayout
    private lateinit var barProjectAttachment: View
    private lateinit var txtProjectAttachment: TextView

    private lateinit var txtChatProjectBadge: TextView
    private lateinit var scrollChat: ScrollView
    private lateinit var chatMessagesContainer: LinearLayout
    private lateinit var txtVoiceStatus: TextView
    private lateinit var edtChatInput: EditText
    private lateinit var btnVoiceSpeech: Button
    private lateinit var btnVoiceRecordAudio: Button
    private lateinit var barChatAttachment: View
    private lateinit var txtChatAttachment: TextView
    private lateinit var switchVoiceReply: SwitchMaterial
    private lateinit var switchContinuousVoice: SwitchMaterial

    private lateinit var txtStatusBadge: TextView
    private lateinit var txtSkillsCount: TextView
    private lateinit var txtStatusDetail: TextView
    private lateinit var txtSkillsList: TextView
    private lateinit var txtLogs: TextView

    private lateinit var edtHubUrl: EditText
    private lateinit var edtAgentUid: EditText
    private lateinit var txtSecretStatus: TextView
    private lateinit var edtSecretKey: EditText
    private lateinit var switchAutoBoot: SwitchMaterial
    private lateinit var switchForwardSms: SwitchMaterial
    private lateinit var spnLlmPreset: Spinner
    private lateinit var edtLlmModel: EditText
    private lateinit var edtLlmBaseUrl: EditText
    private lateinit var edtLlmApiKey: EditText
    private lateinit var providersListContainer: LinearLayout
    private lateinit var txtConnectorsStatus: TextView
    private lateinit var edtTgToken: EditText
    private lateinit var edtTgChatId: EditText
    private lateinit var edtIgToken: EditText
    private lateinit var edtIgUserId: EditText
    private lateinit var edtYtKey: EditText
    private lateinit var edtYtChannelId: EditText
    private lateinit var txtPermStatus: TextView

    private lateinit var voicePlayer: VoicePlayerHelper
    private var mediaRecorder: MediaRecorder? = null
    private var recordedAudioFile: File? = null
    @Volatile private var isRecordingAudio = false
    private var speechRecognizer: SpeechRecognizer? = null
    @Volatile private var isSpeechDictating = false
    private val speechAccumulated = StringBuilder()

    private val projectAttachments = mutableListOf<File>()
    private val chatAttachments = mutableListOf<File>()
    private var pendingAttachForChat = false
    private var pendingCameraTempFile: File? = null

    private val runtimeDir: File
        get() = File(filesDir, "agent_runtime").apply { mkdirs() }

    private val configFile: File
        get() = File(runtimeDir, "config.json")

    private val stateListener: () -> Unit = {
        runOnUiThread { refreshStatusAndLogs() }
    }

    private val importConfigLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri == null) return@registerForActivityResult
            try {
                val raw = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                    ?: throw IllegalStateException("فایل خالی است.")
                val json = JSONObject(raw)
                if (!json.has("hub_url") || !json.has("agent_uid")) {
                    throw IllegalArgumentException("فایل انتخاب‌شده ساختار معتبر config.json ایجنت را ندارد.")
                }
                configFile.writeText(json.toString(2), Charsets.UTF_8)
                AgentStateStore.appendLog("INFO", "Imported config.json for ${json.optString("agent_uid")}")
                Toast.makeText(this, "✅ فایل config.json وارد شد.", Toast.LENGTH_SHORT).show()
                switchRootScreenBySetup()
                refreshSettingsFromPython()
            } catch (e: Throwable) {
                Toast.makeText(this, "خطا در ورود فایل: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }

    private val voiceInputLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK || result.data == null) return@registerForActivityResult
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val spoken = matches?.firstOrNull()?.trim() ?: ""
            if (spoken.isEmpty()) return@registerForActivityResult
            sendLiveChatMessage(spoken, fromVoice = true)
        }

    private val pickAttachmentLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri == null) return@registerForActivityResult
            handlePickedAttachmentUri(uri, forChat = pendingAttachForChat)
        }

    private val takePhotoLauncher =
        registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
            val tmp = pendingCameraTempFile
            pendingCameraTempFile = null
            if (!success || tmp == null || !tmp.exists() || tmp.length() == 0L) {
                try { tmp?.delete() } catch (_: Throwable) {}
                return@registerForActivityResult
            }
            handleCapturedCameraPhoto(tmp, forChat = pendingAttachForChat)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        applySavedTheme()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        voicePlayer = VoicePlayerHelper(this)
        bindAllViews()
        setupSpinners()
        setupNavigation()
        setupOnboardingListeners()
        setupProjectListeners()
        setupChatListeners()
        setupStatusListeners()
        setupSettingsAndPermListeners()

        requestNotificationPermissionIfNeeded()
        bootstrapRuntimeAndLoad()
    }

    private fun applySavedTheme() {
        val prefs = getSharedPreferences("swarm_prefs", Context.MODE_PRIVATE)
        val mode = prefs.getInt("theme_mode", AppCompatDelegate.MODE_NIGHT_YES)
        AppCompatDelegate.setDefaultNightMode(mode)
    }

    private fun setAppTheme(nightMode: Int) {
        val prefs = getSharedPreferences("swarm_prefs", Context.MODE_PRIVATE)
        if (prefs.getInt("theme_mode", AppCompatDelegate.MODE_NIGHT_YES) == nightMode) return
        prefs.edit().putInt("theme_mode", nightMode).apply()
        AppCompatDelegate.setDefaultNightMode(nightMode)
    }

    private fun toggleThemeQuick() {
        val prefs = getSharedPreferences("swarm_prefs", Context.MODE_PRIVATE)
        val cur = prefs.getInt("theme_mode", AppCompatDelegate.MODE_NIGHT_YES)
        val next = if (cur == AppCompatDelegate.MODE_NIGHT_YES) AppCompatDelegate.MODE_NIGHT_NO else AppCompatDelegate.MODE_NIGHT_YES
        setAppTheme(next)
    }

    private fun bindAllViews() {
        layoutOnboarding = findViewById(R.id.layoutOnboarding)
        layoutMainApp = findViewById(R.id.layoutMainApp)
        bottomNav = findViewById(R.id.bottomNav)
        tabProjects = findViewById(R.id.tabProjects)
        tabChat = findViewById(R.id.tabChat)
        tabStatus = findViewById(R.id.tabStatus)
        tabSettings = findViewById(R.id.tabSettings)
        txtHeaderStatus = findViewById(R.id.txtHeaderStatus)

        edtOnbHubUrl = findViewById(R.id.edtOnbHubUrl)
        edtOnbAgentUid = findViewById(R.id.edtOnbAgentUid)
        edtOnbSecretKey = findViewById(R.id.edtOnbSecretKey)
        spnOnbProvider = findViewById(R.id.spnOnbProvider)
        edtOnbApiKey = findViewById(R.id.edtOnbApiKey)

        txtActiveProjectBanner = findViewById(R.id.txtActiveProjectBanner)
        edtProjectName = findViewById(R.id.edtProjectName)
        edtProjectDesc = findViewById(R.id.edtProjectDesc)
        edtProjectCommand = findViewById(R.id.edtProjectCommand)
        txtProjectOutput = findViewById(R.id.txtProjectOutput)
        projectsListContainer = findViewById(R.id.projectsListContainer)
        barProjectAttachment = findViewById(R.id.barProjectAttachment)
        txtProjectAttachment = findViewById(R.id.txtProjectAttachment)

        txtChatProjectBadge = findViewById(R.id.txtChatProjectBadge)
        scrollChat = findViewById(R.id.scrollChat)
        chatMessagesContainer = findViewById(R.id.chatMessagesContainer)
        txtVoiceStatus = findViewById(R.id.txtVoiceStatus)
        edtChatInput = findViewById(R.id.edtChatInput)
        btnVoiceSpeech = findViewById(R.id.btnVoiceSpeech)
        btnVoiceRecordAudio = findViewById(R.id.btnVoiceRecordAudio)
        barChatAttachment = findViewById(R.id.barChatAttachment)
        txtChatAttachment = findViewById(R.id.txtChatAttachment)
        switchVoiceReply = findViewById(R.id.switchVoiceReply)
        switchContinuousVoice = findViewById(R.id.switchContinuousVoice)

        txtStatusBadge = findViewById(R.id.txtStatusBadge)
        txtSkillsCount = findViewById(R.id.txtSkillsCount)
        txtStatusDetail = findViewById(R.id.txtStatusDetail)
        txtSkillsList = findViewById(R.id.txtSkillsList)
        txtLogs = findViewById(R.id.txtLogs)
        txtLogs.movementMethod = ScrollingMovementMethod()

        edtHubUrl = findViewById(R.id.edtHubUrl)
        edtAgentUid = findViewById(R.id.edtAgentUid)
        txtSecretStatus = findViewById(R.id.txtSecretStatus)
        edtSecretKey = findViewById(R.id.edtSecretKey)
        switchAutoBoot = findViewById(R.id.switchAutoBoot)
        switchForwardSms = findViewById(R.id.switchForwardSms)
        spnLlmPreset = findViewById(R.id.spnLlmPreset)
        edtLlmModel = findViewById(R.id.edtLlmModel)
        edtLlmBaseUrl = findViewById(R.id.edtLlmBaseUrl)
        edtLlmApiKey = findViewById(R.id.edtLlmApiKey)
        providersListContainer = findViewById(R.id.providersListContainer)
        txtConnectorsStatus = findViewById(R.id.txtConnectorsStatus)
        edtTgToken = findViewById(R.id.edtTgToken)
        edtTgChatId = findViewById(R.id.edtTgChatId)
        edtIgToken = findViewById(R.id.edtIgToken)
        edtIgUserId = findViewById(R.id.edtIgUserId)
        edtYtKey = findViewById(R.id.edtYtKey)
        edtYtChannelId = findViewById(R.id.edtYtChannelId)
        txtPermStatus = findViewById(R.id.txtPermStatus)
    }

    private fun setupSpinners() {
        val labels = llmPresets.map { it.label }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        spnOnbProvider.adapter = adapter
        spnLlmPreset.adapter = adapter
        spnLlmPreset.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val p = llmPresets[position]
                edtLlmModel.setText(p.defaultModel)
                edtLlmBaseUrl.setText(p.defaultBaseUrl)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun setupNavigation() {
        bottomNav.setOnItemSelectedListener { item ->
            showTab(item.itemId)
            true
        }
        findViewById<Button>(R.id.btnQuickThemeToggle).setOnClickListener { toggleThemeQuick() }
    }

    private fun showTab(menuId: Int) {
        tabProjects.visibility = if (menuId == R.id.nav_projects) View.VISIBLE else View.GONE
        tabChat.visibility = if (menuId == R.id.nav_chat) View.VISIBLE else View.GONE
        tabStatus.visibility = if (menuId == R.id.nav_status) View.VISIBLE else View.GONE
        tabSettings.visibility = if (menuId == R.id.nav_settings) View.VISIBLE else View.GONE

        when (menuId) {
            R.id.nav_projects -> renderProjects()
            R.id.nav_chat -> updateChatHeader()
            R.id.nav_status -> {
                refreshStatusAndLogs()
                refreshSkillsFromPython()
            }
            R.id.nav_settings -> {
                refreshSettingsFromPython()
                refreshPermissionSummary()
            }
        }
    }

    private fun setupOnboardingListeners() {
        findViewById<Button>(R.id.btnOnbThemeToggle).setOnClickListener { toggleThemeQuick() }
        findViewById<Button>(R.id.btnCallSupport).setOnClickListener {
            try {
                startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:+989125123036")))
            } catch (_: Throwable) {
                Toast.makeText(this, "شماره پشتیبانی: +989125123036", Toast.LENGTH_LONG).show()
            }
        }
        findViewById<Button>(R.id.btnOnbImportConfig).setOnClickListener {
            importConfigLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        }
        findViewById<Button>(R.id.btnOnbSaveStart).setOnClickListener {
            val hub = edtOnbHubUrl.text.toString().trim().ifBlank { "https://aia.zpir.ir/hub/api.php" }
            val uid = edtOnbAgentUid.text.toString().trim()
            val sec = edtOnbSecretKey.text.toString().trim()
            val apiKey = edtOnbApiKey.text.toString().trim()
            val preset = llmPresets[spnOnbProvider.selectedItemPosition]

            if (uid.length < 2) {
                Toast.makeText(this, "شناسه یکتای دستگاه (agent_uid) را وارد کنید.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (sec.length < 32) {
                Toast.makeText(this, "کلید خصوصی ۶۴ کاراکتری معتبر نیست؛ با پشتیبانی تماس بگیرید.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            Thread {
                try {
                    val py = Python.getInstance()
                    val mod = py.getModule("apk_runner")
                    mod.callAttr("save_account_config", runtimeDir.absolutePath, hub, uid, sec)
                    if (apiKey.isNotEmpty() || preset.key in setOf("ollama", "jan")) {
                        mod.callAttr("upsert_llm_provider", runtimeDir.absolutePath, preset.key, preset.defaultModel, apiKey, preset.defaultBaseUrl)
                    }
                    runOnUiThread {
                        edtOnbSecretKey.setText("")
                        edtOnbApiKey.setText("")
                        Toast.makeText(this, "✅ فعال‌سازی با موفقیت انجام شد.", Toast.LENGTH_SHORT).show()
                        switchRootScreenBySetup()
                        refreshSettingsFromPython()
                    }
                } catch (e: Throwable) {
                    runOnUiThread {
                        Toast.makeText(this, "خطا در ذخیره‌سازی: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }
    }

    private fun setupProjectListeners() {
        findViewById<Button>(R.id.btnCreateProject).setOnClickListener {
            val name = edtProjectName.text.toString().trim()
            if (name.isEmpty()) {
                Toast.makeText(this, "نام پروژه را وارد کنید.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val desc = edtProjectDesc.text.toString().trim()
            val (_, msg) = ProjectManager.createProject(this, name, desc)
            edtProjectName.setText("")
            edtProjectDesc.setText("")
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            renderProjects()
        }
        findViewById<Button>(R.id.btnScanDownloads).setOnClickListener {
            val added = ProjectManager.scanDownloadsAgentFolders(this)
            if (added < 0) {
                Toast.makeText(this, "ابتدا از تب تنظیمات مجوز «همه فایل‌ها» را فعال کنید.", Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this, "اسکن انجام شد؛ $added پروژه جدید اضافه شد.", Toast.LENGTH_SHORT).show()
                renderProjects()
            }
        }
        findViewById<Button>(R.id.btnClearActiveProject).setOnClickListener {
            ProjectManager.setActiveProject(this, "")
            Toast.makeText(this, "ایجنت به حالت عمومی برگشت.", Toast.LENGTH_SHORT).show()
            renderProjects()
        }
        findViewById<Button>(R.id.btnAttachProject).setOnClickListener {
            showAttachmentPickerDialog(forChat = false)
        }
        findViewById<Button>(R.id.btnClearProjectAttachment).setOnClickListener {
            projectAttachments.clear()
            refreshAttachmentBars()
        }
        findViewById<Button>(R.id.btnRunProjectCmd).setOnClickListener {
            val proj = ProjectManager.getActiveProject(this)
            if (proj == null) {
                Toast.makeText(this, "ابتدا یک پروژه بسازید یا روی «ادامه پروژه» بزنید.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val cmd = edtProjectCommand.text.toString().trim()
            if (cmd.isEmpty() && projectAttachments.isEmpty()) {
                Toast.makeText(this, "متن دستور یا یک فایل/تصویر ضمیمه وارد کنید.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val attArr = JSONArray().apply { for (f in projectAttachments) put(f.absolutePath) }
            val attJson = attArr.toString()
            val effCmd = cmd.ifEmpty { "فایل یا تصویر ضمیمه‌شده را بررسی و تحلیل کن." }
            txtProjectOutput.text = "⏳ در حال اجرا روی پروژه «${proj.name}»..."
            Thread {
                try {
                    val py = Python.getInstance()
                    val bridge = AndroidNativeBridge(applicationContext)
                    val res = py.getModule("apk_runner")
                        .callAttr("run_project_command", runtimeDir.absolutePath, proj.name, proj.folderPath, effCmd, bridge, attJson)
                        .toString()
                    runOnUiThread {
                        txtProjectOutput.text = res
                        edtProjectCommand.setText("")
                        projectAttachments.clear()
                        refreshAttachmentBars()
                        renderProjects()
                    }
                } catch (e: Throwable) {
                    runOnUiThread { txtProjectOutput.text = "❌ خطا: ${e.message}" }
                }
            }.start()
        }
    }

    private fun setupChatListeners() {
        val prefs = getSharedPreferences("swarm_prefs", Context.MODE_PRIVATE)
        switchVoiceReply.isChecked = prefs.getBoolean("voice_reply_enabled", true)
        switchVoiceReply.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("voice_reply_enabled", checked).apply()
        }
        switchContinuousVoice.isChecked = prefs.getBoolean("continuous_voice", false)
        switchContinuousVoice.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("continuous_voice", checked).apply()
        }

        findViewById<Button>(R.id.btnAttachChat).setOnClickListener {
            showAttachmentPickerDialog(forChat = true)
        }
        findViewById<Button>(R.id.btnClearChatAttachment).setOnClickListener {
            chatAttachments.clear()
            refreshAttachmentBars()
        }
        findViewById<Button>(R.id.btnSendChat).setOnClickListener {
            val msg = edtChatInput.text.toString().trim()
            if (msg.isEmpty() && chatAttachments.isEmpty()) return@setOnClickListener
            edtChatInput.setText("")
            sendLiveChatMessage(msg, fromVoice = false)
        }
        btnVoiceSpeech.setOnClickListener { toggleContinuousSpeechDictation() }
        btnVoiceRecordAudio.setOnClickListener { toggleDirectAudioRecording() }
        findViewById<Button>(R.id.btnTestVoice).setOnClickListener {
            voicePlayer.speak(
                "سلام! پخش صوتی فارسی ایجنت شما آماده و فعال است.",
                onStatus = { st -> txtVoiceStatus.text = st },
                onDone = { txtVoiceStatus.text = "تست صدا با موفقیت انجام شد." }
            )
        }
        findViewById<Button>(R.id.btnStopVoice).setOnClickListener {
            voicePlayer.stop()
            txtVoiceStatus.text = "پخش صدا متوقف شد."
        }
        findViewById<Button>(R.id.btnClearChat).setOnClickListener {
            chatMessagesContainer.removeAllViews()
            Thread {
                try { Python.getInstance().getModule("apk_runner").callAttr("clear_chat_history") } catch (_: Throwable) {}
            }.start()
            appendChatBubble("گفتگوی جدید آماده است. می‌توانید تایپ کنید یا با میکروفون صحبت کنید.", isUser = false)
        }

        appendChatBubble("سلام! من آماده مکالمه متنی و صوتی فارسی هستم. اگر پروژه‌ای فعال باشد، تمام دستورات روی همان پروژه انجام می‌شود.", isUser = false)
    }

    private fun setupStatusListeners() {
        findViewById<Button>(R.id.btnStartAgent).setOnClickListener { startAgentService() }
        findViewById<Button>(R.id.btnStopAgent).setOnClickListener { stopAgentService() }
        findViewById<Button>(R.id.btnTestHub).setOnClickListener { runQuickHubTest() }
        findViewById<Button>(R.id.btnClearLogs).setOnClickListener { AgentStateStore.clearLogs() }
        findViewById<Button>(R.id.btnReloadSkills).setOnClickListener {
            Thread {
                try {
                    Python.getInstance().getModule("apk_runner").callAttr("reload_skills_now", runtimeDir.absolutePath)
                    refreshSkillsFromPython()
                    runOnUiThread { Toast.makeText(this, "مهارت‌ها بازخوانی شدند.", Toast.LENGTH_SHORT).show() }
                } catch (e: Throwable) {
                    runOnUiThread { Toast.makeText(this, "خطا: ${e.message}", Toast.LENGTH_SHORT).show() }
                }
            }.start()
        }
    }

    private fun setupSettingsAndPermListeners() {
        val prefs = getSharedPreferences("swarm_prefs", Context.MODE_PRIVATE)
        switchAutoBoot.isChecked = prefs.getBoolean("auto_start_boot", false)
        switchAutoBoot.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("auto_start_boot", checked).apply()
        }
        switchForwardSms.isChecked = prefs.getBoolean("auto_forward_sms", false)
        switchForwardSms.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("auto_forward_sms", checked).apply()
        }

        findViewById<Button>(R.id.btnThemeLight).setOnClickListener { setAppTheme(AppCompatDelegate.MODE_NIGHT_NO) }
        findViewById<Button>(R.id.btnThemeDark).setOnClickListener { setAppTheme(AppCompatDelegate.MODE_NIGHT_YES) }

        findViewById<Button>(R.id.btnImportConfig).setOnClickListener {
            importConfigLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        }

        findViewById<Button>(R.id.btnSaveAccount).setOnClickListener {
            val hub = edtHubUrl.text.toString().trim().ifBlank { "https://aia.zpir.ir/hub/api.php" }
            val uid = edtAgentUid.text.toString().trim()
            val sec = edtSecretKey.text.toString().trim()
            if (uid.length < 2) {
                Toast.makeText(this, "شناسه دستگاه (agent_uid) را وارد کنید.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (sec.isNotEmpty() && sec.length < 32) {
                Toast.makeText(this, "کلید خصوصی جدید باید ۶۴ کاراکتری باشد.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            Thread {
                try {
                    val msg = Python.getInstance().getModule("apk_runner")
                        .callAttr("save_account_config", runtimeDir.absolutePath, hub, uid, sec)
                        .toString()
                    runOnUiThread {
                        edtSecretKey.setText("")
                        Toast.makeText(this, "✅ $msg", Toast.LENGTH_SHORT).show()
                        refreshSettingsFromPython()
                    }
                } catch (e: Throwable) {
                    runOnUiThread { Toast.makeText(this, "خطا: ${e.message}", Toast.LENGTH_LONG).show() }
                }
            }.start()
        }

        findViewById<Button>(R.id.btnSaveLlmProvider).setOnClickListener {
            val preset = llmPresets[spnLlmPreset.selectedItemPosition]
            val model = edtLlmModel.text.toString().trim()
            val baseUrl = edtLlmBaseUrl.text.toString().trim()
            val key = edtLlmApiKey.text.toString().trim()
            Thread {
                try {
                    val msg = Python.getInstance().getModule("apk_runner")
                        .callAttr("upsert_llm_provider", runtimeDir.absolutePath, preset.key, model, key, baseUrl)
                        .toString()
                    runOnUiThread {
                        edtLlmApiKey.setText("")
                        Toast.makeText(this, "✅ $msg", Toast.LENGTH_SHORT).show()
                        refreshSettingsFromPython()
                    }
                } catch (e: Throwable) {
                    runOnUiThread { Toast.makeText(this, "خطا: ${e.message}", Toast.LENGTH_LONG).show() }
                }
            }.start()
        }

        findViewById<Button>(R.id.btnSaveTelegram).setOnClickListener {
            saveConnector("telegram", edtTgToken.text.toString(), edtTgChatId.text.toString()) { edtTgToken.setText("") }
        }
        findViewById<Button>(R.id.btnSaveInstagram).setOnClickListener {
            saveConnector("instagram", edtIgToken.text.toString(), edtIgUserId.text.toString()) { edtIgToken.setText("") }
        }
        findViewById<Button>(R.id.btnSaveYoutube).setOnClickListener {
            saveConnector("youtube", edtYtKey.text.toString(), edtYtChannelId.text.toString()) { edtYtKey.setText("") }
        }

        findViewById<Button>(R.id.btnGrantRuntimePerms).setOnClickListener { requestAllRuntimePermissions() }
        findViewById<Button>(R.id.btnOpenAccessibility).setOnClickListener { safeStartSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS) }
        findViewById<Button>(R.id.btnOpenNotifListener).setOnClickListener { safeStartSettings(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) }
        findViewById<Button>(R.id.btnOpenAllFiles).setOnClickListener { openAllFilesPermission() }
        findViewById<Button>(R.id.btnOpenOverlay).setOnClickListener { openOverlayPermission() }
        findViewById<Button>(R.id.btnOpenInstallUnknown).setOnClickListener { openInstallUnknownPermission() }
        findViewById<Button>(R.id.btnOpenAppDetails).setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            } catch (_: Throwable) {
                safeStartSettings(Settings.ACTION_SETTINGS)
            }
        }
        findViewById<Button>(R.id.btnBatterySettings).setOnClickListener { openBatteryOptimizationSettings() }
        findViewById<Button>(R.id.btnOpenDateSettings).setOnClickListener { safeStartSettings(Settings.ACTION_DATE_SETTINGS) }
        findViewById<Button>(R.id.btnOpenTtsSettings).setOnClickListener {
            try {
                startActivity(Intent("com.android.settings.TTS_SETTINGS"))
            } catch (_: Throwable) {
                safeStartSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            }
        }
        findViewById<Button>(R.id.btnOpenWriteSettings).setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")))
            } catch (_: Throwable) {
                safeStartSettings(Settings.ACTION_SETTINGS)
            }
        }
        findViewById<Button>(R.id.btnOpenUsageStats).setOnClickListener { safeStartSettings(Settings.ACTION_USAGE_ACCESS_SETTINGS) }
    }

    private fun saveConnector(name: String, f1: String, f2: String, onSavedUi: () -> Unit) {
        Thread {
            try {
                val msg = Python.getInstance().getModule("apk_runner")
                    .callAttr("save_connector_config", runtimeDir.absolutePath, name, f1, f2)
                    .toString()
                runOnUiThread {
                    onSavedUi()
                    Toast.makeText(this, "✅ $msg", Toast.LENGTH_SHORT).show()
                    refreshSettingsFromPython()
                }
            } catch (e: Throwable) {
                runOnUiThread { Toast.makeText(this, "خطا: ${e.message}", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    override fun onStart() {
        super.onStart()
        AgentStateStore.addListener(stateListener)
        refreshStatusAndLogs()
    }

    override fun onResume() {
        super.onResume()
        renderProjects()
        refreshPermissionSummary()
        refreshStatusAndLogs()
    }

    override fun onStop() {
        AgentStateStore.removeListener(stateListener)
        super.onStop()
    }

    override fun onDestroy() {
        stopContinuousSpeech(sendResult = false)
        stopAudioRecorder(cancelOnly = true)
        voicePlayer.shutdown()
        super.onDestroy()
    }

    private fun bootstrapRuntimeAndLoad() {
        Thread {
            try {
                val py = Python.getInstance()
                val mod = py.getModule("apk_runner")
                val res = mod.callAttr("ensure_runtime_files", runtimeDir.absolutePath).toString()
                AgentStateStore.appendLog("INFO", res)
                val ready = mod.callAttr("is_setup_complete", runtimeDir.absolutePath).toBoolean()
                runOnUiThread {
                    applyRootVisibility(ready)
                    if (ready) {
                        bottomNav.selectedItemId = R.id.nav_projects
                        renderProjects()
                        refreshSettingsFromPython()
                        refreshSkillsFromPython()
                    }
                }
            } catch (e: Throwable) {
                AgentStateStore.appendLog("ERROR", "Init error: ${e.message}")
            }
        }.start()
    }

    private fun switchRootScreenBySetup() {
        Thread {
            val ready = try {
                Python.getInstance().getModule("apk_runner")
                    .callAttr("is_setup_complete", runtimeDir.absolutePath).toBoolean()
            } catch (_: Throwable) {
                false
            }
            runOnUiThread {
                applyRootVisibility(ready)
                if (ready) {
                    bottomNav.selectedItemId = R.id.nav_projects
                    renderProjects()
                }
            }
        }.start()
    }

    private fun applyRootVisibility(setupReady: Boolean) {
        layoutOnboarding.visibility = if (setupReady) View.GONE else View.VISIBLE
        layoutMainApp.visibility = if (setupReady) View.VISIBLE else View.GONE
    }

    private fun updateChatHeader() {
        val ap = ProjectManager.getActiveProject(this)
        txtChatProjectBadge.text = if (ap != null) "🎙️ مکالمه زنده • پروژه: ${ap.name}" else "🎙️ مکالمه زنده • حالت عمومی"
        val ttsHint = if (voicePlayer.isLocalPersianReady()) "صدای فارسی بومی آماده" else "صدای فارسی آنلاین آماده"
        txtVoiceStatus.text = "آماده گفتگو ($ttsHint)"
    }

    private fun showAttachmentPickerDialog(forChat: Boolean) {
        pendingAttachForChat = forChat
        val options = arrayOf(
            "📷 عکس گرفتن با دوربین گوشی",
            "🖼️ انتخاب تصویر از گالری",
            "📄 انتخاب فایل (PDF، متن، اکسل، کد...)"
        )
        AlertDialog.Builder(this)
            .setTitle("ضمیمه کردن به دستور (کپی خودکار در پوشه input)")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> launchCameraForAttachment()
                    1 -> pickAttachmentLauncher.launch(arrayOf("image/*"))
                    2 -> pickAttachmentLauncher.launch(arrayOf("*/*"))
                }
            }
            .setNegativeButton("لغو", null)
            .show()
    }

    private fun launchCameraForAttachment() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 205)
            Toast.makeText(this, "لطفاً مجوز دوربین را تأیید کرده و دوباره روی ضمیمه بزنید.", Toast.LENGTH_LONG).show()
            return
        }
        try {
            val tmpFile = File(cacheDir, "cam_${System.currentTimeMillis()}.jpg")
            pendingCameraTempFile = tmpFile
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", tmpFile)
            takePhotoLauncher.launch(uri)
        } catch (e: Throwable) {
            Toast.makeText(this, "خطا در باز کردن دوربین: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun handlePickedAttachmentUri(uri: Uri, forChat: Boolean) {
        try {
            val active = ProjectManager.getActiveProject(this)
            val saved = ProjectManager.copyUriToInput(this, uri, active)
            val targetList = if (forChat) chatAttachments else projectAttachments
            targetList.add(saved)
            refreshAttachmentBars()
            renderProjects()
            Toast.makeText(this, "📎 «${saved.name}» ضمیمه و در پوشه input ذخیره شد.", Toast.LENGTH_SHORT).show()
        } catch (e: Throwable) {
            Toast.makeText(this, "خطا در ذخیره ضمیمه: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun handleCapturedCameraPhoto(tempFile: File, forChat: Boolean) {
        try {
            val active = ProjectManager.getActiveProject(this)
            val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
            val saved = ProjectManager.copyFileToInput(this, tempFile, active, "camera_$stamp.jpg")
            try { tempFile.delete() } catch (_: Throwable) {}
            val targetList = if (forChat) chatAttachments else projectAttachments
            targetList.add(saved)
            refreshAttachmentBars()
            renderProjects()
            Toast.makeText(this, "📷 عکس در پوشه input ذخیره و ضمیمه شد: ${saved.name}", Toast.LENGTH_SHORT).show()
        } catch (e: Throwable) {
            Toast.makeText(this, "خطا در ذخیره عکس دوربین: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun refreshAttachmentBars() {
        if (projectAttachments.isEmpty()) {
            barProjectAttachment.visibility = View.GONE
        } else {
            barProjectAttachment.visibility = View.VISIBLE
            txtProjectAttachment.text = "📎 ضمیمه (${projectAttachments.size} در input): " + projectAttachments.joinToString("، ") { it.name }
        }
        if (chatAttachments.isEmpty()) {
            barChatAttachment.visibility = View.GONE
        } else {
            barChatAttachment.visibility = View.VISIBLE
            txtChatAttachment.text = "📎 ضمیمه (${chatAttachments.size} در input): " + chatAttachments.joinToString("، ") { it.name }
        }
    }

    private fun appendChatBubble(text: String, isUser: Boolean) {
        val display = if (isUser) text else "$text\n🔊 (برای پخش مجدد لمس کنید)"
        val bubble = TextView(this).apply {
            this.text = display
            textSize = 13f
            setTextIsSelectable(true)
            setPadding(28, 18, 28, 18)
            setTextColor(ContextCompat.getColor(context, if (isUser) R.color.bubble_user_text else R.color.bubble_agent_text))
            setBackgroundColor(ContextCompat.getColor(context, if (isUser) R.color.bubble_user else R.color.bubble_agent))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = if (isUser) Gravity.END else Gravity.START
                setMargins(if (isUser) 60 else 4, 6, if (isUser) 4 else 60, 8)
            }
            if (!isUser) {
                setOnClickListener {
                    voicePlayer.speak(
                        text,
                        onStatus = { st -> txtVoiceStatus.text = st },
                        onDone = { txtVoiceStatus.text = "آماده گفتگو" }
                    )
                }
            }
        }
        chatMessagesContainer.addView(bubble)
        scrollChat.post { scrollChat.fullScroll(View.FOCUS_DOWN) }
    }

    private fun sendLiveChatMessage(message: String, fromVoice: Boolean) {
        val attachedCopy = chatAttachments.toList()
        val attArr = JSONArray().apply { for (f in attachedCopy) put(f.absolutePath) }
        val attJson = attArr.toString()
        val bubbleText = if (attachedCopy.isEmpty()) {
            message
        } else {
            val names = attachedCopy.joinToString("، ") { it.name }
            if (message.isBlank()) "📎 ضمیمه: $names" else "$message\n📎 ضمیمه (input): $names"
        }
        appendChatBubble(bubbleText, isUser = true)
        chatAttachments.clear()
        refreshAttachmentBars()

        txtVoiceStatus.text = "⏳ در حال دریافت پاسخ از ایجنت..."
        val effMsg = message.ifBlank { "فایل یا تصویر ضمیمه‌شده را بررسی و تحلیل کن." }
        Thread {
            try {
                val py = Python.getInstance()
                val bridge = AndroidNativeBridge(applicationContext)
                val reply = py.getModule("apk_runner")
                    .callAttr("live_chat", runtimeDir.absolutePath, effMsg, bridge, fromVoice || switchVoiceReply.isChecked, attJson)
                    .toString()
                runOnUiThread {
                    appendChatBubble(reply, isUser = false)
                    renderProjects()
                    handleSpokenReply(reply, fromVoice)
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    appendChatBubble("❌ خطا: ${e.message}", isUser = false)
                    txtVoiceStatus.text = "خطا در دریافت پاسخ."
                }
            }
        }.start()
    }

    private fun handleSpokenReply(reply: String, fromVoice: Boolean) {
        if (switchVoiceReply.isChecked && reply.isNotBlank()) {
            voicePlayer.speak(
                reply,
                onStatus = { st -> txtVoiceStatus.text = st },
                onDone = {
                    txtVoiceStatus.text = "آماده گفتگو"
                    if (fromVoice && switchContinuousVoice.isChecked) {
                        toggleContinuousSpeechDictation()
                    }
                }
            )
        } else {
            txtVoiceStatus.text = "آماده گفتگو"
        }
    }

    private fun toggleContinuousSpeechDictation() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestAllRuntimePermissions()
            return
        }
        if (isSpeechDictating) {
            stopContinuousSpeech(sendResult = true)
            return
        }
        voicePlayer.stop()
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            launchFallbackSpeechIntent()
            return
        }
        speechAccumulated.setLength(0)
        isSpeechDictating = true
        btnVoiceSpeech.text = "⏹ پایان گفتار و ارسال"
        txtVoiceStatus.text = "🎙️ در حال گوش دادن... صحبت کنید و پس از پایان دکمه را بزنید."
        startNextSpeechSegment()
    }

    private fun startNextSpeechSegment() {
        if (!isSpeechDictating) return
        try {
            speechRecognizer?.destroy()
            val sr = SpeechRecognizer.createSpeechRecognizer(this)
            speechRecognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    txtVoiceStatus.text = "🎙️ گوش می‌دهم... (هر وقت تمام شد «پایان گفتار» را بزنید)"
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {
                    val part = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim() ?: ""
                    if (part.isNotEmpty()) {
                        val preview = (speechAccumulated.toString() + " " + part).trim()
                        edtChatInput.setText(preview)
                        edtChatInput.setSelection(preview.length)
                    }
                }
                override fun onResults(results: Bundle?) {
                    val seg = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim() ?: ""
                    if (seg.isNotEmpty()) {
                        if (speechAccumulated.isNotEmpty()) speechAccumulated.append(" ")
                        speechAccumulated.append(seg)
                        val cur = speechAccumulated.toString()
                        edtChatInput.setText(cur)
                        edtChatInput.setSelection(cur.length)
                    }
                    if (isSpeechDictating) {
                        edtChatInput.postDelayed({ startNextSpeechSegment() }, 250L)
                    }
                }
                override fun onError(error: Int) {
                    if (!isSpeechDictating) return
                    if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                        edtChatInput.postDelayed({ startNextSpeechSegment() }, 300L)
                    } else {
                        stopContinuousSpeech(sendResult = speechAccumulated.isNotEmpty())
                        Toast.makeText(this@MainActivity, "خطای تشخیص گفتار ($error)؛ می‌توانید از «🔴 ضبط صوت مستقیم» استفاده کنید.", Toast.LENGTH_SHORT).show()
                    }
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fa-IR")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "fa-IR")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 6000L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 5000L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 12000L)
            }
            sr.startListening(intent)
        } catch (_: Throwable) {
            stopContinuousSpeech(sendResult = false)
            launchFallbackSpeechIntent()
        }
    }

    private fun stopContinuousSpeech(sendResult: Boolean) {
        isSpeechDictating = false
        try { speechRecognizer?.stopListening() } catch (_: Throwable) {}
        try { speechRecognizer?.cancel() } catch (_: Throwable) {}
        try { speechRecognizer?.destroy() } catch (_: Throwable) {}
        speechRecognizer = null
        runOnUiThread { btnVoiceSpeech.text = "🎙️ گفتار به متن" }
        val finalText = edtChatInput.text.toString().trim().ifEmpty { speechAccumulated.toString().trim() }
        speechAccumulated.setLength(0)
        if (sendResult && finalText.isNotEmpty()) {
            edtChatInput.setText("")
            sendLiveChatMessage(finalText, fromVoice = true)
        } else if (sendResult) {
            txtVoiceStatus.text = "گفتاری دریافت نشد."
        }
    }

    private fun launchFallbackSpeechIntent() {
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fa-IR")
                putExtra(RecognizerIntent.EXTRA_PROMPT, "صحبت کنید...")
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 6000L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 5000L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 12000L)
            }
            voiceInputLauncher.launch(intent)
        } catch (_: Throwable) {
            Toast.makeText(this, "سرویس گفتار گوگل نصب نیست؛ از دکمه «🔴 ضبط صوت مستقیم» استفاده کنید.", Toast.LENGTH_LONG).show()
        }
    }

    private fun toggleDirectAudioRecording() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestAllRuntimePermissions()
            return
        }
        if (!isRecordingAudio) {
            voicePlayer.stop()
            try {
                val outFile = File(cacheDir, "voice_in_${System.currentTimeMillis()}.m4a")
                val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    MediaRecorder(this)
                } else {
                    @Suppress("DEPRECATION")
                    MediaRecorder()
                }
                rec.setAudioSource(MediaRecorder.AudioSource.MIC)
                rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                rec.setAudioEncodingBitRate(64000)
                rec.setAudioSamplingRate(16000)
                rec.setOutputFile(outFile.absolutePath)
                rec.prepare()
                rec.start()
                mediaRecorder = rec
                recordedAudioFile = outFile
                isRecordingAudio = true
                btnVoiceRecordAudio.text = "⏹ توقف و ارسال صدا"
                txtVoiceStatus.text = "🔴 در حال ضبط صدای شما... پس از پایان دوباره بزنید."
            } catch (e: Throwable) {
                Toast.makeText(this, "خطای ضبط صدا: ${e.message}", Toast.LENGTH_LONG).show()
                stopAudioRecorder(cancelOnly = true)
            }
        } else {
            val file = stopAudioRecorder(cancelOnly = false)
            if (file == null || !file.exists() || file.length() < 500) {
                txtVoiceStatus.text = "صدایی ضبط نشد."
                return
            }
            appendChatBubble("🎙️ [پیام صوتی ارسال شد]", isUser = true)
            txtVoiceStatus.text = "⏳ در حال تحلیل مستقیم صدا و پاسخ..."
            Thread {
                try {
                    val py = Python.getInstance()
                    val bridge = AndroidNativeBridge(applicationContext)
                    val reply = py.getModule("apk_runner")
                        .callAttr("voice_chat_audio", runtimeDir.absolutePath, file.absolutePath, bridge)
                        .toString()
                    try { file.delete() } catch (_: Throwable) {}
                    runOnUiThread {
                        appendChatBubble(reply, isUser = false)
                        handleSpokenReply(reply, fromVoice = false)
                    }
                } catch (e: Throwable) {
                    try { file.delete() } catch (_: Throwable) {}
                    runOnUiThread {
                        appendChatBubble("❌ خطای پردازش صوت: ${e.message}", isUser = false)
                        txtVoiceStatus.text = "خطا در پردازش صوت."
                    }
                }
            }.start()
        }
    }

    private fun stopAudioRecorder(cancelOnly: Boolean): File? {
        val f = recordedAudioFile
        try { mediaRecorder?.stop() } catch (_: Throwable) {}
        try { mediaRecorder?.release() } catch (_: Throwable) {}
        mediaRecorder = null
        isRecordingAudio = false
        recordedAudioFile = null
        runOnUiThread { btnVoiceRecordAudio.text = "🔴 ضبط صوت مستقیم (دقیق)" }
        if (cancelOnly) {
            try { f?.delete() } catch (_: Throwable) {}
            return null
        }
        return f
    }

    private fun renderProjects() {
        val active = ProjectManager.getActiveProject(this)
        txtActiveProjectBanner.text = if (active != null) {
            "🟢 پروژه فعال: ${active.name}\nمسیر: ${active.folderPath}\n(input: ${active.inputCount()} فایل | output: ${active.outputCount()} فایل)"
        } else {
            "⚪ پروژه فعال: عمومی (بدون پروژه)"
        }
        updateHeaderBar()

        projectsListContainer.removeAllViews()
        val list = ProjectManager.listProjects(this)
        if (list.isEmpty()) {
            val empty = TextView(this).apply {
                text = "هنوز پروژه‌ای ثبت نشده است. از فرم بالا اولین پروژه را بسازید."
                setTextColor(ContextCompat.getColor(context, R.color.text_muted))
                setPadding(16, 16, 16, 16)
            }
            projectsListContainer.addView(empty)
            return
        }

        for (p in list.reversed()) {
            val isAct = (active?.id == p.id)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(ContextCompat.getColor(context, R.color.card_dark))
                setPadding(24, 20, 24, 20)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 0, 0, 14) }
            }

            val title = TextView(this).apply {
                text = (if (isAct) "🟢 " else "📁 ") + p.name
                textSize = 15f
                setTextColor(ContextCompat.getColor(context, R.color.text_main))
            }
            val meta = TextView(this).apply {
                text = "مسیر: ${p.folderPath}\nورودی (input): ${p.inputCount()} | خروجی (output): ${p.outputCount()}" +
                    if (p.storageType != "downloads") "\n⚠️ موقت در حافظه داخلی (مجوز همه فایل‌ها را بدهید)" else ""
                textSize = 11f
                setTextColor(ContextCompat.getColor(context, R.color.text_muted))
                setPadding(0, 6, 0, 10)
            }
            card.addView(title)
            card.addView(meta)

            val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val btnUse = Button(this).apply {
                text = if (isAct) "فعال است" else "ادامه پروژه"
                textSize = 11f
                setOnClickListener {
                    ProjectManager.setActiveProject(this@MainActivity, p.id)
                    Toast.makeText(this@MainActivity, "✅ پروژه «${p.name}» فعال شد.", Toast.LENGTH_SHORT).show()
                    renderProjects()
                }
            }
            val btnMem = Button(this).apply {
                text = "یادآوری"
                textSize = 11f
                setOnClickListener { showMemoryDialog(p) }
            }
            val btnDel = Button(this).apply {
                text = "حذف"
                textSize = 11f
                setOnClickListener {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("حذف از فهرست")
                        .setMessage("پروژه «${p.name}» فقط از لیست حذف شود؟ (فایل‌های پوشه Download/agent پاک نمی‌شوند)")
                        .setPositiveButton("بله") { _, _ ->
                            ProjectManager.removeFromList(this@MainActivity, p.id)
                            renderProjects()
                        }
                        .setNegativeButton("لغو", null)
                        .show()
                }
            }
            btnRow.addView(btnUse, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            btnRow.addView(btnMem, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            btnRow.addView(btnDel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.7f))
            card.addView(btnRow)
            projectsListContainer.addView(card)
        }
    }

    private fun showMemoryDialog(proj: ProjectInfo) {
        val edit = EditText(this).apply {
            setText(ProjectManager.readMemory(proj))
            minLines = 8
            setPadding(24, 24, 24, 24)
        }
        AlertDialog.Builder(this)
            .setTitle("PROJECT_MEMORY.md — ${proj.name}")
            .setView(edit)
            .setPositiveButton("ذخیره تغییرات") { _, _ ->
                ProjectManager.saveMemory(proj, edit.text.toString())
                Toast.makeText(this, "فایل یادآوری ذخیره شد.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("بستن", null)
            .show()
    }

    private fun refreshSettingsFromPython() {
        Thread {
            try {
                val raw = Python.getInstance().getModule("apk_runner")
                    .callAttr("get_masked_config_summary", runtimeDir.absolutePath)
                    .toString()
                val obj = JSONObject(raw)
                runOnUiThread { renderMaskedSettings(obj) }
            } catch (_: Throwable) {
            }
        }.start()
    }

    private fun renderMaskedSettings(obj: JSONObject) {
        edtHubUrl.setText(obj.optString("hub_url", "https://aia.zpir.ir/hub/api.php"))
        edtAgentUid.setText(obj.optString("agent_uid", ""))
        txtSecretStatus.text = if (obj.optBoolean("has_secret_key", false)) {
            "کلید خصوصی: 🟢 ذخیره‌شده (${obj.optString("masked_secret_key")})"
        } else {
            "کلید خصوصی: ⚪ ثبت نشده"
        }

        val conns = obj.optJSONObject("connectors") ?: JSONObject()
        val tg = conns.optJSONObject("telegram") ?: JSONObject()
        val ig = conns.optJSONObject("instagram") ?: JSONObject()
        val yt = conns.optJSONObject("youtube") ?: JSONObject()
        edtTgChatId.setText(tg.optString("default_chat_id", ""))
        edtIgUserId.setText(ig.optString("ig_user_id", ""))
        edtYtChannelId.setText(yt.optString("channel_id", ""))

        val tgSt = if (tg.optBoolean("configured")) "🟢 (${tg.optString("masked_token")})" else "⚪"
        val igSt = if (ig.optBoolean("configured")) "🟢 (${ig.optString("masked_token")})" else "⚪"
        val ytSt = if (yt.optBoolean("configured")) "🟢 (${yt.optString("masked_key")})" else "⚪"
        txtConnectorsStatus.text = "Telegram: $tgSt | Instagram: $igSt | YouTube: $ytSt"

        providersListContainer.removeAllViews()
        val arr = obj.optJSONArray("providers")
        if (arr == null || arr.length() == 0) {
            val empty = TextView(this).apply {
                text = "هنوز هیچ مدل زبانی با کلید معتبر ثبت نشده است."
                setTextColor(ContextCompat.getColor(context, R.color.text_muted))
                textSize = 12f
            }
            providersListContainer.addView(empty)
            return
        }
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            val pname = p.optString("name")
            val enabled = p.optBoolean("enabled", true)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(ContextCompat.getColor(context, R.color.log_bg))
                setPadding(16, 12, 16, 12)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 0, 0, 8) }
            }
            val info = TextView(this).apply {
                text = (if (enabled) "🟢 " else "⚪ ") + "${p.optString("preset")} • ${p.optString("model")}\nکلید: ${p.optString("masked_key")}"
                textSize = 11f
                setTextColor(ContextCompat.getColor(context, R.color.text_main))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val btnTog = Button(this).apply {
                text = if (enabled) "غیرفعال" else "فعال"
                textSize = 10f
                setOnClickListener {
                    Thread {
                        Python.getInstance().getModule("apk_runner").callAttr("toggle_llm_provider", runtimeDir.absolutePath, pname)
                        refreshSettingsFromPython()
                    }.start()
                }
            }
            val btnDel = Button(this).apply {
                text = "حذف"
                textSize = 10f
                setOnClickListener {
                    Thread {
                        Python.getInstance().getModule("apk_runner").callAttr("delete_llm_provider", runtimeDir.absolutePath, pname)
                        refreshSettingsFromPython()
                    }.start()
                }
            }
            row.addView(info)
            row.addView(btnTog)
            row.addView(btnDel)
            providersListContainer.addView(row)
        }
    }

    private fun refreshSkillsFromPython() {
        Thread {
            try {
                val raw = Python.getInstance().getModule("apk_runner")
                    .callAttr("get_skills_info", runtimeDir.absolutePath)
                    .toString()
                val obj = JSONObject(raw)
                val arr = obj.optJSONArray("skills")
                val lines = mutableListOf<String>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val s = arr.optJSONObject(i) ?: continue
                        lines.add("• ${s.optString("name")} (v${s.optString("version", "1.0")}) — ${s.optString("description", "")}")
                    }
                }
                val txt = if (lines.isEmpty()) "پلاگین فعالی یافت نشد." else lines.joinToString("\n")
                val cnt = obj.optInt("count", lines.size)
                runOnUiThread {
                    txtSkillsList.text = txt
                    txtSkillsCount.text = "مهارت‌ها: $cnt"
                }
            } catch (_: Throwable) {
            }
        }.start()
    }

    private fun startAgentService() {
        if (!configFile.exists()) {
            Toast.makeText(this, "ابتدا تنظیمات را کامل کنید.", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(this, AgentForegroundService::class.java).apply {
            action = AgentForegroundService.ACTION_START
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopAgentService() {
        val intent = Intent(this, AgentForegroundService::class.java).apply {
            action = AgentForegroundService.ACTION_STOP
        }
        startService(intent)
    }

    private fun runQuickHubTest() {
        if (!configFile.exists()) {
            Toast.makeText(this, "ابتدا تنظیمات حساب را ذخیره کنید.", Toast.LENGTH_SHORT).show()
            return
        }
        AgentStateStore.appendLog("INFO", "Testing HMAC connection to Hub...")
        Thread {
            try {
                val py = Python.getInstance()
                val bridge = AndroidNativeBridge(applicationContext)
                val res = py.getModule("apk_runner")
                    .callAttr("test_hub_connection", runtimeDir.absolutePath, bridge)
                    .toString()
                AgentStateStore.appendLog("INFO", res)
                runOnUiThread { Toast.makeText(this, "نتیجه تست در کادر لاگ ثبت شد.", Toast.LENGTH_SHORT).show() }
            } catch (e: Throwable) {
                AgentStateStore.appendLog("ERROR", "Hub test failed: ${e.message}")
            }
        }.start()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }
    }

    private fun requestAllRuntimePermissions() {
        val perms = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.SEND_SMS,
            Manifest.permission.READ_SMS,
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.RECEIVE_MMS,
            Manifest.permission.RECEIVE_WAP_PUSH,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.WRITE_CALL_LOG,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.WRITE_CONTACTS,
            Manifest.permission.GET_ACCOUNTS,
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.BODY_SENSORS
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            perms.add(Manifest.permission.ANSWER_PHONE_CALLS)
            perms.add(Manifest.permission.READ_PHONE_NUMBERS)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            perms.add(Manifest.permission.ACCESS_MEDIA_LOCATION)
            perms.add(Manifest.permission.ACTIVITY_RECOGNITION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
            perms.add(Manifest.permission.READ_MEDIA_IMAGES)
            perms.add(Manifest.permission.READ_MEDIA_VIDEO)
            perms.add(Manifest.permission.READ_MEDIA_AUDIO)
            perms.add(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        if (Build.VERSION.SDK_INT >= 34) {
            perms.add("android.permission.READ_MEDIA_VISUAL_USER_SELECTED")
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        val missing = perms.distinct().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            Toast.makeText(this, "✅ تمام مجوزهای عادی از قبل فعال هستند.", Toast.LENGTH_SHORT).show()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_BACKGROUND_LOCATION) != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 204)
            }
            return
        }
        ActivityCompat.requestPermissions(this, missing.toTypedArray(), 202)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshPermissionSummary()
        if (requestCode == 202 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_BACKGROUND_LOCATION) != PackageManager.PERMISSION_GRANTED
        ) {
            Toast.makeText(this, "برای مکان‌یابی پس‌زمینه، گزینه «همیشه مجاز» را انتخاب کنید.", Toast.LENGTH_LONG).show()
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 204)
        }
    }

    private fun safeStartSettings(action: String) {
        try {
            startActivity(Intent(action))
        } catch (_: Throwable) {
            Toast.makeText(this, "این بخش تنظیمات در دسترس نیست.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openAllFilesPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
            } catch (_: Throwable) {
                safeStartSettings(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
            }
        } else {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE), 203)
        }
    }

    private fun openOverlayPermission() {
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        } catch (_: Throwable) {
            Toast.makeText(this, "تنظیم نمایش روی برنامه‌ها در دسترس نیست.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openInstallUnknownPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            } catch (_: Throwable) {
                safeStartSettings(Settings.ACTION_SECURITY_SETTINGS)
            }
        } else {
            safeStartSettings(Settings.ACTION_SECURITY_SETTINGS)
        }
    }

    private fun openBatteryOptimizationSettings() {
        try {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (_: Throwable) {
            Toast.makeText(this, "از تنظیمات گوشی مصرف باتری را روی Unrestricted بگذارید.", Toast.LENGTH_LONG).show()
        }
    }

    private fun updateHeaderBar() {
        val svc = if (AgentStateStore.isRunning) "🟢 ${AgentStateStore.statusText}" else "⚪ متوقف"
        val ap = ProjectManager.getActiveProject(this)?.name ?: "عمومی"
        txtHeaderStatus.text = "$svc | پروژه: $ap"
    }

    private fun refreshPermissionSummary() {
        val accTxt = if (SwarmAccessibilityService.isEnabled()) "🟢" else "⚪"
        val notifTxt = if (SwarmNotificationListenerService.isConnected) "🟢" else "⚪"
        val filesTxt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (Environment.isExternalStorageManager()) "🟢" else "⚪"
        } else "🟢"
        val camTxt = if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) "🟢" else "⚪"
        val locTxt = if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) "🟢" else "⚪"
        val smsTxt = if (ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED) "🟢" else "⚪"
        val micTxt = if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) "🟢" else "⚪"
        val cntTxt = if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) "🟢" else "⚪"
        txtPermStatus.text = "دسترسی‌پذیری: $accTxt | اعلان: $notifTxt | فایل: $filesTxt\nدوربین: $camTxt | میکروفون: $micTxt | مکان: $locTxt | SMS: $smsTxt | مخاطبین: $cntTxt"
    }

    private fun refreshStatusAndLogs() {
        txtStatusBadge.text = if (AgentStateStore.isRunning) {
            "🟢 وضعیت: فعال (${AgentStateStore.statusText})"
        } else {
            "⚪ وضعیت: ${AgentStateStore.statusText}"
        }
        txtSkillsCount.text = "مهارت‌ها: ${AgentStateStore.skillsCount}"
        txtStatusDetail.text = if (configFile.exists()) {
            "مسیر امن اجرا: filesDir/agent_runtime | خودارتقایی (/selfdev) فعال"
        } else {
            "تنظیمات هنوز کامل نشده است."
        }
        txtLogs.text = AgentStateStore.getLogsText()
        updateHeaderBar()
    }
}
