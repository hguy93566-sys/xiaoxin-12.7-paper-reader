package com.xiaoxin.paperreader.network

import android.content.Context
import android.net.Uri
import android.text.Html
import com.xiaoxin.paperreader.storage.BookMemoryCache
import org.json.JSONArray
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors

enum class BookSourceId(val shortName: String, val subtitle: String) {
    GITHUB_EPUB(
        "📦 GitHub EPUB (2.154 bộ)",
        "2.154 tiểu thuyết EPUB trọn bộ trên GitHub CDN • Tìm không dấu tức thì & tải 1 chạm"
    ),
    TRUYENFULL(
        "🔥 TruyenFull (Xuyên Không)",
        "Kho truyện chữ lớn nhất VN (truyenfull.live) • Tự gom chương đóng gói sách Offline"
    ),
    GITHUB_UTEBOOK(
        "⚡ GitHub UTEBook (451 bộ)",
        "451 bộ dịch Tiên Hiệp, Hệ Thống & Đô Thị qua GitHub CDN không giới hạn lượt tải"
    ),
    DILIB_VN(
        "🏛 Thư Viện Dilib.vn (16.000+)",
        "Thư viện sách điện tử Việt Nam (dilib.vn) • Tự kiểm tra chuẩn file EPUB/PDF thật"
    )
}

data class SourceCategory(
    val id: String,
    val label: String
)

data class RemoteBookEntry(
    val source: BookSourceId,
    val title: String,
    val author: String,
    val genre: String,
    val sizeBytes: Long,
    val actionUrl: String,
    val formatBadge: String = "EPUB",
    val searchKey: String = ""
)

data class UteBookCatalogItem(
    val title: String,
    val genre: String,
    val prefix: String,
    val chapters: List<String>,
    val searchKey: String
)

object MultiSourceProviders {

    private const val UA = "Mozilla/5.0 (Linux; Android 14; TB373FU) AppleWebKit/537.36 Chrome/126.0.0.0 Safari/537.36"

    @Volatile
    private var cachedUteCatalog: List<UteBookCatalogItem>? = null

    private val dilibBlockedSlugs = listOf(
        "ung-ho", "donate", "thu-vien-sach-dien-tu", "ban-quyen",
        "chinh-sach", "dieu-khoan", "lien-he", "gioi-thieu", "huong-dan", "dmca"
    )

    fun getCategoriesForSource(source: BookSourceId): List<SourceCategory> = when (source) {
        BookSourceId.GITHUB_EPUB -> listOf(
            SourceCategory("Xuyên Không", "🌌 Xuyên Không & Trọng Sinh"),
            SourceCategory("Hệ Thống", "⚡ Hệ Thống"),
            SourceCategory("Tiên Hiệp", "🗡 Tiên Hiệp & Huyền Huyễn"),
            SourceCategory("Đô Thị", "🏙 Đô Thị"),
            SourceCategory("Ngôn Tình", "🌸 Ngôn Tình"),
            SourceCategory("Kiếm Hiệp", "⚔ Kiếm Hiệp"),
            SourceCategory("ALL", "📚 Tất cả (2.154 bộ)")
        )
        BookSourceId.TRUYENFULL -> listOf(
            SourceCategory("/the-loai/xuyen-khong/", "🌌 Xuyên Không"),
            SourceCategory("/the-loai/trong-sinh/", "🔄 Trọng Sinh"),
            SourceCategory("/the-loai/he-thong/", "⚡ Hệ Thống"),
            SourceCategory("/the-loai/tien-hiep/", "🗡 Tiên Hiệp"),
            SourceCategory("/the-loai/huyen-huyen/", "🐉 Huyền Huyễn"),
            SourceCategory("/the-loai/di-gioi/", "🪐 Dị Giới"),
            SourceCategory("/the-loai/ngon-tinh/", "🌸 Ngôn Tình"),
            SourceCategory("/the-loai/co-dai/", "🏯 Cổ Đại"),
            SourceCategory("/the-loai/do-thi/", "🏙 Đô Thị"),
            SourceCategory("/danh-sach/truyen-full/", "🏆 Truyện Đã Full")
        )
        BookSourceId.GITHUB_UTEBOOK -> listOf(
            SourceCategory("Tiên Hiệp", "🗡 Tiên Hiệp & Huyền Huyễn"),
            SourceCategory("Hệ Thống & Đô Thị", "⚡ Hệ Thống & Đô Thị"),
            SourceCategory("ALL", "📚 Tất cả (451 bộ)")
        )
        BookSourceId.DILIB_VN -> listOf(
            SourceCategory("/thu-vien/truyen-ngan-tieu-thuyet/", "📖 Tiểu Thuyết & Truyện Ngắn"),
            SourceCategory("/thu-vien/truyen-dai-tron-bo/", "📚 Truyện Dài Trọn Bộ"),
            SourceCategory("/thu-vien/tac-pham-kinh-dien/", "🏛 Tác Phẩm Kinh Điển"),
            SourceCategory("/thu-vien/tam-ly-ky-nang/", "🧠 Tâm Lý - Kỹ Năng"),
            SourceCategory("/thu-vien/phat-trien-ban-than/", "🌱 Phát Triển Bản Thân"),
            SourceCategory("/thu-vien/quan-tri-kinh-doanh/", "💼 Quản Trị - Kinh Doanh"),
            SourceCategory("/thu-vien/lich-su-quan-su/", "⚔ Lịch Sử - Quân Sự"),
            SourceCategory("/thu-vien/kham-pha-bi-an/", "🔍 Khám Phá - Bí Ẩn"),
            SourceCategory("/thu-vien/triet-hoc-ly-luan/", "📜 Triết Học"),
            SourceCategory("/thu-vien/", "🆕 Sách Mới Nhất")
        )
    }

    fun getOrLoadUteCatalog(context: Context): List<UteBookCatalogItem> {
        cachedUteCatalog?.let { return it }
        val loaded = ArrayList<UteBookCatalogItem>(460)
        runCatching {
            val raw = context.assets.open("utebook_catalog.json")
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val title = o.getString("t")
                val genre = o.optString("g", "Tiên Hiệp")
                val prefix = o.getString("p")
                val cArr = o.getJSONArray("c")
                val chaps = ArrayList<String>(cArr.length())
                for (j in 0 until cArr.length()) {
                    chaps.add(cArr.getString(j))
                }
                if (chaps.isNotEmpty()) {
                    loaded.add(
                        UteBookCatalogItem(
                            title = title,
                            genre = genre,
                            prefix = prefix,
                            chapters = chaps,
                            searchKey = BookMemoryCache.fastFoldVietnamese("$title $genre")
                        )
                    )
                }
            }
        }
        if (loaded.isNotEmpty()) {
            cachedUteCatalog = loaded
        }
        return loaded
    }

    fun fetchUteBookEntries(context: Context, categoryId: String): List<RemoteBookEntry> {
        val catalog = getOrLoadUteCatalog(context)
        return catalog.filter { categoryId == "ALL" || it.genre == categoryId }
            .map { item ->
                RemoteBookEntry(
                    source = BookSourceId.GITHUB_UTEBOOK,
                    title = item.title,
                    author = "UTEBook (${item.chapters.size} chương)",
                    genre = item.genre,
                    sizeBytes = 0L,
                    actionUrl = item.prefix,
                    formatBadge = "TXT",
                    searchKey = item.searchKey
                )
            }
    }

    fun fetchTruyenFullList(categoryPath: String, query: String, page: Int = 1): List<RemoteBookEntry> {
        val baseUrl = "https://truyenfull.live"
        val url = if (query.isNotBlank()) {
            val enc = URLEncoder.encode(query.trim(), "UTF-8")
            if (page > 1) "$baseUrl/tim-kiem/?tukhoa=$enc&page=$page" else "$baseUrl/tim-kiem/?tukhoa=$enc"
        } else {
            val clean = if (categoryPath.endsWith("/")) categoryPath else "$categoryPath/"
            if (page > 1) "$baseUrl${clean}trang-$page/" else "$baseUrl$clean"
        }

        val html = httpGetString(url, referer = "$baseUrl/") ?: return emptyList()
        val results = ArrayList<RemoteBookEntry>()
        val seenUrls = HashSet<String>()

        val rowRegex = Regex(
            """<h3[^>]*truyen-title[^>]*>\s*<a[^>]*href="([^"]+)"[^>]*title="([^"]+)"[^>]*>[\s\S]*?</h3>([\s\S]{0,450})""",
            RegexOption.IGNORE_CASE
        )
        val authorRe = Regex("""class="author"[^>]*>([\s\S]*?)</span>""", RegexOption.IGNORE_CASE)

        for (m in rowRegex.findAll(html)) {
            val rawHref = m.groupValues[1].trim()
            val fullUrl = if (rawHref.startsWith("http")) rawHref else "$baseUrl$rawHref"
            if (!seenUrls.add(fullUrl)) continue

            val title = decodeHtml(m.groupValues[2]).trim()
            if (title.isBlank()) continue
            val tail = m.groupValues[3]
            val author = authorRe.find(tail)?.groupValues?.get(1)?.let { stripTags(it) }?.ifBlank { "TruyenFull" } ?: "TruyenFull"
            val isFull = tail.contains("label-full", ignoreCase = true) || tail.contains("Full", ignoreCase = false)

            results.add(
                RemoteBookEntry(
                    source = BookSourceId.TRUYENFULL,
                    title = title,
                    author = author,
                    genre = if (isFull) "Trọn bộ Full" else "Đang ra",
                    sizeBytes = 0L,
                    actionUrl = fullUrl,
                    formatBadge = "TXT"
                )
            )
        }
        return results
    }

    fun fetchDilibList(categoryPath: String, query: String, page: Int = 1): List<RemoteBookEntry> {
        val baseUrl = "https://dilib.vn"
        val html = if (query.isNotBlank()) {
            val enc = URLEncoder.encode(query.trim(), "UTF-8")
            val ajax = httpGetString(
                "$baseUrl/search/ajax-search.php?keyword=$enc",
                referer = "$baseUrl/",
                extraHeaders = mapOf("X-Requested-With" to "XMLHttpRequest")
            )
            if (!ajax.isNullOrBlank() && ajax.contains(".html")) ajax
            else httpGetString("$baseUrl/tim-kiem/?keyword=$enc", referer = "$baseUrl/")
        } else {
            val clean = if (categoryPath.endsWith("/")) categoryPath else "$categoryPath/"
            val target = if (page > 1) "$baseUrl$clean?page=$page" else "$baseUrl$clean"
            httpGetString(target, referer = "$baseUrl/")
        } ?: return emptyList()

        val results = ArrayList<RemoteBookEntry>()
        val seen = HashSet<String>()
        val linkRegex = Regex(
            """<a[^>]+href="(https?://dilib\.vn/[a-z0-9-]+-\d+\.html|/[a-z0-9-]+-\d+\.html)"[^>]*>([\s\S]*?)</a>""",
            RegexOption.IGNORE_CASE
        )

        for (m in linkRegex.findAll(html)) {
            val href = m.groupValues[1].trim()
            val rel = href
                .removePrefix("https://dilib.vn")
                .removePrefix("http://dilib.vn")
            val lowerRel = rel.lowercase(Locale.ROOT)
            if (dilibBlockedSlugs.any { lowerRel.contains(it) }) continue

            val inner = stripTags(m.groupValues[2]).trim()
            if (inner.length < 3 ||
                inner.equals("Đọc thêm", true) ||
                inner.equals("Chi tiết", true) ||
                inner.equals("Tải về", true)
            ) continue
            val fullUrl = "https://dilib.vn$rel"
            if (!seen.add(fullUrl)) continue

            results.add(
                RemoteBookEntry(
                    source = BookSourceId.DILIB_VN,
                    title = inner.take(120),
                    author = "Thư viện Dilib.vn",
                    genre = "Sách Điện Tử",
                    sizeBytes = 0L,
                    actionUrl = fullUrl,
                    formatBadge = "EPUB/PDF"
                )
            )
        }
        return results
    }

    data class DownloadedBookPayload(
        val file: File,
        val ext: String,
        val resolvedTitle: String,
        val resolvedAuthor: String
    )

    fun downloadBookToTemp(
        context: Context,
        cacheDir: File,
        entry: RemoteBookEntry,
        maxTruyenFullChapters: Int = 120,
        onProgress: (Int) -> Unit
    ): DownloadedBookPayload? {
        val dlDir = File(cacheDir, "multi_downloads").apply { mkdirs() }
        return when (entry.source) {
            BookSourceId.GITHUB_EPUB -> {
                val directUrl = if (entry.actionUrl.startsWith("http")) {
                    entry.actionUrl
                } else {
                    val repo = entry.actionUrl.substringBefore('/')
                    val rel = entry.actionUrl.substringAfter('/')
                    val enc = rel.split('/').joinToString("/") { Uri.encode(it) }
                    "https://raw.githubusercontent.com/alokillgtv07/$repo/main/$enc"
                }
                val ext = entry.actionUrl.substringAfterLast('.', "epub")
                    .substringBefore('?').lowercase(Locale.ROOT)
                    .takeIf { it in setOf("epub", "pdf", "cbz", "txt") } ?: "epub"
                val out = File(dlDir, "gh_${System.nanoTime()}.$ext")
                if (streamUrlToFile(directUrl, out, entry.sizeBytes, null, onProgress)) {
                    val verifiedExt = verifyDownloadedMagicOrText(out, ext)
                    if (verifiedExt != null) {
                        DownloadedBookPayload(out, verifiedExt, entry.title, entry.author)
                    } else {
                        out.delete()
                        null
                    }
                } else {
                    out.delete()
                    null
                }
            }

            BookSourceId.DILIB_VN -> {
                onProgress(8)
                val detailHtml = httpGetString(entry.actionUrl, referer = "https://dilib.vn/") ?: return null
                val authorMatch = Regex("""Tác giả\s*:?\s*</b>\s*([^<\n]+)""", RegexOption.IGNORE_CASE)
                    .find(detailHtml)?.groupValues?.get(1)?.let { decodeHtml(it).trim() }
                val dlLinks = Regex("""href="(/download/[^"]+)"""", RegexOption.IGNORE_CASE)
                    .findAll(detailHtml).map { it.groupValues[1] }.toList()
                if (dlLinks.isEmpty()) return null

                // Try EPUB link first, then fallback to generic /download/<hash> or PDF
                val candidates = ArrayList<String>(2)
                dlLinks.firstOrNull { it.contains("/epub/", ignoreCase = true) }?.let { candidates.add(it) }
                dlLinks.firstOrNull {
                    !it.contains("/epub/", true) &&
                        !it.contains("/mobi/", true) &&
                        !it.contains("/azw3/", true) &&
                        !it.contains("/prc/", true)
                }?.let { candidates.add(it) }

                onProgress(18)
                for (chosenRel in candidates) {
                    val tmpOut = File(dlDir, "dilib_${System.nanoTime()}.bin")
                    if (streamUrlToFile("https://dilib.vn$chosenRel", tmpOut, 0L, entry.actionUrl, onProgress)) {
                        val realExt = verifyStrictBinaryBookMagic(tmpOut)
                        if (realExt != null && tmpOut.length() > 1024L) {
                            val finalOut = File(dlDir, "dilib_${System.nanoTime()}.$realExt")
                            if (!tmpOut.renameTo(finalOut)) {
                                tmpOut.copyTo(finalOut, overwrite = true)
                                tmpOut.delete()
                            }
                            return DownloadedBookPayload(
                                file = finalOut,
                                ext = realExt,
                                resolvedTitle = entry.title,
                                resolvedAuthor = authorMatch?.takeIf { it.isNotBlank() } ?: entry.author
                            )
                        }
                    }
                    tmpOut.delete()
                }
                null
            }

            BookSourceId.TRUYENFULL -> {
                downloadTruyenFullStory(dlDir, entry, maxTruyenFullChapters, onProgress)
            }

            BookSourceId.GITHUB_UTEBOOK -> {
                downloadUteBookFromCdn(context, dlDir, entry, onProgress)
            }
        }
    }

    /**
     * Strictly verifies PK (EPUB/CBZ zip) or %PDF header so HTML error/quota pages are NEVER imported!
     */
    private fun verifyStrictBinaryBookMagic(file: File): String? {
        if (!file.exists() || file.length() < 512L) return null
        return runCatching {
            val head = ByteArray(4)
            val read = file.inputStream().use { it.read(head) }
            if (read < 4) return null
            when {
                head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() -> "epub"
                head[0] == '%'.code.toByte() && head[1] == 'P'.code.toByte() &&
                    head[2] == 'D'.code.toByte() && head[3] == 'F'.code.toByte() -> "pdf"
                else -> null
            }
        }.getOrNull()
    }

    private fun verifyDownloadedMagicOrText(file: File, requestedExt: String): String? {
        if (!file.exists() || file.length() < 128L) return null
        if (requestedExt == "txt") {
            val sample = runCatching {
                file.inputStream().bufferedReader(Charsets.UTF_8).use { r ->
                    val c = CharArray(256)
                    val n = r.read(c)
                    if (n > 0) String(c, 0, n) else ""
                }
            }.getOrDefault("")
            if (sample.trimStart().startsWith("<!DOCTYPE html", ignoreCase = true) ||
                sample.trimStart().startsWith("<html", ignoreCase = true)
            ) return null
            return "txt"
        }
        val binMagic = verifyStrictBinaryBookMagic(file) ?: return null
        return if (requestedExt == "cbz" && binMagic == "epub") "cbz" else binMagic
    }

    private fun downloadUteBookFromCdn(
        context: Context,
        dlDir: File,
        entry: RemoteBookEntry,
        onProgress: (Int) -> Unit
    ): DownloadedBookPayload? {
        onProgress(6)
        val item = getOrLoadUteCatalog(context).firstOrNull { it.prefix == entry.actionUrl } ?: return null
        val chapters = item.chapters.take(100)
        if (chapters.isEmpty()) return null

        val pool = Executors.newFixedThreadPool(4)
        return try {
            val results = arrayOfNulls<String>(chapters.size)
            var done = 0
            val tasks = chapters.mapIndexed { idx, relChap ->
                Callable {
                    val fullPath = "${item.prefix}$relChap"
                    val encPath = fullPath.split('/').joinToString("/") { Uri.encode(it) }
                    val rawUrl = "https://raw.githubusercontent.com/anhvu6803/utebook/HEAD/$encPath"
                    val body = httpGetString(rawUrl)
                    if (!body.isNullOrBlank()) {
                        val rawName = relChap.substringAfterLast('/').substringBeforeLast('.')
                        val heading = if (rawName.startsWith("Chương", true)) {
                            rawName.replace('_', ' ')
                        } else {
                            "Chương ${idx + 1}: ${rawName.replace('_', ' ')}"
                        }
                        results[idx] = "$heading\n\n${body.trim()}"
                    }
                    synchronized(results) {
                        done++
                        onProgress((10 + (done * 86) / chapters.size).coerceIn(10, 97))
                    }
                }
            }
            pool.invokeAll(tasks)

            val sb = StringBuilder(chapters.size * 4096)
            for (part in results) {
                if (!part.isNullOrBlank()) {
                    sb.append(part).append("\n\n")
                }
            }
            if (sb.length < 120) return null

            val out = File(dlDir, "utebook_${System.nanoTime()}.txt")
            out.writeText(sb.toString(), Charsets.UTF_8)
            onProgress(99)
            DownloadedBookPayload(out, "txt", item.title, "GitHub UTEBook")
        } finally {
            pool.shutdownNow()
        }
    }

    private fun downloadTruyenFullStory(
        dlDir: File,
        entry: RemoteBookEntry,
        maxChapters: Int,
        onProgress: (Int) -> Unit
    ): DownloadedBookPayload? {
        onProgress(5)
        val storyUrl = if (entry.actionUrl.endsWith("/")) entry.actionUrl else "${entry.actionUrl}/"
        val firstHtml = httpGetString(storyUrl, referer = "https://truyenfull.live/") ?: return null

        val author = Regex("""itemprop="author"[^>]*>([\s\S]*?)</""", RegexOption.IGNORE_CASE)
            .find(firstHtml)?.groupValues?.get(1)?.let { stripTags(it) }?.ifBlank { entry.author } ?: entry.author

        val totalPages = Regex("""id="total-page"[^>]*value="(\d+)"""")
            .find(firstHtml)?.groupValues?.get(1)?.toIntOrNull() ?: 1

        val chapterUrls = LinkedHashSet<String>()
        extractTruyenFullChapterLinks(firstHtml, chapterUrls)

        var page = 2
        while (page <= totalPages && chapterUrls.size < maxChapters) {
            val pHtml = httpGetString("${storyUrl}trang-$page/", referer = storyUrl) ?: break
            extractTruyenFullChapterLinks(pHtml, chapterUrls)
            page++
        }

        val targetList = chapterUrls.take(maxChapters)
        if (targetList.isEmpty()) return null

        val pool = Executors.newFixedThreadPool(4)
        return try {
            val results = arrayOfNulls<String>(targetList.size)
            var doneCount = 0
            val tasks = targetList.mapIndexed { idx, cUrl ->
                Callable {
                    val cHtml = httpGetString(cUrl, referer = storyUrl)
                    if (cHtml != null) {
                        results[idx] = parseTruyenFullChapterText(cHtml, idx + 1)
                    }
                    synchronized(results) {
                        doneCount++
                        val pct = 10 + ((doneCount * 86) / targetList.size)
                        onProgress(pct.coerceIn(10, 96))
                    }
                }
            }
            pool.invokeAll(tasks)

            val sb = StringBuilder(targetList.size * 4096)
            for (chunk in results) {
                if (!chunk.isNullOrBlank()) {
                    sb.append(chunk).append("\n\n")
                }
            }
            if (sb.length < 120) return null

            val outFile = File(dlDir, "tf_${System.nanoTime()}.txt")
            outFile.writeText(sb.toString(), Charsets.UTF_8)
            onProgress(99)
            DownloadedBookPayload(outFile, "txt", entry.title, author)
        } finally {
            pool.shutdownNow()
        }
    }

    private fun extractTruyenFullChapterLinks(html: String, outSet: MutableSet<String>) {
        val startIdx = html.indexOf("id=\"list-chapter\"")
        val scope = if (startIdx >= 0) html.substring(startIdx) else html
        val re = Regex("""href="(https?://[^"]+/chuong-\d+[^"]*)"|href="(/[^"]+/chuong-\d+[^"]*)"""")
        for (m in re.findAll(scope)) {
            val u = m.groupValues[1].ifBlank { "https://truyenfull.live${m.groupValues[2]}" }
            outSet.add(u)
        }
    }

    private fun parseTruyenFullChapterText(html: String, fallbackNum: Int): String? {
        val title = Regex("""class="chapter-title"[^>]*>([\s\S]*?)</""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)?.let { stripTags(it) }
            ?.takeIf { it.isNotBlank() } ?: "Chương $fallbackNum"

        val startMarker = html.indexOf("id=\"chapter-c\"")
        if (startMarker < 0) return null
        val contentStart = html.indexOf('>', startMarker) + 1
        if (contentStart <= 0) return null

        var contentEnd = html.indexOf("<hr class=\"chapter-end\"", contentStart)
        if (contentEnd < 0) contentEnd = html.indexOf("id=\"ads-chapter-bottom\"", contentStart)
        if (contentEnd < 0) contentEnd = (contentStart + 35_000).coerceAtMost(html.length)

        val rawBody = html.substring(contentStart, contentEnd)
            .replace(Regex("""<div[^>]*ads[^>]*>[\s\S]*?</div>""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("""</p>""", RegexOption.IGNORE_CASE), "\n\n")

        val cleanText = decodeHtml(rawBody.replace(Regex("<[^>]+>"), ""))
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n\n")

        if (cleanText.isBlank()) return null
        val normalizedHeading = if (title.startsWith("Chương", ignoreCase = true)) title else "Chương $fallbackNum: $title"
        return "$normalizedHeading\n\n$cleanText"
    }

    private fun streamUrlToFile(
        urlStr: String,
        destFile: File,
        expectedSize: Long,
        referer: String?,
        onProgress: (Int) -> Unit
    ): Boolean {
        return runCatching {
            var currentUrl = urlStr
            var redirects = 0
            var conn: HttpURLConnection

            while (true) {
                conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 12_000
                    readTimeout = 30_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", UA)
                    if (referer != null) setRequestProperty("Referer", referer)
                }
                val code = conn.responseCode
                if (code in 301..308) {
                    val loc = conn.getHeaderField("Location") ?: break
                    currentUrl = if (loc.startsWith("http")) loc else URL(URL(currentUrl), loc).toString()
                    conn.disconnect()
                    redirects++
                    if (redirects > 6) break
                } else break
            }

            if (conn.responseCode != 200) {
                conn.disconnect()
                return false
            }
            val total = conn.contentLengthLong.takeIf { it > 0L } ?: expectedSize.coerceAtLeast(1L)
            var downloaded = 0L
            var lastPct = 1
            val buf = ByteArray(65_536)

            conn.inputStream.use { input ->
                BufferedOutputStream(FileOutputStream(destFile), 65_536).use { out ->
                    var r: Int
                    while (input.read(buf).also { r = it } != -1) {
                        out.write(buf, 0, r)
                        downloaded += r
                        if (total > 1000L) {
                            val pct = ((downloaded * 100L) / total).toInt().coerceIn(1, 99)
                            if (pct >= lastPct + 8) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
            }
            destFile.exists() && destFile.length() > 256L
        }.getOrDefault(false)
    }

    private fun httpGetString(
        urlStr: String,
        referer: String? = null,
        extraHeaders: Map<String, String> = emptyMap()
    ): String? {
        return runCatching {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", UA)
                if (referer != null) setRequestProperty("Referer", referer)
                for ((k, v) in extraHeaders) setRequestProperty(k, v)
            }
            if (conn.responseCode == 200) {
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else {
                conn.disconnect()
                null
            }
        }.getOrNull()
    }

    private fun stripTags(html: String): String =
        decodeHtml(html.replace(Regex("<[^>]+>"), " ")).replace(Regex("\\s+"), " ").trim()

    private fun decodeHtml(s: String): String =
        Html.fromHtml(s, Html.FROM_HTML_MODE_LEGACY).toString()
}
