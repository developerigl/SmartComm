package com.smartcomm.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

data class StatusItem(
    val id: String,
    val deviceId: String,
    val displayName: String,
    val authorPhone: String,
    val mediaType: String, // "text", "photo", "video"
    val caption: String,
    val bgColor: String,
    val mediaUrl: String,
    val mediaSizeBytes: Long,
    val fileName: String,
    val createdAtMs: Long,
    val expiresAtMs: Long
)

object StatusHubManager {
    private const val PREFS = "smartcomm_status_prefs"
    private const val FEED_CACHE_TTL_MS = 60_000L

    @Volatile
    private var cachedFeed: List<StatusItem>? = null

    @Volatile
    private var cachedFeedAtMs: Long = 0L

    fun getCachedStatusFeed(): List<StatusItem>? {
        val list = cachedFeed ?: return null
        return if (System.currentTimeMillis() - cachedFeedAtMs < FEED_CACHE_TTL_MS) list else null
    }

    fun invalidateStatusFeedCache() {
        cachedFeed = null
        cachedFeedAtMs = 0L
    }

    fun getDisplayName(context: Context): String {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("display_name", "").orEmpty().trim()
        if (saved.isNotBlank()) return saved
        val email = ContactAndCallStore.getLinkedGmail(context).trim()
        if (email.contains("@")) {
            return email.substringBefore("@").replaceFirstChar { it.uppercase() }
        }
        return "SmartComm User"
    }

    fun saveDisplayName(context: Context, name: String) {
        val clean = name.trim().take(48)
        if (clean.isNotBlank()) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString("display_name", clean).apply()
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return ""
        return when {
            bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
            bytes >= 1024L -> "${bytes / 1024L} KB"
            else -> "$bytes B"
        }
    }

    fun queryUriSizeAndName(context: Context, uri: Uri, fallbackName: String): Pair<String, Long> {
        var name = fallbackName
        var size = 0L
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nIdx >= 0) name = c.getString(nIdx)?.takeIf { it.isNotBlank() } ?: fallbackName
                    if (sIdx >= 0) size = c.getLong(sIdx)
                }
            }
        } catch (_: Exception) {
        }
        return Pair(name, size)
    }

    fun statusCacheDir(context: Context): File {
        val dir = File(context.filesDir, "status_media_cache")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun findCachedStatusMedia(context: Context, statusId: String, fileName: String): File? {
        val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_").takeLast(48).ifBlank { "media.bin" }
        val f = File(statusCacheDir(context), "${statusId}_$safeName")
        return if (f.exists() && f.length() > 0L) f else null
    }

    // Fetches ONLY tiny metadata JSON (~1-2 KB). NEVER downloads any photo or video automatically.
    fun fetchStatusFeedSync(context: Context, forceRefresh: Boolean = false): Pair<Boolean, List<StatusItem>> {
        if (!forceRefresh) {
            getCachedStatusFeed()?.let { return Pair(true, it) }
        }
        if (!MediaRelayHelper.isDataAvailable(context)) return Pair(false, emptyList())
        val baseUrl = MediaRelayHelper.getRelayUrl(context).trim().trimEnd('/')
        val key = MediaRelayHelper.getRelayKey(context).trim()
        if (!baseUrl.startsWith("https://") || key.isBlank()) return Pair(false, emptyList())

        return try {
            val conn = URL("$baseUrl/api/status/feed").openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 8000
            conn.readTimeout = 10000
            conn.setRequestProperty("Authorization", "Bearer $key")
            conn.setRequestProperty("X-Device-Id", SmartCommIdentity.getOrCreateDeviceId(context))
            if (conn.responseCode !in 200..299) return Pair(false, emptyList())

            val root = JSONObject(conn.inputStream.bufferedReader().readText())
            val arr = root.optJSONArray("statuses") ?: return Pair(true, emptyList())
            val out = mutableListOf<StatusItem>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id").trim()
                if (id.isBlank()) continue
                out.add(
                    StatusItem(
                        id = id,
                        deviceId = o.optString("device_id"),
                        displayName = o.optString("display_name", "SmartComm User"),
                        authorPhone = o.optString("author_phone"),
                        mediaType = o.optString("media_type", "text"),
                        caption = o.optString("caption"),
                        bgColor = o.optString("bg_color", "#182538"),
                        mediaUrl = o.optString("media_url"),
                        mediaSizeBytes = o.optLong("media_size_bytes", 0L),
                        fileName = o.optString("file_name"),
                        createdAtMs = o.optLong("created_at", 0L),
                        expiresAtMs = o.optLong("expires_at", 0L)
                    )
                )
            }
            cachedFeed = out
            cachedFeedAtMs = System.currentTimeMillis()
            Pair(true, out)
        } catch (_: Exception) {
            Pair(false, emptyList())
        }
    }

    fun postTextStatusSync(context: Context, caption: String, bgColor: String): Pair<Boolean, String> {
        if (!MediaRelayHelper.isDataAvailable(context)) {
            return Pair(false, "Offline — connect mobile data or Wi-Fi to post Status")
        }
        return postStatusPayloadSync(
            context = context,
            mediaType = "text",
            caption = caption.trim(),
            bgColor = bgColor,
            mediaUrl = "",
            mediaSizeBytes = 0L,
            fileName = ""
        )
    }

    fun postMediaStatusSync(
        context: Context,
        uri: Uri,
        mediaType: String, // "photo" or "video"
        caption: String
    ): Pair<Boolean, String> {
        if (!MediaRelayHelper.isDataAvailable(context)) {
            return Pair(false, "Offline — connect mobile data or Wi-Fi to post Status")
        }
        val fallback = if (mediaType == "video") "status_clip.mp4" else "status_photo.jpg"
        val (fileName, sizeBytes) = queryUriSizeAndName(context, uri, fallback)
        if (sizeBytes > 15L * 1024L * 1024L) {
            return Pair(false, "Clip too large (max 15 MB)")
        }

        val mime = if (mediaType == "video") "video/mp4" else "image/jpeg"
        val tempId = "st_${System.currentTimeMillis()}"
        val cached = MediaRelayHelper.cacheLocalCopy(context, uri, tempId, fileName)
            ?: return Pair(false, "Could not prepare selected file")
        val actualSize = cached.length()

        val uploadedUrl = MediaRelayHelper.uploadFileOverData(context, cached, mime, fileName)
        try { cached.delete() } catch (_: Exception) {}
        if (uploadedUrl.isNullOrBlank()) {
            return Pair(false, MediaRelayHelper.lastUploadError.ifBlank { "Status upload failed" })
        }

        return postStatusPayloadSync(
            context = context,
            mediaType = mediaType,
            caption = caption.trim(),
            bgColor = "#131C2B",
            mediaUrl = uploadedUrl,
            mediaSizeBytes = actualSize,
            fileName = fileName
        )
    }

    private fun postStatusPayloadSync(
        context: Context,
        mediaType: String,
        caption: String,
        bgColor: String,
        mediaUrl: String,
        mediaSizeBytes: Long,
        fileName: String
    ): Pair<Boolean, String> {
        val baseUrl = MediaRelayHelper.getRelayUrl(context).trim().trimEnd('/')
        val key = MediaRelayHelper.getRelayKey(context).trim()
        if (!baseUrl.startsWith("https://") || key.isBlank()) {
            return Pair(false, "Cloud relay is not configured")
        }

        return try {
            val (phoneNum, _) = SmartCommIdentity.getMostCommonSmsNumber(context)
            val payload = JSONObject().apply {
                put("device_id", SmartCommIdentity.getOrCreateDeviceId(context))
                put("display_name", getDisplayName(context))
                put("author_phone", phoneNum)
                put("media_type", mediaType)
                put("caption", caption)
                put("bg_color", bgColor)
                put("media_url", mediaUrl)
                put("media_size_bytes", mediaSizeBytes)
                put("file_name", fileName)
            }

            val conn = URL("$baseUrl/api/status/post").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Authorization", "Bearer $key")
            conn.setRequestProperty("X-Device-Id", SmartCommIdentity.getOrCreateDeviceId(context))
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            if (code in 200..299) {
                invalidateStatusFeedCache()
                Pair(true, "Status posted (visible for 24h)")
            } else {
                Pair(false, "Status post failed (HTTP $code)")
            }
        } catch (e: Exception) {
            Pair(false, "Status error: ${e.message ?: "network error"}")
        }
    }

    fun downloadStatusMediaOnDemand(
        context: Context,
        statusId: String,
        mediaUrl: String,
        fileName: String,
        onComplete: (File?) -> Unit
    ) {
        val existing = findCachedStatusMedia(context, statusId, fileName)
        if (existing != null) {
            onComplete(existing)
            return
        }
        if (!MediaRelayHelper.isDataAvailable(context) || !mediaUrl.startsWith("https://")) {
            onComplete(null)
            return
        }
        val appCtx = context.applicationContext
        Thread {
            val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_").takeLast(48).ifBlank { "media.bin" }
            val outFile = File(statusCacheDir(appCtx), "${statusId}_$safeName")
            val result = try {
                val conn = URL(mediaUrl).openConnection() as HttpURLConnection
                conn.connectTimeout = 15_000
                conn.readTimeout = 30_000
                if (conn.responseCode in 200..299) {
                    conn.inputStream.use { inp ->
                        outFile.outputStream().use { out -> inp.copyTo(out) }
                    }
                    if (outFile.exists() && outFile.length() > 0L) outFile else null
                } else {
                    null
                }
            } catch (_: Exception) {
                try { outFile.delete() } catch (_: Exception) {}
                null
            }
            onComplete(result)
        }.start()
    }

    fun deleteStatusSync(context: Context, statusId: String): Boolean {
        val baseUrl = MediaRelayHelper.getRelayUrl(context).trim().trimEnd('/')
        val key = MediaRelayHelper.getRelayKey(context).trim()
        if (!baseUrl.startsWith("https://") || key.isBlank()) return false
        return try {
            val payload = JSONObject().apply {
                put("id", statusId)
                put("device_id", SmartCommIdentity.getOrCreateDeviceId(context))
            }
            val conn = URL("$baseUrl/api/status/delete").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 8000
            conn.readTimeout = 10000
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Authorization", "Bearer $key")
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val ok = conn.responseCode in 200..299
            if (ok) invalidateStatusFeedCache()
            ok
        } catch (_: Exception) {
            false
        }
    }
}
