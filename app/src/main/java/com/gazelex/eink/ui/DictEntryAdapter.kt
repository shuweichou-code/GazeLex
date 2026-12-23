package com.gazelex.eink.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.gazelex.eink.data.DictEntry
import com.gazelex.eink.databinding.ItemDictEntryBinding

class DictEntryAdapter(
    private val isSavedChecker: (String) -> Boolean,
    private val onSpeak: (DictEntry) -> Unit,
    private val onSave: (DictEntry) -> Unit,
    private val onAiExplain: (DictEntry) -> Unit,
    private val onSelectHistoryWord: (String) -> Unit
) : RecyclerView.Adapter<DictEntryAdapter.VH>() {

    sealed class Row {
        data class EntryRow(val entry: DictEntry) : Row()
        data class HistoryRow(val word: String) : Row()
    }

    private var rows: List<Row> = emptyList()
    var fontScale: Float = 1.0f

    fun submitEntries(entries: List<DictEntry>) {
        rows = entries.map { Row.EntryRow(it) }
        notifyDataSetChanged()
    }

    fun submitHistory(words: List<String>) {
        rows = words.map { Row.HistoryRow(it) }
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemDictEntryBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val b = holder.binding
        when (val row = rows[position]) {
            is Row.HistoryRow -> {
                b.tvItemWord.text = row.word
                b.tvItemWord.textSize = 20f * fontScale
                b.tvItemDictBadge.visibility = View.VISIBLE
                b.tvItemDictBadge.text = "查詢紀錄"
                b.tvItemPhonetic.visibility = View.GONE
                b.tvItemDefinition.visibility = View.GONE
                b.tvItemExample.visibility = View.GONE
                b.btnItemSpeak.visibility = View.GONE
                b.btnItemSave.visibility = View.GONE
                b.btnItemAiExplain.visibility = View.GONE
                b.root.setOnClickListener { onSelectHistoryWord(row.word) }
            }

            is Row.EntryRow -> {
                val e = row.entry
                b.root.setOnClickListener(null)
                b.tvItemWord.text = e.word
                b.tvItemWord.textSize = 22f * fontScale
                b.tvItemDictBadge.visibility = View.VISIBLE
                b.tvItemDictBadge.text = e.dictName

                if (e.phonetic.isNotBlank()) {
                    b.tvItemPhonetic.visibility = View.VISIBLE
                    b.tvItemPhonetic.text = e.phonetic
                    b.tvItemPhonetic.textSize = 15f * fontScale
                } else {
                    b.tvItemPhonetic.visibility = View.GONE
                }

                b.tvItemDefinition.visibility = View.VISIBLE
                b.tvItemDefinition.text = e.definition
                b.tvItemDefinition.textSize = 16f * fontScale

                if (e.example.isNotBlank()) {
                    b.tvItemExample.visibility = View.VISIBLE
                    b.tvItemExample.text = "例：${e.example}"
                    b.tvItemExample.textSize = 14f * fontScale
                } else {
                    b.tvItemExample.visibility = View.GONE
                }

                b.btnItemSpeak.visibility = View.VISIBLE
                b.btnItemSpeak.setOnClickListener { onSpeak(e) }

                b.btnItemSave.visibility = View.VISIBLE
                val saved = isSavedChecker(e.word)
                b.btnItemSave.text = if (saved) "✓ 已在生字本" else "＋ 加入生字本"
                b.btnItemSave.setOnClickListener {
                    onSave(e)
                    notifyItemChanged(holder.bindingAdapterPosition)
                }

                b.btnItemAiExplain.visibility = View.VISIBLE
                b.btnItemAiExplain.setOnClickListener { onAiExplain(e) }
            }
        }
    }

    class VH(val binding: ItemDictEntryBinding) : RecyclerView.ViewHolder(binding.root)
}
