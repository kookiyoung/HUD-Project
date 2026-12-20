package com.casper.s9hud

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import android.util.LruCache
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

class AlbumArtCache(context: Context) {
    private val cacheDir: File = File(context.filesDir, "art_cache").apply {
        if (!exists()) mkdirs()
    }

    private val memoryCache = object : LruCache<String, Bitmap>(MAX_MEMORY_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun get(trackId: String): Bitmap? {
        if (trackId.isEmpty()) return null
        val key = safeCacheFileName(trackId)
        synchronized(memoryCache) {
            memoryCache.get(key)?.let { return it }
        }
        val file = File(cacheDir, key)
        if (!file.exists()) return null
        return try {
            val bmp = BitmapFactory.decodeFile(file.absolutePath)
            if (bmp != null) {
                file.setLastModified(System.currentTimeMillis())
                synchronized(memoryCache) {
                    memoryCache.put(key, bmp)
                }
            }
            bmp
        } catch (e: Exception) {
            Log.w(TAG, "Failed reading cached art for $trackId: ${e.message}")
            null
        }
    }

    fun decodeAndPut(trackId: String, artBase64: String): Bitmap? {
        if (trackId.isEmpty() || artBase64.isEmpty()) return null
        val key = safeCacheFileName(trackId)
        return try {
            val payload = stripDataUriPrefix(artBase64)
            val bytes = Base64.decode(payload, Base64.DEFAULT)
            if (bytes.isEmpty()) return null

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val sampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, MAX_ART_PX)

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return null
            val scaled = scaleDownIfNeeded(decoded, MAX_ART_PX)
            if (scaled !== decoded) {
                decoded.recycle()
            }

            synchronized(memoryCache) {
                memoryCache.put(key, scaled)
            }
            writeToDisk(key, scaled)
            trimDiskCache()
            scaled
        } catch (e: Exception) {
            Log.w(TAG, "Failed decoding art for $trackId: ${e.message}")
            null
        }
    }

    private fun writeToDisk(key: String, bitmap: Bitmap) {
        val outFile = File(cacheDir, key)
        try {
            FileOutputStream(outFile).use { fos ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 90, fos)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed persisting art cache $key: ${e.message}")
        }
    }

    private fun trimDiskCache() {
        val files = cacheDir.listFiles() ?: return
        if (files.size <= MAX_DISK_FILES) return
        files.sortBy { it.lastModified() }
        val toDelete = files.size - MAX_DISK_FILES
        for (i in 0 until toDelete) {
            files[i].delete()
        }
    }

    private fun scaleDownIfNeeded(bitmap: Bitmap, maxPx: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val longest = maxOf(w, h)
        if (longest <= maxPx || w <= 0 || h <= 0) return bitmap
        val ratio = maxPx.toFloat() / longest.toFloat()
        val nw = maxOf(1, (w * ratio).toInt())
        val nh = maxOf(1, (h * ratio).toInt())
        return Bitmap.createScaledBitmap(bitmap, nw, nh, true)
    }

    private fun computeInSampleSize(rawW: Int, rawH: Int, maxPx: Int): Int {
        var sample = 1
        var longest = maxOf(rawW, rawH)
        while (longest / 2 >= maxPx) {
            longest /= 2
            sample *= 2
        }
        return sample
    }

    companion object {
        private const val TAG = "CasperHUD"
        private const val MAX_ART_PX = 160
        private const val MAX_MEMORY_BYTES = 6 * 1024 * 1024
        private const val MAX_DISK_FILES = 100

        fun stripDataUriPrefix(raw: String): String {
            val idx = raw.indexOf("base64,")
            return if (idx >= 0 && raw.startsWith("data:")) raw.substring(idx + 7) else raw
        }

        fun safeCacheFileName(trackId: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(trackId.toByteArray(StandardCharsets.UTF_8))
            val sb = StringBuilder(digest.size * 2 + 4)
            for (b in digest) {
                val v = b.toInt() and 0xFF
                sb.append("0123456789abcdef"[v ushr 4])
                sb.append("0123456789abcdef"[v and 0x0F])
            }
            sb.append(".png")
            return sb.toString()
        }
    }
}
