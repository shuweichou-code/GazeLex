package com.gazelex.eink

import com.gazelex.eink.data.DictEntry
import com.gazelex.eink.dict.HtmlCleaner
import com.gazelex.eink.dict.LemmaHelper
import com.gazelex.eink.dict.MdxParser
import com.gazelex.eink.dict.StarDictParser
import com.gazelex.eink.dict.WordlistImporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Adler32
import java.util.zip.Deflater
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ParsersAndImportersTest {

    @Test
    fun htmlCleanerStripsTagsEntitiesAndAnkiSyntax() {
        val raw = "<style>b{color:red}</style><div><b>Hello</b><br/>&amp; {{c1::world::hint}} [sound:hi.mp3]</div>"
        val cleaned = HtmlCleaner.clean(raw)
        assertEquals("Hello\n& world", cleaned)
    }

    @Test
    fun lemmaHelperGeneratesExpectedBaseForms() {
        assertTrue(LemmaHelper.candidates("“studied.”").contains("study"))
        assertTrue(LemmaHelper.candidates("running").contains("run"))
        assertTrue(LemmaHelper.candidates("went").contains("go"))
        assertTrue(LemmaHelper.candidates("children").contains("child"))
        assertTrue(LemmaHelper.candidates("boxes").contains("box"))
    }

    @Test
    fun starDictZipWithDictDzParsesCorrectly() {
        val dictOut = ByteArrayOutputStream()
        val idxOut = ByteArrayOutputStream()

        fun addEntry(word: String, phonetic: String, htmlDef: String) {
            val offset = dictOut.size()
            val payload = ByteArrayOutputStream()
            payload.write(phonetic.toByteArray(Charsets.UTF_8))
            payload.write(0)
            payload.write(htmlDef.toByteArray(Charsets.UTF_8))
            val rec = payload.toByteArray()
            dictOut.write(rec)

            idxOut.write(word.toByteArray(Charsets.UTF_8))
            idxOut.write(0)
            val meta = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
                .putInt(offset)
                .putInt(rec.size)
                .array()
            idxOut.write(meta)
        }

        addEntry("alpha", "/ˈælfə/", "<b>n.</b> 第一個希臘字母")
        addEntry("辞書", "じしょ", "n. 辭典<br>例：辞書を引く")

        val ifo = """
            StarDict's dict ifo file
            version=2.4.2
            wordcount=2
            idxfilesize=${idxOut.size()}
            bookname=測試星際譯王辭典
            sametypesequence=th
        """.trimIndent()

        // Gzip the .dict into .dict.dz
        val dzOut = ByteArrayOutputStream()
        GZIPOutputStream(dzOut).use { it.write(dictOut.toByteArray()) }

        // Pack into ZIP
        val zipOut = ByteArrayOutputStream()
        ZipOutputStream(zipOut).use { zos ->
            zos.putNextEntry(ZipEntry("test/sample.ifo"))
            zos.write(ifo.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("test/sample.idx"))
            zos.write(idxOut.toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("test/sample.dict.dz"))
            zos.write(dzOut.toByteArray())
            zos.closeEntry()
        }

        val parsed = mutableListOf<DictEntry>()
        val result = StarDictParser.parseZip(ByteArrayInputStream(zipOut.toByteArray())) { _, batch ->
            parsed.addAll(batch)
        }

        assertEquals("測試星際譯王辭典", result.bookName)
        assertEquals(2, result.totalImported)
        assertEquals("alpha", parsed[0].word)
        assertEquals("/ˈælfə/", parsed[0].phonetic)
        assertEquals("n. 第一個希臘字母", parsed[0].definition)
        assertEquals("辞書", parsed[1].word)
        assertEquals("じしょ", parsed[1].phonetic)
        assertTrue(parsed[1].definition.contains("辭典"))
    }

    @Test
    fun ripemd128MatchesStandardTestVectors() {
        fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
        assertEquals("cdf26213a150dc3ecb610f18f6b38b46", MdxParser.Ripemd128.hash(ByteArray(0)).toHex())
        assertEquals("c14a12199c66e4ba84636b0f69144c77", MdxParser.Ripemd128.hash("abc".toByteArray()).toHex())
    }

    @Test
    fun mdxV2ZlibBinaryParsesCorrectly() {
        val mdxBytes = buildMinimalMdxV2(
            title = "測試 MDX 辭典",
            entries = listOf(
                "apple" to "<p>n. 蘋果</p>",
                "banana" to "<div>n. 香蕉<br>Yellow fruit</div>"
            )
        )

        val collected = mutableListOf<DictEntry>()
        val res = MdxParser.parseBytes(mdxBytes) { _, batch ->
            collected.addAll(batch)
        }

        assertEquals("測試 MDX 辭典", res.title)
        assertEquals(2, res.totalImported)
        assertEquals("apple", collected[0].word)
        assertEquals("n. 蘋果", collected[0].definition)
        assertEquals("banana", collected[1].word)
        assertEquals("n. 香蕉\nYellow fruit", collected[1].definition)
    }

    @Test
    fun wordlistCsvAnkiTxtAndRoundTripExport() {
        val csv = "\uFEFFword,meaning,phonetic,example,tags\n" +
            "\"ephemeral\",\"短暫的, 轉瞬即逝\",\"/ɪˈfɛm.ər.əl/\",\"Fame is \"\"ephemeral\"\".\",\"GRE\"\n" +
            "ubiquitous,無處不在的,,,TOEIC\n"

        val cards = WordlistImporter.parseWordlist(ByteArrayInputStream(csv.toByteArray()), deckId = 1)
        assertEquals(2, cards.size)
        assertEquals("ephemeral", cards[0].word)
        assertEquals("短暫的, 轉瞬即逝", cards[0].meaning)
        assertEquals("Fame is \"ephemeral\".", cards[0].example)

        // Export and re-import round trip
        val out = ByteArrayOutputStream()
        WordlistImporter.exportCardsToCsv(cards, out)
        val roundTripped = WordlistImporter.parseWordlist(ByteArrayInputStream(out.toByteArray()), deckId = 2)
        assertEquals(2, roundTripped.size)
        assertEquals(cards[0].meaning, roundTripped[0].meaning)
        assertEquals(cards[0].example, roundTripped[0].example)

        // Plain word-per-line TXT with auto-enrichment from offline dict
        val plainTxt = "resilient\nunknownword\n"
        val enriched = WordlistImporter.parseWordlist(ByteArrayInputStream(plainTxt.toByteArray()), deckId = 3) { w ->
            if (w == "resilient") DictEntry(word = "resilient", phonetic = "/rɪˈzɪl.jənt/", definition = "有彈性的")
            else null
        }
        assertEquals(2, enriched.size)
        assertEquals("有彈性的", enriched[0].meaning)
        assertEquals("/rɪˈzɪl.jənt/", enriched[0].phonetic)
    }

    @Test
    fun prebuiltDbAssetIsValidGzippedSqlite() {
        val assetFile = java.io.File("src/main/assets/gazelex_prebuilt.db.z")
        assertTrue("Expected prebuilt DB asset at ${assetFile.absolutePath}", assetFile.exists())
        val header = ByteArray(16)
        java.util.zip.GZIPInputStream(assetFile.inputStream()).use { gis ->
            var readTotal = 0
            while (readTotal < header.size) {
                val n = gis.read(header, readTotal, header.size - readTotal)
                if (n <= 0) break
                readTotal += n
            }
        }
        assertEquals("SQLite format 3\u0000", String(header, Charsets.US_ASCII))
    }

    private fun buildMinimalMdxV2(title: String, entries: List<Pair<String, String>>): ByteArray {
        val out = ByteArrayOutputStream()

        fun writeInt(v: Int) = out.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(v).array())
        fun writeLong(v: Long) = out.write(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(v).array())

        fun zlibWrap(raw: ByteArray): ByteArray {
            val deflater = Deflater()
            deflater.setInput(raw)
            deflater.finish()
            val comp = ByteArrayOutputStream()
            val buf = ByteArray(1024)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                comp.write(buf, 0, n)
            }
            deflater.end()
            val adler = Adler32().apply { update(raw) }.value.toInt()
            val wrapped = ByteArrayOutputStream()
            wrapped.write(byteArrayOf(0x02, 0x00, 0x00, 0x00)) // zlib compression header
            wrapped.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(adler).array())
            wrapped.write(comp.toByteArray())
            return wrapped.toByteArray()
        }

        // 1. Header XML (UTF-16LE + null terminator)
        val xml = """<Dictionary GeneratedByEngineVersion="2.0" Encrypted="0" Encoding="UTF-8" Title="$title"/>""" + "\u0000"
        val headerBytes = xml.toByteArray(Charsets.UTF_16LE)
        writeInt(headerBytes.size)
        out.write(headerBytes)
        writeInt(Adler32().apply { update(headerBytes) }.value.toInt())

        // Build record raw block & key block
        val recordRaw = ByteArrayOutputStream()
        val keyBlockRaw = ByteArrayOutputStream()
        for ((word, html) in entries) {
            val recOff = recordRaw.size().toLong()
            recordRaw.write(html.toByteArray(Charsets.UTF_8))
            recordRaw.write(0)
            keyBlockRaw.write(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(recOff).array())
            keyBlockRaw.write(word.toByteArray(Charsets.UTF_8))
            keyBlockRaw.write(0)
        }

        val keyBlockDecomp = keyBlockRaw.toByteArray()
        val keyBlockComp = zlibWrap(keyBlockDecomp)

        // Key Block Info (1 key block)
        val kbiRaw = ByteArrayOutputStream()
        val firstWord = entries.first().first.toByteArray(Charsets.UTF_8)
        val lastWord = entries.last().first.toByteArray(Charsets.UTF_8)
        kbiRaw.write(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(entries.size.toLong()).array())
        kbiRaw.write(ByteBuffer.allocate(2).order(ByteOrder.BIG_ENDIAN).putShort(firstWord.size.toShort()).array())
        kbiRaw.write(firstWord)
        kbiRaw.write(0)
        kbiRaw.write(ByteBuffer.allocate(2).order(ByteOrder.BIG_ENDIAN).putShort(lastWord.size.toShort()).array())
        kbiRaw.write(lastWord)
        kbiRaw.write(0)
        kbiRaw.write(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(keyBlockComp.size.toLong()).array())
        kbiRaw.write(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(keyBlockDecomp.size.toLong()).array())

        val kbiDecomp = kbiRaw.toByteArray()
        val kbiComp = zlibWrap(kbiDecomp)

        // 2. Key Section Header (v2: 5 longs + 4-byte checksum)
        writeLong(1L) // numKeyBlocks
        writeLong(entries.size.toLong()) // numEntries
        writeLong(kbiDecomp.size.toLong())
        writeLong(kbiComp.size.toLong())
        writeLong(keyBlockComp.size.toLong())
        writeInt(0) // checksum placeholder

        // 3. Key Block Info + 4. Key Block Data
        out.write(kbiComp)
        out.write(keyBlockComp)

        // 5. Record Section Header + Record Block Info + Record Block Data
        val recDecomp = recordRaw.toByteArray()
        val recComp = zlibWrap(recDecomp)
        writeLong(1L) // numRecordBlocks
        writeLong(entries.size.toLong()) // numEntries
        writeLong(16L) // recordBlockInfoSize (2 longs)
        writeLong(recComp.size.toLong()) // recordBlockDataSize
        writeLong(recComp.size.toLong())
        writeLong(recDecomp.size.toLong())
        out.write(recComp)

        return out.toByteArray()
    }
}
