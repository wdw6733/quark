package com.ww.quarkclean

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class FileAdapter(
    private val onClick: (PanFile) -> Unit,
    private val onMore: (PanFile) -> Unit,
    private val onLongPress: (PanFile) -> Unit,
    private val onSelectionChanged: (Int) -> Unit,
) : RecyclerView.Adapter<FileAdapter.VH>() {

    var items: List<PanFile> = emptyList()
        private set
    var showPath = false
    var selecting = false
        private set
    private val selected = LinkedHashSet<String>()
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())

    init { setHasStableIds(true) }

    override fun getItemId(position: Int) = items[position].id.hashCode().toLong()

    fun submit(list: List<PanFile>) {
        items = list
        selected.retainAll(list.map { it.id }.toSet())
        notifyDataSetChanged()
        if (selecting) onSelectionChanged(selected.size)
    }

    fun startSelect(first: PanFile?) {
        selecting = true
        selected.clear()
        first?.let { selected += it.id }
        notifyDataSetChanged()
        onSelectionChanged(selected.size)
    }

    fun stopSelect() {
        if (!selecting) return
        selecting = false
        selected.clear()
        notifyDataSetChanged()
    }

    fun toggle(f: PanFile) {
        if (!selected.remove(f.id)) selected += f.id
        notifyItemChanged(items.indexOf(f))
        onSelectionChanged(selected.size)
    }

    fun toggleAll() {
        if (selected.size == items.size) selected.clear() else { selected.clear(); items.forEach { selected += it.id } }
        notifyDataSetChanged()
        onSelectionChanged(selected.size)
    }

    fun selectedFiles(): List<PanFile> = items.filter { it.id in selected }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val tile: FrameLayout = v.findViewById(R.id.tile)
        val icon: ImageView = v.findViewById(R.id.icon)
        val name: TextView = v.findViewById(R.id.name)
        val meta: TextView = v.findViewById(R.id.meta)
        val more: ImageButton = v.findViewById(R.id.more)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_file, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: VH, pos: Int) {
        val f = items[pos]
        val ctx = h.itemView.context
        bindTile(h.tile, h.icon, FileType.of(f))
        h.name.text = f.name
        val time = fmt.format(Date(f.mtime * 1000))
        val base = if (f.isDir) time else "${humanSize(f.size)} · $time"
        val where = Brand.locationOf(f)
        h.meta.text = if (showPath && where.isNotEmpty()) "$base · $where" else base

        val brand = ContextCompat.getColor(ctx, R.color.brand)
        if (selecting) {
            val on = f.id in selected
            h.more.setImageResource(if (on) R.drawable.ic_check_circle else R.drawable.ic_circle)
            h.more.imageTintList = ColorStateList.valueOf(if (on) brand else ContextCompat.getColor(ctx, R.color.text_sub))
            h.itemView.setBackgroundColor(if (on) ColorUtils.setAlphaComponent(brand, 0x1F) else 0)
            h.more.setOnClickListener { toggle(f) }
            h.itemView.setOnClickListener { toggle(f) }
            h.itemView.setOnLongClickListener { toggle(f); true }
        } else {
            h.more.setImageResource(R.drawable.ic_more)
            h.more.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.text_sub))
            h.itemView.setBackgroundResource(h.ripple(ctx))
            h.more.setOnClickListener { onMore(f) }
            h.itemView.setOnClickListener { onClick(f) }
            h.itemView.setOnLongClickListener { onLongPress(f); true }
        }
    }

    private fun VH.ripple(ctx: android.content.Context): Int {
        val tv = android.util.TypedValue()
        ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
        return tv.resourceId
    }

    companion object {
        fun bindTile(tile: View, icon: ImageView, type: FileType) {
            val c = ContextCompat.getColor(tile.context, type.color)
            tile.backgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(c, 0x2E))
            icon.setImageResource(type.icon)
            icon.imageTintList = ColorStateList.valueOf(c)
        }

        fun humanSize(b: Long): String {
            if (b < 1024) return "$b B"
            val units = arrayOf("KB", "MB", "GB", "TB")
            var v = b / 1024.0
            var i = 0
            while (v >= 1024 && i < units.size - 1) { v /= 1024; i++ }
            return String.format(Locale.US, "%.1f %s", v, units[i])
        }
    }
}
