package com.xiaoxin.paperreader.parser

import android.content.Context
import android.util.Xml
import com.xiaoxin.paperreader.model.TocEntry
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileOutputStream
import java.net.URLDecoder
import java.util.zip.ZipFile

data class EpubChapter(
    val index: Int,
    val title: String,
    val file: File,
    val relativePathFromRoot: String
)

data class ParsedEpub(
    val title: String,
    val author: String,
    val rootDir: File,
    val chapters: List<EpubChapter>,
    val toc: List<TocEntry>,
    val coverFile: File?
)

object EpubParser {

    private data class ManifestItem(
        val id: String,
        val href: String,
        val mediaType: String,
        val properties: String
    )

    fun parse(context: Context, bookId: String, epubFile: File): ParsedEpub {
        val extractRoot = File(context.cacheDir, "epub_books/$bookId")
        val marker = File(extractRoot, ".extracted_v1")
        if (!marker.exists()) {
            extractRoot.deleteRecursively()
            extractRoot.mkdirs()
            unzipSafely(epubFile, extractRoot)
            marker.writeText("ok")
        }

        val containerFile = File(extractRoot, "META-INF/container.xml")
        val opfRelPath = if (containerFile.exists()) {
            parseContainerForOpf(containerFile)
        } else null

        val opfFile = opfRelPath?.let { resolveChild(extractRoot, it) }
            ?: extractRoot.walkTopDown().firstOrNull { it.extension.equals("opf", ignoreCase = true) }

        if (opfFile == null || !opfFile.exists()) {
            val htmlFiles = extractRoot.walkTopDown()
                .filter { it.isFile && it.extension.lowercase() in setOf("xhtml", "html", "htm") }
                .sortedBy { it.name }
                .toList()
            val chapters = htmlFiles.mapIndexed { idx, f ->
                EpubChapter(
                    index = idx,
                    title = "Chương ${idx + 1}",
                    file = f,
                    relativePathFromRoot = f.relativeTo(extractRoot).invariantSeparatorsPath
                )
            }
            val toc = chapters.map { TocEntry(it.title, it.index) }
            return ParsedEpub(
                title = epubFile.nameWithoutExtension,
                author = "",
                rootDir = extractRoot,
                chapters = chapters,
                toc = toc,
                coverFile = null
            )
        }

        val opfDir = opfFile.parentFile ?: extractRoot
        var title = ""
        var author = ""
        var coverMetaId = ""
        val manifest = linkedMapOf<String, ManifestItem>()
        val spineIds = mutableListOf<String>()
        var tocNcxId = ""

        opfFile.inputStream().use { input ->
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(input, null)

            var currentTag = ""
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val rawName = parser.name ?: ""
                        val localName = rawName.substringAfter(':')
                        currentTag = localName.lowercase()

                        when (currentTag) {
                            "meta" -> {
                                val metaName = parser.getAttributeValue(null, "name") ?: ""
                                val metaContent = parser.getAttributeValue(null, "content") ?: ""
                                if (metaName.equals("cover", ignoreCase = true) && metaContent.isNotBlank()) {
                                    coverMetaId = metaContent
                                }
                            }
                            "item" -> {
                                val id = parser.getAttributeValue(null, "id") ?: ""
                                val href = parser.getAttributeValue(null, "href") ?: ""
                                val mediaType = parser.getAttributeValue(null, "media-type") ?: ""
                                val props = parser.getAttributeValue(null, "properties") ?: ""
                                if (id.isNotBlank() && href.isNotBlank()) {
                                    manifest[id] = ManifestItem(id, href, mediaType, props)
                                }
                            }
                            "spine" -> {
                                tocNcxId = parser.getAttributeValue(null, "toc") ?: ""
                            }
                            "itemref" -> {
                                val idref = parser.getAttributeValue(null, "idref") ?: ""
                                if (idref.isNotBlank()) spineIds.add(idref)
                            }
                        }
                    }
                    XmlPullParser.TEXT -> {
                        val txt = parser.text?.trim().orEmpty()
                        if (txt.isNotEmpty()) {
                            if (currentTag == "title" && title.isBlank()) {
                                title = txt
                            } else if (currentTag == "creator" && author.isBlank()) {
                                author = txt
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        currentTag = ""
                    }
                }
                event = parser.next()
            }
        }

        val spineFiles = spineIds.mapNotNull { id ->
            val item = manifest[id] ?: return@mapNotNull null
            resolveChild(opfDir, item.href)?.takeIf { it.exists() }
        }

        val canonicalIndexMap = spineFiles.mapIndexed { idx, f ->
            f.canonicalPath to idx
        }.toMap()

        // Find Cover Image
        val coverItem = manifest.values.firstOrNull { it.properties.contains("cover-image") }
            ?: (if (coverMetaId.isNotBlank()) manifest[coverMetaId] else null)
            ?: manifest.values.firstOrNull {
                it.mediaType.startsWith("image/") &&
                    (it.id.contains("cover", ignoreCase = true) || it.href.contains("cover", ignoreCase = true))
            }
        val coverFile = coverItem?.let { resolveChild(opfDir, it.href) }?.takeIf { it.exists() }

        // Parse TOC (EPUB 3 nav or EPUB 2 NCX)
        val navItem = manifest.values.firstOrNull { it.properties.split(' ').contains("nav") }
        val ncxItem = (if (tocNcxId.isNotBlank()) manifest[tocNcxId] else null)
            ?: manifest.values.firstOrNull {
                it.mediaType.equals("application/x-dtbncx+xml", ignoreCase = true) ||
                    it.href.endsWith(".ncx", ignoreCase = true)
            }

        val tocEntries = mutableListOf<TocEntry>()
        if (navItem != null) {
            resolveChild(opfDir, navItem.href)?.takeIf { it.exists() }?.let { navFile ->
                tocEntries.addAll(parseNavHtmlToc(navFile, canonicalIndexMap))
            }
        }
        if (tocEntries.isEmpty() && ncxItem != null) {
            resolveChild(opfDir, ncxItem.href)?.takeIf { it.exists() }?.let { ncxFile ->
                tocEntries.addAll(parseNcxToc(ncxFile, canonicalIndexMap))
            }
        }

        val chapterTitleMap = tocEntries.groupBy { it.chapterIndex }
            .mapValues { it.value.first().title }

        val chapters = spineFiles.mapIndexed { idx, file ->
            val inferredTitle = chapterTitleMap[idx]
                ?: extractHtmlHeading(file)
                ?: "Chương ${idx + 1}"
            EpubChapter(
                index = idx,
                title = inferredTitle,
                file = file,
                relativePathFromRoot = file.relativeTo(extractRoot).invariantSeparatorsPath
            )
        }

        val finalToc = if (tocEntries.isNotEmpty()) {
            tocEntries
        } else {
            chapters.map { TocEntry(it.title, it.index) }
        }

        return ParsedEpub(
            title = title.ifBlank { epubFile.nameWithoutExtension },
            author = author,
            rootDir = extractRoot,
            chapters = chapters,
            toc = finalToc,
            coverFile = coverFile
        )
    }

    private fun parseContainerForOpf(containerFile: File): String? {
        return runCatching {
            containerFile.inputStream().use { input ->
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                parser.setInput(input, null)
                var event = parser.eventType
                while (event != XmlPullParser.END_DOCUMENT) {
                    if (event == XmlPullParser.START_TAG &&
                        parser.name.substringAfter(':').equals("rootfile", ignoreCase = true)
                    ) {
                        val fp = parser.getAttributeValue(null, "full-path")
                        if (!fp.isNullOrBlank()) return@use fp
                    }
                    event = parser.next()
                }
                null
            }
        }.getOrNull()
    }

    private fun parseNcxToc(ncxFile: File, canonicalMap: Map<String, Int>): List<TocEntry> {
        val entries = mutableListOf<TocEntry>()
        val ncxDir = ncxFile.parentFile ?: return entries
        runCatching {
            ncxFile.inputStream().use { input ->
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                parser.setInput(input, null)

                var inText = false
                var currentLabel = ""
                var event = parser.eventType
                while (event != XmlPullParser.END_DOCUMENT) {
                    when (event) {
                        XmlPullParser.START_TAG -> {
                            val tag = parser.name.substringAfter(':').lowercase()
                            if (tag == "text") {
                                inText = true
                                currentLabel = ""
                            } else if (tag == "content") {
                                val src = parser.getAttributeValue(null, "src") ?: ""
                                if (src.isNotBlank() && currentLabel.isNotBlank()) {
                                    val pathPart = src.substringBefore('#')
                                    val anchor = src.substringAfter('#', "")
                                    val resolved = resolveChild(ncxDir, pathPart)
                                    val chapIdx = resolved?.canonicalPath?.let { canonicalMap[it] }
                                    if (chapIdx != null) {
                                        entries.add(TocEntry(currentLabel.trim(), chapIdx, anchor))
                                        currentLabel = ""
                                    }
                                }
                            }
                        }
                        XmlPullParser.TEXT -> {
                            if (inText) currentLabel += parser.text.orEmpty()
                        }
                        XmlPullParser.END_TAG -> {
                            if (parser.name.substringAfter(':').equals("text", ignoreCase = true)) {
                                inText = false
                            }
                        }
                    }
                    event = parser.next()
                }
            }
        }
        return entries
    }

    private fun parseNavHtmlToc(navFile: File, canonicalMap: Map<String, Int>): List<TocEntry> {
        val entries = mutableListOf<TocEntry>()
        val navDir = navFile.parentFile ?: return entries
        runCatching {
            val content = navFile.readText(Charsets.UTF_8)
            val navBlock = Regex("""<nav[^>]*>([\s\S]*?)</nav>""", RegexOption.IGNORE_CASE)
                .find(content)?.groupValues?.get(1) ?: content
            val linkRegex = Regex("""<a[^>]+href\s*=\s*["']([^"']+)["'][^>]*>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
            for (match in linkRegex.findAll(navBlock)) {
                val rawHref = match.groupValues[1].trim()
                val label = match.groupValues[2].replace(Regex("<[^>]+>"), "").trim()
                if (rawHref.isNotBlank() && label.isNotBlank()) {
                    val pathPart = rawHref.substringBefore('#')
                    val anchor = rawHref.substringAfter('#', "")
                    val resolved = resolveChild(navDir, pathPart)
                    val chapIdx = resolved?.canonicalPath?.let { canonicalMap[it] }
                    if (chapIdx != null) {
                        entries.add(TocEntry(label, chapIdx, anchor))
                    }
                }
            }
        }
        return entries
    }

    private fun extractHtmlHeading(file: File): String? {
        return runCatching {
            val headSnippet = file.inputStream().bufferedReader(Charsets.UTF_8).use { reader ->
                val buf = CharArray(4096)
                val read = reader.read(buf)
                if (read > 0) String(buf, 0, read) else ""
            }
            val hMatch = Regex("""<h[1-3][^>]*>([\s\S]*?)</h[1-3]>""", RegexOption.IGNORE_CASE)
                .find(headSnippet)?.groupValues?.get(1)
                ?.replace(Regex("<[^>]+>"), "")
                ?.replace(Regex("\\s+"), " ")
                ?.trim()
            if (!hMatch.isNullOrBlank() && hMatch.length <= 90) return@runCatching hMatch

            val tMatch = Regex("""<title[^>]*>([\s\S]*?)</title>""", RegexOption.IGNORE_CASE)
                .find(headSnippet)?.groupValues?.get(1)
                ?.replace(Regex("\\s+"), " ")
                ?.trim()
            tMatch?.takeIf { it.isNotBlank() && !it.equals("unknown", ignoreCase = true) }
        }.getOrNull()
    }

    private fun resolveChild(baseDir: File, rawHref: String): File? {
        val clean = rawHref.substringBefore('#').substringBefore('?')
        val direct = File(baseDir, clean)
        if (direct.exists()) return direct
        val decoded = runCatching { URLDecoder.decode(clean, "UTF-8") }.getOrDefault(clean)
        return File(baseDir, decoded)
    }

    private fun unzipSafely(zipFile: File, targetDir: File) {
        val canonicalRoot = targetDir.canonicalPath + File.separator
        ZipFile(zipFile).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                val outFile = File(targetDir, entry.name)
                if (!outFile.canonicalPath.startsWith(canonicalRoot)) {
                    continue
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    zip.getInputStream(entry).use { input ->
                        FileOutputStream(outFile).use { output ->
                            input.copyTo(output)
                        }
                    }
                }
            }
        }
    }
}
