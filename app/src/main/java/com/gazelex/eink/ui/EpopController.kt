package com.gazelex.eink.ui

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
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
import com.gazelex.eink.epop.PlanASessionEngine
import com.gazelex.eink.epop.SentenceAssembler
import com.gazelex.eink.epop.SpeakingEvaluator
import com.gazelex.eink.tts.PcmAudioRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Controls the integrated Epop + Toko "方案 A：每日 20 分鐘實戰訓練營" tab:
 * - Plan A Dashboard & 20-minute 3-phase orchestrator (8 min Epop -> 10 min Toko -> 2 min Correction Replay)
 * - Phase 1 (Epop Input): Vocab Cloze, Grammar Sentence Builder, Listening & Speaking Shadowing
 *   with one-tap "🎯 設為今日目標字" and read-aloud voice practice.
 * - Phase 2 (Toko Output): Multi-turn voice/text roleplay with native WAV -> Gemini multimodal audio,
 *   daily target-word auto-detection, instant grammar correction + native upgrade, Chinese stuck-word helper,
 *   and tap-word-to-lookup.
 * - Phase 3 (2-Min Muscle-Memory Review): Fast replay & read-aloud drill of 2–3 Toko AI-corrected sentences.
 * - Mistake Notebook & 20-Question Adaptive CEFR Placement Test.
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

    enum class SubMode { HOME, CLOZE, GRAMMAR, SPEAKING, CHAT, TOKO_REVIEW, MISTAKES, PLACEMENT }

    private enum class VoiceTarget {
        CLOZE_SHADOW,
        GRAMMAR_SHADOW,
        SPEAKING_SHADOW,
        TOKO_CHAT,
        TOKO_REVIEW_SHADOW
    }

    private var currentSubMode: SubMode = SubMode.HOME
    private var tabVisible: Boolean = false

    // Plan A E-Ink-friendly timer (flushes on switches and every 20s to avoid 1-second E-Ink ghosting)
    private val uiHandler = Handler(Looper.getMainLooper())
    private var activePhaseStartedAtMs: Long = 0L
    private val periodicTimerFlush = object : Runnable {
        override fun run() {
            if (tabVisible) {
                flushActivePhaseElapsed()
                refreshPlanAStrip()
                uiHandler.postDelayed(this, 20_000L)
            }
        }
    }

    // Native WAV PCM Recorder (works on HyRead Gaze even without Google Speech Services)
    private val pcmRecorder = PcmAudioRecorder(sampleRate = 16_000, maxDurationSeconds = 25)
    private var activeVoiceTarget: VoiceTarget? = null
    private var speechRecognizer: SpeechRecognizer? = null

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

    // Toko Roleplay Chat state
    private var currentScenario: GrammarBank.RoleplayScenario = GrammarBank.roleplayScenarios.first()
    private val chatHistory = mutableListOf<GeminiClient.ChatTurn>()
    private var showChatTranslation: Boolean = true
    private var chatBusy: Boolean = false

    // Phase 3: Toko 2-Minute Corrected-Sentence Replay state
    private var tokoReviewItems: List<PlanASessionEngine.TokoCorrectionItem> = emptyList()
    private var tokoReviewIdx: Int = 0
    private var tokoReviewSessionDoneIds = mutableSetOf<String>()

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
        setupTokoReviewPanel()
        setupMistakesPanel()
        setupPlacementPanel()

        b.btnEpopGeminiConfig.setOnClickListener { onOpenGeminiSetup() }
        b.btnPlanANextPhase.setOnClickListener { jumpToRecommendedNextPhase() }
        refreshHeader()
        switchSubMode(SubMode.HOME)
    }

    fun onTabShown() {
        tabVisible = true
        activePhaseStartedAtMs = System.currentTimeMillis()
        uiHandler.removeCallbacks(periodicTimerFlush)
        uiHandler.postDelayed(periodicTimerFlush, 20_000L)
        refreshHeader()
        if (currentSubMode == SubMode.HOME) refreshHomeSummary()
        if (currentSubMode == SubMode.CHAT) refreshChatTargetsBar()
        if (currentSubMode == SubMode.TOKO_REVIEW) loadTokoReviewPanel()
        if (currentSubMode == SubMode.MISTAKES) refreshMistakeList()
    }

    fun onTabHidden() {
        flushActivePhaseElapsed()
        tabVisible = false
        uiHandler.removeCallbacks(periodicTimerFlush)
        cancelActiveRecording()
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
            SubMode.TOKO_REVIEW -> {
                if (tokoReviewItems.isNotEmpty()) {
                    moveTokoReview(if (isNext) 1 else -1)
                    true
                } else false
            }
            else -> false
        }
    }

    fun onDestroy() {
        flushActivePhaseElapsed()
        uiHandler.removeCallbacks(periodicTimerFlush)
        cancelActiveRecording()
        runCatching { speechRecognizer?.destroy() }
        speechRecognizer = null
    }

    private fun phaseForSubMode(mode: SubMode): PlanASessionEngine.Phase? = when (mode) {
        SubMode.CLOZE, SubMode.GRAMMAR, SubMode.SPEAKING -> PlanASessionEngine.Phase.INPUT
        SubMode.CHAT -> PlanASessionEngine.Phase.TOKO
        SubMode.TOKO_REVIEW -> PlanASessionEngine.Phase.REVIEW
        else -> null
    }

    private fun flushActivePhaseElapsed() {
        val phase = phaseForSubMode(currentSubMode) ?: return
        if (activePhaseStartedAtMs <= 0L) return
        val now = System.currentTimeMillis()
        val deltaSec = ((now - activePhaseStartedAtMs) / 1000L).toInt()
        activePhaseStartedAtMs = now
        if (deltaSec > 0) {
            PlanASessionEngine.addElapsedSeconds(app.prefs, phase, deltaSec)
        }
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
        b.btnEpopSubMistakes.text = "錯題($mCount)"

        refreshPlanAStrip()
    }

    private fun refreshPlanAStrip() {
        val p = PlanASessionEngine.getProgress(app.prefs)
        val p1 = PlanASessionEngine.formatCompactMin(p.phase1Sec, PlanASessionEngine.PHASE1_TARGET_SEC)
        val p2 = PlanASessionEngine.formatCompactMin(p.phase2Sec, PlanASessionEngine.PHASE2_TARGET_SEC)
        val p3 = PlanASessionEngine.formatCompactMin(p.phase3Sec, PlanASessionEngine.PHASE3_TARGET_SEC)
        val doneTag = if (p.completedToday) "✓ " else ""
        b.tvPlanAStrip.text = "${doneTag}方案A｜①打底 $p1 → ②Toko $p2 → ③複習 $p3"

        val corrCount = p.corrections.size
        b.btnEpopSubTokoReview.text = "修正句($corrCount)"
        b.btnChatEndToReview.text = "③複習($corrCount)"

        b.btnPlanANextPhase.text = when (currentSubMode) {
            SubMode.CLOZE, SubMode.GRAMMAR, SubMode.SPEAKING -> "進②Toko ▶"
            SubMode.CHAT -> "③2分複習 ▶"
            SubMode.TOKO_REVIEW -> "回總覽"
            else -> when {
                p.phase1Sec < PlanASessionEngine.PHASE1_TARGET_SEC && p.targets.isEmpty() -> "①打底 ▶"
                p.phase2Sec < PlanASessionEngine.PHASE2_TARGET_SEC -> "②Toko ▶"
                else -> "③複習 ▶"
            }
        }
    }

    private fun jumpToRecommendedNextPhase() {
        when (currentSubMode) {
            SubMode.CLOZE, SubMode.GRAMMAR, SubMode.SPEAKING -> switchSubMode(SubMode.CHAT)
            SubMode.CHAT -> switchSubMode(SubMode.TOKO_REVIEW)
            SubMode.TOKO_REVIEW -> switchSubMode(SubMode.HOME)
            else -> {
                val p = PlanASessionEngine.getProgress(app.prefs)
                when {
                    p.phase1Sec < PlanASessionEngine.PHASE1_TARGET_SEC && p.targets.isEmpty() -> switchSubMode(SubMode.CLOZE)
                    p.phase2Sec < PlanASessionEngine.PHASE2_TARGET_SEC -> switchSubMode(SubMode.CHAT)
                    else -> switchSubMode(SubMode.TOKO_REVIEW)
                }
            }
        }
    }

    private fun setupSubNavigation() {
        b.btnEpopSubHome.setOnClickListener { switchSubMode(SubMode.HOME) }
        b.btnEpopSubCloze.setOnClickListener { switchSubMode(SubMode.CLOZE) }
        b.btnEpopSubGrammar.setOnClickListener { switchSubMode(SubMode.GRAMMAR) }
        b.btnEpopSubSpeaking.setOnClickListener { switchSubMode(SubMode.SPEAKING) }
        b.btnEpopSubChat.setOnClickListener { switchSubMode(SubMode.CHAT) }
        b.btnEpopSubTokoReview.setOnClickListener { switchSubMode(SubMode.TOKO_REVIEW) }
        b.btnEpopSubMistakes.setOnClickListener { switchSubMode(SubMode.MISTAKES) }
        b.btnEpopSubPlacement.setOnClickListener { switchSubMode(SubMode.PLACEMENT) }
    }

    fun switchSubMode(mode: SubMode) {
        flushActivePhaseElapsed()
        cancelActiveRecording()
        currentSubMode = mode
        activePhaseStartedAtMs = System.currentTimeMillis()

        b.panelEpopHome.visibility = if (mode == SubMode.HOME) View.VISIBLE else View.GONE
        b.panelEpopCloze.visibility = if (mode == SubMode.CLOZE) View.VISIBLE else View.GONE
        b.panelEpopGrammar.visibility = if (mode == SubMode.GRAMMAR) View.VISIBLE else View.GONE
        b.panelEpopSpeaking.visibility = if (mode == SubMode.SPEAKING) View.VISIBLE else View.GONE
        b.panelEpopChat.visibility = if (mode == SubMode.CHAT) View.VISIBLE else View.GONE
        b.panelEpopTokoReview.visibility = if (mode == SubMode.TOKO_REVIEW) View.VISIBLE else View.GONE
        b.panelEpopMistakes.visibility = if (mode == SubMode.MISTAKES) View.VISIBLE else View.GONE
        b.panelEpopPlacement.visibility = if (mode == SubMode.PLACEMENT) View.VISIBLE else View.GONE

        b.btnEpopSubHome.isSelected = (mode == SubMode.HOME)
        b.btnEpopSubCloze.isSelected = (mode == SubMode.CLOZE)
        b.btnEpopSubGrammar.isSelected = (mode == SubMode.GRAMMAR)
        b.btnEpopSubSpeaking.isSelected = (mode == SubMode.SPEAKING)
        b.btnEpopSubChat.isSelected = (mode == SubMode.CHAT)
        b.btnEpopSubTokoReview.isSelected = (mode == SubMode.TOKO_REVIEW)
        b.btnEpopSubMistakes.isSelected = (mode == SubMode.MISTAKES)
        b.btnEpopSubPlacement.isSelected = (mode == SubMode.PLACEMENT)

        refreshHeader()
        when (mode) {
            SubMode.HOME -> refreshHomeSummary()
            SubMode.CLOZE -> if (clozeAnswerWord.isEmpty()) loadOfflineCloze()
            SubMode.GRAMMAR -> if (currentGrammar == null) initGrammarQueue()
            SubMode.SPEAKING -> renderSpeakingCard()
            SubMode.CHAT -> {
                refreshChatTargetsBar()
                if (chatHistory.isEmpty()) startScenario(currentScenario)
            }
            SubMode.TOKO_REVIEW -> loadTokoReviewPanel()
            SubMode.MISTAKES -> refreshMistakeList()
            SubMode.PLACEMENT -> Unit
        }
    }

    // ==================== 1. PLAN A + EPOP HOME DASHBOARD ====================

    private fun setupHomePanel() {
        b.btnPlanAManageTargets.setOnClickListener { showManageTargetWordsDialog() }
        b.btnPlanAStartPhase1.setOnClickListener {
            toast("階段 1（前 8 分鐘）：刷題＋開口唸，看到實用字按「🎯 設目標字」！")
            switchSubMode(SubMode.CLOZE)
        }
        b.btnPlanAStartPhase2.setOnClickListener {
            toast("階段 2（後 10 分鐘）：選個話題，刻意把今日目標字造句講出來！")
            switchSubMode(SubMode.CHAT)
        }
        b.btnPlanAStartPhase3.setOnClickListener {
            switchSubMode(SubMode.TOKO_REVIEW)
        }

        b.btnHomeGoCloze.setOnClickListener { switchSubMode(SubMode.CLOZE) }
        b.btnHomeGoGrammar.setOnClickListener { switchSubMode(SubMode.GRAMMAR) }
        b.btnHomeGoSpeaking.setOnClickListener { switchSubMode(SubMode.SPEAKING) }
        b.btnHomeGoChat.setOnClickListener { switchSubMode(SubMode.CHAT) }
        b.btnHomeGoMistakes.setOnClickListener { switchSubMode(SubMode.MISTAKES) }
        b.btnHomeGoPlacement.setOnClickListener { switchSubMode(SubMode.PLACEMENT) }
    }

    private fun refreshHomeSummary() {
        val st = GamificationEngine.getStatus(app.prefs)
        val p = PlanASessionEngine.getProgress(app.prefs)

        val phase1Status = "${PlanASessionEngine.formatMinutes(p.phase1Sec)} / 8分（已做 ${p.epopDoneCount} 題）"
        val phase2Status = "${PlanASessionEngine.formatMinutes(p.phase2Sec)} / 10分（已說 ${p.tokoTurnCount} 輪）"
        val phase3Status = "${PlanASessionEngine.formatMinutes(p.phase3Sec)} / 2分（已唸 ${p.practicedCorrectionCount} / ${p.corrections.size.coerceAtMost(3)} 句）"
        val badge = if (p.completedToday) "🏆 今日方案 A 已完成打卡！\n" else ""

        b.tvPlanAHomeStatus.text =
            "${badge}① 前 8 分鐘 Epop 打底：$phase1Status\n" +
            "② 後 10 分鐘 Toko 輸出：$phase2Status\n" +
            "③ 最後 2 分鐘修正句複習：$phase3Status"

        b.tvPlanAHomeTargets.text = formatTargetsSummary(p.targets, compact = false)

        val estText = if (app.prefs.estimatedVocabSize > 0) "（預估字彙量約 ${app.prefs.estimatedVocabSize} 字）" else "（建議先做 20 題定級測驗）"
        val aiLine = if (app.prefs.hasGeminiKey()) {
            "Gemini 免費 AI + 高音質語音：已啟用（${app.prefs.geminiModel} / ${app.prefs.geminiVoiceName}），可直接錄音跟讀與多輪語音實戰。"
        } else {
            "目前為純離線模式：點右上「設定 Gemini AI」填入免費金鑰即可解鎖 Toko 原生錄音語音對話、即時母語升級與高音質真人發音。"
        }
        b.tvEpopHomeSummary.text =
            "目前程度：CEFR ${st.cefr}$estText ｜ ${st.leagueName}（${st.xp} / ${st.nextLeagueXp} XP）\n$aiLine"
    }

    private fun formatTargetsSummary(targets: List<PlanASessionEngine.DailyTargetWord>, compact: Boolean): String {
        if (targets.isEmpty()) {
            return if (compact) {
                "🎯 今日目標字：尚未設定（點 +目標字 新增，對話時造句說出來）"
            } else {
                "🎯 今日實戰目標字：尚未設定（建議在 Epop 選 1～2 個實用字）"
            }
        }
        val chips = targets.joinToString("  ") { t ->
            if (t.usedInToko) "[✓ ${t.word}]" else "[ ] ${t.word}"
        }
        return "🎯 今日目標字：$chips"
    }

    private fun showManageTargetWordsDialog() {
        val progress = PlanASessionEngine.getProgress(app.prefs)
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 20, 40, 10)
        }

        val tvHint = TextView(activity).apply {
            text = "在 Epop 打底看到實用但容易忘的字，加入這裡（建議 1～2 個）；稍後在 Toko 對話時刻意造句講出來，系統會自動打勾並加分！"
            textSize = 13f
            setTextColor(activity.getColor(R.color.eink_ink_secondary))
        }
        container.addView(tvHint)

        val etWord = EditText(activity).apply {
            hint = "輸入想在今日對話用出的單字或片語（如 pragmatic, follow up）"
            setBackgroundResource(R.drawable.bg_eink_input)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 14 }
        }
        container.addView(etWord)

        if (progress.targets.isNotEmpty()) {
            val tvListTitle = TextView(activity).apply {
                text = "目前今日目標字（點按可移除）："
                textSize = 13f
                setPadding(0, 18, 0, 6)
                setTextColor(activity.getColor(R.color.eink_black))
            }
            container.addView(tvListTitle)

            for (t in progress.targets) {
                val btnRemove = Button(activity, null, 0, R.style.EinkButton).apply {
                    val mark = if (t.usedInToko) "✓ 已於對話用出" else "尚未用出"
                    val mean = if (t.meaning.isNotBlank()) " — ${t.meaning.take(24)}" else ""
                    text = "✕ ${t.word}$mean（$mark）"
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    textSize = 13f
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = 4 }
                    setOnClickListener {
                        PlanASessionEngine.removeTargetWord(app.prefs, t.word)
                        toast("已移除目標字：${t.word}")
                        refreshHomeSummary()
                        refreshChatTargetsBar()
                        this.visibility = View.GONE
                    }
                }
                container.addView(btnRemove)
            }
        }

        AlertDialog.Builder(activity)
            .setTitle("🎯 管理今日實戰目標字")
            .setView(container)
            .setPositiveButton("新增目標字") { _, _ ->
                val raw = etWord.text.toString().trim()
                if (raw.isNotEmpty()) {
                    val looked = app.db.lookupBestMatch(raw)
                    val mean = looked?.definition?.lines()?.firstOrNull().orEmpty().take(40)
                    val added = PlanASessionEngine.addTargetWord(app.prefs, raw, mean)
                    if (added) {
                        toast("🎯 已加入今日目標字：$raw")
                    } else {
                        toast("「$raw」已在今日目標字清單中")
                    }
                    refreshHomeSummary()
                    refreshChatTargetsBar()
                }
            }
            .setNegativeButton("關閉", null)
            .show()
    }

    private fun pinWordToDailyTargets(word: String, meaning: String = "") {
        val clean = word.trim()
        if (clean.isEmpty()) return
        val added = PlanASessionEngine.addTargetWord(app.prefs, clean, meaning)
        if (added) {
            val count = PlanASessionEngine.getProgress(app.prefs).targets.size
            toast("🎯 已加入今日實戰目標字：$clean（目前 $count 個，稍後到 Toko 對話造句用出來！）")
        } else {
            toast("「$clean」已在今日目標字清單中")
        }
        refreshHomeSummary()
        refreshChatTargetsBar()
    }

    // ==================== 2. EPOP VOCAB CLOZE (PHASE 1) ====================

    private fun setupClozePanel() {
        val opts = listOf(b.btnClozeOpt0, b.btnClozeOpt1, b.btnClozeOpt2, b.btnClozeOpt3)
        opts.forEachIndexed { idx, btn ->
            btn.setOnClickListener { onClozeOptionClicked(idx) }
        }
        b.btnClozeSpeak.setOnClickListener {
            val textToSpeak = if (clozeAnswered) clozeFullSentence else clozeFullSentence.replace(clozeAnswerWord, "blank", ignoreCase = true)
            onSpeak(textToSpeak.ifBlank { clozeAnswerWord }, null)
        }
        b.btnClozeSpeakPractice.setOnClickListener {
            toggleVoiceCapture(VoiceTarget.CLOZE_SHADOW)
        }
        b.btnClozePinTarget.setOnClickListener {
            val w = clozeAnswerWord.ifBlank { clozeCard?.word.orEmpty() }
            val m = clozeCard?.meaning?.lines()?.firstOrNull().orEmpty().take(40)
            pinWordToDailyTargets(w, m)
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
        b.tvClozeVoiceFeedback.visibility = View.GONE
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
                b.tvClozeVoiceFeedback.visibility = View.GONE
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
        PlanASessionEngine.recordEpopExerciseDone(app.prefs)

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
            b.tvClozeFeedback.text = "✓ 答對了！（+$xp XP）建議點「🎤 跟讀唸」把句子大聲唸出來，或按「🎯 設目標字」帶去 Toko 實戰！\n$clozeExplanation"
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
        if (app.prefs.autoSpeakOnCard) {
            onSpeak(clozeFullSentence.ifBlank { clozeAnswerWord }, null)
        }
        refreshHeader()
    }

    // ==================== 3. EPOP GRAMMAR SENTENCE BUILDER (PHASE 1) ====================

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
        b.btnGrammarSpeakPractice.setOnClickListener { toggleVoiceCapture(VoiceTarget.GRAMMAR_SHADOW) }
        b.btnGrammarPinTarget.setOnClickListener { showGrammarPinTargetPicker() }
        b.btnGrammarNext.setOnClickListener { nextOfflineGrammar() }
        b.btnGrammarAiNew.setOnClickListener { generateAiGrammarQuestion() }
        b.btnGrammarAiExplain.setOnClickListener { explainGrammarWithGemini() }
    }

    private fun showGrammarPinTargetPicker() {
        val item = currentGrammar ?: return
        val tokens = item.answerSentence
            .replace(Regex("[^a-zA-Z'\\s-]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 4 }
            .distinct()
        val choices = (listOf(item.answerSentence) + tokens).toTypedArray()
        AlertDialog.Builder(activity)
            .setTitle("🎯 選擇要帶進 Toko 對話的目標表達／單字")
            .setItems(choices) { _, which ->
                val picked = choices[which]
                pinWordToDailyTargets(picked, item.topic)
            }
            .setNegativeButton("取消", null)
            .show()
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
        PlanASessionEngine.recordEpopExerciseDone(app.prefs)

        val assembled = selectedTileIndices.map { grammarTiles[it] }
        val isCorrect = SentenceAssembler.isMatch(item.answerSentence, assembled)

        if (isCorrect) {
            val xp = GamificationEngine.recordActivity(app.prefs, baseXp = 15)
            b.tvGrammarFeedback.text = "✓ 完全正確！（+$xp XP）可點下方「🎤 跟讀唸」把句型唸進嘴裡！\n正解：${item.answerSentence}\n\n【文法重點】${item.explanation}"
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

    // ==================== 4. EPOP LISTENING & SPEAKING (PHASE 1) ====================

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
        b.btnSpeakPinTarget.setOnClickListener {
            GrammarBank.shadowingItems.getOrNull(speakIdx)?.let { item ->
                pinWordToDailyTargets(item.keyWord, item.category)
            }
        }
        b.btnSpeakRecord.setOnClickListener {
            toggleVoiceCapture(VoiceTarget.SPEAKING_SHADOW)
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
        b.btnSpeakPinTarget.text = "🎯 把關鍵字「${item.keyWord}」加入今日 Toko 目標字"
        b.etSpeakDictation.setText("")
        b.tvSpeakResult.visibility = View.GONE
        b.btnSpeakAiCoach.visibility = View.GONE
    }

    private fun moveSpeaking(delta: Int) {
        val size = GrammarBank.shadowingItems.size
        speakIdx = (speakIdx + delta + size) % size
        renderSpeakingCard()
    }

    private fun evaluateSpeakingInput(transcript: String, audioScore: Int? = null, audioFeedback: String = "") {
        val item = GrammarBank.shadowingItems.getOrNull(speakIdx) ?: return
        lastSpokenTranscript = transcript
        val eval = SpeakingEvaluator.evaluate(item.english, transcript)
        PlanASessionEngine.recordEpopExerciseDone(app.prefs)

        b.tvSpeakEnglish.text = item.english
        val finalScore = audioScore ?: eval.accuracyPercent
        val passed = finalScore >= 75
        val statusLine = if (passed) {
            val xp = GamificationEngine.recordActivity(app.prefs, baseXp = 15)
            "✓ 跟讀達標！綜合分數 $finalScore 分（字詞命中 ${eval.matchedCount}/${eval.totalWords}，+$xp XP）"
        } else {
            app.db.recordMistake(
                kind = "LISTENING",
                itemKey = item.id,
                prompt = item.chinese,
                answer = item.english,
                explanation = "上次跟讀：$transcript（準確度 ${eval.accuracyPercent}%）"
            )
            "加油！綜合分數 $finalScore 分（字詞命中 ${eval.matchedCount}/${eval.totalWords}，已收入錯題筆記）"
        }
        val extraTip = if (audioFeedback.isNotBlank()) "\n\n🎙️ Gemini 真人發音指導：$audioFeedback" else ""
        b.tvSpeakResult.text = "$statusLine\n\n辨識內容：$transcript\n逐字比對：${eval.annotatedDiff}$extraTip"
        b.tvSpeakResult.visibility = View.VISIBLE
        b.btnSpeakAiCoach.visibility = if (audioFeedback.isBlank()) View.VISIBLE else View.GONE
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

    // ==================== UNIFIED VOICE CAPTURE (NATIVE WAV -> GEMINI + FALLBACK) ====================

    private fun toggleVoiceCapture(target: VoiceTarget) {
        if (ContextCompat.checkSelfPermission(activity, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(activity, arrayOf(Manifest.permission.RECORD_AUDIO), 1001)
            toast("請允許麥克風權限後，再按一次錄音按鈕")
            return
        }

        // If already recording with PCM recorder, stop and submit!
        if (pcmRecorder.isRecording) {
            val prevTarget = activeVoiceTarget ?: target
            activeVoiceTarget = null
            resetVoiceButtonLabels()
            val (wavBytes, durSec) = pcmRecorder.stop()
            if (wavBytes.size <= 44) {
                toast("錄音時間過短，請再試一次")
                return
            }
            handleRecordedWav(prevTarget, wavBytes, durSec)
            return
        }

        // Prefer native PCM WAV recording -> Gemini multimodal audio (works on ALL HyRead Gaze devices!)
        if (app.prefs.hasGeminiKey()) {
            try {
                activeVoiceTarget = target
                setVoiceButtonRecordingLabel(target)
                pcmRecorder.start(onAutoStopped = { wavBytes, durSec ->
                    activity.runOnUiThread {
                        val t = activeVoiceTarget ?: target
                        activeVoiceTarget = null
                        resetVoiceButtonLabels()
                        handleRecordedWav(t, wavBytes, durSec)
                    }
                })
                toast("🎤 錄音中…說完後請再點一次按鈕送出")
            } catch (e: Exception) {
                activeVoiceTarget = null
                resetVoiceButtonLabels()
                toast(e.message ?: "無法啟動麥克風錄音")
            }
            return
        }

        // Offline fallback: system SpeechRecognizer if available
        startSystemSpeechRecognizer(target)
    }

    private fun cancelActiveRecording() {
        if (pcmRecorder.isRecording) {
            pcmRecorder.cancel()
        }
        activeVoiceTarget = null
        resetVoiceButtonLabels()
    }

    private fun setVoiceButtonRecordingLabel(target: VoiceTarget) {
        when (target) {
            VoiceTarget.CLOZE_SHADOW -> b.btnClozeSpeakPractice.text = "⏹ 停止送出"
            VoiceTarget.GRAMMAR_SHADOW -> b.btnGrammarSpeakPractice.text = "⏹ 停止送出"
            VoiceTarget.SPEAKING_SHADOW -> b.btnSpeakRecord.text = "⏹ 錄音中…說完點此送出評分"
            VoiceTarget.TOKO_CHAT -> b.btnChatVoice.text = "⏹ 送出"
            VoiceTarget.TOKO_REVIEW_SHADOW -> b.btnTokoReviewRecord.text = "⏹ 錄音中…唸完點此評分"
        }
    }

    private fun resetVoiceButtonLabels() {
        b.btnClozeSpeakPractice.text = "🎤 跟讀唸"
        b.btnGrammarSpeakPractice.text = "🎤 跟讀唸"
        b.btnSpeakRecord.text = "🎤 按下錄音跟讀（支援 Gemini 直接評分發音）"
        b.btnChatVoice.text = "🎤 說話"
        b.btnTokoReviewRecord.text = "🎤 按下大聲唸一次（錄音加深肌肉記憶）"
    }

    private fun handleRecordedWav(target: VoiceTarget, wavBytes: ByteArray, durSec: Int) {
        when (target) {
            VoiceTarget.TOKO_CHAT -> sendTokoTurn(userText = "", audioWavBytes = wavBytes, audioSec = durSec)
            VoiceTarget.SPEAKING_SHADOW -> {
                val item = GrammarBank.shadowingItems.getOrNull(speakIdx) ?: return
                evaluateShadowingWavWithGemini(
                    targetSentence = item.english,
                    wavBytes = wavBytes,
                    onStart = {
                        b.tvSpeakResult.visibility = View.VISIBLE
                        b.tvSpeakResult.text = "🤖 Gemini 正在聆聽您的 ${durSec} 秒錄音並評分發音…"
                    },
                    onResult = { res ->
                        b.etSpeakDictation.setText(res.transcript)
                        evaluateSpeakingInput(res.transcript, res.pronunciationScore, res.feedback)
                    }
                )
            }
            VoiceTarget.CLOZE_SHADOW -> {
                val sentence = clozeFullSentence.ifBlank { clozeAnswerWord }
                if (sentence.isBlank()) return
                evaluateShadowingWavWithGemini(
                    targetSentence = sentence,
                    wavBytes = wavBytes,
                    onStart = {
                        b.tvClozeVoiceFeedback.visibility = View.VISIBLE
                        b.tvClozeVoiceFeedback.text = "🤖 Gemini 正在評分您的跟讀發音…"
                    },
                    onResult = { res ->
                        val eval = SpeakingEvaluator.evaluate(sentence, res.transcript)
                        val xp = GamificationEngine.recordActivity(app.prefs, baseXp = 10, countTowardsGoal = 0)
                        b.tvClozeVoiceFeedback.text =
                            "🎙️ 跟讀分數：${res.pronunciationScore} 分（+$xp XP）\n" +
                            "聽到：${res.transcript}\n比對：${eval.annotatedDiff}\n建議：${res.feedback}"
                        refreshHeader()
                    }
                )
            }
            VoiceTarget.GRAMMAR_SHADOW -> {
                val sentence = currentGrammar?.answerSentence.orEmpty()
                if (sentence.isBlank()) return
                evaluateShadowingWavWithGemini(
                    targetSentence = sentence,
                    wavBytes = wavBytes,
                    onStart = {
                        b.tvGrammarFeedback.visibility = View.VISIBLE
                        b.tvGrammarFeedback.text = "🤖 Gemini 正在評分您的文法句朗讀…"
                    },
                    onResult = { res ->
                        val eval = SpeakingEvaluator.evaluate(sentence, res.transcript)
                        val xp = GamificationEngine.recordActivity(app.prefs, baseXp = 10, countTowardsGoal = 0)
                        b.tvGrammarFeedback.text =
                            "🎙️ 朗讀分數：${res.pronunciationScore} 分（+$xp XP）\n" +
                            "目標句：$sentence\n聽到：${res.transcript}\n比對：${eval.annotatedDiff}\n建議：${res.feedback}"
                        refreshHeader()
                    }
                )
            }
            VoiceTarget.TOKO_REVIEW_SHADOW -> {
                val item = tokoReviewItems.getOrNull(tokoReviewIdx) ?: return
                val sentence = item.bestSentence
                evaluateShadowingWavWithGemini(
                    targetSentence = sentence,
                    wavBytes = wavBytes,
                    onStart = {
                        b.tvTokoReviewVoiceResult.visibility = View.VISIBLE
                        b.tvTokoReviewVoiceResult.text = "🤖 Gemini 正在聆聽您的修正句跟讀…"
                    },
                    onResult = { res ->
                        val eval = SpeakingEvaluator.evaluate(sentence, res.transcript)
                        val xp = GamificationEngine.recordActivity(app.prefs, baseXp = 15)
                        PlanASessionEngine.markCorrectionPracticed(app.prefs, item.id)
                        tokoReviewSessionDoneIds.add(item.id)
                        b.tvTokoReviewVoiceResult.text =
                            "✓ 肌肉記憶打卡！發音分數 ${res.pronunciationScore} 分（+$xp XP）\n" +
                            "聽到：${res.transcript}\n比對：${eval.annotatedDiff}\n建議：${res.feedback}"
                        refreshHeader()
                        checkTokoReviewCompletionBanner()
                    }
                )
            }
        }
    }

    private fun evaluateShadowingWavWithGemini(
        targetSentence: String,
        wavBytes: ByteArray,
        onStart: () -> Unit,
        onResult: (GeminiClient.AudioShadowingResult) -> Unit
    ) {
        onStart()
        scope.launch {
            try {
                val (res, _) = withContext(Dispatchers.IO) {
                    GeminiClient.evaluateSpokenAudioShadowing(
                        apiKey = app.prefs.geminiApiKey,
                        model = app.prefs.geminiModel,
                        targetSentence = targetSentence,
                        audioWavBytes = wavBytes
                    )
                }
                onResult(res)
            } catch (e: Exception) {
                showAiError(e)
            }
        }
    }

    private fun startSystemSpeechRecognizer(target: VoiceTarget) {
        if (!SpeechRecognizer.isRecognitionAvailable(activity)) {
            AlertDialog.Builder(activity)
                .setTitle("建議啟用 Gemini 免費語音辨識")
                .setMessage("此閱讀器未內建 Google 語音辨識服務。\n\n只要點右上角「設定 Gemini AI」填入免費金鑰，就能直接使用本 App 內建的原生麥克風錄音（免 Google 服務），直接進行 Toko 語音對話與發音評分！")
                .setPositiveButton("前往設定 Gemini") { _, _ -> onOpenGeminiSetup() }
                .setNegativeButton("先用文字輸入", null)
                .show()
            return
        }

        runCatching { speechRecognizer?.destroy() }
        val sr = SpeechRecognizer.createSpeechRecognizer(activity)
        speechRecognizer = sr
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                setVoiceButtonRecordingLabel(target)
                toast("🎤 聆聽中…請開口說英文")
            }
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onError(error: Int) {
                resetVoiceButtonLabels()
                toast("語音辨識未取得結果（代碼 $error），請再試一次或改用文字輸入")
            }
            override fun onResults(results: Bundle?) {
                resetVoiceButtonLabels()
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val spoken = matches?.firstOrNull()?.trim().orEmpty()
                if (spoken.isEmpty()) {
                    toast("未偵測到語音內容，請再試一次")
                    return
                }
                when (target) {
                    VoiceTarget.TOKO_CHAT -> {
                        b.etChatInput.setText(spoken)
                        sendTokoTurn(userText = spoken)
                    }
                    VoiceTarget.SPEAKING_SHADOW -> {
                        b.etSpeakDictation.setText(spoken)
                        evaluateSpeakingInput(spoken)
                    }
                    VoiceTarget.CLOZE_SHADOW -> {
                        val eval = SpeakingEvaluator.evaluate(clozeFullSentence.ifBlank { clozeAnswerWord }, spoken)
                        b.tvClozeVoiceFeedback.visibility = View.VISIBLE
                        b.tvClozeVoiceFeedback.text = "🎤 跟讀準確度 ${eval.accuracyPercent}%\n聽到：$spoken\n比對：${eval.annotatedDiff}"
                    }
                    VoiceTarget.GRAMMAR_SHADOW -> {
                        val sentence = currentGrammar?.answerSentence.orEmpty()
                        val eval = SpeakingEvaluator.evaluate(sentence, spoken)
                        b.tvGrammarFeedback.visibility = View.VISIBLE
                        b.tvGrammarFeedback.text = "🎤 朗讀準確度 ${eval.accuracyPercent}%\n聽到：$spoken\n比對：${eval.annotatedDiff}"
                    }
                    VoiceTarget.TOKO_REVIEW_SHADOW -> {
                        val item = tokoReviewItems.getOrNull(tokoReviewIdx) ?: return
                        val eval = SpeakingEvaluator.evaluate(item.bestSentence, spoken)
                        PlanASessionEngine.markCorrectionPracticed(app.prefs, item.id)
                        tokoReviewSessionDoneIds.add(item.id)
                        b.tvTokoReviewVoiceResult.visibility = View.VISIBLE
                        b.tvTokoReviewVoiceResult.text = "✓ 跟讀準確度 ${eval.accuracyPercent}%\n聽到：$spoken\n比對：${eval.annotatedDiff}"
                        refreshHeader()
                        checkTokoReviewCompletionBanner()
                    }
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

    // ==================== 5. TOKO CONTEXTUAL VOICE ROLEPLAY (PHASE 2) ====================

    private fun setupChatPanel() {
        b.btnChatScenario.setOnClickListener { showScenarioPicker() }
        b.btnChatToggleTrans.setOnClickListener {
            showChatTranslation = !showChatTranslation
            b.btnChatToggleTrans.text = if (showChatTranslation) "中譯:開" else "中譯:關"
            toast("將於後續 AI 回覆套用中譯設定")
        }
        b.btnChatAutoSpeak.text = if (app.prefs.tokoAutoSpeakReply) "語音:開" else "語音:關"
        b.btnChatAutoSpeak.setOnClickListener {
            app.prefs.tokoAutoSpeakReply = !app.prefs.tokoAutoSpeakReply
            b.btnChatAutoSpeak.text = if (app.prefs.tokoAutoSpeakReply) "語音:開" else "語音:關"
        }
        b.btnChatReset.setOnClickListener { startScenario(currentScenario) }
        b.btnChatEditTargets.setOnClickListener { showManageTargetWordsDialog() }
        b.btnChatEndToReview.setOnClickListener { switchSubMode(SubMode.TOKO_REVIEW) }
        b.btnChatVoice.setOnClickListener { toggleVoiceCapture(VoiceTarget.TOKO_CHAT) }
        b.btnChatStuckZh.setOnClickListener { showStuckChineseHelperDialog() }
        b.btnChatSend.setOnClickListener {
            val msg = b.etChatInput.text.toString().trim()
            if (msg.isNotEmpty()) sendTokoTurn(userText = msg)
        }
        b.etChatInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                val msg = b.etChatInput.text.toString().trim()
                if (msg.isNotEmpty()) sendTokoTurn(userText = msg)
                true
            } else false
        }
    }

    private fun refreshChatTargetsBar() {
        val progress = PlanASessionEngine.getProgress(app.prefs)
        b.tvChatTargetsStatus.text = formatTargetsSummary(progress.targets, compact = true)
        b.btnChatEndToReview.text = "③複習(${progress.corrections.size})"
    }

    private fun showScenarioPicker() {
        val scenarios = GrammarBank.roleplayScenarios
        val labels = (scenarios.map { "${it.title}\n${it.desc}" } + "✏️ 自訂今日話題…\n輸入任何想練習的生活、旅遊或職場情境").toTypedArray()
        AlertDialog.Builder(activity)
            .setTitle("選擇 Toko 情境話題")
            .setItems(labels) { _, which ->
                if (which < scenarios.size) {
                    startScenario(scenarios[which])
                } else {
                    showCustomScenarioDialog()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showCustomScenarioDialog() {
        val input = EditText(activity).apply {
            hint = "例如：跟外國客戶協商交期、東京自由行餐廳點餐、產品簡報 Q&A"
            setBackgroundResource(R.drawable.bg_eink_input)
        }
        val box = LinearLayout(activity).apply {
            setPadding(40, 20, 40, 10)
            addView(input)
        }
        AlertDialog.Builder(activity)
            .setTitle("✏️ 自訂 Toko 實戰話題")
            .setView(box)
            .setPositiveButton("開始對話") { _, _ ->
                val topic = input.text.toString().trim()
                if (topic.isNotEmpty()) {
                    startScenario(GrammarBank.createCustomScenario(topic))
                }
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
        appendTokoBubble(
            isUser = false,
            english = scenario.openingEnglish,
            chinese = if (showChatTranslation) scenario.openingChinese else ""
        )
        renderChatSuggestions(scenario.starterHints)
        refreshChatTargetsBar()
        if (app.prefs.tokoAutoSpeakReply) {
            onSpeak(scenario.openingEnglish, null)
        }
    }

    private fun sendTokoTurn(userText: String = "", audioWavBytes: ByteArray? = null, audioSec: Int = 0) {
        if (chatBusy) return
        if (!ensureGeminiKeyOrPrompt()) return
        val isVoice = audioWavBytes != null && audioWavBytes.isNotEmpty()
        if (!isVoice && userText.isBlank()) return

        b.etChatInput.setText("")
        val placeholderUserBubbleText = if (isVoice) {
            "🎤（已錄音 ${audioSec} 秒，Gemini 正在辨識語音與發音…）"
        } else {
            userText
        }
        val userTextView = appendTokoBubble(isUser = true, english = placeholderUserBubbleText, chinese = "")

        val progress = PlanASessionEngine.getProgress(app.prefs)
        val unusedTargets = progress.targets.filter { !it.usedInToko }.map { it.word }
        val allTargetWords = if (unusedTargets.isNotEmpty()) unusedTargets else progress.targets.map { it.word }

        chatBusy = true
        b.btnChatSend.isEnabled = false
        b.btnChatVoice.isEnabled = false
        b.btnChatSend.text = "思考中…"

        scope.launch {
            try {
                val (reply, _) = withContext(Dispatchers.IO) {
                    GeminiClient.tokoRoleplayTurn(
                        apiKey = app.prefs.geminiApiKey,
                        model = app.prefs.geminiModel,
                        scenarioTitle = currentScenario.title,
                        scenarioDesc = currentScenario.desc,
                        cefr = app.prefs.cefrLevel,
                        history = chatHistory,
                        targetWords = allTargetWords,
                        userText = userText,
                        audioWavBytes = audioWavBytes
                    )
                }

                val actualUserSentence = reply.userTranscript.ifBlank { userText }.ifBlank { "(語音回覆)" }
                userTextView.text = if (isVoice) "🎤 $actualUserSentence" else actualUserSentence

                chatHistory.add(GeminiClient.ChatTurn("user", actualUserSentence))
                chatHistory.add(GeminiClient.ChatTurn("model", reply.aiEnglish))
                PlanASessionEngine.recordTokoTurn(app.prefs)

                // Check daily Epop target word achievement!
                val newlyUsed = PlanASessionEngine.checkAndMarkTargetsUsed(
                    prefs = app.prefs,
                    utterance = actualUserSentence,
                    aiReportedUsed = reply.usedTargetWords
                )
                val targetBonusXp = if (newlyUsed.isNotEmpty()) {
                    GamificationEngine.recordActivity(app.prefs, baseXp = 20 * newlyUsed.size, countTowardsGoal = 0)
                } else 0
                val baseXp = GamificationEngine.recordActivity(app.prefs, baseXp = 15)

                // Auto-collect AI correction / native upgrade for Phase 3 (2-min muscle-memory drill)
                val bestSentence = reply.nativeUpgrade.ifBlank { reply.correctedEnglish }
                if (bestSentence.isNotBlank() && !bestSentence.equals(actualUserSentence, ignoreCase = true)) {
                    PlanASessionEngine.addTokoCorrection(
                        prefs = app.prefs,
                        scenarioTitle = currentScenario.title,
                        userOriginal = actualUserSentence,
                        correctedEnglish = reply.correctedEnglish,
                        nativeUpgrade = reply.nativeUpgrade,
                        explanation = reply.explanation
                    )
                    app.db.recordMistake(
                        kind = "TOKO",
                        itemKey = bestSentence.take(80),
                        prompt = "Toko 對話原句：$actualUserSentence",
                        answer = bestSentence,
                        explanation = listOfNotNull(
                            reply.correctedEnglish.takeIf { it.isNotBlank() && !it.equals(bestSentence, ignoreCase = true) }?.let { "修正：$it" },
                            reply.explanation.takeIf { it.isNotBlank() }
                        ).joinToString("\n")
                    )
                }

                val targetAchieveBanner = if (newlyUsed.isNotEmpty()) {
                    "🎯 任務達成！你在實戰中用出了：${newlyUsed.joinToString(", ")}（+$targetBonusXp XP）"
                } else ""

                appendTokoBubble(
                    isUser = false,
                    english = reply.aiEnglish,
                    chinese = if (showChatTranslation) reply.aiChinese else "",
                    correctedEnglish = reply.correctedEnglish,
                    nativeUpgrade = reply.nativeUpgrade,
                    pronunciationFeedback = reply.pronunciationFeedback,
                    explanation = reply.explanation,
                    achievementBanner = targetAchieveBanner,
                    xpEarned = baseXp + targetBonusXp
                )
                renderChatSuggestions(reply.suggestedReplies)
                refreshChatTargetsBar()
                refreshHeader()

                if (app.prefs.tokoAutoSpeakReply) {
                    onSpeak(reply.aiEnglish, null)
                }
            } catch (e: Exception) {
                if (isVoice) userTextView.text = "🎤（語音處理失敗，請重試）"
                showAiError(e)
            } finally {
                chatBusy = false
                b.btnChatSend.isEnabled = true
                b.btnChatVoice.isEnabled = true
                b.btnChatSend.text = "送出"
            }
        }
    }

    private fun appendTokoBubble(
        isUser: Boolean,
        english: String,
        chinese: String,
        correctedEnglish: String = "",
        nativeUpgrade: String = "",
        pronunciationFeedback: String = "",
        explanation: String = "",
        achievementBanner: String = "",
        xpEarned: Int = 0
    ): TextView {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(if (isUser) R.drawable.bg_eink_button_primary else R.drawable.bg_eink_box)
            setPadding(14, 10, 14, 10)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 8
                if (isUser) marginStart = 36 else marginEnd = 16
            }
        }

        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tvTitle = TextView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            text = if (isUser) "你：" else "Toko AI 夥伴：" + if (xpEarned > 0) "（+$xpEarned XP）" else ""
            setTextColor(activity.getColor(if (isUser) R.color.eink_white else R.color.eink_ink_secondary))
            textSize = 12f
        }
        headerRow.addView(tvTitle)

        if (!isUser) {
            val btnPlay = Button(activity, null, 0, R.style.EinkButton).apply {
                text = "🔊"
                minHeight = 30
                textSize = 12f
                setPadding(10, 2, 10, 2)
                setOnClickListener { onSpeak(english, null) }
            }
            val btnSlow = Button(activity, null, 0, R.style.EinkButton).apply {
                text = "🐢"
                minHeight = 30
                textSize = 12f
                setPadding(10, 2, 10, 2)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = 4 }
                setOnClickListener { onSpeak(english, 0.72f) }
            }
            val btnLookup = Button(activity, null, 0, R.style.EinkButton).apply {
                text = "📖查字"
                minHeight = 30
                textSize = 11f
                setPadding(8, 2, 8, 2)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = 4 }
                setOnClickListener { showQuickWordPickerFromSentence(english) }
            }
            headerRow.addView(btnPlay)
            headerRow.addView(btnSlow)
            headerRow.addView(btnLookup)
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

        if (achievementBanner.isNotBlank()) {
            val tvAch = TextView(activity).apply {
                text = achievementBanner
                setBackgroundResource(R.drawable.bg_eink_button_primary)
                setTextColor(activity.getColor(R.color.eink_white))
                textSize = 13f
                setPadding(10, 6, 10, 6)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = 8 }
            }
            card.addView(tvAch)
        }

        val hasCoaching = correctedEnglish.isNotBlank() || nativeUpgrade.isNotBlank() ||
            pronunciationFeedback.isNotBlank() || explanation.isNotBlank()
        if (!isUser && hasCoaching) {
            val coachBox = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(activity.getColor(R.color.eink_subtle_bg))
                setPadding(10, 8, 10, 8)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = 8 }
            }

            val coachLines = buildString {
                if (pronunciationFeedback.isNotBlank()) append("🎙️ 發音：$pronunciationFeedback\n")
                if (correctedEnglish.isNotBlank()) append("✅ 修正：$correctedEnglish\n")
                if (nativeUpgrade.isNotBlank()) append("✨ 更自然說法：$nativeUpgrade\n")
                if (explanation.isNotBlank()) append("📝 重點：$explanation")
            }.trim()

            val tvCoach = TextView(activity).apply {
                text = coachLines
                setTextColor(activity.getColor(R.color.eink_black))
                textSize = 13f
                setLineSpacing(0f, 1.25f)
            }
            coachBox.addView(tvCoach)

            val bestSentence = nativeUpgrade.ifBlank { correctedEnglish }
            if (bestSentence.isNotBlank()) {
                val actionRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = 6 }
                }
                val btnSpeakUpgrade = Button(activity, null, 0, R.style.EinkButton).apply {
                    text = "🔊 聽更自然句"
                    minHeight = 32
                    textSize = 11f
                    setPadding(10, 2, 10, 2)
                    setOnClickListener { onSpeak(bestSentence, null) }
                }
                val btnSaveSrs = Button(activity, null, 0, R.style.EinkButton).apply {
                    text = "⭐ 存生字卡"
                    minHeight = 32
                    textSize = 11f
                    setPadding(10, 2, 10, 2)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = 6 }
                    setOnClickListener {
                        saveSentenceToSrsCard(bestSentence, explanation.ifBlank { currentScenario.title })
                    }
                }
                actionRow.addView(btnSpeakUpgrade)
                actionRow.addView(btnSaveSrs)
                coachBox.addView(actionRow)
            }
            card.addView(coachBox)
        }

        b.containerChatMessages.addView(card)
        b.scrollChatMessages.post { b.scrollChatMessages.fullScroll(View.FOCUS_DOWN) }
        return tvEn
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
                setOnClickListener { sendTokoTurn(userText = s) }
            }
            b.containerChatSuggestions.addView(btn)
        }
    }

    /**
     * Stuck-word helper inside Toko conversation:
     * 1) Instant offline Chinese -> English lookup across 124,800+ entries.
     * 2) Gemini contextual 3-option natural English expressions.
     * Tap any option to insert directly into the chat box or listen with HD voice!
     */
    private fun showStuckChineseHelperDialog() {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 18, 36, 12)
        }
        val etQuery = EditText(activity).apply {
            hint = "輸入卡詞的中文（如：延期、報銷、可以幫我打包嗎）"
            setBackgroundResource(R.drawable.bg_eink_input)
        }
        root.addView(etQuery)

        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 10 }
        }
        val btnOffline = Button(activity, null, 0, R.style.EinkButton).apply {
            text = "📖 離線查辭典"
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnAiExpr = Button(activity, null, 0, R.style.EinkButtonPrimary).apply {
            text = "🤖 AI 給我 3 種道地說法"
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f).apply {
                marginStart = 8
            }
        }
        btnRow.addView(btnOffline)
        btnRow.addView(btnAiExpr)
        root.addView(btnRow)

        val resultContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 10 }
        }
        val scroll = ScrollView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                420
            ).apply { topMargin = 8 }
            addView(resultContainer)
        }
        root.addView(scroll)

        val dialog = AlertDialog.Builder(activity)
            .setTitle("🔍 卡詞救星（中文查道地英文）")
            .setView(root)
            .setNegativeButton("關閉", null)
            .create()

        fun insertIntoChat(english: String) {
            val current = b.etChatInput.text.toString().trim()
            val merged = if (current.isEmpty()) english else "$current $english"
            b.etChatInput.setText(merged)
            b.etChatInput.setSelection(merged.length)
            dialog.dismiss()
        }

        btnOffline.setOnClickListener {
            val q = etQuery.text.toString().trim()
            if (q.isEmpty()) {
                toast("請先輸入想查的中文")
                return@setOnClickListener
            }
            resultContainer.removeAllViews()
            val hits = app.db.searchEntries(q, limit = 10)
            if (hits.isEmpty()) {
                val tv = TextView(activity).apply {
                    text = "離線辭典找不到「$q」，建議點擊右側「🤖 AI 給我 3 種道地說法」！"
                    textSize = 14f
                }
                resultContainer.addView(tv)
                return@setOnClickListener
            }
            for (entry in hits.take(6)) {
                val itemBtn = Button(activity, null, 0, R.style.EinkButton).apply {
                    val def = entry.definition.lines().firstOrNull().orEmpty().take(42)
                    text = "${entry.word}  ${entry.phonetic}\n$def（點此插入對話框）"
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    textSize = 13f
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = 6 }
                    setOnClickListener { insertIntoChat(entry.word) }
                }
                resultContainer.addView(itemBtn)
            }
        }

        btnAiExpr.setOnClickListener {
            val q = etQuery.text.toString().trim()
            if (q.isEmpty()) {
                toast("請先輸入想表達的中文")
                return@setOnClickListener
            }
            if (!ensureGeminiKeyOrPrompt()) return@setOnClickListener
            resultContainer.removeAllViews()
            val tvLoading = TextView(activity).apply {
                text = "🤖 Gemini 正在為「$q」尋找最道地的英文說法…"
                textSize = 14f
            }
            resultContainer.addView(tvLoading)
            btnAiExpr.isEnabled = false
            scope.launch {
                try {
                    val (options, _) = withContext(Dispatchers.IO) {
                        GeminiClient.translateChineseStuckPhrase(
                            apiKey = app.prefs.geminiApiKey,
                            model = app.prefs.geminiModel,
                            chineseQuery = q,
                            scenarioTitle = currentScenario.title,
                            cefr = app.prefs.cefrLevel
                        )
                    }
                    resultContainer.removeAllViews()
                    for (opt in options) {
                        val row = LinearLayout(activity).apply {
                            orientation = LinearLayout.VERTICAL
                            setBackgroundResource(R.drawable.bg_eink_box)
                            setPadding(10, 8, 10, 8)
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply { topMargin = 6 }
                        }
                        val tv = TextView(activity).apply {
                            text = "[${opt.tone}] ${opt.english}\n${opt.note}"
                            setTextColor(activity.getColor(R.color.eink_black))
                            textSize = 14f
                        }
                        val actions = LinearLayout(activity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply { topMargin = 6 }
                        }
                        val bListen = Button(activity, null, 0, R.style.EinkButton).apply {
                            text = "🔊 聽發音"
                            minHeight = 32
                            textSize = 11f
                            setOnClickListener { onSpeak(opt.english, null) }
                        }
                        val bUse = Button(activity, null, 0, R.style.EinkButtonPrimary).apply {
                            text = "插入對話框"
                            minHeight = 32
                            textSize = 11f
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply { marginStart = 6 }
                            setOnClickListener { insertIntoChat(opt.english) }
                        }
                        actions.addView(bListen)
                        actions.addView(bUse)
                        row.addView(tv)
                        row.addView(actions)
                        resultContainer.addView(row)
                    }
                } catch (e: Exception) {
                    resultContainer.removeAllViews()
                    val tvErr = TextView(activity).apply {
                        text = e.message ?: "查詢失敗"
                        textSize = 14f
                    }
                    resultContainer.addView(tvErr)
                } finally {
                    btnAiExpr.isEnabled = true
                }
            }
        }

        dialog.show()
    }

    private fun showQuickWordPickerFromSentence(sentence: String) {
        val words = sentence
            .replace(Regex("[^a-zA-Z'\\s-]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 2 }
            .distinct()
        if (words.isEmpty()) return

        AlertDialog.Builder(activity)
            .setTitle("📖 點選句中單字即時查詞")
            .setItems(words.toTypedArray()) { _, which ->
                val picked = words[which]
                val entry = app.db.lookupBestMatch(picked)
                val msg = if (entry != null) {
                    "${entry.word}  ${entry.phonetic}\n\n${entry.definition}"
                } else {
                    "離線辭典未收錄「$picked」，可直接朗讀或加入今日目標字。"
                }
                AlertDialog.Builder(activity)
                    .setTitle(picked)
                    .setMessage(msg)
                    .setPositiveButton("🔊 發音") { _, _ -> onSpeak(picked, null) }
                    .setNeutralButton("🎯 加目標字") { _, _ ->
                        pinWordToDailyTargets(picked, entry?.definition?.lines()?.firstOrNull().orEmpty().take(36))
                    }
                    .setNegativeButton("⭐ 存生字本") { _, _ ->
                        saveSentenceToSrsCard(
                            word = entry?.word ?: picked,
                            meaning = entry?.definition ?: "來自 Toko 實戰對話"
                        )
                    }
                    .show()
            }
            .setNegativeButton("關閉", null)
            .show()
    }

    private fun saveSentenceToSrsCard(word: String, meaning: String) {
        val deckId = app.db.getBookmarkDeckId()
        app.db.addOrUpdateCard(
            VocabCard(
                deckId = deckId,
                word = word.trim(),
                phonetic = "",
                meaning = meaning.trim().ifBlank { "Toko AI 自然表達" },
                example = "",
                tags = "toko,plan_a"
            )
        )
        toast("⭐ 已存入「預設生字本」排入 SM-2 遺忘曲線複習！")
    }

    // ==================== 5B. PLAN A PHASE 3: FINAL 2-MIN TOKO REVIEW ====================

    private fun setupTokoReviewPanel() {
        b.btnTokoReviewGoChat.setOnClickListener { switchSubMode(SubMode.CHAT) }
        b.btnTokoReviewPlayNormal.setOnClickListener {
            tokoReviewItems.getOrNull(tokoReviewIdx)?.let { onSpeak(it.bestSentence, 0.95f) }
        }
        b.btnTokoReviewPlaySlow.setOnClickListener {
            tokoReviewItems.getOrNull(tokoReviewIdx)?.let { onSpeak(it.bestSentence, 0.72f) }
        }
        b.btnTokoReviewSaveCard.setOnClickListener {
            tokoReviewItems.getOrNull(tokoReviewIdx)?.let { item ->
                saveSentenceToSrsCard(
                    word = item.bestSentence,
                    meaning = "原句：${item.userOriginal}\n${item.explanation}"
                )
            }
        }
        b.btnTokoReviewRecord.setOnClickListener {
            toggleVoiceCapture(VoiceTarget.TOKO_REVIEW_SHADOW)
        }
        b.btnTokoReviewPrev.setOnClickListener { moveTokoReview(-1) }
        b.btnTokoReviewDoneNext.setOnClickListener {
            val item = tokoReviewItems.getOrNull(tokoReviewIdx) ?: return@setOnClickListener
            PlanASessionEngine.markCorrectionPracticed(app.prefs, item.id)
            tokoReviewSessionDoneIds.add(item.id)
            val xp = GamificationEngine.recordActivity(app.prefs, baseXp = 15)
            toast("✓ 已大聲唸完！（+$xp XP）")
            refreshHeader()
            if (tokoReviewIdx + 1 < tokoReviewItems.size) {
                tokoReviewIdx++
                renderTokoReviewCard()
            } else {
                renderTokoReviewCard()
            }
            checkTokoReviewCompletionBanner()
        }
        b.btnTokoReviewBackHome.setOnClickListener { switchSubMode(SubMode.HOME) }
    }

    private fun loadTokoReviewPanel() {
        val all = PlanASessionEngine.getProgress(app.prefs).corrections
        // Focus on the top 3 latest corrected sentences for the crisp 2-minute drill (expandable via Prev/Next)
        tokoReviewItems = all.take(5)
        if (tokoReviewIdx >= tokoReviewItems.size) tokoReviewIdx = 0

        if (tokoReviewItems.isEmpty()) {
            b.layoutTokoReviewEmpty.visibility = View.VISIBLE
            b.layoutTokoReviewCard.visibility = View.GONE
            b.layoutTokoReviewComplete.visibility = View.GONE
            return
        }

        b.layoutTokoReviewEmpty.visibility = View.GONE
        b.layoutTokoReviewCard.visibility = View.VISIBLE
        renderTokoReviewCard()
        checkTokoReviewCompletionBanner()
    }

    private fun renderTokoReviewCard() {
        if (tokoReviewItems.isEmpty()) return
        tokoReviewIdx = tokoReviewIdx.coerceIn(0, tokoReviewItems.lastIndex)
        val item = tokoReviewItems[tokoReviewIdx]
        val practicedBadge = if (item.practicedCount > 0 || item.id in tokoReviewSessionDoneIds) " ✓已唸過" else ""

        b.tvTokoReviewScenario.text = "第 ${tokoReviewIdx + 1} / ${tokoReviewItems.size} 句 ｜ 來自：${item.scenarioTitle}$practicedBadge"
        b.tvTokoReviewOriginal.text = "❌ 當時原句：${item.userOriginal.ifBlank { "(語音輸入)" }}"
        b.tvTokoReviewCorrected.text = "✅ ${item.bestSentence}"
        val detailLines = buildString {
            if (item.correctedEnglish.isNotBlank() && !item.correctedEnglish.equals(item.bestSentence, ignoreCase = true)) {
                append("文法修正：${item.correctedEnglish}\n")
            }
            if (item.explanation.isNotBlank()) {
                append("📝 教練重點：${item.explanation}")
            }
        }.trim()
        b.tvTokoReviewExplain.text = detailLines.ifBlank { "請先按「🔊 正常重播」聽真人語音，再大聲唸一次加深肌肉記憶！" }
        b.tvTokoReviewVoiceResult.visibility = View.GONE
    }

    private fun moveTokoReview(delta: Int) {
        if (tokoReviewItems.isEmpty()) return
        tokoReviewIdx = (tokoReviewIdx + delta + tokoReviewItems.size) % tokoReviewItems.size
        renderTokoReviewCard()
    }

    private fun checkTokoReviewCompletionBanner() {
        val p = PlanASessionEngine.getProgress(app.prefs)
        val targetCountToFinish = tokoReviewItems.size.coerceAtMost(2).coerceAtLeast(1)
        val doneCount = p.practicedCorrectionCount.coerceAtLeast(tokoReviewSessionDoneIds.size)
        if (doneCount >= targetCountToFinish && tokoReviewItems.isNotEmpty()) {
            if (!app.prefs.planACompletedToday) {
                app.prefs.planACompletedToday = true
                GamificationEngine.recordActivity(app.prefs, baseXp = 30, countTowardsGoal = 2)
                refreshHeader()
            }
            val st = GamificationEngine.getStatus(app.prefs)
            b.layoutTokoReviewComplete.visibility = View.VISIBLE
            b.tvTokoReviewCompleteSummary.text =
                "🏆 今日方案 A 實戰訓練完成！（+30 XP 完賽獎勵）\n\n" +
                "• 今日目標字達成：${p.usedTargetCount} / ${p.targets.size}\n" +
                "• Toko 修正句大聲跟讀：$doneCount 句\n" +
                "• 累積連勝：${st.streakDays} 天 ｜ 目前段位：${st.leagueName}"
        } else {
            b.layoutTokoReviewComplete.visibility = View.GONE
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
                "TOKO" -> switchSubMode(SubMode.TOKO_REVIEW)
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
                text = "目前沒有錯題紀錄！\n\n在「例句填空」、「文法重組」、「聽力跟讀」或「Toko 對話」的錯題與 AI 修正句都會自動收錄於此。"
                setTextColor(activity.getColor(R.color.eink_ink_secondary))
                textSize = 15f
                setPadding(16, 24, 16, 24)
            }
            b.containerMistakeList.addView(tv)
            return
        }

        for (m in list) {
            b.containerMistakeList.addView(buildMistakeCard(m))
        }
    }

    private fun buildMistakeCard(m: MistakeItem): View {
        val kindLabel = when (m.kind) {
            "TOKO" -> "Toko修正"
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
            text = "[$kindLabel ・ ${m.missCount} 次]  ${m.answer}"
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
