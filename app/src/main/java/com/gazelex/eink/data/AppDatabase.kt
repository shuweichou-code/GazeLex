package com.gazelex.eink.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.gazelex.eink.dict.LemmaHelper
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream

class AppDatabase(private val context: Context) :
    SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    companion object {
        private const val DB_NAME = "gazelex.db"
        private const val DB_VERSION = 2
        private const val PREBUILT_ASSET = "gazelex_prebuilt.db.z"
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS dictionaries (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                format TEXT NOT NULL,
                entry_count INTEGER NOT NULL DEFAULT 0,
                enabled INTEGER NOT NULL DEFAULT 1,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS dict_entries (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                dict_id INTEGER NOT NULL,
                word TEXT NOT NULL,
                word_lower TEXT NOT NULL,
                phonetic TEXT NOT NULL DEFAULT '',
                definition TEXT NOT NULL,
                example TEXT NOT NULL DEFAULT '',
                FOREIGN KEY(dict_id) REFERENCES dictionaries(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_dict_word_lower ON dict_entries(word_lower)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_dict_entry_dict_id ON dict_entries(dict_id)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS decks (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                description TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS vocab_cards (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                deck_id INTEGER NOT NULL,
                word TEXT NOT NULL,
                phonetic TEXT NOT NULL DEFAULT '',
                meaning TEXT NOT NULL,
                example TEXT NOT NULL DEFAULT '',
                note TEXT NOT NULL DEFAULT '',
                tags TEXT NOT NULL DEFAULT '',
                repetitions INTEGER NOT NULL DEFAULT 0,
                ease_factor REAL NOT NULL DEFAULT 2.5,
                interval_days INTEGER NOT NULL DEFAULT 0,
                due_at INTEGER NOT NULL DEFAULT 0,
                lapse_count INTEGER NOT NULL DEFAULT 0,
                last_reviewed_at INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL,
                FOREIGN KEY(deck_id) REFERENCES decks(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_cards_deck_due ON vocab_cards(deck_id, due_at)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_cards_word ON vocab_cards(word)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS lookup_history (
                word TEXT PRIMARY KEY,
                looked_up_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        createEpopTables(db)

        val now = System.currentTimeMillis()
        db.execSQL(
            "INSERT INTO decks (name, description, created_at) VALUES (?, ?, ?)",
            arrayOf("預設生字本", "查字時一鍵收藏的個人生字本", now)
        )
    }

    private fun createEpopTables(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS mistakes (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                kind TEXT NOT NULL,
                item_key TEXT NOT NULL,
                prompt TEXT NOT NULL,
                answer TEXT NOT NULL,
                explanation TEXT NOT NULL DEFAULT '',
                miss_count INTEGER NOT NULL DEFAULT 1,
                last_missed_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_mistakes_kind_key ON mistakes(kind, item_key)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS ai_cache (
                cache_key TEXT PRIMARY KEY,
                response TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            createEpopTables(db)
        }
    }

    /**
     * Installs the pre-indexed compressed SQLite database (124,800+ ECDICT Traditional Chinese entries
     * + 6 graded English decks + Japanese starter deck) on first launch in < 1 second.
     * Falls back to starter_dict.tsv if prebuilt asset is absent.
     */
    @Synchronized
    fun seedStarterDataIfNeeded(prefs: Prefs) {
        val dbFile = context.getDatabasePath(DB_NAME)
        val alreadyHasFullDb = prefs.starterSeeded && dbFile.exists() && dbFile.length() >= 5L * 1024 * 1024
        if (alreadyHasFullDb) return

        // Preserve any user-saved cards from an existing small fallback DB before swapping
        val preservedBookmarks = mutableListOf<VocabCard>()
        if (dbFile.exists() && dbFile.length() < 5L * 1024 * 1024) {
            runCatching {
                val bookmarkDeckId = getBookmarkDeckId()
                preservedBookmarks.addAll(
                    getCardsInDeck(bookmarkDeckId, limit = 5000).filter { it.tags != "內建範例" }
                )
            }
        }

        // Extract pre-indexed 124,843-entry ECDICT + 6 graded decks DB directly (<1s)
        if (!dbFile.exists() || dbFile.length() < 5L * 1024 * 1024) {
            val extracted = extractPrebuiltDb(dbFile)
            if (extracted) {
                if (preservedBookmarks.isNotEmpty()) {
                    runCatching {
                        val newBookmarkDeckId = getBookmarkDeckId()
                        insertVocabCardsBatch(newBookmarkDeckId, preservedBookmarks)
                    }
                }
                prefs.starterSeeded = true
                return
            }
        }

        // Fallback only if prebuilt asset is absent
        val existingDicts = listDictionaries()
        if (existingDicts.isNotEmpty()) {
            prefs.starterSeeded = true
            return
        }

        val dictId = createDictionary("內建英日核心辭典（範例）", "BUILT-IN")
        val entries = mutableListOf<DictEntry>()
        try {
            context.assets.open("starter_dict.tsv").use { input ->
                BufferedReader(InputStreamReader(input, Charsets.UTF_8)).useLines { lines ->
                    lines.forEach { raw ->
                        val line = raw.trim()
                        if (line.isEmpty() || line.startsWith("#")) return@forEach
                        val parts = line.split("\t")
                        if (parts.size >= 3) {
                            entries.add(
                                DictEntry(
                                    dictId = dictId,
                                    word = parts[0].trim(),
                                    phonetic = parts[1].trim(),
                                    definition = parts[2].trim(),
                                    example = parts.getOrNull(3)?.trim().orEmpty()
                                )
                            )
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Asset missing
        }

        if (entries.isNotEmpty()) {
            insertDictEntriesBatch(dictId, entries)
        }
        prefs.starterSeeded = true
    }

    private fun extractPrebuiltDb(targetFile: File): Boolean {
        return try {
            close()
            targetFile.parentFile?.mkdirs()
            val tmpFile = File(targetFile.parentFile, "$DB_NAME.tmp")
            context.assets.open(PREBUILT_ASSET).use { assetIn ->
                GZIPInputStream(BufferedInputStream(assetIn, 65536)).use { gzis ->
                    FileOutputStream(tmpFile).use { fos ->
                        val buffer = ByteArray(65536)
                        while (true) {
                            val read = gzis.read(buffer)
                            if (read <= 0) break
                            fos.write(buffer, 0, read)
                        }
                        fos.fd.sync()
                    }
                }
            }
            if (tmpFile.length() < 5L * 1024 * 1024) {
                tmpFile.delete()
                return false
            }
            // Remove any stale WAL/journal files before swapping
            File(targetFile.absolutePath + "-journal").delete()
            File(targetFile.absolutePath + "-wal").delete()
            File(targetFile.absolutePath + "-shm").delete()
            if (targetFile.exists()) targetFile.delete()
            tmpFile.renameTo(targetFile)
        } catch (_: Exception) {
            false
        }
    }

    // ==================== DICTIONARIES ====================

    fun createDictionary(name: String, format: String): Long {
        val cv = ContentValues().apply {
            put("name", name)
            put("format", format)
            put("entry_count", 0)
            put("enabled", 1)
            put("created_at", System.currentTimeMillis())
        }
        return writableDatabase.insert("dictionaries", null, cv)
    }

    fun insertDictEntriesBatch(dictId: Long, entries: List<DictEntry>): Int {
        if (entries.isEmpty()) return 0
        val db = writableDatabase
        val sql = "INSERT INTO dict_entries (dict_id, word, word_lower, phonetic, definition, example) VALUES (?, ?, ?, ?, ?, ?)"
        var count = 0
        db.beginTransaction()
        try {
            val stmt = db.compileStatement(sql)
            for (entry in entries) {
                if (entry.word.isBlank() || entry.definition.isBlank()) continue
                stmt.clearBindings()
                stmt.bindLong(1, dictId)
                stmt.bindString(2, entry.word)
                stmt.bindString(3, entry.word.lowercase())
                stmt.bindString(4, entry.phonetic)
                stmt.bindString(5, entry.definition)
                stmt.bindString(6, entry.example)
                stmt.executeInsert()
                count++
            }
            stmt.close()
            db.execSQL(
                "UPDATE dictionaries SET entry_count = entry_count + ? WHERE id = ?",
                arrayOf(count, dictId)
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return count
    }

    fun listDictionaries(): List<DictionaryInfo> {
        val list = mutableListOf<DictionaryInfo>()
        readableDatabase.rawQuery(
            "SELECT id, name, format, entry_count, enabled, created_at FROM dictionaries ORDER BY id ASC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    DictionaryInfo(
                        id = c.getLong(0),
                        name = c.getString(1),
                        format = c.getString(2),
                        entryCount = c.getInt(3),
                        enabled = c.getInt(4) == 1,
                        createdAt = c.getLong(5)
                    )
                )
            }
        }
        return list
    }

    fun setDictionaryEnabled(dictId: Long, enabled: Boolean) {
        writableDatabase.execSQL(
            "UPDATE dictionaries SET enabled = ? WHERE id = ?",
            arrayOf(if (enabled) 1 else 0, dictId)
        )
    }

    fun deleteDictionary(dictId: Long) {
        writableDatabase.delete("dictionaries", "id = ?", arrayOf(dictId.toString()))
    }

    fun searchEntries(rawQuery: String, limit: Int = 60): List<DictEntry> {
        val cleaned = LemmaHelper.cleanQuery(rawQuery)
        if (cleaned.isEmpty()) return emptyList()
        val lower = cleaned.lowercase()
        val results = LinkedHashMap<Long, DictEntry>()
        val db = readableDatabase

        // 1. Exact matches (including lemmatized candidates) using B-tree index on word_lower
        val candidates = LemmaHelper.candidates(cleaned)
        if (candidates.isNotEmpty()) {
            val placeholders = candidates.joinToString(",") { "?" }
            val sql = """
                SELECT e.id, e.dict_id, d.name, e.word, e.phonetic, e.definition, e.example
                FROM dict_entries e
                JOIN dictionaries d ON e.dict_id = d.id
                WHERE d.enabled = 1 AND e.word_lower IN ($placeholders)
                ORDER BY CASE WHEN e.word_lower = ? THEN 0 ELSE 1 END, e.id ASC
                LIMIT ?
            """.trimIndent()
            val args = candidates.toTypedArray() + arrayOf(lower, limit.toString())
            db.rawQuery(sql, args).use { c ->
                while (c.moveToNext()) {
                    val entry = readDictEntry(c)
                    results[entry.id] = entry
                }
            }
        }

        // 2. Prefix matches on word_lower (uses B-tree range index — instant even on 125k rows!)
        if (results.size < limit) {
            val remaining = limit - results.size
            val prefixEnd = lower + "\uFFFF"
            val sql = """
                SELECT e.id, e.dict_id, d.name, e.word, e.phonetic, e.definition, e.example
                FROM dict_entries e
                JOIN dictionaries d ON e.dict_id = d.id
                WHERE d.enabled = 1 AND e.word_lower >= ? AND e.word_lower < ?
                ORDER BY e.word_lower ASC
                LIMIT ?
            """.trimIndent()
            db.rawQuery(sql, arrayOf(lower, prefixEnd, remaining.toString())).use { c ->
                while (c.moveToNext()) {
                    val entry = readDictEntry(c)
                    results.putIfAbsent(entry.id, entry)
                }
            }
        }

        // 3. Fallback: reverse search in phonetic/definition only when few/no headword matches
        //    (avoids scanning 125k rows on 1-2 letter English keystrokes while supporting Chinese/kana reverse lookup!)
        val hasNonAscii = cleaned.any { it.code > 127 }
        if (results.size < 5 && (hasNonAscii || cleaned.length >= 3)) {
            val remaining = (limit - results.size).coerceAtMost(25)
            val likeArg = "%$cleaned%"
            val sql = """
                SELECT e.id, e.dict_id, d.name, e.word, e.phonetic, e.definition, e.example
                FROM dict_entries e
                JOIN dictionaries d ON e.dict_id = d.id
                WHERE d.enabled = 1 AND (e.phonetic LIKE ? OR e.definition LIKE ?)
                LIMIT ?
            """.trimIndent()
            db.rawQuery(sql, arrayOf(likeArg, likeArg, remaining.toString())).use { c ->
                while (c.moveToNext()) {
                    val entry = readDictEntry(c)
                    results.putIfAbsent(entry.id, entry)
                }
            }
        }

        return results.values.toList()
    }

    fun lookupBestMatch(rawWord: String): DictEntry? {
        return searchEntries(rawWord, limit = 5).firstOrNull()
    }

    private fun readDictEntry(c: android.database.Cursor): DictEntry {
        return DictEntry(
            id = c.getLong(0),
            dictId = c.getLong(1),
            dictName = c.getString(2),
            word = c.getString(3),
            phonetic = c.getString(4),
            definition = c.getString(5),
            example = c.getString(6)
        )
    }

    // ==================== LOOKUP HISTORY ====================

    fun recordLookup(word: String) {
        val cleaned = LemmaHelper.cleanQuery(word)
        if (cleaned.isEmpty()) return
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO lookup_history (word, looked_up_at) VALUES (?, ?)",
            arrayOf(cleaned, System.currentTimeMillis())
        )
    }

    fun getRecentLookups(limit: Int = 25): List<LookupHistoryItem> {
        val list = mutableListOf<LookupHistoryItem>()
        readableDatabase.rawQuery(
            "SELECT word, looked_up_at FROM lookup_history ORDER BY looked_up_at DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                list.add(LookupHistoryItem(c.getString(0), c.getLong(1)))
            }
        }
        return list
    }

    fun clearLookupHistory() {
        writableDatabase.delete("lookup_history", null, null)
    }

    // ==================== DECKS & VOCAB CARDS ====================

    fun createDeck(name: String, description: String = ""): Long {
        val cv = ContentValues().apply {
            put("name", name.trim().ifEmpty { "未命名單字本" })
            put("description", description.trim())
            put("created_at", System.currentTimeMillis())
        }
        return writableDatabase.insert("decks", null, cv)
    }

    fun getBookmarkDeckId(): Long {
        readableDatabase.rawQuery(
            "SELECT id FROM decks WHERE name = ? LIMIT 1",
            arrayOf("預設生字本")
        ).use { c ->
            if (c.moveToFirst()) return c.getLong(0)
        }
        return listDecks().firstOrNull()?.id ?: createDeck("預設生字本", "查字時一鍵收藏的個人生字本")
    }

    fun listDecks(nowMillis: Long = System.currentTimeMillis()): List<Deck> {
        val list = mutableListOf<Deck>()
        val sql = """
            SELECT d.id, d.name, d.description, d.created_at,
                   COUNT(c.id) AS total_cards,
                   SUM(CASE WHEN c.id IS NOT NULL AND c.repetitions > 0 AND c.due_at <= ? THEN 1 ELSE 0 END) AS review_due_cards,
                   SUM(CASE WHEN c.id IS NOT NULL AND c.repetitions = 0 THEN 1 ELSE 0 END) AS new_cards
            FROM decks d
            LEFT JOIN vocab_cards c ON c.deck_id = d.id
            GROUP BY d.id
            ORDER BY d.id ASC
        """.trimIndent()
        readableDatabase.rawQuery(sql, arrayOf(nowMillis.toString())).use { c ->
            while (c.moveToNext()) {
                list.add(
                    Deck(
                        id = c.getLong(0),
                        name = c.getString(1),
                        description = c.getString(2),
                        createdAt = c.getLong(3),
                        cardCount = c.getInt(4),
                        dueCount = c.getInt(5),
                        newCount = c.getInt(6)
                    )
                )
            }
        }
        return list
    }

    fun deleteDeck(deckId: Long) {
        writableDatabase.delete("decks", "id = ?", arrayOf(deckId.toString()))
    }

    fun addOrUpdateCard(card: VocabCard): Long {
        val db = writableDatabase
        var existingId: Long? = null
        db.rawQuery(
            "SELECT id FROM vocab_cards WHERE deck_id = ? AND lower(word) = lower(?) LIMIT 1",
            arrayOf(card.deckId.toString(), card.word.trim())
        ).use { c ->
            if (c.moveToFirst()) existingId = c.getLong(0)
        }

        if (existingId != null) {
            val cv = ContentValues().apply {
                put("phonetic", card.phonetic)
                put("meaning", card.meaning)
                put("example", card.example)
                put("note", card.note)
                put("tags", card.tags)
            }
            db.update("vocab_cards", cv, "id = ?", arrayOf(existingId.toString()))
            return existingId!!
        }

        val cv = ContentValues().apply {
            put("deck_id", card.deckId)
            put("word", card.word.trim())
            put("phonetic", card.phonetic.trim())
            put("meaning", card.meaning.trim())
            put("example", card.example.trim())
            put("note", card.note.trim())
            put("tags", card.tags.trim())
            put("repetitions", card.repetitions)
            put("ease_factor", card.easeFactor)
            put("interval_days", card.intervalDays)
            put("due_at", card.dueAtMillis)
            put("lapse_count", card.lapseCount)
            put("last_reviewed_at", card.lastReviewedAt)
            put("created_at", card.createdAt)
        }
        return db.insert("vocab_cards", null, cv)
    }

    fun insertVocabCardsBatch(deckId: Long, cards: List<VocabCard>): Int {
        if (cards.isEmpty()) return 0
        val db = writableDatabase
        val existingWords = HashSet<String>()
        db.rawQuery("SELECT lower(word) FROM vocab_cards WHERE deck_id = ?", arrayOf(deckId.toString())).use { c ->
            while (c.moveToNext()) existingWords.add(c.getString(0))
        }

        val sql = """
            INSERT INTO vocab_cards
            (deck_id, word, phonetic, meaning, example, note, tags, repetitions, ease_factor, interval_days, due_at, lapse_count, last_reviewed_at, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, 0, 2.5, 0, 0, 0, 0, ?)
        """.trimIndent()

        var inserted = 0
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            val stmt = db.compileStatement(sql)
            for (card in cards) {
                val w = card.word.trim()
                if (w.isEmpty() || existingWords.contains(w.lowercase())) continue
                existingWords.add(w.lowercase())
                stmt.clearBindings()
                stmt.bindLong(1, deckId)
                stmt.bindString(2, w)
                stmt.bindString(3, card.phonetic.trim())
                stmt.bindString(4, card.meaning.trim())
                stmt.bindString(5, card.example.trim())
                stmt.bindString(6, card.note.trim())
                stmt.bindString(7, card.tags.trim())
                stmt.bindLong(8, now)
                stmt.executeInsert()
                inserted++
            }
            stmt.close()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return inserted
    }

    fun isWordSavedInBookmarks(word: String): Boolean {
        val bookmarkDeckId = getBookmarkDeckId()
        readableDatabase.rawQuery(
            "SELECT 1 FROM vocab_cards WHERE deck_id = ? AND lower(word) = lower(?) LIMIT 1",
            arrayOf(bookmarkDeckId.toString(), word.trim())
        ).use { c -> return c.moveToFirst() }
    }

    /**
     * Fetches due review cards first (repetitions > 0 and due_at <= now),
     * followed by up to [newCardLimit] unseen new cards (ordered by frequency/id).
     */
    fun getStudyQueue(
        deckId: Long,
        nowMillis: Long = System.currentTimeMillis(),
        newCardLimit: Int = 20,
        reviewLimit: Int = 80
    ): Pair<List<VocabCard>, Int> {
        val list = mutableListOf<VocabCard>()
        // 1. Due review cards
        readableDatabase.rawQuery(
            """
            SELECT * FROM vocab_cards
            WHERE deck_id = ? AND repetitions > 0 AND due_at <= ?
            ORDER BY due_at ASC, id ASC
            LIMIT ?
            """.trimIndent(),
            arrayOf(deckId.toString(), nowMillis.toString(), reviewLimit.toString())
        ).use { c ->
            while (c.moveToNext()) list.add(readVocabCard(c))
        }
        val reviewCount = list.size

        // 2. New cards capped by dailyNewCardLimit (so 3,000-word graded decks feel crisp & manageable)
        if (newCardLimit > 0) {
            readableDatabase.rawQuery(
                """
                SELECT * FROM vocab_cards
                WHERE deck_id = ? AND repetitions = 0 AND due_at <= ?
                ORDER BY id ASC
                LIMIT ?
                """.trimIndent(),
                arrayOf(deckId.toString(), nowMillis.toString(), newCardLimit.toString())
            ).use { c ->
                while (c.moveToNext()) list.add(readVocabCard(c))
            }
        }
        return list to reviewCount
    }

    fun getRandomCardsForQuiz(deckId: Long, limit: Int = 40): List<VocabCard> {
        val list = mutableListOf<VocabCard>()
        readableDatabase.rawQuery(
            "SELECT * FROM vocab_cards WHERE deck_id = ? ORDER BY RANDOM() LIMIT ?",
            arrayOf(deckId.toString(), limit.toString())
        ).use { c ->
            while (c.moveToNext()) list.add(readVocabCard(c))
        }
        return list
    }

    fun getCardsPage(deckId: Long, offset: Int, limit: Int): Pair<List<VocabCard>, Int> {
        var total = 0
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM vocab_cards WHERE deck_id = ?",
            arrayOf(deckId.toString())
        ).use { c ->
            if (c.moveToFirst()) total = c.getInt(0)
        }
        val list = mutableListOf<VocabCard>()
        readableDatabase.rawQuery(
            "SELECT * FROM vocab_cards WHERE deck_id = ? ORDER BY id ASC LIMIT ? OFFSET ?",
            arrayOf(deckId.toString(), limit.toString(), offset.toString())
        ).use { c ->
            while (c.moveToNext()) list.add(readVocabCard(c))
        }
        return list to total
    }

    fun getCardsInDeck(deckId: Long?, limit: Int = 500): List<VocabCard> {
        val list = mutableListOf<VocabCard>()
        val sql = if (deckId != null && deckId > 0) {
            "SELECT * FROM vocab_cards WHERE deck_id = ? ORDER BY id ASC LIMIT ?"
        } else {
            "SELECT * FROM vocab_cards ORDER BY id ASC LIMIT ?"
        }
        val args = if (deckId != null && deckId > 0) {
            arrayOf(deckId.toString(), limit.toString())
        } else {
            arrayOf(limit.toString())
        }
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) list.add(readVocabCard(c))
        }
        return list
    }

    fun updateCardSrs(card: VocabCard) {
        val cv = ContentValues().apply {
            put("repetitions", card.repetitions)
            put("ease_factor", card.easeFactor)
            put("interval_days", card.intervalDays)
            put("due_at", card.dueAtMillis)
            put("lapse_count", card.lapseCount)
            put("last_reviewed_at", card.lastReviewedAt)
        }
        writableDatabase.update("vocab_cards", cv, "id = ?", arrayOf(card.id.toString()))
    }

    fun resetCardDueNow(cardId: Long) {
        val cv = ContentValues().apply {
            put("due_at", 0L)
            put("repetitions", 1)
            put("interval_days", 0)
        }
        writableDatabase.update("vocab_cards", cv, "id = ?", arrayOf(cardId.toString()))
    }

    fun deleteCard(cardId: Long) {
        writableDatabase.delete("vocab_cards", "id = ?", arrayOf(cardId.toString()))
    }

    fun getReviewedTodayCount(startOfDayMillis: Long): Int {
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM vocab_cards WHERE last_reviewed_at >= ?",
            arrayOf(startOfDayMillis.toString())
        ).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    private fun readVocabCard(c: android.database.Cursor): VocabCard {
        return VocabCard(
            id = c.getLong(c.getColumnIndexOrThrow("id")),
            deckId = c.getLong(c.getColumnIndexOrThrow("deck_id")),
            word = c.getString(c.getColumnIndexOrThrow("word")),
            phonetic = c.getString(c.getColumnIndexOrThrow("phonetic")),
            meaning = c.getString(c.getColumnIndexOrThrow("meaning")),
            example = c.getString(c.getColumnIndexOrThrow("example")),
            note = c.getString(c.getColumnIndexOrThrow("note")),
            tags = c.getString(c.getColumnIndexOrThrow("tags")),
            repetitions = c.getInt(c.getColumnIndexOrThrow("repetitions")),
            easeFactor = c.getDouble(c.getColumnIndexOrThrow("ease_factor")),
            intervalDays = c.getInt(c.getColumnIndexOrThrow("interval_days")),
            dueAtMillis = c.getLong(c.getColumnIndexOrThrow("due_at")),
            lapseCount = c.getInt(c.getColumnIndexOrThrow("lapse_count")),
            lastReviewedAt = c.getLong(c.getColumnIndexOrThrow("last_reviewed_at")),
            createdAt = c.getLong(c.getColumnIndexOrThrow("created_at"))
        )
    }

    // ==================== EPOP MISTAKE NOTEBOOK ====================

    fun recordMistake(
        kind: String,
        itemKey: String,
        prompt: String,
        answer: String,
        explanation: String = ""
    ) {
        val cleanKey = itemKey.trim().lowercase()
        if (cleanKey.isEmpty()) return
        val now = System.currentTimeMillis()
        val db = writableDatabase
        var existingId: Long? = null
        var existingCount = 0
        db.rawQuery(
            "SELECT id, miss_count FROM mistakes WHERE kind = ? AND item_key = ? LIMIT 1",
            arrayOf(kind, cleanKey)
        ).use { c ->
            if (c.moveToFirst()) {
                existingId = c.getLong(0)
                existingCount = c.getInt(1)
            }
        }
        if (existingId != null) {
            val cv = ContentValues().apply {
                put("prompt", prompt)
                put("answer", answer)
                if (explanation.isNotBlank()) put("explanation", explanation)
                put("miss_count", existingCount + 1)
                put("last_missed_at", now)
            }
            db.update("mistakes", cv, "id = ?", arrayOf(existingId.toString()))
        } else {
            val cv = ContentValues().apply {
                put("kind", kind)
                put("item_key", cleanKey)
                put("prompt", prompt)
                put("answer", answer)
                put("explanation", explanation)
                put("miss_count", 1)
                put("last_missed_at", now)
            }
            db.insert("mistakes", null, cv)
        }
    }

    fun listMistakes(limit: Int = 100): List<MistakeItem> {
        val list = mutableListOf<MistakeItem>()
        readableDatabase.rawQuery(
            "SELECT id, kind, item_key, prompt, answer, explanation, miss_count, last_missed_at FROM mistakes ORDER BY last_missed_at DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    MistakeItem(
                        id = c.getLong(0),
                        kind = c.getString(1),
                        itemKey = c.getString(2),
                        prompt = c.getString(3),
                        answer = c.getString(4),
                        explanation = c.getString(5),
                        missCount = c.getInt(6),
                        lastMissedAt = c.getLong(7)
                    )
                )
            }
        }
        return list
    }

    fun getMistakeCount(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM mistakes", null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    fun resolveMistake(id: Long) {
        writableDatabase.delete("mistakes", "id = ?", arrayOf(id.toString()))
    }

    fun clearAllMistakes() {
        writableDatabase.delete("mistakes", null, null)
    }

    // ==================== GEMINI AI CACHE (OFFLINE REUSE) ====================

    fun getAiCache(cacheKey: String): String? {
        readableDatabase.rawQuery(
            "SELECT response FROM ai_cache WHERE cache_key = ? LIMIT 1",
            arrayOf(cacheKey.lowercase())
        ).use { c ->
            return if (c.moveToFirst()) c.getString(0) else null
        }
    }

    fun putAiCache(cacheKey: String, response: String) {
        if (response.isBlank()) return
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO ai_cache (cache_key, response, created_at) VALUES (?, ?, ?)",
            arrayOf(cacheKey.lowercase(), response, System.currentTimeMillis())
        )
    }

    // ==================== PLACEMENT TEST HELPERS ====================

    /**
     * Fetches a random card from graded deck Lv.(levelIndex+1), where levelIndex is 0..5 (CEFR A1..C2).
     */
    fun getPlacementCandidate(levelIndex: Int, excludeWords: Set<String>): VocabCard? {
        val targetDeckPrefix = "Lv.${(levelIndex + 1).coerceIn(1, 6)} "
        var deckId: Long? = null
        readableDatabase.rawQuery(
            "SELECT id FROM decks WHERE name LIKE ? LIMIT 1",
            arrayOf("$targetDeckPrefix%")
        ).use { c ->
            if (c.moveToFirst()) deckId = c.getLong(0)
        }
        val queryDeckId = deckId ?: listDecks().firstOrNull { it.cardCount >= 10 }?.id ?: return null
        val sample = getRandomCardsForQuiz(queryDeckId, limit = 15)
        return sample.firstOrNull { it.word.lowercase() !in excludeWords } ?: sample.firstOrNull()
    }

    fun getRandomDistractors(excludeWord: String, count: Int = 3): List<VocabCard> {
        val list = mutableListOf<VocabCard>()
        readableDatabase.rawQuery(
            "SELECT * FROM vocab_cards WHERE lower(word) != lower(?) AND length(meaning) > 1 ORDER BY RANDOM() LIMIT ?",
            arrayOf(excludeWord, (count + 5).toString())
        ).use { c ->
            while (c.moveToNext() && list.size < count) {
                val card = readVocabCard(c)
                if (list.none { it.meaning == card.meaning }) {
                    list.add(card)
                }
            }
        }
        return list
    }
}

