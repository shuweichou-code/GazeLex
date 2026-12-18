package com.gazelex.eink.dict

import com.gazelex.eink.data.DictEntry
import com.gazelex.eink.data.VocabCard
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter

/**
 * Parses CSV, TSV, TXT (including Anki text exports) into VocabCards or DictEntries,
 * and exports decks to UTF-8 CSV (with BOM for Excel compatibility).
 */
object WordlistImporter {

    fun parseWordlist(
        inputStream: InputStream,
        deckId: Long,
        autoLookup: ((String) -> DictEntry?)? = null
    ): List<VocabCard> {
        val rawLines = BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8)).readLines()
        return parseWordlistLines(rawLines, deckId, autoLookup)
    }

    fun parseWordlistLines(
        rawLines: List<String>,
        deckId: Long,
        autoLookup: ((String) -> DictEntry?)? = null
    ): List<VocabCard> {
        if (rawLines.isEmpty()) return emptyList()

        // Strip UTF-8 BOM from first line
        val lines = rawLines.mapIndexed { idx, line ->
            if (idx == 0) line.removePrefix("\uFEFF") else line
        }

        // Check Anki text export directives like "#separator:tab"
        var forcedDelimiter: Char? = null
        val contentLines = mutableListOf<String>()
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.startsWith("#")) {
                val lower = trimmed.lowercase()
                when {
                    lower.startsWith("#separator:tab") -> forcedDelimiter = '\t'
                    lower.startsWith("#separator:comma") -> forcedDelimiter = ','
                    lower.startsWith("#separator:semicolon") -> forcedDelimiter = ';'
                }
                continue
            }
            contentLines.add(line)
        }
        if (contentLines.isEmpty()) return emptyList()

        val delimiter = forcedDelimiter ?: detectDelimiter(contentLines)
        val cards = mutableListOf<VocabCard>()

        for ((index, line) in contentLines.withIndex()) {
            val fields = if (delimiter != null) {
                parseDelimitedLine(line, delimiter)
            } else {
                parseFreeformTxtLine(line)
            }
            if (fields.isEmpty()) continue

            // Skip header row if detected on first line
            if (index == 0 && isHeaderRow(fields)) continue

            val word = HtmlCleaner.clean(fields[0]).trim()
            if (word.isEmpty()) continue

            var meaning = HtmlCleaner.clean(fields.getOrNull(1).orEmpty()).trim()
            var phonetic = HtmlCleaner.clean(fields.getOrNull(2).orEmpty()).trim()
            var example = HtmlCleaner.clean(fields.getOrNull(3).orEmpty()).trim()
            val tags = HtmlCleaner.clean(fields.getOrNull(4).orEmpty()).trim()

            // Handle common 3-column order: word, phonetic, meaning (if col 2 looks like /.../ or [...])
            if (fields.size >= 3 && looksLikePhonetic(meaning) && !looksLikePhonetic(phonetic)) {
                val tmp = meaning
                meaning = phonetic
                phonetic = tmp
            }

            // If user imported a plain word list (1 column), auto-enrich from installed offline dictionaries!
            if (meaning.isEmpty() && autoLookup != null) {
                val found = autoLookup(word)
                if (found != null) {
                    meaning = found.definition
                    if (phonetic.isEmpty()) phonetic = found.phonetic
                    if (example.isEmpty()) example = found.example
                } else {
                    meaning = "（尚未查到釋義，請匯入辭典或手動補充）"
                }
            }

            cards.add(
                VocabCard(
                    deckId = deckId,
                    word = word,
                    phonetic = phonetic,
                    meaning = meaning.ifEmpty { "（無釋義）" },
                    example = example,
                    tags = tags
                )
            )
        }
        return cards
    }

    fun parseDictionaryCsvTsv(inputStream: InputStream): List<DictEntry> {
        val rawLines = BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8)).readLines()
        if (rawLines.isEmpty()) return emptyList()
        val lines = rawLines.mapIndexed { idx, line ->
            if (idx == 0) line.removePrefix("\uFEFF") else line
        }.filter { it.isNotBlank() && !it.trimStart().startsWith("#") }
        if (lines.isEmpty()) return emptyList()

        val delimiter = detectDelimiter(lines) ?: '\t'
        val entries = mutableListOf<DictEntry>()
        for ((index, line) in lines.withIndex()) {
            val fields = parseDelimitedLine(line, delimiter)
            if (fields.size < 2) continue
            if (index == 0 && isHeaderRow(fields)) continue
            val word = HtmlCleaner.clean(fields[0]).trim()
            if (word.isEmpty()) continue

            val (phonetic, definition, example) = when {
                fields.size >= 4 -> Triple(
                    HtmlCleaner.clean(fields[1]),
                    HtmlCleaner.clean(fields[2]),
                    HtmlCleaner.clean(fields[3])
                )
                fields.size == 3 && looksLikePhonetic(fields[1]) -> Triple(
                    HtmlCleaner.clean(fields[1]),
                    HtmlCleaner.clean(fields[2]),
                    ""
                )
                fields.size == 3 -> Triple(
                    "",
                    HtmlCleaner.clean(fields[1]),
                    HtmlCleaner.clean(fields[2])
                )
                else -> Triple("", HtmlCleaner.clean(fields[1]), "")
            }

            if (definition.isNotEmpty()) {
                entries.add(DictEntry(word = word, phonetic = phonetic, definition = definition, example = example))
            }
        }
        return entries
    }

    fun exportCardsToCsv(cards: List<VocabCard>, outputStream: OutputStream) {
        OutputStreamWriter(outputStream, Charsets.UTF_8).use { writer ->
            // UTF-8 BOM for clean Traditional Chinese opening in Excel
            writer.write("\uFEFF")
            writer.write("word,meaning,phonetic,example,tags\r\n")
            for (c in cards) {
                writer.write(csvEscape(c.word))
                writer.write(",")
                writer.write(csvEscape(c.meaning))
                writer.write(",")
                writer.write(csvEscape(c.phonetic))
                writer.write(",")
                writer.write(csvEscape(c.example))
                writer.write(",")
                writer.write(csvEscape(c.tags))
                writer.write("\r\n")
            }
        }
    }

    private fun csvEscape(value: String): String {
        val clean = value.replace("\r\n", "\n").replace("\r", "\n")
        return if (clean.contains(',') || clean.contains('"') || clean.contains('\n')) {
            "\"" + clean.replace("\"", "\"\"") + "\""
        } else {
            clean
        }
    }

    private fun detectDelimiter(lines: List<String>): Char? {
        val sample = lines.take(10)
        val tabCount = sample.count { it.contains('\t') }
        val commaCount = sample.count { it.contains(',') }
        return when {
            tabCount >= sample.size / 2 && tabCount > 0 -> '\t'
            commaCount >= sample.size / 2 && commaCount > 0 -> ','
            else -> null
        }
    }

    internal fun parseDelimitedLine(line: String, delimiter: Char): List<String> {
        val result = mutableListOf<String>()
        val sb = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < line.length && line[i + 1] == '"') {
                        sb.append('"')
                        i++
                    } else {
                        inQuotes = false
                    }
                } else {
                    sb.append(ch)
                }
            } else {
                when (ch) {
                    '"' -> if (sb.isEmpty()) inQuotes = true else sb.append(ch)
                    delimiter -> {
                        result.add(sb.toString().trim())
                        sb.clear()
                    }
                    else -> sb.append(ch)
                }
            }
            i++
        }
        result.add(sb.toString().trim())
        return result
    }

    private fun parseFreeformTxtLine(line: String): List<String> {
        val trimmed = line.trim()
        for (sep in listOf(" - ", " – ", " : ", "：", " | ")) {
            val idx = trimmed.indexOf(sep)
            if (idx > 0) {
                return listOf(trimmed.substring(0, idx).trim(), trimmed.substring(idx + sep.length).trim())
            }
        }
        return listOf(trimmed)
    }

    private fun isHeaderRow(fields: List<String>): Boolean {
        val first = fields.firstOrNull()?.lowercase()?.trim().orEmpty()
        val second = fields.getOrNull(1)?.lowercase()?.trim().orEmpty()
        return first in setOf("word", "term", "front", "單字", "字詞", "詞彙", "headword") &&
            (second.isEmpty() || second in setOf("meaning", "definition", "back", "phonetic", "釋義", "意思", "解釋", "中文", "音標", "讀音"))
    }

    private fun looksLikePhonetic(text: String): Boolean {
        val t = text.trim()
        return (t.startsWith("/") && t.endsWith("/") && t.length <= 40) ||
            (t.startsWith("[") && t.endsWith("]") && t.length <= 40)
    }
}
