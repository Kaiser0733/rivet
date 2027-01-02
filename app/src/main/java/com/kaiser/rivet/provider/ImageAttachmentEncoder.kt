package com.kaiser.rivet.provider

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.kaiser.rivet.chat.DurableMediaPaths
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CancellationException

internal object ImageAttachmentEncoder {
    const val MAX_EDGE = 1024
    const val RETRY_EDGE = 768
    const val MAX_RAW_BYTES = 256 * 1024
    // Leave 32 KiB for metadata if a gateway echoes the viewport in a single SSE event.
    const val SHOT_BASE64_LIMIT = MAX_SSE_LINE_BYTES - 32 * 1024
    private const val SHOT_BYTES = SHOT_BASE64_LIMIT / 4 * 3
    private const val MAX_CACHE_BYTES = 8L * 1024 * 1024

    private data class CacheKey(
        val path: String,
        val limit: Int,
        val length: Long,
        val lastModified: Long,
    )

    private val cacheLock = Any()
    private val cache = LinkedHashMap<CacheKey, EncodedImage>(16, 0.75f, true)
    private var cachedBytes = 0L

    fun encodeForWire(path: String): EncodedImage? = encode(path, MAX_RAW_BYTES)

    fun encodeBrowserShot(path: String): EncodedImage? = encode(path, SHOT_BYTES)

    private fun encode(rawPath: String, limit: Int): EncodedImage? {
        try {
            val path = DurableMediaPaths.resolve(rawPath)
            val file = File(path)
            if (!file.isFile) {
                evictPath(path)
                return null
            }
            val key = CacheKey(path, limit, file.length(), file.lastModified())
            synchronized(cacheLock) {
                cache[key]?.let { return it }
            }
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, options)
            if (options.outWidth <= 0 || options.outHeight <= 0) return null
            val edge = maxOf(options.outWidth, options.outHeight)
            options.inSampleSize = Integer.highestOneBit((edge / MAX_EDGE).coerceAtLeast(1))
            options.inJustDecodeBounds = false
            val source = BitmapFactory.decodeFile(path, options) ?: return null
            val encoded = try {
                val buffer = JpegBuffer(limit)
                jpeg(source, MAX_EDGE, 78, buffer)
                    ?: jpeg(source, RETRY_EDGE, 60, buffer)
                    ?: if (limit == SHOT_BYTES) {
                        jpeg(source, 512, 55, buffer) ?: jpeg(source, 384, 48, buffer)
                    } else null
            } finally {
                source.recycle()
            }
            return encoded?.let { putCached(key, it) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        } catch (_: OutOfMemoryError) {
            return null
        }
    }

    private fun evictPath(path: String) {
        synchronized(cacheLock) {
            val iterator = cache.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key.path == path) {
                    cachedBytes -= entry.value.base64.length.toLong()
                    iterator.remove()
                }
            }
        }
    }

    private fun putCached(key: CacheKey, encoded: EncodedImage): EncodedImage {
        val entryBytes = encoded.base64.length.toLong()
        if (entryBytes > MAX_CACHE_BYTES) return encoded
        synchronized(cacheLock) {
            cache[key]?.let { return it }
            val stale = cache.entries.iterator()
            while (stale.hasNext()) {
                val entry = stale.next()
                if (entry.key.path == key.path && entry.key.limit == key.limit) {
                    cachedBytes -= entry.value.base64.length.toLong()
                    stale.remove()
                }
            }
            val oldest = cache.entries.iterator()
            while (cachedBytes + entryBytes > MAX_CACHE_BYTES && oldest.hasNext()) {
                val entry = oldest.next()
                cachedBytes -= entry.value.base64.length.toLong()
                oldest.remove()
            }
            cache[key] = encoded
            cachedBytes += entryBytes
            return encoded
        }
    }

    private fun jpeg(source: Bitmap, maxEdge: Int, quality: Int, buffer: JpegBuffer): EncodedImage? {
        val longest = maxOf(source.width, source.height)
        val scaled = if (longest <= maxEdge) source else {
            val ratio = maxEdge.toFloat() / longest
            Bitmap.createScaledBitmap(
                source,
                (source.width * ratio).toInt().coerceAtLeast(1),
                (source.height * ratio).toInt().coerceAtLeast(1),
                true,
            )
        }
        return try {
            buffer.reset()
            if (scaled.compress(Bitmap.CompressFormat.JPEG, quality, buffer)) buffer.encoded() else null
        } finally {
            if (scaled !== source) scaled.recycle()
        }
    }

    // Bitmap.compress can write multiple chunks. A prefix of a JPEG isn't a usable picture.
    private class JpegBuffer(limit: Int) : ByteArrayOutputStream(limit) {
        private var overflow = false

        override fun reset() {
            super.reset()
            overflow = false
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            if (length > buf.size - count) overflow = true
            if (!overflow) super.write(bytes, offset, length)
        }

        override fun write(value: Int) {
            if (count == buf.size) overflow = true
            if (!overflow) super.write(value)
        }

        fun encoded(): EncodedImage? = if (overflow || count == 0) null
            else EncodedImage("image/jpeg", Base64.encodeToString(buf, 0, count, Base64.NO_WRAP))
    }
}
