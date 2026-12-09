package com.kaiser.rivet.browser

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal class BrowserUploadStore(
    private val root: File,
    private val authority: String,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val later: (Long, () -> Unit) -> Unit = { ms, task -> cleanup.schedule(task, ms, TimeUnit.MILLISECONDS) },
) {
    class Record(val upload: BrowserUploadFile, val file: File)
    class Batch(val records: List<Record>) {
        internal var readableUntil: Long? = null
    }
    private val batches = mutableSetOf<Batch>()

    @Synchronized fun reserve(files: List<UploadSnapshot>): Batch {
        val stored = batches.flatMap { it.records }
        val bytes = files.sumOf { it.size }
        if (files.size !in 1..8 || bytes > MAX_BROWSER_UPLOAD_BYTES ||
            stored.size + files.size > 32 || bytes + stored.sumOf { it.upload.size } > 2 * MAX_BROWSER_UPLOAD_BYTES) {
            throw BrowserFailure("browser_upload_cache_full", "The private upload cache is full. Wait for earlier uploads to expire.")
        }
        return Batch(files.map { f ->
            val token = UUID.randomUUID().toString()
            val uri = Uri.Builder().scheme("content").authority(authority).appendPath(token).appendPath(f.name).build()
            Record(BrowserUploadFile(uri, f.name, f.size, f.mime), File(root, token))
        }).also(batches::add)
    }

    fun prepareDirectory() {
        if (!root.isDirectory && !root.mkdirs() && !root.isDirectory) throw IOException("No private upload directory")
    }

    @Synchronized fun retain(batch: Batch) {
        check(batch in batches && batch.readableUntil == null)
        // Chromium opens these URIs after the chooser callback has returned.
        batch.readableUntil = now() + RETAIN_MS
        later(RETAIN_MS) { discard(batch) }
    }

    @Synchronized fun finish(batch: Batch) {
        if (batch.readableUntil == null) discard(batch)
    }

    @Synchronized fun find(uri: Uri): Record? = batches.asSequence()
        .filter { (it.readableUntil ?: Long.MIN_VALUE) > now() }
        .flatMap { it.records.asSequence() }.firstOrNull { it.upload.uri == uri }

    @Synchronized private fun discard(batch: Batch) {
        batch.readableUntil = Long.MIN_VALUE
        if (batch.records.all { it.file.delete() || !it.file.exists() }) batches.remove(batch)
        else later(60_000L) { discard(batch) }
    }

    fun cleanOrphans() = later(0) {
        synchronized(this) {
            val live = batches.flatMap { b -> b.records.map { it.file } }.toSet()
            root.listFiles()?.forEach { if (it !in live) it.delete() }
        }
    }

    companion object {
        const val RETAIN_MS = 10L * 60 * 1000
        private val cleanup = Executors.newSingleThreadScheduledExecutor { task ->
            Thread(task, "browser-upload-cleanup").apply { isDaemon = true }
        }
        private var instance: BrowserUploadStore? = null

        @Synchronized fun get(context: Context): BrowserUploadStore = instance
            ?: BrowserUploadStore(File(context.cacheDir, "browser-uploads"), "${context.packageName}.browser-uploads")
                .also { instance = it }
    }
}
