package com.gazelex.eink.dict

/**
 * Lightweight offline morphological candidate generator for cross-app text lookup.
 * Helps match inflected English words (e.g., "studied" -> "study", "running" -> "run")
 * when the dictionary only stores base lemmas.
 */
object LemmaHelper {

    private val irregulars = mapOf(
        "went" to "go", "gone" to "go", "saw" to "see", "seen" to "see",
        "did" to "do", "done" to "do", "was" to "be", "were" to "be", "been" to "be",
        "had" to "have", "has" to "have", "took" to "take", "taken" to "take",
        "made" to "make", "came" to "come", "gave" to "give", "given" to "give",
        "wrote" to "write", "written" to "write", "spoke" to "speak", "spoken" to "speak",
        "thought" to "think", "brought" to "bring", "bought" to "buy", "taught" to "teach",
        "caught" to "catch", "found" to "find", "knew" to "know", "known" to "know",
        "began" to "begin", "begun" to "begin", "chose" to "choose", "chosen" to "choose",
        "broke" to "break", "broken" to "break", "fell" to "fall", "fallen" to "fall",
        "felt" to "feel", "kept" to "keep", "left" to "leave", "met" to "meet",
        "paid" to "pay", "said" to "say", "sent" to "send", "spent" to "spend",
        "stood" to "stand", "understood" to "understand", "held" to "hold",
        "children" to "child", "men" to "man", "women" to "woman", "people" to "person",
        "mice" to "mouse", "teeth" to "tooth", "feet" to "foot", "better" to "good",
        "best" to "good", "worse" to "bad", "worst" to "bad"
    )

    fun cleanQuery(raw: String): String {
        return raw.trim()
            .replace(Regex("^[\\p{Punct}「」『』（）()【】《》“”‘’\"'.,;:!?\\s]+"), "")
            .replace(Regex("[\\p{Punct}「」『』（）()【】《》“”‘’\"'.,;:!?\\s]+$"), "")
            .trim()
    }

    fun candidates(rawWord: String): List<String> {
        val cleaned = cleanQuery(rawWord)
        if (cleaned.isEmpty()) return emptyList()
        val lower = cleaned.lowercase()
        val result = LinkedHashSet<String>()
        result.add(lower)

        irregulars[lower]?.let { result.add(it) }

        // Only apply English suffix heuristics to ASCII alphabetic words
        if (lower.all { it in 'a'..'z' || it == '-' || it == '\'' } && lower.length > 3) {
            if (lower.endsWith("'s")) {
                result.add(lower.dropLast(2))
            }
            if (lower.endsWith("ies") && lower.length > 4) {
                result.add(lower.dropLast(3) + "y")
            }
            if (lower.endsWith("ves") && lower.length > 4) {
                result.add(lower.dropLast(3) + "f")
                result.add(lower.dropLast(3) + "fe")
            }
            if (lower.endsWith("es") && lower.length > 4) {
                result.add(lower.dropLast(2))
                result.add(lower.dropLast(1))
            }
            if (lower.endsWith("s") && !lower.endsWith("ss")) {
                result.add(lower.dropLast(1))
            }
            if (lower.endsWith("ied") && lower.length > 4) {
                result.add(lower.dropLast(3) + "y")
            }
            if (lower.endsWith("ed") && lower.length > 4) {
                val base = lower.dropLast(2)
                result.add(base)
                result.add(base + "e")
                if (base.length >= 2 && base[base.length - 1] == base[base.length - 2]) {
                    result.add(base.dropLast(1))
                }
            }
            if (lower.endsWith("ing") && lower.length > 5) {
                val base = lower.dropLast(3)
                result.add(base)
                result.add(base + "e")
                if (base.length >= 2 && base[base.length - 1] == base[base.length - 2]) {
                    result.add(base.dropLast(1))
                }
            }
            if (lower.endsWith("er") && lower.length > 4) {
                val base = lower.dropLast(2)
                result.add(base)
                result.add(base + "e")
            }
            if (lower.endsWith("est") && lower.length > 5) {
                val base = lower.dropLast(3)
                result.add(base)
                result.add(base + "e")
            }
            if (lower.endsWith("ly") && lower.length > 4) {
                val base = lower.dropLast(2)
                result.add(base)
                if (base.endsWith("i")) {
                    result.add(base.dropLast(1) + "y")
                }
            }
        }

        return result.toList()
    }
}
