package com.gazelex.eink.tts

import android.content.Context
import android.speech.tts.TextToSpeech
import com.gazelex.eink.data.Prefs
import java.util.Locale

class TtsManager(
    context: Context,
    private val prefs: Prefs
) : TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = TextToSpeech(context.applicationContext, this)
    @Volatile
    private var ready: Boolean = false
    private var lastError: String? = null

    override fun onInit(status: Int) {
        ready = (status == TextToSpeech.SUCCESS)
        if (!ready) {
            lastError = "此閱讀器尚未安裝離線語音引擎（TTS），請至系統設定安裝語音資料包。"
        }
    }

    fun isReady(): Boolean = ready

    fun speak(text: String, speechRateOverride: Float? = null, onStatus: ((String?) -> Unit)? = null) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return
        val engine = tts
        if (!ready || engine == null) {
            onStatus?.invoke(lastError ?: "語音引擎初始化中，請稍候再試")
            return
        }

        val locale = chooseLocale(cleaned)
        val langResult = engine.setLanguage(locale)
        if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
            // Fallback to US English or system default
            val fallback = engine.setLanguage(Locale.US)
            if (fallback == TextToSpeech.LANG_MISSING_DATA || fallback == TextToSpeech.LANG_NOT_SUPPORTED) {
                onStatus?.invoke("裝置缺少 ${locale.displayName} 離線語音包，請至系統設定 → 語言與輸入法 → 文字轉語音下載")
                return
            }
        }

        val rate = (speechRateOverride ?: prefs.ttsSpeechRate).coerceIn(0.5f, 2.0f)
        engine.setSpeechRate(rate)
        engine.speak(cleaned, TextToSpeech.QUEUE_FLUSH, null, "gazelex_${System.currentTimeMillis()}")
        onStatus?.invoke(null)
    }

    fun stop() {
        tts?.stop()
    }

    fun shutdown() {
        ready = false
        tts?.stop()
        tts?.shutdown()
        tts = null
    }

    private fun chooseLocale(text: String): Locale {
        return when (prefs.ttsLangMode) {
            "EN_US" -> Locale.US
            "EN_GB" -> Locale.UK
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
