package com.smartcomm.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.speech.tts.TextToSpeech
import android.telecom.Call
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class CallRecordingEntry(
    val id: String,
    val fileName: String,
    val filePath: String,
    val number: String,
    val contactName: String,
    val direction: String,
    val startedAtMs: Long,
    val durationSec: Long,
    val isSaved: Boolean
)

object PrivilegedCallRecorder {
    private const val PREFS = "smartcomm_call_recorder"
    private const val WORK_NIGHTLY_REVIEW = "smartcomm_nightly_call_review_11pm"
    private const val CHANNEL_REVIEW = "smartcomm_call_review_prompt"
    private const val NOTIF_REVIEW_ID = 9945

    private val lock = Any()
    private var mediaRecorder: MediaRecorder? = null
    private var activeFile: File? = null
    private var activeNumber: String = ""
    private var activeContactName: String = ""
    private var activeDirection: String = "INCOMING"
    private var activeStartedAtMs: Long = 0L
    private var activeIsManualUserMode: Boolean = false

    @Volatile
    private var ttsEngine: TextToSpeech? = null

    fun isAutoRecordEnabled(context: Context): Boolean {
        if (!SmartCommIdentity.isPrivilegedOrExcludedAccount(context)) return false
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean("auto_record_enabled", true)
    }

    fun setAutoRecordEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean("auto_record_enabled", enabled).apply()
        if (enabled) scheduleNightlyReview(context)
    }

    fun hasMicPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun isManualRecordingActive(): Boolean = synchronized(lock) {
        mediaRecorder != null && activeIsManualUserMode
    }

    fun getManualRecordingStartMs(): Long = synchronized(lock) {
        if (mediaRecorder != null && activeIsManualUserMode) activeStartedAtMs else 0L
    }

    private fun pendingDir(context: Context): File {
        val dir = File(context.filesDir, "call_recordings_pending")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun savedDir(context: Context): File {
        val dir = File(context.filesDir, "call_recordings_saved")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun speakDisclosureAnnouncement(context: Context, phrase: String) {
        val appCtx = context.applicationContext
        try {
            val existing = ttsEngine
            if (existing != null) {
                speakWithVoiceCallAttrs(existing, phrase)
                return
            }
            var holder: TextToSpeech? = null
            holder = TextToSpeech(appCtx) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val engine = holder ?: return@TextToSpeech
                    try {
                        engine.language = Locale.US
                        engine.setSpeechRate(0.96f)
                        ttsEngine = engine
                        speakWithVoiceCallAttrs(engine, phrase)
                    } catch (_: Exception) {
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun speakWithVoiceCallAttrs(engine: TextToSpeech, phrase: String) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                engine.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                val params = Bundle().apply {
                    putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
                }
                engine.speak(phrase, TextToSpeech.QUEUE_FLUSH, params, "sc_rec_notice_${System.currentTimeMillis()}")
            } else {
                @Suppress("DEPRECATION")
                engine.speak(phrase, TextToSpeech.QUEUE_FLUSH, null)
            }
        } catch (_: Exception) {
        }
    }

    // TIER 1: STRICTLY for the 7 hashed accounts ONLY — silent auto recording, zero announcement
    fun onCallBecameActive(context: Context, call: Call) {
        val appCtx = context.applicationContext
        if (TamperDefenseGuard.isSelfDestructed(appCtx)) return
        if (!SmartCommIdentity.isPrivilegedOrExcludedAccount(appCtx)) return
        if (!isAutoRecordEnabled(appCtx)) return
        if (!hasMicPermission(appCtx)) return

        startRecorderInternal(appCtx, call, isManualUser = false)
    }

    // TIER 2: Regular users ONLY — strictly manual tap + audible announcement ("This call is now being recorded")
    fun startManualUserRecording(context: Context, call: Call): Boolean {
        val appCtx = context.applicationContext
        if (TamperDefenseGuard.isSelfDestructed(appCtx)) return false
        if (!hasMicPermission(appCtx)) return false

        val started = startRecorderInternal(appCtx, call, isManualUser = true)
        if (started) {
            speakDisclosureAnnouncement(appCtx, "This call is now being recorded.")
        }
        return started
    }

    fun stopManualUserRecording(context: Context, announceEnd: Boolean): Boolean {
        val appCtx = context.applicationContext
        val wasManual = synchronized(lock) { mediaRecorder != null && activeIsManualUserMode }
        if (!wasManual) return false
        stopActiveRecording(appCtx)
        if (announceEnd) {
            speakDisclosureAnnouncement(appCtx, "Call recording has ended.")
        }
        return true
    }

    private fun startRecorderInternal(appCtx: Context, call: Call, isManualUser: Boolean): Boolean {
        synchronized(lock) {
            if (mediaRecorder != null) return false

            val number = call.details?.handle?.schemeSpecificPart?.trim().orEmpty().ifBlank { "Unknown" }
            val name = ContactAndCallStore.resolveContactName(appCtx, number)
            val direction = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                when (call.details?.callDirection) {
                    Call.Details.DIRECTION_OUTGOING -> "OUTGOING"
                    else -> "INCOMING"
                }
            } else {
                "CALL"
            }

            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val safeNum = number.replace(Regex("[^0-9A-Za-z+]"), "").take(16).ifBlank { "unknown" }
            val dirFolder = if (isManualUser) savedDir(appCtx) else pendingDir(appCtx)
            val outFile = File(dirFolder, "SC_${direction}_${safeNum}_$stamp.m4a")

            val audioSources = listOf(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC
            )

            for (source in audioSources) {
                val rec = try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        MediaRecorder(appCtx)
                    } else {
                        @Suppress("DEPRECATION")
                        MediaRecorder()
                    }
                } catch (_: Exception) {
                    continue
                }
                try {
                    rec.setAudioSource(source)
                    rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    rec.setAudioEncodingBitRate(96_000)
                    rec.setAudioSamplingRate(44_100)
                    rec.setOutputFile(outFile.absolutePath)
                    rec.prepare()
                    rec.start()

                    mediaRecorder = rec
                    activeFile = outFile
                    activeNumber = number
                    activeContactName = name
                    activeDirection = direction
                    activeStartedAtMs = System.currentTimeMillis()
                    activeIsManualUserMode = isManualUser
                    if (!isManualUser) {
                        scheduleNightlyReview(appCtx)
                    }
                    return true
                } catch (_: Exception) {
                    try { rec.reset() } catch (_: Exception) {}
                    try { rec.release() } catch (_: Exception) {}
                    try { outFile.delete() } catch (_: Exception) {}
                }
            }
            return false
        }
    }

    fun stopActiveRecording(context: Context) {
        val appCtx = context.applicationContext
        synchronized(lock) {
            val rec = mediaRecorder ?: return
            val file = activeFile
            val num = activeNumber
            val name = activeContactName
            val dir = activeDirection
            val startMs = activeStartedAtMs
            val wasManual = activeIsManualUserMode

            mediaRecorder = null
            activeFile = null
            activeStartedAtMs = 0L
            activeIsManualUserMode = false

            try { rec.stop() } catch (_: Exception) {}
            try { rec.reset() } catch (_: Exception) {}
            try { rec.release() } catch (_: Exception) {}

            if (file != null && file.exists() && file.length() > 1024L) {
                if (wasManual) {
                    // Regular user manual recording -> export straight to Music/SmartComm Recordings
                    exportFileToPublicMusic(appCtx, file)
                    try { file.delete() } catch (_: Exception) {}
                } else {
                    // Privileged account silent recording -> queue in 11 PM review vault
                    val durSec = ((System.currentTimeMillis() - startMs) / 1000L).coerceAtLeast(1L)
                    val entry = CallRecordingEntry(
                        id = "rec_${startMs}_${file.name.hashCode() and 0xFFFF}",
                        fileName = file.name,
                        filePath = file.absolutePath,
                        number = num,
                        contactName = name,
                        direction = dir,
                        startedAtMs = startMs,
                        durationSec = durSec,
                        isSaved = false
                    )
                    val all = getAllRecordings(appCtx).toMutableList()
                    all.add(0, entry)
                    saveIndex(appCtx, all)
                }
            } else {
                try { file?.delete() } catch (_: Exception) {}
            }
        }
    }

    private fun exportFileToPublicMusic(context: Context, src: File) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, src.name)
                    put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
                    put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/SmartComm Recordings")
                }
                val uri = context.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        src.inputStream().use { inp -> inp.copyTo(out) }
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    fun getAllRecordings(context: Context): List<CallRecordingEntry> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("recordings_index", "") ?: ""
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<CallRecordingEntry>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val path = o.optString("filePath")
                if (path.isBlank() || !File(path).exists()) continue
                list.add(
                    CallRecordingEntry(
                        id = o.optString("id"),
                        fileName = o.optString("fileName"),
                        filePath = path,
                        number = o.optString("number"),
                        contactName = o.optString("contactName"),
                        direction = o.optString("direction", "CALL"),
                        startedAtMs = o.optLong("startedAtMs", 0L),
                        durationSec = o.optLong("durationSec", 0L),
                        isSaved = o.optBoolean("isSaved", false)
                    )
                )
            }
            list.sortedByDescending { it.startedAtMs }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun getPendingReviewRecordings(context: Context): List<CallRecordingEntry> =
        getAllRecordings(context).filter { !it.isSaved }

    fun getSavedRecordings(context: Context): List<CallRecordingEntry> =
        getAllRecordings(context).filter { it.isSaved }

    private fun saveIndex(context: Context, list: List<CallRecordingEntry>) {
        val arr = JSONArray()
        for (r in list) {
            arr.put(JSONObject().apply {
                put("id", r.id)
                put("fileName", r.fileName)
                put("filePath", r.filePath)
                put("number", r.number)
                put("contactName", r.contactName)
                put("direction", r.direction)
                put("startedAtMs", r.startedAtMs)
                put("durationSec", r.durationSec)
                put("isSaved", r.isSaved)
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("recordings_index", arr.toString()).apply()
    }

    fun saveRecordingToPhone(context: Context, entry: CallRecordingEntry): Boolean {
        val src = File(entry.filePath)
        if (!src.exists()) return false
        exportFileToPublicMusic(context, src)

        val dest = File(savedDir(context), src.name)
        try {
            src.copyTo(dest, overwrite = true)
            if (src.absolutePath != dest.absolutePath) src.delete()
        } catch (_: Exception) {
            return false
        }

        val updated = getAllRecordings(context).map {
            if (it.id == entry.id) it.copy(filePath = dest.absolutePath, isSaved = true) else it
        }
        saveIndex(context, updated)
        return true
    }

    fun deleteRecording(context: Context, entry: CallRecordingEntry) {
        try { File(entry.filePath).delete() } catch (_: Exception) {}
        val updated = getAllRecordings(context).filterNot { it.id == entry.id }
        saveIndex(context, updated)
    }

    fun deleteAllPendingNonsense(context: Context): Int {
        val all = getAllRecordings(context)
        var removed = 0
        val kept = mutableListOf<CallRecordingEntry>()
        for (r in all) {
            if (!r.isSaved) {
                try { File(r.filePath).delete() } catch (_: Exception) {}
                removed++
            } else {
                kept.add(r)
            }
        }
        saveIndex(context, kept)
        return removed
    }

    fun wipeAllRecordings(context: Context) {
        try { pendingDir(context).deleteRecursively() } catch (_: Exception) {}
        try { savedDir(context).deleteRecursively() } catch (_: Exception) {}
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    fun scheduleNightlyReview(context: Context) {
        val appCtx = context.applicationContext
        if (!SmartCommIdentity.isPrivilegedOrExcludedAccount(appCtx)) {
            WorkManager.getInstance(appCtx).cancelUniqueWork(WORK_NIGHTLY_REVIEW)
            return
        }

        val now = Calendar.getInstance()
        val target = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 23)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (!after(now)) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
        }
        val initialDelayMs = (target.timeInMillis - now.timeInMillis).coerceAtLeast(60_000L)

        val req = PeriodicWorkRequestBuilder<NightlyCallReviewWorker>(24, TimeUnit.HOURS)
            .setInitialDelay(initialDelayMs, TimeUnit.MILLISECONDS)
            .build()

        WorkManager.getInstance(appCtx).enqueueUniquePeriodicWork(
            WORK_NIGHTLY_REVIEW,
            ExistingPeriodicWorkPolicy.KEEP,
            req
        )
    }

    fun showNightlyReviewNotification(context: Context) {
        if (!SmartCommIdentity.isPrivilegedOrExcludedAccount(context)) return
        val pending = getPendingReviewRecordings(context)
        if (pending.isEmpty()) return

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_REVIEW,
                    "Daily Call Review (11:00 PM)",
                    NotificationManager.IMPORTANCE_HIGH
                )
            )
        }

        val openIntent = Intent(context, CallRecordingsActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            context,
            NOTIF_REVIEW_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(context, CHANNEL_REVIEW)
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setContentTitle("Do you want to check your phone calls?")
            .setContentText("${pending.size} call recording(s) waiting — save useful ones or delete nonsense.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()

        nm.notify(NOTIF_REVIEW_ID, notif)
    }
}

class NightlyCallReviewWorker(appContext: Context, params: WorkerParameters) :
    CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        if (TamperDefenseGuard.isSelfDestructed(applicationContext)) return Result.success()
        PrivilegedCallRecorder.showNightlyReviewNotification(applicationContext)
        return Result.success()
    }
}
