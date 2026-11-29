package com.xiaoxin.paperreader.network

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.xiaoxin.paperreader.storage.LibraryRepository
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class BatchStatusSnapshot(
    val isRunning: Boolean,
    val isPaused: Boolean,
    val completedCount: Int,
    val failedCount: Int,
    val totalQueued: Int,
    val currentTitle: String
)

object BatchDownloadManager {

    interface Listener {
        fun onBatchProgress(status: BatchStatusSnapshot)
        fun onSingleItemProgress(actionUrl: String, percent: Int?)
        fun onBookImported(title: String)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val workerPool = Executors.newFixedThreadPool(3)
    private val queue = ConcurrentLinkedQueue<RemoteBookEntry>()
    private val itemProgressMap = ConcurrentHashMap<String, Int>()
    private val listeners = ConcurrentLinkedQueue<Listener>()

    private val isRunning = AtomicBoolean(false)
    private val isPaused = AtomicBoolean(false)
    private val completedCount = AtomicInteger(0)
    private val failedCount = AtomicInteger(0)
    private val totalQueued = AtomicInteger(0)
    @Volatile
    private var currentTitle: String = ""

    fun addListener(l: Listener) {
        if (!listeners.contains(l)) listeners.add(l)
        l.onBatchProgress(getSnapshot())
    }

    fun removeListener(l: Listener) {
        listeners.remove(l)
    }

    fun getItemProgress(actionUrl: String): Int? = itemProgressMap[actionUrl]

    fun getSnapshot(): BatchStatusSnapshot = BatchStatusSnapshot(
        isRunning = isRunning.get(),
        isPaused = isPaused.get(),
        completedCount = completedCount.get(),
        failedCount = failedCount.get(),
        totalQueued = totalQueued.get(),
        currentTitle = currentTitle
    )

    fun enqueueBooks(context: Context, books: List<RemoteBookEntry>) {
        val appCtx = context.applicationContext
        val repo = LibraryRepository(appCtx)
        val lookup = repo.buildInstalledLookupIndex()

        val existingQueuedUrls = queue.map { it.actionUrl }.toHashSet()
        val seenInBatch = HashSet<String>()
        var added = 0
        for (b in books) {
            if (lookup.findBookId(b.actionUrl, b.title) != null) continue
            if (itemProgressMap.containsKey(b.actionUrl) || b.actionUrl in existingQueuedUrls) continue
            val canon = com.xiaoxin.paperreader.storage.BookMemoryCache.canonicalBookKey(b.title)
            if (canon.length >= 4 && !seenInBatch.add(canon)) continue
            queue.offer(b)
            existingQueuedUrls.add(b.actionUrl)
            added++
        }
        if (added == 0) return

        if (!isRunning.get()) {
            completedCount.set(0)
            failedCount.set(0)
            totalQueued.set(added)
            isPaused.set(false)
            isRunning.set(true)
            repeat(3) { spawnWorker(appCtx) }
        } else {
            totalQueued.addAndGet(added)
            if (isPaused.get()) {
                isPaused.set(false)
                repeat(3) { spawnWorker(appCtx) }
            }
        }
        broadcastSnapshot()
    }

    fun togglePause(context: Context) {
        if (!isRunning.get()) return
        val nowPaused = !isPaused.get()
        isPaused.set(nowPaused)
        if (!nowPaused) {
            repeat(3) { spawnWorker(context.applicationContext) }
        }
        broadcastSnapshot()
    }

    fun cancelAll() {
        queue.clear()
        isPaused.set(false)
        isRunning.set(false)
        itemProgressMap.clear()
        currentTitle = ""
        broadcastSnapshot()
    }

    private fun spawnWorker(appCtx: Context) {
        workerPool.execute {
            val repo = LibraryRepository(appCtx)
            while (isRunning.get() && !isPaused.get()) {
                val next = queue.poll() ?: break
                val key = next.actionUrl
                currentTitle = next.title
                itemProgressMap[key] = 1
                notifyItem(key, 1)
                broadcastSnapshot()

                // Double-check right before network download in case user already downloaded this book!
                if (repo.findExistingBook(sourceUrl = next.actionUrl, candidateTitle = next.title) != null) {
                    itemProgressMap.remove(key)
                    notifyItem(key, null)
                    completedCount.incrementAndGet()
                    mainHandler.post {
                        listeners.forEach { it.onBookImported(next.title) }
                    }
                    broadcastSnapshot()
                    continue
                }

                val payload = runCatching {
                    MultiSourceProviders.downloadBookToTemp(
                        context = appCtx,
                        cacheDir = appCtx.cacheDir,
                        entry = next,
                        maxTruyenFullChapters = 100
                    ) { pct ->
                        itemProgressMap[key] = pct
                        notifyItem(key, pct)
                    }
                }.getOrNull()

                val imported = if (payload != null) {
                    repo.importDownloadedFile(
                        tempFile = payload.file,
                        extHint = payload.ext,
                        fallbackTitle = payload.resolvedTitle,
                        fallbackAuthor = payload.resolvedAuthor,
                        sourceUrl = next.actionUrl,
                        storeTitle = next.title
                    )
                } else null

                itemProgressMap.remove(key)
                notifyItem(key, null)

                if (imported != null) {
                    completedCount.incrementAndGet()
                    mainHandler.post {
                        listeners.forEach { it.onBookImported(next.title) }
                    }
                } else {
                    failedCount.incrementAndGet()
                }
                broadcastSnapshot()
            }

            if (queue.isEmpty() && itemProgressMap.isEmpty() && !isPaused.get()) {
                isRunning.set(false)
                currentTitle = ""
                broadcastSnapshot()
            }
        }
    }

    private fun notifyItem(url: String, pct: Int?) {
        mainHandler.post {
            listeners.forEach { it.onSingleItemProgress(url, pct) }
        }
    }

    private fun broadcastSnapshot() {
        val snap = getSnapshot()
        mainHandler.post {
            listeners.forEach { it.onBatchProgress(snap) }
        }
    }
}
