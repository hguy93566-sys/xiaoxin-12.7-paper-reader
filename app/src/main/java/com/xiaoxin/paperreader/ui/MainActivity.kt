package com.xiaoxin.paperreader.ui

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.xiaoxin.paperreader.databinding.ActivityMainBinding
import com.xiaoxin.paperreader.model.BookFormat
import com.xiaoxin.paperreader.model.BookItem
import com.xiaoxin.paperreader.model.PaperTheme
import com.xiaoxin.paperreader.network.BatchDownloadManager
import com.xiaoxin.paperreader.network.BatchStatusSnapshot
import com.xiaoxin.paperreader.storage.BookMemoryCache
import com.xiaoxin.paperreader.storage.LibraryRepository
import com.xiaoxin.paperreader.storage.StarterBooks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity(), BatchDownloadManager.Listener {

    private lateinit var binding: ActivityMainBinding
    private lateinit var repository: LibraryRepository
    private lateinit var adapter: BookAdapter

    private var allBooks: List<BookItem> = emptyList()
    private var selectedFilter: BookFormat? = null
    private var onlyFavorites: Boolean = false
    private var searchQuery: String = ""

    private val openDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            importAndOpenUri(uri, autoOpen = true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Unlock native 144Hz scrolling on Xiaoxin Pad Pro 12.7 + pre-warm WebView engine
        BookMemoryCache.enableHighRefreshRate144Hz(this)
        val literata = BookMemoryCache.getAssetTypeface(this, "fonts/Literata.ttf")
        binding.tvAppHeaderTitle.typeface = literata
        binding.tvAppHeaderSubtitle.typeface = literata
        binding.tvContinueTitle.typeface = literata
        BookMemoryCache.prewarmWebViewEngine(this)

        repository = LibraryRepository(this)
        setupGrid()
        setupActions()

        if (intent?.action == Intent.ACTION_VIEW && intent.data != null) {
            val incomingUri = intent.data!!
            intent.data = null
            importAndOpenUri(incomingUri, autoOpen = true)
        }
    }

    override fun onResume() {
        super.onResume()
        BatchDownloadManager.addListener(this)
        refreshLibraryUi()
    }

    override fun onPause() {
        super.onPause()
        BatchDownloadManager.removeListener(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        BookMemoryCache.trimMemory(level)
    }

    override fun onBatchProgress(status: BatchStatusSnapshot) {
        if (status.isRunning) {
            binding.tvAppHeaderSubtitle.text =
                "⚡ Đang tải nền vào tủ sách: ${status.completedCount}/${status.totalQueued} cuốn (${status.currentTitle})"
        } else {
            binding.tvAppHeaderSubtitle.text =
                "Tủ sách E-Ink mô phỏng • Tối ưu màn hình lớn 12.7 inch"
        }
    }

    override fun onSingleItemProgress(actionUrl: String, percent: Int?) {}

    override fun onBookImported(title: String) {
        refreshLibraryUi()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateSpanCount()
    }

    private fun setupGrid() {
        adapter = BookAdapter(
            onBookClick = { book -> openBook(book) },
            onBookLongClick = { book -> showBookOptionsDialog(book) }
        )
        binding.rvBooks.layoutManager = GridLayoutManager(this, computeIdealColumns()).apply {
            initialPrefetchItemCount = 10
        }
        binding.rvBooks.setHasFixedSize(true)
        binding.rvBooks.setItemViewCacheSize(16)
        binding.rvBooks.adapter = adapter
    }

    private fun updateSpanCount() {
        (binding.rvBooks.layoutManager as? GridLayoutManager)?.spanCount = computeIdealColumns()
    }

    private fun computeIdealColumns(): Int {
        val screenWidthDp = resources.configuration.screenWidthDp
        return when {
            screenWidthDp >= 980 -> 5
            screenWidthDp >= 720 -> 4
            screenWidthDp >= 500 -> 3
            else -> 2
        }
    }

    private fun setupActions() {
        binding.btnImportBook.setOnClickListener {
            openDocumentLauncher.launch(
                arrayOf(
                    "application/epub+zip",
                    "application/pdf",
                    "application/vnd.comicbook+zip",
                    "application/x-cbz",
                    "text/plain",
                    "application/octet-stream",
                    "*/*"
                )
            )
        }

        binding.btnReadingStats.setOnClickListener { showReadingStatsDialog() }
        binding.btnClassicVault.setOnClickListener {
            startActivity(Intent(this, OnlineStoreActivity::class.java))
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }

        binding.btnQuickTheme.setOnClickListener {
            val settings = repository.getSettings()
            val themes = PaperTheme.entries
            val nextIdx = (themes.indexOf(settings.theme) + 1) % themes.size
            val nextTheme = themes[nextIdx]
            repository.saveSettings(settings.copy(themeName = nextTheme.name))
            binding.paperOverlay.triggerEinkFlash(nextTheme.isDark)
            refreshLibraryUi()
        }

        binding.btnFilterAll.setOnClickListener {
            onlyFavorites = false
            selectedFilter = null
            applyFilterAndRender()
        }
        binding.btnFilterFav.setOnClickListener {
            onlyFavorites = true
            selectedFilter = null
            applyFilterAndRender()
        }
        binding.btnFilterEpub.setOnClickListener { setFormatFilter(BookFormat.EPUB) }
        binding.btnFilterPdf.setOnClickListener { setFormatFilter(BookFormat.PDF) }
        binding.btnFilterCbz.setOnClickListener { setFormatFilter(BookFormat.CBZ) }
        binding.btnFilterTxt.setOnClickListener { setFormatFilter(BookFormat.TXT) }

        binding.etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim().orEmpty()
                applyFilterAndRender()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun setFormatFilter(format: BookFormat?) {
        onlyFavorites = false
        selectedFilter = format
        applyFilterAndRender()
    }

    private fun refreshLibraryUi() {
        val settings = repository.getSettings()
        val theme = settings.theme
        val stats = repository.getReadingStats()

        window.statusBarColor = theme.paperColor
        window.navigationBarColor = theme.paperColor
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !theme.isDark
            isAppearanceLightNavigationBars = !theme.isDark
        }

        binding.rootContainer.setBackgroundColor(theme.paperColor)
        binding.tvAppHeaderTitle.text = "GIẤY MỰC 12.7  •  AI VOICE STUDIO v5.2"
        binding.tvAppHeaderTitle.setTextColor(theme.inkColor)
        binding.tvAppHeaderSubtitle.setTextColor(theme.mutedColor)
        binding.dividerTop.setBackgroundColor(theme.inkColor)

        binding.btnReadingStats.text =
            "🔥 ${stats.streakDays} ngày • ${stats.todayMinutes}/${stats.dailyGoalMinutes}p"
        styleOutlineButton(binding.btnReadingStats, theme)
        styleSolidButton(binding.btnClassicVault, theme)

        binding.btnQuickTheme.text = "Giấy: ${theme.displayName}"
        styleOutlineButton(binding.btnQuickTheme, theme)
        styleSolidButton(binding.btnImportBook, theme)

        binding.etSearch.setTextColor(theme.inkColor)
        binding.etSearch.setHintTextColor(theme.mutedColor)
        styleOutlineView(binding.etSearch, theme)

        binding.paperOverlay.isDarkPaper = theme.isDark
        binding.paperOverlay.grainIntensity = settings.grainIntensity
        binding.paperOverlay.warmLightIntensity = settings.warmLightIntensity
        binding.paperOverlay.showTwoPageSpine = false
        binding.paperOverlay.showReadingRuler = false
        binding.paperOverlay.bookProgressRatio = 0f
        binding.paperOverlay.autoTurnProgressRatio = 0f

        allBooks = repository.getBooks()
        val topBook = allBooks.firstOrNull()
        bindContinueReading(topBook, theme)
        applyFilterAndRender()

        // Pre-warm top book structure in background so tapping "Đọc tiếp" opens in <15ms!
        if (topBook != null && topBook.format == BookFormat.EPUB) {
            lifecycleScope.launch(Dispatchers.IO) {
                val f = java.io.File(topBook.localFilePath)
                if (f.exists()) {
                    runCatching {
                        com.xiaoxin.paperreader.parser.EpubParser.parse(applicationContext, topBook.id, f)
                    }
                }
            }
        }
    }

    private fun bindContinueReading(recent: BookItem?, theme: PaperTheme) {
        if (recent == null) {
            binding.cardContinueReading.visibility = View.GONE
            return
        }
        binding.cardContinueReading.visibility = View.VISIBLE
        binding.cardContinueReading.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 6f
            setColor(theme.surfaceColor)
            setStroke(2, theme.borderColor)
        }
        binding.tvContinueLabel.setTextColor(theme.mutedColor)
        binding.tvContinueTitle.text = recent.title
        binding.tvContinueTitle.setTextColor(theme.inkColor)

        val estRemainMin = (((100 - recent.progressPercent) / 100f) * (recent.wordCountEstimate / 220f))
            .toInt().coerceAtLeast(1)
        binding.tvContinueMeta.text =
            "${recent.author.ifBlank { recent.format.name }} • Đã đọc ${recent.progressPercent}% • Còn khoảng $estRemainMin phút (${recent.format.name})"
        binding.tvContinueMeta.setTextColor(theme.mutedColor)
        binding.progressContinue.progress = recent.progressPercent.coerceIn(2, 100)
        styleOutlineButton(binding.btnContinueNow, theme)

        val coverPath = recent.coverImagePath
        if (!coverPath.isNullOrBlank()) {
            val cached = BookMemoryCache.getCover(coverPath)
            if (cached != null && !cached.isRecycled) {
                binding.imgContinueCover.setImageBitmap(cached)
                binding.imgContinueCover.visibility = View.VISIBLE
                binding.tvContinueFormat.visibility = View.GONE
            } else {
                binding.imgContinueCover.visibility = View.GONE
                binding.tvContinueFormat.visibility = View.VISIBLE
                binding.tvContinueFormat.text = recent.format.name
                lifecycleScope.launch {
                    val bmp = withContext(Dispatchers.IO) {
                        BookMemoryCache.decodeAndCacheCover(coverPath)
                    }
                    if (bmp != null) {
                        binding.imgContinueCover.setImageBitmap(bmp)
                        binding.imgContinueCover.visibility = View.VISIBLE
                        binding.tvContinueFormat.visibility = View.GONE
                    }
                }
            }
        } else {
            binding.imgContinueCover.visibility = View.GONE
            binding.tvContinueFormat.visibility = View.VISIBLE
            binding.tvContinueFormat.text = recent.format.name
            binding.continueCoverBox.setBackgroundColor(
                runCatching { Color.parseColor(recent.coverColorHex) }.getOrDefault(theme.borderColor)
            )
        }

        binding.cardContinueReading.setOnClickListener { openBook(recent) }
        binding.btnContinueNow.setOnClickListener { openBook(recent) }
    }

    private fun applyFilterAndRender() {
        val theme = repository.getSettings().theme
        updateFilterChipStyles(theme)

        val filtered = allBooks.filter { book ->
            val matchFav = !onlyFavorites || book.isFavorite
            val matchFormat = selectedFilter == null || book.format == selectedFilter
            val matchSearch = searchQuery.isEmpty() ||
                book.title.contains(searchQuery, ignoreCase = true) ||
                book.author.contains(searchQuery, ignoreCase = true)
            matchFav && matchFormat && matchSearch
        }

        adapter.submitList(filtered, theme)
        binding.tvEmptyShelf.setTextColor(theme.mutedColor)
        binding.tvEmptyShelf.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun updateFilterChipStyles(theme: PaperTheme) {
        if (!onlyFavorites && selectedFilter == null) {
            styleSolidButton(binding.btnFilterAll, theme)
        } else {
            styleOutlineButton(binding.btnFilterAll, theme)
        }

        if (onlyFavorites) {
            styleSolidButton(binding.btnFilterFav, theme)
        } else {
            styleOutlineButton(binding.btnFilterFav, theme)
        }

        val map = listOf(
            BookFormat.EPUB to binding.btnFilterEpub,
            BookFormat.PDF to binding.btnFilterPdf,
            BookFormat.CBZ to binding.btnFilterCbz,
            BookFormat.TXT to binding.btnFilterTxt
        )
        for ((fmt, tv) in map) {
            if (!onlyFavorites && selectedFilter == fmt) {
                styleSolidButton(tv, theme)
            } else {
                styleOutlineButton(tv, theme)
            }
        }
    }

    private fun styleSolidButton(tv: android.widget.TextView, theme: PaperTheme) {
        tv.setTextColor(theme.paperColor)
        tv.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 6f
            setColor(theme.inkColor)
        }
    }

    private fun styleOutlineButton(tv: android.widget.TextView, theme: PaperTheme) {
        tv.setTextColor(theme.inkColor)
        styleOutlineView(tv, theme)
    }

    private fun styleOutlineView(v: View, theme: PaperTheme) {
        v.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 6f
            setColor(Color.TRANSPARENT)
            setStroke(2, theme.inkColor)
        }
    }

    private fun importAndOpenUri(uri: Uri, autoOpen: Boolean) {
        Toast.makeText(this, "Đang nạp sách tốc độ cao...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val imported = withContext(Dispatchers.IO) {
                runCatching { repository.importFromUri(uri) }.getOrNull()
            }
            if (imported != null) {
                refreshLibraryUi()
                if (autoOpen) {
                    openBook(imported)
                }
            } else {
                Toast.makeText(
                    this@MainActivity,
                    "Không thể đọc file này. Hãy chọn file EPUB, PDF, CBZ hoặc TXT hợp lệ.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun openBook(book: BookItem) {
        val intent = Intent(this, ReaderActivity::class.java).apply {
            putExtra(ReaderActivity.EXTRA_BOOK_ID, book.id)
        }
        startActivity(intent)
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    private fun showReadingStatsDialog() {
        val stats = repository.getReadingStats()
        val completedCount = allBooks.count { it.progressPercent >= 95 }
        val message = """
            • Hôm nay đã đọc: ${stats.todayMinutes} / ${stats.dailyGoalMinutes} phút
            • Chuỗi ngày duy trì (Streak): ${stats.streakDays} ngày liên tiếp
            • Tổng thời gian tích lũy: ${stats.totalMinutesRead} phút
            • Tổng số trang giấy đã lật: ${stats.totalPagesTurned} trang
            • Sách trong tủ: ${allBooks.size} cuốn (Đã hoàn thành: $completedCount)
        """.trimIndent()

        val goalChoices = intArrayOf(15, 30, 45, 60, 90)
        AlertDialog.Builder(this)
            .setTitle("📊 Thống Kê Đọc Sách (Reading Life)")
            .setMessage(message)
            .setNeutralButton("Đổi mục tiêu ngày") { _, _ ->
                val labels = goalChoices.map { "$it phút / ngày" }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle("Chọn mục tiêu đọc mỗi ngày")
                    .setItems(labels) { _, idx ->
                        repository.setDailyGoalMinutes(goalChoices[idx])
                        refreshLibraryUi()
                    }
                    .show()
            }
            .setPositiveButton("Đóng", null)
            .show()
    }

    private fun showClassicVaultDialog() {
        val classics = StarterBooks.getExtraClassics()
        val labels = classics.map { tpl ->
            val installed = allBooks.any { it.id == tpl.id }
            val tag = if (installed) "✓ Đã có" else "+ Thêm"
            "[$tag] ${tpl.title} — ${tpl.author}"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("📚 Kho Sách Kinh Điển Tích Hợp")
            .setItems(labels) { _, which ->
                val item = repository.addClassicTemplate(classics[which])
                refreshLibraryUi()
                openBook(item)
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun showBookOptionsDialog(book: BookItem) {
        val favLabel = if (book.isFavorite) "☆ Bỏ khỏi mục Yêu thích" else "★ Đánh dấu Yêu thích"
        val highlights = repository.getHighlights(book.id)
        val options = arrayOf(
            "📖 Mở đọc ngay",
            favLabel,
            "🖍 Xem trích dẫn & ghi chú (${highlights.size})",
            "↺ Đặt lại tiến độ về trang đầu",
            "🗑 Xóa khỏi tủ sách"
        )
        AlertDialog.Builder(this)
            .setTitle(book.title)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> openBook(book)
                    1 -> {
                        val fav = repository.toggleFavorite(book.id)
                        refreshLibraryUi()
                        Toast.makeText(
                            this,
                            if (fav) "Đã thêm vào Yêu thích" else "Đã bỏ Yêu thích",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    2 -> {
                        if (highlights.isEmpty()) {
                            Toast.makeText(this, "Chưa có đoạn tô sáng hay ghi chú nào", Toast.LENGTH_SHORT).show()
                        } else {
                            val text = highlights.joinToString("\n\n──────────\n\n") { h ->
                                val notePart = if (h.noteText.isNotBlank()) "\n📝 Ghi chú: ${h.noteText}" else ""
                                "“${h.selectedText}”$notePart"
                            }
                            AlertDialog.Builder(this)
                                .setTitle("Ghi chú: ${book.title}")
                                .setMessage(text)
                                .setNeutralButton("Chia sẻ / Xuất") { _, _ ->
                                    val share = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_SUBJECT, "Trích dẫn sách: ${book.title}")
                                        putExtra(Intent.EXTRA_TEXT, text)
                                    }
                                    startActivity(Intent.createChooser(share, "Xuất ghi chú sách"))
                                }
                                .setPositiveButton("Đóng", null)
                                .show()
                        }
                    }
                    3 -> {
                        repository.updateReadingProgress(book.id, 0, 0, book.totalPages, 0)
                        refreshLibraryUi()
                        Toast.makeText(this, "Đã đặt về trang đầu", Toast.LENGTH_SHORT).show()
                    }
                    4 -> {
                        repository.deleteBook(book.id)
                        refreshLibraryUi()
                        Toast.makeText(this, "Đã xóa khỏi tủ sách", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }
}
