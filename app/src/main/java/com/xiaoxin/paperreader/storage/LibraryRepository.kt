package com.xiaoxin.paperreader.storage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.xiaoxin.paperreader.model.BookFormat
import com.xiaoxin.paperreader.model.BookItem
import com.xiaoxin.paperreader.model.BookmarkItem
import com.xiaoxin.paperreader.model.HighlightNoteItem
import com.xiaoxin.paperreader.model.ReaderSettings
import com.xiaoxin.paperreader.model.ReadingStats
import com.xiaoxin.paperreader.parser.CbzParser
import com.xiaoxin.paperreader.parser.EpubParser
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

class LibraryRepository(private val context: Context) {

    companion object {
        // Shared in-memory state + single background writer -> 0ms UI reads & zero disk jank!
        private val lock = Any()
        private var memBooks: MutableList<BookItem>? = null
        private var memBookmarks: MutableList<BookmarkItem>? = null
        private var memHighlights: MutableList<HighlightNoteItem>? = null
        private var memSettings: ReaderSettings? = null
        private val ioExecutor = Executors.newSingleThreadExecutor()
    }

    private val prefs = context.getSharedPreferences("paper_reader_prefs", Context.MODE_PRIVATE)
    private val booksFile = File(context.filesDir, "library_books.json")
    private val bookmarksFile = File(context.filesDir, "library_bookmarks.json")
    private val highlightsFile = File(context.filesDir, "library_highlights.json")

    private val clothColors = listOf(
        "#C8BFA8", "#B7C4B8", "#C9B8B2", "#B6BFC9", "#CDBF9E", "#C1B7C6"
    )

    fun getBooks(): List<BookItem> = synchronized(lock) {
        memBooks?.let { cached ->
            return cached.sortedWith(
                compareByDescending<BookItem> { it.lastReadAt }.thenByDescending { it.addedAt }
            )
        }

        if (!prefs.getBoolean("starter_seeded_v1", false) || !booksFile.exists()) {
            val starters = StarterBooks.createIfNeeded(context).toMutableList()
            memBooks = starters
            flushBooksToDisk(starters)
            prefs.edit()
                .putBoolean("starter_seeded_v1", true)
                .putBoolean("starter_guide_v2", true)
                .apply()
            return starters
        }

        if (!prefs.getBoolean("starter_guide_v2", false)) {
            StarterBooks.createIfNeeded(context)
            prefs.edit().putBoolean("starter_guide_v2", true).apply()
        }

        val loaded = runCatching {
            val arr = JSONArray(booksFile.readText(Charsets.UTF_8))
            val list = ArrayList<BookItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val path = o.getString("localFilePath")
                if (File(path).exists()) {
                    list.add(
                        BookItem(
                            id = o.getString("id"),
                            title = o.getString("title"),
                            author = o.optString("author", "Không rõ tác giả"),
                            format = runCatching {
                                BookFormat.valueOf(o.optString("format", "TXT"))
                            }.getOrDefault(BookFormat.TXT),
                            localFilePath = path,
                            coverColorHex = o.optString("coverColorHex", "#C8BFA8"),
                            coverImagePath = o.optString("coverImagePath", "").takeIf { it.isNotBlank() },
                            currentChapter = o.optInt("currentChapter", 0),
                            currentPage = o.optInt("currentPage", 0),
                            totalPages = o.optInt("totalPages", 1),
                            progressPercent = o.optInt("progressPercent", 0),
                            isFavorite = o.optBoolean("isFavorite", false),
                            wordCountEstimate = o.optInt("wordCountEstimate", 5000),
                            addedAt = o.optLong("addedAt", 0L),
                            lastReadAt = o.optLong("lastReadAt", 0L),
                            sourceUrl = o.optString("sourceUrl", ""),
                            storeTitle = o.optString("storeTitle", ""),
                            fileSignature = o.optString("fileSignature", "").ifBlank {
                                computeFastFileSignature(File(path))
                            }
                        )
                    )
                }
            }
            list
        }.getOrElse { ArrayList() }

        val deduped = deduplicateLoadedBooks(loaded)
        memBooks = deduped
        if (deduped.size != loaded.size) {
            ioExecutor.execute { flushBooksToDisk(deduped) }
        }
        // Clean old temp download files asynchronously on cold load
        ioExecutor.execute { cleanStaleTempFiles() }
        return deduped.sortedWith(
            compareByDescending<BookItem> { it.lastReadAt }.thenByDescending { it.addedAt }
        )
    }

    private fun deduplicateLoadedBooks(rawList: List<BookItem>): MutableList<BookItem> {
        if (rawList.size <= 1) return rawList.toMutableList()
        // Sort so the copy with highest reading progress / most recent read wins!
        val prioritized = rawList.sortedWith(
            compareByDescending<BookItem> { it.progressPercent }
                .thenByDescending { if (it.isFavorite) 1 else 0 }
                .thenByDescending { it.lastReadAt }
                .thenByDescending { it.addedAt }
        )
        val seenSigs = HashSet<String>()
        val seenUrls = HashSet<String>()
        val seenCanonical = HashSet<String>()
        val kept = ArrayList<BookItem>(rawList.size)

        for (b in prioritized) {
            val sig = b.fileSignature
            val url = b.sourceUrl.trim()
            val cTitle = BookMemoryCache.canonicalBookKey(b.title)
            val cStore = BookMemoryCache.canonicalBookKey(b.storeTitle)

            val isDup = (sig.isNotBlank() && sig in seenSigs) ||
                (url.isNotBlank() && url in seenUrls) ||
                (cTitle.length >= 5 && cTitle in seenCanonical) ||
                (cStore.length >= 5 && cStore in seenCanonical)

            if (isDup && !b.id.startsWith("starter-")) {
                ioExecutor.execute {
                    runCatching { File(b.localFilePath).delete() }
                    b.coverImagePath?.let { runCatching { File(it).delete() } }
                }
            } else {
                if (sig.isNotBlank()) seenSigs.add(sig)
                if (url.isNotBlank()) seenUrls.add(url)
                if (cTitle.length >= 5) seenCanonical.add(cTitle)
                if (cStore.length >= 5) seenCanonical.add(cStore)
                kept.add(b)
            }
        }
        return kept
    }

    private fun cleanStaleTempFiles() {
        runCatching {
            val cutoff = System.currentTimeMillis() - 45 * 60 * 1000L
            File(context.cacheDir, "multi_downloads").listFiles()?.forEach { f ->
                if (f.lastModified() < cutoff) f.delete()
            }
        }
    }

    data class InstalledLookupIndex(
        private val bySourceUrl: Map<String, String>,
        private val byCanonicalKey: Map<String, String>
    ) {
        fun findBookId(actionUrl: String, title: String): String? {
            if (actionUrl.isNotBlank()) {
                bySourceUrl[actionUrl.trim()]?.let { return it }
                val urlSlug = actionUrl.substringBefore('?').trimEnd('/').substringAfterLast('/').substringBeforeLast('.')
                val slugKey = BookMemoryCache.canonicalBookKey(urlSlug)
                if (slugKey.length >= 6) {
                    byCanonicalKey[slugKey]?.let { return it }
                }
            }
            val titleKey = BookMemoryCache.canonicalBookKey(title)
            if (titleKey.length >= 4) {
                byCanonicalKey[titleKey]?.let { return it }
            }
            return null
        }
    }

    fun buildInstalledLookupIndex(): InstalledLookupIndex {
        val books = getBooks()
        val urlMap = HashMap<String, String>(books.size * 2)
        val canonMap = HashMap<String, String>(books.size * 3)
        for (b in books) {
            if (b.sourceUrl.isNotBlank()) {
                urlMap[b.sourceUrl.trim()] = b.id
            }
            val k1 = BookMemoryCache.canonicalBookKey(b.title)
            if (k1.length >= 4) canonMap.putIfAbsent(k1, b.id)
            val k2 = BookMemoryCache.canonicalBookKey(b.storeTitle)
            if (k2.length >= 4) canonMap.putIfAbsent(k2, b.id)
        }
        return InstalledLookupIndex(urlMap, canonMap)
    }

    fun findExistingBook(
        sourceUrl: String = "",
        candidateTitle: String = "",
        candidateAltTitle: String = "",
        fileSignature: String = ""
    ): BookItem? {
        val books = getBooks()
        val cleanUrl = sourceUrl.trim()
        val c1 = BookMemoryCache.canonicalBookKey(candidateTitle)
        val c2 = BookMemoryCache.canonicalBookKey(candidateAltTitle)
        val urlSlugKey = if (cleanUrl.isNotBlank()) {
            BookMemoryCache.canonicalBookKey(
                cleanUrl.substringBefore('?').trimEnd('/').substringAfterLast('/').substringBeforeLast('.')
            )
        } else ""

        return books.firstOrNull { b ->
            (cleanUrl.isNotBlank() && b.sourceUrl.equals(cleanUrl, ignoreCase = true)) ||
                (fileSignature.isNotBlank() && b.fileSignature == fileSignature) ||
                (c1.length >= 4 && (BookMemoryCache.canonicalBookKey(b.title) == c1 || BookMemoryCache.canonicalBookKey(b.storeTitle) == c1)) ||
                (c2.length >= 4 && (BookMemoryCache.canonicalBookKey(b.title) == c2 || BookMemoryCache.canonicalBookKey(b.storeTitle) == c2)) ||
                (urlSlugKey.length >= 6 && (BookMemoryCache.canonicalBookKey(b.title) == urlSlugKey || BookMemoryCache.canonicalBookKey(b.storeTitle) == urlSlugKey))
        }
    }

    private fun computeFastFileSignature(file: File): String {
        if (!file.exists() || file.length() <= 0L) return ""
        return runCatching {
            val len = file.length()
            val md = java.security.MessageDigest.getInstance("SHA-1")
            java.io.RandomAccessFile(file, "r").use { raf ->
                val headBuf = ByteArray(minOf(16_384L, len).toInt())
                raf.readFully(headBuf)
                md.update(headBuf)
                if (len > 32_768L) {
                    raf.seek(len - 16_384L)
                    val tailBuf = ByteArray(16_384)
                    raf.readFully(tailBuf)
                    md.update(tailBuf)
                }
            }
            val digest = md.digest()
            val hex = StringBuilder(20)
            for (i in 0 until 8) {
                hex.append(String.format(Locale.US, "%02x", digest[i]))
            }
            "${len}_$hex"
        }.getOrDefault("")
    }

    fun getBookById(id: String): BookItem? = getBooks().firstOrNull { it.id == id }

    fun saveBooks(books: List<BookItem>, async: Boolean = false) = synchronized(lock) {
        val snapshot = books.toList()
        memBooks = snapshot.toMutableList()
        if (async) {
            ioExecutor.execute { flushBooksToDisk(snapshot) }
        } else {
            flushBooksToDisk(snapshot)
        }
    }

    private fun flushBooksToDisk(books: List<BookItem>) {
        runCatching {
            val arr = JSONArray()
            books.forEach { b ->
                arr.put(
                    JSONObject().apply {
                        put("id", b.id)
                        put("title", b.title)
                        put("author", b.author)
                        put("format", b.format.name)
                        put("localFilePath", b.localFilePath)
                        put("coverColorHex", b.coverColorHex)
                        put("coverImagePath", b.coverImagePath ?: "")
                        put("currentChapter", b.currentChapter)
                        put("currentPage", b.currentPage)
                        put("totalPages", b.totalPages)
                        put("progressPercent", b.progressPercent)
                        put("isFavorite", b.isFavorite)
                        put("wordCountEstimate", b.wordCountEstimate)
                        put("addedAt", b.addedAt)
                        put("lastReadAt", b.lastReadAt)
                        put("sourceUrl", b.sourceUrl)
                        put("storeTitle", b.storeTitle)
                        put("fileSignature", b.fileSignature)
                    }
                )
            }
            booksFile.writeText(arr.toString(), Charsets.UTF_8)
        }
    }

    fun addClassicTemplate(template: ClassicBookTemplate): BookItem {
        val existing = getBookById(template.id)
        if (existing != null) return existing

        val booksDir = File(context.filesDir, "books").apply { mkdirs() }
        val f = File(booksDir, template.fileName)
        f.writeText(template.content, Charsets.UTF_8)
        val wc = template.content.split(Regex("\\s+")).size.coerceAtLeast(200)
        val item = BookItem(
            id = template.id,
            title = template.title,
            author = template.author,
            format = BookFormat.TXT,
            localFilePath = f.absolutePath,
            coverColorHex = template.coverColorHex,
            wordCountEstimate = wc,
            addedAt = System.currentTimeMillis(),
            lastReadAt = System.currentTimeMillis()
        )
        val current = getBooks().toMutableList()
        current.add(0, item)
        saveBooks(current, async = true)
        return item
    }

    fun toggleFavorite(bookId: String): Boolean {
        var nowFav = false
        val updated = getBooks().map { b ->
            if (b.id == bookId) {
                nowFav = !b.isFavorite
                b.copy(isFavorite = nowFav)
            } else b
        }
        saveBooks(updated, async = true)
        return nowFav
    }

    fun updateReadingProgress(
        bookId: String,
        chapterIndex: Int,
        pageIndex: Int,
        totalPages: Int,
        progressPercent: Int
    ) {
        val updated = getBooks().map { b ->
            if (b.id == bookId) {
                b.copy(
                    currentChapter = chapterIndex,
                    currentPage = pageIndex,
                    totalPages = totalPages.coerceAtLeast(1),
                    progressPercent = progressPercent.coerceIn(0, 100),
                    lastReadAt = System.currentTimeMillis()
                )
            } else b
        }
        // Async write -> 0ms page-turn latency!
        saveBooks(updated, async = true)
    }

    fun deleteBook(bookId: String) {
        val current = getBooks()
        val target = current.firstOrNull { it.id == bookId }
        BookMemoryCache.evictBook(bookId)
        if (target != null && !target.id.startsWith("starter-")) {
            ioExecutor.execute {
                runCatching { File(target.localFilePath).delete() }
                target.coverImagePath?.let { runCatching { File(it).delete() } }
                runCatching { File(context.cacheDir, "epub_books/${target.id}").deleteRecursively() }
            }
        }
        saveBooks(current.filterNot { it.id == bookId }, async = true)
    }

    fun importCustomFontUri(uri: Uri): String? {
        val displayName = queryDisplayName(uri) ?: "CustomBookFont.ttf"
        val lower = displayName.lowercase()
        if (!lower.endsWith(".ttf") && !lower.endsWith(".otf")) {
            // Still allow if user picked from custom provider, validate non-empty copy
        }
        val fontsDir = File(context.filesDir, "custom_fonts").apply { mkdirs() }
        val outFont = File(fontsDir, "custom_user_font.ttf")
        val buffer = ByteArray(65_536)
        context.contentResolver.openInputStream(uri)?.use { input ->
            BufferedOutputStream(FileOutputStream(outFont), 65_536).use { output ->
                var r: Int
                while (input.read(buffer).also { r = it } != -1) {
                    output.write(buffer, 0, r)
                }
            }
        } ?: return null
        if (outFont.length() < 1024L) return null
        return displayName.substringBeforeLast('.').take(28).ifBlank { "Font riêng" }
    }

    fun getCustomFontFile(): File? =
        File(context.filesDir, "custom_fonts/custom_user_font.ttf").takeIf { it.exists() }

    fun importDownloadedFile(
        tempFile: File,
        extHint: String,
        fallbackTitle: String,
        fallbackAuthor: String,
        sourceUrl: String = "",
        storeTitle: String = fallbackTitle
    ): BookItem? {
        if (!tempFile.exists() || tempFile.length() < 64L) return null
        val incomingSig = computeFastFileSignature(tempFile)

        // Check if already installed BEFORE copying or parsing -> never duplicate!
        findExistingBook(
            sourceUrl = sourceUrl,
            candidateTitle = fallbackTitle,
            candidateAltTitle = storeTitle,
            fileSignature = incomingSig
        )?.let { alreadyInstalled ->
            runCatching { tempFile.delete() }
            if (alreadyInstalled.sourceUrl.isBlank() && sourceUrl.isNotBlank()) {
                val updatedList = getBooks().map {
                    if (it.id == alreadyInstalled.id) it.copy(sourceUrl = sourceUrl, storeTitle = storeTitle) else it
                }
                saveBooks(updatedList, async = true)
            }
            return alreadyInstalled
        }

        val format = when (extHint.lowercase()) {
            "epub" -> BookFormat.EPUB
            "pdf" -> BookFormat.PDF
            "cbz" -> BookFormat.CBZ
            else -> BookFormat.TXT
        }
        val ext = extHint.lowercase().ifBlank { "epub" }
        val bookId = UUID.randomUUID().toString().take(12)
        val booksDir = File(context.filesDir, "books").apply { mkdirs() }
        val coversDir = File(context.filesDir, "covers").apply { mkdirs() }
        val destFile = File(booksDir, "$bookId.$ext")

        tempFile.copyTo(destFile, overwrite = true)
        runCatching { tempFile.delete() }

        var title = fallbackTitle.trim().ifBlank { "Tiểu thuyết mới" }
        var author = fallbackAuthor.trim().ifBlank { "Khuyết Danh" }
        var coverPath: String? = null
        var totalPages = 1
        var wordEstimate = (destFile.length() / 12L).toInt().coerceIn(1500, 600_000)

        if (format == BookFormat.EPUB) {
            // Fast 3ms streaming ZIP header inspection without extracting hundreds of HTML chapters!
            val outCover = File(coversDir, "$bookId.jpg")
            val quickMeta = EpubParser.extractQuickMetaWithoutUnzip(destFile, outCover)
            if (quickMeta != null) {
                if (quickMeta.title.isNotBlank() && quickMeta.title.contains(' ')) title = quickMeta.title
                if (quickMeta.author.isNotBlank()) author = quickMeta.author
                if (quickMeta.extractedCover) coverPath = outCover.absolutePath
                totalPages = quickMeta.spineCount.coerceAtLeast(1)
            }
        }

        // Second check after reading internal EPUB <dc:title> in case title matched another existing book!
        synchronized(lock) {
            findExistingBook(
                sourceUrl = sourceUrl,
                candidateTitle = title,
                candidateAltTitle = storeTitle,
                fileSignature = incomingSig
            )?.let { existingAfterMeta ->
                runCatching { destFile.delete() }
                coverPath?.let { runCatching { File(it).delete() } }
                return existingAfterMeta
            }

            val item = BookItem(
                id = bookId,
                title = title,
                author = author,
                format = format,
                localFilePath = destFile.absolutePath,
                coverColorHex = clothColors[Math.abs(bookId.hashCode()) % clothColors.size],
                coverImagePath = coverPath,
                totalPages = totalPages,
                wordCountEstimate = wordEstimate,
                addedAt = System.currentTimeMillis(),
                lastReadAt = System.currentTimeMillis(),
                sourceUrl = sourceUrl.trim(),
                storeTitle = storeTitle.trim(),
                fileSignature = incomingSig
            )
            val current = getBooks().toMutableList()
            current.add(0, item)
            saveBooks(current, async = false)
            return item
        }
    }

    fun importFromUri(uri: Uri): BookItem? {
        val resolver = context.contentResolver
        val displayName = queryDisplayName(uri) ?: "sach_moi_${System.currentTimeMillis()}.txt"
        val lower = displayName.lowercase()
        val mime = resolver.getType(uri)?.lowercase() ?: ""

        val format = when {
            lower.endsWith(".epub") || mime.contains("epub") -> BookFormat.EPUB
            lower.endsWith(".pdf") || mime.contains("pdf") -> BookFormat.PDF
            lower.endsWith(".cbz") || mime.contains("comicbook") || mime.contains("cbz") -> BookFormat.CBZ
            else -> BookFormat.TXT
        }

        val ext = when (format) {
            BookFormat.EPUB -> "epub"
            BookFormat.PDF -> "pdf"
            BookFormat.CBZ -> "cbz"
            BookFormat.TXT -> "txt"
        }

        val bookId = UUID.randomUUID().toString().take(12)
        val booksDir = File(context.filesDir, "books").apply { mkdirs() }
        val coversDir = File(context.filesDir, "covers").apply { mkdirs() }
        val destFile = File(booksDir, "$bookId.$ext")

        // Fast 64 KB buffered stream copy
        val copyBuf = ByteArray(65_536)
        resolver.openInputStream(uri)?.use { input ->
            BufferedOutputStream(FileOutputStream(destFile), 65_536).use { output ->
                var read: Int
                while (input.read(copyBuf).also { read = it } != -1) {
                    output.write(copyBuf, 0, read)
                }
            }
        } ?: return null

        val uriFileSig = computeFastFileSignature(destFile)
        val rawTitleGuess = displayName.substringBeforeLast('.').replace('_', ' ').trim()
        findExistingBook(candidateTitle = rawTitleGuess, fileSignature = uriFileSig)?.let { existing ->
            runCatching { destFile.delete() }
            return existing
        }

        var title = displayName.substringBeforeLast('.').replace('_', ' ').trim()
            .ifBlank { "Sách chưa đặt tên" }
        var author = when (format) {
            BookFormat.EPUB -> "Sách EPUB"
            BookFormat.PDF -> "Tài liệu PDF"
            BookFormat.CBZ -> "Truyện tranh CBZ"
            BookFormat.TXT -> "Bản thảo TXT"
        }
        var coverPath: String? = null
        var totalPages = 1
        var wordEstimate = 8000

        when (format) {
            BookFormat.EPUB -> {
                runCatching {
                    val parsed = EpubParser.parse(context, bookId, destFile)
                    if (parsed.title.isNotBlank()) title = parsed.title
                    if (parsed.author.isNotBlank()) author = parsed.author
                    parsed.coverFile?.let { srcCover ->
                        val outCover = File(coversDir, "$bookId.jpg")
                        srcCover.copyTo(outCover, overwrite = true)
                        coverPath = outCover.absolutePath
                    }
                    totalPages = parsed.chapters.size.coerceAtLeast(1)
                    wordEstimate = (destFile.length() / 12L).toInt().coerceIn(1000, 350_000)
                }
            }
            BookFormat.PDF -> {
                runCatching {
                    ParcelFileDescriptor.open(destFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                        PdfRenderer(pfd).use { renderer ->
                            totalPages = renderer.pageCount.coerceAtLeast(1)
                            wordEstimate = totalPages * 280
                            if (renderer.pageCount > 0) {
                                renderer.openPage(0).use { page ->
                                    val targetW = 340
                                    val targetH = (targetW.toFloat() * page.height / page.width.coerceAtLeast(1)).toInt().coerceAtLeast(450)
                                    val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                                    Canvas(bmp).drawColor(Color.rgb(243, 242, 236))
                                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                    val outCover = File(coversDir, "$bookId.jpg")
                                    FileOutputStream(outCover).use { fos ->
                                        bmp.compress(Bitmap.CompressFormat.JPEG, 86, fos)
                                    }
                                    bmp.recycle()
                                    coverPath = outCover.absolutePath
                                }
                            }
                        }
                    }
                }
            }
            BookFormat.CBZ -> {
                runCatching {
                    val entries = CbzParser.listImageEntries(destFile)
                    totalPages = entries.size.coerceAtLeast(1)
                    wordEstimate = totalPages * 90
                    entries.firstOrNull()?.let { firstEntry ->
                        CbzParser.decodePage(destFile, firstEntry, maxDimension = 500)?.let { bmp ->
                            val outCover = File(coversDir, "$bookId.jpg")
                            FileOutputStream(outCover).use { fos ->
                                bmp.compress(Bitmap.CompressFormat.JPEG, 86, fos)
                            }
                            bmp.recycle()
                            coverPath = outCover.absolutePath
                        }
                    }
                }
            }
            BookFormat.TXT -> {
                wordEstimate = (destFile.length() / 6L).toInt().coerceIn(300, 800_000)
            }
        }

        val item = BookItem(
            id = bookId,
            title = title,
            author = author,
            format = format,
            localFilePath = destFile.absolutePath,
            coverColorHex = clothColors[Math.abs(bookId.hashCode()) % clothColors.size],
            coverImagePath = coverPath,
            totalPages = totalPages,
            wordCountEstimate = wordEstimate,
            addedAt = System.currentTimeMillis(),
            lastReadAt = System.currentTimeMillis(),
            storeTitle = rawTitleGuess,
            fileSignature = uriFileSig
        )

        val current = getBooks().toMutableList()
        current.add(0, item)
        saveBooks(current, async = false)
        return item
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull() ?: uri.lastPathSegment
    }

    fun getBookmarks(bookId: String): List<BookmarkItem> {
        return loadAllBookmarks()
            .filter { it.bookId == bookId }
            .sortedByDescending { it.createdAt }
    }

    fun toggleBookmark(
        bookId: String,
        label: String,
        chapterIndex: Int,
        pageIndex: Int,
        snippet: String
    ): Boolean {
        val all = loadAllBookmarks().toMutableList()
        val existing = all.firstOrNull {
            it.bookId == bookId && it.chapterIndex == chapterIndex && it.pageIndex == pageIndex
        }
        val added: Boolean
        if (existing != null) {
            all.removeAll { it.id == existing.id }
            added = false
        } else {
            all.add(
                BookmarkItem(
                    id = UUID.randomUUID().toString().take(10),
                    bookId = bookId,
                    label = label,
                    chapterIndex = chapterIndex,
                    pageIndex = pageIndex,
                    snippet = snippet
                )
            )
            added = true
        }
        saveAllBookmarks(all)
        return added
    }

    fun isPageBookmarked(bookId: String, chapterIndex: Int, pageIndex: Int): Boolean =
        getBookmarks(bookId).any { it.chapterIndex == chapterIndex && it.pageIndex == pageIndex }

    private fun loadAllBookmarks(): List<BookmarkItem> = synchronized(lock) {
        memBookmarks?.let { return it.toList() }
        if (!bookmarksFile.exists()) {
            memBookmarks = mutableListOf()
            return emptyList()
        }
        val loaded = runCatching {
            val arr = JSONArray(bookmarksFile.readText(Charsets.UTF_8))
            (0 until arr.length()).mapTo(ArrayList(arr.length())) { i ->
                val o = arr.getJSONObject(i)
                BookmarkItem(
                    id = o.getString("id"),
                    bookId = o.getString("bookId"),
                    label = o.getString("label"),
                    chapterIndex = o.optInt("chapterIndex", 0),
                    pageIndex = o.optInt("pageIndex", 0),
                    snippet = o.optString("snippet", ""),
                    createdAt = o.optLong("createdAt", 0L)
                )
            }
        }.getOrElse { ArrayList() }
        memBookmarks = loaded
        return loaded.toList()
    }

    private fun saveAllBookmarks(list: List<BookmarkItem>) = synchronized(lock) {
        val snapshot = list.toList()
        memBookmarks = snapshot.toMutableList()
        ioExecutor.execute {
            runCatching {
                val arr = JSONArray()
                snapshot.forEach { bm ->
                    arr.put(
                        JSONObject().apply {
                            put("id", bm.id)
                            put("bookId", bm.bookId)
                            put("label", bm.label)
                            put("chapterIndex", bm.chapterIndex)
                            put("pageIndex", bm.pageIndex)
                            put("snippet", bm.snippet)
                            put("createdAt", bm.createdAt)
                        }
                    )
                }
                bookmarksFile.writeText(arr.toString(), Charsets.UTF_8)
            }
        }
    }

    fun getHighlights(bookId: String): List<HighlightNoteItem> {
        return loadAllHighlights()
            .filter { it.bookId == bookId }
            .sortedByDescending { it.createdAt }
    }

    fun addHighlightNote(
        bookId: String,
        chapterIndex: Int,
        pageIndex: Int,
        selectedText: String,
        noteText: String,
        colorHex: String = "#E6D98C"
    ): HighlightNoteItem {
        val cleanText = selectedText.trim().take(600)
        val all = loadAllHighlights().toMutableList()
        val existingIdx = all.indexOfFirst {
            it.bookId == bookId && it.chapterIndex == chapterIndex &&
                it.selectedText.equals(cleanText, ignoreCase = true)
        }
        val item = HighlightNoteItem(
            id = if (existingIdx >= 0) all[existingIdx].id else UUID.randomUUID().toString().take(10),
            bookId = bookId,
            chapterIndex = chapterIndex,
            pageIndex = pageIndex,
            selectedText = cleanText,
            noteText = noteText.trim(),
            colorHex = colorHex
        )
        if (existingIdx >= 0) {
            all[existingIdx] = item
        } else {
            all.add(item)
        }
        saveAllHighlights(all)
        return item
    }

    fun deleteHighlight(highlightId: String) {
        val all = loadAllHighlights().filterNot { it.id == highlightId }
        saveAllHighlights(all)
    }

    private fun loadAllHighlights(): List<HighlightNoteItem> = synchronized(lock) {
        memHighlights?.let { return it.toList() }
        if (!highlightsFile.exists()) {
            memHighlights = mutableListOf()
            return emptyList()
        }
        val loaded = runCatching {
            val arr = JSONArray(highlightsFile.readText(Charsets.UTF_8))
            (0 until arr.length()).mapTo(ArrayList(arr.length())) { i ->
                val o = arr.getJSONObject(i)
                HighlightNoteItem(
                    id = o.getString("id"),
                    bookId = o.getString("bookId"),
                    chapterIndex = o.optInt("chapterIndex", 0),
                    pageIndex = o.optInt("pageIndex", 0),
                    selectedText = o.getString("selectedText"),
                    noteText = o.optString("noteText", ""),
                    colorHex = o.optString("colorHex", "#E6D98C"),
                    createdAt = o.optLong("createdAt", 0L)
                )
            }
        }.getOrElse { ArrayList() }
        memHighlights = loaded
        return loaded.toList()
    }

    private fun saveAllHighlights(list: List<HighlightNoteItem>) = synchronized(lock) {
        val snapshot = list.toList()
        memHighlights = snapshot.toMutableList()
        ioExecutor.execute {
            runCatching {
                val arr = JSONArray()
                snapshot.forEach { h ->
                    arr.put(
                        JSONObject().apply {
                            put("id", h.id)
                            put("bookId", h.bookId)
                            put("chapterIndex", h.chapterIndex)
                            put("pageIndex", h.pageIndex)
                            put("selectedText", h.selectedText)
                            put("noteText", h.noteText)
                            put("colorHex", h.colorHex)
                            put("createdAt", h.createdAt)
                        }
                    )
                }
                highlightsFile.writeText(arr.toString(), Charsets.UTF_8)
            }
        }
    }

    fun getReadingStats(): ReadingStats {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val todayKey = fmt.format(Date())
        val savedDate = prefs.getString("stats_date", "") ?: ""
        val todaySeconds = if (savedDate == todayKey) prefs.getInt("stats_today_sec", 0) else 0
        val totalSeconds = prefs.getInt("stats_total_sec", 0)
        val totalPages = prefs.getInt("stats_total_pages", 0)
        val streak = prefs.getInt("stats_streak", 1).coerceAtLeast(1)
        val goal = prefs.getInt("stats_daily_goal_min", 30)

        return ReadingStats(
            todayMinutes = (todaySeconds / 60),
            dailyGoalMinutes = goal,
            streakDays = streak,
            totalPagesTurned = totalPages,
            totalMinutesRead = (totalSeconds / 60)
        )
    }

    fun setDailyGoalMinutes(goalMinutes: Int) {
        prefs.edit().putInt("stats_daily_goal_min", goalMinutes.coerceIn(10, 240)).apply()
    }

    fun recordReadingSession(secondsElapsed: Int, pagesTurnedDelta: Int) {
        if (secondsElapsed <= 0 && pagesTurnedDelta <= 0) return
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val todayKey = fmt.format(Date())
        val cal = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
        val yesterdayKey = fmt.format(cal.time)

        val prevDate = prefs.getString("stats_date", "") ?: ""
        var streak = prefs.getInt("stats_streak", 1)
        var todaySec = if (prevDate == todayKey) prefs.getInt("stats_today_sec", 0) else 0

        if (prevDate != todayKey && secondsElapsed >= 15) {
            streak = if (prevDate == yesterdayKey) streak + 1 else 1
        }
        todaySec += secondsElapsed.coerceIn(0, 7200)
        val totalSec = prefs.getInt("stats_total_sec", 0) + secondsElapsed.coerceIn(0, 7200)
        val totalPages = prefs.getInt("stats_total_pages", 0) + pagesTurnedDelta.coerceAtLeast(0)

        prefs.edit()
            .putString("stats_date", todayKey)
            .putInt("stats_today_sec", todaySec)
            .putInt("stats_total_sec", totalSec)
            .putInt("stats_total_pages", totalPages)
            .putInt("stats_streak", streak)
            .apply()
    }

    fun getSettings(): ReaderSettings = synchronized(lock) {
        memSettings?.let { return it }
        val loaded = ReaderSettings(
            themeName = prefs.getString("themeName", null) ?: "CARTA_1200",
            fontName = prefs.getString("fontName", null) ?: "LITERATA",
            customFontLabel = prefs.getString("customFontLabel", "") ?: "",
            fontSizeSp = prefs.getInt("fontSizeSp", 20),
            fontWeight = prefs.getInt("fontWeight", 400),
            lineHeight = prefs.getFloat("lineHeight", 1.72f),
            marginLevel = prefs.getInt("marginLevel", 2),
            grainIntensity = prefs.getInt("grainIntensity", 45),
            warmLightIntensity = prefs.getInt("warmLightIntensity", 14),
            screenBrightness = prefs.getInt("screenBrightness", -1),
            spreadModeName = prefs.getString("spreadModeName", null) ?: "AUTO_12_7",
            einkRefreshName = prefs.getString("einkRefreshName", null) ?: "EVERY_5_PAGES",
            volumeKeyTurn = prefs.getBoolean("volumeKeyTurn", true),
            justifyText = prefs.getBoolean("justifyText", true),
            bionicReading = prefs.getBoolean("bionicReading", false),
            readingRuler = prefs.getBoolean("readingRuler", false),
            rulerYRatio = prefs.getFloat("rulerYRatio", 0.42f),
            edgeGestureEnabled = prefs.getBoolean("edgeGestureEnabled", true),
            autoTurnSeconds = prefs.getInt("autoTurnSeconds", 0),
            pdfCropModeName = prefs.getString("pdfCropModeName", null) ?: "NONE",
            pdfContrastBoost = prefs.getFloat("pdfContrastBoost", 1.12f),
            mangaRtl = prefs.getBoolean("mangaRtl", false),
            footerModeName = prefs.getString("footerModeName", null) ?: "PAGE_AND_CHAPTER",
            ttsSpeed = prefs.getFloat("ttsSpeed", 1.0f),
            ttsPitch = prefs.getFloat("ttsPitch", 1.0f),
            ttsVoiceMode = prefs.getString("ttsVoiceMode", null) ?: "CLOUD_VI",
            ttsVoiceToneName = prefs.getString("ttsVoiceToneName", null) ?: "NATURAL",
            ambientSoundName = prefs.getString("ambientSoundName", null) ?: "OFF",
            ambientVolume = prefs.getInt("ambientVolume", 28)
        )
        memSettings = loaded
        return loaded
    }

    fun saveSettings(s: ReaderSettings) = synchronized(lock) {
        memSettings = s
        prefs.edit()
            .putString("themeName", s.themeName)
            .putString("fontName", s.fontName)
            .putString("customFontLabel", s.customFontLabel)
            .putInt("fontSizeSp", s.fontSizeSp)
            .putInt("fontWeight", s.fontWeight)
            .putFloat("lineHeight", s.lineHeight)
            .putInt("marginLevel", s.marginLevel)
            .putInt("grainIntensity", s.grainIntensity)
            .putInt("warmLightIntensity", s.warmLightIntensity)
            .putInt("screenBrightness", s.screenBrightness)
            .putString("spreadModeName", s.spreadModeName)
            .putString("einkRefreshName", s.einkRefreshName)
            .putBoolean("volumeKeyTurn", s.volumeKeyTurn)
            .putBoolean("justifyText", s.justifyText)
            .putBoolean("bionicReading", s.bionicReading)
            .putBoolean("readingRuler", s.readingRuler)
            .putFloat("rulerYRatio", s.rulerYRatio)
            .putBoolean("edgeGestureEnabled", s.edgeGestureEnabled)
            .putInt("autoTurnSeconds", s.autoTurnSeconds)
            .putString("pdfCropModeName", s.pdfCropModeName)
            .putFloat("pdfContrastBoost", s.pdfContrastBoost)
            .putBoolean("mangaRtl", s.mangaRtl)
            .putString("footerModeName", s.footerModeName)
            .putFloat("ttsSpeed", s.ttsSpeed)
            .putFloat("ttsPitch", s.ttsPitch)
            .putString("ttsVoiceMode", s.ttsVoiceMode)
            .putString("ttsVoiceToneName", s.ttsVoiceToneName)
            .putString("ambientSoundName", s.ambientSoundName)
            .putInt("ambientVolume", s.ambientVolume)
            .apply()
    }
}
