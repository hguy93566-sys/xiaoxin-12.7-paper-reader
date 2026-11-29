package com.xiaoxin.paperreader.storage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.os.Looper
import android.util.LruCache
import android.webkit.WebView
import java.io.File
import java.util.concurrent.ConcurrentHashMap

object BookMemoryCache {

    // 18 MB RAM LruCache for decoded cover thumbnails -> locked 144fps scrolling on Xiaoxin 12.7 Pro
    private val coverCache = object : LruCache<String, Bitmap>(18 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    // Keep last 4 parsed EPUB/TXT structures in memory for <10ms instant book reopen
    private val parsedBookCache = LruCache<String, Any>(4)

    // Cache Typefaces so assets/files are never parsed twice
    private val typefaceCache = ConcurrentHashMap<String, Typeface>()

    @Volatile
    private var webViewWarmedUp = false

    fun getCover(path: String): Bitmap? = coverCache.get(path)

    fun decodeAndCacheCover(path: String, maxW: Int = 380, maxH: Int = 540): Bitmap? {
        coverCache.get(path)?.let { if (!it.isRecycled) return it }
        val f = File(path)
        if (!f.exists()) return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            while (bounds.outWidth / sample > maxW * 2 || bounds.outHeight / sample > maxH * 2) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565 // Half RAM footprint for opaque covers!
            }
            BitmapFactory.decodeFile(path, opts)?.also { bmp ->
                coverCache.put(path, bmp)
            }
        }.getOrNull()
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> getParsedBook(cacheKey: String): T? = parsedBookCache.get(cacheKey) as? T

    fun putParsedBook(cacheKey: String, parsed: Any) {
        parsedBookCache.put(cacheKey, parsed)
    }

    fun evictBook(bookId: String) {
        parsedBookCache.snapshot().keys
            .filter { it.startsWith("$bookId:") }
            .forEach { parsedBookCache.remove(it) }
    }

    fun getAssetTypeface(context: Context, assetPath: String): Typeface {
        return typefaceCache.getOrPut("asset:$assetPath") {
            runCatching { Typeface.createFromAsset(context.assets, assetPath) }
                .getOrDefault(Typeface.SERIF)
        }
    }

    fun getFileTypeface(file: File): Typeface {
        return typefaceCache.getOrPut("file:${file.absolutePath}") {
            runCatching { Typeface.createFromFile(file) }
                .getOrDefault(Typeface.SERIF)
        }
    }

    fun prewarmWebViewEngine(context: Context) {
        if (webViewWarmedUp) return
        Looper.myQueue().addIdleHandler {
            if (!webViewWarmedUp) {
                webViewWarmedUp = true
                runCatching {
                    val dummy = WebView(context.applicationContext)
                    dummy.destroy()
                }
            }
            false
        }
    }
}
