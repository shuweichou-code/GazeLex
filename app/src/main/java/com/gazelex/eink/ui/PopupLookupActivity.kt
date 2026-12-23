package com.gazelex.eink.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.gazelex.eink.GazeLexApp
import com.gazelex.eink.data.DictEntry
import com.gazelex.eink.data.VocabCard
import com.gazelex.eink.databinding.ActivityPopupLookupBinding
import com.gazelex.eink.dict.LemmaHelper

/**
 * Instant zero-animation E-Ink popup dictionary triggered from HyRead, Kobo, Kindle,
 * Chrome, or PDF readers via Android text-selection ACTION_PROCESS_TEXT or Share ACTION_SEND.
 */
class PopupLookupActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPopupLookupBinding
    private lateinit var app: GazeLexApp
    private var queriedWord: String = ""
    private var topMatch: DictEntry? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as GazeLexApp
        app.db.seedStarterDataIfNeeded(app.prefs)

        binding = ActivityPopupLookupBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Size dialog neatly for 7"–7.8" E-Ink screens
        val widthPx = (resources.displayMetrics.widthPixels * 0.90f).toInt()
        window.setLayout(widthPx, WindowManager.LayoutParams.WRAP_CONTENT)

        val rawText = when (intent?.action) {
            Intent.ACTION_PROCESS_TEXT -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            else -> intent?.getStringExtra("query")
        }.orEmpty()

        queriedWord = LemmaHelper.cleanQuery(rawText)
        if (queriedWord.isEmpty()) {
            finish()
            return
        }

        val scale = app.prefs.fontScaleMultiplier
        binding.tvPopupWord.textSize = 24f * scale
        binding.tvPopupBody.textSize = 17f * scale

        performLookup(queriedWord)

        binding.btnPopupSpeak.setOnClickListener {
            val wordToSpeak = topMatch?.word ?: queriedWord
            app.tts.speak(wordToSpeak) { status ->
                runOnUiThread {
                    if (status != null) Toast.makeText(this, status, Toast.LENGTH_SHORT).show()
                }
            }
        }

        binding.btnPopupClose.setOnClickListener { finish() }

        binding.btnPopupSave.setOnClickListener {
            saveCurrentWord()
        }

        binding.btnPopupOpenApp.setOnClickListener {
            val i = Intent(this, MainActivity::class.java).apply {
                putExtra("lookup_word", queriedWord)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            startActivity(i)
            finish()
        }
    }

    private fun performLookup(word: String) {
        app.db.recordLookup(word)
        val matches = app.db.searchEntries(word, limit = 8)
        topMatch = matches.firstOrNull()

        if (matches.isEmpty()) {
            binding.tvPopupWord.text = word
            binding.tvPopupPhonetic.visibility = View.GONE
            binding.tvPopupBody.text = "離線辭典中查無「$word」。\n\n提示：您可至主程式「字庫」分頁匯入 StarDict 或 MDX 離線辭典，或直接點擊下方加入生字本稍後補充。"
        } else {
            val first = matches.first()
            binding.tvPopupWord.text = if (first.word.equals(word, ignoreCase = true)) {
                first.word
            } else {
                "$word → ${first.word}"
            }
            if (first.phonetic.isNotBlank()) {
                binding.tvPopupPhonetic.visibility = View.VISIBLE
                binding.tvPopupPhonetic.text = first.phonetic
            } else {
                binding.tvPopupPhonetic.visibility = View.GONE
            }

            val sb = StringBuilder()
            matches.take(5).forEachIndexed { idx, entry ->
                if (idx > 0) sb.append("\n\n──────────────\n")
                sb.append("【").append(entry.dictName).append("】")
                if (idx > 0) {
                    sb.append(" ").append(entry.word)
                    if (entry.phonetic.isNotBlank()) sb.append(" ").append(entry.phonetic)
                }
                sb.append("\n").append(entry.definition)
                if (entry.example.isNotBlank()) {
                    sb.append("\n例：").append(entry.example)
                }
            }
            binding.tvPopupBody.text = sb.toString()
        }

        refreshSaveButton()
    }

    private fun refreshSaveButton() {
        val targetWord = topMatch?.word ?: queriedWord
        if (app.db.isWordSavedInBookmarks(targetWord)) {
            binding.btnPopupSave.text = "✓ 已在生字本"
        } else {
            binding.btnPopupSave.text = "＋ 加入生字本"
        }
    }

    private fun saveCurrentWord() {
        val deckId = app.db.getBookmarkDeckId()

        val m = topMatch
        val card = if (m != null) {
            VocabCard(
                deckId = deckId,
                word = m.word,
                phonetic = m.phonetic,
                meaning = m.definition,
                example = m.example,
                tags = "閱讀查字"
            )
        } else {
            VocabCard(
                deckId = deckId,
                word = queriedWord,
                meaning = "（閱讀時收藏，待補充釋義）",
                tags = "閱讀查字"
            )
        }
        app.db.addOrUpdateCard(card)
        binding.btnPopupSave.text = "✓ 已加入生字本"
        Toast.makeText(this, "已加入「${card.word}」至預設生字本", Toast.LENGTH_SHORT).show()
    }
}
