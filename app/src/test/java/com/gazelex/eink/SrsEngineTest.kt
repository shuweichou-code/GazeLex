package com.gazelex.eink

import com.gazelex.eink.data.SrsRating
import com.gazelex.eink.data.VocabCard
import com.gazelex.eink.srs.SrsEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SrsEngineTest {

    private val now = 1_700_000_000_000L

    @Test
    fun sm2ProgressionOnGoodRatings() {
        var card = VocabCard(id = 1, deckId = 1, word = "ephemeral", meaning = "短暫的")

        // First Good -> 1 day
        card = SrsEngine.applyReview(card, SrsRating.GOOD, now)
        assertEquals(1, card.repetitions)
        assertEquals(1, card.intervalDays)
        assertEquals(now + SrsEngine.ONE_DAY_MS, card.dueAtMillis)

        // Second Good -> 6 days
        card = SrsEngine.applyReview(card, SrsRating.GOOD, now)
        assertEquals(2, card.repetitions)
        assertEquals(6, card.intervalDays)

        // Third Good -> 6 * 2.5 = 15 days
        card = SrsEngine.applyReview(card, SrsRating.GOOD, now)
        assertEquals(3, card.repetitions)
        assertEquals(15, card.intervalDays)
    }

    @Test
    fun againResetsRepetitionsAndEnforcesMinEase() {
        var card = VocabCard(
            id = 2,
            deckId = 1,
            word = "ubiquitous",
            meaning = "無處不在的",
            repetitions = 4,
            easeFactor = 1.4,
            intervalDays = 20,
            lapseCount = 1
        )
        card = SrsEngine.applyReview(card, SrsRating.AGAIN, now)
        assertEquals(0, card.repetitions)
        assertEquals(0, card.intervalDays)
        assertEquals(2, card.lapseCount)
        assertEquals(1.3, card.easeFactor, 0.001)
        assertEquals(now + 10 * SrsEngine.ONE_MINUTE_MS, card.dueAtMillis)
    }

    @Test
    fun easyBoostsEaseAndInterval() {
        val card = VocabCard(id = 3, deckId = 1, word = "concise", meaning = "簡潔的")
        val updated = SrsEngine.applyReview(card, SrsRating.EASY, now)
        assertEquals(1, updated.repetitions)
        assertEquals(4, updated.intervalDays)
        assertTrue(updated.easeFactor > 2.5)
    }

    @Test
    fun previewLabelsMatchRatings() {
        val card = VocabCard(id = 4, deckId = 1, word = "recall", meaning = "回想")
        val previews = SrsEngine.previewLabels(card, now)
        assertEquals("10分鐘", previews[SrsRating.AGAIN])
        assertEquals("1天", previews[SrsRating.HARD])
        assertEquals("1天", previews[SrsRating.GOOD])
        assertEquals("4天", previews[SrsRating.EASY])
    }
}
