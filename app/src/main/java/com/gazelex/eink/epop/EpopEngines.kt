package com.gazelex.eink.epop

import com.gazelex.eink.data.Prefs
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Epop-style 20-question adaptive CEFR A1–C2 placement test engine.
 */
class PlacementTestEngine(val totalQuestions: Int = 20) {
    private var currentRating: Double = 1.5 // 0.0 (A1) .. 5.0 (C2), starts at A2/B1 boundary
    var answeredCount: Int = 0
        private set
    var correctCount: Int = 0
        private set
    private val historyLevels = mutableListOf<Double>()

    val isFinished: Boolean
        get() = answeredCount >= totalQuestions

    fun nextLevelIndex(): Int = currentRating.roundToInt().coerceIn(0, 5)

    fun recordAnswer(correct: Boolean) {
        if (isFinished) return
        answeredCount++
        if (correct) correctCount++
        // Step size narrows slightly over 20 questions for accurate convergence
        val step = if (answeredCount <= 6) 0.75 else if (answeredCount <= 13) 0.45 else 0.30
        currentRating = if (correct) {
            (currentRating + step).coerceAtMost(5.2)
        } else {
            (currentRating - step * 1.15).coerceAtLeast(0.0)
        }
        historyLevels.add(currentRating)
    }

    data class PlacementResult(
        val cefr: String,
        val levelIndex: Int,
        val estimatedVocab: Int,
        val recommendedDeckPrefix: String,
        val summary: String
    )

    fun computeResult(): PlacementResult {
        val avgTail = if (historyLevels.size >= 6) {
            historyLevels.takeLast(6).average()
        } else {
            currentRating
        }
        val idx = avgTail.roundToInt().coerceIn(0, 5)
        val cefr = CEFR_LABELS[idx]
        val estVocab = when (idx) {
            0 -> 1200 + correctCount * 35
            1 -> 2400 + correctCount * 45
            2 -> 4200 + correctCount * 60
            3 -> 6500 + correctCount * 80
            4 -> 9200 + correctCount * 100
            else -> 12500 + correctCount * 120
        }
        val deckPrefix = "Lv.${idx + 1}"
        val advice = when (idx) {
            0 -> "建議先從「Lv.1 基礎核心字彙」打好日常高頻字底子，搭配 Epop 基礎文法重組。"
            1 -> "已具備基礎語感，建議主攻「Lv.2 高中學測與 Oxford 3000 核心」並多練聽力跟讀。"
            2 -> "中級程度！建議從「Lv.3 多益與大學常用字」切入，並搭配 AI 情境會話提升流暢度。"
            3 -> "中高級程度！建議挑戰「Lv.4 進階學術與研究所」與進階分詞／假設語氣文法。"
            4 -> "高級程度！建議主攻「Lv.5 托福與雅思核心」，搭配跨 App 閱讀原版書籍查字。"
            else -> "精通級別！建議挑戰「Lv.6 GRE 高階詞彙」並善用 AI 深入解析近義詞微差。"
        }
        return PlacementResult(
            cefr = cefr,
            levelIndex = idx,
            estimatedVocab = estVocab,
            recommendedDeckPrefix = deckPrefix,
            summary = "評估等級：CEFR $cefr（答對 $correctCount / $answeredCount 題）\n預估字彙量：約 $estVocab 字\n推薦單字本：$deckPrefix\n\n$advice"
        )
    }

    companion object {
        val CEFR_LABELS = listOf("A1", "A2", "B1", "B2", "C1", "C2")
    }
}

/**
 * Epop-style gamification: XP, daily goal progress, streak counter, and offline League rank.
 */
object GamificationEngine {

    data class Status(
        val xp: Int,
        val streakDays: Int,
        val dailyDone: Int,
        val dailyGoal: Int,
        val leagueName: String,
        val nextLeagueXp: Int,
        val cefr: String
    )

    fun leagueForXp(xp: Int): Pair<String, Int> = when {
        xp < 200 -> "青銅聯賽" to 200
        xp < 600 -> "白銀聯賽" to 600
        xp < 1500 -> "黃金聯賽" to 1500
        xp < 3000 -> "白金聯賽" to 3000
        xp < 6000 -> "鑽石聯賽" to 6000
        else -> "大師聯賽" to xp
    }

    fun getStatus(prefs: Prefs, todayStr: String = currentDateString()): Status {
        val dailyDone = if (prefs.dailyDoneDate == todayStr) prefs.dailyDoneCount else 0
        val (league, nextXp) = leagueForXp(prefs.totalXp)
        return Status(
            xp = prefs.totalXp,
            streakDays = prefs.streakDays,
            dailyDone = dailyDone,
            dailyGoal = prefs.dailyGoalTarget,
            leagueName = league,
            nextLeagueXp = nextXp,
            cefr = prefs.cefrLevel
        )
    }

    /**
     * Awards XP for completing a learning action and updates daily goal + streak.
     * Returns total XP earned including any daily-goal completion bonus.
     */
    fun recordActivity(
        prefs: Prefs,
        baseXp: Int = 10,
        countTowardsGoal: Int = 1,
        todayStr: String = currentDateString(),
        yesterdayStr: String = yesterdayDateString()
    ): Int {
        // Update streak
        if (prefs.lastStudyDate != todayStr) {
            prefs.streakDays = if (prefs.lastStudyDate == yesterdayStr) {
                prefs.streakDays + 1
            } else {
                1
            }
            prefs.lastStudyDate = todayStr
        }

        // Update daily counter
        val prevDone = if (prefs.dailyDoneDate == todayStr) prefs.dailyDoneCount else 0
        val newDone = prevDone + countTowardsGoal
        prefs.dailyDoneDate = todayStr
        prefs.dailyDoneCount = newDone

        // Daily goal completion bonus (+25 XP once per day)
        val goal = prefs.dailyGoalTarget
        val bonus = if (prevDone < goal && newDone >= goal) 25 else 0
        val earned = baseXp + bonus
        prefs.totalXp = prefs.totalXp + earned
        return earned
    }

    fun currentDateString(): String {
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Calendar.getInstance().time)
    }

    fun yesterdayDateString(): String {
        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_YEAR, -1)
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
    }
}

/**
 * Evaluates spoken transcript against a target English sentence for Epop listening/shadowing practice.
 */
object SpeakingEvaluator {

    data class Evaluation(
        val accuracyPercent: Int,
        val matchedCount: Int,
        val totalWords: Int,
        val annotatedDiff: String,
        val missedWords: List<String>
    )

    fun evaluate(targetSentence: String, spokenTranscript: String): Evaluation {
        val targetWords = tokenizeNormalized(targetSentence)
        val spokenWords = tokenizeNormalized(spokenTranscript)
        if (targetWords.isEmpty()) {
            return Evaluation(0, 0, 0, "", emptyList())
        }

        // Longest Common Subsequence (LCS) alignment so extra/skipped words don't shift everything off
        val m = targetWords.size
        val n = spokenWords.size
        val dp = Array(m + 1) { IntArray(n + 1) }
        for (i in m - 1 downTo 0) {
            for (j in n - 1 downTo 0) {
                dp[i][j] = if (targetWords[i] == spokenWords[j]) {
                    dp[i + 1][j + 1] + 1
                } else {
                    maxOf(dp[i + 1][j], dp[i][j + 1])
                }
            }
        }

        val matchedFlags = BooleanArray(m)
        var i = 0
        var j = 0
        while (i < m && j < n) {
            when {
                targetWords[i] == spokenWords[j] -> {
                    matchedFlags[i] = true
                    i++
                    j++
                }
                dp[i + 1][j] >= dp[i][j + 1] -> i++
                else -> j++
            }
        }

        val displayWords = targetSentence.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        val missed = mutableListOf<String>()
        val diffParts = mutableListOf<String>()
        var matched = 0

        for (k in targetWords.indices) {
            val label = displayWords.getOrNull(k) ?: targetWords[k]
            if (matchedFlags[k]) {
                matched++
                diffParts.add("✓$label")
            } else {
                missed.add(label)
                diffParts.add("【✗$label】")
            }
        }

        val pct = ((matched * 100.0) / m).roundToInt().coerceIn(0, 100)
        return Evaluation(
            accuracyPercent = pct,
            matchedCount = matched,
            totalWords = m,
            annotatedDiff = diffParts.joinToString("  "),
            missedWords = missed
        )
    }

    fun tokenizeNormalized(sentence: String): List<String> {
        return sentence.lowercase()
            .replace("’", "'")
            .split(Regex("\\s+"))
            .map { it.replace(Regex("[^a-z0-9']"), "") }
            .filter { it.isNotEmpty() }
    }
}

/**
 * Splits English sentences into tap-to-assemble word tiles and checks assembled answers.
 */
object SentenceAssembler {
    fun splitIntoTiles(sentence: String): List<String> {
        return sentence.trim()
            .split(Regex("\\s+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }

    fun isMatch(targetSentence: String, assembledTokens: List<String>): Boolean {
        val expected = SpeakingEvaluator.tokenizeNormalized(targetSentence)
        val actual = SpeakingEvaluator.tokenizeNormalized(assembledTokens.joinToString(" "))
        return expected.isNotEmpty() && expected == actual
    }
}
