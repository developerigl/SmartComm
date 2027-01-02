package com.smartcomm.app

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.ContactsContract
import android.provider.Telephony
import android.widget.Toast
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * SmartComm v2.7.6 Notification Shade Enhancer:
 *  1. Collapsed Notification: Displays ONLY SmartComm icon, circular contact avatar/photo,
 *     sender Name, and unread count ("1 new message" / "6 new messages") — zero message preview
 *     text while collapsed, compact across all phone screen sizes.
 *  2. Expanded Notification: Pulling down expands the full chronological thread of ONLY unread
 *     incoming messages from that sender, with Reply, Mark as Read, and 1-tap Copy <OTP>.
 *  3. Once read or marked read, the next incoming message resets cleanly to "1 new message".
 */
object SmartNotifEnhancer {

    const val ACTION_MARK_AS_READ = "com.smartcomm.app.ACTION_MARK_AS_READ"
    const val ACTION_COPY_OTP = "com.smartcomm.app.ACTION_COPY_OTP"
    const val EXTRA_NUMBER = "extra_number"
    const val EXTRA_NOTIF_ID = "extra_notif_id"
    const val EXTRA_NOTIF_TAG = "extra_notif_tag"
    const val EXTRA_OTP_CODE = "extra_otp_code"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val otpContextRegex = Regex(
        """\b(otp|code|pin|passcode|verify|verification|token|security|auth|confirm|login|m-pesa|mpesa|tigopesa|airtel|halopesa|nmb|crdb)\b""",
        RegexOption.IGNORE_CASE
    )
    private val otpDigitsRegex = Regex("""(?<!\d)(\d{4,8})(?!\d)""")

    fun extractOtpCode(body: String): String? {
        if (body.length > 600) return null
        if (!otpContextRegex.containsMatchIn(body)) return null
        for (m in otpDigitsRegex.findAll(body)) {
            val digits = m.groupValues[1]
            if (digits.length == 4 && digits.startsWith("20")) continue
            return digits
        }
        return null
    }

    fun onIncomingMessageSaved(context: Context, msg: ChatMessage) {
        if (!msg.isIncoming) return
        val appCtx = context.applicationContext
        val number = msg.sender
        if (MessageStore.isNumberBlocked(appCtx, number)) return

        val alertMode = try {
            MessageNotifications.getAlertMode(appCtx, number)
        } catch (_: Exception) {
            MessageNotifications.ALERT_NORMAL
        }

        if (alertMode != MessageNotifications.ALERT_MUTE) {
            wakeScreenBrieflyIfAllowed(appCtx)
        }

        val otpCode = extractOtpCode(msg.body)
        mainHandler.postDelayed({ upgradeActiveSmsNotifications(appCtx, number, otpCode) }, 140L)
        mainHandler.postDelayed({ upgradeActiveSmsNotifications(appCtx, number, otpCode) }, 520L)
    }

    private fun wakeScreenBrieflyIfAllowed(context: Context) {
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (am?.ringerMode == AudioManager.RINGER_MODE_SILENT) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            if (nm != null && nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL) {
                return
            }
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            if (pm.isInteractive) return
            @Suppress("DEPRECATION")
            val wl = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "SmartComm:SmsWake"
            )
            wl.setReferenceCounted(false)
            wl.acquire(3500L)
        } catch (_: Exception) {
        }
    }

    private fun loadContactCircularAvatar(context: Context, number: String, displayName: String): Bitmap {
        val sizePx = 128
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
            try {
                val lookupUri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
                context.contentResolver.query(lookupUri, arrayOf(ContactsContract.PhoneLookup.CONTACT_ID), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val contactId = c.getLong(0)
                        val contactUri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, contactId)
                        ContactsContract.Contacts.openContactPhotoInputStream(context.contentResolver, contactUri, false)?.use { ins ->
                            val raw = BitmapFactory.decodeStream(ins)
                            if (raw != null) {
                                val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
                                val canvas = Canvas(out)
                                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                                canvas.drawCircle(sizePx / 2f, sizePx / 2f, sizePx / 2f, paint)
                                paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
                                val scaled = Bitmap.createScaledBitmap(raw, sizePx, sizePx, true)
                                canvas.drawBitmap(scaled, 0f, 0f, paint)
                                if (scaled !== raw) scaled.recycle()
                                raw.recycle()
                                return out
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = UiHelpers.avatarColorFor(displayName) }
        canvas.drawCircle(sizePx / 2f, sizePx / 2f, sizePx / 2f, bgPaint)
        val initial = UiHelpers.initialFor(displayName)
        val txtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 54f
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        val bounds = Rect()
        txtPaint.getTextBounds(initial, 0, initial.length, bounds)
        canvas.drawText(initial, sizePx / 2f, sizePx / 2f - bounds.exactCenterY(), txtPaint)
        return bmp
    }

    private fun formatMessageTextForNotif(context: Context, number: String, rawBody: String): String {
        val resolved = try {
            SmsCrypto.resolveForDisplay(context, number, rawBody).displayText
        } catch (_: Exception) {
            rawBody
        }
        val parsed = try {
            MediaRelayHelper.parsePayload(resolved)
        } catch (_: Exception) {
            null
        }
        return if (parsed != null) {
            val tag = when (parsed.type) {
                "image" -> "📷 Photo"
                "video" -> "🎥 Video"
                "audio" -> "🎤 Voice note"
                else -> "📎 Attachment"
            }
            if (parsed.caption.isNotBlank()) "$tag: ${parsed.caption}" else tag
        } else {
            resolved.replace("\r", "").trim()
        }
    }

    private fun upgradeActiveSmsNotifications(context: Context, fallbackNumber: String, otpCode: String?) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val active = nm.activeNotifications ?: return
            val resolvedFallbackName = ContactAndCallStore.resolveContactName(context, fallbackNumber)
            val normFallback = ContactAndCallStore.normalizeNumber(fallbackNumber)
            val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

            for (sbn in active) {
                val notif = sbn.notification ?: continue
                if ((notif.flags and Notification.FLAG_ONGOING_EVENT) != 0) continue
                val existingActions = notif.actions ?: emptyArray()
                val hasReply = existingActions.any { act ->
                    val t = act.title?.toString().orEmpty()
                    t.contains("Reply", ignoreCase = true) || (act.remoteInputs?.isNotEmpty() == true)
                }
                if (!hasReply) continue

                val titleStr = notif.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
                val targetNumber = when {
                    titleStr.equals(resolvedFallbackName, ignoreCase = true) ||
                        titleStr.contains(fallbackNumber) ||
                        ContactAndCallStore.normalizeNumber(titleStr) == normFallback -> fallbackNumber
                    else -> {
                        val digitMatch = SmartDialpadSheet.extractDialableNumber(titleStr)
                        if (digitMatch.count { it.isDigit() } >= 6) digitMatch else fallbackNumber
                    }
                }

                // Strictly gather ONLY unread incoming messages for THIS sender
                val unreadMsgs = MessageStore.getUnreadIncomingMessages(context, targetNumber)
                if (unreadMsgs.isEmpty()) continue

                val displayName = ContactAndCallStore.resolveContactName(context, targetNumber)
                    .takeIf { it.isNotBlank() && it != "Unknown" } ?: targetNumber
                val count = unreadMsgs.size
                val countLabel = if (count == 1) "1 new message" else "$count new messages"

                val expandedLines = unreadMsgs.takeLast(12).map { m ->
                    val clean = formatMessageTextForNotif(context, targetNumber, m.body)
                    val ts = timeFmt.format(Date(m.timestamp))
                    if (count == 1) clean else "$ts • $clean"
                }
                val expandedThreadText = expandedLines.joinToString("\n")

                val builder = Notification.Builder.recoverBuilder(context, notif)
                builder.setOnlyAlertOnce(true)
                // COLLAPSED VIEW: Name + circular photo + unread count ONLY (zero body text!)
                builder.setContentTitle(displayName)
                builder.setContentText(countLabel)
                builder.setSubText(null)
                builder.setNumber(count)
                builder.setLargeIcon(loadContactCircularAvatar(context, targetNumber, displayName))

                // EXPANDED VIEW: Full chronological unread thread for this sender
                builder.setStyle(
                    Notification.BigTextStyle()
                        .setBigContentTitle("$displayName • $countLabel")
                        .bigText(expandedThreadText)
                        .setSummaryText(countLabel)
                )

                val alreadyHasMarkRead = existingActions.any { act ->
                    act.title?.toString().orEmpty().contains("Mark as Read", ignoreCase = true)
                }
                if (!alreadyHasMarkRead) {
                    val markIntent = Intent(context, SmartNotifActionReceiver::class.java).apply {
                        action = ACTION_MARK_AS_READ
                        putExtra(EXTRA_NUMBER, targetNumber)
                        putExtra(EXTRA_NOTIF_ID, sbn.id)
                        putExtra(EXTRA_NOTIF_TAG, sbn.tag)
                    }
                    val markPi = PendingIntent.getBroadcast(
                        context,
                        (sbn.id * 31) xor 0x3A11,
                        markIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    val markActionBuilder = Notification.Action.Builder(null as Icon?, "Mark as Read", markPi)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        markActionBuilder.setSemanticAction(Notification.Action.SEMANTIC_ACTION_MARK_AS_READ)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        markActionBuilder.setContextual(false)
                    }
                    builder.addAction(markActionBuilder.build())
                }

                val latestUnreadBody = unreadMsgs.lastOrNull()?.body.orEmpty()
                val detectedOtp = otpCode ?: extractOtpCode(latestUnreadBody)
                val alreadyHasCopy = existingActions.any {
                    it.title?.toString().orEmpty().startsWith("Copy ", ignoreCase = true)
                }
                if (!detectedOtp.isNullOrBlank() && !alreadyHasCopy) {
                    val otpIntent = Intent(context, SmartNotifActionReceiver::class.java).apply {
                        action = ACTION_COPY_OTP
                        putExtra(EXTRA_OTP_CODE, detectedOtp)
                        putExtra(EXTRA_NUMBER, targetNumber)
                        putExtra(EXTRA_NOTIF_ID, sbn.id)
                        putExtra(EXTRA_NOTIF_TAG, sbn.tag)
                    }
                    val otpPi = PendingIntent.getBroadcast(
                        context,
                        (sbn.id * 37) xor 0x5B22,
                        otpIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    val copyActionBuilder = Notification.Action.Builder(null as Icon?, "Copy $detectedOtp", otpPi)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        copyActionBuilder.setContextual(false)
                    }
                    builder.addAction(copyActionBuilder.build())
                }

                nm.notify(sbn.tag, sbn.id, builder.build())
            }
        } catch (_: Exception) {
        }
    }
}

class SmartNotifActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val number = intent.getStringExtra(SmartNotifEnhancer.EXTRA_NUMBER).orEmpty()
        val notifId = intent.getIntExtra(SmartNotifEnhancer.EXTRA_NOTIF_ID, -1)
        val notifTag = intent.getStringExtra(SmartNotifEnhancer.EXTRA_NOTIF_TAG)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

        when (action) {
            SmartNotifEnhancer.ACTION_MARK_AS_READ -> {
                if (number.isNotBlank()) {
                    MessageStore.markThreadRead(context, number)
                    try { MessageNotifications.cancelForContact(context, number) } catch (_: Exception) {}
                    markSystemSmsReadIfDefault(context, number)
                }
                if (notifId != -1) {
                    try { if (notifTag != null) nm?.cancel(notifTag, notifId) else nm?.cancel(notifId) } catch (_: Exception) {}
                }
                SmartRouter.notifyUi(context)
            }
            SmartNotifEnhancer.ACTION_COPY_OTP -> {
                val otp = intent.getStringExtra(SmartNotifEnhancer.EXTRA_OTP_CODE).orEmpty()
                if (otp.isNotBlank()) {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("Verification Code", otp))
                    Toast.makeText(context.applicationContext, "Copied code: $otp", Toast.LENGTH_SHORT).show()
                }
                if (number.isNotBlank()) {
                    MessageStore.markThreadRead(context, number)
                    try { MessageNotifications.cancelForContact(context, number) } catch (_: Exception) {}
                    markSystemSmsReadIfDefault(context, number)
                }
                if (notifId != -1) {
                    try { if (notifTag != null) nm?.cancel(notifTag, notifId) else nm?.cancel(notifId) } catch (_: Exception) {}
                }
                SmartRouter.notifyUi(context)
            }
        }
    }

    private fun markSystemSmsReadIfDefault(context: Context, number: String) {
        if (!DeviceSetupGuard.isDefaultSmsApp(context)) return
        val appCtx = context.applicationContext
        val normTarget = ContactAndCallStore.normalizeNumber(number)
        Thread {
            try {
                val cv = ContentValues().apply {
                    put(Telephony.Sms.READ, 1)
                    put(Telephony.Sms.SEEN, 1)
                }
                appCtx.contentResolver.update(
                    Telephony.Sms.Inbox.CONTENT_URI,
                    cv,
                    "${Telephony.Sms.READ} = 0 AND ${Telephony.Sms.ADDRESS} LIKE ?",
                    arrayOf("%${normTarget.takeLast(9)}")
                )
            } catch (_: Exception) {
            }
        }.start()
    }
}
