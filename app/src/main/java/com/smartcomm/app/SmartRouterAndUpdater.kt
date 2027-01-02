package com.smartcomm.app

import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.workDataOf
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.provider.Telephony
import android.widget.Toast
import android.widget.TextView
import android.widget.ProgressBar
import android.widget.LinearLayout
import android.graphics.Color
import androidx.core.content.FileProvider
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.io.FileOutputStream
import android.graphics.BitmapFactory
import android.graphics.Bitmap
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object MessageStatus {
    const val QUEUED_RETRY = 0     // Loading cycle (retrying every 5 min)
    const val SENT_TO_CARRIER = 1  // First-half tick (submitted to carrier)
    const val DISPATCHED = 2       // First-full tick (dispatched to recipient)
    const val DELIVERED = 3        // Second-half tick (delivered to handset)
    const val READ = 4             // Second-full tick (read / replied)
}

data class ChatMessage(
    val sender: String,
    val body: String,
    val isIncoming: Boolean,
    val timestamp: Long,
    val hasMedia: Boolean = false,
    val id: String = UUID.randomUUID().toString(),
    val status: Int = MessageStatus.DISPATCHED,
    val quotedText: String? = null,
    val subscriptionId: Int = -1
)

data class SmsGroup(
    val id: String,
    val name: String,
    val messageTemplate: String,
    val recipients: MutableList<String>,
    val monthlyEnabled: Boolean = true
)

object MessageStore {
    private const val PREFS = "smartcomm_prefs"
    private const val PREFS_DELETED = "smartcomm_deleted_threads"
    private const val PREFS_DELETED_MSGS = "smartcomm_deleted_single_msgs"
    private const val PREFS_ARCHIVED_MSGS = "smartcomm_archived_single_msgs"
    private const val PREFS_THREAD_META = "smartcomm_thread_meta"
    private val gson = Gson()
    private val ioExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var cachedMessages: List<ChatMessage>? = null

    @Volatile
    private var cachedArchivedMessages: List<ChatMessage>? = null

    @Volatile
    private var cachedGroups: List<SmsGroup>? = null

    @Volatile
    private var cachedDeletedMsgKeys: MutableSet<String>? = null

    @Volatile
    private var cachedCallerUrl: String? = null

    @Volatile
    private var cachedCallerKey: String? = null
    private val lastSendErrors = ConcurrentHashMap<String, String>()
    @Volatile
    private var latestGlobalSendError: String = ""

    fun setLastSendError(msgId: String, reason: String?) {
        if (reason.isNullOrBlank()) {
            lastSendErrors.remove(msgId)
        } else {
            val clean = reason.trim()
            lastSendErrors[msgId] = clean
            latestGlobalSendError = clean
        }
    }

    fun getLastSendError(msgId: String): String = lastSendErrors[msgId].orEmpty()

    fun getLastSendErrorLatest(): String = latestGlobalSendError

    fun messageFingerprint(sender: String, timestamp: Long, body: String): String =
        "${ContactAndCallStore.normalizeNumber(sender)}_${timestamp / 3000}_${body.take(24)}"

    @Synchronized
    private fun getDeletedMsgKeys(context: Context): MutableSet<String> {
        cachedDeletedMsgKeys?.let { return it }
        val loaded = context.getSharedPreferences(PREFS_DELETED_MSGS, Context.MODE_PRIVATE)
            .getStringSet("keys", emptySet())
            ?.toMutableSet()
            ?: mutableSetOf()
        cachedDeletedMsgKeys = loaded
        return loaded
    }

    @Synchronized
    fun isMessageDeleted(context: Context, sender: String, timestamp: Long, body: String): Boolean {
        val fp = messageFingerprint(sender, timestamp, body)
        return getDeletedMsgKeys(context).contains(fp)
    }

    @Synchronized
    fun saveAllMessages(context: Context, list: List<ChatMessage>) {
        val snapshot = list.toList()
        cachedMessages = snapshot
        val appCtx = context.applicationContext
        ioExecutor.execute {
            val encrypted = SecurityVault.encryptStrict(gson.toJson(snapshot)) ?: return@execute
            appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString("messages", encrypted).apply()
        }
    }

    @Synchronized
    fun saveMessage(context: Context, msg: ChatMessage) {
        val list = getMessages(context).toMutableList()
        list.removeAll { it.id == msg.id }
        list.add(0, msg)
        list.sortByDescending { it.timestamp }
        saveAllMessages(context, list.take(2500))
        if (msg.isIncoming) {
            SmartNotifEnhancer.onIncomingMessageSaved(context.applicationContext, msg)
        }
    }

    @Synchronized
    fun getMessages(context: Context): List<ChatMessage> {
        cachedMessages?.let { return it }
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("messages", null)
        if (raw == null) {
            cachedMessages = emptyList()
            return emptyList()
        }
        val json = SecurityVault.decrypt(raw)
        if (json.isBlank()) {
            cachedMessages = emptyList()
            return emptyList()
        }
        val parsed: List<ChatMessage> = try {
            val type = object : TypeToken<List<ChatMessage>>() {}.type
            gson.fromJson(json, type) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        cachedMessages = parsed
        return parsed
    }

    @Synchronized
    fun deleteSingleMessage(context: Context, msg: ChatMessage) {
        val remaining = getMessages(context).filter { it.id != msg.id }
        saveAllMessages(context, remaining)

        val keys = getDeletedMsgKeys(context)
        keys.add(messageFingerprint(msg.sender, msg.timestamp, msg.body))
        val trimmedKeys = if (keys.size > 500) {
            keys.toList().takeLast(500).toMutableSet()
        } else {
            keys
        }
        cachedDeletedMsgKeys = trimmedKeys
        val keysSnapshot = trimmedKeys.toSet()

        val appCtx = context.applicationContext
        val targetKey = ContactAndCallStore.normalizeNumber(msg.sender)
        ioExecutor.execute {
            appCtx.getSharedPreferences(PREFS_DELETED_MSGS, Context.MODE_PRIVATE)
                .edit().putStringSet("keys", keysSnapshot).apply()

            MediaRelayHelper.deleteCachedFilesForMessage(appCtx, msg.id)

            try {
                appCtx.contentResolver.query(
                    Telephony.Sms.CONTENT_URI,
                    arrayOf(Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.DATE, Telephony.Sms.BODY),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(0)
                        val addr = cursor.getString(1) ?: continue
                        val date = cursor.getLong(2)
                        val body = cursor.getString(3) ?: ""
                        if (ContactAndCallStore.normalizeNumber(addr) == targetKey &&
                            kotlin.math.abs(date - msg.timestamp) <= 15_000L &&
                            body == msg.body
                        ) {
                            appCtx.contentResolver.delete(
                                Uri.withAppendedPath(Telephony.Sms.CONTENT_URI, id.toString()),
                                null,
                                null
                            )
                            break
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        SmartRouter.cancelRetryIfNoPending(context)
        SmartRouter.notifyUi(context)
    }

    @Synchronized
    fun deleteConversation(context: Context, number: String) {
        val targetKey = ContactAndCallStore.normalizeNumber(number)
        val allMsgs = getMessages(context)
        val toDeleteIds = allMsgs
            .filter { ContactAndCallStore.normalizeNumber(it.sender) == targetKey }
            .map { it.id }
        val remaining = allMsgs
            .filter { ContactAndCallStore.normalizeNumber(it.sender) != targetKey }
        saveAllMessages(context, remaining)

        context.getSharedPreferences(PREFS_DELETED, Context.MODE_PRIVATE)
            .edit().putLong("del_$targetKey", System.currentTimeMillis()).apply()

        val appCtx = context.applicationContext
        ioExecutor.execute {
            for (msgId in toDeleteIds) {
                MediaRelayHelper.deleteCachedFilesForMessage(appCtx, msgId)
            }
            try {
                appCtx.contentResolver.query(
                    Telephony.Sms.CONTENT_URI,
                    arrayOf(Telephony.Sms._ID, Telephony.Sms.ADDRESS),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(0)
                        val addr = cursor.getString(1) ?: continue
                        if (ContactAndCallStore.normalizeNumber(addr) == targetKey) {
                            appCtx.contentResolver.delete(
                                Uri.withAppendedPath(Telephony.Sms.CONTENT_URI, id.toString()),
                                null,
                                null
                            )
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        MessageNotifications.cancelForContact(context, number)
        LocationHelper.stopLiveLocation(context, number)
        SmartRouter.cancelRetryIfNoPending(context)
        SmartRouter.notifyUi(context)
    }

    fun getDeletedTimestamp(context: Context, number: String): Long {
        val key = ContactAndCallStore.normalizeNumber(number)
        return context.getSharedPreferences(PREFS_DELETED, Context.MODE_PRIVATE)
            .getLong("del_$key", 0L)
    }

    fun getLastIncomingSubIdForContact(context: Context, number: String): Int {
        val key = ContactAndCallStore.normalizeNumber(number)
        return getMessages(context)
            .firstOrNull {
                it.isIncoming &&
                    ContactAndCallStore.normalizeNumber(it.sender) == key &&
                    it.subscriptionId > 0
            }?.subscriptionId ?: -1
    }

    @Synchronized
    fun updateMessageStatus(context: Context, msgId: String, newStatus: Int) {
        val list = getMessages(context).toMutableList()
        val idx = list.indexOfFirst { it.id == msgId }
        if (idx >= 0) {
            val current = list[idx]
            if (newStatus == MessageStatus.QUEUED_RETRY || newStatus > current.status) {
                list[idx] = current.copy(status = newStatus)
                saveAllMessages(context, list)
                if (newStatus == MessageStatus.DISPATCHED || newStatus == MessageStatus.DELIVERED) {
                    LinkedDevicesManager.triggerEventDrivenSyncIfLinked(context.applicationContext)
                }
            }
        }
    }

    @Synchronized
    fun markOutgoingAsReadForContact(context: Context, senderNumber: String) {
        val targetKey = ContactAndCallStore.normalizeNumber(senderNumber)
        val list = getMessages(context).toMutableList()
        var updated = false
        for (i in list.indices) {
            val m = list[i]
            if (!m.isIncoming &&
                ContactAndCallStore.normalizeNumber(m.sender) == targetKey &&
                m.status >= MessageStatus.DISPATCHED &&
                m.status < MessageStatus.READ
            ) {
                list[i] = m.copy(status = MessageStatus.READ)
                updated = true
            }
        }
        if (updated) saveAllMessages(context, list)
    }

    fun getPinnedKeys(context: Context): Set<String> =
        context.getSharedPreferences(PREFS_THREAD_META, Context.MODE_PRIVATE)
            .getStringSet("pinned_keys", emptySet()) ?: emptySet()

    fun isThreadPinned(context: Context, number: String): Boolean =
        getPinnedKeys(context).contains(ContactAndCallStore.normalizeNumber(number))

    fun togglePinThread(context: Context, number: String): Pair<Boolean, String> {
        val key = ContactAndCallStore.normalizeNumber(number)
        val current = getPinnedKeys(context).toMutableSet()
        return if (current.contains(key)) {
            current.remove(key)
            context.getSharedPreferences(PREFS_THREAD_META, Context.MODE_PRIVATE).edit().putStringSet("pinned_keys", current).apply()
            Pair(false, "Conversation unpinned")
        } else {
            if (current.size >= 3) Pair(false, "Maximum 3 pinned chats reached — unpin one first")
            else {
                current.add(key)
                context.getSharedPreferences(PREFS_THREAD_META, Context.MODE_PRIVATE).edit().putStringSet("pinned_keys", current).apply()
                Pair(true, "Pinned to top of Chats")
            }
        }
    }

    fun getDraft(context: Context, number: String): String {
        val key = ContactAndCallStore.normalizeNumber(number)
        if (key.isBlank()) return ""
        return context.getSharedPreferences("smartcomm_chat_drafts", Context.MODE_PRIVATE).getString("d_$key", "").orEmpty()
    }

    fun setDraft(context: Context, number: String, text: String) {
        val key = ContactAndCallStore.normalizeNumber(number)
        if (key.isBlank()) return
        val editor = context.getSharedPreferences("smartcomm_chat_drafts", Context.MODE_PRIVATE).edit()
        if (text.isBlank()) editor.remove("d_$key") else editor.putString("d_$key", text.take(1500))
        editor.apply()
    }

    fun getBlockedNumbers(context: Context): Set<String> =
        context.getSharedPreferences(PREFS_THREAD_META, Context.MODE_PRIVATE)
            .getStringSet("blocked_numbers", emptySet()) ?: emptySet()

    fun isNumberBlocked(context: Context, number: String): Boolean {
        val key = ContactAndCallStore.normalizeNumber(number)
        return key.isNotBlank() && getBlockedNumbers(context).contains(key)
    }

    fun setNumberBlocked(context: Context, number: String, blocked: Boolean) {
        val key = ContactAndCallStore.normalizeNumber(number)
        if (key.isBlank()) return
        val current = getBlockedNumbers(context).toMutableSet()
        if (blocked) current.add(key) else current.remove(key)
        context.getSharedPreferences(PREFS_THREAD_META, Context.MODE_PRIVATE).edit().putStringSet("blocked_numbers", current).apply()
    }

    fun getThreads(context: Context): List<ContactThread> {
        ContactAndCallStore.prewarmContactNameCache(context)
        val all = getMessages(context)
        val grouped = LinkedHashMap<String, MutableList<ChatMessage>>()
        for (msg in all) {
            val key = ContactAndCallStore.normalizeNumber(msg.sender)
            grouped.getOrPut(key) { mutableListOf() }.add(msg)
        }
        return grouped.map { (key, msgs) ->
            val latest = msgs.maxByOrNull { it.timestamp } ?: msgs.first()
            val displayName = ContactAndCallStore.resolveContactName(context, latest.sender)
            ContactThread(key, latest.sender, displayName, latest, msgs.size)
        }.sortedByDescending { it.lastMessage.timestamp }
    }

    fun getMessagesForContact(context: Context, number: String): List<ChatMessage> {
        val key = ContactAndCallStore.normalizeNumber(number)
        return getMessages(context)
            .filter { ContactAndCallStore.normalizeNumber(it.sender) == key }
            .sortedBy { it.timestamp }
    }

    @Synchronized
    fun getArchivedMessages(context: Context): MutableList<ChatMessage> {
        cachedArchivedMessages?.let { return it.toMutableList() }
        val raw = context.getSharedPreferences(PREFS_ARCHIVED_MSGS, Context.MODE_PRIVATE)
            .getString("archived_enc", null)
        if (raw == null) {
            cachedArchivedMessages = emptyList()
            return mutableListOf()
        }
        val json = SecurityVault.decrypt(raw)
        if (json.isBlank()) {
            cachedArchivedMessages = emptyList()
            return mutableListOf()
        }
        val parsed: List<ChatMessage> = try {
            val type = object : TypeToken<List<ChatMessage>>() {}.type
            gson.fromJson<List<ChatMessage>>(json, type) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        cachedArchivedMessages = parsed
        return parsed.toMutableList()
    }

    @Synchronized
    private fun saveArchivedMessages(context: Context, list: List<ChatMessage>) {
        val trimmed = list.sortedByDescending { it.timestamp }.take(500)
        cachedArchivedMessages = trimmed
        val appCtx = context.applicationContext
        ioExecutor.execute {
            val enc = SecurityVault.encryptStrict(gson.toJson(trimmed)) ?: return@execute
            appCtx.getSharedPreferences(PREFS_ARCHIVED_MSGS, Context.MODE_PRIVATE)
                .edit().putString("archived_enc", enc).apply()
        }
    }

    @Synchronized
    fun archiveMessage(context: Context, msg: ChatMessage) {
        val remaining = getMessages(context).filter { it.id != msg.id }
        saveAllMessages(context, remaining)

        val archived = getArchivedMessages(context)
        if (archived.none { it.id == msg.id }) {
            archived.add(0, msg)
            saveArchivedMessages(context, archived)
        }
        SmartRouter.notifyUi(context)
    }

    @Synchronized
    fun unarchiveMessage(context: Context, msg: ChatMessage) {
        val archived = getArchivedMessages(context).filter { it.id != msg.id }
        saveArchivedMessages(context, archived)

        val active = getMessages(context).toMutableList()
        if (active.none { it.id == msg.id }) {
            active.add(0, msg)
            active.sortByDescending { it.timestamp }
            saveAllMessages(context, active)
        }
        SmartRouter.notifyUi(context)
    }

    @Synchronized
    fun deleteArchivedMessage(context: Context, msgId: String) {
        val archived = getArchivedMessages(context).filter { it.id != msgId }
        saveArchivedMessages(context, archived)
        SmartRouter.notifyUi(context)
    }

    @Synchronized
    fun saveGroups(context: Context, groups: List<SmsGroup>) {
        val snapshot = groups.map { it.copy(recipients = it.recipients.toMutableList()) }
        cachedGroups = snapshot
        val appCtx = context.applicationContext
        ioExecutor.execute {
            val encrypted = SecurityVault.encryptStrict(gson.toJson(snapshot)) ?: return@execute
            appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString("groups", encrypted).apply()
        }
    }

    @Synchronized
    fun getGroups(context: Context): MutableList<SmsGroup> {
        cachedGroups?.let { cached ->
            return cached.map { it.copy(recipients = it.recipients.toMutableList()) }.toMutableList()
        }
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("groups", null)
        if (raw == null) {
            cachedGroups = emptyList()
            return mutableListOf()
        }
        val json = SecurityVault.decrypt(raw)
        if (json.isBlank()) {
            cachedGroups = emptyList()
            return mutableListOf()
        }
        val parsed: MutableList<SmsGroup> = try {
            val type = object : TypeToken<MutableList<SmsGroup>>() {}.type
            gson.fromJson(json, type) ?: mutableListOf()
        } catch (_: Exception) {
            mutableListOf()
        }
        cachedGroups = parsed.map { it.copy(recipients = it.recipients.toMutableList()) }
        return parsed
    }

    fun saveCallerApi(context: Context, url: String, key: String): Boolean {
        val cleanUrl = url.trim()
        val cleanKey = key.trim()
        val encUrl = SecurityVault.encryptStrict(cleanUrl) ?: return false
        val encKey = SecurityVault.encryptStrict(cleanKey) ?: return false
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString("caller_url", encUrl)
            .putString("caller_key", encKey)
            .apply()
        cachedCallerUrl = cleanUrl
        cachedCallerKey = cleanKey
        return true
    }

    fun getCallerApiUrl(context: Context): String {
        cachedCallerUrl?.let { return it }
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("caller_url", "") ?: ""
        val dec = SecurityVault.decrypt(raw)
        cachedCallerUrl = dec
        return dec
    }

    fun getCallerApiKey(context: Context): String {
        cachedCallerKey?.let { return it }
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("caller_key", "") ?: ""
        val dec = SecurityVault.decrypt(raw)
        cachedCallerKey = dec
        return dec
    }

    @Synchronized
    fun clearAllInMemoryCaches() {
        cachedMessages = null
        cachedArchivedMessages = null
        cachedGroups = null
        cachedDeletedMsgKeys = null
        cachedCallerUrl = null
        cachedCallerKey = null
    }

    // --- Read / Unread & Conversation Snooze State ---
    fun markThreadRead(context: Context, number: String) {
        val key = ContactAndCallStore.normalizeNumber(number)
        if (key.isBlank()) return
        val prefs = context.getSharedPreferences(PREFS_THREAD_META, Context.MODE_PRIVATE)
        val latestTs = getMessagesForContact(context, number).maxOfOrNull { it.timestamp } ?: System.currentTimeMillis()
        val readAt = maxOf(System.currentTimeMillis(), latestTs)
        prefs.edit()
            .putLong("read_at_$key", readAt)
            .putBoolean("force_unread_$key", false)
            .apply()
    }

    fun markThreadUnread(context: Context, number: String) {
        val key = ContactAndCallStore.normalizeNumber(number)
        if (key.isBlank()) return
        context.getSharedPreferences(PREFS_THREAD_META, Context.MODE_PRIVATE)
            .edit()
            .putBoolean("force_unread_$key", true)
            .apply()
    }

    fun isThreadUnread(context: Context, thread: ContactThread): Boolean {
        val key = thread.normalizedKey
        val prefs = context.getSharedPreferences(PREFS_THREAD_META, Context.MODE_PRIVATE)
        if (prefs.getBoolean("force_unread_$key", false)) return true
        val lastRead = prefs.getLong("read_at_$key", 0L)
        if (lastRead == 0L) {
            // Initialize baseline on first upgrade so old historical threads don't all flash unread at once;
            // only incoming messages newer than app session or explicitly marked unread show unread.
            return thread.lastMessage.isIncoming &&
                (System.currentTimeMillis() - thread.lastMessage.timestamp) < 24L * 60L * 60L * 1000L
        }
        return thread.lastMessage.isIncoming && thread.lastMessage.timestamp > lastRead
    }

    fun getUnreadIncomingMessages(context: Context, number: String): List<ChatMessage> {
        val key = ContactAndCallStore.normalizeNumber(number)
        if (key.isBlank()) return emptyList()
        val prefs = context.getSharedPreferences(PREFS_THREAD_META, Context.MODE_PRIVATE)
        val lastRead = prefs.getLong("read_at_$key", 0L)
        val threadMsgs = getMessages(context)
            .filter { ContactAndCallStore.normalizeNumber(it.sender) == key }
            .sortedBy { it.timestamp }
        if (threadMsgs.isEmpty()) return emptyList()

        if (lastRead > 0L) {
            return threadMsgs.filter { it.isIncoming && it.timestamp > lastRead }
        }
        val latest = threadMsgs.last()
        if (!latest.isIncoming) return emptyList()
        if (System.currentTimeMillis() - latest.timestamp >= 24L * 60L * 60L * 1000L) {
            return if (prefs.getBoolean("force_unread_$key", false)) listOf(latest) else emptyList()
        }
        val lastOutgoingTs = threadMsgs.lastOrNull { !it.isIncoming }?.timestamp ?: 0L
        val cutoff = maxOf(lastOutgoingTs, System.currentTimeMillis() - 24L * 60L * 60L * 1000L)
        return threadMsgs.filter { it.isIncoming && it.timestamp > cutoff }
    }

    fun getUnreadIncomingCount(context: Context, thread: ContactThread): Int {
        val key = thread.normalizedKey
        val prefs = context.getSharedPreferences(PREFS_THREAD_META, Context.MODE_PRIVATE)
        val forceUnread = prefs.getBoolean("force_unread_$key", false)
        val newIncoming = getUnreadIncomingMessages(context, thread.displayNumber).size
        return when {
            newIncoming > 0 -> newIncoming
            forceUnread -> 1
            else -> 0
        }
    }

    fun getSnoozeUntil(context: Context, number: String): Long {
        val key = ContactAndCallStore.normalizeNumber(number)
        if (key.isBlank()) return 0L
        val prefs = context.getSharedPreferences(PREFS_THREAD_META, Context.MODE_PRIVATE)
        val until = prefs.getLong("snooze_until_$key", 0L)
        return if (until > System.currentTimeMillis()) until else 0L
    }

    fun snoozeThread(context: Context, number: String, displayName: String, wakeAtMs: Long) {
        val key = ContactAndCallStore.normalizeNumber(number)
        if (key.isBlank()) return
        val delayMs = (wakeAtMs - System.currentTimeMillis()).coerceAtLeast(15_000L)
        context.getSharedPreferences(PREFS_THREAD_META, Context.MODE_PRIVATE)
            .edit()
            .putLong("snooze_until_$key", wakeAtMs)
            .putBoolean("force_unread_$key", false)
            .putLong("read_at_$key", System.currentTimeMillis())
            .apply()

        val req = OneTimeWorkRequestBuilder<ConversationSnoozeWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf("number" to number, "name" to displayName))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "smartcomm_snooze_$key",
            ExistingWorkPolicy.REPLACE,
            req
        )
    }

    fun cancelSnooze(context: Context, number: String) {
        val key = ContactAndCallStore.normalizeNumber(number)
        if (key.isBlank()) return
        context.getSharedPreferences(PREFS_THREAD_META, Context.MODE_PRIVATE)
            .edit().remove("snooze_until_$key").apply()
        WorkManager.getInstance(context).cancelUniqueWork("smartcomm_snooze_$key")
    }
}

object SmartRouter {
    private const val RETRY_WORK_NAME = "smartcomm_sms_retry_5m"

    fun sendMessage(
        context: Context,
        recipient: String,
        text: String,
        quotedText: String?,
        attachmentUri: Uri?,
        existingMsgId: String? = null,
        subscriptionId: Int = -1,
        attachmentMime: String? = null,
        attachmentLabel: String? = null
    ) {
        val effectiveSubId = if (subscriptionId > 0) {
            subscriptionId
        } else {
            SimManager.getSelectedSmsSubId(context)
        }

        val rawFormatted = if (!quotedText.isNullOrBlank()) {
            "Re: \"${quotedText.take(60)}\"\n$text"
        } else {
            text
        }

        val msgId = existingMsgId ?: UUID.randomUUID().toString()
        val timestamp = if (existingMsgId != null) {
            MessageStore.getMessages(context).firstOrNull { it.id == existingMsgId }?.timestamp
                ?: System.currentTimeMillis()
        } else {
            System.currentTimeMillis()
        }

        if (attachmentUri != null) {
            val resolverMime = try { context.contentResolver.getType(attachmentUri)?.trim() } catch (_: Exception) { null }
            val fileName = AttachmentSheet.getDisplayName(context, attachmentUri)
            val resolvedMime = resolveConcreteMimeType(resolverMime, attachmentMime, fileName)
            val mediaType = when {
                resolvedMime.startsWith("image/") -> "photo"
                resolvedMime.startsWith("video/") -> "video"
                resolvedMime.startsWith("audio/") -> "audio"
                else -> "doc"
            }
            val cachedFile = MediaRelayHelper.cacheLocalCopy(context, attachmentUri, msgId, fileName)
            if (cachedFile == null) {
                postToast(context, "Could not read selected file")
                return
            }

            val localPayload = MediaRelayHelper.encodePayload(mediaType, fileName, "local", rawFormatted)
            MessageStore.saveMessage(
                context,
                ChatMessage(
                    sender = recipient,
                    body = localPayload,
                    isIncoming = false,
                    timestamp = timestamp,
                    hasMedia = true,
                    id = msgId,
                    status = MessageStatus.QUEUED_RETRY,
                    quotedText = quotedText,
                    subscriptionId = effectiveSubId
                )
            )
            notifyUi(context)

            uploadAndDispatchMedia(
                context = context.applicationContext,
                recipient = recipient,
                msgId = msgId,
                timestamp = timestamp,
                quotedText = quotedText,
                subId = effectiveSubId,
                mediaType = mediaType,
                fileName = fileName,
                mimeType = resolvedMime,
                caption = rawFormatted,
                cachedFile = cachedFile,
                silent = false
            )
            return
        }

        dispatchSmsPayload(
            context = context,
            recipient = recipient,
            rawPayload = rawFormatted,
            quotedText = quotedText,
            msgId = msgId,
            timestamp = timestamp,
            hasMedia = MediaRelayHelper.isMediaMessage(rawFormatted),
            effectiveSubId = effectiveSubId
        )
    }

    fun retryMediaMessage(context: Context, msg: ChatMessage, silent: Boolean = false) {
        val parsed = MediaRelayHelper.parsePayload(msg.body)
        if (parsed == null) {
            sendMessage(context, msg.sender, msg.body, null, null, msg.id, msg.subscriptionId)
            return
        }

        if (parsed.remoteUrl.startsWith("https://")) {
            dispatchSmsPayload(
                context = context,
                recipient = msg.sender,
                rawPayload = msg.body,
                quotedText = msg.quotedText,
                msgId = msg.id,
                timestamp = msg.timestamp,
                hasMedia = true,
                effectiveSubId = if (msg.subscriptionId > 0) msg.subscriptionId else SimManager.getSelectedSmsSubId(context)
            )
            return
        }

        val cachedFile = MediaRelayHelper.findCachedFile(context, msg.id, parsed.fileName)
        if (cachedFile == null) {
            if (!silent) {
                postToast(context, "Original attachment file is no longer in cache")
            }
            return
        }

        val mime = MediaRelayHelper.mimeForType(parsed.type, parsed.fileName)
        uploadAndDispatchMedia(
            context = context.applicationContext,
            recipient = msg.sender,
            msgId = msg.id,
            timestamp = msg.timestamp,
            quotedText = msg.quotedText,
            subId = if (msg.subscriptionId > 0) msg.subscriptionId else SimManager.getSelectedSmsSubId(context),
            mediaType = parsed.type,
            fileName = parsed.fileName,
            mimeType = mime,
            caption = parsed.caption,
            cachedFile = cachedFile,
            silent = silent
        )
    }

    private fun uploadAndDispatchMedia(
        context: Context,
        recipient: String,
        msgId: String,
        timestamp: Long,
        quotedText: String?,
        subId: Int,
        mediaType: String,
        fileName: String,
        mimeType: String,
        caption: String,
        cachedFile: File,
        silent: Boolean
    ) {
        Thread {
            if (!MediaRelayHelper.isRelayConfigured(context)) {
                val err = "Media relay URL/key missing in build secrets"
                MessageStore.setLastSendError(msgId, err)
                if (!silent) postToast(context, "Cannot send media: $err")
                notifyUi(context)
                return@Thread
            }

            if (!MediaRelayHelper.isDataAvailable(context)) {
                MessageStore.setLastSendError(msgId, "No internet data — waiting to auto-retry")
                scheduleRetryInFiveMinutes(context)
                if (!silent) postToast(context, "No internet data — queued to send automatically when data returns")
                notifyUi(context)
                return@Thread
            }

            var uploadFile = cachedFile
            var uploadMime = resolveConcreteMimeType(mimeType, null, fileName)
            var uploadName = fileName

            if (mediaType == "photo" && cachedFile.length() > 1_200_000L) {
                val compressed = compressLargePhotoForRelay(context, cachedFile, msgId)
                if (compressed != null) {
                    uploadFile = compressed
                    uploadMime = "image/jpeg"
                    if (!uploadName.endsWith(".jpg", ignoreCase = true) && !uploadName.endsWith(".jpeg", ignoreCase = true)) {
                        uploadName = uploadName.substringBeforeLast(".") + ".jpg"
                    }
                }
            }

            val maxBytes = 24L * 1024L * 1024L
            if (uploadFile.length() > maxBytes) {
                val mb = String.format(java.util.Locale.US, "%.1f", uploadFile.length() / (1024.0 * 1024.0))
                val err = "File is $mb MB (max 24 MB for media relay) — trim or compress video"
                MessageStore.setLastSendError(msgId, err)
                if (!silent) postToast(context, err)
                notifyUi(context)
                return@Thread
            }

            MessageStore.setLastSendError(msgId, null)
            val remoteUrl = MediaRelayHelper.uploadFileOverData(context, uploadFile, uploadMime, uploadName)
            if (uploadFile !== cachedFile) {
                try { uploadFile.delete() } catch (_: Exception) {}
            }

            if (remoteUrl.isNullOrBlank()) {
                val detail = MediaRelayHelper.lastUploadError.ifBlank { "relay upload failed" }
                MessageStore.setLastSendError(msgId, "Upload failed: $detail")
                scheduleRetryInFiveMinutes(context)
                if (!silent) postToast(context, "Upload failed: $detail")
                notifyUi(context)
                return@Thread
            }

            MessageStore.setLastSendError(msgId, null)
            val remotePayload = MediaRelayHelper.encodePayload(mediaType, uploadName, remoteUrl, caption)
            dispatchSmsPayload(
                context = context,
                recipient = recipient,
                rawPayload = remotePayload,
                quotedText = quotedText,
                msgId = msgId,
                timestamp = timestamp,
                hasMedia = true,
                effectiveSubId = subId
            )
        }.start()
    }

    private fun dispatchSmsPayload(
        context: Context,
        recipient: String,
        rawPayload: String,
        quotedText: String?,
        msgId: String,
        timestamp: Long,
        hasMedia: Boolean,
        effectiveSubId: Int
    ) {
        val bodyToSend = if (!SmsCrypto.isEncryptedPayload(rawPayload) &&
            SmsCrypto.isE2eeEnabled(context, recipient)
        ) {
            val passphrase = SmsCrypto.getPassphrase(context, recipient)
            val encryptedPayload = if (!passphrase.isNullOrBlank()) {
                SmsCrypto.encryptForSms(rawPayload, passphrase, timestamp)
            } else {
                null
            }
            if (encryptedPayload == null) {
                postToast(context, "E2EE encryption failed — message blocked (not sent in plaintext)")
                return
            }
            encryptedPayload
        } else {
            rawPayload
        }

        val airplaneOn = Settings.Global.getInt(
            context.contentResolver,
            Settings.Global.AIRPLANE_MODE_ON,
            0
        ) != 0

        if (airplaneOn) {
            MessageStore.saveMessage(
                context,
                ChatMessage(
                    sender = recipient,
                    body = bodyToSend,
                    isIncoming = false,
                    timestamp = timestamp,
                    hasMedia = hasMedia,
                    id = msgId,
                    status = MessageStatus.QUEUED_RETRY,
                    quotedText = quotedText,
                    subscriptionId = effectiveSubId
                )
            )
            scheduleRetryInFiveMinutes(context)
            notifyUi(context)
            return
        }

        MessageStore.saveMessage(
            context,
            ChatMessage(
                sender = recipient,
                body = bodyToSend,
                isIncoming = false,
                timestamp = timestamp,
                hasMedia = hasMedia,
                id = msgId,
                status = MessageStatus.SENT_TO_CARRIER,
                quotedText = quotedText,
                subscriptionId = effectiveSubId
            )
        )
        notifyUi(context)

        try {
            val smsManager = SimManager.getSmsManagerForSubId(context, effectiveSubId)
            val parts = smsManager.divideMessage(bodyToSend)
            val sentIntents = ArrayList<PendingIntent>()
            val deliveryIntents = ArrayList<PendingIntent>()

            for (i in parts.indices) {
                val isLast = (i == parts.lastIndex)
                val sentIntent = Intent(context, SmsStatusReceiver::class.java).apply {
                    action = SmsStatusReceiver.ACTION_SMS_SENT
                    putExtra(SmsStatusReceiver.EXTRA_MSG_ID, msgId)
                    putExtra(SmsStatusReceiver.EXTRA_IS_LAST_PART, isLast)
                }
                val deliveryIntent = Intent(context, SmsStatusReceiver::class.java).apply {
                    action = SmsStatusReceiver.ACTION_SMS_DELIVERED
                    putExtra(SmsStatusReceiver.EXTRA_MSG_ID, msgId)
                    putExtra(SmsStatusReceiver.EXTRA_IS_LAST_PART, isLast)
                }
                val baseCode = (msgId.hashCode() and 0x0FFFFFFF) + i * 2
                sentIntents.add(
                    PendingIntent.getBroadcast(
                        context,
                        baseCode,
                        sentIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                )
                deliveryIntents.add(
                    PendingIntent.getBroadcast(
                        context,
                        baseCode + 1,
                        deliveryIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                )
            }

            smsManager.sendMultipartTextMessage(
                recipient,
                null,
                parts,
                sentIntents,
                deliveryIntents
            )
            if (DeviceSetupGuard.isDefaultSmsApp(context)) {
                val appCtx = context.applicationContext
                Thread {
                    try {
                        val cv = ContentValues().apply {
                            put(Telephony.Sms.ADDRESS, recipient)
                            put(Telephony.Sms.BODY, bodyToSend)
                            put(Telephony.Sms.DATE, timestamp)
                            put(Telephony.Sms.READ, 1)
                            put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_SENT)
                            if (effectiveSubId > 0) {
                                put(Telephony.Sms.SUBSCRIPTION_ID, effectiveSubId)
                            }
                        }
                        appCtx.contentResolver.insert(Telephony.Sms.Sent.CONTENT_URI, cv)
                    } catch (_: Exception) {
                    }
                }.start()
            }
        } catch (e: Exception) {
            val smsErr = e.message?.take(90)?.ifBlank { e.javaClass.simpleName } ?: "SMS carrier send failed"
            MessageStore.setLastSendError(msgId, "SMS delivery error: $smsErr")
            MessageStore.updateMessageStatus(context, msgId, MessageStatus.QUEUED_RETRY)
            scheduleRetryInFiveMinutes(context)
            notifyUi(context)
        }
    }

    fun runMediaRelayDiagnosticAsync(context: Context, onResult: (String) -> Unit) {
        val appCtx = context.applicationContext
        Thread {
            val report = StringBuilder()
            val configured = MediaRelayHelper.isRelayConfigured(appCtx)
            val dataOk = MediaRelayHelper.isDataAvailable(appCtx)
            val baseUrl = MediaRelayHelper.getRelayUrl(appCtx).trim().trimEnd('/')
            val hasKey = MediaRelayHelper.getRelayKey(appCtx).trim().isNotBlank()

            report.append("1. Internet Data/Wi-Fi: ").append(if (dataOk) "OK" else "OFFLINE").append("\n")
            report.append("2. Relay Configured: ").append(if (configured) "YES" else "NO (missing MEDIA_RELAY_URL or MEDIA_RELAY_KEY)").append("\n")
            report.append("3. Relay Endpoint: ").append(if (baseUrl.startsWith("https://")) baseUrl else "(not set)").append("\n")
            report.append("4. Relay Auth Key: ").append(if (hasKey) "Present" else "EMPTY").append("\n")

            if (!configured || !dataOk) {
                Handler(Looper.getMainLooper()).post { onResult(report.toString()) }
                return@Thread
            }

            try {
                val hConn = URL("$baseUrl/health").openConnection() as HttpURLConnection
                hConn.connectTimeout = 8000; hConn.readTimeout = 8000
                val hCode = hConn.responseCode
                val hBody = try { (if (hCode in 200..299) hConn.inputStream else hConn.errorStream)?.bufferedReader()?.readText()?.take(140).orEmpty() } catch (_: Exception) { "" }
                report.append("5. Worker /health: HTTP ").append(hCode)
                if (hBody.isNotBlank()) report.append(" (").append(hBody).append(")")
                report.append("\n")
            } catch (e: Exception) {
                report.append("5. Worker /health: FAILED (").append(e.message ?: e.javaClass.simpleName).append(")\n")
            }

            val tmp = File(appCtx.cacheDir, "sc_diag_probe.txt")
            try {
                tmp.writeText("smartcomm_probe")
                val uploadedUrl = MediaRelayHelper.uploadFileOverData(appCtx, tmp, "text/plain", "probe.txt")
                if (!uploadedUrl.isNullOrBlank()) {
                    report.append("6. Live Upload Test: SUCCESS\n   URL: ").append(uploadedUrl.take(75))
                } else {
                    report.append("6. Live Upload Test: FAILED\n   Reason: ").append(MediaRelayHelper.lastUploadError.ifBlank { "Unknown error" })
                }
            } catch (e: Exception) {
                report.append("6. Live Upload Test: ERROR (").append(e.message ?: e.javaClass.simpleName).append(")")
            } finally {
                try { tmp.delete() } catch (_: Exception) {}
            }
            Handler(Looper.getMainLooper()).post { onResult(report.toString()) }
        }.start()
    }

    private fun resolveConcreteMimeType(primaryMime: String?, fallbackMime: String?, fileName: String): String {
        val p = primaryMime?.trim().orEmpty()
        if (p.isNotEmpty() && !p.endsWith("/*") && p != "*/*") return p
        val lower = fileName.lowercase(java.util.Locale.US)
        val byExt = when {
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".webp") -> "image/webp"
            lower.endsWith(".gif") -> "image/gif"
            lower.endsWith(".heic") || lower.endsWith(".heif") -> "image/heic"
            lower.endsWith(".mp4") || lower.endsWith(".m4v") -> "video/mp4"
            lower.endsWith(".3gp") -> "video/3gpp"
            lower.endsWith(".webm") -> "video/webm"
            lower.endsWith(".mkv") -> "video/x-matroska"
            lower.endsWith(".mov") -> "video/quicktime"
            lower.endsWith(".m4a") -> "audio/mp4"
            lower.endsWith(".mp3") -> "audio/mpeg"
            lower.endsWith(".ogg") -> "audio/ogg"
            lower.endsWith(".wav") -> "audio/wav"
            lower.endsWith(".pdf") -> "application/pdf"
            else -> ""
        }
        if (byExt.isNotEmpty()) return byExt
        val f = fallbackMime?.trim().orEmpty()
        return when {
            f.startsWith("image/") -> "image/jpeg"
            f.startsWith("video/") -> "video/mp4"
            f.startsWith("audio/") -> "audio/mp4"
            f.isNotEmpty() && f != "*/*" -> f
            else -> "application/octet-stream"
        }
    }

    private fun compressLargePhotoForRelay(context: Context, sourceFile: File, msgId: String): File? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(sourceFile.absolutePath, bounds)
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            if (maxDim <= 0) return null
            var sample = 1
            while (maxDim / sample > 1600) sample *= 2
            val bmp = BitmapFactory.decodeFile(sourceFile.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            val tmp = File(context.cacheDir, "relay_opt_${msgId}_${System.currentTimeMillis()}.jpg")
            FileOutputStream(tmp).use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            bmp.recycle()
            if (tmp.exists() && tmp.length() in 1024L until sourceFile.length()) tmp else { try { tmp.delete() } catch (_: Exception) {}; null }
        } catch (_: Exception) { null }
    }

    private fun postToast(context: Context, message: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(context.applicationContext, message, Toast.LENGTH_LONG).show()
        }
    }

    fun scheduleRetryInFiveMinutes(context: Context) {
        val req = OneTimeWorkRequestBuilder<SmsRetryWorker>()
            .setInitialDelay(5, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            RETRY_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            req
        )
    }

    fun cancelRetryIfNoPending(context: Context) {
        val hasPending = MessageStore.getMessages(context)
            .any {
                !it.isIncoming &&
                    it.status == MessageStatus.QUEUED_RETRY &&
                    (!it.hasMedia || MediaRelayHelper.isRelayConfigured(context))
            }
        if (!hasPending) {
            WorkManager.getInstance(context).cancelUniqueWork(RETRY_WORK_NAME)
        }
    }

    fun notifyUi(context: Context) {
        context.sendBroadcast(
            Intent("com.smartcomm.app.NEW_MESSAGE").setPackage(context.packageName)
        )
        LinkedDevicesManager.triggerEventDrivenSyncIfLinked(context.applicationContext)
    }
}

class SmsRetryWorker(appContext: Context, params: WorkerParameters) :
    CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val pending = MessageStore.getMessages(applicationContext)
            .filter {
                !it.isIncoming &&
                    it.status == MessageStatus.QUEUED_RETRY &&
                    (!it.hasMedia || MediaRelayHelper.isRelayConfigured(applicationContext))
            }
        if (pending.isEmpty()) {
            SmartRouter.cancelRetryIfNoPending(applicationContext)
            return Result.success()
        }

        val retryPrefs = applicationContext.getSharedPreferences("smartcomm_retry_counts", Context.MODE_PRIVATE)
        for (msg in pending) {
            val countKey = "rc_${msg.id}"
            val attempts = retryPrefs.getInt(countKey, 0)
            if (attempts >= 3) {
                // Stop retrying after 3 failed attempts to prevent airtime drain or duplicate bubbles
                MessageStore.updateMessageStatus(applicationContext, msg.id, MessageStatus.DISPATCHED)
                retryPrefs.edit().remove(countKey).apply()
                continue
            }
            retryPrefs.edit().putInt(countKey, attempts + 1).apply()
            if (msg.hasMedia) {
                SmartRouter.retryMediaMessage(applicationContext, msg, silent = true)
            } else {
                SmartRouter.sendMessage(
                    context = applicationContext,
                    recipient = msg.sender,
                    text = msg.body,
                    quotedText = null,
                    attachmentUri = null,
                    existingMsgId = msg.id,
                    subscriptionId = msg.subscriptionId
                )
            }
        }
        return Result.success()
    }
}

class GroupSchedulerWorker(appContext: Context, params: WorkerParameters) :
    CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val targetId = inputData.getString("group_id") ?: "ALL"
        val groups = MessageStore.getGroups(applicationContext)
        for (group in groups) {
            if (targetId == "ALL" && !group.monthlyEnabled) continue
            if (targetId != "ALL" && group.id != targetId) continue
            for (number in group.recipients) {
                try {
                    SmartRouter.sendMessage(applicationContext, number, group.messageTemplate, null, null)
                } catch (_: Exception) {
                }
            }
        }
        return Result.success()
    }
}

data class CachedUpdateBanner(
    val versionTag: String,
    val apkUrl: String,
    val shaUrl: String
)

object ForceUpdater {
    const val CURRENT_VERSION = "2.7.6"
    private const val RELEASES_API = "https://api.github.com/repos/developerigl/SmartComm/releases/latest"

    private const val PREFS_UPDATE = "smartcomm_update_banner_prefs"
    private const val KEY_TRACKED_VERSION = "tracked_version"
    private const val KEY_INSTALLED_AT_MS = "installed_at_ms"
    private const val KEY_LAST_AUTO_CHECK_MS = "last_auto_check_ms"
    private const val KEY_CACHED_TAG = "cached_latest_tag"
    private const val KEY_CACHED_APK_URL = "cached_apk_url"
    private const val KEY_CACHED_SHA_URL = "cached_sha_url"
    private const val KEY_CACHED_ETAG = "cached_etag"

    private const val SAME_DAY_THROTTLE_MS = 15L * 60L * 1000L // Polite 15-min spacing on same day
    private const val WEEKLY_INTERVAL_MS = 7L * 24L * 60L * 60L * 1000L // Once every 7 days after install day

    @Volatile
    private var autoCheckInFlight = false

    private fun resolveInstallOrUpdateTimeMs(context: Context): Long {
        val prefs = context.getSharedPreferences(PREFS_UPDATE, Context.MODE_PRIVATE)
        val tracked = prefs.getString(KEY_TRACKED_VERSION, "").orEmpty()
        var installedAt = prefs.getLong(KEY_INSTALLED_AT_MS, 0L)

        val pkgLastUpdate = try {
            val pi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            pi.lastUpdateTime
        } catch (_: Exception) {
            0L
        }

        if (tracked != CURRENT_VERSION || installedAt <= 0L) {
            installedAt = if (pkgLastUpdate > 0L) pkgLastUpdate else System.currentTimeMillis()
            prefs.edit()
                .putString(KEY_TRACKED_VERSION, CURRENT_VERSION)
                .putLong(KEY_INSTALLED_AT_MS, installedAt)
                .putLong(KEY_LAST_AUTO_CHECK_MS, 0L)
                .remove(KEY_CACHED_TAG)
                .remove(KEY_CACHED_APK_URL)
                .remove(KEY_CACHED_SHA_URL)
                .remove(KEY_CACHED_ETAG)
                .apply()
        }
        return installedAt
    }

    private fun isSameLocalCalendarDay(tsA: Long, tsB: Long): Boolean {
        val calA = java.util.Calendar.getInstance().apply { timeInMillis = tsA }
        val calB = java.util.Calendar.getInstance().apply { timeInMillis = tsB }
        return calA.get(java.util.Calendar.YEAR) == calB.get(java.util.Calendar.YEAR) &&
            calA.get(java.util.Calendar.DAY_OF_YEAR) == calB.get(java.util.Calendar.DAY_OF_YEAR)
    }

    /**
     * Smart legitimate schedule for the attached Security-tab update banner:
     * - Active on the SAME calendar day this version was installed/updated (catches same-day admin modifications/hotfixes)
     * - Otherwise active strictly once every 7 days.
     */
    fun shouldRunScheduledBannerCheck(context: Context): Boolean {
        val now = System.currentTimeMillis()
        val installedAt = resolveInstallOrUpdateTimeMs(context)
        val lastCheck = context.getSharedPreferences(PREFS_UPDATE, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_AUTO_CHECK_MS, 0L)

        if (isSameLocalCalendarDay(installedAt, now)) {
            return (now - lastCheck) >= SAME_DAY_THROTTLE_MS
        }
        return (now - lastCheck) >= WEEKLY_INTERVAL_MS
    }

    fun getAvailableBannerUpdate(context: Context): CachedUpdateBanner? {
        resolveInstallOrUpdateTimeMs(context)
        val prefs = context.getSharedPreferences(PREFS_UPDATE, Context.MODE_PRIVATE)
        val tag = prefs.getString(KEY_CACHED_TAG, "").orEmpty().trim()
        val apk = prefs.getString(KEY_CACHED_APK_URL, "").orEmpty().trim()
        val sha = prefs.getString(KEY_CACHED_SHA_URL, "").orEmpty().trim()

        if (tag.isBlank() || !isNewerVersion(tag, CURRENT_VERSION) || !isAllowedUpdateUrl(apk)) {
            if (tag.isNotBlank()) {
                clearCachedBanner(context)
            }
            return null
        }
        return CachedUpdateBanner(tag, apk, sha)
    }

    private fun saveCachedBanner(context: Context, tag: String, apkUrl: String, shaUrl: String) {
        context.getSharedPreferences(PREFS_UPDATE, Context.MODE_PRIVATE).edit()
            .putString(KEY_CACHED_TAG, tag)
            .putString(KEY_CACHED_APK_URL, apkUrl)
            .putString(KEY_CACHED_SHA_URL, shaUrl)
            .apply()
    }

    private fun clearCachedBanner(context: Context) {
        context.getSharedPreferences(PREFS_UPDATE, Context.MODE_PRIVATE).edit()
            .remove(KEY_CACHED_TAG)
            .remove(KEY_CACHED_APK_URL)
            .remove(KEY_CACHED_SHA_URL)
            .apply()
    }

    /**
     * Silent background banner checker following the same-day / 7-day rule.
     * NEVER forces an update or pops up an unrequested dialog — only updates the attached banner below Check for Updates.
     */
    fun maybeCheckForBannerUpdateAsync(
        context: Context,
        onStateChanged: ((CachedUpdateBanner?) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        if (!MediaRelayHelper.isDataAvailable(appCtx)) return
        if (!shouldRunScheduledBannerCheck(appCtx)) return
        if (autoCheckInFlight) return
        autoCheckInFlight = true

        Thread {
            try {
                val prefs = appCtx.getSharedPreferences(PREFS_UPDATE, Context.MODE_PRIVATE)
                val prevEtag = prefs.getString(KEY_CACHED_ETAG, "").orEmpty().trim()

                val conn = URL(RELEASES_API).openConnection() as HttpURLConnection
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                if (prevEtag.isNotBlank()) {
                    conn.setRequestProperty("If-None-Match", prevEtag)
                }
                conn.connectTimeout = 6000
                conn.readTimeout = 6000

                val code = conn.responseCode
                prefs.edit().putLong(KEY_LAST_AUTO_CHECK_MS, System.currentTimeMillis()).apply()

                if (code == 304) {
                    // Nothing changed on GitHub since last check — preserve current cached banner state
                    onStateChanged?.invoke(getAvailableBannerUpdate(appCtx))
                    return@Thread
                }
                if (code != 200) return@Thread

                val newEtag = conn.getHeaderField("ETag").orEmpty().trim()
                if (newEtag.isNotBlank()) {
                    prefs.edit().putString(KEY_CACHED_ETAG, newEtag).apply()
                }

                val json = JSONObject(conn.inputStream.bufferedReader().readText())
                val parsed = parseReleaseJson(json)
                if (parsed != null) {
                    saveCachedBanner(appCtx, parsed.versionTag, parsed.apkUrl, parsed.shaUrl)
                    onStateChanged?.invoke(parsed)
                } else {
                    clearCachedBanner(appCtx)
                    onStateChanged?.invoke(null)
                }
            } catch (_: Exception) {
            } finally {
                autoCheckInFlight = false
            }
        }.start()
    }

    fun promptInstallBannerUpdate(activity: Activity, banner: CachedUpdateBanner) {
        if (activity.isFinishing || activity.isDestroyed) return
        AlertDialog.Builder(activity)
            .setTitle("New Update Available (v${banner.versionTag})")
            .setMessage("SmartComm v${banner.versionTag} is ready to download and install directly inside SmartComm.")
            .setCancelable(true)
            .setPositiveButton("Update Now") { _, _ ->
                downloadVerifyAndInstall(activity, banner.versionTag, banner.apkUrl, banner.shaUrl)
            }
            .setNegativeButton("Later", null)
            .show()
    }

    // Manual, optional tap-to-update check — always runs immediately when user taps "Check for Updates"
    fun checkForForceUpdate(
        activity: Activity,
        showUpToDateToast: Boolean = false,
        onBannerUpdated: (() -> Unit)? = null
    ) {
        if (showUpToDateToast) {
            Toast.makeText(activity, "Checking for updates...", Toast.LENGTH_SHORT).show()
        }
        val appCtx = activity.applicationContext
        Thread {
            try {
                val conn = URL(RELEASES_API).openConnection() as HttpURLConnection
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                conn.connectTimeout = 6000
                conn.readTimeout = 6000
                if (conn.responseCode != 200) {
                    if (showUpToDateToast) {
                        activity.runOnUiThread {
                            Toast.makeText(activity, "Could not check for updates right now", Toast.LENGTH_SHORT).show()
                        }
                    }
                    return@Thread
                }

                val prefs = appCtx.getSharedPreferences(PREFS_UPDATE, Context.MODE_PRIVATE)
                prefs.edit().putLong(KEY_LAST_AUTO_CHECK_MS, System.currentTimeMillis()).apply()
                val newEtag = conn.getHeaderField("ETag").orEmpty().trim()
                if (newEtag.isNotBlank()) {
                    prefs.edit().putString(KEY_CACHED_ETAG, newEtag).apply()
                }

                val json = JSONObject(conn.inputStream.bufferedReader().readText())
                val latestTag = json.optString("tag_name").removePrefix("v").trim()
                if (latestTag.isBlank() || !isNewerVersion(latestTag, CURRENT_VERSION)) {
                    clearCachedBanner(appCtx)
                    activity.runOnUiThread {
                        onBannerUpdated?.invoke()
                        if (showUpToDateToast) {
                            Toast.makeText(activity, "SmartComm v$CURRENT_VERSION is up to date", Toast.LENGTH_SHORT).show()
                        }
                    }
                    return@Thread
                }

                val parsed = parseReleaseJson(json)
                if (parsed == null) {
                    showBlockedDialog(
                        activity,
                        "Update v$latestTag could not be verified and was blocked."
                    )
                    return@Thread
                }

                saveCachedBanner(appCtx, parsed.versionTag, parsed.apkUrl, parsed.shaUrl)
                activity.runOnUiThread {
                    onBannerUpdated?.invoke()
                    promptInstallBannerUpdate(activity, parsed)
                }
            } catch (_: Exception) {
                if (showUpToDateToast) {
                    activity.runOnUiThread {
                        Toast.makeText(activity, "Check your internet connection and try again", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }.start()
    }

    private fun parseReleaseJson(json: JSONObject): CachedUpdateBanner? {
        val latestTag = json.optString("tag_name").removePrefix("v").trim()
        if (latestTag.isBlank() || !isNewerVersion(latestTag, CURRENT_VERSION)) return null

        val assets = json.optJSONArray("assets") ?: return null
        var apkUrl = ""
        var shaUrl = ""
        for (i in 0 until assets.length()) {
            val asset = assets.getJSONObject(i)
            val name = asset.optString("name")
            val dlUrl = asset.optString("browser_download_url")
            if (name.endsWith(".apk")) apkUrl = dlUrl
            if (name.endsWith(".sha256")) shaUrl = dlUrl
        }
        if (!isAllowedUpdateUrl(apkUrl) || !isAllowedUpdateUrl(shaUrl)) return null
        return CachedUpdateBanner(latestTag, apkUrl, shaUrl)
    }

    private fun isNewerVersion(candidate: String, current: String): Boolean {
        val candParts = parseVersionParts(candidate)
        val currParts = parseVersionParts(current)
        if (candParts.isEmpty() || currParts.isEmpty()) return false
        val len = maxOf(candParts.size, currParts.size)
        for (i in 0 until len) {
            val c = candParts.getOrElse(i) { 0 }
            val cur = currParts.getOrElse(i) { 0 }
            if (c != cur) return c > cur
        }
        return false
    }

    private fun parseVersionParts(version: String): List<Int> {
        val clean = version.trim().removePrefix("v").substringBefore("-")
        val parts = clean.split(".")
        if (parts.isEmpty()) return emptyList()
        return parts.map { seg ->
            seg.takeWhile { it.isDigit() }.toIntOrNull() ?: return emptyList()
        }
    }

    private fun isAllowedUpdateUrl(url: String): Boolean {
        return url.startsWith("https://github.com/developerigl/SmartComm/") ||
            url.startsWith("https://objects.githubusercontent.com/")
    }

    private fun downloadVerifyAndInstall(
        activity: Activity,
        versionTag: String,
        apkUrl: String,
        shaUrl: String
    ) {
        if (!isAllowedUpdateUrl(apkUrl) || !isAllowedUpdateUrl(shaUrl)) {
            showBlockedDialog(activity, "Update integrity check unavailable. Update blocked.")
            return
        }

        // On Android 8+, ensure "Install unknown apps" is allowed for SmartComm so installer launches smoothly
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(activity)
                .setTitle("Allow Direct SmartComm Updates")
                .setMessage("Enable 'Allow from this source' once so SmartComm can download and install updates directly without opening your browser.")
                .setPositiveButton("Allow Now") { _, _ ->
                    try {
                        val i = Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${activity.packageName}")
                        )
                        activity.startActivity(i)
                    } catch (_: Exception) {
                        Toast.makeText(activity, "Enable Install unknown apps for SmartComm in Android Settings", Toast.LENGTH_LONG).show()
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }

        // Build clean Midnight Christmas Frost in-app download progress dialog
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        val pad = UiHelpers.dp(activity, 20)
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, UiHelpers.dp(activity, 16), pad, UiHelpers.dp(activity, 10))
            setBackgroundColor(Color.parseColor(ChristmasTheme.BG_NIGHT))
        }
        val tvStatus = TextView(activity).apply {
            text = "Connecting to SmartComm v$versionTag..."
            setTextColor(Color.parseColor("#E6F4FF"))
            textSize = 14f
        }
        val progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            max = 100
            progress = 0
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiHelpers.dp(activity, 14) }
        }
        val tvDetail = TextView(activity).apply {
            text = "Downloading inside SmartComm..."
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiHelpers.dp(activity, 8) }
        }
        box.addView(tvStatus)
        box.addView(progressBar)
        box.addView(tvDetail)

        val dlg = AlertDialog.Builder(activity)
            .setTitle("In-App Update (v$versionTag)")
            .setView(box)
            .setCancelable(false)
            .setNegativeButton("Cancel") { d, _ ->
                cancelled.set(true)
                d.dismiss()
            }
            .create()
        dlg.show()

        Thread {
            val outFile = File(activity.externalCacheDir, "smartcomm-update.apk")
            try {
                val conn = URL(apkUrl).openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = true
                conn.connectTimeout = 12_000
                conn.readTimeout = 30_000
                conn.connect()

                if (conn.responseCode !in 200..299) {
                    throw RuntimeException("HTTP ${conn.responseCode}")
                }

                val totalBytes = conn.contentLengthLong
                var downloaded = 0L
                val buf = ByteArray(16_384)
                var lastUiUpdate = 0L

                conn.inputStream.use { input ->
                    outFile.outputStream().use { output ->
                        while (true) {
                            if (cancelled.get()) {
                                throw InterruptedException("Cancelled")
                            }
                            val read = input.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastUiUpdate >= 120L) {
                                lastUiUpdate = now
                                val dlMb = String.format(java.util.Locale.US, "%.2f MB", downloaded / (1024.0 * 1024.0))
                                val pct = if (totalBytes > 0L) ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100) else -1
                                val totalStr = if (totalBytes > 0L) {
                                    " / " + String.format(java.util.Locale.US, "%.2f MB", totalBytes / (1024.0 * 1024.0))
                                } else ""
                                activity.runOnUiThread {
                                    if (!activity.isFinishing && !activity.isDestroyed && dlg.isShowing) {
                                        if (pct >= 0) {
                                            progressBar.isIndeterminate = false
                                            progressBar.progress = pct
                                            tvStatus.text = "Downloading SmartComm v$versionTag... $pct%"
                                        } else {
                                            tvStatus.text = "Downloading SmartComm v$versionTag..."
                                        }
                                        tvDetail.text = "$dlMb$totalStr"
                                    }
                                }
                            }
                        }
                    }
                }

                if (cancelled.get()) {
                    outFile.delete()
                    return@Thread
                }

                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed && dlg.isShowing) {
                        progressBar.isIndeterminate = true
                        tvStatus.text = "Verifying integrity & signature..."
                        tvDetail.text = "Checking SHA-256 hash and DeveloperIGL certificate"
                    }
                }

                val shaConn = URL(shaUrl).openConnection() as HttpURLConnection
                shaConn.instanceFollowRedirects = true
                shaConn.connectTimeout = 10_000
                shaConn.readTimeout = 10_000
                val expectedHash = shaConn.inputStream.bufferedReader().readText().trim().split(Regex("\\s+")).firstOrNull().orEmpty()
                val actualHash = SecurityVault.sha256File(outFile)
                if (expectedHash.length != 64 || !expectedHash.equals(actualHash, ignoreCase = true)) {
                    outFile.delete()
                    activity.runOnUiThread { if (dlg.isShowing) dlg.dismiss() }
                    showBlockedDialog(activity, "Update integrity verification failed. File deleted.")
                    return@Thread
                }

                if (!SecurityVault.verifyApkSignatureMatchesCurrent(activity, outFile)) {
                    outFile.delete()
                    activity.runOnUiThread { if (dlg.isShowing) dlg.dismiss() }
                    showBlockedDialog(activity, "Signature mismatch. Update blocked.")
                    return@Thread
                }

                val apkUri = FileProvider.getUriForFile(
                    activity,
                    "${activity.packageName}.fileprovider",
                    outFile
                )
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(apkUri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }

                activity.runOnUiThread {
                    if (dlg.isShowing) dlg.dismiss()
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        AlertDialog.Builder(activity)
                            .setTitle("Update SmartComm?")
                            .setMessage("Downloading completed (100%). SmartComm will close to install v$versionTag and let you open it right back up.")
                            .setCancelable(true)
                            .setPositiveButton("Install Now") { _, _ ->
                                try {
                                    activity.startActivity(installIntent)
                                } catch (e: Exception) {
                                    Toast.makeText(activity, "Could not launch installer: ${e.message}", Toast.LENGTH_LONG).show()
                                }
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                }
            } catch (_: InterruptedException) {
                outFile.delete()
            } catch (e: Exception) {
                outFile.delete()
                activity.runOnUiThread {
                    if (dlg.isShowing) dlg.dismiss()
                    Toast.makeText(activity, "Update failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun showBlockedDialog(activity: Activity, reason: String) {
        activity.runOnUiThread {
            if (!activity.isFinishing && !activity.isDestroyed) {
                AlertDialog.Builder(activity)
                    .setTitle("Update Blocked")
                    .setMessage(reason)
                    .setPositiveButton("OK", null)
                    .show()
            }
        }
    }
}


class ConversationSnoozeWorker(appContext: Context, params: WorkerParameters) :
    CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val number = inputData.getString("number").orEmpty().trim()
        val name = inputData.getString("name").orEmpty().ifBlank { number }
        if (number.isBlank()) return Result.success()

        // Clear snooze & mark conversation Unread so it surfaces prominently in Messages
        MessageStore.cancelSnooze(applicationContext, number)
        MessageStore.markThreadUnread(applicationContext, number)
        SmartRouter.notifyUi(applicationContext)

        try {
            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val chId = "smartcomm_snooze_reminders"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(
                    NotificationChannel(chId, "Snoozed Conversation Reminders", NotificationManager.IMPORTANCE_HIGH)
                )
            }
            val openChat = Intent(applicationContext, ChatActivity::class.java).apply {
                putExtra(ChatActivity.EXTRA_NUMBER, number)
                putExtra(ChatActivity.EXTRA_NAME, name)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val pi = PendingIntent.getActivity(
                applicationContext,
                (number.hashCode() and 0x0FFFFFFF),
                openChat,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notif = NotificationCompat.Builder(applicationContext, chId)
                .setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle("Reminder: $name")
                .setContentText("Your snoozed conversation is ready to review.")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify((number.hashCode() and 0x0FFFFFFF) + 700, notif)
        } catch (_: Exception) {
        }
        return Result.success()
    }
}
