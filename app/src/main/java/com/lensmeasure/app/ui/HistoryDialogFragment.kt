package com.lensmeasure.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.lensmeasure.app.R
import com.lensmeasure.app.data.HistoryRepository
import com.lensmeasure.app.data.MeasurementRecord
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class HistoryDialogFragment : BottomSheetDialogFragment() {

    private lateinit var repo: HistoryRepository
    private lateinit var adapter: HistoryAdapter
    private var records = mutableListOf<MeasurementRecord>()

    private lateinit var rvHistory: RecyclerView
    private lateinit var tvEmpty: TextView

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return inflater.inflate(R.layout.dialog_history, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        repo = HistoryRepository(requireContext().applicationContext)
        rvHistory = view.findViewById(R.id.rvHistory)
        tvEmpty = view.findViewById(R.id.tvHistoryEmpty)
        val btnClearAll = view.findViewById<TextView>(R.id.btnClearAllHistory)

        records = repo.loadAll()
        adapter = HistoryAdapter(
            items = records,
            onCopy = { record ->
                val cm = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = "${record.mode} (${record.subMode}): ${record.primaryLabel} — ${record.details}"
                cm.setPrimaryClip(ClipData.newPlainText("Measurement", clip))
                Toast.makeText(requireContext(), "Copied to clipboard", Toast.LENGTH_SHORT).show()
            },
            onDelete = { record ->
                repo.deleteRecord(record.id)
                refreshList()
            }
        )

        rvHistory.layoutManager = LinearLayoutManager(requireContext())
        rvHistory.adapter = adapter

        btnClearAll.setOnClickListener {
            repo.clearAll()
            refreshList()
        }

        updateEmptyState()
    }

    private fun refreshList() {
        records.clear()
        records.addAll(repo.loadAll())
        adapter.notifyDataSetChanged()
        updateEmptyState()
    }

    private fun updateEmptyState() {
        val empty = records.isEmpty()
        tvEmpty.visibility = if (empty) View.VISIBLE else View.GONE
        rvHistory.visibility = if (empty) View.GONE else View.VISIBLE
    }

    private class HistoryAdapter(
        private val items: List<MeasurementRecord>,
        private val onCopy: (MeasurementRecord) -> Unit,
        private val onDelete: (MeasurementRecord) -> Unit
    ) : RecyclerView.Adapter<HistoryAdapter.VH>() {

        private val dateFormat = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())

        class VH(view: View) : RecyclerView.ViewHolder(view) {
            val tvMode: TextView = view.findViewById(R.id.tvItemMode)
            val tvDate: TextView = view.findViewById(R.id.tvItemDate)
            val tvPrimary: TextView = view.findViewById(R.id.tvItemPrimary)
            val tvDetails: TextView = view.findViewById(R.id.tvItemDetails)
            val btnCopy: TextView = view.findViewById(R.id.btnItemCopy)
            val btnDelete: TextView = view.findViewById(R.id.btnItemDelete)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_history, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val rec = items[position]
            holder.tvMode.text = "${rec.mode} · ${rec.subMode}"
            holder.tvDate.text = dateFormat.format(Date(rec.timestampMs))
            holder.tvPrimary.text = rec.primaryLabel
            holder.tvDetails.text = rec.details
            holder.btnCopy.setOnClickListener { onCopy(rec) }
            holder.btnDelete.setOnClickListener { onDelete(rec) }
        }

        override fun getItemCount(): Int = items.size
    }
}
