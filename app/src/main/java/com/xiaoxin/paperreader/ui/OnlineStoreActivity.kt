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
import android.widget.EditText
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
import com.xiaoxin.paperreader.storage.BookMemoryCache
import com.xiaoxin.paperreader.storage.LibraryRepository
import com.xiaoxin.paperreader.storage.StarterBooks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class OnlineNovelEntry(
    val title: String,
    val author: String,
    val genre: String,
    val sizeBytes: Long,
    val urlOrRepoPath: String,
    val searchKey: String
)

class OnlineStoreActivity : AppCompatActivity() {

    private lateinit var binding: ActivityOnlineStoreBinding
    private lateinit var repository: LibraryRepository
    private lateinit var adapter: NovelStoreAdapter

    private val allNovels = ArrayList<OnlineNovelEntry>(2600)
    private var selectedGenre: String = "Xuyên Không"
    private var searchQuery: String = ""

    // Track active download progress (0..100) by urlOrRepoPath
    private val downloadingMap = ConcurrentHashMap<String, Int>()
    private var installedTitleMap = mapOf<String, String>() // lowercase title -> local bookId

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityOnlineStoreBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val literata = BookMemoryCache.getAssetTypeface(this, "fonts/Literata.ttf")
        binding.tvStoreTitle.typeface = literata
        binding.tvStoreSubtitle.typeface = literata
        binding.tvStoreResultCount.typeface = literata

        repository = LibraryRepository(this)
        setupGrid()
        setupControls()
        applyThemeChrome()
        loadCatalogAsync()
    }

    override fun onResume() {
        super.onResume()
        refreshInstalledBookMap()
        adapter.notifyDataSetChanged()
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
        installedTitleMap = repository.getBooks().associate { b ->
            b.title.trim().lowercase(Locale.ROOT) to b.id
        }
    }

    private fun setupControls() {
        binding.btnStoreBack.setOnClickListener { finish() }

        binding.btnClassicPopup.setOnClickListener {
            showClassicVaultDialog()
        }

        binding.btnCustomRepo.setOnClickListener {
            showCustomGitHubRepoDialog()
        }

        val tabs = listOf(
            "Xuyên Không" to binding.tabCatXuyenKhong,
            "Hệ Thống" to binding.tabCatHeThong,
            "Tiên Hiệp" to binding.tabCatTienHiep,
            "Đô Thị" to binding.tabCatDoThi,
            "Ngôn Tình" to binding.tabCatNgonTinh,
            "Kiếm Hiệp" to binding.tabCatKiemHiep,
            "ALL" to binding.tabCatAll
        )
        for ((cat, tv) in tabs) {
            tv.setOnClickListener {
                selectedGenre = cat
                filterAndSubmit()
                binding.rvStoreNovels.scrollToPosition(0)
            }
        }

        binding.etStoreSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = stripVietnamese(s?.toString()?.trim().orEmpty())
                filterAndSubmit()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun loadCatalogAsync() {
        refreshInstalledBookMap()
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val list = ArrayList<OnlineNovelEntry>(2600)

                // 1. Load custom user-added GitHub repo books first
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
                            list.add(
                                OnlineNovelEntry(
                                    title = t,
                                    author = a,
                                    genre = g,
                                    sizeBytes = o.optLong("s", 0L),
                                    urlOrRepoPath = o.getString("u"),
                                    searchKey = stripVietnamese("$t $a $g")
                                )
                            )
                        }
                    }
                }

                // 2. Load 2,150+ built-in GitHub Vietnamese EPUB catalog
                runCatching {
                    val jsonStr = assets.open("github_novels.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val arr = JSONArray(jsonStr)
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val t = o.getString("t")
                        val a = o.optString("a", "Khuyết Danh")
                        val g = o.optString("g", "Tiểu Thuyết")
                        list.add(
                            OnlineNovelEntry(
                                title = t,
                                author = a,
                                genre = g,
                                sizeBytes = o.optLong("s", 0L),
                                urlOrRepoPath = o.getString("u"),
                                searchKey = stripVietnamese("$t $a $g")
                            )
                        )
                    }
                }
                list
            }
            allNovels.clear()
            allNovels.addAll(loaded)
            filterAndSubmit()
        }
    }

    private fun filterAndSubmit() {
        val theme = repository.getSettings().theme
        updateTabStyles(theme)

        val filtered = if (searchQuery.isEmpty() && selectedGenre == "ALL") {
            allNovels.toList()
        } else {
            allNovels.filter { item ->
                val matchCat = if (searchQuery.isNotEmpty() && selectedGenre == "ALL") {
                    true
                } else {
                    selectedGenre == "ALL" || item.genre == selectedGenre
                }
                val matchQuery = searchQuery.isEmpty() || item.searchKey.contains(searchQuery)
                matchCat && matchQuery
            }
        }

        val catTitle = if (selectedGenre == "ALL") "Tất cả thể loại" else selectedGenre
        binding.tvStoreResultCount.text =
            "Đang hiển thị ${filtered.size} bộ tiểu thuyết ($catTitle)  •  Tổng kho: ${allNovels.size} bộ trọn bộ trên GitHub"
        binding.tvStoreEmpty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        adapter.submit(filtered, theme)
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

        styleOutline(binding.btnStoreBack, theme)
        styleOutline(binding.btnClassicPopup, theme)
        styleSolid(binding.btnCustomRepo, theme)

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

    private fun updateTabStyles(theme: PaperTheme) {
        val tabs = listOf(
            "Xuyên Không" to binding.tabCatXuyenKhong,
            "Hệ Thống" to binding.tabCatHeThong,
            "Tiên Hiệp" to binding.tabCatTienHiep,
            "Đô Thị" to binding.tabCatDoThi,
            "Ngôn Tình" to binding.tabCatNgonTinh,
            "Kiếm Hiệp" to binding.tabCatKiemHiep,
            "ALL" to binding.tabCatAll
        )
        for ((cat, tv) in tabs) {
            if (selectedGenre == cat) styleSolid(tv, theme) else styleOutline(tv, theme)
        }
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

    private fun buildDirectDownloadUrl(urlOrRepoPath: String): String {
        if (urlOrRepoPath.startsWith("http://") || urlOrRepoPath.startsWith("https://")) {
            return urlOrRepoPath
        }
        val repo = urlOrRepoPath.substringBefore('/')
        val relPath = urlOrRepoPath.substringAfter('/')
        val encodedPath = relPath.split('/').joinToString("/") { seg ->
            Uri.encode(seg)
        }
        return "https://raw.githubusercontent.com/alokillgtv07/$repo/main/$encodedPath"
    }

    private fun downloadAndOpenNovel(entry: OnlineNovelEntry) {
        val key = entry.urlOrRepoPath
        if (downloadingMap.containsKey(key)) return

        val existingBookId = installedTitleMap[entry.title.trim().lowercase(Locale.ROOT)]
        if (existingBookId != null) {
            openBookInReader(existingBookId)
            return
        }

        downloadingMap[key] = 1
        adapter.notifyItemChangedByKey(key)

        lifecycleScope.launch {
            val imported = withContext(Dispatchers.IO) {
                runCatching {
                    val downloadUrl = buildDirectDownloadUrl(entry.urlOrRepoPath)
                    val ext = entry.urlOrRepoPath.substringAfterLast('.', "epub")
                        .substringBefore('?').lowercase(Locale.ROOT)
                        .takeIf { it in setOf("epub", "pdf", "cbz", "txt") } ?: "epub"

                    val tmpDir = File(cacheDir, "store_downloads").apply { mkdirs() }
                    val tmpFile = File(tmpDir, "dl_${System.currentTimeMillis()}.$ext")

                    val conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 10_000
                        readTimeout = 25_000
                        instanceFollowRedirects = true
                        setRequestProperty("User-Agent", "Mozilla/5.0")
                    }
                    if (conn.responseCode != 200) {
                        throw IllegalStateException("HTTP ${conn.responseCode}")
                    }
                    val totalLen = conn.contentLengthLong.takeIf { it > 0L } ?: entry.sizeBytes.coerceAtLeast(1L)
                    var downloaded = 0L
                    var lastReportedPct = 1
                    val buf = ByteArray(65_536)

                    conn.inputStream.use { input ->
                        BufferedOutputStream(FileOutputStream(tmpFile), 65_536).use { out ->
                            var r: Int
                            while (input.read(buf).also { r = it } != -1) {
                                out.write(buf, 0, r)
                                downloaded += r
                                val pct = ((downloaded * 100L) / totalLen).toInt().coerceIn(1, 99)
                                if (pct >= lastReportedPct + 8) {
                                    lastReportedPct = pct
                                    downloadingMap[key] = pct
                                    launch(Dispatchers.Main) {
                                        adapter.notifyItemChangedByKey(key)
                                    }
                                }
                            }
                        }
                    }

                    repository.importDownloadedFile(
                        tempFile = tmpFile,
                        extHint = ext,
                        fallbackTitle = entry.title,
                        fallbackAuthor = entry.author
                    )
                }.getOrNull()
            }

            downloadingMap.remove(key)
            refreshInstalledBookMap()
            adapter.notifyItemChangedByKey(key)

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
                    "Tải thất bại. Kiểm tra kết nối mạng rồi thử lại nhé!",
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

    // --- Custom GitHub Repo / Direct Raw URL Importer ---
    private fun showCustomGitHubRepoDialog() {
        val input = EditText(this).apply {
            hint = "VD: anhvu6803/utebook hoặc link .epub/.txt trực tiếp"
            setPadding(42, 32, 42, 32)
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("🔗 Nạp Thêm Kho Sách Từ GitHub")
            .setMessage(
                "Nhập tên bất kỳ kho GitHub công khai nào dạng owner/repo (ứng dụng sẽ tự quét toàn bộ file .epub, .txt, .pdf, .cbz bên trong), hoặc dán thẳng link file sách:"
            )
            .setView(input)
            .setPositiveButton("Quét & Nạp vào kho") { _, _ ->
                val rawInput = input.text?.toString()?.trim().orEmpty()
                if (rawInput.isNotBlank()) {
                    importCustomRepoOrUrl(rawInput)
                }
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun importCustomRepoOrUrl(rawInput: String) {
        // Direct file link?
        if (rawInput.startsWith("http") &&
            rawInput.substringBefore('?').lowercase().let {
                it.endsWith(".epub") || it.endsWith(".txt") || it.endsWith(".pdf") || it.endsWith(".cbz")
            }
        ) {
            val rawUrl = rawInput.replace("github.com/", "raw.githubusercontent.com/")
                .replace("/blob/", "/")
            val titleGuess = Uri.decode(rawUrl.substringAfterLast('/').substringBeforeLast('.'))
            val entry = OnlineNovelEntry(
                title = titleGuess.ifBlank { "Sách từ Link GitHub" },
                author = "Link Trực Tiếp",
                genre = "Xuyên Không",
                sizeBytes = 0L,
                urlOrRepoPath = rawUrl,
                searchKey = stripVietnamese(titleGuess)
            )
            saveCustomEntries(listOf(entry))
            allNovels.add(0, entry)
            selectedGenre = "Xuyên Không"
            filterAndSubmit()
            downloadAndOpenNovel(entry)
            return
        }

        // Parse owner/repo
        val cleanRepo = rawInput
            .removePrefix("https://github.com/")
            .removePrefix("http://github.com/")
            .trim('/')
            .split('/')
            .take(2)
            .joinToString("/")

        if (!cleanRepo.contains('/')) {
            Toast.makeText(this, "Hãy nhập đúng định dạng owner/repo (VD: anhvu6803/utebook)", Toast.LENGTH_LONG).show()
            return
        }

        Toast.makeText(this, "Đang quét kho GitHub $cleanRepo...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val foundEntries = withContext(Dispatchers.IO) {
                runCatching {
                    val api = "https://api.github.com/repos/$cleanRepo/git/trees/HEAD?recursive=1"
                    val conn = (URL(api).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 10_000
                        readTimeout = 15_000
                        setRequestProperty("User-Agent", "Mozilla/5.0")
                    }
                    val root = JSONObject(conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
                    val tree = root.getJSONArray("tree")
                    val discovered = ArrayList<OnlineNovelEntry>()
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
                                OnlineNovelEntry(
                                    title = displayTitle.take(120),
                                    author = "GitHub: $cleanRepo",
                                    genre = "Xuyên Không",
                                    sizeBytes = size,
                                    urlOrRepoPath = rawFileUrl,
                                    searchKey = stripVietnamese("$displayTitle $cleanRepo")
                                )
                            )
                            if (discovered.size >= 300) break
                        }
                    }
                    discovered
                }.getOrNull()
            }

            if (foundEntries.isNullOrEmpty()) {
                Toast.makeText(
                    this@OnlineStoreActivity,
                    "Không tìm thấy file sách (.epub/.txt/.pdf) nào trong repo $cleanRepo",
                    Toast.LENGTH_LONG
                ).show()
            } else {
                saveCustomEntries(foundEntries)
                allNovels.addAll(0, foundEntries)
                selectedGenre = "Xuyên Không"
                filterAndSubmit()
                Toast.makeText(
                    this@OnlineStoreActivity,
                    "✓ Đã nạp thêm ${foundEntries.size} file sách từ $cleanRepo!",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun saveCustomEntries(newOnes: List<OnlineNovelEntry>) {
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
                put("u", e.urlOrRepoPath)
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

    private fun stripVietnamese(s: String): String {
        if (s.isEmpty()) return ""
        val norm = Normalizer.normalize(s, Normalizer.Form.NFD)
        return norm.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace('đ', 'd')
            .replace('Đ', 'd')
            .lowercase(Locale.ROOT)
    }

    inner class NovelStoreAdapter : RecyclerView.Adapter<NovelStoreAdapter.NovelVH>() {
        private val items = ArrayList<OnlineNovelEntry>()
        private var theme: PaperTheme = PaperTheme.CARTA_1200
        private val swatchPalette = listOf("#C8BFA8", "#B7C4B8", "#C9B8B2", "#B6BFC9", "#CDBF9E", "#C1B7C6")

        fun submit(newList: List<OnlineNovelEntry>, activeTheme: PaperTheme) {
            items.clear()
            items.addAll(newList)
            theme = activeTheme
            notifyDataSetChanged()
        }

        fun notifyItemChangedByKey(key: String) {
            val idx = items.indexOfFirst { it.urlOrRepoPath == key }
            if (idx >= 0) notifyItemChanged(idx)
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
            fun bind(item: OnlineNovelEntry) {
                b.novelCardRoot.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 6f
                    setColor(theme.surfaceColor)
                    setStroke(2, theme.borderColor)
                }

                val sizeMb = if (item.sizeBytes > 0L) {
                    String.format(Locale.US, "%.1f MB", item.sizeBytes / 1_048_576.0)
                } else "GitHub"
                val genreIcon = when (item.genre) {
                    "Xuyên Không" -> "🌌"
                    "Hệ Thống" -> "⚡"
                    "Tiên Hiệp" -> "🗡"
                    "Đô Thị" -> "🏙"
                    "Ngôn Tình" -> "🌸"
                    "Kiếm Hiệp" -> "⚔"
                    else -> "📖"
                }

                b.tvNovelGenreAndSize.text = "$genreIcon ${item.genre}  •  $sizeMb"
                b.tvNovelGenreAndSize.setTextColor(theme.mutedColor)

                b.tvNovelTitle.text = item.title
                b.tvNovelTitle.setTextColor(theme.inkColor)

                b.tvNovelAuthor.text = "Tác giả: ${item.author}"
                b.tvNovelAuthor.setTextColor(theme.mutedColor)

                val extLabel = item.urlOrRepoPath.substringAfterLast('.', "EPUB")
                    .substringBefore('?').uppercase(Locale.ROOT).take(4)
                b.tvNovelBadge.text = extLabel
                val swatchHex = swatchPalette[Math.abs(item.title.hashCode()) % swatchPalette.size]
                b.novelSwatch.setBackgroundColor(
                    if (theme.isDark) Color.rgb(48, 47, 43) else Color.parseColor(swatchHex)
                )
                b.tvNovelBadge.setTextColor(if (theme.isDark) theme.inkColor else Color.parseColor("#1A1A18"))

                val dlPct = downloadingMap[item.urlOrRepoPath]
                val installed = installedTitleMap.containsKey(item.title.trim().lowercase(Locale.ROOT))

                when {
                    dlPct != null -> {
                        b.btnDownloadNovel.text = "⏳ Đang tải $dlPct%"
                        styleOutline(b.btnDownloadNovel, theme)
                    }
                    installed -> {
                        b.btnDownloadNovel.text = "✓ Đọc ngay →"
                        styleSolid(b.btnDownloadNovel, theme)
                    }
                    else -> {
                        b.btnDownloadNovel.text = "⬇ Tải & Đọc"
                        styleOutline(b.btnDownloadNovel, theme)
                    }
                }

                b.btnDownloadNovel.setOnClickListener { downloadAndOpenNovel(item) }
                b.novelCardRoot.setOnClickListener { downloadAndOpenNovel(item) }
            }
        }
    }
}
