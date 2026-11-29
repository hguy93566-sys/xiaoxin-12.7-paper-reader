package com.xiaoxin.paperreader.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.xiaoxin.paperreader.databinding.ItemBookCardBinding
import com.xiaoxin.paperreader.model.BookItem
import com.xiaoxin.paperreader.model.PaperTheme
import com.xiaoxin.paperreader.storage.BookMemoryCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BookAdapter(
    private val onBookClick: (BookItem) -> Unit,
    private val onBookLongClick: (BookItem) -> Unit
) : RecyclerView.Adapter<BookAdapter.BookVH>() {

    private val items = ArrayList<BookItem>()
    private var theme: PaperTheme = PaperTheme.CARTA_1200
    private val decodeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val coverIoDispatcher = Dispatchers.IO.limitedParallelism(4)

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long = items[position].id.hashCode().toLong()

    fun submitList(newItems: List<BookItem>, currentTheme: PaperTheme) {
        val themeChanged = theme != currentTheme
        theme = currentTheme
        if (themeChanged) {
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
            return
        }

        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = items.size
            override fun getNewListSize(): Int = newItems.size
            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean =
                items[oldPos].id == newItems[newPos].id
            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean =
                items[oldPos] == newItems[newPos]
        })
        items.clear()
        items.addAll(newItems)
        diff.dispatchUpdatesTo(this)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): BookVH {
        val binding = ItemBookCardBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        // Apply genuine Literata Vietnamese book serif once at ViewHolder creation!
        val literata = BookMemoryCache.getAssetTypeface(parent.context, "fonts/Literata.ttf")
        binding.tvBookTitle.typeface = literata
        binding.tvCoverTitle.typeface = literata
        return BookVH(binding)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: BookVH, position: Int) {
        holder.bind(items[position])
    }

    inner class BookVH(private val b: ItemBookCardBinding) : RecyclerView.ViewHolder(b.root) {
        private var boundBookId: String = ""

        fun bind(item: BookItem) {
            boundBookId = item.id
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

            b.coverFrame.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 6f
                setColor(theme.surfaceColor)
                setStroke(2, theme.borderColor)
            }

            val coverPath = item.coverImagePath
            if (!coverPath.isNullOrBlank()) {
                val cachedBmp = BookMemoryCache.getCover(coverPath)
                if (cachedBmp != null && !cachedBmp.isRecycled) {
                    b.imgCover.setImageBitmap(cachedBmp)
                    b.imgCover.visibility = View.VISIBLE
                    b.clothCoverBg.visibility = View.GONE
                } else {
                    bindClothCover(item)
                    val targetId = item.id
                    decodeScope.launch {
                        val decoded = withContext(coverIoDispatcher) {
                            BookMemoryCache.decodeAndCacheCover(coverPath)
                        }
                        if (decoded != null && boundBookId == targetId) {
                            b.imgCover.setImageBitmap(decoded)
                            b.imgCover.visibility = View.VISIBLE
                            b.clothCoverBg.visibility = View.GONE
                        }
                    }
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
