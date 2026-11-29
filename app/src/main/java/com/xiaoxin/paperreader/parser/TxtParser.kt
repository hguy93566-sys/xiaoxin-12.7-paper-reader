package com.xiaoxin.paperreader.parser

import android.content.Context
import com.xiaoxin.paperreader.model.TocEntry
import com.xiaoxin.paperreader.storage.BookMemoryCache
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

data class TxtChapter(
    val index: Int,
    val title: String,
    val htmlBody: String
)

data class ParsedTxt(
    val chapters: List<TxtChapter>,
    val toc: List<TocEntry>
)

object TxtParser {

    private val headingRegex = Regex(
        """^\s*(Chương|CHƯƠNG|Hồi|HỒI|Quyển|QUYỂN|Phần|PHẦN|Chapter|CHAPTER|Mục|Tiết)\s+([\dIVXLCDM]+|[Mm]ột|[Hh]ai|[Bb]a|[Bb]ốn|[Nn]ăm|[Mm]ở đầu).*$"""
    )

    fun parse(file: File, context: Context? = null, bookId: String = file.name): ParsedTxt {
        val memKey = "$bookId:${file.lastModified()}:${file.length()}"
        BookMemoryCache.getParsedBook<ParsedTxt>(memKey)?.let { return it }

        val cacheFile = context?.let {
            val dir = File(it.cacheDir, "txt_fast_v2").apply { mkdirs() }
            File(dir, "${bookId}_${file.lastModified()}_${file.length()}.json")
        }
        if (cacheFile != null && cacheFile.exists()) {
            runCatching {
                val root = JSONObject(cacheFile.readText(Charsets.UTF_8))
                val arr = root.getJSONArray("chapters")
                val chaps = ArrayList<TxtChapter>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    chaps.add(TxtChapter(i, o.getString("t"), o.getString("h")))
                }
                if (chaps.isNotEmpty()) {
                    val parsed = ParsedTxt(chaps, chaps.map { TocEntry(it.title, it.index) })
                    BookMemoryCache.putParsedBook(memKey, parsed)
                    return parsed
                }
            }
        }

        // Stream line-by-line (64KB buffer) to prevent OutOfMemoryError on massive 30MB+ web novels!
        val finalChapters = ArrayList<TxtChapter>()
        var currentTitle = "Phần mở đầu"
        val currentParagraphs = ArrayList<String>(256)
        var sawMultipleChapters = false

        fun flushChapter(title: String, lines: List<String>, isSingleUntitled: Boolean) {
            if (lines.isEmpty() && finalChapters.isNotEmpty()) return
            val chunks = chunkParagraphs(lines, maxChars = 34_000)
            chunks.forEachIndexed { subIdx, chunkHtml ->
                val chapTitle = if (chunks.size > 1 && subIdx > 0) {
                    "$title (${subIdx + 1})"
                } else if (isSingleUntitled) {
                    if (chunks.size == 1) file.nameWithoutExtension else "Phần ${subIdx + 1}"
                } else {
                    title
                }
                finalChapters.add(
                    TxtChapter(
                        index = finalChapters.size,
                        title = chapTitle,
                        htmlBody = "<h2>${escapeHtml(chapTitle)}</h2>\n$chunkHtml"
                    )
                )
            }
        }

        val (charset, skipBytes) = detectFileCharsetAndBom(file)
        runCatching {
            FileInputStream(file).use { fis ->
                if (skipBytes > 0) fis.skip(skipBytes.toLong())
                BufferedReader(InputStreamReader(fis, charset), 65_536).use { reader ->
                    var rawLine: String?
                    while (reader.readLine().also { rawLine = it } != null) {
                        val trimmed = rawLine!!.trim()
                        if (trimmed.isEmpty()) continue
                        if (trimmed.length in 3..110 && headingRegex.matches(trimmed)) {
                            if (currentParagraphs.isNotEmpty()) {
                                sawMultipleChapters = true
                                flushChapter(currentTitle, currentParagraphs, isSingleUntitled = false)
                                currentParagraphs.clear()
                            }
                            currentTitle = trimmed
                        } else {
                            currentParagraphs.add(trimmed)
                        }
                    }
                }
            }
        }

        flushChapter(
            title = currentTitle,
            lines = currentParagraphs,
            isSingleUntitled = !sawMultipleChapters && currentTitle == "Phần mở đầu"
        )
        currentParagraphs.clear()

        if (finalChapters.isEmpty()) {
            finalChapters.add(
                TxtChapter(
                    index = 0,
                    title = file.nameWithoutExtension,
                    htmlBody = "<h2>${escapeHtml(file.nameWithoutExtension)}</h2><p>(Nội dung trống)</p>"
                )
            )
        }

        val toc = finalChapters.map { TocEntry(it.title, it.index) }
        val parsed = ParsedTxt(finalChapters, toc)
        BookMemoryCache.putParsedBook(memKey, parsed)

        // Only write JSON disk cache for medium-sized TXT files (< 5MB) to avoid heap/disk bloat
        if (cacheFile != null && file.length() <= 5L * 1024L * 1024L) {
            runCatching {
                val arr = JSONArray()
                finalChapters.forEach { c ->
                    arr.put(JSONObject().apply {
                        put("t", c.title)
                        put("h", c.htmlBody)
                    })
                }
                cacheFile.writeText(JSONObject().put("chapters", arr).toString(), Charsets.UTF_8)
            }
        }

        return parsed
    }

    private fun chunkParagraphs(lines: List<String>, maxChars: Int): List<String> {
        val result = ArrayList<String>()
        val sb = StringBuilder(minOf(maxChars + 512, 16_384))
        var charCount = 0

        for (line in lines) {
            if (line.isEmpty()) continue
            if (charCount + line.length > maxChars && sb.isNotEmpty()) {
                result.add(sb.toString())
                sb.clear()
                charCount = 0
            }
            sb.append("<p>").append(escapeHtml(line)).append("</p>\n")
            charCount += line.length
        }
        if (sb.isNotEmpty() || result.isEmpty()) {
            result.add(sb.toString())
        }
        return result
    }

    private fun escapeHtml(s: String): String {
        if (!s.contains('&') && !s.contains('<') && !s.contains('>') && !s.contains('"')) return s
        val sb = StringBuilder(s.length + 16)
        for (ch in s) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun detectFileCharsetAndBom(file: File): Pair<Charset, Int> {
        val head = ByteArray(8192)
        val n = runCatching {
            FileInputStream(file).use { it.read(head) }
        }.getOrDefault(-1)
        if (n <= 0) return Charsets.UTF_8 to 0

        if (n >= 3 &&
            head[0] == 0xEF.toByte() &&
            head[1] == 0xBB.toByte() &&
            head[2] == 0xBF.toByte()
        ) {
            return Charsets.UTF_8 to 3
        }
        if (n >= 2 &&
            head[0] == 0xFF.toByte() &&
            head[1] == 0xFE.toByte()
        ) {
            return Charsets.UTF_16LE to 2
        }
        if (n >= 2 &&
            head[0] == 0xFE.toByte() &&
            head[1] == 0xFF.toByte()
        ) {
            return Charsets.UTF_16BE to 2
        }

        // Trim trailing incomplete multi-byte UTF-8 sequence at boundary of 8KB sample
        var checkLen = n
        while (checkLen > maxOf(0, n - 4) && (head[checkLen - 1].toInt() and 0xC0) == 0x80) {
            checkLen--
        }
        if (checkLen > 0 && (head[checkLen - 1].toInt() and 0x80) != 0) {
            checkLen--
        }

        val isUtf8 = runCatching {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(head, 0, checkLen.coerceAtLeast(0)))
            true
        }.getOrDefault(false)

        return if (isUtf8) {
            Charsets.UTF_8 to 0
        } else {
            val fallback = runCatching { Charset.forName("windows-1258") }.getOrDefault(Charsets.ISO_8859_1)
            fallback to 0
        }
    }
}
