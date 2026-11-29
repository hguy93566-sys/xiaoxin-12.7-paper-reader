package com.xiaoxin.paperreader.parser

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.util.zip.ZipFile

object CbzParser {

    private val imageExts = setOf("jpg", "jpeg", "png", "webp", "bmp")
    private val numSplitRegex = Regex("(?<=\\D)(?=\\d)|(?<=\\d)(?=\\D)")

    fun listImageEntries(cbzFile: File): List<String> {
        if (!cbzFile.exists()) return emptyList()
        return runCatching {
            ZipFile(cbzFile).use { zip ->
                val names = mutableListOf<String>()
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    if (!e.isDirectory && !e.name.contains("__MACOSX")) {
                        val ext = e.name.substringAfterLast('.', "").lowercase()
                        if (ext in imageExts) {
                            names.add(e.name)
                        }
                    }
                }
                names.sortedWith { a, b -> naturalCompare(a, b) }
            }
        }.getOrDefault(emptyList())
    }

    fun decodePage(cbzFile: File, entryName: String, maxDimension: Int = 2400): Bitmap? {
        return runCatching {
            ZipFile(cbzFile).use { zip ->
                val entry = zip.getEntry(entryName) ?: return@use null
                val rawBytes = zip.getInputStream(entry).use { it.readBytes() }

                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
                var sample = 1
                while (bounds.outWidth / sample > maxDimension || bounds.outHeight / sample > maxDimension) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts)
            }
        }.getOrNull()
    }

    private fun naturalCompare(a: String, b: String): Int {
        val partsA = a.split(numSplitRegex)
        val partsB = b.split(numSplitRegex)
        val len = minOf(partsA.size, partsB.size)
        for (i in 0 until len) {
            val pa = partsA[i]
            val pb = partsB[i]
            val na = pa.toBigIntegerOrNull()
            val nb = pb.toBigIntegerOrNull()
            val cmp = if (na != null && nb != null) {
                na.compareTo(nb)
            } else {
                pa.compareTo(pb, ignoreCase = true)
            }
            if (cmp != 0) return cmp
        }
        return partsA.size.compareTo(partsB.size)
    }
}
