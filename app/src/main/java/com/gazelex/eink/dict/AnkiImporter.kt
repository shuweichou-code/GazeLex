package com.gazelex.eink.dict

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.gazelex.eink.data.VocabCard
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Offline Anki .apkg archive importer.
 * Extracts collection.anki21 / collection.anki2 SQLite DB and reads notes into VocabCards.
 */
object AnkiImporter {

    data class ImportResult(
        val deckName: String,
        val cards: List<VocabCard>
    )

    fun parseApkg(
        context: Context,
        inputStream: InputStream,
        deckId: Long,
        fallbackDeckName: String = "Anki 牌組"
    ): ImportResult {
        val tempDir = File(context.cacheDir, "anki_import_${System.currentTimeMillis()}")
        tempDir.mkdirs()
        try {
            var anki21File: File? = null
            var anki2File: File? = null

            ZipInputStream(inputStream).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (!entry.isDirectory) {
                        val baseName = File(entry.name).name.lowercase()
                        if (baseName == "collection.anki21" || baseName == "collection.anki2") {
                            val outFile = File(tempDir, baseName)
                            FileOutputStream(outFile).use { fos -> zis.copyTo(fos) }
                            if (baseName == "collection.anki21") anki21File = outFile
                            else anki2File = outFile
                        }
                    }
                    zis.closeEntry()
                }
            }

            val dbFile = anki21File ?: anki2File
                ?: throw IllegalArgumentException("此 .apkg 檔案內找不到 Anki 資料庫（collection.anki2 / anki21）")

            var detectedName = fallbackDeckName
            val cards = mutableListOf<VocabCard>()

            SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { ankiDb ->
                // Try to read non-default deck name from col.decks JSON
                runCatching {
                    ankiDb.rawQuery("SELECT decks FROM col LIMIT 1", null).use { c ->
                        if (c.moveToFirst()) {
                            val decksJson = JSONObject(c.getString(0))
                            val keys = decksJson.keys()
                            while (keys.hasNext()) {
                                val deckObj = decksJson.optJSONObject(keys.next())
                                val name = deckObj?.optString("name")?.trim().orEmpty()
                                if (name.isNotEmpty() && name != "Default") {
                                    detectedName = name
                                    break
                                }
                            }
                        }
                    }
                }

                // Read notes (flds are separated by ASCII 0x1F unit separator)
                ankiDb.rawQuery("SELECT flds, tags FROM notes", null).use { c ->
                    while (c.moveToNext()) {
                        val rawFlds = c.getString(0) ?: continue
                        val rawTags = c.getString(1)?.trim().orEmpty()
                        val parts = rawFlds.split('\u001F').map { HtmlCleaner.clean(it) }
                        val word = parts.getOrNull(0)?.trim().orEmpty()
                        if (word.isEmpty()) continue

                        // Skip Anki 2.1 placeholder note when reading anki2 fallback
                        if (word.contains("Please update to the latest Anki version")) continue

                        val meaning: String
                        val phonetic: String
                        val example: String

                        when {
                            parts.size >= 4 -> {
                                // Check whether field 1 looks like phonetic/reading
                                val f1 = parts[1].trim()
                                val f2 = parts[2].trim()
                                val f3 = parts[3].trim()
                                if (f1.length <= 35 && f2.isNotEmpty() && !f1.contains('\n')) {
                                    phonetic = f1
                                    meaning = f2
                                    example = f3
                                } else {
                                    phonetic = ""
                                    meaning = f1.ifEmpty { f2 }
                                    example = listOf(f2, f3).filter { it.isNotEmpty() && it != meaning }.joinToString("\n")
                                }
                            }
                            parts.size == 3 -> {
                                val f1 = parts[1].trim()
                                val f2 = parts[2].trim()
                                if (f1.length <= 30 && f2.isNotEmpty() && (f1.startsWith("/") || f1.startsWith("["))) {
                                    phonetic = f1
                                    meaning = f2
                                    example = ""
                                } else {
                                    phonetic = ""
                                    meaning = f1
                                    example = f2
                                }
                            }
                            else -> {
                                phonetic = ""
                                meaning = parts.getOrNull(1)?.trim().orEmpty().ifEmpty { "（無背面內容）" }
                                example = ""
                            }
                        }

                        cards.add(
                            VocabCard(
                                deckId = deckId,
                                word = word,
                                phonetic = phonetic,
                                meaning = meaning,
                                example = example,
                                tags = rawTags
                            )
                        )
                    }
                }
            }

            return ImportResult(detectedName, cards)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
