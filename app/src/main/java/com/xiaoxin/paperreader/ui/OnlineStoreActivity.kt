package com.xiaoxin.paperreader.ui

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.xiaoxin.paperreader.databinding.ActivityOnlineStoreBinding
import com.xiaoxin.paperreader.databinding.ItemOnlineNovelBinding
import com.xiaoxin.paperreader.model.PaperTheme
import com.xiaoxin.paperreader.network.BatchDownloadManager
import com.xiaoxin.paperreader.network.BatchStatusSnapshot
import com.xiaoxin.paperreader.network.BookSourceId
import com.xiaoxin.paperreader.network.MultiSourceProviders
import com.xiaoxin.paperreader.network.RemoteBookEntry
import com.xiaoxin.paperreader.network.SourceCategory
import com.xiaoxin.paperreader.storage.BookMemoryCache
import com.xiaoxin.paperreader.storage.LibraryRepository
import com.xiaoxin.paperreader.storage.StarterBooks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

class OnlineStoreActivity : AppCompatActivity(), BatchDownloadManager.Listener {

    private lateinit var binding: ActivityOnlineStoreBinding
    private lateinit var repository: LibraryRepository
    private lateinit var adapter: NovelStoreAdapter

    private val localGithubNovels = ArrayList<RemoteBookEntry>(2600)
    private var displayedBooks: List<RemoteBookEntry> = emptyList()

    private var activeSource: BookSourceId = BookSourceId.GITHUB_EPUB
    private var activeCategories: List<SourceCategory> = emptyList()
    private var selectedCategoryId: String = "Xuyên Không"
    private var remotePage: Int = 1
    private var fetchJob: Job? = null

    private val singleDownloadingMap = ConcurrentHashMap<String, Int>()
    private var installedLookup: LibraryRepository.InstalledLookupIndex? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityOnlineStoreBinding.inflate(layoutInflater)
        setContentView(binding.root)

        BookMemoryCache.enableHighRefreshRate144Hz(this)
        val literata = BookMemoryCache.getAssetTypeface(this, "fonts/Literata.ttf")
        binding.tvStoreTitle.typeface = literata
        binding.tvStoreSubtitle.typeface = literata
        binding.tvStoreResultCount.typeface = literata
        binding.tvBatchStatus.typeface = literata

        repository = LibraryRepository(this)
        setupGrid()
        setupControls()
        applyThemeChrome()
        loadLocalGithubCatalogThenSelectSource(BookSourceId.GITHUB_EPUB)
    }

    override fun onResume() {
        super.onResume()
        BatchDownloadManager.addListener(this)
        refreshInstalledBookMap()
        adapter.notifyDataSetChanged()
    }

    override fun onPause() {
        super.onPause()
        BatchDownloadManager.removeListener(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        BookMemoryCache.trimMemory(level)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        (binding.rvStoreNovels.layoutManager as? GridLayoutManager)?.spanCount = computeColumns()
    }

    @Suppress("DEPRECATION")
    override fun finish() {
        super.finish()
        overridePendingTransition(0, 0)
    }

    private fun computeColumns(): Int =
        if (resources.configuration.screenWidthDp >= 780) 2 else 1

    private fun setupGrid() {
        adapter = NovelStoreAdapter()
        binding.rvStoreNovels.layoutManager = GridLayoutManager(this, computeColumns())
        binding.rvStoreNovels.setHasFixedSize(true)
        binding.rvStoreNovels.setItemViewCacheSize(18)
        binding.rvStoreNovels.adapter = adapter
    }

    private fun refreshInstalledBookMap() {
        installedLookup = repository.buildInstalledLookupIndex()
    }

    private fun setupControls() {
        binding.btnStoreBack.setOnClickListener { finish() }

        binding.btnCustomRepo.setOnClickListener {
            showExtraSourceMenuDialog()
        }

        binding.btnDownloadAll.setOnClickListener {
            showDownloadAllBatchDialog()
        }

        binding.btnBatchPause.setOnClickListener {
            BatchDownloadManager.togglePause(this)
        }

        binding.btnBatchCancel.setOnClickListener {
            BatchDownloadManager.cancelAll()
            Toast.makeText(this, "Đã dừng hàng đợi tải hàng loạt", Toast.LENGTH_SHORT).show()
        }

        val sourcePairs = listOf(
            BookSourceId.GITHUB_EPUB to binding.srcGithubEpub,
            BookSourceId.TRUYENFULL to binding.srcTruyenFull,
            BookSourceId.GITHUB_UTEBOOK to binding.srcUteBook,
            BookSourceId.DILIB_VN to binding.srcDilib
        )
        for ((src, view) in sourcePairs) {
            view.setOnClickListener {
                if (activeSource != src) {
                    binding.etStoreSearch.setText("")
                    switchSource(src)
                }
            }
        }

        binding.btnSearchGo.setOnClickListener {
            remotePage = 1
            reloadCurrentSourceData()
        }

        binding.etStoreSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                remotePage = 1
                reloadCurrentSourceData()
                true
            } else false
        }

        binding.etStoreSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (activeSource == BookSourceId.GITHUB_EPUB || activeSource == BookSourceId.GITHUB_UTEBOOK) {
                    filterLocalOrCachedList()
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        binding.btnPrevSourcePage.setOnClickListener {
            if (remotePage > 1) {
                remotePage--
                reloadCurrentSourceData()
            }
        }
        binding.btnNextSourcePage.setOnClickListener {
            remotePage++
            reloadCurrentSourceData()
        }
    }

    private fun loadLocalGithubCatalogThenSelectSource(initialSource: BookSourceId) {
        refreshInstalledBookMap()
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val list = ArrayList<RemoteBookEntry>(2600)

                val customPrefs = getSharedPreferences("custom_gh_store", Context.MODE_PRIVATE)
                val customRaw = customPrefs.getString("custom_entries_json", null)
                if (!customRaw.isNullOrBlank()) {
                    runCatching {
                        val cArr = JSONArray(customRaw)
                        for (i in 0 until cArr.length()) {
                            val o = cArr.getJSONObject(i)
                            val t = o.getString("t")
                            val a = o.optString("a", "GitHub Custom")
                            val g = o.optString("g", "Xuyên Không")
                            val u = o.getString("u")
                            list.add(
                                RemoteBookEntry(
                                    source = BookSourceId.GITHUB_EPUB,
                                    title = t,
                                    author = a,
                                    genre = g,
                                    sizeBytes = o.optLong("s", 0L),
                                    actionUrl = u,
                                    formatBadge = u.substringAfterLast('.', "EPUB").uppercase(Locale.ROOT).take(4),
                                    searchKey = stripVietnamese("$t $a $g")
                                )
                            )
                        }
                    }
                }

                // Instant RAM-cached load of 2,154 bundled GitHub EPUB novels (<1ms on revisit!)
                list.addAll(BookMemoryCache.getOrLoadBundledGithubCatalog(this@OnlineStoreActivity))
                list
            }
            localGithubNovels.clear()
            localGithubNovels.addAll(loaded)
            switchSource(initialSource)
        }
    }

    private fun switchSource(newSource: BookSourceId) {
        activeSource = newSource
        remotePage = 1
        activeCategories = MultiSourceProviders.getCategoriesForSource(newSource)
        selectedCategoryId = activeCategories.firstOrNull()?.id ?: ""
        binding.tvStoreSubtitle.text = newSource.subtitle
        rebuildCategoryChips()
        applyThemeChrome()
        reloadCurrentSourceData()
    }

    private fun rebuildCategoryChips() {
        val theme = repository.getSettings().theme
        val container = binding.categoryChipContainer
        container.removeAllViews()
        val density = resources.displayMetrics.density

        for (cat in activeCategories) {
            val chip = TextView(this).apply {
                text = cat.label
                textSize = 12f
                gravity = android.view.Gravity.CENTER
                setPadding((13 * density).toInt(), 0, (13 * density).toInt(), 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    (34 * density).toInt()
                ).apply {
                    marginEnd = (7 * density).toInt()
                }
                if (cat.id == selectedCategoryId) {
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    styleSolid(this, theme)
                } else {
                    styleOutline(this, theme)
                }
                setOnClickListener {
                    selectedCategoryId = cat.id
                    remotePage = 1
                    rebuildCategoryChips()
                    reloadCurrentSourceData()
                }
            }
            container.addView(chip)
        }
    }

    private var cachedRemoteSourceList: List<RemoteBookEntry> = emptyList()

    private fun reloadCurrentSourceData() {
        fetchJob?.cancel()
        val theme = repository.getSettings().theme

        if (activeSource == BookSourceId.GITHUB_EPUB) {
            binding.btnPrevSourcePage.visibility = View.GONE
            binding.btnNextSourcePage.visibility = View.GONE
            filterLocalOrCachedList()
            return
        }

        if (activeSource == BookSourceId.GITHUB_UTEBOOK) {
            binding.btnPrevSourcePage.visibility = View.GONE
            binding.btnNextSourcePage.visibility = View.GONE
            fetchJob = lifecycleScope.launch {
                val loadedUte = withContext(Dispatchers.IO) {
                    MultiSourceProviders.fetchUteBookEntries(this@OnlineStoreActivity, selectedCategoryId)
                }
                cachedRemoteSourceList = loadedUte
                filterLocalOrCachedList()
            }
            return
        }

        val queryRaw = binding.etStoreSearch.text?.toString()?.trim().orEmpty()
        binding.tvStoreResultCount.text = "⏳ Đang kết nối ${activeSource.shortName} (Trang $remotePage)..."
        binding.tvStoreEmpty.visibility = View.GONE

        val supportsPaging = activeSource in setOf(BookSourceId.TRUYENFULL, BookSourceId.DILIB_VN)
        binding.btnPrevSourcePage.visibility = if (supportsPaging && remotePage > 1) View.VISIBLE else View.GONE
        binding.btnNextSourcePage.visibility = if (supportsPaging) View.VISIBLE else View.GONE

        fetchJob = lifecycleScope.launch {
            val fetched = withContext(Dispatchers.IO) {
                when (activeSource) {
                    BookSourceId.TRUYENFULL -> MultiSourceProviders.fetchTruyenFullList(selectedCategoryId, queryRaw, remotePage)
                    BookSourceId.DILIB_VN -> MultiSourceProviders.fetchDilibList(selectedCategoryId, queryRaw, remotePage)
                    BookSourceId.GITHUB_UTEBOOK, BookSourceId.GITHUB_EPUB -> emptyList()
                }
            }

            cachedRemoteSourceList = fetched
            displayedBooks = fetched
            binding.tvStoreResultCount.text =
                "Nguồn ${activeSource.shortName} • Trang $remotePage • Tìm thấy ${fetched.size} đầu sách (Bấm ⬇ Tải tất cả để gom hàng loạt)"
            binding.tvStoreEmpty.visibility = if (fetched.isEmpty()) View.VISIBLE else View.GONE
            adapter.submit(fetched, theme)
            binding.rvStoreNovels.scrollToPosition(0)
        }
    }

    private fun filterLocalOrCachedList() {
        val theme = repository.getSettings().theme
        val qNorm = stripVietnamese(binding.etStoreSearch.text?.toString()?.trim().orEmpty())

        if (activeSource == BookSourceId.GITHUB_UTEBOOK) {
            val filtered = if (qNorm.isEmpty()) {
                cachedRemoteSourceList
            } else {
                cachedRemoteSourceList.filter { it.searchKey.contains(qNorm) }
            }
            displayedBooks = filtered
            binding.tvStoreResultCount.text =
                "Kho GitHub UTEBook • Hiển thị ${filtered.size} bộ truyện dịch"
            binding.tvStoreEmpty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
            adapter.submit(filtered, theme)
            return
        }

        val filtered = if (qNorm.isEmpty() && selectedCategoryId == "ALL") {
            localGithubNovels.toList()
        } else {
            localGithubNovels.filter { item ->
                val matchCat = if (qNorm.isNotEmpty() && selectedCategoryId == "ALL") {
                    true
                } else {
                    selectedCategoryId == "ALL" || item.genre == selectedCategoryId
                }
                val matchQ = qNorm.isEmpty() || item.searchKey.contains(qNorm)
                matchCat && matchQ
            }
        }
        displayedBooks = filtered
        val catLabel = activeCategories.firstOrNull { it.id == selectedCategoryId }?.label ?: selectedCategoryId
        binding.tvStoreResultCount.text =
            "Đang hiển thị ${filtered.size} bộ ($catLabel)  •  Tổng kho GitHub EPUB: ${localGithubNovels.size} bộ"
        binding.tvStoreEmpty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        adapter.submit(filtered, theme)
    }

    // --- Batch "Download All" Feature ---
    private fun showDownloadAllBatchDialog() {
        refreshInstalledBookMap()
        val lookup = installedLookup
        val missingBooks = displayedBooks.filter { b ->
            lookup?.findBookId(b.actionUrl, b.title) == null
        }

        if (missingBooks.isEmpty()) {
            Toast.makeText(
                this,
                "Tất cả sách trong danh sách đang hiển thị đều đã có trong tủ sách của bạn!",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val totalMissing = missingBooks.size
        val options = mutableListOf<Pair<String, Int>>()
        if (totalMissing > 15) options.add("⬇ Tải nhanh 15 cuốn đầu tiên chưa có" to 15)
        if (totalMissing > 40) options.add("⬇ Tải 40 cuốn đầu tiên chưa có" to 40)
        if (totalMissing > 100) options.add("⬇ Tải 100 cuốn đầu tiên chưa có" to 100)
        if (totalMissing > 300) options.add("⬇ Tải 300 cuốn đầu tiên chưa có" to 300)
        options.add("🚀 Tải TẤT CẢ danh sách đang hiện ($totalMissing cuốn) chạy nền" to totalMissing)

        val labels = options.map { it.first }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("⬇ Tải Hàng Loạt Vào Tủ Sách (${activeSource.shortName})")
            .setItems(labels) { _, which ->
                val count = options[which].second
                val batchToQueue = missingBooks.take(count)
                BatchDownloadManager.enqueueBooks(this, batchToQueue)
                Toast.makeText(
                    this,
                    "🚀 Đã đưa ${batchToQueue.size} cuốn vào hàng đợi tải nền 3 luồng! Bạn có thể quay ra đọc sách ngay trong lúc chờ.",
                    Toast.LENGTH_LONG
                ).show()
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    // --- BatchDownloadManager.Listener callbacks ---
    override fun onBatchProgress(status: BatchStatusSnapshot) {
        if (!status.isRunning && status.totalQueued == 0) {
            binding.batchBanner.visibility = View.GONE
            return
        }
        if (!status.isRunning && status.completedCount + status.failedCount >= status.totalQueued && status.totalQueued > 0) {
            binding.batchBanner.visibility = View.VISIBLE
            binding.tvBatchStatus.text =
                "✓ Hoàn tất tải hàng loạt: Đã nạp ${status.completedCount}/${status.totalQueued} cuốn vào tủ sách!"
            binding.progressBatch.max = status.totalQueued.coerceAtLeast(1)
            binding.progressBatch.progress = status.totalQueued
            binding.btnBatchPause.visibility = View.GONE
            binding.btnBatchCancel.text = "Ẩn"
            return
        }

        binding.batchBanner.visibility = View.VISIBLE
        binding.btnBatchPause.visibility = View.VISIBLE
        binding.btnBatchCancel.text = "✕ Dừng"
        binding.btnBatchPause.text = if (status.isPaused) "▶ Tiếp tục" else "⏸ Tạm dừng"
        val done = status.completedCount + status.failedCount
        binding.progressBatch.max = status.totalQueued.coerceAtLeast(1)
        binding.progressBatch.progress = done.coerceAtMost(binding.progressBatch.max)

        val stateTag = if (status.isPaused) "⏸ Đang tạm dừng" else "⚡ Đang tải nền (3 luồng)"
        binding.tvBatchStatus.text =
            "$stateTag: ${status.completedCount}/${status.totalQueued} cuốn  •  ${status.currentTitle}"
    }

    override fun onSingleItemProgress(actionUrl: String, percent: Int?) {
        adapter.notifyItemChangedByUrl(actionUrl)
    }

    override fun onBookImported(title: String) {
        refreshInstalledBookMap()
        adapter.notifyItemChangedByTitle(title)
    }

    // --- Single Book Download & Auto-Open ---
    private fun downloadAndOpenSingle(entry: RemoteBookEntry) {
        val key = entry.actionUrl
        if (singleDownloadingMap.containsKey(key) || BatchDownloadManager.getItemProgress(key) != null) return

        // Never re-download an already installed book — open local copy immediately!
        val existingId = installedLookup?.findBookId(entry.actionUrl, entry.title)
            ?: repository.findExistingBook(sourceUrl = entry.actionUrl, candidateTitle = entry.title)?.id
        if (existingId != null) {
            Toast.makeText(this, "✓ Sách đã có sẵn trong tủ — mở đọc ngay!", Toast.LENGTH_SHORT).show()
            openBookInReader(existingId)
            return
        }

        singleDownloadingMap[key] = 1
        adapter.notifyItemChangedByUrl(key)

        lifecycleScope.launch {
            val imported = withContext(Dispatchers.IO) {
                val payload = runCatching {
                    MultiSourceProviders.downloadBookToTemp(
                        context = this@OnlineStoreActivity,
                        cacheDir = cacheDir,
                        entry = entry,
                        maxTruyenFullChapters = 120
                    ) { pct ->
                        singleDownloadingMap[key] = pct
                        launch(Dispatchers.Main) {
                            if (!isFinishing && !isDestroyed) {
                                adapter.notifyItemChangedByUrl(key)
                            }
                        }
                    }
                }.getOrNull()
                if (payload != null) {
                    repository.importDownloadedFile(
                        tempFile = payload.file,
                        extHint = payload.ext,
                        fallbackTitle = payload.resolvedTitle,
                        fallbackAuthor = payload.resolvedAuthor,
                        sourceUrl = entry.actionUrl,
                        storeTitle = entry.title
                    )
                } else null
            }

            singleDownloadingMap.remove(key)
            refreshInstalledBookMap()
            adapter.notifyItemChangedByUrl(key)

            if (imported != null) {
                Toast.makeText(
                    this@OnlineStoreActivity,
                    "✓ Đã tải xong: ${imported.title}",
                    Toast.LENGTH_SHORT
                ).show()
                openBookInReader(imported.id)
            } else {
                Toast.makeText(
                    this@OnlineStoreActivity,
                    "Không tải được cuốn này (có thể link gốc tạm gián đoạn), hãy thử cuốn khác nhé!",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun openBookInReader(bookId: String) {
        val intent = Intent(this, ReaderActivity::class.java).apply {
            putExtra(ReaderActivity.EXTRA_BOOK_ID, bookId)
        }
        startActivity(intent)
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    private fun showExtraSourceMenuDialog() {
        val choices = arrayOf(
            "🔗 Quét thêm bất kỳ Repo GitHub mới (owner/repo) hoặc dán Link .EPUB/.PDF/.TXT",
            "📜 Kho tác phẩm Văn học Kinh điển tích hợp sẵn (Offline)",
            "🔄 Kiểm tra & Tải bản cập nhật App mới nhất từ GitHub Releases"
        )
        AlertDialog.Builder(this)
            .setTitle("🔗 Mở Rộng Nguồn Sách & Tiện Ích")
            .setItems(choices) { _, which ->
                when (which) {
                    0 -> showCustomGitHubRepoDialog()
                    1 -> showClassicVaultDialog()
                    2 -> {
                        runCatching {
                            startActivity(
                                Intent(
                                    Intent.ACTION_VIEW,
                                    Uri.parse("https://github.com/hguy93566-sys/xiaoxin-12.7-paper-reader/releases/latest/download/XiaoxinPaperReader-12.7Pro.apk")
                                )
                            )
                        }
                    }
                }
            }
            .show()
    }

    private fun showCustomGitHubRepoDialog() {
        val input = EditText(this).apply {
            hint = "VD: huyhok56/thuviensach hoặc link file .epub/.pdf/.txt"
            setPadding(42, 32, 42, 32)
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("🔗 Nạp Kho Sách GitHub Hoặc Link Trực Tiếp")
            .setMessage("Nhập tên bất kỳ kho GitHub công khai nào dạng owner/repo, hoặc dán thẳng đường dẫn tới file sách:")
            .setView(input)
            .setPositiveButton("Quét & Nạp") { _, _ ->
                val raw = input.text?.toString()?.trim().orEmpty()
                if (raw.isNotBlank()) importCustomRepoOrUrl(raw)
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun importCustomRepoOrUrl(rawInput: String) {
        if (rawInput.startsWith("http") &&
            rawInput.substringBefore('?').lowercase().let {
                it.endsWith(".epub") || it.endsWith(".txt") || it.endsWith(".pdf") || it.endsWith(".cbz")
            }
        ) {
            val rawUrl = rawInput.replace("github.com/", "raw.githubusercontent.com/").replace("/blob/", "/")
            val titleGuess = Uri.decode(rawUrl.substringAfterLast('/').substringBeforeLast('.'))
            val ext = rawUrl.substringAfterLast('.', "epub").substringBefore('?').uppercase(Locale.ROOT).take(4)
            val entry = RemoteBookEntry(
                source = BookSourceId.GITHUB_EPUB,
                title = titleGuess.ifBlank { "Sách từ Link" },
                author = "Link Trực Tiếp",
                genre = "Xuyên Không",
                sizeBytes = 0L,
                actionUrl = rawUrl,
                formatBadge = ext,
                searchKey = stripVietnamese(titleGuess)
            )
            saveCustomEntries(listOf(entry))
            localGithubNovels.add(0, entry)
            switchSource(BookSourceId.GITHUB_EPUB)
            downloadAndOpenSingle(entry)
            return
        }

        val cleanRepo = rawInput
            .removePrefix("https://github.com/")
            .removePrefix("http://github.com/")
            .trim('/')
            .split('/')
            .take(2)
            .joinToString("/")

        if (!cleanRepo.contains('/')) {
            Toast.makeText(this, "Hãy nhập đúng định dạng owner/repo", Toast.LENGTH_LONG).show()
            return
        }

        Toast.makeText(this, "Đang quét kho GitHub $cleanRepo...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            var rateLimited = false
            val foundEntries = withContext(Dispatchers.IO) {
                runCatching {
                    val api = "https://api.github.com/repos/$cleanRepo/git/trees/HEAD?recursive=1"
                    val conn = (URL(api).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 10_000
                        readTimeout = 15_000
                        setRequestProperty("User-Agent", "Mozilla/5.0")
                    }
                    if (conn.responseCode == 403) {
                        rateLimited = true
                        conn.disconnect()
                        return@runCatching null
                    }
                    val root = JSONObject(conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
                    val tree = root.getJSONArray("tree")
                    val discovered = ArrayList<RemoteBookEntry>()
                    val validExts = setOf("epub", "txt", "pdf", "cbz")
                    for (i in 0 until tree.length()) {
                        val node = tree.getJSONObject(i)
                        val p = node.optString("path", "")
                        val ext = p.substringAfterLast('.', "").lowercase()
                        if (ext in validExts && !p.lowercase().endsWith("readme.txt") && !p.lowercase().endsWith("requirements.txt")) {
                            val size = node.optLong("size", 0L)
                            if (size < 512L) continue
                            val encPath = p.split('/').joinToString("/") { Uri.encode(it) }
                            val rawFileUrl = "https://raw.githubusercontent.com/$cleanRepo/HEAD/$encPath"
                            val fileTitle = p.substringAfterLast('/').substringBeforeLast('.').replace('_', ' ').trim()
                            val parentFolder = p.substringBeforeLast('/', "").substringAfterLast('/')
                            val displayTitle = if (parentFolder.isNotBlank() && parentFolder !in setOf("epub", "book", "books")) {
                                "$parentFolder — $fileTitle"
                            } else fileTitle

                            discovered.add(
                                RemoteBookEntry(
                                    source = BookSourceId.GITHUB_EPUB,
                                    title = displayTitle.take(120),
                                    author = "GitHub: $cleanRepo",
                                    genre = "Xuyên Không",
                                    sizeBytes = size,
                                    actionUrl = rawFileUrl,
                                    formatBadge = ext.uppercase(Locale.ROOT),
                                    searchKey = stripVietnamese("$displayTitle $cleanRepo")
                                )
                            )
                            if (discovered.size >= 300) break
                        }
                    }
                    discovered
                }.getOrNull()
            }

            if (isFinishing || isDestroyed) return@launch
            if (rateLimited) {
                Toast.makeText(
                    this@OnlineStoreActivity,
                    "GitHub API đang giới hạn quét tự động (60 lần/giờ). Bạn có thể dán thẳng link file .epub/.txt hoặc tải không giới hạn ở 4 kho chính!",
                    Toast.LENGTH_LONG
                ).show()
            } else if (foundEntries.isNullOrEmpty()) {
                Toast.makeText(this@OnlineStoreActivity, "Không tìm thấy file sách trong $cleanRepo", Toast.LENGTH_LONG).show()
            } else {
                saveCustomEntries(foundEntries)
                localGithubNovels.addAll(0, foundEntries)
                switchSource(BookSourceId.GITHUB_EPUB)
                Toast.makeText(this@OnlineStoreActivity, "✓ Đã nạp thêm ${foundEntries.size} sách từ $cleanRepo!", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun saveCustomEntries(newOnes: List<RemoteBookEntry>) {
        val prefs = getSharedPreferences("custom_gh_store", Context.MODE_PRIVATE)
        val existingArr = runCatching {
            JSONArray(prefs.getString("custom_entries_json", "[]") ?: "[]")
        }.getOrDefault(JSONArray())

        val merged = JSONArray()
        newOnes.take(250).forEach { e ->
            merged.put(JSONObject().apply {
                put("t", e.title)
                put("a", e.author)
                put("g", e.genre)
                put("s", e.sizeBytes)
                put("u", e.actionUrl)
            })
        }
        for (i in 0 until minOf(existingArr.length(), 250)) {
            merged.put(existingArr.getJSONObject(i))
        }
        prefs.edit().putString("custom_entries_json", merged.toString()).apply()
    }

    private fun showClassicVaultDialog() {
        val classics = StarterBooks.getExtraClassics()
        val allLocal = repository.getBooks()
        val labels = classics.map { tpl ->
            val installed = allLocal.any { it.id == tpl.id }
            val tag = if (installed) "✓ Đã có" else "+ Thêm"
            "[$tag] ${tpl.title} — ${tpl.author}"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("📜 Tác Phẩm Văn Học Kinh Điển")
            .setItems(labels) { _, which ->
                val item = repository.addClassicTemplate(classics[which])
                openBookInReader(item.id)
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun applyThemeChrome() {
        val settings = repository.getSettings()
        val theme = settings.theme

        window.statusBarColor = theme.paperColor
        window.navigationBarColor = theme.paperColor
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !theme.isDark
            isAppearanceLightNavigationBars = !theme.isDark
        }

        binding.storeRoot.setBackgroundColor(theme.paperColor)
        binding.tvStoreTitle.setTextColor(theme.inkColor)
        binding.tvStoreSubtitle.setTextColor(theme.mutedColor)
        binding.tvStoreResultCount.setTextColor(theme.mutedColor)
        binding.tvStoreEmpty.setTextColor(theme.mutedColor)
        binding.storeDivider.setBackgroundColor(theme.inkColor)

        binding.batchBanner.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 6f
            setColor(theme.surfaceColor)
            setStroke(2, theme.inkColor)
        }
        binding.tvBatchStatus.setTextColor(theme.inkColor)
        styleOutline(binding.btnBatchPause, theme)
        styleOutline(binding.btnBatchCancel, theme)

        styleOutline(binding.btnStoreBack, theme)
        styleOutline(binding.btnCustomRepo, theme)
        styleSolid(binding.btnDownloadAll, theme)
        styleSolid(binding.btnSearchGo, theme)
        styleOutline(binding.btnPrevSourcePage, theme)
        styleOutline(binding.btnNextSourcePage, theme)

        val srcPairs = listOf(
            BookSourceId.GITHUB_EPUB to binding.srcGithubEpub,
            BookSourceId.TRUYENFULL to binding.srcTruyenFull,
            BookSourceId.GITHUB_UTEBOOK to binding.srcUteBook,
            BookSourceId.DILIB_VN to binding.srcDilib
        )
        for ((src, tv) in srcPairs) {
            if (activeSource == src) styleSolid(tv, theme) else styleOutline(tv, theme)
        }

        binding.etStoreSearch.setTextColor(theme.inkColor)
        binding.etStoreSearch.setHintTextColor(theme.mutedColor)
        binding.etStoreSearch.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 6f
            setColor(Color.TRANSPARENT)
            setStroke(2, theme.inkColor)
        }

        binding.paperOverlay.isDarkPaper = theme.isDark
        binding.paperOverlay.grainIntensity = settings.grainIntensity
        binding.paperOverlay.warmLightIntensity = settings.warmLightIntensity
        binding.paperOverlay.showTwoPageSpine = false
    }

    private fun styleSolid(tv: TextView, theme: PaperTheme) {
        tv.setTextColor(theme.paperColor)
        tv.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 6f
            setColor(theme.inkColor)
        }
    }

    private fun styleOutline(tv: TextView, theme: PaperTheme) {
        tv.setTextColor(theme.inkColor)
        tv.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 6f
            setColor(Color.TRANSPARENT)
            setStroke(2, theme.inkColor)
        }
    }

    private fun stripVietnamese(s: String): String = BookMemoryCache.fastFoldVietnamese(s)

    inner class NovelStoreAdapter : RecyclerView.Adapter<NovelStoreAdapter.NovelVH>() {
        private val items = ArrayList<RemoteBookEntry>()
        private val urlIndexMap = HashMap<String, Int>(2600)
        private val titleIndexMap = HashMap<String, Int>(2600)
        private var theme: PaperTheme = PaperTheme.CARTA_1200
        private val swatchPalette = listOf("#C8BFA8", "#B7C4B8", "#C9B8B2", "#B6BFC9", "#CDBF9E", "#C1B7C6")

        fun submit(newList: List<RemoteBookEntry>, activeTheme: PaperTheme) {
            items.clear()
            items.addAll(newList)
            urlIndexMap.clear()
            titleIndexMap.clear()
            newList.forEachIndexed { idx, entry ->
                urlIndexMap[entry.actionUrl] = idx
                titleIndexMap[entry.title.trim().lowercase(Locale.ROOT)] = idx
            }
            theme = activeTheme
            notifyDataSetChanged()
        }

        fun notifyItemChangedByUrl(url: String) {
            val idx = urlIndexMap[url] ?: -1
            if (idx in 0 until items.size) notifyItemChanged(idx)
        }

        fun notifyItemChangedByTitle(title: String) {
            val idx = titleIndexMap[title.trim().lowercase(Locale.ROOT)] ?: -1
            if (idx in 0 until items.size) {
                notifyItemChanged(idx)
            } else {
                notifyDataSetChanged()
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): NovelVH {
            val b = ItemOnlineNovelBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            b.tvNovelTitle.typeface = BookMemoryCache.getAssetTypeface(parent.context, "fonts/Literata.ttf")
            return NovelVH(b)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: NovelVH, position: Int) {
            holder.bind(items[position])
        }

        inner class NovelVH(private val b: ItemOnlineNovelBinding) : RecyclerView.ViewHolder(b.root) {
            fun bind(item: RemoteBookEntry) {
                b.novelCardRoot.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 6f
                    setColor(theme.surfaceColor)
                    setStroke(2, theme.borderColor)
                }

                val sizeInfo = if (item.sizeBytes > 0L) {
                    String.format(Locale.US, "%.1f MB", item.sizeBytes / 1_048_576.0)
                } else {
                    item.source.shortName.substringAfter(' ')
                }

                b.tvNovelGenreAndSize.text = "${item.genre}  •  $sizeInfo"
                b.tvNovelGenreAndSize.setTextColor(theme.mutedColor)

                b.tvNovelTitle.text = item.title
                b.tvNovelTitle.setTextColor(theme.inkColor)

                b.tvNovelAuthor.text = "Tác giả: ${item.author}"
                b.tvNovelAuthor.setTextColor(theme.mutedColor)

                b.tvNovelBadge.text = item.formatBadge
                val swatchHex = swatchPalette[Math.abs(item.title.hashCode()) % swatchPalette.size]
                b.novelSwatch.setBackgroundColor(
                    if (theme.isDark) Color.rgb(48, 47, 43) else Color.parseColor(swatchHex)
                )
                b.tvNovelBadge.setTextColor(if (theme.isDark) theme.inkColor else Color.parseColor("#1A1A18"))

                val dlPct = singleDownloadingMap[item.actionUrl]
                    ?: BatchDownloadManager.getItemProgress(item.actionUrl)
                val installed = installedLookup?.findBookId(item.actionUrl, item.title) != null

                when {
                    dlPct != null -> {
                        b.btnDownloadNovel.text = "⏳ Đang tải $dlPct%"
                        styleOutline(b.btnDownloadNovel, theme)
                    }
                    installed -> {
                        b.btnDownloadNovel.text = "✓ Đã tải • Đọc →"
                        styleSolid(b.btnDownloadNovel, theme)
                    }
                    else -> {
                        b.btnDownloadNovel.text = "⬇ Tải & Đọc"
                        styleOutline(b.btnDownloadNovel, theme)
                    }
                }

                b.btnDownloadNovel.setOnClickListener { downloadAndOpenSingle(item) }
                b.novelCardRoot.setOnClickListener { downloadAndOpenSingle(item) }
            }
        }
    }
}
