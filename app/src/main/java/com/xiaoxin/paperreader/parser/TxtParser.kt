package com.xiaoxin.paperreader.parser

import com.xiaoxin.paperreader.model.TocEntry
import java.io.File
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

    fun parse(file: File): ParsedTxt {
        val text = readSmartCharset(file).replace("\r\n", "\n").replace('\r', '\n')
        val lines = text.split('\n')

        val rawChapters = mutableListOf<Pair<String, MutableList<String>>>()
        var currentTitle = "Phần mở đầu"
        var currentLines = mutableListOf<String>()

        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.length in 3..110 && headingRegex.matches(trimmed)) {
                if (currentLines.any { it.isNotBlank() }) {
                    rawChapters.add(currentTitle to currentLines)
                }
                currentTitle = trimmed
                currentLines = mutableListOf()
            } else {
                currentLines.add(line)
            }
        }
        if (currentLines.any { it.isNotBlank() } || rawChapters.isEmpty()) {
            rawChapters.add(currentTitle to currentLines)
        }

        // Split oversized chapters (> 36,000 chars) so pagination stays instant
        val finalChapters = mutableListOf<TxtChapter>()
        for ((title, chapLines) in rawChapters) {
            val chunks = chunkParagraphs(chapLines, maxChars = 36_000)
            chunks.forEachIndexed { subIdx, chunkHtml ->
                val chapTitle = if (chunks.size > 1 && subIdx > 0) {
                    "$title (${subIdx + 1})"
                } else {
                    if (rawChapters.size == 1 && title == "Phần mở đầu") {
                        if (chunks.size == 1) file.nameWithoutExtension else "Phần ${subIdx + 1}"
                    } else title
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

        val toc = finalChapters.map { TocEntry(it.title, it.index) }
        return ParsedTxt(finalChapters, toc)
    }

    private fun chunkParagraphs(lines: List<String>, maxChars: Int): List<String> {
        val result = mutableListOf<String>()
        val sb = StringBuilder()
        var charCount = 0

        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val pHtml = "<p>${escapeHtml(line)}</p>\n"
            if (charCount + line.length > maxChars && sb.isNotEmpty()) {
                result.add(sb.toString())
                sb.clear()
                charCount = 0
            }
            sb.append(pHtml)
            charCount += line.length
        }
        if (sb.isNotEmpty() || result.isEmpty()) {
            result.add(sb.toString())
        }
        return result
    }

    private fun escapeHtml(s: String): String =
        s.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")

    private fun readSmartCharset(file: File): String {
        val bytes = file.readBytes()
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xFE.toByte()
        ) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        if (bytes.size >= 2 &&
            bytes[0] == 0xFE.toByte() &&
            bytes[1] == 0xFF.toByte()
        ) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }

        val sampleLen = bytes.size.coerceAtMost(16_384)
        val isUtf8 = runCatching {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes, 0, sampleLen))
            true
        }.getOrDefault(false)

        return if (isUtf8) {
            String(bytes, Charsets.UTF_8)
        } else {
            val fallback = runCatching { Charset.forName("windows-1258") }.getOrDefault(Charsets.ISO_8859_1)
            String(bytes, fallback)
        }
    }
}
