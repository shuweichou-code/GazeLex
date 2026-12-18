package com.gazelex.eink.data

import android.content.Context
import android.content.SharedPreferences

class Prefs(context: Context) {
    private val sp: SharedPreferences =
        context.getSharedPreferences("gazelex_prefs", Context.MODE_PRIVATE)

    var fontScaleIndex: Int
        get() = sp.getInt("font_scale_index", 1).coerceIn(0, 3)
        set(value) = sp.edit().putInt("font_scale_index", value.coerceIn(0, 3)).apply()

    val fontScaleMultiplier: Float
        get() = when (fontScaleIndex) {
            0 -> 0.88f
            1 -> 1.0f
            2 -> 1.18f
            else -> 1.35f
        }

    var ttsLangMode: String
        get() = sp.getString("tts_lang_mode", "AUTO") ?: "AUTO"
        set(value) = sp.edit().putString("tts_lang_mode", value).apply()

    var ttsSpeechRate: Float
        get() = sp.getFloat("tts_speech_rate", 0.95f)
        set(value) = sp.edit().putFloat("tts_speech_rate", value).apply()

    var autoSpeakOnCard: Boolean
        get() = sp.getBoolean("auto_speak_on_card", false)
        set(value) = sp.edit().putBoolean("auto_speak_on_card", value).apply()

    var stylusOnlyMode: Boolean
        get() = sp.getBoolean("stylus_only_mode", false)
        set(value) = sp.edit().putBoolean("stylus_only_mode", value).apply()

    /**
     * Active study deck for Flashcard / Quiz / Handwriting.
     * Defaults to Deck 2 (Lv.1 基礎核心字彙) so users can study immediately out of the box.
     */
    var activeDeckId: Long
        get() = sp.getLong("active_deck_id", 2L)
        set(value) = sp.edit().putLong("active_deck_id", value).apply()

    var dailyNewCardLimit: Int
        get() = sp.getInt("daily_new_card_limit", 20).coerceIn(5, 100)
        set(value) = sp.edit().putInt("daily_new_card_limit", value.coerceIn(5, 100)).apply()

    var starterSeeded: Boolean
        get() = sp.getBoolean("starter_seeded_v2", false)
        set(value) = sp.edit().putBoolean("starter_seeded_v2", value).apply()
}
