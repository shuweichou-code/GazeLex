package com.gazelex.eink.dict

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import com.gazelex.eink.data.AppDatabase

/**
 * Coordinates SAF file/folder imports into AppDatabase off the main thread.
 */
object ImportCoordinator {

    data class Summary(
        val title: String,
        val count: Int,
        val kind: String
    )

    fun getDisplayName(context: Context, uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val name = c.getString(0)
                if (!name.isNullOrBlank()) return name
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "未命名檔案"
    }

    /**
     * Imports a single dictionary file: .mdx, StarDict .zip, or .csv/.tsv dictionary.
     */
    fun importDictionaryFile(
        context: Context,
        db: AppDatabase,
        uri: Uri,
        onProgress: (String) -> Unit
    ): Summary {
        val fileName = getDisplayName(context, uri)
        val lower = fileName.lowercase()
        val baseTitle = fileName.substringBeforeLast('.').ifBlank { "匯入辭典" }

        return when {
            lower.endsWith(".mdx") -> {
                onProgress("正在解析 MDX 辭典：$fileName …")
                var dictId = -1L
                val result = context.contentResolver.openInputStream(uri)!!.use { input ->
                    MdxParser.parse(
                        inputStream = input,
                        fallbackTitle = baseTitle,
                        onProgress = { n -> onProgress("已匯入 $n 筆詞條…") }
                    ) { title, batch ->
                        if (dictId < 0) dictId = db.createDictionary(title, "MDX")
                        db.insertDictEntriesBatch(dictId, batch)
                    }
                }
                Summary(result.title, result.totalImported, "MDX 辭典")
            }

            lower.endsWith(".zip") -> {
                onProgress("正在解壓並解析 StarDict 辭典：$fileName …")
                var dictId = -1L
                val result = context.contentResolver.openInputStream(uri)!!.use { input ->
                    StarDictParser.parseZip(
                        zipInputStream = input,
                        onProgress = { n -> onProgress("已匯入 $n 筆詞條…") }
                    ) { bookName, batch ->
                        if (dictId < 0) dictId = db.createDictionary(bookName, "StarDict")
                        db.insertDictEntriesBatch(dictId, batch)
                    }
                }
                Summary(result.bookName, result.totalImported, "StarDict 辭典")
            }

            lower.endsWith(".csv") || lower.endsWith(".tsv") || lower.endsWith(".txt") -> {
                onProgress("正在解析表格辭典：$fileName …")
                val entries = context.contentResolver.openInputStream(uri)!!.use { input ->
                    WordlistImporter.parseDictionaryCsvTsv(input)
                }
                if (entries.isEmpty()) throw IllegalArgumentException("找不到有效的「單字, 釋義」詞條")
                val dictId = db.createDictionary(baseTitle, "CSV/TSV")
                val inserted = db.insertDictEntriesBatch(dictId, entries)
                Summary(baseTitle, inserted, "表格辭典")
            }

            else -> throw IllegalArgumentException("不支援的辭典格式：$fileName（支援 .mdx、StarDict .zip、.csv/.tsv，或使用「匯入 StarDict 資料夾」）")
        }
    }

    /**
     * Imports a StarDict dictionary from a user-picked folder containing .ifo + .idx + .dict/.dict.dz.
     */
    fun importStarDictFolder(
        context: Context,
        db: AppDatabase,
        treeUri: Uri,
        onProgress: (String) -> Unit
    ): Summary {
        val dir = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw IllegalArgumentException("無法讀取所選資料夾")
        val files = dir.listFiles()

        val ifoFile = files.firstOrNull { it.name?.lowercase()?.endsWith(".ifo") == true }
            ?: throw IllegalArgumentException("資料夾內找不到 .ifo 檔案")
        val idxFile = files.firstOrNull {
            val n = it.name?.lowercase().orEmpty()
            n.endsWith(".idx") || n.endsWith(".idx.gz")
        } ?: throw IllegalArgumentException("資料夾內找不到 .idx 檔案")
        val dictFile = files.firstOrNull {
            val n = it.name?.lowercase().orEmpty()
            n.endsWith(".dict") || n.endsWith(".dict.dz")
        } ?: throw IllegalArgumentException("資料夾內找不到 .dict 或 .dict.dz 檔案")

        onProgress("正在讀取 StarDict 資料夾：${dir.name ?: ""} …")
        val ifoText = context.contentResolver.openInputStream(ifoFile.uri)!!.use {
            it.readBytes().toString(Charsets.UTF_8)
        }
        val rawIdx = context.contentResolver.openInputStream(idxFile.uri)!!.use { it.readBytes() }
        val finalIdx = if (idxFile.name?.lowercase()?.endsWith(".gz") == true) {
            StarDictParser.gunzip(rawIdx)
        } else {
            rawIdx
        }
        val rawDict = context.contentResolver.openInputStream(dictFile.uri)!!.use { it.readBytes() }
        val finalDict = if (dictFile.name?.lowercase()?.endsWith(".dz") == true) {
            StarDictParser.gunzip(rawDict)
        } else {
            rawDict
        }

        var dictId = -1L
        val result = StarDictParser.parseComponents(
            ifoText = ifoText,
            idxBytes = finalIdx,
            dictBytes = finalDict,
            onProgress = { n -> onProgress("已匯入 $n 筆詞條…") }
        ) { bookName, batch ->
            if (dictId < 0) dictId = db.createDictionary(bookName, "StarDict")
            db.insertDictEntriesBatch(dictId, batch)
        }
        return Summary(result.bookName, result.totalImported, "StarDict 辭典")
    }

    /**
     * Imports a custom vocabulary list (.csv, .tsv, .txt) or Anki package (.apkg) into a new or existing deck.
     */
    fun importWordlistFile(
        context: Context,
        db: AppDatabase,
        uri: Uri,
        onProgress: (String) -> Unit
    ): Summary {
        val fileName = getDisplayName(context, uri)
        val lower = fileName.lowercase()
        val baseTitle = fileName.substringBeforeLast('.').ifBlank { "匯入單字本" }

        return if (lower.endsWith(".apkg")) {
            onProgress("正在解析 Anki 牌組：$fileName …")
            // Parse with temporary deckId, then create named deck
            val parsed = context.contentResolver.openInputStream(uri)!!.use { input ->
                AnkiImporter.parseApkg(context, input, deckId = 0L, fallbackDeckName = baseTitle)
            }
            if (parsed.cards.isEmpty()) throw IllegalArgumentException("此 Anki 檔案中找不到可匯入的卡片")
            val deckId = db.createDeck(parsed.deckName, "從 $fileName 匯入")
            val inserted = db.insertVocabCardsBatch(deckId, parsed.cards)
            Summary(parsed.deckName, inserted, "Anki 牌組")
        } else {
            onProgress("正在匯入單字表：$fileName …")
            val deckId = db.createDeck(baseTitle, "從 $fileName 匯入")
            val cards = context.contentResolver.openInputStream(uri)!!.use { input ->
                WordlistImporter.parseWordlist(input, deckId) { word ->
                    db.lookupBestMatch(word)
                }
            }
            if (cards.isEmpty()) {
                db.deleteDeck(deckId)
                throw IllegalArgumentException("檔案中找不到有效的單字資料")
            }
            val inserted = db.insertVocabCardsBatch(deckId, cards)
            Summary(baseTitle, inserted, "自訂單字本")
        }
    }
}
