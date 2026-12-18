package com.gazelex.eink.dict

import com.gazelex.eink.data.DictEntry
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

/**
 * Offline StarDict (.ifo + .idx + .dict/.dict.dz) binary parser.
 * Supports importing from a ZIP archive or directly from raw streams.
 */
object StarDictParser {

    data class IfoHeader(
        val bookName: String,
        val wordCount: Int,
        val idxOffsetBits: Int,
        val sameTypeSequence: String
    )

    data class ParseResult(
        val bookName: String,
        val totalImported: Int
    )

    fun parseIfo(ifoText: String): IfoHeader {
        var bookName = "StarDict 辭典"
        var wordCount = 0
        var idxOffsetBits = 32
        var sameTypeSequence = ""

        ifoText.lines().forEach { line ->
            val eq = line.indexOf('=')
            if (eq > 0) {
                val key = line.substring(0, eq).trim().lowercase()
                val value = line.substring(eq + 1).trim()
                when (key) {
                    "bookname" -> if (value.isNotEmpty()) bookName = value
                    "wordcount" -> wordCount = value.toIntOrNull() ?: 0
                    "idxoffsetbits" -> idxOffsetBits = value.toIntOrNull() ?: 32
                    "sametypesequence" -> sameTypeSequence = value
                }
            }
        }
        return IfoHeader(bookName, wordCount, idxOffsetBits, sameTypeSequence)
    }

    /**
     * Parses a ZIP archive containing a StarDict dictionary (.ifo, .idx or .idx.gz, .dict or .dict.dz).
     */
    fun parseZip(
        zipInputStream: InputStream,
        batchSize: Int = 1000,
        onProgress: ((Int) -> Unit)? = null,
        onBatch: (bookName: String, batch: List<DictEntry>) -> Unit
    ): ParseResult {
        var ifoBytes: ByteArray? = null
        var idxBytes: ByteArray? = null
        var idxIsGz = false
        var dictBytes: ByteArray? = null
        var dictIsDz = false

        ZipInputStream(zipInputStream).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (!entry.isDirectory) {
                    val nameLower = entry.name.lowercase()
                    when {
                        nameLower.endsWith(".ifo") -> ifoBytes = zis.readBytes()
                        nameLower.endsWith(".idx") -> {
                            idxBytes = zis.readBytes()
                            idxIsGz = false
                        }
                        nameLower.endsWith(".idx.gz") -> {
                            idxBytes = zis.readBytes()
                            idxIsGz = true
                        }
                        nameLower.endsWith(".dict") -> {
                            dictBytes = zis.readBytes()
                            dictIsDz = false
                        }
                        nameLower.endsWith(".dict.dz") -> {
                            dictBytes = zis.readBytes()
                            dictIsDz = true
                        }
                    }
                }
                zis.closeEntry()
            }
        }

        val ifo = ifoBytes ?: throw IllegalArgumentException("ZIP 檔內找不到 .ifo 檔案")
        val rawIdx = idxBytes ?: throw IllegalArgumentException("ZIP 檔內找不到 .idx 檔案")
        val rawDict = dictBytes ?: throw IllegalArgumentException("ZIP 檔內找不到 .dict 或 .dict.dz 檔案")

        val finalIdx = if (idxIsGz) gunzip(rawIdx) else rawIdx
        val finalDict = if (dictIsDz) gunzip(rawDict) else rawDict

        return parseComponents(
            ifoText = String(ifo, Charsets.UTF_8),
            idxBytes = finalIdx,
            dictBytes = finalDict,
            batchSize = batchSize,
            onProgress = onProgress,
            onBatch = onBatch
        )
    }

    /**
     * Parses StarDict components directly from bytes (usable from folder/SAF selection or unit tests).
     */
    fun parseComponents(
        ifoText: String,
        idxBytes: ByteArray,
        dictBytes: ByteArray,
        batchSize: Int = 1000,
        onProgress: ((Int) -> Unit)? = null,
        onBatch: (bookName: String, batch: List<DictEntry>) -> Unit
    ): ParseResult {
        val header = parseIfo(ifoText)
        val is64Bit = header.idxOffsetBits == 64
        val buf = ByteBuffer.wrap(idxBytes).order(ByteOrder.BIG_ENDIAN)
        val batch = ArrayList<DictEntry>(batchSize)
        var total = 0

        while (buf.hasRemaining()) {
            // Read null-terminated UTF-8 headword
            val startPos = buf.position()
            var nullPos = -1
            while (buf.hasRemaining()) {
                if (buf.get() == 0.toByte()) {
                    nullPos = buf.position() - 1
                    break
                }
            }
            if (nullPos < 0) break

            val wordLen = nullPos - startPos
            val word = String(idxBytes, startPos, wordLen, Charsets.UTF_8).trim()

            val neededBytes = if (is64Bit) 12 else 8
            if (buf.remaining() < neededBytes) break

            val offset = if (is64Bit) buf.long else (buf.int.toLong() and 0xFFFFFFFFL)
            val size = buf.int.toLong() and 0xFFFFFFFFL

            if (word.isNotEmpty() && offset >= 0 && size > 0 && offset + size <= dictBytes.size) {
                val (phonetic, definition) = decodeRecord(
                    dictBytes,
                    offset.toInt(),
                    size.toInt(),
                    header.sameTypeSequence
                )
                if (definition.isNotEmpty()) {
                    batch.add(
                        DictEntry(
                            word = word,
                            phonetic = phonetic,
                            definition = definition
                        )
                    )
                    total++
                    if (batch.size >= batchSize) {
                        onBatch(header.bookName, batch.toList())
                        batch.clear()
                        onProgress?.invoke(total)
                    }
                }
            }
        }

        if (batch.isNotEmpty()) {
            onBatch(header.bookName, batch.toList())
            batch.clear()
            onProgress?.invoke(total)
        }

        return ParseResult(header.bookName, total)
    }

    private fun decodeRecord(
        dictBytes: ByteArray,
        offset: Int,
        size: Int,
        sameTypeSequence: String
    ): Pair<String, String> {
        val end = offset + size
        var phonetic = ""
        val defParts = mutableListOf<String>()

        if (sameTypeSequence.isNotEmpty()) {
            var pos = offset
            for (i in sameTypeSequence.indices) {
                if (pos >= end) break
                val type = sameTypeSequence[i]
                val isLast = (i == sameTypeSequence.lastIndex)
                val chunkEnd = if (isLast) {
                    end
                } else {
                    var p = pos
                    while (p < end && dictBytes[p] != 0.toByte()) p++
                    p
                }
                val chunkText = String(dictBytes, pos, (chunkEnd - pos).coerceAtLeast(0), Charsets.UTF_8)
                pos = if (chunkEnd < end) chunkEnd + 1 else end
                appendTypedChunk(type, chunkText, defParts) { phonetic = it }
            }
        } else {
            var pos = offset
            while (pos < end) {
                val type = dictBytes[pos].toInt().toChar()
                pos++
                if (pos >= end) break
                if (type.isLowerCase()) {
                    var p = pos
                    while (p < end && dictBytes[p] != 0.toByte()) p++
                    val chunkText = String(dictBytes, pos, p - pos, Charsets.UTF_8)
                    pos = if (p < end) p + 1 else end
                    appendTypedChunk(type, chunkText, defParts) { phonetic = it }
                } else {
                    // Uppercase types have a 4-byte big-endian length prefix (binary/media data)
                    if (pos + 4 > end) break
                    val len = ByteBuffer.wrap(dictBytes, pos, 4).order(ByteOrder.BIG_ENDIAN).int
                    pos += 4 + len.coerceAtLeast(0)
                }
            }
        }

        return phonetic to defParts.joinToString("\n").trim()
    }

    private fun appendTypedChunk(
        type: Char,
        rawText: String,
        defParts: MutableList<String>,
        onPhonetic: (String) -> Unit
    ) {
        when (type) {
            't', 'y' -> {
                val cleaned = rawText.trim()
                if (cleaned.isNotEmpty()) onPhonetic(cleaned)
            }
            'h', 'x', 'g', 'k' -> {
                val cleaned = HtmlCleaner.clean(rawText)
                if (cleaned.isNotEmpty()) defParts.add(cleaned)
            }
            'm', 'l' -> {
                val cleaned = rawText.trim()
                if (cleaned.isNotEmpty()) defParts.add(cleaned)
            }
        }
    }

    fun gunzip(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPInputStream(ByteArrayInputStream(data)).use { gis ->
            val buffer = ByteArray(16384)
            while (true) {
                val read = gis.read(buffer)
                if (read <= 0) break
                out.write(buffer, 0, read)
            }
        }
        return out.toByteArray()
    }
}
