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

    var activeDeckId: Long
        get() = sp.getLong("active_deck_id", 2L)
        set(value) = sp.edit().putLong("active_deck_id", value).apply()

    var dailyNewCardLimit: Int
        get() = sp.getInt("daily_new_card_limit", 20).coerceIn(5, 100)
        set(value) = sp.edit().putInt("daily_new_card_limit", value.coerceIn(5, 100)).apply()

    var starterSeeded: Boolean
        get() = sp.getBoolean("starter_seeded_v3", false)
        set(value) = sp.edit().putBoolean("starter_seeded_v3", value).apply()

    // ==================== GEMINI FREE API & HD VOICE SETTINGS ====================

    var geminiApiKey: String
        get() = sp.getString("gemini_api_key", "")?.trim().orEmpty()
        set(value) = sp.edit().putString("gemini_api_key", value.trim()).apply()

    var geminiModel: String
        get() = sp.getString("gemini_model", "gemini-3.8-flash")?.trim().takeIf { !it.isNullOrEmpty() }
            ?: "gemini-3.8-flash"
        set(value) = sp.edit().putString("gemini_model", value.trim()).apply()

    var hdVoiceEnabled: Boolean
        get() = sp.getBoolean("hd_voice_enabled", true)
        set(value) = sp.edit().putBoolean("hd_voice_enabled", value).apply()

    var geminiVoiceName: String
        get() = sp.getString("gemini_voice_name", "Kore")?.trim().takeIf { !it.isNullOrEmpty() } ?: "Kore"
        set(value) = sp.edit().putString("gemini_voice_name", value.trim()).apply()

    var geminiTtsModel: String
        get() = sp.getString("gemini_tts_model", "gemini-3.8-flash-lite-tts")?.trim().takeIf { !it.isNullOrEmpty() }
            ?: "gemini-3.8-flash-lite-tts"
        set(value) = sp.edit().putString("gemini_tts_model", value.trim()).apply()

    fun hasGeminiKey(): Boolean = geminiApiKey.isNotBlank()

    // ==================== EPOP GAMIFICATION & CEFR ====================

    var cefrLevel: String
        get() = sp.getString("epop_cefr_level", "B1") ?: "B1"
        set(value) = sp.edit().putString("epop_cefr_level", value).apply()

    var estimatedVocabSize: Int
        get() = sp.getInt("epop_est_vocab", 0)
        set(value) = sp.edit().putInt("epop_est_vocab", value).apply()

    var totalXp: Int
        get() = sp.getInt("epop_total_xp", 0)
        set(value) = sp.edit().putInt("epop_total_xp", value.coerceAtLeast(0)).apply()

    var streakDays: Int
        get() = sp.getInt("epop_streak_days", 0)
        set(value) = sp.edit().putInt("epop_streak_days", value.coerceAtLeast(0)).apply()

    var lastStudyDate: String
        get() = sp.getString("epop_last_study_date", "") ?: ""
        set(value) = sp.edit().putString("epop_last_study_date", value).apply()

    var dailyGoalTarget: Int
        get() = sp.getInt("epop_daily_goal", 20).coerceIn(5, 100)
        set(value) = sp.edit().putInt("epop_daily_goal", value.coerceIn(5, 100)).apply()

    var dailyDoneCount: Int
        get() = sp.getInt("epop_daily_done_count", 0)
        set(value) = sp.edit().putInt("epop_daily_done_count", value.coerceAtLeast(0)).apply()

    var dailyDoneDate: String
        get() = sp.getString("epop_daily_done_date", "") ?: ""
        set(value) = sp.edit().putString("epop_daily_done_date", value).apply()

    // ==================== PLAN A (20-MIN EPOP + TOKO DAILY LOOP) ====================

    var planADate: String
        get() = sp.getString("plan_a_date", "") ?: ""
        set(value) = sp.edit().putString("plan_a_date", value).apply()

    var planAPhase1Sec: Int
        get() = sp.getInt("plan_a_phase1_sec", 0)
        set(value) = sp.edit().putInt("plan_a_phase1_sec", value.coerceAtLeast(0)).apply()

    var planAPhase2Sec: Int
        get() = sp.getInt("plan_a_phase2_sec", 0)
        set(value) = sp.edit().putInt("plan_a_phase2_sec", value.coerceAtLeast(0)).apply()

    var planAPhase3Sec: Int
        get() = sp.getInt("plan_a_phase3_sec", 0)
        set(value) = sp.edit().putInt("plan_a_phase3_sec", value.coerceAtLeast(0)).apply()

    var planAEpopDone: Int
        get() = sp.getInt("plan_a_epop_done", 0)
        set(value) = sp.edit().putInt("plan_a_epop_done", value.coerceAtLeast(0)).apply()

    var planATokoTurns: Int
        get() = sp.getInt("plan_a_toko_turns", 0)
        set(value) = sp.edit().putInt("plan_a_toko_turns", value.coerceAtLeast(0)).apply()

    var planACompletedToday: Boolean
        get() = sp.getBoolean("plan_a_completed_today", false)
        set(value) = sp.edit().putBoolean("plan_a_completed_today", value).apply()

    var planATargetsJson: String
        get() = sp.getString("plan_a_targets_json", "[]") ?: "[]"
        set(value) = sp.edit().putString("plan_a_targets_json", value).apply()

    var planACorrectionsJson: String
        get() = sp.getString("plan_a_corrections_json", "[]") ?: "[]"
        set(value) = sp.edit().putString("plan_a_corrections_json", value).apply()

    var tokoAutoSpeakReply: Boolean
        get() = sp.getBoolean("toko_auto_speak_reply", true)
        set(value) = sp.edit().putBoolean("toko_auto_speak_reply", value).apply()
}
