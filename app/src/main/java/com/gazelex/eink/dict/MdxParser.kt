package com.gazelex.eink.dict

import com.gazelex.eink.data.DictEntry
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.util.zip.Inflater

/**
 * Pure Kotlin offline MDict (.mdx) parser supporting format v1.2 and v2.0,
 * including zlib decompression and standard RIPEMD-128 encrypted key-block headers (Encrypted="2").
 */
object MdxParser {

    data class ParseResult(
        val title: String,
        val totalImported: Int
    )

    private data class KeyEntry(
        val offset: Long,
        val word: String
    )

    fun parse(
        inputStream: InputStream,
        fallbackTitle: String = "MDX 辭典",
        batchSize: Int = 1000,
        onProgress: ((Int) -> Unit)? = null,
        onBatch: (title: String, batch: List<DictEntry>) -> Unit
    ): ParseResult {
        val allBytes = inputStream.readBytes()
        return parseBytes(allBytes, fallbackTitle, batchSize, onProgress, onBatch)
    }

    fun parseBytes(
        data: ByteArray,
        fallbackTitle: String = "MDX 辭典",
        batchSize: Int = 1000,
        onProgress: ((Int) -> Unit)? = null,
        onBatch: (title: String, batch: List<DictEntry>) -> Unit
    ): ParseResult {
        if (data.size < 16) throw IllegalArgumentException("MDX 檔案格式不正確或已損毀")
        val buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)

        // 1. Header XML (UTF-16LE)
        val headerByteLen = buf.int
        if (headerByteLen <= 0 || headerByteLen > data.size - 8) {
            throw IllegalArgumentException("無效的 MDX 標頭長度")
        }
        val headerBytes = ByteArray(headerByteLen)
        buf.get(headerBytes)
        val headerXml = String(headerBytes, Charsets.UTF_16LE).trimEnd('\u0000')
        buf.int // skip 4-byte Adler32 checksum

        val attrs = parseXmlAttributes(headerXml)
        val version = attrs["GeneratedByEngineVersion"]?.toDoubleOrNull() ?: 2.0
        val isV2 = version >= 2.0
        val encrypted = attrs["Encrypted"]?.toIntOrNull() ?: 0
        if ((encrypted and 1) != 0) {
            throw IllegalArgumentException("此 MDX 檔案受密碼/金鑰加密（Encrypted=1），目前僅支援無加密或標準加密（Encrypted=0/2）")
        }

        val title = attrs["Title"]?.takeIf { it.isNotBlank() && it != "Title (No HTML code allowed)" }
            ?: fallbackTitle
        val encodingName = (attrs["Encoding"] ?: "UTF-8").uppercase()
        val charset = when {
            encodingName.contains("UTF-16") || encodingName == "UTF16" -> Charsets.UTF_16LE
            encodingName == "GBK" || encodingName == "GB2312" || encodingName == "GB18030" ->
                runCatching { Charset.forName("GBK") }.getOrDefault(Charsets.UTF_8)
            else -> Charsets.UTF_8
        }
        val isUtf16 = (charset == Charsets.UTF_16LE)

        // 2. Key Section Header
        val numKeyBlocks: Long
        val numEntries: Long
        val keyBlockInfoDecompSize: Long
        val keyBlockInfoCompSize: Long
        val keyBlockDataSize: Long

        if (isV2) {
            val headerSectionStart = buf.position()
            numKeyBlocks = buf.long
            numEntries = buf.long
            keyBlockInfoDecompSize = buf.long
            keyBlockInfoCompSize = buf.long
            keyBlockDataSize = buf.long
            buf.int // 4-byte Adler32 checksum for v2 key header (40 bytes)
            if (headerSectionStart < 0) throw IllegalStateException()
        } else {
            numKeyBlocks = buf.int.toLong() and 0xFFFFFFFFL
            numEntries = buf.int.toLong() and 0xFFFFFFFFL
            keyBlockInfoCompSize = buf.int.toLong() and 0xFFFFFFFFL
            keyBlockDataSize = buf.int.toLong() and 0xFFFFFFFFL
            keyBlockInfoDecompSize = keyBlockInfoCompSize
        }

        // 3. Key Block Info
        val keyBlockInfoBytes = ByteArray(keyBlockInfoCompSize.toInt())
        buf.get(keyBlockInfoBytes)
        val decodedKeyBlockInfo = decodeKeyBlockInfo(
            raw = keyBlockInfoBytes,
            isV2 = isV2,
            encrypted = encrypted,
            expectedSize = keyBlockInfoDecompSize.toInt()
        )

        val keyBlockSizes = parseKeyBlockInfo(
            infoBytes = decodedKeyBlockInfo,
            numKeyBlocks = numKeyBlocks.toInt(),
            isV2 = isV2,
            isUtf16 = isUtf16
        )

        // 4. Key Blocks -> List of (recordOffset, headword)
        val keyDataStart = buf.position()
        val keyEntries = ArrayList<KeyEntry>(numEntries.toInt().coerceAtMost(200_000))
        var kPos = keyDataStart

        for ((compSize, decompSize) in keyBlockSizes) {
            val blockRaw = data.copyOfRange(kPos, kPos + compSize.toInt())
            kPos += compSize.toInt()
            val decompressed = decompressBlock(blockRaw, decompSize.toInt())
            parseKeyBlockEntries(decompressed, isV2, isUtf16, charset, keyEntries)
        }

        buf.position(keyDataStart + keyBlockDataSize.toInt())

        // 5. Record Section Header
        val numRecordBlocks = if (isV2) buf.long.toInt() else buf.int
        if (isV2) {
            buf.long // numEntries
            buf.long // recordBlockInfoSize
            buf.long // recordBlockDataSize
        } else {
            buf.int // numEntries
            buf.int // recordBlockInfoSize
            buf.int // recordBlockDataSize
        }

        val recordBlockSizes = ArrayList<Pair<Long, Long>>(numRecordBlocks)
        for (i in 0 until numRecordBlocks) {
            val compSize = if (isV2) buf.long else (buf.int.toLong() and 0xFFFFFFFFL)
            val decompSize = if (isV2) buf.long else (buf.int.toLong() and 0xFFFFFFFFL)
            recordBlockSizes.add(compSize to decompSize)
        }

        // 6. Stream Record Blocks and match against keyEntries
        val batch = ArrayList<DictEntry>(batchSize)
        var totalImported = 0
        var keyIdx = 0
        var virtualOffset = 0L
        var rPos = buf.position()

        for ((compSize, decompSize) in recordBlockSizes) {
            if (rPos + compSize > data.size) break
            val blockRaw = data.copyOfRange(rPos, rPos + compSize.toInt())
            rPos += compSize.toInt()
            val decompressed = decompressBlock(blockRaw, decompSize.toInt())
            val blockEndVirtual = virtualOffset + decompressed.size

            while (keyIdx < keyEntries.size) {
                val entry = keyEntries[keyIdx]
                if (entry.offset >= blockEndVirtual) break

                val startInBlock = (entry.offset - virtualOffset).toInt().coerceAtLeast(0)
                val endInBlock = if (keyIdx + 1 < keyEntries.size) {
                    val nextOff = keyEntries[keyIdx + 1].offset
                    (nextOff - virtualOffset).toInt().coerceIn(startInBlock, decompressed.size)
                } else {
                    decompressed.size
                }

                if (endInBlock > startInBlock) {
                    val rawHtml = String(decompressed, startInBlock, endInBlock - startInBlock, charset)
                        .trimEnd('\u0000')
                    val cleaned = HtmlCleaner.clean(rawHtml)
                    if (entry.word.isNotBlank() && cleaned.isNotBlank()) {
                        batch.add(DictEntry(word = entry.word, definition = cleaned))
                        totalImported++
                        if (batch.size >= batchSize) {
                            onBatch(title, batch.toList())
                            batch.clear()
                            onProgress?.invoke(totalImported)
                        }
                    }
                }
                keyIdx++
            }
            virtualOffset = blockEndVirtual
        }

        if (batch.isNotEmpty()) {
            onBatch(title, batch.toList())
            batch.clear()
            onProgress?.invoke(totalImported)
        }

        return ParseResult(title, totalImported)
    }

    private fun decodeKeyBlockInfo(
        raw: ByteArray,
        isV2: Boolean,
        encrypted: Int,
        expectedSize: Int
    ): ByteArray {
        if (!isV2) return raw
        val working = raw.copyOf()
        if ((encrypted and 2) != 0 && working.size > 8) {
            // Standard MDict v2 fast_decrypt using RIPEMD-128(raw[4..7] + 0x95,0x36,0x00,0x00)
            val keySeed = ByteArray(8)
            System.arraycopy(working, 4, keySeed, 0, 4)
            keySeed[4] = 0x95.toByte()
            keySeed[5] = 0x36.toByte()
            keySeed[6] = 0x00.toByte()
            keySeed[7] = 0x00.toByte()
            val key = Ripemd128.hash(keySeed)
            fastDecrypt(working, 8, working.size - 8, key)
        }
        return decompressBlock(working, expectedSize)
    }

    private fun parseKeyBlockInfo(
        infoBytes: ByteArray,
        numKeyBlocks: Int,
        isV2: Boolean,
        isUtf16: Boolean
    ): List<Pair<Long, Long>> {
        val buf = ByteBuffer.wrap(infoBytes).order(ByteOrder.BIG_ENDIAN)
        val result = ArrayList<Pair<Long, Long>>(numKeyBlocks)
        val textTermSize = if (isV2) 1 else 0
        val unitSize = if (isUtf16) 2 else 1

        for (i in 0 until numKeyBlocks) {
            // Number of entries in this key block
            if (isV2) buf.long else buf.int
            // First headword size + bytes
            val firstLen = if (isV2) (buf.short.toInt() and 0xFFFF) else (buf.get().toInt() and 0xFF)
            buf.position(buf.position() + (firstLen + textTermSize) * unitSize)
            // Last headword size + bytes
            val lastLen = if (isV2) (buf.short.toInt() and 0xFFFF) else (buf.get().toInt() and 0xFF)
            buf.position(buf.position() + (lastLen + textTermSize) * unitSize)
            // Compressed & decompressed size of key block
            val compSize = if (isV2) buf.long else (buf.int.toLong() and 0xFFFFFFFFL)
            val decompSize = if (isV2) buf.long else (buf.int.toLong() and 0xFFFFFFFFL)
            result.add(compSize to decompSize)
        }
        return result
    }

    private fun parseKeyBlockEntries(
        blockBytes: ByteArray,
        isV2: Boolean,
        isUtf16: Boolean,
        charset: Charset,
        out: MutableList<KeyEntry>
    ) {
        val buf = ByteBuffer.wrap(blockBytes).order(ByteOrder.BIG_ENDIAN)
        while (buf.hasRemaining()) {
            val need = if (isV2) 8 else 4
            if (buf.remaining() < need) break
            val recordOffset = if (isV2) buf.long else (buf.int.toLong() and 0xFFFFFFFFL)
            val start = buf.position()
            var end = start
            if (isUtf16) {
                while (end + 1 < blockBytes.size) {
                    if (blockBytes[end] == 0.toByte() && blockBytes[end + 1] == 0.toByte()) {
                        buf.position(end + 2)
                        break
                    }
                    end += 2
                }
                if (end + 1 >= blockBytes.size) buf.position(blockBytes.size)
            } else {
                while (end < blockBytes.size) {
                    if (blockBytes[end] == 0.toByte()) {
                        buf.position(end + 1)
                        break
                    }
                    end++
                }
                if (end >= blockBytes.size) buf.position(blockBytes.size)
            }
            val word = String(blockBytes, start, end - start, charset).trim()
            if (word.isNotEmpty()) {
                out.add(KeyEntry(recordOffset, word))
            }
        }
    }

    private fun decompressBlock(raw: ByteArray, expectedSize: Int): ByteArray {
        if (raw.size < 8) return raw
        val compType = raw[0].toInt() and 0xFF
        val payload = raw.copyOfRange(8, raw.size)
        return when (compType) {
            0 -> payload
            2 -> inflateZlib(payload, expectedSize)
            1 -> throw IllegalArgumentException("此 MDX 使用 LZO 壓縮格式，請轉換為標準 zlib 壓縮的 MDX 或 StarDict 格式")
            else -> payload
        }
    }

    private fun inflateZlib(compressed: ByteArray, expectedSize: Int): ByteArray {
        val inflater = Inflater()
        val out = ByteArrayOutputStream(if (expectedSize > 0) expectedSize else compressed.size * 2)
        val buffer = ByteArray(16384)
        try {
            inflater.setInput(compressed)
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                if (count > 0) {
                    out.write(buffer, 0, count)
                } else if (inflater.needsInput() || inflater.needsDictionary()) {
                    break
                }
            }
        } finally {
            inflater.end()
        }
        return out.toByteArray()
    }

    private fun fastDecrypt(data: ByteArray, offset: Int, length: Int, key: ByteArray) {
        var previous = 0x36
        for (i in 0 until length) {
            var t = data[offset + i].toInt() and 0xFF
            t = ((t shr 4) or (t shl 4)) and 0xFF
            t = t xor previous xor (i and 0xFF) xor (key[i % key.size].toInt() and 0xFF)
            previous = data[offset + i].toInt() and 0xFF
            data[offset + i] = t.toByte()
        }
    }

    private fun parseXmlAttributes(xml: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        val regex = Regex("""(\w+)\s*=\s*"([^"]*)"""")
        regex.findAll(xml).forEach { m ->
            map[m.groupValues[1]] = m.groupValues[2]
        }
        return map
    }

    /**
     * Minimal RIPEMD-128 digest implementation required by MDict v2 encrypted key block headers.
     */
    internal object Ripemd128 {
        private val r1 = intArrayOf(
            0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15,
            7, 4, 13, 1, 10, 6, 15, 3, 12, 0, 9, 5, 2, 14, 11, 8,
            3, 10, 14, 4, 9, 15, 8, 1, 2, 7, 0, 6, 13, 11, 5, 12,
            1, 9, 11, 10, 0, 8, 12, 4, 13, 3, 7, 15, 14, 5, 6, 2
        )
        private val r2 = intArrayOf(
            5, 14, 7, 0, 9, 2, 11, 4, 13, 6, 15, 8, 1, 10, 3, 12,
            6, 11, 3, 7, 0, 13, 5, 10, 14, 15, 8, 12, 4, 9, 1, 2,
            15, 5, 1, 3, 7, 14, 6, 9, 11, 8, 12, 2, 10, 0, 4, 13,
            8, 6, 4, 1, 3, 11, 15, 0, 5, 12, 2, 13, 9, 7, 10, 14
        )
        private val s1 = intArrayOf(
            11, 14, 15, 12, 5, 8, 7, 9, 11, 13, 14, 15, 6, 7, 9, 8,
            7, 6, 8, 13, 11, 9, 7, 15, 7, 12, 15, 9, 11, 7, 13, 12,
            11, 13, 6, 7, 14, 9, 13, 15, 14, 8, 13, 6, 5, 12, 7, 5,
            11, 12, 14, 15, 14, 15, 9, 8, 9, 14, 5, 6, 8, 6, 5, 12
        )
        private val s2 = intArrayOf(
            8, 9, 9, 11, 13, 15, 15, 5, 7, 7, 8, 11, 14, 14, 12, 6,
            9, 13, 15, 7, 12, 8, 9, 11, 7, 7, 12, 7, 6, 15, 13, 11,
            9, 7, 15, 11, 8, 6, 6, 14, 12, 13, 5, 14, 13, 13, 7, 5,
            15, 5, 8, 11, 14, 14, 6, 14, 6, 9, 12, 9, 12, 5, 15, 8
        )

        fun hash(message: ByteArray): ByteArray {
            val bitLen = message.size.toLong() * 8L
            val padLen = ((56 - (message.size + 1) % 64) + 64) % 64
            val padded = ByteArray(message.size + 1 + padLen + 8)
            System.arraycopy(message, 0, padded, 0, message.size)
            padded[message.size] = 0x80.toByte()
            for (i in 0 until 8) {
                padded[padded.size - 8 + i] = ((bitLen ushr (8 * i)) and 0xFF).toByte()
            }

            var h0 = 0x67452301
            var h1 = 0xEFCDAB89.toInt()
            var h2 = 0x98BADCFE.toInt()
            var h3 = 0x10325476

            val x = IntArray(16)
            var off = 0
            while (off < padded.size) {
                for (i in 0 until 16) {
                    val j = off + i * 4
                    x[i] = (padded[j].toInt() and 0xFF) or
                        ((padded[j + 1].toInt() and 0xFF) shl 8) or
                        ((padded[j + 2].toInt() and 0xFF) shl 16) or
                        ((padded[j + 3].toInt() and 0xFF) shl 24)
                }

                var a1 = h0; var b1 = h1; var c1 = h2; var d1 = h3
                var a2 = h0; var b2 = h1; var c2 = h2; var d2 = h3

                for (j in 0 until 64) {
                    val f1 = when (j / 16) {
                        0 -> b1 xor c1 xor d1
                        1 -> (b1 and c1) or (b1.inv() and d1)
                        2 -> (b1 or c1.inv()) xor d1
                        else -> (b1 and d1) or (c1 and d1.inv())
                    }
                    val k1 = when (j / 16) {
                        0 -> 0x00000000
                        1 -> 0x5A827999
                        2 -> 0x6ED9EBA1
                        else -> 0x8F1BBCDC.toInt()
                    }
                    val t1 = Integer.rotateLeft(a1 + f1 + x[r1[j]] + k1, s1[j])
                    a1 = d1; d1 = c1; c1 = b1; b1 = t1

                    val f2 = when (j / 16) {
                        0 -> (b2 and d2) or (c2 and d2.inv())
                        1 -> (b2 or c2.inv()) xor d2
                        2 -> (b2 and c2) or (b2.inv() and d2)
                        else -> b2 xor c2 xor d2
                    }
                    val k2 = when (j / 16) {
                        0 -> 0x50A28BE6
                        1 -> 0x5C4DD124
                        2 -> 0x6D703EF3
                        else -> 0x00000000
                    }
                    val t2 = Integer.rotateLeft(a2 + f2 + x[r2[j]] + k2, s2[j])
                    a2 = d2; d2 = c2; c2 = b2; b2 = t2
                }

                val t = h1 + c1 + d2
                h1 = h2 + d1 + a2
                h2 = h3 + a1 + b2
                h3 = h0 + b1 + c2
                h0 = t
                off += 64
            }

            val out = ByteArray(16)
            val hs = intArrayOf(h0, h1, h2, h3)
            for (i in 0 until 4) {
                out[i * 4] = (hs[i] and 0xFF).toByte()
                out[i * 4 + 1] = ((hs[i] ushr 8) and 0xFF).toByte()
                out[i * 4 + 2] = ((hs[i] ushr 16) and 0xFF).toByte()
                out[i * 4 + 3] = ((hs[i] ushr 24) and 0xFF).toByte()
            }
            return out
        }
    }
}
