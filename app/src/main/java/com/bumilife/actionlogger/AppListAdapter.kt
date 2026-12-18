package com.bumilife.actionlogger

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.bumilife.actionlogger.databinding.ItemAppBinding

/**
 * 런처 앱 목록 어댑터.
 * 체크 = 기록에서 제외(블랙리스트 포함). 체크가 없으면 그 앱은 기록된다.
 */
class AppListAdapter(
    private val onToggled: (AppEntry) -> Unit
) : RecyclerView.Adapter<AppListAdapter.Holder>() {

    data class AppEntry(
        val label: String,
        val pkg: String,
        var excluded: Boolean
    )

    private val all = ArrayList<AppEntry>()
    private val visible = ArrayList<AppEntry>()

    fun submit(items: List<AppEntry>) {
        all.clear()
        all.addAll(items)
        visible.clear()
        visible.addAll(items)
        notifyDataSetChanged()
    }

    fun applyFilter(query: String) {
        val q = query.trim().lowercase()
        visible.clear()
        if (q.isEmpty()) {
            visible.addAll(all)
        } else {
            for (e in all) {
                if (e.label.lowercase().contains(q) || e.pkg.lowercase().contains(q)) {
                    visible.add(e)
                }
            }
        }
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = visible.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemAppBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val entry = visible[position]
        holder.binding.cbApp.text = entry.label
        holder.binding.cbApp.isChecked = entry.excluded
        holder.binding.tvPkg.text = entry.pkg
        holder.binding.root.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos == RecyclerView.NO_POSITION || pos >= visible.size) return@setOnClickListener
            val item = visible[pos]
            item.excluded = !item.excluded
            notifyItemChanged(pos)
            onToggled(item)
        }
    }

    class Holder(val binding: ItemAppBinding) : RecyclerView.ViewHolder(binding.root)
}
