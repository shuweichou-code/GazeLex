package com.gazelex.eink.ui

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.gazelex.eink.GazeLexApp
import com.gazelex.eink.R
import com.gazelex.eink.ai.GeminiClient
import com.gazelex.eink.data.MistakeItem
import com.gazelex.eink.data.VocabCard
import com.gazelex.eink.databinding.ViewTabEpopBinding
import com.gazelex.eink.epop.GamificationEngine
import com.gazelex.eink.epop.GrammarBank
import com.gazelex.eink.epop.PlacementTestEngine
import com.gazelex.eink.epop.SentenceAssembler
import com.gazelex.eink.epop.SpeakingEvaluator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Controls all 6 Epop learning modules + Gamification header inside the Epop tab:
 * Home Dashboard, Vocab Cloze, Grammar Sentence Builder, Listening & Speaking Shadowing,
 * AI Roleplay Conversation, Mistake Notebook, and 20-Question Adaptive CEFR Placement Test.
 */
class EpopController(
    private val activity: MainActivity,
    private val app: GazeLexApp,
    private val b: ViewTabEpopBinding,
    private val scope: CoroutineScope,
    private val onOpenGeminiSetup: () -> Unit,
    private val onSwitchToFlashcards: () -> Unit,
    private val onSpeak: (String, Float?) -> Unit
) {

    enum class SubMode { HOME, CLOZE, GRAMMAR, SPEAKING, CHAT, MISTAKES, PLACEMENT }

    private var currentSubMode: SubMode = SubMode.HOME

    // Cloze state
    private var clozeCard: VocabCard? = null
    private var clozeAnswerWord: String = ""
    private var clozeFullSentence: String = ""
    private var clozeExplanation: String = ""
    private var clozeOptions: List<String> = emptyList()
    private var clozeAnswered: Boolean = false

    // Grammar Sentence Builder state
    private var grammarList: List<GrammarBank.GrammarItem> = emptyList()
    private var grammarIdx: Int = 0
    private var currentGrammar: GrammarBank.GrammarItem? = null
    private var grammarTiles: List<String> = emptyList()
    private var selectedTileIndices = mutableListOf<Int>()
    private var grammarAnswered: Boolean = false

    // Speaking / Shadowing state
    private var speakIdx: Int = 0
    private var speakHideText: Boolean = false
    private var lastSpokenTranscript: String = ""
    private var speechRecognizer: SpeechRecognizer? = null
    private var voiceTargetIsChat: Boolean = false

    // AI Roleplay Chat state
    private var currentScenario: GrammarBank.RoleplayScenario = GrammarBank.roleplayScenarios.first()
    private val chatHistory = mutableListOf<GeminiClient.ChatTurn>()
    private var showChatTranslation: Boolean = true
    private var chatBusy: Boolean = false

    // Placement Test state
    private var placementEngine: PlacementTestEngine? = null
    private val placementSeenWords = mutableSetOf<String>()
    private var placementCurrentCard: VocabCard? = null
    private var placementOptions: List<VocabCard> = emptyList()
    private var lastRecommendedDeckPrefix: String = ""

    fun init() {
        setupSubNavigation()
        setupHomePanel()
        setupClozePanel()
        setupGrammarPanel()
        setupSpeakingPanel()
        setupChatPanel()
        setupMistakesPanel()
        setupPlacementPanel()

        b.btnEpopGeminiConfig.setOnClickListener { onOpenGeminiSetup() }
        refreshHeader()
        switchSubMode(SubMode.HOME)
    }

    fun onTabShown() {
        refreshHeader()
        if (currentSubMode == SubMode.HOME) refreshHomeSummary()
        if (currentSubMode == SubMode.MISTAKES) refreshMistakeList()
    }

    fun handlePhysicalKey(isNext: Boolean): Boolean {
        return when (currentSubMode) {
            SubMode.CLOZE -> {
                if (isNext) {
                    loadOfflineCloze()
                    true
                } else false
            }
            SubMode.GRAMMAR -> {
                if (isNext && grammarAnswered) {
                    nextOfflineGrammar()
                    true
                } else false
            }
            SubMode.SPEAKING -> {
                moveSpeaking(if (isNext) 1 else -1)
                true
            }
            else -> false
        }
    }

    fun onDestroy() {
        runCatching { speechRecognizer?.destroy() }
        speechRecognizer = null
    }

    fun refreshHeader() {
        val st = GamificationEngine.getStatus(app.prefs)
        b.tvEpopHeaderStats.text = "CEFR ${st.cefr} ｜ ${st.leagueName} ｜ 連勝 ${st.streakDays} 天 ｜ ${st.xp} XP"
        b.tvEpopDailyGoal.text = "今日目標 ${st.dailyDone} / ${st.dailyGoal}"

        val ratio = (st.dailyDone.toFloat() / st.dailyGoal.coerceAtLeast(1)).coerceIn(0f, 1f)
        val parentBar = b.viewEpopGoalFill.parent as? View
        parentBar?.post {
            val lp = b.viewEpopGoalFill.layoutParams
            lp.width = (parentBar.width * ratio).toInt()
            b.viewEpopGoalFill.layoutParams = lp
        }

        val hasKey = app.prefs.hasGeminiKey()
        b.btnEpopGeminiConfig.text = if (hasKey) "Gemini: 已連線" else "設定 Gemini AI"
        b.btnEpopGeminiConfig.isSelected = hasKey

        val mCount = app.db.getMistakeCount()
        b.btnEpopSubMistakes.text = "錯題筆記($mCount)"
    }

    private fun setupSubNavigation() {
        b.btnEpopSubHome.setOnClickListener { switchSubMode(SubMode.HOME) }
        b.btnEpopSubCloze.setOnClickListener { switchSubMode(SubMode.CLOZE) }
        b.btnEpopSubGrammar.setOnClickListener { switchSubMode(SubMode.GRAMMAR) }
        b.btnEpopSubSpeaking.setOnClickListener { switchSubMode(SubMode.SPEAKING) }
        b.btnEpopSubChat.setOnClickListener { switchSubMode(SubMode.CHAT) }
        b.btnEpopSubMistakes.setOnClickListener { switchSubMode(SubMode.MISTAKES) }
        b.btnEpopSubPlacement.setOnClickListener { switchSubMode(SubMode.PLACEMENT) }
    }

    fun switchSubMode(mode: SubMode) {
        currentSubMode = mode
        b.panelEpopHome.visibility = if (mode == SubMode.HOME) View.VISIBLE else View.GONE
        b.panelEpopCloze.visibility = if (mode == SubMode.CLOZE) View.VISIBLE else View.GONE
        b.panelEpopGrammar.visibility = if (mode == SubMode.GRAMMAR) View.VISIBLE else View.GONE
        b.panelEpopSpeaking.visibility = if (mode == SubMode.SPEAKING) View.VISIBLE else View.GONE
        b.panelEpopChat.visibility = if (mode == SubMode.CHAT) View.VISIBLE else View.GONE
        b.panelEpopMistakes.visibility = if (mode == SubMode.MISTAKES) View.VISIBLE else View.GONE
        b.panelEpopPlacement.visibility = if (mode == SubMode.PLACEMENT) View.VISIBLE else View.GONE

        b.btnEpopSubHome.isSelected = (mode == SubMode.HOME)
        b.btnEpopSubCloze.isSelected = (mode == SubMode.CLOZE)
        b.btnEpopSubGrammar.isSelected = (mode == SubMode.GRAMMAR)
        b.btnEpopSubSpeaking.isSelected = (mode == SubMode.SPEAKING)
        b.btnEpopSubChat.isSelected = (mode == SubMode.CHAT)
        b.btnEpopSubMistakes.isSelected = (mode == SubMode.MISTAKES)
        b.btnEpopSubPlacement.isSelected = (mode == SubMode.PLACEMENT)

        refreshHeader()
        when (mode) {
            SubMode.HOME -> refreshHomeSummary()
            SubMode.CLOZE -> if (clozeAnswerWord.isEmpty()) loadOfflineCloze()
            SubMode.GRAMMAR -> if (currentGrammar == null) initGrammarQueue()
            SubMode.SPEAKING -> renderSpeakingCard()
            SubMode.CHAT -> if (chatHistory.isEmpty()) startScenario(currentScenario)
            SubMode.MISTAKES -> refreshMistakeList()
            SubMode.PLACEMENT -> Unit
        }
    }

    // ==================== 1. HOME DASHBOARD ====================

    private fun setupHomePanel() {
        b.btnHomeGoCloze.setOnClickListener { switchSubMode(SubMode.CLOZE) }
        b.btnHomeGoGrammar.setOnClickListener { switchSubMode(SubMode.GRAMMAR) }
        b.btnHomeGoSpeaking.setOnClickListener { switchSubMode(SubMode.SPEAKING) }
        b.btnHomeGoChat.setOnClickListener { switchSubMode(SubMode.CHAT) }
        b.btnHomeGoMistakes.setOnClickListener { switchSubMode(SubMode.MISTAKES) }
        b.btnHomeGoPlacement.setOnClickListener { switchSubMode(SubMode.PLACEMENT) }
    }

    private fun refreshHomeSummary() {
        val st = GamificationEngine.getStatus(app.prefs)
        val estText = if (app.prefs.estimatedVocabSize > 0) "（預估字彙量約 ${app.prefs.estimatedVocabSize} 字）" else "（建議先做 20 題定級測驗）"
        val aiLine = if (app.prefs.hasGeminiKey()) {
            "Gemini 免費 AI：已啟用（模型 ${app.prefs.geminiModel}），可無限生成新題、文法詳解、發音指導與實戰對話。"
        } else {
            "目前為純離線模式：內建 12 萬辭典、6 級字庫、30 組文法與 12 句跟讀皆可離線使用；點右上「設定 Gemini AI」填入 Google AI Studio 免費金鑰即可解鎖全部 AI 功能！"
        }
        b.tvEpopHomeSummary.text =
            "目前程度：CEFR ${st.cefr}$estText\n" +
            "段位進度：${st.leagueName}（累積 ${st.xp} XP，下一段位 ${st.nextLeagueXp} XP）\n" +
            aiLine
    }

    // ==================== 2. EPOP VOCAB CLOZE ====================

    private fun setupClozePanel() {
        val opts = listOf(b.btnClozeOpt0, b.btnClozeOpt1, b.btnClozeOpt2, b.btnClozeOpt3)
        opts.forEachIndexed { idx, btn ->
            btn.setOnClickListener { onClozeOptionClicked(idx) }
        }
        b.btnClozeSpeak.setOnClickListener {
            val textToSpeak = if (clozeAnswered) clozeFullSentence else clozeFullSentence.replace(clozeAnswerWord, "blank", ignoreCase = true)
            onSpeak(textToSpeak.ifBlank { clozeAnswerWord }, null)
        }
        b.btnClozeNext.setOnClickListener { loadOfflineCloze() }
        b.btnClozeAiNew.setOnClickListener { loadAiCloze() }
    }

    private fun loadOfflineCloze(forcedWord: String? = null) {
        val deckId = app.prefs.activeDeckId
        var pool = app.db.getRandomCardsForQuiz(deckId, limit = 30)
        if (pool.size < 4) {
            val fallback = app.db.listDecks().firstOrNull { it.cardCount >= 10 }
            if (fallback != null) pool = app.db.getRandomCardsForQuiz(fallback.id, limit = 30)
        }
        if (pool.isEmpty()) {
            b.tvClozeSentence.text = "尚未有單字可出題，請先切換分級單字本。"
            return
        }

        val target = if (forcedWord != null) {
            pool.firstOrNull { it.word.equals(forcedWord, ignoreCase = true) }
                ?: app.db.lookupBestMatch(forcedWord)?.let {
                    VocabCard(deckId = deckId, word = it.word, phonetic = it.phonetic, meaning = it.definition, example = it.example)
                }
                ?: pool.first()
        } else {
            // Prefer cards that have an English example sentence containing the word
            pool.firstOrNull { c ->
                val line = c.example.lines().firstOrNull().orEmpty()
                line.isNotBlank() && !line.startsWith("詞形：") && line.contains(c.word, ignoreCase = true)
            } ?: pool.first()
        }

        clozeCard = target
        clozeAnswerWord = target.word
        val firstEx = target.example.lines().firstOrNull()?.takeIf { it.isNotBlank() && !it.startsWith("詞形：") }
        val sentenceWithBlank: String
        if (firstEx != null && firstEx.contains(target.word, ignoreCase = true)) {
            clozeFullSentence = firstEx
            sentenceWithBlank = firstEx.replace(Regex(Regex.escape(target.word), RegexOption.IGNORE_CASE), "_____")
        } else {
            clozeFullSentence = "The word \"${target.word}\" means: ${target.meaning.lines().first()}."
            sentenceWithBlank = "請根據釋義選出正確單字：\n_____  (${target.phonetic})"
        }
        clozeExplanation = "${target.word} ${target.phonetic}\n${target.meaning}"

        val distractors = app.db.getRandomDistractors(target.word, count = 3).map { it.word }
        clozeOptions = (listOf(target.word) + distractors).distinct().shuffled()
        clozeAnswered = false

        b.tvClozeBadge.text = "詞彙例句填空（離線題庫 ・ ${app.prefs.cefrLevel}）"
        b.tvClozeSentence.text = sentenceWithBlank
        b.tvClozeHint.text = "提示釋義：${target.meaning.lines().first().take(90)}"
        b.tvClozeFeedback.visibility = View.GONE
        renderClozeButtons()
    }

    private fun loadAiCloze() {
        if (!ensureGeminiKeyOrPrompt()) return
        val deckId = app.prefs.activeDeckId
        val pool = app.db.getRandomCardsForQuiz(deckId, limit = 10)
        val target = pool.firstOrNull() ?: app.db.getPlacementCandidate(2, emptySet())
        if (target == null) {
            toast("找不到可用的單字")
            return
        }

        b.tvClozeBadge.text = "🤖 Gemini 正在為「${target.word}」生成真實語境例句…"
        b.btnClozeAiNew.isEnabled = false
        scope.launch {
            try {
                val (exercise, modelUsed) = withContext(Dispatchers.IO) {
                    GeminiClient.generateVocabCloze(
                        apiKey = app.prefs.geminiApiKey,
                        model = app.prefs.geminiModel,
                        word = target.word,
                        meaning = target.meaning.lines().first(),
                        cefr = app.prefs.cefrLevel
                    )
                }
                clozeCard = target
                clozeAnswerWord = exercise.answerWord
                clozeFullSentence = exercise.fullSentence
                clozeExplanation = "${exercise.fullSentence}\n${exercise.chineseHint}\n\n【用法解析】${exercise.explanation}"

                val distractors = app.db.getRandomDistractors(target.word, count = 3).map { it.word }
                clozeOptions = (listOf(exercise.answerWord) + distractors).distinct().shuffled()
                clozeAnswered = false

                b.tvClozeBadge.text = "🤖 Gemini AI 例句填空（$modelUsed ・ CEFR ${app.prefs.cefrLevel}）"
                b.tvClozeSentence.text = exercise.sentenceWithBlank
                b.tvClozeHint.text = "中譯提示：${exercise.chineseHint}"
                b.tvClozeFeedback.visibility = View.GONE
                renderClozeButtons()
            } catch (e: Exception) {
                b.tvClozeBadge.text = "詞彙例句填空"
                showAiError(e)
            } finally {
                b.btnClozeAiNew.isEnabled = true
            }
        }
    }

    private fun renderClozeButtons() {
        val btns = listOf(b.btnClozeOpt0, b.btnClozeOpt1, b.btnClozeOpt2, b.btnClozeOpt3)
        val labels = arrayOf("A. ", "B. ", "C. ", "D. ")
        btns.forEachIndexed { idx, btn ->
            val opt = clozeOptions.getOrNull(idx)
            if (opt == null) {
                btn.visibility = View.GONE
            } else {
                btn.visibility = View.VISIBLE
                btn.isEnabled = true
                btn.isSelected = false
                btn.text = labels[idx] + opt
            }
        }
    }

    private fun onClozeOptionClicked(idx: Int) {
        if (clozeAnswered) return
        val chosen = clozeOptions.getOrNull(idx) ?: return
        clozeAnswered = true

        val btns = listOf(b.btnClozeOpt0, b.btnClozeOpt1, b.btnClozeOpt2, b.btnClozeOpt3)
        btns.forEachIndexed { i, btn ->
            btn.isEnabled = false
            if (clozeOptions.getOrNull(i).equals(clozeAnswerWord, ignoreCase = true)) {
                btn.isSelected = true
            }
        }

        val correct = chosen.equals(clozeAnswerWord, ignoreCase = true)
        if (correct) {
            val xp = GamificationEngine.recordActivity(app.prefs, baseXp = 10)
            b.tvClozeFeedback.text = "✓ 答對了！（+$xp XP）\n$clozeExplanation"
        } else {
            app.db.recordMistake(
                kind = "VOCAB",
                itemKey = clozeAnswerWord,
                prompt = b.tvClozeSentence.text.toString(),
                answer = clozeAnswerWord,
                explanation = clozeExplanation
            )
            clozeCard?.let { if (it.id > 0) app.db.resetCardDueNow(it.id) }
            b.tvClozeFeedback.text = "✕ 答錯了，正解：$clozeAnswerWord（已收入錯題筆記並排入複習）\n$clozeExplanation"
        }
        b.tvClozeSentence.text = clozeFullSentence
        b.tvClozeFeedback.visibility = View.VISIBLE
        refreshHeader()
    }

    // ==================== 3. EPOP GRAMMAR SENTENCE BUILDER ====================

    private fun setupGrammarPanel() {
        b.btnGrammarUndo.setOnClickListener {
            if (selectedTileIndices.isNotEmpty() && !grammarAnswered) {
                selectedTileIndices.removeAt(selectedTileIndices.lastIndex)
                renderGrammarTiles()
            }
        }
        b.btnGrammarReset.setOnClickListener {
            if (!grammarAnswered) {
                selectedTileIndices.clear()
                renderGrammarTiles()
            }
        }
        b.btnGrammarCheck.setOnClickListener { checkGrammarAnswer() }
        b.btnGrammarSpeak.setOnClickListener { currentGrammar?.let { onSpeak(it.answerSentence, null) } }
        b.btnGrammarNext.setOnClickListener { nextOfflineGrammar() }
        b.btnGrammarAiNew.setOnClickListener { generateAiGrammarQuestion() }
        b.btnGrammarAiExplain.setOnClickListener { explainGrammarWithGemini() }
    }

    private fun initGrammarQueue() {
        grammarList = GrammarBank.grammarItemsForCefr(app.prefs.cefrLevel)
        grammarIdx = 0
        loadGrammarItem(grammarList.first())
    }

    private fun nextOfflineGrammar() {
        if (grammarList.isEmpty()) grammarList = GrammarBank.grammarItemsForCefr(app.prefs.cefrLevel)
        grammarIdx = (grammarIdx + 1) % grammarList.size
        loadGrammarItem(grammarList[grammarIdx])
    }

    private fun loadGrammarItem(item: GrammarBank.GrammarItem) {
        currentGrammar = item
        grammarTiles = SentenceAssembler.splitIntoTiles(item.answerSentence).shuffled()
        selectedTileIndices.clear()
        grammarAnswered = false

        b.tvGrammarTopic.text = "CEFR ${item.cefr} ｜ ${item.topic}"
        b.tvGrammarPrompt.text = item.chinesePrompt
        b.tvGrammarFeedback.visibility = View.GONE
        b.btnGrammarCheck.isEnabled = true
        renderGrammarTiles()
    }

    private fun renderGrammarTiles() {
        val assembled = selectedTileIndices.map { grammarTiles[it] }
        b.tvGrammarAssembled.text = if (assembled.isEmpty()) {
            "請點選下方單字卡依序組句…"
        } else {
            assembled.joinToString(" ")
        }

        b.containerGrammarTiles.removeAllViews()
        var currentRow: LinearLayout? = null
        var rowCharCount = 0

        grammarTiles.forEachIndexed { idx, word ->
            val used = idx in selectedTileIndices
            if (currentRow == null || rowCharCount + word.length > 26) {
                currentRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = 6 }
                }
                b.containerGrammarTiles.addView(currentRow)
                rowCharCount = 0
            }

            val btn = Button(activity, null, 0, R.style.EinkButton).apply {
                text = if (used) "···" else word
                isEnabled = !used && !grammarAnswered
                textSize = 14f
                minHeight = 42
                setPadding(18, 6, 18, 6)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = 6 }
                setOnClickListener {
                    selectedTileIndices.add(idx)
                    renderGrammarTiles()
                }
            }
            currentRow?.addView(btn)
            rowCharCount += word.length + 3
        }
    }

    private fun checkGrammarAnswer() {
        val item = currentGrammar ?: return
        if (selectedTileIndices.isEmpty()) {
            toast("請先點選單字卡組成句子")
            return
        }
        grammarAnswered = true
        b.btnGrammarCheck.isEnabled = false
        val assembled = selectedTileIndices.map { grammarTiles[it] }
        val isCorrect = SentenceAssembler.isMatch(item.answerSentence, assembled)

        if (isCorrect) {
            val xp = GamificationEngine.recordActivity(app.prefs, baseXp = 15)
            b.tvGrammarFeedback.text = "✓ 完全正確！（+$xp XP）\n正解：${item.answerSentence}\n\n【文法重點】${item.explanation}"
        } else {
            app.db.recordMistake(
                kind = "GRAMMAR",
                itemKey = item.id,
                prompt = "${item.topic}：${item.chinesePrompt}",
                answer = item.answerSentence,
                explanation = item.explanation
            )
            b.tvGrammarFeedback.text =
                "✕ 語序有誤（已加入錯題筆記）\n" +
                "你的答案：${assembled.joinToString(" ")}\n" +
                "正確句子：${item.answerSentence}\n\n" +
                "【文法解析】${item.explanation}"
        }
        b.tvGrammarFeedback.visibility = View.VISIBLE
        renderGrammarTiles()
        refreshHeader()
    }

    private fun generateAiGrammarQuestion() {
        if (!ensureGeminiKeyOrPrompt()) return
        b.tvGrammarTopic.text = "🤖 Gemini 正在出題（CEFR ${app.prefs.cefrLevel}）…"
        b.btnGrammarAiNew.isEnabled = false
        scope.launch {
            try {
                val (ex, modelUsed) = withContext(Dispatchers.IO) {
                    GeminiClient.generateGrammarQuestion(
                        apiKey = app.prefs.geminiApiKey,
                        model = app.prefs.geminiModel,
                        cefr = app.prefs.cefrLevel
                    )
                }
                val item = GrammarBank.GrammarItem(
                    id = "ai_${System.currentTimeMillis()}",
                    cefr = app.prefs.cefrLevel,
                    topic = "🤖 ${ex.topic} ($modelUsed)",
                    chinesePrompt = ex.chinesePrompt,
                    answerSentence = ex.answerSentence,
                    explanation = ex.explanation
                )
                loadGrammarItem(item)
            } catch (e: Exception) {
                showAiError(e)
            } finally {
                b.btnGrammarAiNew.isEnabled = true
            }
        }
    }

    private fun explainGrammarWithGemini() {
        if (!ensureGeminiKeyOrPrompt()) return
        val item = currentGrammar ?: return
        val userSentence = selectedTileIndices.map { grammarTiles[it] }.joinToString(" ").ifBlank { "(尚未作答)" }
        b.btnGrammarAiExplain.isEnabled = false
        b.tvGrammarFeedback.visibility = View.VISIBLE
        b.tvGrammarFeedback.text = "🤖 Gemini 正在分析文法結構…"
        scope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    GeminiClient.explainGrammarMistake(
                        apiKey = app.prefs.geminiApiKey,
                        model = app.prefs.geminiModel,
                        topic = item.topic,
                        chinesePrompt = item.chinesePrompt,
                        correctSentence = item.answerSentence,
                        userSentence = userSentence
                    )
                }
                b.tvGrammarFeedback.text = "🤖 Gemini 文法解析（${res.modelUsed}）：\n\n${res.text}"
            } catch (e: Exception) {
                showAiError(e)
            } finally {
                b.btnGrammarAiExplain.isEnabled = true
            }
        }
    }

    // ==================== 4. EPOP LISTENING & SPEAKING ====================

    private fun setupSpeakingPanel() {
        b.btnSpeakPlayNormal.setOnClickListener {
            GrammarBank.shadowingItems.getOrNull(speakIdx)?.let { onSpeak(it.english, 0.95f) }
        }
        b.btnSpeakPlaySlow.setOnClickListener {
            GrammarBank.shadowingItems.getOrNull(speakIdx)?.let { onSpeak(it.english, 0.70f) }
        }
        b.btnSpeakHideToggle.setOnClickListener {
            speakHideText = !speakHideText
            b.btnSpeakHideToggle.isSelected = speakHideText
            b.btnSpeakHideToggle.text = if (speakHideText) "顯示原文" else "盲聽模式"
            renderSpeakingCard()
        }
        b.btnSpeakRecord.setOnClickListener {
            voiceTargetIsChat = false
            startSpeechRecognition()
        }
        b.btnSpeakCheckText.setOnClickListener {
            val typed = b.etSpeakDictation.text.toString().trim()
            if (typed.isEmpty()) {
                toast("請先輸入您聽到的英文")
                return@setOnClickListener
            }
            evaluateSpeakingInput(typed)
        }
        b.btnSpeakAiCoach.setOnClickListener { askGeminiSpeakingCoach() }
        b.btnSpeakPrev.setOnClickListener { moveSpeaking(-1) }
        b.btnSpeakNext.setOnClickListener { moveSpeaking(1) }
    }

    private fun renderSpeakingCard() {
        val list = GrammarBank.shadowingItems
        speakIdx = speakIdx.coerceIn(0, list.lastIndex)
        val item = list[speakIdx]
        lastSpokenTranscript = ""

        b.tvSpeakMeta.text = "聽力與口說跟讀 ${speakIdx + 1} / ${list.size} ｜ CEFR ${item.cefr} ｜ ${item.category}"
        b.tvSpeakEnglish.text = if (speakHideText) "（盲聽模式：請點擊「正常語速」或「慢速」聆聽後跟讀或聽寫）" else item.english
        b.tvSpeakChinese.text = item.chinese
        b.etSpeakDictation.setText("")
        b.tvSpeakResult.visibility = View.GONE
        b.btnSpeakAiCoach.visibility = View.GONE
    }

    private fun moveSpeaking(delta: Int) {
        val size = GrammarBank.shadowingItems.size
        speakIdx = (speakIdx + delta + size) % size
        renderSpeakingCard()
    }

    private fun evaluateSpeakingInput(transcript: String) {
        val item = GrammarBank.shadowingItems.getOrNull(speakIdx) ?: return
        lastSpokenTranscript = transcript
        val eval = SpeakingEvaluator.evaluate(item.english, transcript)

        // Reveal original sentence for comparison
        b.tvSpeakEnglish.text = item.english
        val passed = eval.accuracyPercent >= 75
        val statusLine = if (passed) {
            val xp = GamificationEngine.recordActivity(app.prefs, baseXp = 15)
            "✓ 跟讀達標！準確度 ${eval.accuracyPercent}%（${eval.matchedCount}/${eval.totalWords} 字，+$xp XP）"
        } else {
            app.db.recordMistake(
                kind = "LISTENING",
                itemKey = item.id,
                prompt = item.chinese,
                answer = item.english,
                explanation = "上次辨識：$transcript（準確度 ${eval.accuracyPercent}%）"
            )
            "加油！準確度 ${eval.accuracyPercent}%（${eval.matchedCount}/${eval.totalWords} 字，已收入錯題筆記）"
        }
        b.tvSpeakResult.text = "$statusLine\n\n辨識內容：$transcript\n逐字比對：${eval.annotatedDiff}"
        b.tvSpeakResult.visibility = View.VISIBLE
        b.btnSpeakAiCoach.visibility = View.VISIBLE
        refreshHeader()
    }

    private fun askGeminiSpeakingCoach() {
        if (!ensureGeminiKeyOrPrompt()) return
        val item = GrammarBank.shadowingItems.getOrNull(speakIdx) ?: return
        b.btnSpeakAiCoach.isEnabled = false
        b.tvSpeakResult.append("\n\n🤖 Gemini 正在分析發音與連音技巧…")
        scope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    GeminiClient.evaluateSpeaking(
                        apiKey = app.prefs.geminiApiKey,
                        model = app.prefs.geminiModel,
                        targetSentence = item.english,
                        spokenTranscript = lastSpokenTranscript
                    )
                }
                b.tvSpeakResult.text = "🤖 Gemini 發音指導（${res.modelUsed}）：\n\n${res.text}"
            } catch (e: Exception) {
                showAiError(e)
            } finally {
                b.btnSpeakAiCoach.isEnabled = true
            }
        }
    }

    private fun startSpeechRecognition() {
        if (ContextCompat.checkSelfPermission(activity, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(activity, arrayOf(Manifest.permission.RECORD_AUDIO), 1001)
            toast("請允許麥克風權限後，再按一次錄音按鈕")
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(activity)) {
            AlertDialog.Builder(activity)
                .setTitle("閱讀器未內建系統語音辨識引擎")
                .setMessage("此電子閱讀器目前沒有安裝 Google 語音辨識服務，無法使用麥克風即時轉文字。\n\n您可以直接使用下方的「輸入聽寫核對」或鍵盤輸入練習，發音播放與 Gemini AI 建議仍完全可用！")
                .setPositiveButton("了解", null)
                .show()
            return
        }

        runCatching { speechRecognizer?.destroy() }
        val sr = SpeechRecognizer.createSpeechRecognizer(activity)
        speechRecognizer = sr
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (!voiceTargetIsChat) b.btnSpeakRecord.text = "🔴 聆聽中…請開口朗讀英文"
                else toast("🎤 聆聽中…請說出英文回覆")
            }
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() {
                if (!voiceTargetIsChat) b.btnSpeakRecord.text = "辨識處理中…"
            }
            override fun onError(error: Int) {
                b.btnSpeakRecord.text = "🎤 按下開始跟讀口說評分"
                toast("語音辨識未取得結果（代碼 $error），請再試一次或改用文字輸入")
            }
            override fun onResults(results: Bundle?) {
                b.btnSpeakRecord.text = "🎤 按下開始跟讀口說評分"
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val spoken = matches?.firstOrNull()?.trim().orEmpty()
                if (spoken.isEmpty()) {
                    toast("未偵測到語音內容，請再試一次")
                    return
                }
                if (voiceTargetIsChat) {
                    b.etChatInput.setText(spoken)
                    sendChatMessage(spoken)
                } else {
                    b.etSpeakDictation.setText(spoken)
                    evaluateSpeakingInput(spoken)
                }
            }
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        sr.startListening(intent)
    }

    // ==================== 5. EPOP AI ROLEPLAY CHAT ====================

    private fun setupChatPanel() {
        b.btnChatScenario.setOnClickListener { showScenarioPicker() }
        b.btnChatToggleTrans.setOnClickListener {
            showChatTranslation = !showChatTranslation
            b.btnChatToggleTrans.text = if (showChatTranslation) "中譯:開" else "中譯:關"
            toast("將於後續 AI 回覆套用中譯設定")
        }
        b.btnChatReset.setOnClickListener { startScenario(currentScenario) }
        b.btnChatVoice.setOnClickListener {
            voiceTargetIsChat = true
            startSpeechRecognition()
        }
        b.btnChatSend.setOnClickListener {
            val msg = b.etChatInput.text.toString().trim()
            if (msg.isNotEmpty()) sendChatMessage(msg)
        }
        b.etChatInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                val msg = b.etChatInput.text.toString().trim()
                if (msg.isNotEmpty()) sendChatMessage(msg)
                true
            } else false
        }
    }

    private fun showScenarioPicker() {
        val scenarios = GrammarBank.roleplayScenarios
        val labels = scenarios.map { "${it.title}\n${it.desc}" }.toTypedArray()
        AlertDialog.Builder(activity)
            .setTitle("選擇 AI 實戰會話情境")
            .setItems(labels) { _, which ->
                startScenario(scenarios[which])
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun startScenario(scenario: GrammarBank.RoleplayScenario) {
        currentScenario = scenario
        chatHistory.clear()
        b.btnChatScenario.text = "${scenario.title} ▾"
        b.containerChatMessages.removeAllViews()
        b.etChatInput.setText("")

        chatHistory.add(GeminiClient.ChatTurn("model", scenario.openingEnglish))
        appendChatBubble(
            isUser = false,
            english = scenario.openingEnglish,
            chinese = if (showChatTranslation) scenario.openingChinese else "",
            feedback = ""
        )
        renderChatSuggestions(scenario.starterHints)
    }

    private fun sendChatMessage(userText: String) {
        if (chatBusy) return
        if (!ensureGeminiKeyOrPrompt()) return

        b.etChatInput.setText("")
        appendChatBubble(isUser = true, english = userText, chinese = "", feedback = "")
        chatHistory.add(GeminiClient.ChatTurn("user", userText))

        chatBusy = true
        b.btnChatSend.isEnabled = false
        b.btnChatSend.text = "思考中…"

        scope.launch {
            try {
                val (reply, _) = withContext(Dispatchers.IO) {
                    GeminiClient.chatRoleplay(
                        apiKey = app.prefs.geminiApiKey,
                        model = app.prefs.geminiModel,
                        scenarioTitle = currentScenario.title,
                        scenarioDesc = currentScenario.desc,
                        cefr = app.prefs.cefrLevel,
                        history = chatHistory.dropLast(1),
                        userMessage = userText
                    )
                }
                chatHistory.add(GeminiClient.ChatTurn("model", reply.aiEnglish))
                val xp = GamificationEngine.recordActivity(app.prefs, baseXp = 15)
                val fbWithXp = if (reply.feedback.isNotBlank()) "${reply.feedback}（+$xp XP）" else "很棒的對話！（+$xp XP）"
                appendChatBubble(
                    isUser = false,
                    english = reply.aiEnglish,
                    chinese = if (showChatTranslation) reply.aiChinese else "",
                    feedback = fbWithXp
                )
                renderChatSuggestions(reply.suggestedReplies)
                refreshHeader()
                if (app.prefs.autoSpeakOnCard) onSpeak(reply.aiEnglish, null)
            } catch (e: Exception) {
                showAiError(e)
            } finally {
                chatBusy = false
                b.btnChatSend.isEnabled = true
                b.btnChatSend.text = "送出"
            }
        }
    }

    private fun appendChatBubble(isUser: Boolean, english: String, chinese: String, feedback: String) {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(if (isUser) R.drawable.bg_eink_button_primary else R.drawable.bg_eink_box)
            setPadding(16, 12, 16, 12)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 8
                if (isUser) marginStart = 40 else marginEnd = 24
            }
        }

        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tvTitle = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            text = if (isUser) "你：" else "AI 夥伴："
            setTextColor(activity.getColor(if (isUser) R.color.eink_white else R.color.eink_ink_secondary))
            textSize = 12f
        }
        headerRow.addView(tvTitle)

        if (!isUser) {
            val btnPlay = Button(activity, null, 0, R.style.EinkButton).apply {
                text = "🔊"
                minHeight = 32
                setPadding(12, 2, 12, 2)
                setOnClickListener { onSpeak(english, null) }
            }
            headerRow.addView(btnPlay)
        }
        card.addView(headerRow)

        val tvEn = TextView(activity).apply {
            text = english
            setTextColor(activity.getColor(if (isUser) R.color.eink_white else R.color.eink_black))
            textSize = 16f
            setPadding(0, 4, 0, 0)
        }
        card.addView(tvEn)

        if (chinese.isNotBlank()) {
            val tvZh = TextView(activity).apply {
                text = chinese
                setTextColor(activity.getColor(R.color.eink_ink_secondary))
                textSize = 14f
                setPadding(0, 4, 0, 0)
            }
            card.addView(tvZh)
        }

        if (feedback.isNotBlank()) {
            val tvFb = TextView(activity).apply {
                text = "💡 教練建議：$feedback"
                setBackgroundColor(activity.getColor(R.color.eink_subtle_bg))
                setTextColor(activity.getColor(R.color.eink_black))
                textSize = 13f
                setPadding(10, 6, 10, 6)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = 8 }
            }
            card.addView(tvFb)
        }

        b.containerChatMessages.addView(card)
        b.scrollChatMessages.post { b.scrollChatMessages.fullScroll(View.FOCUS_DOWN) }
    }

    private fun renderChatSuggestions(suggestions: List<String>) {
        b.containerChatSuggestions.removeAllViews()
        for (s in suggestions.take(2)) {
            val btn = Button(activity, null, 0, R.style.EinkButton).apply {
                text = "💡 $s"
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                textSize = 13f
                minHeight = 38
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = 4 }
                setOnClickListener { sendChatMessage(s) }
            }
            b.containerChatSuggestions.addView(btn)
        }
    }

    // ==================== 6. EPOP MISTAKE NOTEBOOK ====================

    private fun setupMistakesPanel() {
        b.btnMistakeDrill.setOnClickListener {
            val mistakes = app.db.listMistakes(20)
            val first = mistakes.firstOrNull()
            if (first == null) {
                toast("目前沒有錯題！太棒了！")
                return@setOnClickListener
            }
            when (first.kind) {
                "GRAMMAR" -> {
                    val found = GrammarBank.grammarItems.firstOrNull { it.id == first.itemKey }
                        ?: GrammarBank.GrammarItem(
                            id = first.itemKey,
                            cefr = app.prefs.cefrLevel,
                            topic = "錯題特訓",
                            chinesePrompt = first.prompt,
                            answerSentence = first.answer,
                            explanation = first.explanation
                        )
                    switchSubMode(SubMode.GRAMMAR)
                    loadGrammarItem(found)
                }
                "LISTENING" -> {
                    val idx = GrammarBank.shadowingItems.indexOfFirst { it.id == first.itemKey }
                    if (idx >= 0) speakIdx = idx
                    switchSubMode(SubMode.SPEAKING)
                }
                else -> {
                    switchSubMode(SubMode.CLOZE)
                    loadOfflineCloze(forcedWord = first.answer)
                }
            }
        }

        b.btnMistakeClear.setOnClickListener {
            AlertDialog.Builder(activity)
                .setTitle("清空錯題筆記")
                .setMessage("確定要清空所有錯題紀錄嗎？")
                .setPositiveButton("確定") { _, _ ->
                    app.db.clearAllMistakes()
                    refreshMistakeList()
                    refreshHeader()
                }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    private fun refreshMistakeList() {
        b.containerMistakeList.removeAllViews()
        val list = app.db.listMistakes(80)
        if (list.isEmpty()) {
            val tv = TextView(activity).apply {
                text = "目前沒有錯題紀錄！\n\n在「例句填空」、「文法重組」、「聽力口說」或「測驗」答錯的題目都會自動收錄於此，方便集中特訓。"
                setTextColor(activity.getColor(R.color.eink_ink_secondary))
                textSize = 15f
                setPadding(16, 24, 16, 24)
            }
            b.containerMistakeList.addView(tv)
            return
        }

        for (m in list) {
            val card = buildMistakeCard(m)
            b.containerMistakeList.addView(card)
        }
    }

    private fun buildMistakeCard(m: MistakeItem): View {
        val kindLabel = when (m.kind) {
            "GRAMMAR" -> "文法"
            "LISTENING" -> "聽說"
            else -> "單字"
        }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_eink_box)
            setPadding(14, 12, 14, 12)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 8 }
        }

        val tvHead = TextView(activity).apply {
            text = "[$kindLabel ・ 錯 ${m.missCount} 次]  ${m.answer}"
            setTextColor(activity.getColor(R.color.eink_black))
            textSize = 17f
            setTypeface(null, android.graphics.Typeface.BOLD)
        }
        val tvBody = TextView(activity).apply {
            text = "${m.prompt}\n${m.explanation.take(140)}"
            setTextColor(activity.getColor(R.color.eink_ink_secondary))
            textSize = 14f
            setPadding(0, 6, 0, 0)
        }
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 8 }
        }
        val btnPlay = Button(activity, null, 0, R.style.EinkButton).apply {
            text = "🔊 發音"
            minHeight = 36
            setOnClickListener { onSpeak(m.answer, null) }
        }
        val btnResolve = Button(activity, null, 0, R.style.EinkButtonPrimary).apply {
            text = "✓ 已學會"
            minHeight = 36
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = 8 }
            setOnClickListener {
                app.db.resolveMistake(m.id)
                GamificationEngine.recordActivity(app.prefs, baseXp = 5, countTowardsGoal = 0)
                refreshMistakeList()
                refreshHeader()
            }
        }
        row.addView(btnPlay)
        row.addView(btnResolve)

        box.addView(tvHead)
        box.addView(tvBody)
        box.addView(row)
        return box
    }

    // ==================== 7. 20-QUESTION ADAPTIVE CEFR PLACEMENT TEST ====================

    private fun setupPlacementPanel() {
        b.btnPlacementStart.setOnClickListener { startPlacementTest() }
        b.btnPlacementApplyDeck.setOnClickListener {
            val targetDeck = app.db.listDecks().firstOrNull { it.name.startsWith(lastRecommendedDeckPrefix) }
            if (targetDeck != null) {
                app.prefs.activeDeckId = targetDeck.id
                toast("已切換單字機至「${targetDeck.name}」")
                onSwitchToFlashcards()
            }
        }

        val btns = listOf(b.btnPlaceOpt0, b.btnPlaceOpt1, b.btnPlaceOpt2, b.btnPlaceOpt3)
        btns.forEachIndexed { idx, btn ->
            btn.setOnClickListener { submitPlacementAnswer(idx) }
        }
        b.btnPlaceDontKnow.setOnClickListener { submitPlacementAnswer(-1) }
    }

    private fun startPlacementTest() {
        placementEngine = PlacementTestEngine(20)
        placementSeenWords.clear()
        b.layoutPlacementIntro.visibility = View.GONE
        b.layoutPlacementActive.visibility = View.VISIBLE
        loadNextPlacementQuestion()
    }

    private fun loadNextPlacementQuestion() {
        val engine = placementEngine ?: return
        if (engine.isFinished) {
            finishPlacementTest(engine)
            return
        }

        val levelIdx = engine.nextLevelIndex()
        val card = app.db.getPlacementCandidate(levelIdx, placementSeenWords)
        if (card == null) {
            finishPlacementTest(engine)
            return
        }
        placementSeenWords.add(card.word.lowercase())
        placementCurrentCard = card
        val distractors = app.db.getRandomDistractors(card.word, count = 3)
        placementOptions = (listOf(card) + distractors).shuffled()

        val cefrProbe = PlacementTestEngine.CEFR_LABELS[levelIdx]
        b.tvPlacementProgress.text = "第 ${engine.answeredCount + 1} / ${engine.totalQuestions} 題 ・ 探測難度：CEFR $cefrProbe"
        b.tvPlacementWord.text = card.word
        b.tvPlacementPhonetic.text = card.phonetic
        b.tvPlacementPhonetic.visibility = if (card.phonetic.isNotBlank()) View.VISIBLE else View.GONE

        val btns = listOf(b.btnPlaceOpt0, b.btnPlaceOpt1, b.btnPlaceOpt2, b.btnPlaceOpt3)
        val prefixes = arrayOf("A. ", "B. ", "C. ", "D. ")
        btns.forEachIndexed { idx, btn ->
            val opt = placementOptions.getOrNull(idx)
            if (opt == null) {
                btn.visibility = View.GONE
            } else {
                btn.visibility = View.VISIBLE
                btn.text = prefixes[idx] + opt.meaning.lines().first().take(65)
            }
        }
    }

    private fun submitPlacementAnswer(chosenIdx: Int) {
        val engine = placementEngine ?: return
        val current = placementCurrentCard ?: return
        val chosen = if (chosenIdx >= 0) placementOptions.getOrNull(chosenIdx) else null
        val isCorrect = chosen != null && chosen.word.equals(current.word, ignoreCase = true)
        engine.recordAnswer(isCorrect)
        loadNextPlacementQuestion()
    }

    private fun finishPlacementTest(engine: PlacementTestEngine) {
        val result = engine.computeResult()
        app.prefs.cefrLevel = result.cefr
        app.prefs.estimatedVocabSize = result.estimatedVocab
        lastRecommendedDeckPrefix = result.recommendedDeckPrefix
        val xp = GamificationEngine.recordActivity(app.prefs, baseXp = 30, countTowardsGoal = 5)

        b.layoutPlacementActive.visibility = View.GONE
        b.layoutPlacementIntro.visibility = View.VISIBLE
        b.tvPlacementTitle.text = "定級完成：CEFR ${result.cefr}（+$xp XP）"
        b.tvPlacementDesc.text = result.summary
        b.btnPlacementStart.text = "重新進行 20 題程度測驗"
        b.btnPlacementApplyDeck.visibility = View.VISIBLE
        b.btnPlacementApplyDeck.text = "切換單字機至推薦單字本（${result.recommendedDeckPrefix}）"
        refreshHeader()
    }

    // ==================== HELPERS ====================

    private fun ensureGeminiKeyOrPrompt(): Boolean {
        if (app.prefs.hasGeminiKey()) return true
        AlertDialog.Builder(activity)
            .setTitle("需要設定 Gemini 免費 API Key")
            .setMessage("此 AI 功能使用 Google AI Studio 免費 Gemini API（無需綁卡）。\n\n是否現在開啟 Gemini 設定畫面輸入金鑰？")
            .setPositiveButton("前往設定") { _, _ -> onOpenGeminiSetup() }
            .setNegativeButton("稍後", null)
            .show()
        return false
    }

    private fun showAiError(e: Exception) {
        AlertDialog.Builder(activity)
            .setTitle("Gemini AI 連線提示")
            .setMessage(
                (e.message ?: "無法連線至 Gemini API") +
                    "\n\n請確認：\n1. HyRead Gaze 已連上 Wi-Fi\n2. API Key 正確（可至「設定 → Gemini 免費 API 設定」點擊測試連線或切換模型）"
            )
            .setPositiveButton("確定", null)
            .show()
    }

    private fun toast(msg: String) {
        Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
    }
}
