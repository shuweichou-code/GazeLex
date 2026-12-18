package com.gazelex.eink.srs

import com.gazelex.eink.data.SrsRating
import com.gazelex.eink.data.VocabCard
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure Kotlin SM-2 Spaced Repetition engine tailored for offline E-Ink flashcard review.
 */
object SrsEngine {

    const val ONE_MINUTE_MS = 60_000L
    const val ONE_DAY_MS = 86_400_000L
    private const val MIN_EASE = 1.3
    private const val MAX_INTERVAL_DAYS = 3650

    data class ReviewOutcome(
        val repetitions: Int,
        val easeFactor: Double,
        val intervalDays: Int,
        val dueAtMillis: Long,
        val lapseCount: Int,
        val displayLabel: String
    )

    fun evaluate(card: VocabCard, rating: SrsRating, nowMillis: Long = System.currentTimeMillis()): ReviewOutcome {
        val prevEase = card.easeFactor.coerceAtLeast(MIN_EASE)
        val prevInterval = card.intervalDays.coerceAtLeast(0)
        val prevReps = card.repetitions.coerceAtLeast(0)

        return when (rating) {
            SrsRating.AGAIN -> {
                val newEase = max(MIN_EASE, prevEase - 0.20)
                val due = nowMillis + 10 * ONE_MINUTE_MS
                ReviewOutcome(
                    repetitions = 0,
                    easeFactor = round2(newEase),
                    intervalDays = 0,
                    dueAtMillis = due,
                    lapseCount = card.lapseCount + 1,
                    displayLabel = "10分鐘"
                )
            }

            SrsRating.HARD -> {
                val newEase = max(MIN_EASE, prevEase - 0.15)
                val nextDays = when {
                    prevReps == 0 -> 1
                    prevInterval <= 1 -> 1
                    else -> max(prevInterval + 1, (prevInterval * 1.2).roundToInt())
                }.coerceAtMost(MAX_INTERVAL_DAYS)

                ReviewOutcome(
                    repetitions = max(1, prevReps),
                    easeFactor = round2(newEase),
                    intervalDays = nextDays,
                    dueAtMillis = nowMillis + nextDays * ONE_DAY_MS,
                    lapseCount = card.lapseCount,
                    displayLabel = formatDays(nextDays)
                )
            }

            SrsRating.GOOD -> {
                val nextReps = prevReps + 1
                val nextDays = when (prevReps) {
                    0 -> 1
                    1 -> 6
                    else -> max(prevInterval + 1, (prevInterval * prevEase).roundToInt())
                }.coerceAtMost(MAX_INTERVAL_DAYS)

                ReviewOutcome(
                    repetitions = nextReps,
                    easeFactor = round2(prevEase),
                    intervalDays = nextDays,
                    dueAtMillis = nowMillis + nextDays * ONE_DAY_MS,
                    lapseCount = card.lapseCount,
                    displayLabel = formatDays(nextDays)
                )
            }

            SrsRating.EASY -> {
                val newEase = prevEase + 0.15
                val nextReps = prevReps + 1
                val nextDays = when (prevReps) {
                    0 -> 4
                    1 -> 10
                    else -> max(prevInterval + 2, (prevInterval * newEase * 1.3).roundToInt())
                }.coerceAtMost(MAX_INTERVAL_DAYS)

                ReviewOutcome(
                    repetitions = nextReps,
                    easeFactor = round2(newEase),
                    intervalDays = nextDays,
                    dueAtMillis = nowMillis + nextDays * ONE_DAY_MS,
                    lapseCount = card.lapseCount,
                    displayLabel = formatDays(nextDays)
                )
            }
        }
    }

    fun applyReview(card: VocabCard, rating: SrsRating, nowMillis: Long = System.currentTimeMillis()): VocabCard {
        val outcome = evaluate(card, rating, nowMillis)
        return card.copy(
            repetitions = outcome.repetitions,
            easeFactor = outcome.easeFactor,
            intervalDays = outcome.intervalDays,
            dueAtMillis = outcome.dueAtMillis,
            lapseCount = outcome.lapseCount,
            lastReviewedAt = nowMillis
        )
    }

    fun previewLabels(card: VocabCard, nowMillis: Long = System.currentTimeMillis()): Map<SrsRating, String> {
        return SrsRating.values().associateWith { rating ->
            evaluate(card, rating, nowMillis).displayLabel
        }
    }

    fun formatDays(days: Int): String {
        return when {
            days <= 0 -> "10分鐘"
            days < 14 -> "${days}天"
            days < 60 -> "${(days / 7.0).let { if (it % 1.0 == 0.0) it.toInt().toString() else String.format("%.1f", it) }}週"
            days < 365 -> "${String.format("%.1f", days / 30.0)}月"
            else -> "${String.format("%.1f", days / 365.0)}年"
        }
    }

    private fun round2(value: Double): Double = (value * 100.0).roundToInt() / 100.0
}
