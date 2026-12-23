package com.gazelex.eink

import com.gazelex.eink.ai.GeminiClient
import com.gazelex.eink.epop.GamificationEngine
import com.gazelex.eink.epop.GrammarBank
import com.gazelex.eink.epop.PlacementTestEngine
import com.gazelex.eink.epop.SentenceAssembler
import com.gazelex.eink.epop.SpeakingEvaluator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EpopAndGeminiTest {

    @Test
    fun placementTestConvergesToC2WhenAllCorrectAndA1WhenAllWrong() {
        val high = PlacementTestEngine(20)
        repeat(20) { high.recordAnswer(true) }
        assertTrue(high.isFinished)
        val highRes = high.computeResult()
        assertEquals("C2", highRes.cefr)
        assertEquals("Lv.6", highRes.recommendedDeckPrefix)

        val low = PlacementTestEngine(20)
        repeat(20) { low.recordAnswer(false) }
        assertTrue(low.isFinished)
        val lowRes = low.computeResult()
        assertEquals("A1", lowRes.cefr)
        assertEquals("Lv.1", lowRes.recommendedDeckPrefix)
    }

    @Test
    fun speakingEvaluatorHandlesExactPartialAndPunctuation() {
        val exact = SpeakingEvaluator.evaluate(
            "Could I have a cup of iced latte, please?",
            "could i have a cup of iced latte please"
        )
        assertEquals(100, exact.accuracyPercent)
        assertTrue(exact.missedWords.isEmpty())

        val partial = SpeakingEvaluator.evaluate(
            "Reading on an e-ink screen feels great",
            "reading on an screen feels great"
        )
        assertEquals(6, partial.matchedCount)
        assertEquals(7, partial.totalWords)
        assertTrue(partial.accuracyPercent in 80..90)
        assertTrue(partial.annotatedDiff.contains("【✗e-ink】"))
    }

    @Test
    fun sentenceAssemblerMatchesIgnoringPunctuationAndCase() {
        val target = "Never have I seen such a clean app."
        val tiles = SentenceAssembler.splitIntoTiles(target)
        assertEquals(8, tiles.size)
        assertTrue(SentenceAssembler.isMatch(target, tiles))
        assertFalse(SentenceAssembler.isMatch(target, tiles.reversed()))
    }

    @Test
    fun gamificationLeagueProgression() {
        assertEquals("青銅聯賽", GamificationEngine.leagueForXp(0).first)
        assertEquals("白銀聯賽", GamificationEngine.leagueForXp(250).first)
        assertEquals("黃金聯賽", GamificationEngine.leagueForXp(900).first)
        assertEquals("白金聯賽", GamificationEngine.leagueForXp(2000).first)
        assertEquals("鑽石聯賽", GamificationEngine.leagueForXp(4000).first)
        assertEquals("大師聯賽", GamificationEngine.leagueForXp(7000).first)
    }

    @Test
    fun grammarBankHasRichCefrCoverage() {
        assertTrue(GrammarBank.grammarItems.size >= 30)
        assertTrue(GrammarBank.shadowingItems.size >= 12)
        assertTrue(GrammarBank.roleplayScenarios.size >= 6)
        val sortedForC1 = GrammarBank.grammarItemsForCefr("C1")
        assertEquals("C1", sortedForC1.first().cefr)
    }

    @Test
    fun geminiClientParsesResponseJsonAndModelsList() {
        val req = GeminiClient.buildRequestJson("Hello", "System", 0.5)
        assertTrue(req.contains("systemInstruction"))
        assertTrue(req.contains("Hello"))

        val fakeResponse = """
            {"candidates":[{"content":{"parts":[{"text":"```json\n{\"topic\":\"假設語氣\",\"answerSentence\":\"If I were you.\"}\n```"}]}}]}
        """.trimIndent()
        val rawText = GeminiClient.extractTextFromResponse(fakeResponse)
        val obj = GeminiClient.parseJsonObjectFromText(rawText)
        assertEquals("假設語氣", obj.getString("topic"))
        assertEquals("If I were you.", obj.getString("answerSentence"))

        val modelsJson = """
            {"models":[
              {"name":"models/gemini-3.8-flash","supportedGenerationMethods":["generateContent"]},
              {"name":"models/gemini-3.5-flash-lite","supportedGenerationMethods":["generateContent"]},
              {"name":"models/text-embedding-004","supportedGenerationMethods":["embedContent"]}
            ]}
        """.trimIndent()
        val models = GeminiClient.parseModelList(modelsJson)
        assertEquals(2, models.size)
        assertTrue(models.contains("gemini-3.8-flash"))
        assertTrue(models.contains("gemini-3.5-flash-lite"))
    }

    @Test
    fun wavAudioHelperAndGeminiTtsSchemaAreValid() {
        assertEquals(24000, com.gazelex.eink.tts.WavAudioHelper.parseSampleRate("audio/L16;codec=pcm;rate=24000"))
        assertTrue(com.gazelex.eink.tts.WavAudioHelper.isRawPcm("audio/L16;codec=pcm;rate=24000"))

        val pcm = ByteArray(100) { it.toByte() }
        val wav = com.gazelex.eink.tts.WavAudioHelper.pcmToWav(pcm, sampleRate = 24000)
        assertEquals(144, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))

        // Verify Gemini TTS JSON strictly omits forbidden temperature/maxOutputTokens parameters
        val ttsReq = GeminiClient.buildTtsRequestJson("Read aloud: hello", "Kore")
        assertTrue(ttsReq.contains("\"AUDIO\""))
        assertTrue(ttsReq.contains("\"Kore\""))
        assertFalse(ttsReq.contains("temperature"))
        assertFalse(ttsReq.contains("maxOutputTokens"))

        // Verify audio base64 extraction
        val b64 = java.util.Base64.getEncoder().encodeToString(pcm)
        val fakeAudioResp = """
            {"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"audio/L16;codec=pcm;rate=24000","data":"$b64"}}]}}]}
        """.trimIndent()
        val extracted = GeminiClient.extractAudioFromResponse(fakeAudioResp)
        assertTrue(extracted != null)
        assertEquals(100, extracted!!.first.size)
        assertEquals("audio/L16;codec=pcm;rate=24000", extracted.second)
    }
}
