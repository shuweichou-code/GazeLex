package com.gazelex.eink.ui

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import com.gazelex.eink.GazeLexApp
import com.gazelex.eink.R
import com.gazelex.eink.ai.GeminiClient
import com.gazelex.eink.data.DictEntry
import com.gazelex.eink.data.SrsRating
import com.gazelex.eink.data.VocabCard
import com.gazelex.eink.databinding.ActivityMainBinding
import com.gazelex.eink.dict.ImportCoordinator
import com.gazelex.eink.dict.WordlistImporter
import com.gazelex.eink.epop.GamificationEngine
import com.gazelex.eink.srs.SrsEngine
import com.gazelex.eink.view.HandwritingView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar

class MainActivity : AppCompatActivity() {

    private enum class Tab { DICT, FLASHCARD, EPOP, QUIZ, HANDWRITING, LIBRARY }
    private enum class QuizMode { WORD_TO_MEANING, MEANING_TO_WORD, SPELLING }

    private lateinit var binding: ActivityMainBinding
    private lateinit var app: GazeLexApp
    private lateinit var epopController: EpopController
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())

    private var currentTab: Tab = Tab.DICT

    // Dictionary state
    private lateinit var dictAdapter: DictEntryAdapter
    private var allDictResults: List<DictEntry> = emptyList()
    private var dictPage = 0
    private val dictPageSize = 8
    private var searchDebounceRunnable: Runnable? = null

    // Flashcard state
    private var fcQueue: MutableList<VocabCard> = mutableListOf()
    private var fcCurrentCard: VocabCard? = null
    private var fcShowingBack = false
    private var fcFreeStudyMode = false

    // Quiz state
    private var quizMode: QuizMode = QuizMode.WORD_TO_MEANING
    private var quizPool: List<VocabCard> = emptyList()
    private var quizQuestions: List<VocabCard> = emptyList()
    private var quizIndex = 0
    private var quizCorrectCount = 0
    private var quizMissed: MutableList<VocabCard> = mutableListOf()
    private var quizAnswered = false
    private var quizChoiceOptions: List<VocabCard> = emptyList()

    // Handwriting practice state
    private var hwCards: List<VocabCard> = emptyList()
    private var hwIndex = 0
    private var hwStrokeIdx = 1 // 0=thin, 1=medium, 2=thick
    private val hwStrokeWidths = floatArrayOf(2.0f, 3.4f, 5.2f)
    private val hwStrokeLabels = arrayOf("筆粗:細", "筆粗:中", "筆粗:粗")

    // Library word browser paging (SQL OFFSET/LIMIT for fast browsing of 3,000+ word graded decks)
    private var libWords: List<VocabCard> = emptyList()
    private var libTotalWords = 0
    private var libPage = 0
    private val libPageSize = 10

    private var importJob: Job? = null

    // SAF File Pickers
    private val pickDictFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runBackgroundImport { progress ->
            ImportCoordinator.importDictionaryFile(this, app.db, uri, progress)
        }
    }

    private val pickStarDictFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) runBackgroundImport { progress ->
            ImportCoordinator.importStarDictFolder(this, app.db, uri, progress)
        }
    }

    private val pickWordlistFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runBackgroundImport { progress ->
            ImportCoordinator.importWordlistFile(this, app.db, uri, progress)
        }
    }

    private val exportCsvLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    val cards = withContext(Dispatchers.IO) {
                        val cardsInDeck = app.db.getCardsInDeck(app.prefs.activeDeckId, limit = 100_000)
                        contentResolver.openOutputStream(uri)?.use { out ->
                            WordlistImporter.exportCardsToCsv(cardsInDeck, out)
                        }
                        cardsInDeck.size
                    }
                    toast("已匯出 $cards 筆單字至 CSV")
                } catch (e: Exception) {
                    toast("匯出失敗：${e.message}")
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as GazeLexApp
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupTopBar()
        setupBottomNav()
        setupDictTab()
        setupFlashcardTab()
        setupQuizTab()
        setupHandwritingTab()
        setupLibraryTab()
        epopController = EpopController(
            activity = this,
            app = app,
            b = binding.tabEpop,
            scope = scope,
            onOpenGeminiSetup = { showGeminiSetupDialog() },
            onSwitchToFlashcards = { switchTab(Tab.FLASHCARD) },
            onSpeak = { text, rate -> speakText(text, rate) }
        )
        epopController.init()
        applyFontScaleUi()

        // Extract pre-indexed offline ECDICT + graded decks DB on first launch (<1s)
        scope.launch {
            if (!app.prefs.starterSeeded) {
                showBanner("首次啟動：正在初始化 12 萬詞條離線辭典與分級單字本…")
                withContext(Dispatchers.IO) {
                    app.db.seedStarterDataIfNeeded(app.prefs)
                }
                hideBanner()
            }
            epopController.refreshHeader()
            val initialWord = intent?.getStringExtra("lookup_word")
            if (!initialWord.isNullOrBlank()) {
                switchTab(Tab.DICT)
                binding.tabDict.etDictSearch.setText(initialWord)
                performDictSearch(initialWord, recordHistory = true)
            } else {
                switchTab(Tab.DICT)
                showDictHistoryOrSample()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val word = intent.getStringExtra("lookup_word")
        if (!word.isNullOrBlank()) {
            switchTab(Tab.DICT)
            binding.tabDict.etDictSearch.setText(word)
            performDictSearch(word, recordHistory = true)
        }
    }

    override fun onPause() {
        super.onPause()
        if (::epopController.isInitialized) epopController.onTabHidden()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::epopController.isInitialized) epopController.onDestroy()
        scope.cancel()
        searchDebounceRunnable?.let { handler.removeCallbacks(it) }
    }

    // ==================== PHYSICAL PAGE-TURN KEYS (HyRead Gaze) ====================

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val isNextKey = keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
            keyCode == KeyEvent.KEYCODE_PAGE_DOWN ||
            keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
        val isPrevKey = keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            keyCode == KeyEvent.KEYCODE_PAGE_UP ||
            keyCode == KeyEvent.KEYCODE_DPAD_LEFT

        if (!isNextKey && !isPrevKey) {
            return super.onKeyDown(keyCode, event)
        }

        // Let EditText handle cursor keys if focused
        val focused = currentFocus
        if (focused is EditText && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            return super.onKeyDown(keyCode, event)
        }

        when (currentTab) {
            Tab.DICT -> {
                if (isNextKey) moveDictPage(1) else moveDictPage(-1)
                return true
            }
            Tab.FLASHCARD -> {
                val card = fcCurrentCard ?: return true
                if (!fcShowingBack) {
                    if (isNextKey) revealFlashcardBack() else speakText(card.word)
                } else {
                    if (isNextKey) rateCurrentCard(SrsRating.GOOD) else rateCurrentCard(SrsRating.AGAIN)
                }
                return true
            }
            Tab.EPOP -> {
                if (::epopController.isInitialized && epopController.handlePhysicalKey(isNextKey)) {
                    return true
                }
            }
            Tab.HANDWRITING -> {
                if (hwCards.isEmpty()) return true
                if (isNextKey) {
                    if (binding.tabHandwriting.tvHwAnswerReveal.visibility != View.VISIBLE) {
                        revealHandwritingAnswer()
                    } else {
                        moveHandwritingCard(1)
                    }
                } else {
                    moveHandwritingCard(-1)
                }
                return true
            }
            Tab.LIBRARY -> {
                if (isNextKey) moveLibPage(1) else moveLibPage(-1)
                return true
            }
            Tab.QUIZ -> {
                if (quizAnswered && isNextKey) {
                    advanceQuiz()
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    // ==================== TOP BAR & NAVIGATION ====================

    private fun setupTopBar() {
        binding.btnFontScale.setOnClickListener {
            app.prefs.fontScaleIndex = (app.prefs.fontScaleIndex + 1) % 4
            applyFontScaleUi()
        }

        binding.btnRefreshEink.setOnClickListener {
            triggerEinkGhostingClear()
        }

        binding.btnSettings.setOnClickListener {
            showSettingsDialog()
        }
    }

    private fun triggerEinkGhostingClear() {
        binding.einkFlashOverlay.visibility = View.VISIBLE
        handler.postDelayed({
            binding.einkFlashOverlay.visibility = View.GONE
        }, 140L)
    }

    private fun applyFontScaleUi() {
        val labels = arrayOf("字體:小", "字體:中", "字體:大", "字體:特大")
        val idx = app.prefs.fontScaleIndex
        binding.btnFontScale.text = labels[idx]
        val m = app.prefs.fontScaleMultiplier

        if (::dictAdapter.isInitialized) {
            dictAdapter.fontScale = m
            dictAdapter.notifyDataSetChanged()
        }
        binding.tabFlashcard.tvFcWord.textSize = 34f * m
        binding.tabFlashcard.tvFcPhonetic.textSize = 18f * m
        binding.tabFlashcard.tvFcMeaning.textSize = 20f * m
        binding.tabFlashcard.tvFcExample.textSize = 16f * m
        binding.tabQuiz.tvQuizPrompt.textSize = 26f * m
        binding.tabHandwriting.tvHwMeaning.textSize = 18f * m
        binding.tabHandwriting.tvHwAnswerReveal.textSize = 26f * m
    }

    private fun setupBottomNav() {
        binding.navDict.setOnClickListener { switchTab(Tab.DICT) }
        binding.navFlashcard.setOnClickListener { switchTab(Tab.FLASHCARD) }
        binding.navEpop.setOnClickListener { switchTab(Tab.EPOP) }
        binding.navQuiz.setOnClickListener { switchTab(Tab.QUIZ) }
        binding.navHandwriting.setOnClickListener { switchTab(Tab.HANDWRITING) }
        binding.navLibrary.setOnClickListener { switchTab(Tab.LIBRARY) }
    }

    private fun switchTab(tab: Tab) {
        val prevTab = currentTab
        if (prevTab == Tab.EPOP && tab != Tab.EPOP && ::epopController.isInitialized) {
            epopController.onTabHidden()
        }
        currentTab = tab
        binding.tabDict.root.visibility = if (tab == Tab.DICT) View.VISIBLE else View.GONE
        binding.tabFlashcard.root.visibility = if (tab == Tab.FLASHCARD) View.VISIBLE else View.GONE
        binding.tabEpop.root.visibility = if (tab == Tab.EPOP) View.VISIBLE else View.GONE
        binding.tabQuiz.root.visibility = if (tab == Tab.QUIZ) View.VISIBLE else View.GONE
        binding.tabHandwriting.root.visibility = if (tab == Tab.HANDWRITING) View.VISIBLE else View.GONE
        binding.tabLibrary.root.visibility = if (tab == Tab.LIBRARY) View.VISIBLE else View.GONE

        binding.navDict.isSelected = (tab == Tab.DICT)
        binding.navFlashcard.isSelected = (tab == Tab.FLASHCARD)
        binding.navEpop.isSelected = (tab == Tab.EPOP)
        binding.navQuiz.isSelected = (tab == Tab.QUIZ)
        binding.navHandwriting.isSelected = (tab == Tab.HANDWRITING)
        binding.navLibrary.isSelected = (tab == Tab.LIBRARY)

        when (tab) {
            Tab.DICT -> {
                if (binding.tabDict.etDictSearch.text.isNullOrBlank()) showDictHistoryOrSample()
            }
            Tab.FLASHCARD -> loadFlashcardQueue(resetFreeStudy = false)
            Tab.EPOP -> if (::epopController.isInitialized) epopController.onTabShown()
            Tab.QUIZ -> if (quizQuestions.isEmpty()) startNewQuiz()
            Tab.HANDWRITING -> loadHandwritingDeck()
            Tab.LIBRARY -> refreshLibraryTab()
        }
    }

    // ==================== TAB 1: DICTIONARY ====================

    private fun setupDictTab() {
        val t = binding.tabDict
        dictAdapter = DictEntryAdapter(
            isSavedChecker = { word -> app.db.isWordSavedInBookmarks(word) },
            onSpeak = { entry -> speakText(entry.word) },
            onSave = { entry -> saveDictEntryToBookmarkDeck(entry) },
            onAiExplain = { entry -> showWordAiDeepDiveDialog(entry.word, entry.definition) },
            onSelectHistoryWord = { word ->
                t.etDictSearch.setText(word)
                t.etDictSearch.setSelection(word.length)
                performDictSearch(word, recordHistory = true)
            }
        )
        t.rvDictResults.layoutManager = LinearLayoutManager(this)
        t.rvDictResults.itemAnimator = null // Disable RecyclerView animations for E-Ink!
        t.rvDictResults.adapter = dictAdapter

        t.etDictSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString().orEmpty().trim()
                searchDebounceRunnable?.let { handler.removeCallbacks(it) }
                val r = Runnable {
                    if (query.isEmpty()) showDictHistoryOrSample()
                    else performDictSearch(query, recordHistory = false)
                }
                searchDebounceRunnable = r
                handler.postDelayed(r, 180L)
            }
        })

        t.etDictSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                val q = t.etDictSearch.text.toString().trim()
                if (q.isNotEmpty()) performDictSearch(q, recordHistory = true)
                true
            } else false
        }

        t.btnDictSearch.setOnClickListener {
            val q = t.etDictSearch.text.toString().trim()
            if (q.isNotEmpty()) performDictSearch(q, recordHistory = true)
            else showDictHistoryOrSample()
        }

        t.btnDictClear.setOnClickListener {
            t.etDictSearch.setText("")
            showDictHistoryOrSample()
        }

        t.btnClearHistory.setOnClickListener {
            app.db.clearLookupHistory()
            showDictHistoryOrSample()
        }

        t.btnDictPrevPage.setOnClickListener { moveDictPage(-1) }
        t.btnDictNextPage.setOnClickListener { moveDictPage(1) }
    }

    private fun performDictSearch(query: String, recordHistory: Boolean) {
        val t = binding.tabDict
        scope.launch {
            val entries = withContext(Dispatchers.IO) {
                if (recordHistory) app.db.recordLookup(query)
                app.db.searchEntries(query, limit = 80)
            }
            allDictResults = entries
            dictPage = 0
            t.btnClearHistory.visibility = View.GONE
            if (entries.isEmpty()) {
                t.tvDictStatus.text = "找不到「$query」的離線辭典釋義（可至「字庫」匯入更多辭典）"
                dictAdapter.submitEntries(emptyList())
                t.layoutDictPaging.visibility = View.GONE
            } else {
                t.tvDictStatus.text = "找到 ${entries.size} 筆結果（關鍵字：$query）"
                renderDictPage()
            }
        }
    }

    private fun showDictHistoryOrSample() {
        val t = binding.tabDict
        scope.launch {
            val history = withContext(Dispatchers.IO) { app.db.getRecentLookups(24) }
            if (history.isNotEmpty()) {
                allDictResults = emptyList()
                t.tvDictStatus.text = "最近查字紀錄（點擊可再次查詢）"
                t.btnClearHistory.visibility = View.VISIBLE
                t.layoutDictPaging.visibility = View.GONE
                dictAdapter.submitHistory(history.map { it.word })
            } else {
                val sample = withContext(Dispatchers.IO) { app.db.searchEntries("a", limit = 16) }
                allDictResults = sample
                dictPage = 0
                t.tvDictStatus.text = "離線辭典已就緒（輸入單字即時查詢，或在其他閱讀 App 選字點「墨詞典查字」）"
                t.btnClearHistory.visibility = View.GONE
                renderDictPage()
            }
        }
    }

    private fun renderDictPage() {
        val t = binding.tabDict
        val totalPages = ((allDictResults.size + dictPageSize - 1) / dictPageSize).coerceAtLeast(1)
        dictPage = dictPage.coerceIn(0, totalPages - 1)
        val from = dictPage * dictPageSize
        val to = (from + dictPageSize).coerceAtMost(allDictResults.size)
        val slice = if (from < to) allDictResults.subList(from, to) else emptyList()
        dictAdapter.submitEntries(slice)
        t.rvDictResults.scrollToPosition(0)
        t.layoutDictPaging.visibility = if (totalPages > 1) View.VISIBLE else View.GONE
        t.tvDictPageInfo.text = "${dictPage + 1} / $totalPages"
        t.btnDictPrevPage.isEnabled = dictPage > 0
        t.btnDictNextPage.isEnabled = dictPage < totalPages - 1
    }

    private fun moveDictPage(delta: Int) {
        if (allDictResults.isEmpty()) return
        val totalPages = ((allDictResults.size + dictPageSize - 1) / dictPageSize).coerceAtLeast(1)
        val next = (dictPage + delta).coerceIn(0, totalPages - 1)
        if (next != dictPage) {
            dictPage = next
            renderDictPage()
        }
    }

    private fun saveDictEntryToBookmarkDeck(entry: DictEntry) {
        val deckId = app.db.getBookmarkDeckId()
        app.db.addOrUpdateCard(
            VocabCard(
                deckId = deckId,
                word = entry.word,
                phonetic = entry.phonetic,
                meaning = entry.definition,
                example = entry.example,
                tags = entry.dictName
            )
        )
        app.db.recordLookup(entry.word)
        toast("已加入「${entry.word}」至預設生字本")
    }

    // ==================== TAB 2: SRS FLASHCARDS ====================

    private fun setupFlashcardTab() {
        val t = binding.tabFlashcard

        t.btnFcDeckPicker.setOnClickListener { showDeckPickerDialog { loadFlashcardQueue(resetFreeStudy = true) } }
        t.btnFcSpeak.setOnClickListener { fcCurrentCard?.let { speakText(it.word) } }

        t.btnFcToggleScratch.setOnClickListener {
            val show = t.layoutFcScratchContainer.visibility != View.VISIBLE
            t.layoutFcScratchContainer.visibility = if (show) View.VISIBLE else View.GONE
            t.fcHandwritingView.stylusOnlyMode = app.prefs.stylusOnlyMode
            t.btnFcToggleScratch.isSelected = show
        }
        t.btnFcScratchUndo.setOnClickListener { t.fcHandwritingView.undo() }
        t.btnFcScratchClear.setOnClickListener { t.fcHandwritingView.clear() }

        t.layoutFcCardBox.setOnClickListener {
            if (fcCurrentCard != null && !fcShowingBack && t.layoutFcScratchContainer.visibility != View.VISIBLE) {
                revealFlashcardBack()
            }
        }
        t.btnFcFlip.setOnClickListener { revealFlashcardBack() }

        t.btnRateAgain.setOnClickListener { rateCurrentCard(SrsRating.AGAIN) }
        t.btnRateHard.setOnClickListener { rateCurrentCard(SrsRating.HARD) }
        t.btnRateGood.setOnClickListener { rateCurrentCard(SrsRating.GOOD) }
        t.btnRateEasy.setOnClickListener { rateCurrentCard(SrsRating.EASY) }

        t.btnFcFreeStudy.setOnClickListener {
            fcFreeStudyMode = true
            loadFlashcardQueue(resetFreeStudy = false)
        }

        t.btnFcAiExplain.setOnClickListener {
            val card = fcCurrentCard ?: return@setOnClickListener
            loadFlashcardAiExplain(card)
        }
    }

    private fun loadFlashcardQueue(resetFreeStudy: Boolean) {
        if (resetFreeStudy) fcFreeStudyMode = false
        val t = binding.tabFlashcard
        val deckId = ensureActiveDeckId()
        val decks = app.db.listDecks()
        val activeDeck = decks.firstOrNull { it.id == deckId }
        t.btnFcDeckPicker.text = "${activeDeck?.name ?: "單字本"} ▾"

        val now = System.currentTimeMillis()
        val (studyQueue, reviewCount) = app.db.getStudyQueue(
            deckId = deckId,
            nowMillis = now,
            newCardLimit = app.prefs.dailyNewCardLimit
        )
        val reviewedToday = app.db.getReviewedTodayCount(startOfTodayMillis())

        fcQueue = if (studyQueue.isNotEmpty() && !fcFreeStudyMode) {
            studyQueue.toMutableList()
        } else if (fcFreeStudyMode) {
            app.db.getRandomCardsForQuiz(deckId, limit = 30).toMutableList()
        } else {
            mutableListOf()
        }

        val newInQueue = (studyQueue.size - reviewCount).coerceAtLeast(0)
        val dueLabel = if (fcFreeStudyMode) {
            "自由練習 ${fcQueue.size}"
        } else {
            "複習 $reviewCount + 新字 $newInQueue"
        }
        t.tvFcStats.text = "$dueLabel ・ 今日 $reviewedToday"

        showNextFlashcard()
    }

    private fun showNextFlashcard() {
        val t = binding.tabFlashcard
        t.fcHandwritingView.clear()
        val next = fcQueue.firstOrNull()
        fcCurrentCard = next
        fcShowingBack = false

        if (next == null) {
            t.scrollFcCard.visibility = View.GONE
            t.btnFcFlip.visibility = View.GONE
            t.layoutFcRatings.visibility = View.GONE
            t.layoutFcDone.visibility = View.VISIBLE
            val totalInDeck = app.db.getCardsInDeck(app.prefs.activeDeckId, limit = 1).size
            if (totalInDeck == 0) {
                t.tvFcDoneTitle.text = "此單字本目前沒有單字"
                t.tvFcDoneSubtitle.text = "請在「辭典」查字後點擊加入生字本，或到「字庫」匯入 CSV / Anki 字表。"
                t.btnFcFreeStudy.visibility = View.GONE
            } else {
                t.tvFcDoneTitle.text = "今日待複習單字已全部完成！"
                t.tvFcDoneSubtitle.text = "做得很好！可點擊下方「自由複習全部單字」繼續加強記憶。"
                t.btnFcFreeStudy.visibility = View.VISIBLE
            }
            return
        }

        t.layoutFcDone.visibility = View.GONE
        t.scrollFcCard.visibility = View.VISIBLE
        t.layoutFcAnswer.visibility = View.GONE
        t.btnFcFlip.visibility = View.VISIBLE
        t.layoutFcRatings.visibility = View.GONE
        t.scrollFcCard.scrollTo(0, 0)

        val statusLabel = if (next.repetitions == 0) "新單字" else "已複習 ${next.repetitions} 次 ・ 間隔 ${next.intervalDays} 天"
        t.tvFcCardMeta.text = "剩餘 ${fcQueue.size} 張 ｜ $statusLabel"
        t.tvFcWord.text = next.word
        if (next.phonetic.isNotBlank()) {
            t.tvFcPhonetic.visibility = View.VISIBLE
            t.tvFcPhonetic.text = next.phonetic
        } else {
            t.tvFcPhonetic.visibility = View.GONE
        }

        t.tvFcMeaning.text = next.meaning
        if (next.example.isNotBlank()) {
            t.tvFcExample.visibility = View.VISIBLE
            t.tvFcExample.text = "例：${next.example}"
        } else {
            t.tvFcExample.visibility = View.GONE
        }
        val extra = listOfNotNull(
            next.note.takeIf { it.isNotBlank() }?.let { "筆記：$it" },
            next.tags.takeIf { it.isNotBlank() }?.let { "標籤：$it" }
        ).joinToString("　")
        if (extra.isNotBlank()) {
            t.tvFcNote.visibility = View.VISIBLE
            t.tvFcNote.text = extra
        } else {
            t.tvFcNote.visibility = View.GONE
        }

        val cachedAi = app.db.getAiCache("word_${next.word}")
        if (cachedAi != null) {
            t.tvFcAiBox.visibility = View.VISIBLE
            t.tvFcAiBox.text = cachedAi
            t.btnFcAiExplain.text = "🤖 重新生成 AI 記憶法"
        } else {
            t.tvFcAiBox.visibility = View.GONE
            t.tvFcAiBox.text = ""
            t.btnFcAiExplain.text = "🤖 Gemini AI 記憶法與例句"
        }

        if (app.prefs.autoSpeakOnCard) {
            speakText(next.word)
        }
    }

    private fun loadFlashcardAiExplain(card: VocabCard) {
        if (!app.prefs.hasGeminiKey()) {
            showGeminiSetupDialog()
            return
        }
        val t = binding.tabFlashcard
        t.btnFcAiExplain.isEnabled = false
        t.tvFcAiBox.visibility = View.VISIBLE
        t.tvFcAiBox.text = "🤖 Gemini 正在生成「${card.word}」的記憶法與例句…"
        scope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    val ai = GeminiClient.explainWordDeepDive(
                        apiKey = app.prefs.geminiApiKey,
                        model = app.prefs.geminiModel,
                        word = card.word,
                        baseMeaning = card.meaning.lines().first(),
                        cefr = app.prefs.cefrLevel
                    )
                    val formatted = "【Gemini AI 詳解（${ai.modelUsed}）】\n${ai.text}"
                    app.db.putAiCache("word_${card.word}", formatted)
                    formatted
                }
                t.tvFcAiBox.text = res
                t.btnFcAiExplain.text = "🤖 重新生成 AI 記憶法"
            } catch (e: Exception) {
                t.tvFcAiBox.text = "無法連線至 Gemini：${e.message}"
            } finally {
                t.btnFcAiExplain.isEnabled = true
            }
        }
    }

    private fun revealFlashcardBack() {
        val card = fcCurrentCard ?: return
        val t = binding.tabFlashcard
        fcShowingBack = true
        t.layoutFcAnswer.visibility = View.VISIBLE
        t.btnFcFlip.visibility = View.GONE
        t.layoutFcRatings.visibility = View.VISIBLE

        val previews = SrsEngine.previewLabels(card)
        t.btnRateAgain.text = "重來\n${previews[SrsRating.AGAIN]}"
        t.btnRateHard.text = "困難\n${previews[SrsRating.HARD]}"
        t.btnRateGood.text = "記得\n${previews[SrsRating.GOOD]}"
        t.btnRateEasy.text = "簡單\n${previews[SrsRating.EASY]}"
    }

    private fun rateCurrentCard(rating: SrsRating) {
        val card = fcCurrentCard ?: return
        val updated = SrsEngine.applyReview(card, rating)
        app.db.updateCardSrs(updated)

        if (fcQueue.isNotEmpty()) fcQueue.removeAt(0)
        // If rated AGAIN, put back a few cards later in the current session AND log to Mistake Notebook
        if (rating == SrsRating.AGAIN) {
            val insertPos = minOf(3, fcQueue.size)
            fcQueue.add(insertPos, updated)
            app.db.recordMistake(
                kind = "VOCAB",
                itemKey = card.word,
                prompt = card.meaning.lines().first(),
                answer = card.word,
                explanation = "${card.word} ${card.phonetic}\n${card.meaning}"
            )
        } else {
            GamificationEngine.recordActivity(app.prefs, baseXp = 10)
        }

        val reviewedToday = app.db.getReviewedTodayCount(startOfTodayMillis())
        val label = if (fcFreeStudyMode) "自由複習 ${fcQueue.size}" else "待複習 ${fcQueue.size}"
        binding.tabFlashcard.tvFcStats.text = "$label ・ 今日 $reviewedToday"

        showNextFlashcard()
    }

    // ==================== TAB 3: QUIZ MODE ====================

    private fun setupQuizTab() {
        val t = binding.tabQuiz
        val choiceBtns = listOf(t.btnChoice0, t.btnChoice1, t.btnChoice2, t.btnChoice3)

        t.btnQuizModeWordToMeaning.setOnClickListener {
            quizMode = QuizMode.WORD_TO_MEANING
            startNewQuiz()
        }
        t.btnQuizModeMeaningToWord.setOnClickListener {
            quizMode = QuizMode.MEANING_TO_WORD
            startNewQuiz()
        }
        t.btnQuizModeSpell.setOnClickListener {
            quizMode = QuizMode.SPELLING
            startNewQuiz()
        }

        t.btnQuizRestart.setOnClickListener { startNewQuiz() }
        t.btnQuizAgain.setOnClickListener { startNewQuiz() }

        t.btnQuizSpeak.setOnClickListener {
            quizQuestions.getOrNull(quizIndex)?.let { speakText(it.word) }
        }

        choiceBtns.forEachIndexed { idx, btn ->
            btn.setOnClickListener { onQuizChoiceClicked(idx) }
        }

        t.btnQuizSpellHint.setOnClickListener {
            val q = quizQuestions.getOrNull(quizIndex) ?: return@setOnClickListener
            val w = q.word
            val hint = if (w.length <= 2) w.take(1) + "_" else "${w.first()}${"_".repeat((w.length - 2).coerceAtMost(10))}${w.last()}（共 ${w.length} 字）"
            t.tvQuizSubPrompt.visibility = View.VISIBLE
            t.tvQuizSubPrompt.text = "提示：$hint"
        }

        t.btnQuizSpellCheck.setOnClickListener { checkSpellingAnswer() }
        t.etQuizSpellInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                checkSpellingAnswer()
                true
            } else false
        }

        t.btnQuizNext.setOnClickListener { advanceQuiz() }

        t.btnQuizQueueMissed.setOnClickListener {
            quizMissed.forEach { app.db.resetCardDueNow(it.id) }
            toast("已將 ${quizMissed.size} 個錯題排入今日單字機複習")
            switchTab(Tab.FLASHCARD)
        }
    }

    private fun startNewQuiz() {
        val t = binding.tabQuiz
        t.btnQuizModeWordToMeaning.isSelected = (quizMode == QuizMode.WORD_TO_MEANING)
        t.btnQuizModeMeaningToWord.isSelected = (quizMode == QuizMode.MEANING_TO_WORD)
        t.btnQuizModeSpell.isSelected = (quizMode == QuizMode.SPELLING)

        val deckId = ensureActiveDeckId()
        var cards = app.db.getRandomCardsForQuiz(deckId, limit = 40)
        if (cards.size < 4) {
            // Fall back to Lv.1 deck if active deck (e.g. empty 預設生字本) has < 4 words
            val fallbackDeck = app.db.listDecks().firstOrNull { it.cardCount >= 4 }
            if (fallbackDeck != null) {
                cards = app.db.getRandomCardsForQuiz(fallbackDeck.id, limit = 40)
            }
        }

        quizPool = cards
        quizQuestions = cards.shuffled().take(10)
        quizIndex = 0
        quizCorrectCount = 0
        quizMissed.clear()
        quizAnswered = false

        if (quizQuestions.isEmpty()) {
            t.scrollQuizActive.visibility = View.GONE
            t.layoutQuizSummary.visibility = View.VISIBLE
            t.tvQuizScoreTitle.text = "尚未有可測驗的單字"
            t.tvQuizMissedList.text = "請先在「辭典」加入生字，或到「字庫」匯入單字表 / Anki 牌組。"
            t.btnQuizQueueMissed.visibility = View.GONE
            return
        }

        t.layoutQuizSummary.visibility = View.GONE
        t.scrollQuizActive.visibility = View.VISIBLE
        renderQuizQuestion()
    }

    private fun renderQuizQuestion() {
        val t = binding.tabQuiz
        val current = quizQuestions.getOrNull(quizIndex)
        if (current == null) {
            showQuizSummary()
            return
        }

        quizAnswered = false
        t.tvQuizProgress.text = "題目 ${quizIndex + 1} / ${quizQuestions.size} ・ 答對 $quizCorrectCount"
        t.tvQuizFeedback.visibility = View.GONE
        t.btnQuizNext.visibility = View.GONE

        when (quizMode) {
            QuizMode.WORD_TO_MEANING -> {
                t.tvQuizPromptLabel.text = "請選出正確釋義"
                t.tvQuizPrompt.text = current.word
                t.tvQuizSubPrompt.text = current.phonetic
                t.tvQuizSubPrompt.visibility = if (current.phonetic.isNotBlank()) View.VISIBLE else View.GONE
                t.btnQuizSpeak.visibility = View.VISIBLE
                t.layoutQuizChoices.visibility = View.VISIBLE
                t.layoutQuizSpelling.visibility = View.GONE
                populateChoiceButtons(current, showMeaningOnButton = true)
            }

            QuizMode.MEANING_TO_WORD -> {
                t.tvQuizPromptLabel.text = "請選出對應的單字"
                t.tvQuizPrompt.text = current.meaning
                t.tvQuizSubPrompt.visibility = View.GONE
                t.btnQuizSpeak.visibility = View.GONE
                t.layoutQuizChoices.visibility = View.VISIBLE
                t.layoutQuizSpelling.visibility = View.GONE
                populateChoiceButtons(current, showMeaningOnButton = false)
            }

            QuizMode.SPELLING -> {
                t.tvQuizPromptLabel.text = "聽發音或看釋義拼出單字"
                t.tvQuizPrompt.text = current.meaning
                t.tvQuizSubPrompt.text = ""
                t.tvQuizSubPrompt.visibility = View.GONE
                t.btnQuizSpeak.visibility = View.VISIBLE
                t.layoutQuizChoices.visibility = View.GONE
                t.layoutQuizSpelling.visibility = View.VISIBLE
                t.etQuizSpellInput.setText("")
                t.etQuizSpellInput.isEnabled = true
                t.btnQuizSpellCheck.isEnabled = true
                if (app.prefs.autoSpeakOnCard) speakText(current.word)
            }
        }
    }

    private fun populateChoiceButtons(correct: VocabCard, showMeaningOnButton: Boolean) {
        val t = binding.tabQuiz
        val distractors = quizPool.filter { it.id != correct.id && it.word != correct.word }.shuffled().take(3)
        quizChoiceOptions = (listOf(correct) + distractors).shuffled()

        val btns = listOf(t.btnChoice0, t.btnChoice1, t.btnChoice2, t.btnChoice3)
        val prefixes = arrayOf("A. ", "B. ", "C. ", "D. ")
        btns.forEachIndexed { idx, btn ->
            val opt = quizChoiceOptions.getOrNull(idx)
            if (opt == null) {
                btn.visibility = View.GONE
            } else {
                btn.visibility = View.VISIBLE
                btn.isEnabled = true
                btn.isSelected = false
                val label = if (showMeaningOnButton) opt.meaning else opt.word
                btn.text = prefixes[idx] + label.lines().first().take(70)
            }
        }
    }

    private fun onQuizChoiceClicked(idx: Int) {
        if (quizAnswered) return
        val current = quizQuestions.getOrNull(quizIndex) ?: return
        val chosen = quizChoiceOptions.getOrNull(idx) ?: return
        quizAnswered = true

        val t = binding.tabQuiz
        val btns = listOf(t.btnChoice0, t.btnChoice1, t.btnChoice2, t.btnChoice3)
        btns.forEachIndexed { i, btn ->
            btn.isEnabled = false
            if (quizChoiceOptions.getOrNull(i)?.id == current.id) {
                btn.isSelected = true
            }
        }

        val isCorrect = chosen.id == current.id
        if (isCorrect) {
            quizCorrectCount++
            val xp = GamificationEngine.recordActivity(app.prefs, baseXp = 10)
            t.tvQuizFeedback.text = "✓ 答對了！（+$xp XP）${current.word} — ${current.meaning}"
        } else {
            quizMissed.add(current)
            app.db.recordMistake(
                kind = "VOCAB",
                itemKey = current.word,
                prompt = current.meaning.lines().first(),
                answer = current.word,
                explanation = "${current.word} ${current.phonetic}\n${current.meaning}"
            )
            t.tvQuizFeedback.text = "✕ 答錯了！正解：${current.word}（已收入錯題筆記）\n釋義：${current.meaning}"
        }
        t.tvQuizFeedback.visibility = View.VISIBLE
        t.btnQuizNext.visibility = View.VISIBLE
        t.btnQuizNext.text = if (quizIndex == quizQuestions.lastIndex) "查看測驗結果" else "下一題 ▶"
    }

    private fun checkSpellingAnswer() {
        if (quizAnswered) return
        val current = quizQuestions.getOrNull(quizIndex) ?: return
        val t = binding.tabQuiz
        val typed = t.etQuizSpellInput.text.toString().trim()
        quizAnswered = true
        t.etQuizSpellInput.isEnabled = false
        t.btnQuizSpellCheck.isEnabled = false

        val isCorrect = typed.equals(current.word.trim(), ignoreCase = true)
        if (isCorrect) {
            quizCorrectCount++
            val xp = GamificationEngine.recordActivity(app.prefs, baseXp = 15)
            t.tvQuizFeedback.text = "✓ 拼字完全正確！（+$xp XP）${current.word}"
        } else {
            quizMissed.add(current)
            app.db.recordMistake(
                kind = "VOCAB",
                itemKey = current.word,
                prompt = current.meaning.lines().first(),
                answer = current.word,
                explanation = "${current.word} ${current.phonetic}\n${current.meaning}"
            )
            t.tvQuizFeedback.text = "✕ 拼字有誤（你輸入：${typed.ifEmpty { "空白" }}，已收入錯題筆記）\n正確拼法：${current.word} ${current.phonetic}"
        }
        t.tvQuizFeedback.visibility = View.VISIBLE
        t.btnQuizNext.visibility = View.VISIBLE
        t.btnQuizNext.text = if (quizIndex == quizQuestions.lastIndex) "查看測驗結果" else "下一題 ▶"
    }

    private fun advanceQuiz() {
        quizIndex++
        renderQuizQuestion()
    }

    private fun showQuizSummary() {
        val t = binding.tabQuiz
        t.scrollQuizActive.visibility = View.GONE
        t.layoutQuizSummary.visibility = View.VISIBLE

        val total = quizQuestions.size.coerceAtLeast(1)
        val pct = (quizCorrectCount * 100) / total
        t.tvQuizScoreTitle.text = "測驗完成：$quizCorrectCount / $total（$pct%）"

        if (quizMissed.isEmpty()) {
            t.tvQuizMissedList.text = "全部答對！太棒了！"
            t.btnQuizQueueMissed.visibility = View.GONE
        } else {
            t.tvQuizMissedList.text = "錯題清單：\n\n" + quizMissed.joinToString("\n\n") { c ->
                "• ${c.word} ${c.phonetic}\n  ${c.meaning}"
            }
            t.btnQuizQueueMissed.visibility = View.VISIBLE
        }
    }

    // ==================== TAB 4: HANDWRITING SCRATCHPAD ====================

    private fun setupHandwritingTab() {
        val t = binding.tabHandwriting

        t.hwCanvas.stylusOnlyMode = app.prefs.stylusOnlyMode
        t.btnHwStylusOnly.text = if (app.prefs.stylusOnlyMode) "僅筆:開" else "僅筆:關"
        t.btnHwStylusOnly.isSelected = app.prefs.stylusOnlyMode

        t.btnHwSpeak.setOnClickListener {
            hwCards.getOrNull(hwIndex)?.let { speakText(it.word) }
        }

        t.btnHwGrid.setOnClickListener {
            val next = when (t.hwCanvas.guideMode) {
                HandwritingView.GuideMode.ENGLISH_LINES -> HandwritingView.GuideMode.KANJI_GRID
                HandwritingView.GuideMode.KANJI_GRID -> HandwritingView.GuideMode.BLANK
                HandwritingView.GuideMode.BLANK -> HandwritingView.GuideMode.ENGLISH_LINES
            }
            t.hwCanvas.guideMode = next
            t.btnHwGrid.text = when (next) {
                HandwritingView.GuideMode.ENGLISH_LINES -> "英文線"
                HandwritingView.GuideMode.KANJI_GRID -> "田字格"
                HandwritingView.GuideMode.BLANK -> "空白"
            }
        }

        t.btnHwStroke.setOnClickListener {
            hwStrokeIdx = (hwStrokeIdx + 1) % hwStrokeWidths.size
            t.hwCanvas.strokeWidthDp = hwStrokeWidths[hwStrokeIdx]
            t.btnHwStroke.text = hwStrokeLabels[hwStrokeIdx]
        }

        t.btnHwStylusOnly.setOnClickListener {
            val enabled = !app.prefs.stylusOnlyMode
            app.prefs.stylusOnlyMode = enabled
            t.hwCanvas.stylusOnlyMode = enabled
            binding.tabFlashcard.fcHandwritingView.stylusOnlyMode = enabled
            t.btnHwStylusOnly.text = if (enabled) "僅筆:開" else "僅筆:關"
            t.btnHwStylusOnly.isSelected = enabled
            toast(if (enabled) "已開啟防掌觸（僅接受手寫筆輸入）" else "已關閉防掌觸（手指與手寫筆皆可書寫）")
        }

        t.btnHwUndo.setOnClickListener { t.hwCanvas.undo() }
        t.btnHwClear.setOnClickListener { t.hwCanvas.clear() }
        t.btnHwReveal.setOnClickListener { revealHandwritingAnswer() }
        t.btnHwPrev.setOnClickListener { moveHandwritingCard(-1) }
        t.btnHwNext.setOnClickListener { moveHandwritingCard(1) }

        t.btnHwNeedPractice.setOnClickListener {
            val c = hwCards.getOrNull(hwIndex)
            if (c != null) {
                app.db.resetCardDueNow(c.id)
                toast("已將「${c.word}」標記為需加強複習")
            }
            moveHandwritingCard(1)
        }
    }

    private fun loadHandwritingDeck() {
        val deckId = ensureActiveDeckId()
        val (queue, _) = app.db.getStudyQueue(deckId, newCardLimit = app.prefs.dailyNewCardLimit)
        hwCards = if (queue.isNotEmpty()) queue else app.db.getRandomCardsForQuiz(deckId, limit = 25)
        hwIndex = 0
        renderHandwritingCard()
    }

    private fun renderHandwritingCard() {
        val t = binding.tabHandwriting
        t.hwCanvas.clear()
        t.tvHwAnswerReveal.visibility = View.GONE
        t.btnHwReveal.text = "核對答案"

        val c = hwCards.getOrNull(hwIndex)
        if (c == null) {
            t.tvHwProgress.text = "手寫默寫區（自由塗鴉模式）"
            t.tvHwMeaning.text = "目前單字本沒有單字，可直接於下方手寫練習，或先至辭典收藏單字。"
            return
        }

        t.tvHwProgress.text = "手寫默寫 ${hwIndex + 1} / ${hwCards.size}"
        t.tvHwMeaning.text = c.meaning
        t.tvHwAnswerReveal.text = if (c.phonetic.isNotBlank()) "${c.word}  ${c.phonetic}" else c.word

        // Auto-select Kanji grid for Japanese/Chinese words, English ruled lines for Latin words
        val hasCjk = c.word.any { it.code in 0x3040..0x9FFF }
        val suggested = if (hasCjk) HandwritingView.GuideMode.KANJI_GRID else HandwritingView.GuideMode.ENGLISH_LINES
        t.hwCanvas.guideMode = suggested
        t.btnHwGrid.text = if (hasCjk) "田字格" else "英文線"
    }

    private fun revealHandwritingAnswer() {
        if (hwCards.isEmpty()) return
        val t = binding.tabHandwriting
        t.tvHwAnswerReveal.visibility = View.VISIBLE
        t.btnHwReveal.text = "已顯示答案"
    }

    private fun moveHandwritingCard(delta: Int) {
        if (hwCards.isEmpty()) return
        hwIndex = (hwIndex + delta + hwCards.size) % hwCards.size
        renderHandwritingCard()
    }

    // ==================== TAB 5: LIBRARY & IMPORTS ====================

    private fun setupLibraryTab() {
        val t = binding.tabLibrary

        t.btnImportDictFile.setOnClickListener {
            pickDictFile.launch(arrayOf("*/*"))
        }
        t.btnImportStarDictFolder.setOnClickListener {
            pickStarDictFolder.launch(null)
        }
        t.btnImportWordlist.setOnClickListener {
            pickWordlistFile.launch(arrayOf("*/*"))
        }
        t.btnCreateDeck.setOnClickListener { showCreateDeckDialog() }
        t.btnExportDeckCsv.setOnClickListener {
            val activeName = app.db.listDecks().firstOrNull { it.id == app.prefs.activeDeckId }?.name ?: "vocab"
            exportCsvLauncher.launch("${activeName}_export.csv")
        }
        t.btnAddManualWord.setOnClickListener { showAddWordDialog() }
        t.btnLibPrevPage.setOnClickListener { moveLibPage(-1) }
        t.btnLibNextPage.setOnClickListener { moveLibPage(1) }
    }

    private fun refreshLibraryTab() {
        val t = binding.tabLibrary
        val dicts = app.db.listDictionaries()
        t.containerDictList.removeAllViews()

        if (dicts.isEmpty()) {
            t.containerDictList.addView(makeInfoText("尚未安裝任何辭典，請點擊上方按鈕匯入。"))
        } else {
            for (d in dicts) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundResource(R.drawable.bg_eink_box)
                    setPadding(16, 12, 16, 12)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = 8 }
                }

                val info = TextView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    text = "${d.name}\n${d.format} ・ ${d.entryCount} 詞條"
                    setTextColor(getColor(R.color.eink_black))
                    textSize = 14f
                }

                val btnToggle = Button(this, null, 0, R.style.EinkButton).apply {
                    text = if (d.enabled) "啟用中" else "已停用"
                    isSelected = d.enabled
                    setOnClickListener {
                        app.db.setDictionaryEnabled(d.id, !d.enabled)
                        refreshLibraryTab()
                    }
                }

                val btnDel = Button(this, null, 0, R.style.EinkButton).apply {
                    text = "刪除"
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = 8 }
                    setOnClickListener {
                        confirmDialog("刪除辭典", "確定要刪除「${d.name}」嗎？") {
                            app.db.deleteDictionary(d.id)
                            refreshLibraryTab()
                        }
                    }
                }

                row.addView(info)
                row.addView(btnToggle)
                row.addView(btnDel)
                t.containerDictList.addView(row)
            }
        }

        // Render Decks
        val activeDeckId = ensureActiveDeckId()
        val decks = app.db.listDecks()
        t.containerDeckList.removeAllViews()
        for (deck in decks) {
            val isActive = deck.id == activeDeckId
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_eink_box)
                setPadding(16, 12, 16, 12)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = 8 }
            }

            val info = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                text = "${if (isActive) "★ " else ""}${deck.name}\n共 ${deck.cardCount} 字 ・ 待複習 ${deck.dueCount} ・ 未學 ${deck.newCount}"
                setTextColor(getColor(R.color.eink_black))
                textSize = 14f
                if (isActive) setTypeface(null, Typeface.BOLD)
            }

            val btnUse = Button(this, null, 0, R.style.EinkButton).apply {
                text = if (isActive) "使用中" else "切換"
                isSelected = isActive
                setOnClickListener {
                    app.prefs.activeDeckId = deck.id
                    libPage = 0
                    refreshLibraryTab()
                }
            }

            row.addView(info)
            row.addView(btnUse)

            if (decks.size > 1) {
                val btnDel = Button(this, null, 0, R.style.EinkButton).apply {
                    text = "刪除"
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = 8 }
                    setOnClickListener {
                        confirmDialog("刪除單字本", "確定要刪除「${deck.name}」及其中所有單字嗎？") {
                            app.db.deleteDeck(deck.id)
                            refreshLibraryTab()
                        }
                    }
                }
                row.addView(btnDel)
            }
            t.containerDeckList.addView(row)
        }

        val activeDeck = decks.firstOrNull { it.id == activeDeckId }
        t.tvActiveDeckWordsTitle.text = "單字清單：${activeDeck?.name ?: ""}（${activeDeck?.cardCount ?: 0} 字）"
        renderLibWordPage()
    }

    private fun renderLibWordPage() {
        val t = binding.tabLibrary
        val activeDeckId = ensureActiveDeckId()
        t.containerWordPreviewList.removeAllViews()

        val (slice, total) = app.db.getCardsPage(activeDeckId, offset = libPage * libPageSize, limit = libPageSize)
        libTotalWords = total
        val totalPages = ((total + libPageSize - 1) / libPageSize).coerceAtLeast(1)
        if (libPage >= totalPages) {
            libPage = totalPages - 1
            val (fixedSlice, _) = app.db.getCardsPage(activeDeckId, offset = libPage * libPageSize, limit = libPageSize)
            libWords = fixedSlice
        } else {
            libWords = slice
        }

        if (libWords.isEmpty()) {
            t.containerWordPreviewList.addView(makeInfoText("目前單字本尚無單字，可點上方「手動新增單字」或從辭典加入。"))
        } else {
            for (card in libWords) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, 10, 0, 10)
                }
                val tv = TextView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    val ph = if (card.phonetic.isNotBlank()) " ${card.phonetic}" else ""
                    text = "${card.word}$ph\n${card.meaning.lines().first().take(65)}"
                    setTextColor(getColor(R.color.eink_black))
                    textSize = 15f
                }
                val btnSpeak = Button(this, null, 0, R.style.EinkButton).apply {
                    text = "🔊"
                    setOnClickListener { speakText(card.word) }
                }
                val btnDel = Button(this, null, 0, R.style.EinkButton).apply {
                    text = "✕"
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = 6 }
                    setOnClickListener {
                        app.db.deleteCard(card.id)
                        refreshLibraryTab()
                    }
                }
                row.addView(tv)
                row.addView(btnSpeak)
                row.addView(btnDel)
                t.containerWordPreviewList.addView(row)

                val divider = View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 2)
                    setBackgroundColor(getColor(R.color.eink_black))
                }
                t.containerWordPreviewList.addView(divider)
            }
        }

        t.tvLibPageInfo.text = "${libPage + 1} / $totalPages"
        t.btnLibPrevPage.isEnabled = libPage > 0
        t.btnLibNextPage.isEnabled = libPage < totalPages - 1
    }

    private fun moveLibPage(delta: Int) {
        val totalPages = ((libTotalWords + libPageSize - 1) / libPageSize).coerceAtLeast(1)
        val next = (libPage + delta).coerceIn(0, totalPages - 1)
        if (next != libPage) {
            libPage = next
            renderLibWordPage()
        }
    }

    private fun runBackgroundImport(task: ((String) -> Unit) -> ImportCoordinator.Summary) {
        if (importJob?.isActive == true) {
            toast("已有匯入作業進行中，請稍候完成")
            return
        }
        importJob = scope.launch {
            showBanner("準備匯入離線檔案，請勿關閉程式…")
            try {
                val summary = withContext(Dispatchers.IO) {
                    task { msg ->
                        runOnUiThread { showBanner(msg) }
                    }
                }
                hideBanner()
                toast("成功匯入 ${summary.kind}「${summary.title}」，共 ${summary.count} 筆！")
                refreshLibraryTab()
            } catch (e: Exception) {
                hideBanner()
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("匯入失敗")
                    .setMessage(e.message ?: "檔案格式不支援或讀取錯誤")
                    .setPositiveButton("確定", null)
                    .show()
            }
        }
    }

    // ==================== DIALOGS & HELPERS ====================

    private fun showDeckPickerDialog(onPicked: () -> Unit) {
        val decks = app.db.listDecks()
        val names = decks.map { "${it.name}（共 ${it.cardCount} 字 ・ 複習 ${it.dueCount}）" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("切換單字本")
            .setItems(names) { _, which ->
                app.prefs.activeDeckId = decks[which].id
                onPicked()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showCreateDeckDialog() {
        val input = EditText(this).apply {
            hint = "例如：TOEIC 核心 600、JLPT N2 文法"
            setPadding(24, 20, 24, 20)
        }
        AlertDialog.Builder(this)
            .setTitle("新增單字本")
            .setView(input)
            .setPositiveButton("建立") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    val id = app.db.createDeck(name)
                    app.prefs.activeDeckId = id
                    refreshLibraryTab()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showAddWordDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 24, 36, 12)
        }
        val etWord = EditText(this).apply { hint = "單字（必填）" }
        val etPhonetic = EditText(this).apply { hint = "音標 / 假名讀音（選填）" }
        val etMeaning = EditText(this).apply { hint = "中文釋義（必填，留空會嘗試自動查辭典）" }
        val etExample = EditText(this).apply { hint = "例句（選填）" }
        container.addView(etWord)
        container.addView(etPhonetic)
        container.addView(etMeaning)
        container.addView(etExample)

        AlertDialog.Builder(this)
            .setTitle("手動新增單字")
            .setView(container)
            .setPositiveButton("儲存") { _, _ ->
                val word = etWord.text.toString().trim()
                if (word.isEmpty()) return@setPositiveButton
                var phonetic = etPhonetic.text.toString().trim()
                var meaning = etMeaning.text.toString().trim()
                var example = etExample.text.toString().trim()
                if (meaning.isEmpty()) {
                    val found = app.db.lookupBestMatch(word)
                    if (found != null) {
                        meaning = found.definition
                        if (phonetic.isEmpty()) phonetic = found.phonetic
                        if (example.isEmpty()) example = found.example
                    } else {
                        meaning = "（待補充釋義）"
                    }
                }
                app.db.addOrUpdateCard(
                    VocabCard(
                        deckId = ensureActiveDeckId(),
                        word = word,
                        phonetic = phonetic,
                        meaning = meaning,
                        example = example
                    )
                )
                refreshLibraryTab()
                toast("已新增「$word」")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showSettingsDialog() {
        val langModes = arrayOf("AUTO", "EN_US", "EN_GB", "EN_AU", "JA_JP", "ZH_TW")
        val langLabels = arrayOf("自動偵測（英／日／中）", "美式英文 (en-US)", "英式英文 (en-GB)", "澳式英文 (en-AU)", "日文 (ja-JP)", "繁體中文 (zh-TW)")
        val rateValues = floatArrayOf(0.75f, 0.95f, 1.2f)
        val rateLabels = arrayOf("慢速 (0.75x)", "正常 (0.95x)", "快速 (1.20x)")
        val newLimitOptions = intArrayOf(10, 20, 30, 50)
        val dailyGoalOptions = intArrayOf(10, 20, 30, 50)

        val geminiStatus = if (app.prefs.hasGeminiKey()) "已設定（${app.prefs.geminiModel}）" else "尚未設定（點此免費申請教學）"
        val voiceStatus = if (app.prefs.hdVoiceEnabled && app.prefs.hasGeminiKey()) {
            "真人 AI（${app.prefs.geminiVoiceName}）"
        } else if (app.prefs.hdVoiceEnabled) {
            "待填入 Gemini Key 啟用"
        } else {
            "僅本機離線語音"
        }
        val items = arrayOf(
            "🤖 Gemini 免費 API 設定：$geminiStatus",
            "🎙️ 高音質真人語音設定：$voiceStatus",
            "Epop 每日目標題數：${app.prefs.dailyGoalTarget} 題",
            "發音口音與語言：${langLabels[langModes.indexOf(app.prefs.ttsLangMode).coerceAtLeast(0)]}",
            "語音語速：${rateLabels[rateValues.indexOfFirst { kotlin.math.abs(it - app.prefs.ttsSpeechRate) < 0.08f }.coerceAtLeast(1)]}",
            "每次單字機新字上限：${app.prefs.dailyNewCardLimit} 字",
            "翻出單字卡時自動發音：${if (app.prefs.autoSpeakOnCard) "開" else "關"}",
            "手寫默寫防掌觸（僅手寫筆）：${if (app.prefs.stylusOnlyMode) "開" else "關"}",
            "跨 App 查字與 HyRead Gaze 使用說明"
        )

        AlertDialog.Builder(this)
            .setTitle("墨詞典 GazeLex v2.1 設定")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showGeminiSetupDialog()
                    1 -> showHdVoiceDialog()
                    2 -> {
                        val cur = dailyGoalOptions.indexOf(app.prefs.dailyGoalTarget).coerceAtLeast(0)
                        app.prefs.dailyGoalTarget = dailyGoalOptions[(cur + 1) % dailyGoalOptions.size]
                        if (::epopController.isInitialized) epopController.refreshHeader()
                        showSettingsDialog()
                    }
                    3 -> {
                        val nextIdx = (langModes.indexOf(app.prefs.ttsLangMode) + 1) % langModes.size
                        app.prefs.ttsLangMode = langModes[nextIdx]
                        showSettingsDialog()
                    }
                    4 -> {
                        val cur = rateValues.indexOfFirst { kotlin.math.abs(it - app.prefs.ttsSpeechRate) < 0.08f }.coerceAtLeast(1)
                        app.prefs.ttsSpeechRate = rateValues[(cur + 1) % rateValues.size]
                        showSettingsDialog()
                    }
                    5 -> {
                        val curIdx = newLimitOptions.indexOf(app.prefs.dailyNewCardLimit).coerceAtLeast(0)
                        app.prefs.dailyNewCardLimit = newLimitOptions[(curIdx + 1) % newLimitOptions.size]
                        showSettingsDialog()
                    }
                    6 -> {
                        app.prefs.autoSpeakOnCard = !app.prefs.autoSpeakOnCard
                        showSettingsDialog()
                    }
                    7 -> {
                        app.prefs.stylusOnlyMode = !app.prefs.stylusOnlyMode
                        binding.tabHandwriting.hwCanvas.stylusOnlyMode = app.prefs.stylusOnlyMode
                        binding.tabFlashcard.fcHandwritingView.stylusOnlyMode = app.prefs.stylusOnlyMode
                        showSettingsDialog()
                    }
                    8 -> {
                        AlertDialog.Builder(this)
                            .setTitle("HyRead Gaze 使用技巧")
                            .setMessage(
                                "1. 高音質真人語音：填入免費 Gemini API Key 後自動啟用錄音室級自然人聲（消除機械音），每次合成自動快取成 WAV 存在本機，離線也能 0 延遲秒播真人發音。\n\n" +
                                    "2. 跨 App 查字：在 HyRead 書城、Kindle、Kobo 或 PDF 閱讀器長按選字 → 點「墨詞典查字」，即彈出無動畫黑白查字框並可一鍵收入「預設生字本」。\n\n" +
                                    "3. Epop 學習中心：內建 20 題適應性 CEFR 定級、例句填空、卡片重組文法、聽力跟讀評分、AI 實戰情境會話、錯題筆記與 XP 連勝段位。\n\n" +
                                    "4. 實體翻頁鍵：在單字機頁面，下鍵翻面／標記「記得」，上鍵發音／標記「重來」；在辭典與字庫清單中直接上下翻頁減少殘影。"
                            )
                            .setPositiveButton("知道了", null)
                            .show()
                    }
                }
            }
            .setPositiveButton("關閉", null)
            .show()
    }

    private fun showHdVoiceDialog() {
        val voicePresets = GeminiClient.TTS_VOICES
        val curVoiceLabel = voicePresets.firstOrNull { it.id == app.prefs.geminiVoiceName }?.label ?: app.prefs.geminiVoiceName
        val ttsModels = arrayOf("gemini-3.8-flash-lite-tts", "gemini-3.8-flash-tts")
        val ttsModelLabels = arrayOf("極速自然人聲 (3.8-flash-lite-tts・推薦)", "錄音室旗艦人聲 (3.8-flash-tts)")
        val curModelIdx = ttsModels.indexOf(app.prefs.geminiTtsModel).coerceAtLeast(0)
        val (cacheCount, cacheBytes) = app.tts.getAudioCacheSummary()
        val cacheMb = String.format("%.1f MB", cacheBytes / (1024.0 * 1024.0))

        val items = arrayOf(
            "高音質真人 AI 語音：${if (app.prefs.hdVoiceEnabled) "開（優先使用真人語音）" else "關（僅用本機離線語音）"}",
            "選擇真人聲線：$curVoiceLabel",
            "語音模型：${ttsModelLabels[curModelIdx]}",
            "🔊 立即試聽目前高音質人聲",
            "本機離線人聲快取：$cacheCount 段（$cacheMb）— 點此清除"
        )

        AlertDialog.Builder(this)
            .setTitle("🎙️ 高音質真人語音設定（免機械音）")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        app.prefs.hdVoiceEnabled = !app.prefs.hdVoiceEnabled
                        showHdVoiceDialog()
                    }
                    1 -> {
                        val labels = voicePresets.map { it.label }.toTypedArray()
                        AlertDialog.Builder(this)
                            .setTitle("選擇 Gemini 錄音室真人聲線")
                            .setItems(labels) { _, idx ->
                                app.prefs.geminiVoiceName = voicePresets[idx].id
                                showHdVoiceDialog()
                            }
                            .show()
                    }
                    2 -> {
                        val nextIdx = (curModelIdx + 1) % ttsModels.size
                        app.prefs.geminiTtsModel = ttsModels[nextIdx]
                        showHdVoiceDialog()
                    }
                    3 -> {
                        if (app.prefs.hdVoiceEnabled && !app.prefs.hasGeminiKey()) {
                            toast("請先設定免費 Gemini API Key 才能試聽真人 AI 語音")
                            showGeminiSetupDialog()
                        } else {
                            speakText("Hello! Welcome to GazeLex. Practicing a little bit every day makes a huge difference.")
                        }
                    }
                    4 -> {
                        val deleted = app.tts.clearAudioCache()
                        toast("已清除 $deleted 段離線語音快取")
                        showHdVoiceDialog()
                    }
                }
            }
            .setPositiveButton("返回設定") { _, _ -> showSettingsDialog() }
            .setNegativeButton("關閉", null)
            .show()
    }

    private fun showGeminiSetupDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 20, 36, 12)
        }

        val tvGuide = TextView(this).apply {
            text = "免費申請步驟（免綁信用卡）：\n" +
                "1. 用手機或電腦前往 aistudio.google.com/api-keys\n" +
                "2. 登入 Google 帳號 → 點「Create API key」複製金鑰\n" +
                "3. 貼到下方儲存，即可免費使用 Gemini Flash 模型（AI 回應會自動快取到本機，離線也能重看！）"
            setTextColor(getColor(R.color.eink_ink_secondary))
            textSize = 13f
        }
        val etKey = EditText(this).apply {
            hint = "貼上 Gemini API Key…"
            setText(app.prefs.geminiApiKey)
            maxLines = 2
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 14 }
        }
        val etModel = EditText(this).apply {
            hint = "免費模型 ID（預設 gemini-3.8-flash）"
            setText(app.prefs.geminiModel)
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 10 }
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 10 }
        }
        val tvTestStatus = TextView(this).apply {
            setTextColor(getColor(R.color.eink_black))
            textSize = 13f
            setPadding(0, 10, 0, 0)
        }

        val btnPickModel = Button(this, null, 0, R.style.EinkButton).apply {
            text = "快速選模型"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                val presets = GeminiClient.FREE_TIER_MODELS.toTypedArray()
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("選擇免費層推薦模型")
                    .setItems(presets) { _, idx -> etModel.setText(presets[idx]) }
                    .show()
            }
        }
        val btnTest = Button(this, null, 0, R.style.EinkButton).apply {
            text = "測試連線／偵測模型"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f)
                .apply { marginStart = 8 }
            setOnClickListener {
                val key = etKey.text.toString().trim()
                val mod = etModel.text.toString().trim().ifEmpty { "gemini-3.8-flash" }
                if (key.isEmpty()) {
                    tvTestStatus.text = "請先貼上 API Key"
                    return@setOnClickListener
                }
                tvTestStatus.text = "正在測試連線並偵測可用免費模型…"
                scope.launch {
                    try {
                        val res = withContext(Dispatchers.IO) {
                            val models = runCatching { GeminiClient.listAvailableModels(key) }.getOrDefault(emptyList())
                            val ping = GeminiClient.generateText(key, mod, "Reply with just: OK")
                            ping to models
                        }
                        val (ping, models) = res
                        etModel.setText(ping.modelUsed)
                        val extra = if (models.isNotEmpty()) "\n可用 Flash 模型：${models.take(4).joinToString(", ")}" else ""
                        tvTestStatus.text = "✓ 連線成功！使用模型：${ping.modelUsed}$extra"
                    } catch (e: Exception) {
                        tvTestStatus.text = "✕ 連線失敗：${e.message}"
                    }
                }
            }
        }
        btnRow.addView(btnPickModel)
        btnRow.addView(btnTest)

        container.addView(tvGuide)
        container.addView(etKey)
        container.addView(etModel)
        container.addView(btnRow)
        container.addView(tvTestStatus)

        AlertDialog.Builder(this)
            .setTitle("🤖 Gemini 免費 API 設定")
            .setView(container)
            .setPositiveButton("儲存") { _, _ ->
                app.prefs.geminiApiKey = etKey.text.toString().trim()
                app.prefs.geminiModel = etModel.text.toString().trim().ifEmpty { "gemini-3.8-flash" }
                if (::epopController.isInitialized) epopController.refreshHeader()
                toast(if (app.prefs.hasGeminiKey()) "已儲存 Gemini API 設定" else "已清除 Gemini API Key（純離線模式）")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showWordAiDeepDiveDialog(word: String, baseMeaning: String) {
        val cacheKey = "word_$word"
        val cached = app.db.getAiCache(cacheKey)
        if (cached != null) {
            showAiResultDialog(word, cached, baseMeaning)
            return
        }
        if (!app.prefs.hasGeminiKey()) {
            showGeminiSetupDialog()
            return
        }
        showBanner("🤖 Gemini 正在解析「$word」（記憶法・例句・近義詞）…")
        scope.launch {
            try {
                val formatted = withContext(Dispatchers.IO) {
                    val res = GeminiClient.explainWordDeepDive(
                        apiKey = app.prefs.geminiApiKey,
                        model = app.prefs.geminiModel,
                        word = word,
                        baseMeaning = baseMeaning.lines().firstOrNull().orEmpty(),
                        cefr = app.prefs.cefrLevel
                    )
                    val text = "【Gemini AI 詳解（${res.modelUsed}）】\n\n${res.text}"
                    app.db.putAiCache(cacheKey, text)
                    text
                }
                hideBanner()
                showAiResultDialog(word, formatted, baseMeaning)
            } catch (e: Exception) {
                hideBanner()
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Gemini AI 連線失敗")
                    .setMessage(e.message ?: "無法連線至 Gemini API，請確認 Wi-Fi 與金鑰設定。")
                    .setPositiveButton("設定 API Key") { _, _ -> showGeminiSetupDialog() }
                    .setNegativeButton("關閉", null)
                    .show()
            }
        }
    }

    private fun showAiResultDialog(word: String, content: String, baseMeaning: String) {
        AlertDialog.Builder(this)
            .setTitle("🤖 AI 深度解析：$word")
            .setMessage(content)
            .setPositiveButton("關閉", null)
            .setNeutralButton("🔊 發音") { _, _ -> speakText(word) }
            .setNegativeButton("重新生成") { _, _ ->
                if (!app.prefs.hasGeminiKey()) {
                    showGeminiSetupDialog()
                } else {
                    app.db.putAiCache("word_$word", "")
                    scope.launch {
                        showBanner("🤖 重新生成「$word」解析中…")
                        try {
                            val fresh = withContext(Dispatchers.IO) {
                                val res = GeminiClient.explainWordDeepDive(
                                    apiKey = app.prefs.geminiApiKey,
                                    model = app.prefs.geminiModel,
                                    word = word,
                                    baseMeaning = baseMeaning.lines().firstOrNull().orEmpty(),
                                    cefr = app.prefs.cefrLevel
                                )
                                val text = "【Gemini AI 詳解（${res.modelUsed}）】\n\n${res.text}"
                                app.db.putAiCache("word_$word", text)
                                text
                            }
                            hideBanner()
                            showAiResultDialog(word, fresh, baseMeaning)
                        } catch (e: Exception) {
                            hideBanner()
                            toast("重新生成失敗：${e.message}")
                        }
                    }
                }
            }
            .show()
    }

    private fun confirmDialog(title: String, msg: String, onConfirm: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(msg)
            .setPositiveButton("確定") { _, _ -> onConfirm() }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun makeInfoText(msg: String): TextView {
        return TextView(this).apply {
            text = msg
            setTextColor(getColor(R.color.eink_ink_secondary))
            textSize = 14f
            setPadding(0, 12, 0, 12)
        }
    }

    private fun ensureActiveDeckId(): Long {
        val decks = app.db.listDecks()
        val found = decks.firstOrNull { it.id == app.prefs.activeDeckId }
        if (found != null) return found.id
        val fallback = decks.firstOrNull()?.id ?: app.db.createDeck("預設生字本", "查字時一鍵收藏的單字")
        app.prefs.activeDeckId = fallback
        return fallback
    }

    private fun speakText(text: String, rateOverride: Float? = null) {
        app.tts.speak(text, rateOverride) { status ->
            runOnUiThread {
                when {
                    status == null -> hideBanner()
                    status.startsWith("🎙️") -> showBanner(status)
                    else -> {
                        hideBanner()
                        toast(status)
                    }
                }
            }
        }
    }

    private fun showBanner(msg: String) {
        binding.tvStatusBanner.text = msg
        binding.tvStatusBanner.visibility = View.VISIBLE
    }

    private fun hideBanner() {
        binding.tvStatusBanner.visibility = View.GONE
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun startOfTodayMillis(): Long {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }
}
