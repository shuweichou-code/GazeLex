package com.gazelex.eink.tts

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import com.gazelex.eink.ai.GeminiClient
import com.gazelex.eink.data.Prefs
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Hybrid High-Definition Natural Voice Engine for GazeLex:
 * 1. Instant 0ms local WAV/MP3 cache playback (works offline once synthesized!)
 * 2. Gemini 3.8 Flash-Lite / Flash TTS studio-quality human voices (Kore, Zephyr, Aoede, Puck, Charon, Fenrir)
 * 3. Best-quality local Android TTS fallback (actively selects QUALITY_VERY_HIGH / QUALITY_HIGH voices)
 */
class TtsManager(
    context: Context,
    private val prefs: Prefs
) : TextToSpeech.OnInitListener {

    private val appContext = context.applicationContext
    private val cacheDir = File(appContext.cacheDir, "hd_tts_cache").apply { mkdirs() }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val requestSeq = AtomicLong(0L)

    private var tts: TextToSpeech? = TextToSpeech(appContext, this)
    private var mediaPlayer: MediaPlayer? = null

    @Volatile
    private var ready: Boolean = false
    private var lastError: String? = null

    override fun onInit(status: Int) {
        ready = (status == TextToSpeech.SUCCESS)
        if (!ready) {
            lastError = "本機未安裝離線語音引擎；請至設定填入免費 Gemini API Key 啟用高音質真人語音，或安裝系統 TTS 語音包。"
        }
    }

    fun isReady(): Boolean = ready

    /**
     * Speaks [text] using HD human voice (cached or synthesized via Gemini TTS) when enabled,
     * falling back smoothly to the highest-quality local Android voice if offline or unconfigured.
     */
    fun speak(
        text: String,
        speechRateOverride: Float? = null,
        onStatus: ((String?) -> Unit)? = null
    ) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return

        val seq = requestSeq.incrementAndGet()
        val rate = (speechRateOverride ?: prefs.ttsSpeechRate).coerceIn(0.5f, 1.8f)
        val voiceName = prefs.geminiVoiceName
        val langMode = prefs.ttsLangMode

        stopPlaybackOnly()

        // 1. Check local HD WAV/MP3 cache first (instant & works 100% offline!)
        val cachedFile = findCachedAudioFile(cleaned, voiceName, langMode)
        if (cachedFile != null && cachedFile.length() > 128) {
            cachedFile.setLastModified(System.currentTimeMillis())
            playAudioFile(cachedFile, rate) { err ->
                if (err != null) {
                    cachedFile.delete()
                    speakLocalFallback(cleaned, rate, onStatus)
                } else {
                    onStatus?.invoke(null)
                }
            }
            return
        }

        // 2. Synthesize studio-quality natural human voice via Gemini Free Tier TTS
        if (prefs.hdVoiceEnabled && prefs.hasGeminiKey()) {
            onStatus?.invoke("🎙️ 正在生成高音質真人語音…")
            executor.execute {
                try {
                    if (requestSeq.get() != seq) return@execute
                    val audio = GeminiClient.synthesizeSpeech(
                        apiKey = prefs.geminiApiKey,
                        preferredTtsModel = prefs.geminiTtsModel,
                        text = cleaned,
                        voiceName = voiceName,
                        langMode = langMode
                    )
                    val outFile = writeCacheFile(cleaned, voiceName, langMode, audio.fileExtension, audio.audioBytes)
                    pruneCacheIfNeeded()

                    if (requestSeq.get() != seq) return@execute
                    mainHandler.post {
                        if (requestSeq.get() != seq) return@post
                        playAudioFile(outFile, rate) { playErr ->
                            if (playErr != null) {
                                speakLocalFallback(cleaned, rate, onStatus)
                            } else {
                                onStatus?.invoke(null)
                            }
                        }
                    }
                } catch (_: Exception) {
                    if (requestSeq.get() != seq) return@execute
                    // Seamless offline/error fallback so audio always plays!
                    mainHandler.post {
                        if (requestSeq.get() != seq) return@post
                        speakLocalFallback(cleaned, rate) { localErr ->
                            if (localErr != null) {
                                onStatus?.invoke("高音質語音暫無法連線，且$localErr")
                            } else {
                                onStatus?.invoke("（目前離線，暫改用本機語音朗讀）")
                            }
                        }
                    }
                }
            }
            return
        }

        // 3. Offline / no Gemini key -> upgraded high-quality local voice fallback
        speakLocalFallback(cleaned, rate, onStatus)
    }

    private fun speakLocalFallback(
        cleaned: String,
        rate: Float,
        onStatus: ((String?) -> Unit)?
    ) {
        val engine = tts
        if (!ready || engine == null) {
            onStatus?.invoke(lastError ?: "語音引擎初始化中，請稍候再試")
            return
        }

        val locale = chooseLocale(cleaned)
        val langResult = engine.setLanguage(locale)
        if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
            val fallback = engine.setLanguage(Locale.US)
            if (fallback == TextToSpeech.LANG_MISSING_DATA || fallback == TextToSpeech.LANG_NOT_SUPPORTED) {
                onStatus?.invoke("裝置缺少 ${locale.displayName} 離線語音包，建議填入免費 Gemini API Key 啟用高音質人聲！")
                return
            }
        }

        // Actively choose the highest-quality local voice available (avoiding robotic low-quality voices)
        selectBestLocalVoice(engine, locale)
        engine.setSpeechRate(rate)
        engine.speak(cleaned, TextToSpeech.QUEUE_FLUSH, null, "gazelex_${System.currentTimeMillis()}")
        onStatus?.invoke(null)
    }

    private fun selectBestLocalVoice(engine: TextToSpeech, targetLocale: Locale) {
        runCatching {
            val voices = engine.voices ?: return
            val matching = voices.filter { v ->
                v.locale.language.equals(targetLocale.language, ignoreCase = true) &&
                    !v.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
            }
            if (matching.isEmpty()) return

            // Prefer exact country match, offline-capable, and highest Voice quality
            val best = matching.maxWithOrNull(
                compareBy<Voice>(
                    { if (it.locale.country.equals(targetLocale.country, ignoreCase = true)) 1 else 0 },
                    { if (!it.isNetworkConnectionRequired) 1 else 0 },
                    { it.quality },
                    { -it.latency }
                )
            )
            if (best != null) {
                engine.voice = best
            }
        }
    }

    private fun playAudioFile(file: File, rate: Float, onResult: (String?) -> Unit) {
        try {
            stopMediaPlayer()
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(file.absolutePath)
                prepare()
                if (kotlin.math.abs(rate - 1.0f) > 0.03f) {
                    runCatching {
                        playbackParams = PlaybackParams().setSpeed(rate)
                    }
                }
                setOnCompletionListener { player ->
                    runCatching { player.release() }
                    if (mediaPlayer === player) mediaPlayer = null
                }
                setOnErrorListener { player, _, _ ->
                    runCatching { player.release() }
                    if (mediaPlayer === player) mediaPlayer = null
                    true
                }
                start()
            }
            mediaPlayer = mp
            onResult(null)
        } catch (e: Exception) {
            stopMediaPlayer()
            onResult(e.message ?: "音訊播放失敗")
        }
    }

    private fun cacheBaseName(text: String, voiceName: String, langMode: String): String {
        return WavAudioHelper.sha256Hex("${voiceName.lowercase()}|${langMode.uppercase()}|${text.trim()}")
    }

    private fun findCachedAudioFile(text: String, voiceName: String, langMode: String): File? {
        val base = cacheBaseName(text, voiceName, langMode)
        val wav = File(cacheDir, "$base.wav")
        if (wav.exists()) return wav
        val mp3 = File(cacheDir, "$base.mp3")
        if (mp3.exists()) return mp3
        return null
    }

    private fun writeCacheFile(
        text: String,
        voiceName: String,
        langMode: String,
        ext: String,
        bytes: ByteArray
    ): File {
        cacheDir.mkdirs()
        val base = cacheBaseName(text, voiceName, langMode)
        val finalFile = File(cacheDir, "$base.$ext")
        val tmpFile = File(cacheDir, "$base.$ext.tmp")
        FileOutputStream(tmpFile).use { it.write(bytes) }
        if (finalFile.exists()) finalFile.delete()
        tmpFile.renameTo(finalFile)
        return finalFile
    }

    private fun pruneCacheIfNeeded(maxBytes: Long = 60L * 1024 * 1024) {
        val files = cacheDir.listFiles()?.filter { it.isFile } ?: return
        var total = files.sumOf { it.length() }
        if (total <= maxBytes) return
        val sortedOldest = files.sortedBy { it.lastModified() }
        for (f in sortedOldest) {
            if (total <= (maxBytes * 0.75).toLong()) break
            total -= f.length()
            f.delete()
        }
    }

    fun getAudioCacheSummary(): Pair<Int, Long> {
        val files = cacheDir.listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") } ?: return 0 to 0L
        return files.size to files.sumOf { it.length() }
    }

    fun clearAudioCache(): Int {
        val files = cacheDir.listFiles() ?: return 0
        var deleted = 0
        for (f in files) {
            if (f.delete()) deleted++
        }
        return deleted
    }

    private fun stopMediaPlayer() {
        runCatching {
            mediaPlayer?.let { mp ->
                if (mp.isPlaying) mp.stop()
                mp.release()
            }
        }
        mediaPlayer = null
    }

    private fun stopPlaybackOnly() {
        stopMediaPlayer()
        runCatching { tts?.stop() }
    }

    fun stop() {
        requestSeq.incrementAndGet()
        stopPlaybackOnly()
    }

    fun shutdown() {
        requestSeq.incrementAndGet()
        ready = false
        stopMediaPlayer()
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        executor.shutdownNow()
    }

    private fun chooseLocale(text: String): Locale {
        return when (prefs.ttsLangMode) {
            "EN_US" -> Locale.US
            "EN_GB" -> Locale.UK
            "EN_AU" -> Locale("en", "AU")
            "JA_JP" -> Locale.JAPANESE
            "ZH_TW" -> Locale.TAIWAN
            else -> detectLocale(text)
        }
    }

    companion object {
        fun detectLocale(text: String): Locale {
            var hasKana = false
            var hasCjk = false
            var hasLatin = false
            for (ch in text) {
                when (ch.code) {
                    in 0x3040..0x30FF, in 0x31F0..0x31FF -> hasKana = true
                    in 0x4E00..0x9FFF -> hasCjk = true
                    in 'A'.code..'Z'.code, in 'a'.code..'z'.code -> hasLatin = true
                }
            }
            return when {
                hasKana -> Locale.JAPANESE
                hasLatin -> Locale.US
                hasCjk -> Locale.TAIWAN
                else -> Locale.US
            }
        }
    }
}
