package com.gazelex.eink.ai

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

/**
 * Lightweight zero-dependency REST client for Google Gemini Free Tier API
 * (https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent).
 *
 * Includes automatic fallback across current free-tier Flash / Flash-Lite models and
 * model auto-discovery so users can plug in a free Google AI Studio key effortlessly.
 */
object GeminiClient {

    val FREE_TIER_MODELS = listOf(
        "gemini-3.8-flash",
        "gemini-3.5-flash-lite",
        "gemini-3.1-flash-lite",
        "gemini-2.5-flash"
    )

    val FREE_TTS_MODELS = listOf(
        "gemini-3.8-flash-lite-tts",
        "gemini-3.8-flash-tts",
        "gemini-2.5-flash-preview-tts"
    )

    data class VoicePreset(
        val id: String,
        val label: String
    )

    val TTS_VOICES = listOf(
        VoicePreset("Kore", "Kore（女聲・自然清晰・推薦）"),
        VoicePreset("Zephyr", "Zephyr（女聲・輕快溫暖）"),
        VoicePreset("Aoede", "Aoede（女聲・知性播報）"),
        VoicePreset("Puck", "Puck（男聲・親切自然）"),
        VoicePreset("Charon", "Charon（男聲・沉穩低沉）"),
        VoicePreset("Fenrir", "Fenrir（男聲・渾厚清晰）")
    )

    data class SpeechAudioResult(
        val audioBytes: ByteArray,
        val fileExtension: String, // "wav" or "mp3"
        val modelUsed: String
    )

    data class AiResult(
        val text: String,
        val modelUsed: String
    )

    data class ChatTurn(
        val role: String, // "user" or "model"
        val text: String
    )

    data class ClozeExercise(
        val sentenceWithBlank: String,
        val fullSentence: String,
        val chineseHint: String,
        val answerWord: String,
        val explanation: String
    )

    data class GrammarExercise(
        val topic: String,
        val chinesePrompt: String,
        val answerSentence: String,
        val explanation: String
    )

    data class RoleplayReply(
        val aiEnglish: String,
        val aiChinese: String,
        val feedback: String,
        val suggestedReplies: List<String>
    )

    data class TokoReply(
        val userTranscript: String,
        val aiEnglish: String,
        val aiChinese: String,
        val correctedEnglish: String,
        val nativeUpgrade: String,
        val pronunciationFeedback: String,
        val explanation: String,
        val usedTargetWords: List<String>,
        val suggestedReplies: List<String>
    )

    data class AudioShadowingResult(
        val transcript: String,
        val pronunciationScore: Int,
        val feedback: String
    )

    data class StuckPhraseSuggestion(
        val english: String,
        val tone: String,
        val note: String
    )

    /**
     * Generates text using the user's preferred Gemini model, automatically falling back
     * across free-tier models on 404/429 model-unavailable errors.
     */
    fun generateText(
        apiKey: String,
        preferredModel: String,
        prompt: String,
        systemInstruction: String = "",
        temperature: Double = 0.6
    ): AiResult {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            throw IllegalStateException("尚未設定 Gemini 免費 API Key，請先點右上角「設定 → Gemini 免費 API 設定」輸入金鑰。")
        }

        val candidates = LinkedHashSet<String>()
        if (preferredModel.isNotBlank()) candidates.add(preferredModel.trim())
        candidates.addAll(FREE_TIER_MODELS)

        var lastError: Exception? = null
        for (model in candidates) {
            try {
                val rawJson = postGenerateContent(
                    apiKey = cleanKey,
                    model = model,
                    prompt = prompt,
                    systemInstruction = systemInstruction,
                    temperature = temperature
                )
                val text = extractTextFromResponse(rawJson)
                if (text.isNotBlank()) {
                    return AiResult(text = text.trim(), modelUsed = model)
                }
            } catch (e: HttpStatusException) {
                lastError = e
                // On 401/403 (bad key or restricted), don't loop other models
                if (e.code == 401 || e.code == 403) throw e
                // On 404 (retired model) or 429 (model quota), try next free-tier fallback model
            } catch (e: Exception) {
                throw e
            }
        }
        throw lastError ?: IllegalStateException("無法連線至 Gemini API，請檢查 Wi-Fi 與 API Key。")
    }

    /**
     * Multimodal generateContent accepting a WAV/MP3 audio clip alongside a text prompt.
     * Enables true voice conversation and pronunciation evaluation even on e-readers
     * without Google Speech Services installed.
     */
    fun generateTextWithAudio(
        apiKey: String,
        preferredModel: String,
        prompt: String,
        audioBytes: ByteArray,
        audioMimeType: String = "audio/wav",
        systemInstruction: String = "",
        temperature: Double = 0.5
    ): AiResult {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            throw IllegalStateException("尚未設定 Gemini 免費 API Key，請先點右上角「設定 → Gemini 免費 API 設定」輸入金鑰。")
        }
        if (audioBytes.isEmpty()) {
            throw IllegalArgumentException("錄音內容為空，請靠近麥克風再試一次。")
        }

        val candidates = LinkedHashSet<String>()
        if (preferredModel.isNotBlank()) candidates.add(preferredModel.trim())
        candidates.addAll(FREE_TIER_MODELS)

        val payload = buildAudioPromptRequestJson(
            prompt = prompt,
            audioBytes = audioBytes,
            audioMimeType = audioMimeType,
            systemInstruction = systemInstruction,
            temperature = temperature
        )

        var lastError: Exception? = null
        for (model in candidates) {
            try {
                val rawJson = postRawPayload(
                    apiKey = cleanKey,
                    model = model,
                    payload = payload,
                    readTimeoutMs = 45_000
                )
                val text = extractTextFromResponse(rawJson)
                if (text.isNotBlank()) {
                    return AiResult(text = text.trim(), modelUsed = model)
                }
            } catch (e: HttpStatusException) {
                lastError = e
                if (e.code == 401 || e.code == 403) throw e
            } catch (e: Exception) {
                throw e
            }
        }
        throw lastError ?: IllegalStateException("無法連線至 Gemini 語音理解服務，請檢查 Wi-Fi 與 API Key。")
    }

    /**
     * Lists available text-generation Gemini models for the user's API key.
     */
    fun listAvailableModels(apiKey: String): List<String> {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) throw IllegalArgumentException("請先輸入 Gemini API Key")
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models?pageSize=100")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("x-goog-api-key", cleanKey)
        }
        try {
            val code = conn.responseCode
            val body = readStream(if (code in 200..299) conn.inputStream else conn.errorStream)
            if (code !in 200..299) {
                throw HttpStatusException(code, parseApiErrorMessage(body, code))
            }
            return parseModelList(body)
        } finally {
            conn.disconnect()
        }
    }

    // ==================== HIGH-LEVEL EPOP AI FEATURES ====================

    fun explainWordDeepDive(
        apiKey: String,
        model: String,
        word: String,
        baseMeaning: String,
        cefr: String
    ): AiResult {
        val prompt = """
            請針對英文單字「$word」（基本釋義：$baseMeaning），為 CEFR $cefr 程度的台灣學習者提供精簡清晰的繁體中文深度解析（適合黑白電子紙閱讀，避免 Markdown 複雜符號）：
            1. 【核心語感與記憶法】：字根字首或聯想助記（2行內）
            2. 【實用雙語例句】：3句（生活／商務／閱讀），每句附自然繁體中文翻譯
            3. 【高頻搭配詞】：3～4個常用片語與中文
            4. 【近義詞辨析】：1～2個易混淆字與差別說明
        """.trimIndent()
        return generateText(
            apiKey = apiKey,
            preferredModel = model,
            prompt = prompt,
            systemInstruction = "你是台灣最受歡迎的英文老師，回答永遠使用繁體中文（台灣用語）、排版乾淨精簡。",
            temperature = 0.5
        )
    }

    fun generateVocabCloze(
        apiKey: String,
        model: String,
        word: String,
        meaning: String,
        cefr: String
    ): Pair<ClozeExercise, String> {
        val prompt = """
            請為單字 "$word"（中文：$meaning）設計 1 題 Epop 風格的英文「例句填空題」，難度符合 CEFR $cefr。
            請嚴格只回傳 JSON（不要加 ```json 或多餘文字），格式如下：
            {
              "fullSentence": "包含該單字的完整自然英文例句（長度 8-16 字）",
              "sentenceWithBlank": "把該單字（或其詞形變化）替換成 _____ 的句子",
              "answerWord": "空格內應填入的正確英文單字",
              "chineseHint": "整句自然繁體中文翻譯",
              "explanation": "簡短繁體中文解說此單字在句中的用法與搭配詞"
            }
        """.trimIndent()
        val res = generateText(apiKey, model, prompt, temperature = 0.6)
        val obj = parseJsonObjectFromText(res.text)
        val exercise = ClozeExercise(
            sentenceWithBlank = obj.optString("sentenceWithBlank").ifBlank { "Please use _____ in a sentence." },
            fullSentence = obj.optString("fullSentence").ifBlank { word },
            chineseHint = obj.optString("chineseHint").ifBlank { meaning },
            answerWord = obj.optString("answerWord").ifBlank { word },
            explanation = obj.optString("explanation").ifBlank { meaning }
        )
        return exercise to res.modelUsed
    }

    fun generateGrammarQuestion(
        apiKey: String,
        model: String,
        cefr: String,
        topicHint: String = ""
    ): Pair<GrammarExercise, String> {
        val topicLine = if (topicHint.isNotBlank()) "指定文法主題：$topicHint" else "隨機挑選適合 CEFR $cefr 的實用文法（如時態、假設語氣、被動語態、關係子句、分詞構句、多益句型等）"
        val prompt = """
            請設計 1 題 Epop 風格的「英文句子重組文法題」。
            $topicLine
            請嚴格只回傳 JSON（不要加 ```json 或其他文字），格式如下：
            {
              "topic": "文法重點名稱（繁體中文，10字內）",
              "chinesePrompt": "要翻譯重組的自然繁體中文句子",
              "answerSentence": "正確的英文句子（6-12個英文單字，只用一般標點）",
              "explanation": "清晰易懂的繁體中文文法解析（說明語序與關鍵結構，60-120字）"
            }
        """.trimIndent()
        val res = generateText(apiKey, model, prompt, temperature = 0.7)
        val obj = parseJsonObjectFromText(res.text)
        val exercise = GrammarExercise(
            topic = obj.optString("topic").ifBlank { "AI 文法重組" },
            chinesePrompt = obj.optString("chinesePrompt"),
            answerSentence = obj.optString("answerSentence"),
            explanation = obj.optString("explanation")
        )
        if (exercise.answerSentence.isBlank()) {
            throw IllegalStateException("AI 回傳的文法題格式不完整，請再試一次")
        }
        return exercise to res.modelUsed
    }

    fun explainGrammarMistake(
        apiKey: String,
        model: String,
        topic: String,
        chinesePrompt: String,
        correctSentence: String,
        userSentence: String
    ): AiResult {
        val prompt = """
            學習者在英文句子重組題目答錯了，請用繁體中文給出簡短精準的文法教學（120字以內）：
            文法主題：$topic
            中文題目：$chinesePrompt
            正確英文：$correctSentence
            學習者拼出：$userSentence
            請指出錯在哪裡、正確語序規則，並多給 1 個類似結構的簡短例句。
        """.trimIndent()
        return generateText(apiKey, model, prompt, temperature = 0.4)
    }

    fun evaluateSpeaking(
        apiKey: String,
        model: String,
        targetSentence: String,
        spokenTranscript: String
    ): AiResult {
        val prompt = """
            學習者正在練習英文聽力跟讀口說：
            標準句子：$targetSentence
            語音辨識結果：$spokenTranscript
            請用台灣繁體中文簡潔分析（120字內）：
            1. 哪些單字發音可能混淆或漏唸（含 IPA 重點音標提示）
            2. 連音（Linking）與重音（Stress）朗讀技巧
            3. 一句鼓勵的話
        """.trimIndent()
        return generateText(apiKey, model, prompt, temperature = 0.5)
    }

    fun chatRoleplay(
        apiKey: String,
        model: String,
        scenarioTitle: String,
        scenarioDesc: String,
        cefr: String,
        history: List<ChatTurn>,
        userMessage: String
    ): Pair<RoleplayReply, String> {
        val historyText = history.takeLast(8).joinToString("\n") { turn ->
            val who = if (turn.role == "user") "Learner" else "Partner"
            "$who: ${turn.text}"
        }
        val prompt = """
            情境角色扮演：$scenarioTitle（$scenarioDesc）
            學習者程度：CEFR $cefr
            過去對話：
            ${historyText.ifBlank { "(剛開始對話)" }}

            學習者剛剛說："$userMessage"

            請扮演情境中的母語夥伴回應對話，並同時當學習者的英文教練。
            請嚴格只回傳 JSON（不要加 ```json 或額外說明）：
            {
              "aiEnglish": "你的自然英文回應（1-2句，符合 CEFR $cefr 難度）",
              "aiChinese": "你的回應的自然繁體中文翻譯",
              "feedback": "針對學習者剛剛那句話的繁體中文文法修正與更道地的說法建議（若說得很好就稱讚並補充一個進階表達；剛開場則留空字串）",
              "suggestedReplies": ["學習者下一句可參考的英文回覆1", "學習者下一句可參考的英文回覆2"]
            }
        """.trimIndent()

        val res = generateText(
            apiKey = apiKey,
            preferredModel = model,
            prompt = prompt,
            systemInstruction = "你是 Epop 風格的友善英文對話教練，回應永遠遵守純 JSON 格式。",
            temperature = 0.7
        )
        val obj = parseJsonObjectFromText(res.text)
        val suggestions = mutableListOf<String>()
        val arr = obj.optJSONArray("suggestedReplies")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i).trim()
                if (s.isNotEmpty()) suggestions.add(s)
            }
        }
        val reply = RoleplayReply(
            aiEnglish = obj.optString("aiEnglish").ifBlank { "That sounds great! Tell me more." },
            aiChinese = obj.optString("aiChinese").ifBlank { "" },
            feedback = obj.optString("feedback").ifBlank { "" },
            suggestedReplies = suggestions
        )
        return reply to res.modelUsed
    }

    // ==================== TOKO VOICE TUTOR & PLAN A AI FEATURES ====================

    /**
     * Toko-style contextual speaking turn supporting BOTH text input and direct WAV voice recording.
     * Integrates today's Epop target words (nudging the learner to use them) and returns structured
     * grammar correction, more natural native upgrade, pronunciation feedback, and suggested replies.
     */
    fun tokoRoleplayTurn(
        apiKey: String,
        model: String,
        scenarioTitle: String,
        scenarioDesc: String,
        cefr: String,
        history: List<ChatTurn>,
        targetWords: List<String>,
        userText: String = "",
        audioWavBytes: ByteArray? = null
    ): Pair<TokoReply, String> {
        val historyText = history.takeLast(8).joinToString("\n") { turn ->
            val who = if (turn.role == "user") "Learner" else "Partner"
            "$who: ${turn.text}"
        }
        val targetsLine = if (targetWords.isEmpty()) {
            "（本次無指定目標單字）"
        } else {
            targetWords.joinToString(", ")
        }
        val inputLine = if (audioWavBytes != null && audioWavBytes.isNotEmpty()) {
            "學習者剛剛透過「麥克風語音錄音」回答（請直接聆聽附帶的音檔，先精準轉寫為 userTranscript，並評估其發音、連音與語調；若學習者卡詞夾雜中文，也請理解意思並在 correctedEnglish / nativeUpgrade 教他正確英文說法）。"
        } else {
            "學習者剛剛說：「$userText」（若學習者卡詞夾雜中文，請理解意思並在 correctedEnglish / nativeUpgrade 教他道地英文）。"
        }

        val prompt = """
            你是 Toko 風格的真人感英語口說實戰夥伴＋教練，正在進行「方案 A：Epop ＋ Toko 實戰對話」。
            情境話題：$scenarioTitle（$scenarioDesc）
            學習者程度：CEFR $cefr
            今日 Epop 實戰目標字（鼓勵學習者刻意造句用到）：$targetsLine
            過去對話：
            ${historyText.ifBlank { "(剛開始對話)" }}

            $inputLine

            請嚴格只回傳純 JSON（不要加 ```json 或額外文字），欄位如下：
            {
              "userTranscript": "學習者剛剛實際說的英文句子（若為語音則忠實轉錄；若為文字則原樣回填）",
              "aiEnglish": "你身為對話夥伴的自然英文接話（1-2句，結尾可拋一個自然問題延續對話，並適時創造機會讓學習者用到未使用的目標字）",
              "aiChinese": "aiEnglish 的自然繁體中文翻譯",
              "correctedEnglish": "修正學習者文法／用字錯誤後的正確英文整句（若原句完全無文法錯誤可填原句或空字串）",
              "nativeUpgrade": "更像母語人士的道地、自然替代表達（1句自然口語英文，適合用來跟讀背誦）",
              "pronunciationFeedback": "若有語音檔，用台灣繁體中文簡評發音清晰度、重音或連音技巧（40字內）；若為純文字輸入則留空字串",
              "explanation": "用台灣繁體中文簡潔說明修正原因與為什麼 nativeUpgrade 更自然（60字內）",
              "usedTargetWords": ["若學習者這句有成功用到今日目標字，列出原目標字；否則空陣列"],
              "suggestedReplies": ["下一句自然回覆提示1（若還有未用的目標字，請務必在這句示範怎麼自然用進去）", "下一句自然回覆提示2"]
            }
        """.trimIndent()

        val sysPrompt = "你是 Toko 風格的專業英語口說家教，擅長給台灣學習者即時糾正與更自然的母語替代表達。回覆永遠嚴格輸出合法 JSON。"
        val res = if (audioWavBytes != null && audioWavBytes.isNotEmpty()) {
            generateTextWithAudio(
                apiKey = apiKey,
                preferredModel = model,
                prompt = prompt,
                audioBytes = audioWavBytes,
                audioMimeType = "audio/wav",
                systemInstruction = sysPrompt,
                temperature = 0.65
            )
        } else {
            generateText(
                apiKey = apiKey,
                preferredModel = model,
                prompt = prompt,
                systemInstruction = sysPrompt,
                temperature = 0.65
            )
        }
        return parseTokoReply(res.text, fallbackUserText = userText) to res.modelUsed
    }

    internal fun parseTokoReply(rawText: String, fallbackUserText: String = ""): TokoReply {
        val obj = parseJsonObjectFromText(rawText)
        val suggestions = mutableListOf<String>()
        obj.optJSONArray("suggestedReplies")?.let { arr ->
            for (i in 0 until arr.length()) {
                val s = arr.optString(i).trim()
                if (s.isNotEmpty()) suggestions.add(s)
            }
        }
        val usedTargets = mutableListOf<String>()
        obj.optJSONArray("usedTargetWords")?.let { arr ->
            for (i in 0 until arr.length()) {
                val s = arr.optString(i).trim()
                if (s.isNotEmpty()) usedTargets.add(s)
            }
        }
        return TokoReply(
            userTranscript = obj.optString("userTranscript").trim().ifBlank { fallbackUserText },
            aiEnglish = obj.optString("aiEnglish").trim().ifBlank { "That makes sense! Could you tell me a bit more?" },
            aiChinese = obj.optString("aiChinese").trim(),
            correctedEnglish = obj.optString("correctedEnglish").trim(),
            nativeUpgrade = obj.optString("nativeUpgrade").trim(),
            pronunciationFeedback = obj.optString("pronunciationFeedback").trim(),
            explanation = obj.optString("explanation").trim(),
            usedTargetWords = usedTargets,
            suggestedReplies = suggestions
        )
    }

    /**
     * Helps learners who get stuck mid-conversation by translating a Chinese word/idea into
     * 3 natural English expressions tailored to the active Toko conversation scenario.
     */
    fun translateChineseStuckPhrase(
        apiKey: String,
        model: String,
        chineseQuery: String,
        scenarioTitle: String,
        cefr: String
    ): Pair<List<StuckPhraseSuggestion>, String> {
        val prompt = """
            學習者在英文實戰對話（情境：$scenarioTitle，程度 CEFR $cefr）中突然卡詞，想用英文表達：「$chineseQuery」。
            請提供 3 個最實用的道地英文說法（從簡單直白到母語道地）。
            請嚴格只回傳 JSON（不要加 ```json 或額外說明）：
            {
              "options": [
                {"english": "英文表達1（完整片語或短句）", "tone": "日常自然", "note": "繁體中文使用重點（25字內）"},
                {"english": "英文表達2", "tone": "禮貌職場", "note": "繁體中文使用重點（25字內）"},
                {"english": "英文表達3", "tone": "簡短口語", "note": "繁體中文使用重點（25字內）"}
              ]
            }
        """.trimIndent()
        val res = generateText(apiKey, model, prompt, temperature = 0.5)
        val obj = parseJsonObjectFromText(res.text)
        val list = mutableListOf<StuckPhraseSuggestion>()
        obj.optJSONArray("options")?.let { arr ->
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val en = item.optString("english").trim()
                if (en.isNotEmpty()) {
                    list.add(
                        StuckPhraseSuggestion(
                            english = en,
                            tone = item.optString("tone").ifBlank { "實用" },
                            note = item.optString("note")
                        )
                    )
                }
            }
        }
        return list to res.modelUsed
    }

    /**
     * Evaluates a learner's actual WAV voice recording against a target English sentence
     * (used in Epop shadowing and Plan A Phase 3 corrected-sentence replay drill).
     */
    fun evaluateSpokenAudioShadowing(
        apiKey: String,
        model: String,
        targetSentence: String,
        audioWavBytes: ByteArray
    ): Pair<AudioShadowingResult, String> {
        val prompt = """
            學習者正在大聲跟讀這句標準英文：
            "$targetSentence"
            請聆聽附帶的學習者錄音，忠實轉錄他實際唸出的英文，並評分發音清晰度與流暢度（0-100）。
            請嚴格只回傳純 JSON（不要加 ```json）：
            {
              "transcript": "忠實轉錄學習者實際唸出的英文（不可直接抄標準句）",
              "pronunciationScore": 85,
              "feedback": "用台灣繁體中文給出簡潔發音建議（指出哪個字重音／尾音／連音可更好＋一句鼓勵，80字內）"
            }
        """.trimIndent()
        val res = generateTextWithAudio(
            apiKey = apiKey,
            preferredModel = model,
            prompt = prompt,
            audioBytes = audioWavBytes,
            audioMimeType = "audio/wav",
            systemInstruction = "你是專業英語發音教練，請客觀聆聽音檔並嚴格回傳 JSON。",
            temperature = 0.3
        )
        val obj = parseJsonObjectFromText(res.text)
        val parsed = AudioShadowingResult(
            transcript = obj.optString("transcript").trim(),
            pronunciationScore = obj.optInt("pronunciationScore", 80).coerceIn(0, 100),
            feedback = obj.optString("feedback").trim()
        )
        return parsed to res.modelUsed
    }

    // ==================== HTTP & JSON HELPERS ====================

    private fun postGenerateContent(
        apiKey: String,
        model: String,
        prompt: String,
        systemInstruction: String,
        temperature: Double
    ): String {
        val payload = buildRequestJson(prompt, systemInstruction, temperature)
        return postRawPayload(apiKey, model, payload, readTimeoutMs = 35_000)
    }

    private fun postRawPayload(
        apiKey: String,
        model: String,
        payload: String,
        readTimeoutMs: Int = 35_000
    ): String {
        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = readTimeoutMs
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("x-goog-api-key", apiKey)
        }

        try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload) }
            val code = conn.responseCode
            val body = readStream(if (code in 200..299) conn.inputStream else conn.errorStream)
            if (code !in 200..299) {
                throw HttpStatusException(code, parseApiErrorMessage(body, code))
            }
            return body
        } finally {
            conn.disconnect()
        }
    }

    internal fun buildRequestJson(prompt: String, systemInstruction: String = "", temperature: Double = 0.6): String {
        val root = JSONObject()
        if (systemInstruction.isNotBlank()) {
            root.put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction)))
            )
        }
        val contentObj = JSONObject()
            .put("role", "user")
            .put("parts", JSONArray().put(JSONObject().put("text", prompt)))
        root.put("contents", JSONArray().put(contentObj))
        root.put(
            "generationConfig",
            JSONObject()
                .put("temperature", temperature)
                .put("maxOutputTokens", 1024)
        )
        return root.toString()
    }

    internal fun buildAudioPromptRequestJson(
        prompt: String,
        audioBytes: ByteArray,
        audioMimeType: String = "audio/wav",
        systemInstruction: String = "",
        temperature: Double = 0.5
    ): String {
        val root = JSONObject()
        if (systemInstruction.isNotBlank()) {
            root.put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction)))
            )
        }
        val b64Audio = java.util.Base64.getEncoder().encodeToString(audioBytes)
        val audioPart = JSONObject().put(
            "inlineData",
            JSONObject()
                .put("mimeType", audioMimeType)
                .put("data", b64Audio)
        )
        val textPart = JSONObject().put("text", prompt)
        val contentObj = JSONObject()
            .put("role", "user")
            .put("parts", JSONArray().put(audioPart).put(textPart))
        root.put("contents", JSONArray().put(contentObj))
        root.put(
            "generationConfig",
            JSONObject()
                .put("temperature", temperature)
                .put("maxOutputTokens", 1280)
        )
        return root.toString()
    }

    internal fun extractTextFromResponse(rawJson: String): String {
        val root = JSONObject(rawJson)
        val candidates = root.optJSONArray("candidates") ?: return ""
        if (candidates.length() == 0) return ""
        val content = candidates.getJSONObject(0).optJSONObject("content") ?: return ""
        val parts = content.optJSONArray("parts") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val t = parts.optJSONObject(i)?.optString("text").orEmpty()
            if (t.isNotEmpty()) sb.append(t)
        }
        return sb.toString()
    }

    internal fun parseModelList(rawJson: String): List<String> {
        val root = JSONObject(rawJson)
        val arr = root.optJSONArray("models") ?: return emptyList()
        val result = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            val name = m.optString("name").removePrefix("models/")
            val methods = m.optJSONArray("supportedGenerationMethods")
            var supportsGen = false
            if (methods != null) {
                for (j in 0 until methods.length()) {
                    if (methods.optString(j) == "generateContent") supportsGen = true
                }
            }
            if (supportsGen && (name.contains("flash", ignoreCase = true) || name.contains("gemma", ignoreCase = true))) {
                result.add(name)
            }
        }
        return result.sortedDescending()
    }

    internal fun parseJsonObjectFromText(text: String): JSONObject {
        val trimmed = text.trim()
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        val slice = if (start >= 0 && end > start) trimmed.substring(start, end + 1) else trimmed
        return JSONObject(slice)
    }

    // ==================== GEMINI HD NATURAL HUMAN TTS ====================

    /**
     * Synthesizes natural studio-quality human speech using Gemini Free Tier TTS models.
     * Note: Gemini TTS models forbid temperature/topP/maxOutputTokens in generationConfig,
     * so this sends only responseModalities=["AUDIO"] and speechConfig.
     */
    fun synthesizeSpeech(
        apiKey: String,
        preferredTtsModel: String,
        text: String,
        voiceName: String = "Kore",
        langMode: String = "AUTO"
    ): SpeechAudioResult {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            throw IllegalStateException("尚未設定 Gemini API Key")
        }
        val cleanText = text.trim()
        if (cleanText.isEmpty()) {
            throw IllegalArgumentException("朗讀文字為空")
        }

        val candidates = LinkedHashSet<String>()
        if (preferredTtsModel.isNotBlank()) candidates.add(preferredTtsModel.trim())
        candidates.addAll(FREE_TTS_MODELS)

        val prompt = buildTtsPrompt(cleanText, langMode)
        val payload = buildTtsRequestJson(prompt, voiceName.ifBlank { "Kore" })

        var lastError: Exception? = null
        for (model in candidates) {
            try {
                val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
                val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 12_000
                    readTimeout = 30_000
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    setRequestProperty("x-goog-api-key", cleanKey)
                }
                val rawJson = try {
                    OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload) }
                    val code = conn.responseCode
                    val body = readStream(if (code in 200..299) conn.inputStream else conn.errorStream)
                    if (code !in 200..299) {
                        throw HttpStatusException(code, parseApiErrorMessage(body, code))
                    }
                    body
                } finally {
                    conn.disconnect()
                }

                val (rawBytes, mimeType) = extractAudioFromResponse(rawJson)
                    ?: throw IllegalStateException("Gemini TTS 未回傳音訊資料")

                return if (com.gazelex.eink.tts.WavAudioHelper.isRawPcm(mimeType)) {
                    val sampleRate = com.gazelex.eink.tts.WavAudioHelper.parseSampleRate(mimeType, 24_000)
                    val wavBytes = com.gazelex.eink.tts.WavAudioHelper.pcmToWav(rawBytes, sampleRate = sampleRate)
                    SpeechAudioResult(wavBytes, "wav", model)
                } else if (mimeType.contains("mpeg", ignoreCase = true) || mimeType.contains("mp3", ignoreCase = true)) {
                    SpeechAudioResult(rawBytes, "mp3", model)
                } else {
                    SpeechAudioResult(rawBytes, "wav", model)
                }
            } catch (e: HttpStatusException) {
                lastError = e
                if (e.code == 401 || e.code == 403) throw e
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("無法連線至 Gemini 高音質語音服務")
    }

    internal fun buildTtsPrompt(text: String, langMode: String): String {
        val stylePrefix = when (langMode) {
            "EN_US" -> "Read aloud clearly and naturally in an American English accent: "
            "EN_GB" -> "Read aloud clearly and naturally in a British English accent: "
            "EN_AU" -> "Read aloud clearly and naturally in an Australian English accent: "
            "JA_JP" -> "Read aloud clearly and naturally in standard Japanese: "
            "ZH_TW" -> "Read aloud clearly and naturally in Taiwan Mandarin: "
            else -> "Read aloud clearly and naturally: "
        }
        return stylePrefix + text
    }

    internal fun buildTtsRequestJson(prompt: String, voiceName: String): String {
        val voiceObj = JSONObject().put(
            "prebuiltVoiceConfig",
            JSONObject().put("voiceName", voiceName)
        )
        val speechConfig = JSONObject().put("voiceConfig", voiceObj)
        val genConfig = JSONObject()
            .put("responseModalities", JSONArray().put("AUDIO"))
            .put("speechConfig", speechConfig)
        val contentObj = JSONObject()
            .put("role", "user")
            .put("parts", JSONArray().put(JSONObject().put("text", prompt)))
        return JSONObject()
            .put("contents", JSONArray().put(contentObj))
            .put("generationConfig", genConfig)
            .toString()
    }

    internal fun extractAudioFromResponse(rawJson: String): Pair<ByteArray, String>? {
        val root = JSONObject(rawJson)
        val candidates = root.optJSONArray("candidates") ?: return null
        if (candidates.length() == 0) return null
        val content = candidates.getJSONObject(0).optJSONObject("content") ?: return null
        val parts = content.optJSONArray("parts") ?: return null
        for (i in 0 until parts.length()) {
            val inlineData = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
            val b64 = inlineData.optString("data")
            if (b64.isNotEmpty()) {
                val mime = inlineData.optString("mimeType").ifBlank { "audio/L16;codec=pcm;rate=24000" }
                val bytes = java.util.Base64.getDecoder().decode(b64)
                return bytes to mime
            }
        }
        return null
    }

    private fun parseApiErrorMessage(body: String, code: Int): String {
        return runCatching {
            val msg = JSONObject(body).optJSONObject("error")?.optString("message").orEmpty()
            if (msg.isNotBlank()) "Gemini API 錯誤 ($code)：$msg" else "Gemini API 錯誤 (HTTP $code)"
        }.getOrDefault("Gemini API 錯誤 (HTTP $code)")
    }

    private fun readStream(stream: java.io.InputStream?): String {
        if (stream == null) return ""
        return BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
    }

    class HttpStatusException(val code: Int, message: String) : Exception(message)
}
