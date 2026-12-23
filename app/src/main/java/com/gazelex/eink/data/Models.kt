package com.gazelex.eink.data

data class DictionaryInfo(
    val id: Long,
    val name: String,
    val format: String,
    val entryCount: Int,
    val enabled: Boolean,
    val createdAt: Long
)

data class DictEntry(
    val id: Long = 0,
    val dictId: Long = 0,
    val dictName: String = "",
    val word: String,
    val phonetic: String = "",
    val definition: String,
    val example: String = ""
)

data class Deck(
    val id: Long,
    val name: String,
    val description: String = "",
    val cardCount: Int = 0,
    val dueCount: Int = 0,
    val newCount: Int = 0,
    val createdAt: Long = 0L
)

data class VocabCard(
    val id: Long = 0,
    val deckId: Long,
    val word: String,
    val phonetic: String = "",
    val meaning: String,
    val example: String = "",
    val note: String = "",
    val tags: String = "",
    val repetitions: Int = 0,
    val easeFactor: Double = 2.5,
    val intervalDays: Int = 0,
    val dueAtMillis: Long = 0L,
    val lapseCount: Int = 0,
    val lastReviewedAt: Long = 0L,
    val createdAt: Long = System.currentTimeMillis()
)

data class LookupHistoryItem(
    val word: String,
    val lookedUpAt: Long
)

enum class SrsRating {
    AGAIN,
    HARD,
    GOOD,
    EASY
}

data class MistakeItem(
    val id: Long = 0,
    val kind: String, // "VOCAB", "GRAMMAR", "LISTENING"
    val itemKey: String,
    val prompt: String,
    val answer: String,
    val explanation: String = "",
    val missCount: Int = 1,
    val lastMissedAt: Long = System.currentTimeMillis()
)

