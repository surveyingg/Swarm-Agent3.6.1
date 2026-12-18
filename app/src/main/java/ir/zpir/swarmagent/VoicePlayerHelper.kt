package ir.zpir.swarmagent

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

class VoicePlayerHelper(private val context: Context) {

    private var tts: TextToSpeech? = null
    @Volatile private var ttsInitialized = false
    @Volatile private var persianLocalAvailable = false
    @Volatile private var mediaPlayer: MediaPlayer? = null
    private val playGen = AtomicInteger(0)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var onCompleteCallback: (() -> Unit)? = null
    private var onStatusCallback: ((String) -> Unit)? = null
    private var pendingFallbackText: String? = null
    private var pendingFallbackLang: String = "fa"
    private var pendingFallbackGen: Int = 0

    init {
        initLocalTts()
    }

    private fun initLocalTts() {
        try {
            tts = TextToSpeech(context.applicationContext) { status ->
                ttsInitialized = (status == TextToSpeech.SUCCESS)
                if (ttsInitialized) {
                    try {
                        val fa = Locale.forLanguageTag("fa-IR")
                        val avail = tts?.isLanguageAvailable(fa) ?: TextToSpeech.LANG_NOT_SUPPORTED
                        var hasRealFaVoice = false
                        try {
                            val voices = tts?.voices
                            if (voices != null) {
                                hasRealFaVoice = voices.any { v ->
                                    val loc = v.locale
                                    val feats = v.features
                                    loc != null &&
                                        loc.language.equals("fa", ignoreCase = true) &&
                                        (feats == null || !feats.contains("notInstalled"))
                                }
                            }
                        } catch (_: Throwable) {
                            hasRealFaVoice = (avail >= TextToSpeech.LANG_AVAILABLE)
                        }
                        persianLocalAvailable = (avail >= TextToSpeech.LANG_AVAILABLE) && hasRealFaVoice
                        if (persianLocalAvailable) {
                            tts?.setLanguage(fa)
                        }
                        tts?.setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) {
                                notifyStatus("🔊 در حال پخش پاسخ صوتی (بومی)...")
                            }
                            override fun onDone(utteranceId: String?) {
                                pendingFallbackText = null
                                val cb = onCompleteCallback
                                onCompleteCallback = null
                                if (cb != null) mainHandler.post(cb)
                            }
                            @Deprecated("Deprecated in Java")
                            override fun onError(utteranceId: String?) {
                                triggerAsyncOnlineFallback()
                            }
                            override fun onError(utteranceId: String?, errorCode: Int) {
                                triggerAsyncOnlineFallback()
                            }
                        })
                    } catch (_: Throwable) {
                        persianLocalAvailable = false
                    }
                }
            }
        } catch (_: Throwable) {
            ttsInitialized = false
            persianLocalAvailable = false
        }
    }

    private fun triggerAsyncOnlineFallback() {
        val txt = pendingFallbackText ?: return
        val lang = pendingFallbackLang
        val gen = pendingFallbackGen
        val cb = onCompleteCallback
        pendingFallbackText = null
        if (playGen.get() != gen) return
        persianLocalAvailable = false
        startOnlineTtsThread(txt, lang, gen, cb)
    }

    private fun notifyStatus(msg: String) {
        val sc = onStatusCallback ?: return
        mainHandler.post { sc(msg) }
    }

    fun isLocalPersianReady(): Boolean = ttsInitialized && persianLocalAvailable

    fun isMediaVolumeMuted(): Boolean {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0
        } catch (_: Throwable) {
            false
        }
    }

    fun cleanForSpeech(raw: String): String {
        return raw
            .replace(Regex("""https?://\S+"""), " ")
            .replace(Regex("""```[\s\S]*?```"""), " ")
            .replace(Regex("""[*_`#~>\[\]|]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(700)
    }

    fun stop() {
        playGen.incrementAndGet()
        onCompleteCallback = null
        pendingFallbackText = null
        try { tts?.stop() } catch (_: Throwable) {}
        releasePlayer()
    }

    fun shutdown() {
        stop()
        try { tts?.shutdown() } catch (_: Throwable) {}
    }

    fun speak(rawText: String, onStatus: ((String) -> Unit)? = null, onDone: (() -> Unit)? = null) {
        val text = cleanForSpeech(rawText)
        if (text.isEmpty()) {
            if (onDone != null) mainHandler.post(onDone)
            return
        }
        stop()
        onStatusCallback = onStatus
        val myGen = playGen.incrementAndGet()

        if (isMediaVolumeMuted()) {
            notifyStatus("⚠️ صدای رسانه (Media Volume) گوشی روی صفر است؛ ولوم را زیاد کنید.")
        }

        val hasPersianChars = text.any { it in '\u0600'..'\u06FF' }
        val lang = if (hasPersianChars) "fa" else "en"

        if (ttsInitialized && (!hasPersianChars || persianLocalAvailable)) {
            onCompleteCallback = onDone
            pendingFallbackText = text
            pendingFallbackLang = lang
            pendingFallbackGen = myGen
            val locale = if (hasPersianChars) Locale.forLanguageTag("fa-IR") else Locale.US
            try {
                tts?.setLanguage(locale)
                val res = tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "swarm_voice_$myGen")
                if (res == TextToSpeech.SUCCESS) {
                    notifyStatus("🔊 در حال پخش پاسخ صوتی...")
                    return
                }
            } catch (_: Throwable) {
            }
            pendingFallbackText = null
            onCompleteCallback = null
        }

        startOnlineTtsThread(text, lang, myGen, onDone)
    }

    private fun startOnlineTtsThread(text: String, lang: String, myGen: Int, onDone: (() -> Unit)?) {
        val chunks = splitChunks(text, 150)
        notifyStatus("🔊 در حال دریافت و پخش صدای فارسی آنلاین...")
        Thread {
            playOnlineChunks(chunks, lang, myGen, onDone)
        }.apply {
            name = "SwarmOnlineTTS"
            isDaemon = true
            start()
        }
    }

    private fun splitChunks(text: String, maxLen: Int): List<String> {
        val out = mutableListOf<String>()
        var rem = text.trim()
        while (rem.length > maxLen) {
            var cut = rem.lastIndexOfAny(charArrayOf('.', '؟', '!', '،', '\n', ' '), maxLen)
            if (cut < 35) cut = maxLen
            out.add(rem.substring(0, cut).trim())
            rem = rem.substring(cut).trim()
        }
        if (rem.isNotEmpty()) out.add(rem)
        return out
    }

    private fun downloadTtsChunk(chunk: String, lang: String, outFile: File): Boolean {
        val enc = URLEncoder.encode(chunk, "UTF-8")
        val endpoints = listOf(
            "https://translate.googleapis.com/translate_tts?ie=UTF-8&client=gtx&tl=$lang&q=$enc",
            "https://translate.google.com/translate_tts?ie=UTF-8&client=tw-ob&tl=$lang&q=$enc"
        )
        for (ep in endpoints) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(ep).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 9000
                    readTimeout = 12000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36")
                    setRequestProperty("Referer", "https://translate.google.com/")
                }
                if (conn.responseCode in 200..299) {
                    conn.inputStream.use { inp ->
                        FileOutputStream(outFile).use { out -> inp.copyTo(out) }
                    }
                    if (outFile.length() > 200) {
                        return true
                    }
                }
            } catch (_: Throwable) {
            } finally {
                try { conn?.disconnect() } catch (_: Throwable) {}
            }
        }
        return false
    }

    private fun playOnlineChunks(chunks: List<String>, lang: String, myGen: Int, onDone: (() -> Unit)?) {
        val audioFiles = mutableListOf<File>()
        try {
            for ((idx, chunk) in chunks.withIndex()) {
                if (playGen.get() != myGen) return
                val f = File(context.cacheDir, "tts_${myGen}_$idx.mp3")
                if (downloadTtsChunk(chunk, lang, f)) {
                    audioFiles.add(f)
                }
            }
            if (audioFiles.isEmpty() || playGen.get() != myGen) {
                notifyStatus("⚠️ صدای آنلاین دریافت نشد (اینترنت/VPN را چک کنید یا از تنظیمات ← صدای فارسی نصب کنید).")
                AgentStateStore.appendLog("WARN", "Online TTS endpoints unreachable for Persian audio.")
                if (onDone != null) mainHandler.post(onDone)
                return
            }
            notifyStatus("🔊 در حال پخش پاسخ صوتی فارسی...")
            playQueueOnMain(audioFiles, 0, myGen, onDone)
        } catch (e: Throwable) {
            notifyStatus("⚠️ خطای پخش صوت: ${e.message}")
            AgentStateStore.appendLog("WARN", "Online TTS error: ${e.message}")
            if (onDone != null) mainHandler.post(onDone)
        }
    }

    private fun playQueueOnMain(files: List<File>, index: Int, myGen: Int, onDone: (() -> Unit)?) {
        if (playGen.get() != myGen || index >= files.size) {
            for (f in files) { try { f.delete() } catch (_: Throwable) {} }
            if (playGen.get() == myGen && onDone != null) {
                mainHandler.post(onDone)
            }
            return
        }
        mainHandler.post {
            if (playGen.get() != myGen) return@post
            try {
                releasePlayer()
                val mp = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    setVolume(1.0f, 1.0f)
                    setDataSource(files[index].absolutePath)
                    setOnCompletionListener {
                        playQueueOnMain(files, index + 1, myGen, onDone)
                    }
                    setOnErrorListener { _, _, _ ->
                        playQueueOnMain(files, index + 1, myGen, onDone)
                        true
                    }
                    prepare()
                    start()
                }
                mediaPlayer = mp
            } catch (_: Throwable) {
                playQueueOnMain(files, index + 1, myGen, onDone)
            }
        }
    }

    private fun releasePlayer() {
        try { mediaPlayer?.stop() } catch (_: Throwable) {}
        try { mediaPlayer?.release() } catch (_: Throwable) {}
        mediaPlayer = null
    }
}
