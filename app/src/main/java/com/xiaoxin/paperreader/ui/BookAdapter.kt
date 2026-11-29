package com.xiaoxin.paperreader.ui

import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.xiaoxin.paperreader.databinding.ItemBookCardBinding
import com.xiaoxin.paperreader.model.BookItem
import com.xiaoxin.paperreader.model.PaperTheme
import java.io.File

class BookAdapter(
    private val onBookClick: (BookItem) -> Unit,
    private val onBookLongClick: (BookItem) -> Unit
) : RecyclerView.Adapter<BookAdapter.BookVH>() {

    private val items = mutableListOf<BookItem>()
    private var theme: PaperTheme = PaperTheme.CARTA_1200

    fun submitList(newItems: List<BookItem>, currentTheme: PaperTheme) {
        items.clear()
        items.addAll(newItems)
        theme = currentTheme
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): BookVH {
        val binding = ItemBookCardBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return BookVH(binding)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: BookVH, position: Int) {
        holder.bind(items[position])
    }

    inner class BookVH(private val b: ItemBookCardBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(item: BookItem) {
            b.tvBookTitle.text = item.title
            b.tvBookTitle.setTextColor(theme.inkColor)

            b.tvBookAuthor.text = item.author.ifBlank { "Không rõ tác giả" }
            b.tvBookAuthor.setTextColor(theme.mutedColor)

            b.tvFavBadge.visibility = if (item.isFavorite) View.VISIBLE else View.GONE
            b.tvFormatBadge.text = item.format.name
            b.tvProgressBadge.text = if (item.lastReadAt > 0L && item.progressPercent > 0) {
                "${item.progressPercent}%"
            } else {
                "Mới"
            }

            val frameDrawable = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 6f
                setColor(theme.surfaceColor)
                setStroke(2, theme.borderColor)
            }
            b.coverFrame.background = frameDrawable

            val coverFile = item.coverImagePath?.let { File(it) }?.takeIf { it.exists() }
            if (coverFile != null) {
                val bmp = runCatching { BitmapFactory.decodeFile(coverFile.absolutePath) }.getOrNull()
                if (bmp != null) {
                    b.imgCover.setImageBitmap(bmp)
                    b.imgCover.visibility = View.VISIBLE
                    b.clothCoverBg.visibility = View.GONE
                } else {
                    bindClothCover(item)
                }
            } else {
                bindClothCover(item)
            }

            b.root.setOnClickListener { onBookClick(item) }
            b.root.setOnLongClickListener {
                onBookLongClick(item)
                true
            }
        }

        private fun bindClothCover(item: BookItem) {
            b.imgCover.visibility = View.GONE
            b.clothCoverBg.visibility = View.VISIBLE
            val baseColor = runCatching { Color.parseColor(item.coverColorHex) }
                .getOrDefault(Color.parseColor("#C8BFA8"))
            b.clothCoverBg.setBackgroundColor(
                if (theme.isDark) Color.rgb(46, 45, 41) else baseColor
            )
            b.tvCoverTitle.text = item.title
            b.tvCoverTitle.setTextColor(if (theme.isDark) theme.inkColor else Color.parseColor("#1A1A18"))
            b.tvCoverAuthor.text = item.author
            b.tvCoverAuthor.setTextColor(if (theme.isDark) theme.mutedColor else Color.parseColor("#45413A"))
        }
    }
}
