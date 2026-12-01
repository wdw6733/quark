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
    private val onMore: (PanFile) -> Unit
) : RecyclerView.Adapter<FileAdapter.VH>() {

    private var items: List<PanFile> = emptyList()
    var showPath = false
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())

    fun submit(list: List<PanFile>) {
        items = list
        notifyDataSetChanged()
    }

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
        bindTile(h.tile, h.icon, FileType.of(f))
        h.name.text = f.name
        val time = fmt.format(Date(f.mtime * 1000))
        val base = if (f.isDir) time else "${humanSize(f.size)} · $time"
        h.meta.text = if (showPath && f.path.isNotEmpty()) "$base · ${f.path}" else base
        h.itemView.setOnClickListener { onClick(f) }
        h.itemView.setOnLongClickListener { onMore(f); true }
        h.more.setOnClickListener { onMore(f) }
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
