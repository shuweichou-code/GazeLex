package com.gazelex.eink.epop

import com.gazelex.eink.data.Prefs
import org.json.JSONArray
import org.json.JSONObject

/**
 * Manages "方案 A：每日 20 分鐘 Epop ＋ Toko 實戰訓練營":
 * - Phase 1 (前 8 分鐘｜480s): Epop input & foundation (vocab cloze / grammar / shadowing)
 *   + collect 1–2 practical daily target words/expressions.
 * - Phase 2 (後 10 分鐘｜600s): Toko contextual voice roleplay deliberately using today's target words,
 *   with instant correction, native upgrades, and stuck-word Chinese lookup.
 * - Phase 3 (最後 2 分鐘｜120s): Quick replay & read-aloud muscle-memory drill of 2–3 AI-corrected sentences.
 */
object PlanASessionEngine {

    const val PHASE1_TARGET_SEC = 8 * 60   // 8 minutes
    const val PHASE2_TARGET_SEC = 10 * 60  // 10 minutes
    const val PHASE3_TARGET_SEC = 2 * 60   // 2 minutes
    const val MAX_DAILY_TARGETS = 5
    const val RECOMMENDED_TARGETS = 2
    const val RECOMMENDED_REVIEW_SENTENCES = 3

    enum class Phase(val index: Int, val shortLabel: String, val targetSeconds: Int) {
        INPUT(1, "①打底", PHASE1_TARGET_SEC),
        TOKO(2, "②Toko", PHASE2_TARGET_SEC),
        REVIEW(3, "③複習", PHASE3_TARGET_SEC)
    }

    data class DailyTargetWord(
        val word: String,
        val meaning: String = "",
        val usedInToko: Boolean = false
    )

    data class TokoCorrectionItem(
        val id: String,
        val scenarioTitle: String,
        val userOriginal: String,
        val correctedEnglish: String,
        val nativeUpgrade: String,
        val explanation: String,
        val practicedCount: Int = 0,
        val createdAt: Long = System.currentTimeMillis()
    ) {
        /** Best sentence to replay & shadow during the final 2-minute muscle-memory drill. */
        val bestSentence: String
            get() = nativeUpgrade.ifBlank { correctedEnglish }.ifBlank { userOriginal }
    }

    data class DailyProgress(
        val dateStr: String,
        val phase1Sec: Int,
        val phase2Sec: Int,
        val phase3Sec: Int,
        val epopDoneCount: Int,
        val tokoTurnCount: Int,
        val targets: List<DailyTargetWord>,
        val corrections: List<TokoCorrectionItem>,
        val completedToday: Boolean
    ) {
        val usedTargetCount: Int get() = targets.count { it.usedInToko }
        val practicedCorrectionCount: Int get() = corrections.count { it.practicedCount > 0 }
        val totalSec: Int get() = phase1Sec + phase2Sec + phase3Sec
    }

    fun ensureToday(prefs: Prefs, todayStr: String = GamificationEngine.currentDateString()) {
        if (prefs.planADate != todayStr) {
            prefs.planADate = todayStr
            prefs.planAPhase1Sec = 0
            prefs.planAPhase2Sec = 0
            prefs.planAPhase3Sec = 0
            prefs.planAEpopDone = 0
            prefs.planATokoTurns = 0
            prefs.planACompletedToday = false
            // Reset today's target words; keep recent corrections history so Phase 3 always has material if needed
            prefs.planATargetsJson = "[]"
        }
    }

    fun getProgress(prefs: Prefs, todayStr: String = GamificationEngine.currentDateString()): DailyProgress {
        ensureToday(prefs, todayStr)
        return DailyProgress(
            dateStr = todayStr,
            phase1Sec = prefs.planAPhase1Sec,
            phase2Sec = prefs.planAPhase2Sec,
            phase3Sec = prefs.planAPhase3Sec,
            epopDoneCount = prefs.planAEpopDone,
            tokoTurnCount = prefs.planATokoTurns,
            targets = parseTargetsJson(prefs.planATargetsJson),
            corrections = parseCorrectionsJson(prefs.planACorrectionsJson),
            completedToday = prefs.planACompletedToday
        )
    }

    fun addElapsedSeconds(prefs: Prefs, phase: Phase, deltaSeconds: Int, todayStr: String = GamificationEngine.currentDateString()) {
        if (deltaSeconds <= 0) return
        ensureToday(prefs, todayStr)
        val clamped = deltaSeconds.coerceAtMost(120)
        when (phase) {
            Phase.INPUT -> prefs.planAPhase1Sec += clamped
            Phase.TOKO -> prefs.planAPhase2Sec += clamped
            Phase.REVIEW -> prefs.planAPhase3Sec += clamped
        }
    }

    fun recordEpopExerciseDone(prefs: Prefs, todayStr: String = GamificationEngine.currentDateString()) {
        ensureToday(prefs, todayStr)
        prefs.planAEpopDone += 1
    }

    fun recordTokoTurn(prefs: Prefs, todayStr: String = GamificationEngine.currentDateString()) {
        ensureToday(prefs, todayStr)
        prefs.planATokoTurns += 1
    }

    fun addTargetWord(
        prefs: Prefs,
        word: String,
        meaning: String = "",
        todayStr: String = GamificationEngine.currentDateString()
    ): Boolean {
        val clean = word.trim()
        if (clean.isEmpty()) return false
        ensureToday(prefs, todayStr)
        val list = parseTargetsJson(prefs.planATargetsJson).toMutableList()
        if (list.any { it.word.equals(clean, ignoreCase = true) }) {
            return false
        }
        if (list.size >= MAX_DAILY_TARGETS) {
            list.removeAt(0)
        }
        list.add(DailyTargetWord(word = clean, meaning = meaning.trim(), usedInToko = false))
        prefs.planATargetsJson = serializeTargetsJson(list)
        return true
    }

    fun removeTargetWord(
        prefs: Prefs,
        word: String,
        todayStr: String = GamificationEngine.currentDateString()
    ) {
        ensureToday(prefs, todayStr)
        val list = parseTargetsJson(prefs.planATargetsJson)
            .filterNot { it.word.equals(word.trim(), ignoreCase = true) }
        prefs.planATargetsJson = serializeTargetsJson(list)
    }

    /**
     * Checks which daily target words/phrases were used in the learner's Toko utterance
     * (supports inflected forms such as negotiate -> negotiated/negotiating/negotiates)
     * and marks them as achieved. Returns newly achieved target words.
     */
    fun checkAndMarkTargetsUsed(
        prefs: Prefs,
        utterance: String,
        aiReportedUsed: List<String> = emptyList(),
        todayStr: String = GamificationEngine.currentDateString()
    ): List<String> {
        ensureToday(prefs, todayStr)
        val list = parseTargetsJson(prefs.planATargetsJson).toMutableList()
        if (list.isEmpty()) return emptyList()

        val newlyAchieved = mutableListOf<String>()
        val updated = list.map { target ->
            if (target.usedInToko) {
                target
            } else {
                val matchedLocal = matchesTargetWord(utterance, target.word)
                val matchedByAi = aiReportedUsed.any { it.equals(target.word, ignoreCase = true) }
                if (matchedLocal || matchedByAi) {
                    newlyAchieved.add(target.word)
                    target.copy(usedInToko = true)
                } else {
                    target
                }
            }
        }
        if (newlyAchieved.isNotEmpty()) {
            prefs.planATargetsJson = serializeTargetsJson(updated)
        }
        return newlyAchieved
    }

    /**
     * Flexible word/phrase detector for English target vocabulary inside a spoken/typed sentence.
     * Matches exact phrases as well as common English inflections (-s, -es, -ed, -d, -ing, -er, -est, -ly, -ies/-ied).
     */
    fun matchesTargetWord(utterance: String, target: String): Boolean {
        val cleanTarget = target.trim().lowercase()
        val cleanText = utterance.trim().lowercase().replace("’", "'")
        if (cleanTarget.isEmpty() || cleanText.isEmpty()) return false

        // Multi-word phrase: check direct substring or stem of first verb
        if (cleanTarget.contains(' ')) {
            if (cleanText.contains(cleanTarget)) return true
            val parts = cleanTarget.split(Regex("\\s+")).filter { it.isNotBlank() }
            if (parts.size >= 2) {
                val tail = parts.drop(1).joinToString("\\s+")
                val stem = stemPrefix(parts.first())
                val rx = Regex("\\b${Regex.escape(stem)}[a-z']{0,4}\\s+$tail\\b")
                return rx.containsMatchIn(cleanText)
            }
            return false
        }

        // Single word: exact boundary or stem inflection match
        val exactRx = Regex("\\b${Regex.escape(cleanTarget)}\\b")
        if (exactRx.containsMatchIn(cleanText)) return true

        val stem = stemPrefix(cleanTarget)
        if (stem.length >= 3) {
            val flexRx = Regex("\\b${Regex.escape(stem)}[a-z]{0,4}\\b")
            if (flexRx.containsMatchIn(cleanText)) return true
        }
        return false
    }

    private fun stemPrefix(word: String): String {
        return when {
            word.length > 4 && word.endsWith("e") -> word.dropLast(1)
            word.length > 4 && word.endsWith("y") -> word.dropLast(1)
            else -> word
        }
    }

    fun addTokoCorrection(
        prefs: Prefs,
        scenarioTitle: String,
        userOriginal: String,
        correctedEnglish: String,
        nativeUpgrade: String,
        explanation: String,
        todayStr: String = GamificationEngine.currentDateString()
    ): TokoCorrectionItem? {
        val best = nativeUpgrade.trim().ifBlank { correctedEnglish.trim() }
        if (best.isEmpty()) return null
        ensureToday(prefs, todayStr)

        val list = parseCorrectionsJson(prefs.planACorrectionsJson).toMutableList()
        // Deduplicate by bestSentence
        list.removeAll { it.bestSentence.equals(best, ignoreCase = true) }
        val item = TokoCorrectionItem(
            id = "toko_${System.currentTimeMillis()}_${list.size}",
            scenarioTitle = scenarioTitle,
            userOriginal = userOriginal.trim(),
            correctedEnglish = correctedEnglish.trim(),
            nativeUpgrade = nativeUpgrade.trim(),
            explanation = explanation.trim(),
            practicedCount = 0,
            createdAt = System.currentTimeMillis()
        )
        list.add(0, item)
        // Keep latest 15 Toko corrections
        val trimmed = list.take(15)
        prefs.planACorrectionsJson = serializeCorrectionsJson(trimmed)
        return item
    }

    fun markCorrectionPracticed(
        prefs: Prefs,
        correctionId: String,
        todayStr: String = GamificationEngine.currentDateString()
    ): Int {
        ensureToday(prefs, todayStr)
        val list = parseCorrectionsJson(prefs.planACorrectionsJson).map {
            if (it.id == correctionId) it.copy(practicedCount = it.practicedCount + 1) else it
        }
        prefs.planACorrectionsJson = serializeCorrectionsJson(list)
        val practicedNow = list.count { it.practicedCount > 0 }
        if (practicedNow >= 2 && !prefs.planACompletedToday) {
            prefs.planACompletedToday = true
        }
        return practicedNow
    }

    fun removeCorrection(prefs: Prefs, correctionId: String) {
        val list = parseCorrectionsJson(prefs.planACorrectionsJson).filterNot { it.id == correctionId }
        prefs.planACorrectionsJson = serializeCorrectionsJson(list)
    }

    fun formatMinutes(seconds: Int): String {
        val mins = seconds / 60
        val secs = seconds % 60
        return if (mins > 0) "${mins}分${secs.toString().padStart(2, '0')}秒" else "${secs}秒"
    }

    fun formatCompactMin(seconds: Int, targetSec: Int): String {
        val doneMin = (seconds / 60).coerceAtMost(targetSec / 60)
        val targetMin = targetSec / 60
        return "${doneMin}/${targetMin}分"
    }

    internal fun parseTargetsJson(raw: String): List<DailyTargetWord> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val w = o.optString("word").trim()
                    if (w.isNotEmpty()) {
                        add(
                            DailyTargetWord(
                                word = w,
                                meaning = o.optString("meaning"),
                                usedInToko = o.optBoolean("usedInToko", false)
                            )
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    internal fun serializeTargetsJson(list: List<DailyTargetWord>): String {
        val arr = JSONArray()
        for (item in list) {
            arr.put(
                JSONObject()
                    .put("word", item.word)
                    .put("meaning", item.meaning)
                    .put("usedInToko", item.usedInToko)
            )
        }
        return arr.toString()
    }

    internal fun parseCorrectionsJson(raw: String): List<TokoCorrectionItem> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id")
                    if (id.isNotEmpty()) {
                        add(
                            TokoCorrectionItem(
                                id = id,
                                scenarioTitle = o.optString("scenarioTitle"),
                                userOriginal = o.optString("userOriginal"),
                                correctedEnglish = o.optString("correctedEnglish"),
                                nativeUpgrade = o.optString("nativeUpgrade"),
                                explanation = o.optString("explanation"),
                                practicedCount = o.optInt("practicedCount", 0),
                                createdAt = o.optLong("createdAt", 0L)
                            )
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    internal fun serializeCorrectionsJson(list: List<TokoCorrectionItem>): String {
        val arr = JSONArray()
        for (item in list) {
            arr.put(
                JSONObject()
                    .put("id", item.id)
                    .put("scenarioTitle", item.scenarioTitle)
                    .put("userOriginal", item.userOriginal)
                    .put("correctedEnglish", item.correctedEnglish)
                    .put("nativeUpgrade", item.nativeUpgrade)
                    .put("explanation", item.explanation)
                    .put("practicedCount", item.practicedCount)
                    .put("createdAt", item.createdAt)
            )
        }
        return arr.toString()
    }
}
