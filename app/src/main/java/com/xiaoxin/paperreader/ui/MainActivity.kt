package com.xiaoxin.paperreader.ui

import android.content.Intent
import android.content.res.Configuration
import android.graphics.BitmapFactory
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
import com.xiaoxin.paperreader.storage.LibraryRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var repository: LibraryRepository
    private lateinit var adapter: BookAdapter

    private var allBooks: List<BookItem> = emptyList()
    private var selectedFilter: BookFormat? = null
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

        repository = LibraryRepository(this)
        setupGrid()
        setupActions()

        // Handle "Open With" from Lenovo ZUI File Manager / Browser
        if (intent?.action == Intent.ACTION_VIEW && intent.data != null) {
            val incomingUri = intent.data!!
            intent.data = null
            importAndOpenUri(incomingUri, autoOpen = true)
        }
    }

    override fun onResume() {
        super.onResume()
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
        binding.rvBooks.layoutManager = GridLayoutManager(this, computeIdealColumns())
        binding.rvBooks.adapter = adapter
    }

    private fun updateSpanCount() {
        (binding.rvBooks.layoutManager as? GridLayoutManager)?.spanCount = computeIdealColumns()
    }

    private fun computeIdealColumns(): Int {
        val screenWidthDp = resources.configuration.screenWidthDp
        return when {
            screenWidthDp >= 980 -> 5 // Xiaoxin Pad Pro 12.7 Landscape
            screenWidthDp >= 720 -> 4 // Xiaoxin Pad Pro 12.7 Portrait / Large Window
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
                    "text/plain",
                    "application/octet-stream",
                    "*/*"
                )
            )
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

        binding.btnFilterAll.setOnClickListener { setFormatFilter(null) }
        binding.btnFilterEpub.setOnClickListener { setFormatFilter(BookFormat.EPUB) }
        binding.btnFilterPdf.setOnClickListener { setFormatFilter(BookFormat.PDF) }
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
        selectedFilter = format
        applyFilterAndRender()
    }

    private fun refreshLibraryUi() {
        val settings = repository.getSettings()
        val theme = settings.theme

        // Apply E-Ink Paper Theme to System Bars & Bookshelf
        window.statusBarColor = theme.paperColor
        window.navigationBarColor = theme.paperColor
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !theme.isDark
            isAppearanceLightNavigationBars = !theme.isDark
        }

        binding.rootContainer.setBackgroundColor(theme.paperColor)
        binding.tvAppHeaderTitle.setTextColor(theme.inkColor)
        binding.tvAppHeaderSubtitle.setTextColor(theme.mutedColor)
        binding.dividerTop.setBackgroundColor(theme.inkColor)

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

        allBooks = repository.getBooks()
        bindContinueReading(allBooks.firstOrNull(), theme)
        applyFilterAndRender()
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
        binding.tvContinueMeta.text =
            "${recent.author.ifBlank { recent.format.name }} • Đã đọc ${recent.progressPercent}% (${recent.format.name})"
        binding.tvContinueMeta.setTextColor(theme.mutedColor)
        binding.progressContinue.progress = recent.progressPercent.coerceIn(2, 100)
        styleOutlineButton(binding.btnContinueNow, theme)

        val coverFile = recent.coverImagePath?.let { File(it) }?.takeIf { it.exists() }
        if (coverFile != null) {
            val bmp = runCatching { BitmapFactory.decodeFile(coverFile.absolutePath) }.getOrNull()
            if (bmp != null) {
                binding.imgContinueCover.setImageBitmap(bmp)
                binding.imgContinueCover.visibility = View.VISIBLE
                binding.tvContinueFormat.visibility = View.GONE
            } else {
                binding.imgContinueCover.visibility = View.GONE
                binding.tvContinueFormat.visibility = View.VISIBLE
                binding.tvContinueFormat.text = recent.format.name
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
            val matchFormat = selectedFilter == null || book.format == selectedFilter
            val matchSearch = searchQuery.isEmpty() ||
                book.title.contains(searchQuery, ignoreCase = true) ||
                book.author.contains(searchQuery, ignoreCase = true)
            matchFormat && matchSearch
        }

        adapter.submitList(filtered, theme)
        binding.tvEmptyShelf.setTextColor(theme.mutedColor)
        binding.tvEmptyShelf.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun updateFilterChipStyles(theme: PaperTheme) {
        val map = listOf(
            null to binding.btnFilterAll,
            BookFormat.EPUB to binding.btnFilterEpub,
            BookFormat.PDF to binding.btnFilterPdf,
            BookFormat.TXT to binding.btnFilterTxt
        )
        for ((fmt, tv) in map) {
            if (selectedFilter == fmt) {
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
        Toast.makeText(this, "Đang nạp sách vào tủ giấy...", Toast.LENGTH_SHORT).show()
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
                    "Không thể đọc file này. Hãy chọn file EPUB, PDF hoặc TXT hợp lệ.",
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
        overridePendingTransition(0, 0) // Instant E-Ink transition without LCD slide animation
    }

    private fun showBookOptionsDialog(book: BookItem) {
        val options = arrayOf(
            "Mở đọc ngay",
            "Đặt lại tiến độ về trang đầu",
            "Xóa khỏi tủ sách"
        )
        AlertDialog.Builder(this)
            .setTitle(book.title)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> openBook(book)
                    1 -> {
                        repository.updateReadingProgress(book.id, 0, 0, book.totalPages, 0)
                        refreshLibraryUi()
                        Toast.makeText(this, "Đã đặt về trang đầu", Toast.LENGTH_SHORT).show()
                    }
                    2 -> {
                        repository.deleteBook(book.id)
                        refreshLibraryUi()
                        Toast.makeText(this, "Đã xóa khỏi tủ sách", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }
}
