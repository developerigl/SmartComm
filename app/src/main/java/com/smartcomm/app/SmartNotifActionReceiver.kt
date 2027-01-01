package com.smartcomm.app

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Telephony
import android.widget.Toast

/**
 * Enhances SmartComm status bar notifications & lock-screen visibility universally across all OEMs:
 *  1. Appends a "Mark as Read" action right next to "Reply" in the expanded notification shade.
 *  2. Appends a 1-tap "Copy <OTP>" action whenever the SMS contains a 4-8 digit verification code.
 *  3. Pulses a brief 3.5-second screen wake lock on incoming non-muted SMS (respecting Silent/DND).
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
        mainHandler.postDelayed({ upgradeActiveSmsNotifications(appCtx, number, otpCode) }, 180L)
        mainHandler.postDelayed({ upgradeActiveSmsNotifications(appCtx, number, otpCode) }, 650L)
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

    private fun upgradeActiveSmsNotifications(context: Context, fallbackNumber: String, otpCode: String?) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val active = nm.activeNotifications ?: return
            val resolvedFallbackName = ContactAndCallStore.resolveContactName(context, fallbackNumber)

            for (sbn in active) {
                val notif = sbn.notification ?: continue
                if ((notif.flags and Notification.FLAG_ONGOING_EVENT) != 0) continue
                val existingActions = notif.actions ?: emptyArray()
                val hasReply = existingActions.any { act ->
                    val t = act.title?.toString().orEmpty()
                    t.contains("Reply", ignoreCase = true) || (act.remoteInputs?.isNotEmpty() == true)
                }
                val alreadyHasMarkRead = existingActions.any { act ->
                    act.title?.toString().orEmpty().contains("Mark as Read", ignoreCase = true)
                }
                if (!hasReply || alreadyHasMarkRead) continue

                val titleStr = notif.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
                val textStr = notif.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
                val targetNumber = when {
                    titleStr.equals(resolvedFallbackName, ignoreCase = true) || titleStr.contains(fallbackNumber) -> fallbackNumber
                    else -> {
                        val digitMatch = SmartDialpadSheet.extractDialableNumber(titleStr)
                        if (digitMatch.count { it.isDigit() } >= 6) digitMatch else fallbackNumber
                    }
                }

                val builder = Notification.Builder.recoverBuilder(context, notif)
                builder.setOnlyAlertOnce(true)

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
                    markActionBuilder.setShowsUserInterface(false)
                    markActionBuilder.setContextual(false)
                }
                builder.addAction(markActionBuilder.build())

                val detectedOtp = otpCode ?: extractOtpCode(textStr)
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
                        copyActionBuilder.setShowsUserInterface(false)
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
