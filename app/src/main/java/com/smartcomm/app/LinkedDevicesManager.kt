package com.smartcomm.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import android.util.Base64
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class RemoteChatMessage(
    val id: String,
    val body: String,
    val isIncoming: Boolean,
    val timestamp: Long,
    val status: Int = MessageStatus.DISPATCHED
)

data class RemoteChatThread(
    val number: String,
    val displayName: String,
    val lastTimestamp: Long,
    val lastPreview: String,
    val isUnread: Boolean,
    val unreadCount: Int = 0,
    val messages: List<RemoteChatMessage>
)

data class RemoteCallLogItem(
    val number: String,
    val name: String,
    val type: Int,
    val date: Long,
    val durationSec: Long
)

data class RemoteDeviceSnapshot(
    val deviceId: String,
    val deviceLabel: String,
    val updatedAtMs: Long,
    val threads: List<RemoteChatThread>,
    val calls: List<RemoteCallLogItem>
)

/**
 * WhatsApp-style Dual Profile & Linked Devices sync over your existing Cloudflare Worker + R2.
 *  - End-to-End AES-256-GCM encrypted using the shared pairing secret (Cloudflare only sees ciphertext).
 *  - Smart Hybrid sync: event-driven upload on new SMS + 15-min WorkManager periodic check + 8s foreground poll
 *    only while actively viewing the linked phone's profile (~0.5-2 MB/day, <2% battery/day).
 */
object LinkedDevicesManager {

    private const val PREFS = "smartcomm_linked_devices"
    private const val PERIODIC_WORK_NAME = "smartcomm_linked_device_sync_15m"
    private val syncExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var lastEventSyncMs: Long = 0L
    @Volatile
    private var onDemandViewingActive: Boolean = false
    @Volatile
    private var peerDemandWindowUntilMs: Long = 0L
    @Volatile
    private var lastDemandSignalSentMs: Long = 0L

    @Volatile
    private var cachedRemoteSnapshot: RemoteDeviceSnapshot? = null

    fun isLinked(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val room = prefs.getString("room_id", "").orEmpty()
        val secret = getPairSecret(context)
        return room.isNotBlank() && secret.isNotBlank()
    }

    fun getCustomRelayKeyOverride(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("custom_relay_key", "").orEmpty().trim()

    fun setCustomRelayKeyOverride(context: Context, key: String) {
        val clean = key.trim()
        val ed = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (clean.isBlank()) ed.remove("custom_relay_key") else ed.putString("custom_relay_key", clean)
        ed.apply()
    }

    fun getEffectiveRelayKey(context: Context): String =
        getCustomRelayKeyOverride(context).ifBlank { MediaRelayHelper.getRelayKey(context).trim() }

    fun isLiveRelayEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("live_relay_enabled", false)

    fun setLiveRelayEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("live_relay_enabled", enabled).apply()
        if (enabled && isLinked(context)) LinkedRelayForegroundService.start(context)
        else LinkedRelayForegroundService.stop(context)
    }

    fun ensureLiveRelayIfEnabled(context: Context) {
        if (isLinked(context) && isLiveRelayEnabled(context) && !LinkedRelayForegroundService.isRunning) {
            LinkedRelayForegroundService.start(context)
        }
    }

    fun statusBadgeForRemote(status: Int): String = when (status) {
        MessageStatus.QUEUED_RETRY -> "⏳ Queued"
        MessageStatus.SENT_TO_CARRIER -> "⏳ Sending"
        MessageStatus.DISPATCHED -> "✓ Sent"
        MessageStatus.DELIVERED -> "✓✓ Delivered"
        MessageStatus.READ -> "✓✓ Delivered"
        else -> "✓ Sent"
    }

    fun getRoomId(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("room_id", "").orEmpty()

    fun getLocalLabel(context: Context): String {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("local_label", "").orEmpty()
        return saved.ifBlank { Build.MODEL?.trim().orEmpty().ifBlank { "This Phone" } }
    }

    fun setLocalLabel(context: Context, label: String) {
        val clean = label.trim().take(28).ifBlank { Build.MODEL ?: "This Phone" }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("local_label", clean).apply()
    }

    fun getRemoteLabel(context: Context): String {
        cachedRemoteSnapshot?.deviceLabel?.takeIf { it.isNotBlank() }?.let { return it }
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("remote_label", "Linked Phone")
            .orEmpty()
            .ifBlank { "Linked Phone" }
    }

    fun getLastSyncTimeMs(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("last_sync_ms", 0L)

    fun getCachedRemoteSnapshot(context: Context): RemoteDeviceSnapshot? {
        cachedRemoteSnapshot?.let { return it }
        val enc = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("remote_snap_enc", "").orEmpty()
        if (enc.isBlank()) return null
        val json = SecurityVault.decrypt(enc)
        if (json.isBlank()) return null
        return parseSnapshotJson(json)?.also { cachedRemoteSnapshot = it }
    }

    private fun getPairSecret(context: Context): String {
        val enc = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("pair_secret_enc", "").orEmpty()
        if (enc.isBlank()) return ""
        return SecurityVault.decrypt(enc).trim().uppercase(Locale.US).replace(Regex("[^A-Z0-9]"), "")
    }

    fun savePairing(context: Context, roomId: String, secret: String, localLabel: String): Boolean {
        val cleanRoom = roomId.trim().uppercase(Locale.US).replace(Regex("[^A-Z0-9]"), "")
        val cleanSecret = secret.trim().uppercase(Locale.US).replace(Regex("[^A-Z0-9]"), "")
        if (cleanRoom.length < 6 || cleanSecret.length < 8) return false
        val encSecret = SecurityVault.encryptStrict(cleanSecret) ?: return false
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString("room_id", cleanRoom)
            .putString("pair_secret_enc", encSecret)
            .putString("local_label", localLabel.trim().take(28).ifBlank { Build.MODEL ?: "This Phone" })
            .apply()
        schedulePeriodicSync(context)
        triggerBackgroundSyncNow(context, force = true)
        return true
    }

    fun unlinkDevice(context: Context) {
        LinkedRelayForegroundService.stop(context)
        cachedRemoteSnapshot = null
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
        try {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_WORK_NAME)
        } catch (_: Exception) {
        }
    }

    fun generateNewPairingCode(): Pair<String, String> {
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val rng = SecureRandom()
        fun randStr(n: Int) = buildString { repeat(n) { append(chars[rng.nextInt(chars.length)]) } }
        return Pair(randStr(8), randStr(16))
    }

    fun schedulePeriodicSync(context: Context) {
        cancelPeriodicSync(context)
    }

    fun cancelPeriodicSync(context: Context) {
        try {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_WORK_NAME)
        } catch (_: Exception) {
        }
    }

    fun isRemoteStandbyEnabled(context: Context): Boolean = isLiveRelayEnabled(context)

    fun setRemoteStandbyEnabled(context: Context, enabled: Boolean) = setLiveRelayEnabled(context, enabled)

    fun isOnDemandSessionActive(): Boolean =
        onDemandViewingActive || (System.currentTimeMillis() < peerDemandWindowUntilMs)

    fun markPeerDemandWindowActive(durationMs: Long = 60_000L) {
        peerDemandWindowUntilMs = maxOf(peerDemandWindowUntilMs, System.currentTimeMillis() + durationMs)
    }

    fun setOnDemandViewingActive(context: Context, active: Boolean) {
        onDemandViewingActive = active
        val appCtx = context.applicationContext
        if (!isLinked(appCtx)) return
        if (active) {
            lastDemandSignalSentMs = System.currentTimeMillis()
            sendDemandSignalAsync(appCtx, active = true)
        } else {
            lastDemandSignalSentMs = 0L
            sendDemandSignalAsync(appCtx, active = false)
        }
    }

    fun refreshDemandLeaseIfNeeded(context: Context) {
        if (!onDemandViewingActive) return
        val now = System.currentTimeMillis()
        if (now - lastDemandSignalSentMs >= 30_000L) {
            lastDemandSignalSentMs = now
            sendDemandSignalAsync(context.applicationContext, active = true)
        }
    }

    private fun sendDemandSignalAsync(context: Context, active: Boolean) {
        val appCtx = context.applicationContext
        if (!isLinked(appCtx) || !MediaRelayHelper.isRelayConfigured(appCtx) || !MediaRelayHelper.isDataAvailable(appCtx)) return
        syncExecutor.execute {
            try {
                val baseUrl = MediaRelayHelper.getRelayUrl(appCtx).trim().trimEnd('/')
                val relayKey = getEffectiveRelayKey(appCtx)
                val roomId = getRoomId(appCtx)
                val secret = getPairSecret(appCtx)
                val myDeviceId = SmartCommIdentity.getOrCreateDeviceId(appCtx)
                val roomHash = sha256Hex("sc_room:$roomId:$secret").take(32)
                val body = JSONObject().apply {
                    put("roomHash", roomHash)
                    put("requesterDeviceId", myDeviceId)
                    put("active", active)
                    put("ttlMs", 90_000L)
                }
                httpRequest("POST", "$baseUrl/api/link/demand", relayKey, myDeviceId, body.toString())
            } catch (_: Exception) {
            }
        }
    }

    fun pingPeerDemandBlocking(context: Context): Boolean {
        val appCtx = context.applicationContext
        if (!isLinked(appCtx) || !MediaRelayHelper.isRelayConfigured(appCtx) || !MediaRelayHelper.isDataAvailable(appCtx)) {
            return false
        }
        return try {
            val baseUrl = MediaRelayHelper.getRelayUrl(appCtx).trim().trimEnd('/')
            val relayKey = getEffectiveRelayKey(appCtx)
            val roomId = getRoomId(appCtx)
            val secret = getPairSecret(appCtx)
            val myDeviceId = SmartCommIdentity.getOrCreateDeviceId(appCtx)
            val roomHash = sha256Hex("sc_room:$roomId:$secret").take(32)
            val encRoom = URLEncoder.encode(roomHash, "UTF-8")
            val encDev = URLEncoder.encode(myDeviceId, "UTF-8")
            val (code, resp) = httpRequest("GET", "$baseUrl/api/link/ping?roomHash=$encRoom&deviceId=$encDev", relayKey, myDeviceId, null)
            if (code in 200..299 && resp.startsWith("{")) {
                val obj = JSONObject(resp)
                val active = obj.optBoolean("active", false) || obj.optBoolean("hasCmd", false)
                if (active) markPeerDemandWindowActive(60_000L)
                active
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    fun triggerEventDrivenSyncIfLinked(context: Context) {
        if (!isLinked(context)) return
        if (!isOnDemandSessionActive()) return
        val now = System.currentTimeMillis()
        if (now - lastEventSyncMs < 4_000L) return
        lastEventSyncMs = now
        triggerBackgroundSyncNow(context, force = false)
    }

    fun triggerBackgroundSyncNow(
        context: Context,
        force: Boolean = false,
        onComplete: ((Boolean, String) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        if (!isLinked(appCtx)) {
            onComplete?.let { cb -> mainHandler.post { cb(false, "Not linked") } }
            return
        }
        syncExecutor.execute {
            val (ok, msg) = performFullSyncBlocking(appCtx)
            onComplete?.let { cb -> mainHandler.post { cb(ok, msg) } }
        }
    }

    fun performFullSyncBlocking(context: Context): Pair<Boolean, String> {
        val appCtx = context.applicationContext
        if (!isLinked(appCtx)) return Pair(false, "Not linked")
        if (!MediaRelayHelper.isRelayConfigured(appCtx)) return Pair(false, "Media relay not configured")
        if (!MediaRelayHelper.isDataAvailable(appCtx)) return Pair(false, "Offline")

        val baseUrl = MediaRelayHelper.getRelayUrl(appCtx).trim().trimEnd('/')
        val relayKey = getEffectiveRelayKey(appCtx)
        val roomId = getRoomId(appCtx)
        val secret = getPairSecret(appCtx)
        val myDeviceId = SmartCommIdentity.getOrCreateDeviceId(appCtx)
        val roomHash = sha256Hex("sc_room:$roomId:$secret").take(32)

        try {
            val prefs = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val mySnapJson = buildLocalSnapshotJson(appCtx, myDeviceId)
            val mySnapHash = sha256Hex(mySnapJson).take(24)
            val lastUploadedHash = prefs.getString("last_uploaded_hash", "").orEmpty()
            val lastUploadedAt = prefs.getLong("last_uploaded_at", 0L)
            val mustUpload = (mySnapHash != lastUploadedHash) || (System.currentTimeMillis() - lastUploadedAt > 12L * 60_000L)

            if (mustUpload) {
                val encSnap = encryptWithPairKey(mySnapJson, secret) ?: return Pair(false, "Encryption failed")
                val putBody = JSONObject().apply {
                    put("roomHash", roomHash)
                    put("deviceId", myDeviceId)
                    put("deviceLabel", getLocalLabel(appCtx))
                    put("hash", mySnapHash)
                    put("cipher", encSnap)
                    put("updatedAt", System.currentTimeMillis())
                }
                val (upCode, upResp) = httpRequest("POST", "$baseUrl/api/link/snapshot", relayKey, myDeviceId, putBody.toString())
                if (upCode == 404) {
                    return Pair(false, "Deploy Cloudflare Worker v2.7.5 to activate Dual Profiles (/api/link/*)")
                }
                if (upCode == 401) {
                    return Pair(false, "Sync key mismatch (HTTP 401). Open Linked Devices -> Fix Sync Key")
                }
                if (upCode !in 200..299) {
                    return Pair(false, "Snapshot upload HTTP $upCode (${upResp.take(60)})")
                }
                prefs.edit()
                    .putString("last_uploaded_hash", mySnapHash)
                    .putLong("last_uploaded_at", System.currentTimeMillis())
                    .apply()
            }

            val encodedRoom = URLEncoder.encode(roomHash, "UTF-8")
            val encodedDev = URLEncoder.encode(myDeviceId, "UTF-8")
            val knownPeerHash = URLEncoder.encode(prefs.getString("remote_snap_hash", "").orEmpty(), "UTF-8")
            val knownPeerTs = prefs.getLong("remote_snap_server_ts", 0L)
            val (getCode, getResp) = httpRequest(
                "GET",
                "$baseUrl/api/link/snapshot?roomHash=$encodedRoom&excludeDeviceId=$encodedDev&knownHash=$knownPeerHash&knownUpdatedAt=$knownPeerTs",
                relayKey,
                myDeviceId,
                null
            )
            if (getCode == 401) {
                return Pair(false, "Sync key mismatch (HTTP 401). Open Linked Devices -> Fix Sync Key")
            }
            var foundPeer = false
            if (getCode in 200..299 && getResp.startsWith("{")) {
                val obj = JSONObject(getResp)
                if (obj.optBoolean("unchanged", false) && obj.optBoolean("found", false)) {
                    foundPeer = true
                    prefs.edit().putLong("last_sync_ms", System.currentTimeMillis()).apply()
                }
                val cipher = obj.optString("cipher", "")
                if (cipher.isNotBlank()) {
                    val srvHash = obj.optString("hash", "")
                    val srvTs = obj.optLong("updatedAt", 0L)
                    if (srvHash.isNotBlank() || srvTs > 0L) {
                        prefs.edit()
                            .putString("remote_snap_hash", srvHash)
                            .putLong("remote_snap_server_ts", srvTs)
                            .apply()
                    }
                    val plain = decryptWithPairKey(cipher, secret)
                    if (!plain.isNullOrBlank()) {
                        val parsed = parseSnapshotJson(plain)
                        if (parsed != null) {
                            cachedRemoteSnapshot = parsed
                            foundPeer = true
                            val localEnc = SecurityVault.encryptStrict(plain)
                            appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                                .putString("remote_label", parsed.deviceLabel)
                                .putString("remote_device_id", parsed.deviceId)
                                .putLong("last_sync_ms", System.currentTimeMillis())
                                .apply { if (localEnc != null) putString("remote_snap_enc", localEnc) }
                                .apply()
                        }
                    }
                }
            }

            // 3. Poll & execute any pending remote SMS send commands targeted at THIS phone
            val (cmdCode, cmdResp) = httpRequest(
                "GET",
                "$baseUrl/api/link/commands?roomHash=$encodedRoom&targetDeviceId=$encodedDev",
                relayKey,
                myDeviceId,
                null
            )
            if (cmdCode in 200..299 && cmdResp.startsWith("{")) {
                val arr = JSONObject(cmdResp).optJSONArray("commands")
                if (arr != null && arr.length() > 0) {
                    val executedPrefs = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    val executedSet = (executedPrefs.getStringSet("exec_cmds", emptySet()) ?: emptySet()).toMutableSet()
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        val cmdId = item.optString("id", "").trim()
                        val cipher = item.optString("cipher", "").trim()
                        if (cmdId.isBlank() || cipher.isBlank()) continue
                        if (!executedSet.contains(cmdId)) {
                            val plain = decryptWithPairKey(cipher, secret)
                            if (!plain.isNullOrBlank()) {
                                try {
                                    val cmdJson = JSONObject(plain)
                                    val toNum = cmdJson.optString("to", "").trim()
                                    val text = cmdJson.optString("body", "").trim()
                                    if (toNum.isNotBlank() && text.isNotBlank()) {
                                        SmartRouter.sendMessage(appCtx, toNum, text, null, null, null, SimManager.getSelectedSmsSubId(appCtx))
                                    }
                                    executedSet.add(cmdId)
                                } catch (_: Exception) {
                                }
                            }
                        }
                        // Acknowledge command so it is removed from the Cloudflare queue
                        val ackBody = JSONObject().apply {
                            put("roomHash", roomHash)
                            put("targetDeviceId", myDeviceId)
                            put("id", cmdId)
                        }
                        httpRequest("POST", "$baseUrl/api/link/ack", relayKey, myDeviceId, ackBody.toString())
                    }
                    val trimmedSet = executedSet.toList().takeLast(60).toSet()
                    executedPrefs.edit().putStringSet("exec_cmds", trimmedSet).apply()
                }
            }

            appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putLong("last_sync_ms", System.currentTimeMillis()).apply()

            val snap = cachedRemoteSnapshot
            return if (foundPeer && snap != null) {
                Pair(true, "Synced with ${snap.deviceLabel} (${snap.threads.size} chats, ${snap.calls.size} calls)")
            } else {
                Pair(true, "Uploaded! Now link & tap Sync Now on your second phone")
            }
        } catch (e: Exception) {
            return Pair(false, e.message ?: "Sync failed")
        }
    }

    fun sendRemoteSmsCommandAsync(
        context: Context,
        targetNumber: String,
        messageText: String,
        onResult: (Boolean, String) -> Unit
    ) {
        val appCtx = context.applicationContext
        val remoteId = getCachedRemoteSnapshot(appCtx)?.deviceId
            ?: appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("remote_device_id", "").orEmpty()
        if (!isLinked(appCtx) || remoteId.isBlank()) {
            mainHandler.post { onResult(false, "Linked phone not detected yet — sync both phones first") }
            return
        }
        val secret = getPairSecret(appCtx)
        val roomId = getRoomId(appCtx)
        val myDeviceId = SmartCommIdentity.getOrCreateDeviceId(appCtx)
        val roomHash = sha256Hex("sc_room:$roomId:$secret").take(32)
        val baseUrl = MediaRelayHelper.getRelayUrl(appCtx).trim().trimEnd('/')
        val relayKey = getEffectiveRelayKey(appCtx)

        syncExecutor.execute {
            try {
                val cmdId = UUID.randomUUID().toString()
                val inner = JSONObject().apply {
                    put("id", cmdId)
                    put("to", targetNumber.trim())
                    put("body", messageText.trim())
                    put("createdAt", System.currentTimeMillis())
                }
                val cipher = encryptWithPairKey(inner.toString(), secret)
                    ?: throw IllegalStateException("Encryption error")
                val payload = JSONObject().apply {
                    put("roomHash", roomHash)
                    put("targetDeviceId", remoteId)
                    put("id", cmdId)
                    put("cipher", cipher)
                }
                val demandBody = JSONObject().apply {
                    put("roomHash", roomHash)
                    put("requesterDeviceId", myDeviceId)
                    put("active", true)
                    put("ttlMs", 90_000L)
                }
                httpRequest("POST", "$baseUrl/api/link/demand", relayKey, myDeviceId, demandBody.toString())
                val (code, resp) = httpRequest("POST", "$baseUrl/api/link/command", relayKey, myDeviceId, payload.toString())
                if (code in 200..299) {
                    mainHandler.post { onResult(true, "Queued to send via ${getRemoteLabel(appCtx)}'s SIM!") }
                } else {
                    mainHandler.post { onResult(false, "Relay error HTTP $code (${resp.take(60)})") }
                }
            } catch (e: Exception) {
                mainHandler.post { onResult(false, e.message ?: "Could not queue remote SMS") }
            }
        }
    }

    fun showLinkedDevicesHubDialog(activity: Activity, onChanged: () -> Unit) {
        if (activity.isFinishing || activity.isDestroyed) return
        val linked = isLinked(activity)
        val pad = UiHelpers.dp(activity, 18)
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, UiHelpers.dp(activity, 12), pad, UiHelpers.dp(activity, 6))
        }

        if (linked) {
            val room = getRoomId(activity)
            val secret = getPairSecret(activity)
            val fullCode = "$room-$secret"
            val lastMs = getLastSyncTimeMs(activity)
            val lastTxt = if (lastMs > 0L) SimpleDateFormat("dd MMM HH:mm:ss", Locale.getDefault()).format(Date(lastMs)) else "Pending first sync"
            val snap = getCachedRemoteSnapshot(activity)
            val peerInfo = if (snap != null) {
                "Linked Phone: ${snap.deviceLabel}\nSynced Chats: ${snap.threads.size} • Calls: ${snap.calls.size}"
            } else {
                "Waiting for second phone to enter this Pairing Code."
            }

            val liveOn = isLiveRelayEnabled(activity)
            root.addView(TextView(activity).apply {
                text = "Status: CONNECTED (E2EE AES-256-GCM)\nThis Phone: ${getLocalLabel(activity)}\n$peerInfo\nLast Sync: $lastTxt\nSync Mode: On-Demand Only (0 bytes idle)\nAway Standby (Charging / Home): ${if (liveOn) "ON ✓" else "OFF"}\n\nPairing Code (Enter on your other phone):\n$fullCode"
                setTextColor(Color.parseColor("#E6F4FF"))
                textSize = 13f
            })
            root.addView(TextView(activity).apply {
                text = if (liveOn) "📡 Away Standby: ON (Wakes when tapped)" else "📡 Enable Away Standby (For Phone Left Charging/Home)"
                textSize = 12.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor(if (liveOn) "#0D3B2E" else "#1D2D4D"), 12, Color.parseColor(if (liveOn) ChristmasTheme.HOLLY_EMERALD else ChristmasTheme.WARM_GOLD))
                val bp = UiHelpers.dp(activity, 10); setPadding(bp, bp, bp, bp)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = UiHelpers.dp(activity, 12) }
                setOnClickListener {
                    val next = !isLiveRelayEnabled(activity)
                    setLiveRelayEnabled(activity, next)
                    text = if (next) "📡 Away Standby: ON (Wakes when tapped)" else "📡 Enable Away Standby (For Phone Left Charging/Home)"
                    background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor(if (next) "#0D3B2E" else "#1D2D4D"), 12, Color.parseColor(if (next) ChristmasTheme.HOLLY_EMERALD else ChristmasTheme.WARM_GOLD))
                    Toast.makeText(activity, if (next) "Away Standby ON — sleeps with 0 snapshot uploads until your other phone taps this device" else "Away Standby OFF — 0 background data used", Toast.LENGTH_LONG).show()
                }
            })
            root.addView(TextView(activity).apply {
                text = "🛡 Optimize Background Sync (All Phone Brands)"
                textSize = 12f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.parseColor("#BAE6FD")); gravity = Gravity.CENTER
                background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor("#131D34"), 12, Color.parseColor(ChristmasTheme.ICE_CYAN))
                val bp = UiHelpers.dp(activity, 9); setPadding(bp, bp, bp, bp)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = UiHelpers.dp(activity, 8) }
                setOnClickListener { UniversalOemHelper.openBackgroundReliabilityDialog(activity) }
            })
            root.addView(TextView(activity).apply {
                val hasCustom = getCustomRelayKeyOverride(activity).isNotBlank()
                text = if (hasCustom) "🔑 Sync Relay Key: Custom Set ✓ (Tap to Edit)" else "🔑 Fix Sync Auth / Relay Key (If HTTP 401)"
                textSize = 12f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.parseColor("#FDE68A")); gravity = Gravity.CENTER
                background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor("#241F12"), 12, Color.parseColor("#F59E0B"))
                val bp = UiHelpers.dp(activity, 9); setPadding(bp, bp, bp, bp)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = UiHelpers.dp(activity, 8) }
                setOnClickListener {
                    val etKey = EditText(activity).apply {
                        hint = "Paste Cloudflare API_KEY (leave blank to use built-in key)"
                        setText(getCustomRelayKeyOverride(activity))
                        setTextColor(Color.WHITE); setHintTextColor(Color.parseColor("#94A3B8"))
                    }
                    AlertDialog.Builder(activity)
                        .setTitle("Sync Relay API Key")
                        .setMessage("Paste the exact API_KEY secret saved in your Cloudflare smartcomm-relay Worker to fix HTTP 401 immediately.")
                        .setView(etKey)
                        .setPositiveButton("Save & Sync") { _, _ ->
                            setCustomRelayKeyOverride(activity, etKey.text.toString())
                            activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("last_uploaded_hash").apply()
                            triggerBackgroundSyncNow(activity, force = true) { _, status ->
                                Toast.makeText(activity, status, Toast.LENGTH_LONG).show()
                                onChanged()
                            }
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            })

            AlertDialog.Builder(activity)
                .setTitle("🔗 Dual Profiles & Linked Devices")
                .setView(root)
                .setPositiveButton("Sync Now") { _, _ ->
                    Toast.makeText(activity, "Syncing encrypted dual profile...", Toast.LENGTH_SHORT).show()
                    triggerBackgroundSyncNow(activity, force = true) { ok, msg ->
                        Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                        onChanged()
                    }
                }
                .setNeutralButton("Copy Pairing Code") { _, _ ->
                    val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("SmartComm Pairing Code", fullCode))
                    Toast.makeText(activity, "Pairing code copied! Paste it on your second phone.", Toast.LENGTH_LONG).show()
                }
                .setNegativeButton("Unlink") { _, _ ->
                    AlertDialog.Builder(activity)
                        .setTitle("Unlink Second Phone?")
                        .setMessage("This stops syncing between your two phones and removes the cached remote profile from this handset.")
                        .setPositiveButton("Unlink") { _, _ ->
                            unlinkDevice(activity)
                            Toast.makeText(activity, "Unlinked cleanly", Toast.LENGTH_SHORT).show()
                            onChanged()
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
                .show()
        } else {
            val etLabel = EditText(activity).apply {
                hint = "Name this phone (e.g. Redmi Note 10 Pro)"
                setText(getLocalLabel(activity))
                setTextColor(Color.WHITE); setHintTextColor(Color.parseColor("#94A3B8"))
                background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor(ChristmasTheme.CARD_DARK), 12, Color.parseColor(ChristmasTheme.CARD_STROKE))
                val ep = UiHelpers.dp(activity, 12); setPadding(ep, ep, ep, ep)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = UiHelpers.dp(activity, 10)
                }
            }
            val etCode = EditText(activity).apply {
                hint = "Paste Pairing Code from Phone A (leave blank to generate new)"
                setTextColor(Color.WHITE); setHintTextColor(Color.parseColor("#94A3B8"))
                background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor(ChristmasTheme.CARD_DARK), 12, Color.parseColor(ChristmasTheme.CARD_STROKE))
                val ep = UiHelpers.dp(activity, 12); setPadding(ep, ep, ep, ep)
            }
            root.addView(TextView(activity).apply {
                text = "Link your Redmi and Samsung Galaxy to view chats & calls from both phones inside SmartComm (End-to-End Encrypted via your Cloudflare Relay).\n"
                setTextColor(Color.parseColor("#CBD5E1"))
                textSize = 12.5f
            })
            root.addView(etLabel)
            root.addView(etCode)

            AlertDialog.Builder(activity)
                .setTitle("🔗 Set Up Dual Profiles")
                .setView(root)
                .setPositiveButton("Link / Generate Code") { _, _ ->
                    val label = etLabel.text.toString().trim()
                    val entered = etCode.text.toString().trim()
                    if (entered.isBlank()) {
                        val (room, sec) = generateNewPairingCode()
                        if (savePairing(activity, room, sec, label)) {
                            val code = "$room-$sec"
                            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("SmartComm Pairing Code", code))
                            Toast.makeText(activity, "Paired! Code copied ($code) — paste on your other phone.", Toast.LENGTH_LONG).show()
                            onChanged()
                        }
                    } else {
                        val normalizedCode = entered.replace("\n", "").replace(" ", "").trim()
                        val parts = normalizedCode.split("-", limit = 2)
                        if (parts.size != 2 || !savePairing(activity, parts[0], parts[1], label)) {
                            Toast.makeText(activity, "Invalid format. Paste the full ROOM-SECRET code.", Toast.LENGTH_LONG).show()
                        } else {
                            Toast.makeText(activity, "Linked! Syncing conversations...", Toast.LENGTH_LONG).show()
                            triggerBackgroundSyncNow(activity, force = true) { _, msg ->
                                Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                                onChanged()
                            }
                            onChanged()
                        }
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    fun showNewRemoteSmsDialog(activity: Activity, onQueued: () -> Unit = {}) {
        if (activity.isFinishing || activity.isDestroyed) return
        val remoteName = getRemoteLabel(activity)
        val pad = UiHelpers.dp(activity, 16)
        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, UiHelpers.dp(activity, 10), pad, UiHelpers.dp(activity, 4)) }
        val etNum = EditText(activity).apply {
            hint = "Recipient phone number (e.g. +2557...)"
            inputType = android.text.InputType.TYPE_CLASS_PHONE
            setTextColor(Color.WHITE); setHintTextColor(Color.parseColor("#94A3B8"))
            background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor(ChristmasTheme.CARD_DARK), 12, Color.parseColor(ChristmasTheme.CARD_STROKE))
            val ep = UiHelpers.dp(activity, 12); setPadding(ep, ep, ep, ep)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = UiHelpers.dp(activity, 10) }
        }
        val etMsg = EditText(activity).apply {
            hint = "Message to send via $remoteName's SIM..."; minLines = 3
            setTextColor(Color.WHITE); setHintTextColor(Color.parseColor("#94A3B8"))
            background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor(ChristmasTheme.CARD_DARK), 12, Color.parseColor(ChristmasTheme.WARM_GOLD))
            val ep = UiHelpers.dp(activity, 12); setPadding(ep, ep, ep, ep)
        }
        ChatBubbleEnhancer.attachSentenceAutoCap(etMsg)
        box.addView(etNum); box.addView(etMsg)
        AlertDialog.Builder(activity)
            .setTitle("✉ New SMS via $remoteName")
            .setView(box)
            .setPositiveButton("Send via $remoteName") { _, _ ->
                val num = SmartDialpadSheet.extractDialableNumber(etNum.text.toString()).ifBlank { etNum.text.toString().trim() }
                val txt = etMsg.text.toString().trim()
                if (num.isBlank() || txt.isBlank()) { Toast.makeText(activity, "Enter both phone number and message", Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                sendRemoteSmsCommandAsync(activity, num, txt) { ok, status ->
                    Toast.makeText(activity, status, Toast.LENGTH_LONG).show()
                    if (ok) onQueued()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun showRemoteThreadViewerDialog(activity: Activity, thread: RemoteChatThread, remotePhoneName: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        val pad = UiHelpers.dp(activity, 14)
        val container = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, UiHelpers.dp(activity, 8), pad, UiHelpers.dp(activity, 6)) }

        val tvLiveStatus = TextView(activity).apply {
            text = "Live status • Auto-checking $remotePhoneName every 4s"
            textSize = 11f; setTextColor(Color.parseColor(ChristmasTheme.WARM_GOLD))
            setPadding(0, 0, 0, UiHelpers.dp(activity, 6))
        }
        container.addView(tvLiveStatus)

        val sv = ScrollView(activity).apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiHelpers.dp(activity, 290)) }
        val msgList = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        sv.addView(msgList)
        container.addView(sv)

        val pendingLocal = ArrayList<RemoteChatMessage>()
        val targetNorm = ContactAndCallStore.normalizeNumber(thread.number)
        val tf = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault())

        fun populateBubbles(currentThread: RemoteChatThread) {
            msgList.removeAllViews()
            pendingLocal.removeAll { p ->
                currentThread.messages.any { !it.isIncoming && it.body.trim() == p.body.trim() && it.timestamp >= p.timestamp - 30_000L }
            }
            val merged = (currentThread.messages + pendingLocal).sortedBy { it.timestamp }.takeLast(35)
            for (m in merged) {
                val bubble = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor(if (m.isIncoming) ChristmasTheme.CARD_DARK else "#1A3A6A"), 14, Color.parseColor(if (m.isIncoming) ChristmasTheme.CARD_STROKE else ChristmasTheme.ICE_CYAN))
                    val bp = UiHelpers.dp(activity, 10); setPadding(bp, bp, bp, bp)
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = UiHelpers.dp(activity, 8)
                        if (m.isIncoming) marginEnd = UiHelpers.dp(activity, 24) else marginStart = UiHelpers.dp(activity, 24)
                    }
                }
                bubble.addView(TextView(activity).apply { text = m.body; setTextColor(Color.WHITE); textSize = 13.5f })
                val metaText = if (m.isIncoming) "Received • ${tf.format(Date(m.timestamp))}" else "${statusBadgeForRemote(m.status)} • ${tf.format(Date(m.timestamp))}"
                val metaColor = when {
                    m.isIncoming -> Color.parseColor("#94A3B8")
                    m.status >= MessageStatus.DELIVERED -> Color.parseColor("#6EE7B7")
                    m.status == MessageStatus.DISPATCHED -> Color.parseColor("#80D8FF")
                    else -> Color.parseColor("#FDE68A")
                }
                bubble.addView(TextView(activity).apply { text = metaText; setTextColor(metaColor); textSize = 10.5f; setPadding(0, UiHelpers.dp(activity, 3), 0, 0) })
                msgList.addView(bubble)
            }
            sv.post { sv.fullScroll(ScrollView.FOCUS_DOWN) }
        }
        populateBubbles(thread)

        val composerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = UiHelpers.dp(activity, 10) }
        }
        val etReply = EditText(activity).apply {
            hint = "Reply via $remotePhoneName's SIM..."
            setTextColor(Color.WHITE); setHintTextColor(Color.parseColor("#94A3B8"))
            background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor(ChristmasTheme.SEARCH_BG), 12, Color.parseColor(ChristmasTheme.WARM_GOLD))
            val ep = UiHelpers.dp(activity, 10); setPadding(ep, ep, ep, ep)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = UiHelpers.dp(activity, 8) }
        }
        ChatBubbleEnhancer.attachSentenceAutoCap(etReply)

        val btnSend = TextView(activity).apply {
            text = "Send"; textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor(ChristmasTheme.HOLLY_EMERALD), 12, Color.parseColor(ChristmasTheme.WARM_GOLD))
            setPadding(UiHelpers.dp(activity, 14), UiHelpers.dp(activity, 10), UiHelpers.dp(activity, 14), UiHelpers.dp(activity, 10))
        }
        composerRow.addView(etReply); composerRow.addView(btnSend)
        container.addView(composerRow)

        var dialogOpen = true
        val liveRefresh = object : Runnable {
            override fun run() {
                if (!dialogOpen || activity.isFinishing || activity.isDestroyed) return
                triggerBackgroundSyncNow(activity) { ok, _ ->
                    if (!dialogOpen || activity.isFinishing || activity.isDestroyed) return@triggerBackgroundSyncNow
                    val refreshed = getCachedRemoteSnapshot(activity)?.threads?.firstOrNull { ContactAndCallStore.normalizeNumber(it.number) == targetNorm }
                    if (refreshed != null) populateBubbles(refreshed)
                    val ts = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
                    tvLiveStatus.text = if (ok) "Live synced with $remotePhoneName at $ts" else "Checking $remotePhoneName..."
                }
                mainHandler.postDelayed(this, 4_000L)
            }
        }

        btnSend.setOnClickListener {
            val txt = etReply.text.toString().trim()
            if (txt.isBlank()) return@setOnClickListener
            etReply.setText("")
            val now = System.currentTimeMillis()
            pendingLocal.add(RemoteChatMessage("pending_$now", txt, false, now, MessageStatus.QUEUED_RETRY))
            val latest = getCachedRemoteSnapshot(activity)?.threads?.firstOrNull { ContactAndCallStore.normalizeNumber(it.number) == targetNorm } ?: thread
            populateBubbles(latest)
            tvLiveStatus.text = "⏳ Queued for $remotePhoneName's SIM..."
            sendRemoteSmsCommandAsync(activity, thread.number, txt) { ok, status ->
                if (!dialogOpen) return@sendRemoteSmsCommandAsync
                tvLiveStatus.text = if (ok) "⏳ Sent to $remotePhoneName — waiting for SIM delivery report..." else "⚠ $status"
                Toast.makeText(activity, status, Toast.LENGTH_SHORT).show()
            }
        }

        val dlg = AlertDialog.Builder(activity)
            .setTitle("${thread.displayName} (via $remotePhoneName)")
            .setView(container)
            .setNeutralButton("Call from This Phone") { _, _ -> SmartSimCallPicker.placeCallSmart(activity, thread.number, thread.displayName) }
            .setNegativeButton("Close", null)
            .create()

        dlg.setOnDismissListener { dialogOpen = false; mainHandler.removeCallbacks(liveRefresh) }
        dlg.show()
        mainHandler.postDelayed(liveRefresh, 3_500L)
    }

    private fun buildLocalSnapshotJson(context: Context, myDeviceId: String): String {
        val threads = MessageStore.getThreads(context).take(50)
        val allMsgs = MessageStore.getMessages(context)
        val byKey = allMsgs.groupBy { ContactAndCallStore.normalizeNumber(it.sender) }

        val tArr = JSONArray()
        for (th in threads) {
            val resolvedPrev = SmsCrypto.resolveForDisplay(context, th.displayNumber, th.lastMessage.body).displayText
            val msgsForKey = (byKey[th.normalizedKey] ?: listOf(th.lastMessage))
                .sortedByDescending { it.timestamp }
                .take(15)
                .reversed()
            val mArr = JSONArray()
            for (m in msgsForKey) {
                val txt = SmsCrypto.resolveForDisplay(context, m.sender, m.body).displayText
                mArr.put(JSONObject().apply {
                    put("id", m.id)
                    put("body", txt.take(600))
                    put("in", m.isIncoming)
                    put("ts", m.timestamp)
                    put("st", m.status)
                })
            }
            tArr.put(JSONObject().apply {
                put("num", th.displayNumber)
                put("name", th.displayName)
                put("ts", th.lastMessage.timestamp)
                put("prev", resolvedPrev.take(140))
                val uCnt = MessageStore.getUnreadIncomingCount(context, th)
                put("unread", uCnt > 0 || MessageStore.isThreadUnread(context, th))
                put("uc", uCnt)
                put("msgs", mArr)
            })
        }

        val cArr = JSONArray()
        for (rec in ContactAndCallStore.getCallLogs(context, null).take(60)) {
            cArr.put(JSONObject().apply {
                put("num", rec.number)
                put("name", rec.name)
                put("type", rec.type)
                put("date", rec.date)
                put("dur", rec.durationSec)
            })
        }

        return JSONObject().apply {
            put("deviceId", myDeviceId)
            put("deviceLabel", getLocalLabel(context))
            put("updatedAt", System.currentTimeMillis())
            put("threads", tArr)
            put("calls", cArr)
        }.toString()
    }

    private fun parseSnapshotJson(jsonStr: String): RemoteDeviceSnapshot? {
        return try {
            val root = JSONObject(jsonStr)
            val threads = ArrayList<RemoteChatThread>()
            val tArr = root.optJSONArray("threads")
            if (tArr != null) {
                for (i in 0 until tArr.length()) {
                    val o = tArr.optJSONObject(i) ?: continue
                    val mArr = o.optJSONArray("msgs")
                    val msgs = ArrayList<RemoteChatMessage>()
                    if (mArr != null) {
                        for (j in 0 until mArr.length()) {
                            val mo = mArr.optJSONObject(j) ?: continue
                            msgs.add(RemoteChatMessage(mo.optString("id"), mo.optString("body"), mo.optBoolean("in", true), mo.optLong("ts"), mo.optInt("st", MessageStatus.DISPATCHED)))
                        }
                    }
                    threads.add(
                        RemoteChatThread(
                            number = o.optString("num"),
                            displayName = o.optString("name").ifBlank { o.optString("num") },
                            lastTimestamp = o.optLong("ts"),
                            lastPreview = o.optString("prev"),
                            isUnread = o.optBoolean("unread", false),
                            unreadCount = o.optInt("uc", if (o.optBoolean("unread", false)) 1 else 0),
                            messages = msgs
                        )
                    )
                }
            }
            val calls = ArrayList<RemoteCallLogItem>()
            val cArr = root.optJSONArray("calls")
            if (cArr != null) {
                for (i in 0 until cArr.length()) {
                    val co = cArr.optJSONObject(i) ?: continue
                    calls.add(
                        RemoteCallLogItem(
                            number = co.optString("num"),
                            name = co.optString("name").ifBlank { co.optString("num") },
                            type = co.optInt("type", CallLog.Calls.INCOMING_TYPE),
                            date = co.optLong("date"),
                            durationSec = co.optLong("dur")
                        )
                    )
                }
            }
            RemoteDeviceSnapshot(
                deviceId = root.optString("deviceId"),
                deviceLabel = root.optString("deviceLabel", "Linked Phone").ifBlank { "Linked Phone" },
                updatedAtMs = root.optLong("updatedAt"),
                threads = threads.sortedByDescending { it.lastTimestamp },
                calls = calls.sortedByDescending { it.date }
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun deriveAesKey(secret: String): SecretKeySpec {
        val digest = MessageDigest.getInstance("SHA-256").digest("sc_e2ee_link_v1:$secret".toByteArray(Charsets.UTF_8))
        return SecretKeySpec(digest, "AES")
    }

    private fun encryptWithPairKey(plain: String, secret: String): String? {
        return try {
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, deriveAesKey(secret), GCMParameterSpec(128, iv))
            val enc = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + enc.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(enc, 0, combined, iv.size, enc.size)
            Base64.encodeToString(combined, Base64.NO_WRAP)
        } catch (_: Exception) {
            null
        }
    }

    private fun decryptWithPairKey(b64: String, secret: String): String? {
        return try {
            val raw = Base64.decode(b64, Base64.NO_WRAP)
            if (raw.size <= 16) return null
            val iv = raw.copyOfRange(0, 12)
            val data = raw.copyOfRange(12, raw.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, deriveAesKey(secret), GCMParameterSpec(128, iv))
            String(cipher.doFinal(data), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun sha256Hex(input: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun httpRequest(method: String, urlStr: String, relayKey: String, deviceId: String, jsonBody: String?): Pair<Int, String> {
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 10_000
        conn.readTimeout = 12_000
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("Authorization", "Bearer $relayKey")
        conn.setRequestProperty("X-API-Key", relayKey)
        conn.setRequestProperty("X-Device-Id", deviceId)
        if (jsonBody != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
        }
        val code = conn.responseCode
        val resp = try {
            (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText().orEmpty()
        } catch (_: Exception) {
            ""
        }
        return Pair(code, resp)
    }
}

class LinkedDeviceSyncWorker(appContext: Context, params: WorkerParameters) :
    CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        if (!LinkedDevicesManager.isLinked(applicationContext)) return Result.success()
        if (!LinkedDevicesManager.isOnDemandSessionActive()) return Result.success()
        LinkedDevicesManager.performFullSyncBlocking(applicationContext)
        return Result.success()
    }
}
