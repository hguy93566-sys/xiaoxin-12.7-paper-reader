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
import com.xiaoxin.paperreader.model.ReaderSettings
import com.xiaoxin.paperreader.parser.EpubParser
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

class LibraryRepository(private val context: Context) {

    private val prefs = context.getSharedPreferences("paper_reader_prefs", Context.MODE_PRIVATE)
    private val booksFile = File(context.filesDir, "library_books.json")
    private val bookmarksFile = File(context.filesDir, "library_bookmarks.json")

    private val clothColors = listOf(
        "#C8BFA8", "#B7C4B8", "#C9B8B2", "#B6BFC9", "#CDBF9E", "#C1B7C6"
    )

    fun getBooks(): List<BookItem> {
        if (!prefs.getBoolean("starter_seeded_v1", false) || !booksFile.exists()) {
            val starters = StarterBooks.createIfNeeded(context)
            saveBooks(starters)
            prefs.edit().putBoolean("starter_seeded_v1", true).apply()
            return starters
        }
        return runCatching {
            val arr = JSONArray(booksFile.readText(Charsets.UTF_8))
            val list = mutableListOf<BookItem>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val path = o.getString("localFilePath")
                if (File(path).exists()) {
                    list.add(
                        BookItem(
                            id = o.getString("id"),
                            title = o.getString("title"),
                            author = o.optString("author", "Không rõ tác giả"),
                            format = BookFormat.valueOf(o.optString("format", "TXT")),
                            localFilePath = path,
                            coverColorHex = o.optString("coverColorHex", "#C8BFA8"),
                            coverImagePath = o.optString("coverImagePath", "").takeIf { it.isNotBlank() },
                            currentChapter = o.optInt("currentChapter", 0),
                            currentPage = o.optInt("currentPage", 0),
                            totalPages = o.optInt("totalPages", 1),
                            progressPercent = o.optInt("progressPercent", 0),
                            addedAt = o.optLong("addedAt", 0L),
                            lastReadAt = o.optLong("lastReadAt", 0L)
                        )
                    )
                }
            }
            list.sortedWith(compareByDescending<BookItem> { it.lastReadAt }.thenByDescending { it.addedAt })
        }.getOrElse { emptyList() }
    }

    fun getBookById(id: String): BookItem? = getBooks().firstOrNull { it.id == id }

    fun saveBooks(books: List<BookItem>) {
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
                    put("addedAt", b.addedAt)
                    put("lastReadAt", b.lastReadAt)
                }
            )
        }
        booksFile.writeText(arr.toString(), Charsets.UTF_8)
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
        saveBooks(updated)
    }

    fun deleteBook(bookId: String) {
        val current = getBooks()
        val target = current.firstOrNull { it.id == bookId }
        if (target != null && !target.id.startsWith("starter-")) {
            runCatching { File(target.localFilePath).delete() }
            target.coverImagePath?.let { runCatching { File(it).delete() } }
            runCatching { File(context.cacheDir, "epub_books/${target.id}").deleteRecursively() }
        }
        saveBooks(current.filterNot { it.id == bookId })
    }

    fun importFromUri(uri: Uri): BookItem? {
        val resolver = context.contentResolver
        val displayName = queryDisplayName(uri) ?: "sach_moi_${System.currentTimeMillis()}.txt"
        val lower = displayName.lowercase()
        val mime = resolver.getType(uri)?.lowercase() ?: ""

        val format = when {
            lower.endsWith(".epub") || mime.contains("epub") -> BookFormat.EPUB
            lower.endsWith(".pdf") || mime.contains("pdf") -> BookFormat.PDF
            else -> BookFormat.TXT
        }

        val ext = when (format) {
            BookFormat.EPUB -> "epub"
            BookFormat.PDF -> "pdf"
            BookFormat.TXT -> "txt"
        }

        val bookId = UUID.randomUUID().toString().take(12)
        val booksDir = File(context.filesDir, "books").apply { mkdirs() }
        val coversDir = File(context.filesDir, "covers").apply { mkdirs() }
        val destFile = File(booksDir, "$bookId.$ext")

        resolver.openInputStream(uri)?.use { input ->
            FileOutputStream(destFile).use { output ->
                input.copyTo(output)
            }
        } ?: return null

        var title = displayName.substringBeforeLast('.').replace('_', ' ').trim()
            .ifBlank { "Sách chưa đặt tên" }
        var author = when (format) {
            BookFormat.EPUB -> "Sách EPUB"
            BookFormat.PDF -> "Tài liệu PDF"
            BookFormat.TXT -> "Bản thảo TXT"
        }
        var coverPath: String? = null
        var totalPages = 1

        if (format == BookFormat.EPUB) {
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
            }
        } else if (format == BookFormat.PDF) {
            runCatching {
                ParcelFileDescriptor.open(destFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        totalPages = renderer.pageCount.coerceAtLeast(1)
                        if (renderer.pageCount > 0) {
                            renderer.openPage(0).use { page ->
                                val targetW = 360
                                val targetH = (targetW.toFloat() * page.height / page.width.coerceAtLeast(1)).toInt().coerceAtLeast(480)
                                val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                                Canvas(bmp).drawColor(Color.rgb(243, 242, 236))
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                val outCover = File(coversDir, "$bookId.png")
                                FileOutputStream(outCover).use { fos ->
                                    bmp.compress(Bitmap.CompressFormat.PNG, 90, fos)
                                }
                                bmp.recycle()
                                coverPath = outCover.absolutePath
                            }
                        }
                    }
                }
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
            addedAt = System.currentTimeMillis(),
            lastReadAt = System.currentTimeMillis()
        )

        val current = getBooks().toMutableList()
        current.add(0, item)
        saveBooks(current)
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
        if (!bookmarksFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(bookmarksFile.readText(Charsets.UTF_8))
            val list = mutableListOf<BookmarkItem>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                if (o.getString("bookId") == bookId) {
                    list.add(
                        BookmarkItem(
                            id = o.getString("id"),
                            bookId = bookId,
                            label = o.getString("label"),
                            chapterIndex = o.optInt("chapterIndex", 0),
                            pageIndex = o.optInt("pageIndex", 0),
                            snippet = o.optString("snippet", ""),
                            createdAt = o.optLong("createdAt", 0L)
                        )
                    )
                }
            }
            list.sortedByDescending { it.createdAt }
        }.getOrElse { emptyList() }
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

    fun isPageBookmarked(bookId: String, chapterIndex: Int, pageIndex: Int): Boolean {
        return getBookmarks(bookId).any {
            it.chapterIndex == chapterIndex && it.pageIndex == pageIndex
        }
    }

    private fun loadAllBookmarks(): List<BookmarkItem> {
        if (!bookmarksFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(bookmarksFile.readText(Charsets.UTF_8))
            (0 until arr.length()).map { i ->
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
        }.getOrElse { emptyList() }
    }

    private fun saveAllBookmarks(list: List<BookmarkItem>) {
        val arr = JSONArray()
        list.forEach { bm ->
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

    fun getSettings(): ReaderSettings {
        return ReaderSettings(
            themeName = prefs.getString("themeName", null) ?: "CARTA_1200",
            fontName = prefs.getString("fontName", null) ?: "SERIF_BOOK",
            fontSizeSp = prefs.getInt("fontSizeSp", 20),
            lineHeight = prefs.getFloat("lineHeight", 1.72f),
            marginLevel = prefs.getInt("marginLevel", 2),
            grainIntensity = prefs.getInt("grainIntensity", 45),
            warmLightIntensity = prefs.getInt("warmLightIntensity", 14),
            screenBrightness = prefs.getInt("screenBrightness", -1),
            spreadModeName = prefs.getString("spreadModeName", null) ?: "AUTO_12_7",
            einkRefreshName = prefs.getString("einkRefreshName", null) ?: "EVERY_5_PAGES",
            volumeKeyTurn = prefs.getBoolean("volumeKeyTurn", true),
            justifyText = prefs.getBoolean("justifyText", true)
        )
    }

    fun saveSettings(s: ReaderSettings) {
        prefs.edit()
            .putString("themeName", s.themeName)
            .putString("fontName", s.fontName)
            .putInt("fontSizeSp", s.fontSizeSp)
            .putFloat("lineHeight", s.lineHeight)
            .putInt("marginLevel", s.marginLevel)
            .putInt("grainIntensity", s.grainIntensity)
            .putInt("warmLightIntensity", s.warmLightIntensity)
            .putInt("screenBrightness", s.screenBrightness)
            .putString("spreadModeName", s.spreadModeName)
            .putString("einkRefreshName", s.einkRefreshName)
            .putBoolean("volumeKeyTurn", s.volumeKeyTurn)
            .putBoolean("justifyText", s.justifyText)
            .apply()
    }
}
