package com.smartcomm.app

import android.app.ActivityOptions
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import android.telecom.VideoProfile
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import java.util.concurrent.CopyOnWriteArrayList

data class ConferenceParticipant(
    val call: Call,
    val name: String,
    val number: String
)

class SmartInCallService : InCallService() {

    companion object {
        private const val CHANNEL_ONGOING_SHADE = "smartcomm_ongoing_shade_v4"
        private const val CHANNEL_INCOMING_CALL = "smartcomm_incoming_call_v4"
        private const val NOTIF_ID = 9901

        const val ACTION_NOTIF_ANSWER = "com.smartcomm.app.CALL_ACTION_ANSWER"
        const val ACTION_NOTIF_DECLINE = "com.smartcomm.app.CALL_ACTION_DECLINE"
        const val ACTION_NOTIF_SPEAKER = "com.smartcomm.app.CALL_ACTION_SPEAKER"
        const val ACTION_NOTIF_MUTE = "com.smartcomm.app.CALL_ACTION_MUTE"
        const val ACTION_NOTIF_END = "com.smartcomm.app.CALL_ACTION_END"

        @Volatile
        var isInCallUiVisible: Boolean = false

        fun onCallUiVisibilityChanged(context: Context, visible: Boolean) {
            isInCallUiVisible = visible
            val svc = instance
            if (visible) {
                // Immediately clear any wake notification or lock-screen overlay the instant InCallActivity is visible
                CallerIdOverlayHelper.dismiss(context.applicationContext)
                if (svc != null) {
                    svc.cancelCallNotification()
                } else {
                    try {
                        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                        nm.cancel(NOTIF_ID)
                    } catch (_: Exception) {
                    }
                }
            } else {
                // User minimized / exited the call screen while still on a call -> quietly place controls in notification shade
                svc?.updateCallNotification()
            }
        }
        private val mainHandler = Handler(Looper.getMainLooper())

        @Volatile
        var instance: SmartInCallService? = null

        val activeCalls = CopyOnWriteArrayList<Call>()

        @Volatile
        var currentAudioState: CallAudioState? = null

        var onCallUpdated: (() -> Unit)? = null

        val activeCall: Call?
            get() = getPrimaryCall()

        fun getCallState(call: Call?): Int {
            if (call == null) return Call.STATE_DISCONNECTED
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                call.details.state
            } else {
                @Suppress("DEPRECATION")
                call.state
            }
        }

        fun getTopLevelCalls(): List<Call> =
            activeCalls.filter { it.parent == null && getCallState(it) != Call.STATE_DISCONNECTED }

        fun getPrimaryCall(): Call? {
            val top = getTopLevelCalls()
            if (top.isEmpty()) return null
            return top.firstOrNull { getCallState(it) == Call.STATE_ACTIVE }
                ?: top.firstOrNull { getCallState(it) == Call.STATE_DIALING || getCallState(it) == Call.STATE_CONNECTING }
                ?: top.firstOrNull { getCallState(it) == Call.STATE_RINGING }
                ?: top.firstOrNull { getCallState(it) == Call.STATE_HOLDING }
                ?: top.firstOrNull()
        }

        fun getRingingWaitingCall(): Call? {
            val top = getTopLevelCalls()
            val primary = getPrimaryCall()
            return top.firstOrNull { it !== primary && getCallState(it) == Call.STATE_RINGING }
        }

        fun getSecondaryHeldCall(): Call? {
            val top = getTopLevelCalls()
            val primary = getPrimaryCall()
            return top.firstOrNull { it !== primary && getCallState(it) != Call.STATE_RINGING }
        }

        fun isConferenceCall(call: Call?): Boolean {
            if (call == null) return false
            return call.details?.hasProperty(Call.Details.PROPERTY_CONFERENCE) == true ||
                call.children.isNotEmpty()
        }

        fun getConferenceParticipants(context: Context, call: Call?): List<ConferenceParticipant> {
            if (call == null) return emptyList()
            return call.children.map { child ->
                val num = child.details?.handle?.schemeSpecificPart.orEmpty().ifBlank { "Participant" }
                val name = if (num != "Participant") ContactAndCallStore.resolveContactName(context, num) else "Participant"
                ConferenceParticipant(child, name, num)
            }
        }

        fun answerCall(call: Call? = getPrimaryCall()) {
            call?.answer(VideoProfile.STATE_AUDIO_ONLY)
        }

        fun answerWaitingCall() {
            val waiting = getRingingWaitingCall() ?: return
            val primary = getPrimaryCall()
            if (primary != null && getCallState(primary) == Call.STATE_ACTIVE) {
                try {
                    primary.hold()
                } catch (_: Exception) {
                }
            }
            waiting.answer(VideoProfile.STATE_AUDIO_ONLY)
        }

        fun declineOrHangup(call: Call? = getPrimaryCall()) {
            val target = call ?: return
            if (getCallState(target) == Call.STATE_RINGING) {
                target.reject(false, null)
            } else {
                target.disconnect()
            }
        }

        fun declineWithSms(context: Context, call: Call?, message: String) {
            val target = call ?: return
            val number = target.details?.handle?.schemeSpecificPart?.trim().orEmpty()
            try {
                if (getCallState(target) == Call.STATE_RINGING) {
                    target.reject(false, null)
                } else {
                    target.disconnect()
                }
            } catch (_: Exception) {
            }
            if (number.isNotBlank() && message.isNotBlank()) {
                SmartRouter.sendMessage(context.applicationContext, number, message, null, null)
                Toast.makeText(context, "Call declined • SMS sent", Toast.LENGTH_SHORT).show()
            }
        }

        fun toggleHold(): Boolean {
            val call = getPrimaryCall() ?: return false
            val state = getCallState(call)
            return if (state == Call.STATE_HOLDING) {
                call.unhold()
                false
            } else if (state == Call.STATE_ACTIVE) {
                call.hold()
                true
            } else {
                false
            }
        }

        fun swapCalls() {
            val secondary = getSecondaryHeldCall() ?: return
            val secState = getCallState(secondary)
            if (secState == Call.STATE_HOLDING) {
                secondary.unhold()
            } else {
                getPrimaryCall()?.hold()
            }
        }

        fun canMergeCalls(): Boolean {
            val top = getTopLevelCalls()
            if (top.size < 2) {
                val primary = getPrimaryCall() ?: return false
                val caps = primary.details?.callCapabilities ?: 0
                return (caps and Call.Details.CAPABILITY_MERGE_CONFERENCE) != 0
            }
            val primary = getPrimaryCall() ?: return false
            val secondary = getSecondaryHeldCall() ?: return false
            val s1 = getCallState(primary)
            val s2 = getCallState(secondary)
            val bothConnected = (s1 == Call.STATE_ACTIVE || s1 == Call.STATE_HOLDING) &&
                (s2 == Call.STATE_ACTIVE || s2 == Call.STATE_HOLDING)
            if (!bothConnected) return false
            val caps = primary.details?.callCapabilities ?: 0
            return primary.conferenceableCalls.isNotEmpty() ||
                secondary.conferenceableCalls.isNotEmpty() ||
                (caps and Call.Details.CAPABILITY_MERGE_CONFERENCE) != 0 ||
                bothConnected
        }

        fun mergeCalls(context: Context): Boolean {
            val primary = getPrimaryCall() ?: return false
            val secondary = getSecondaryHeldCall()

            try {
                val caps = primary.details?.callCapabilities ?: 0
                if ((caps and Call.Details.CAPABILITY_MERGE_CONFERENCE) != 0) {
                    primary.mergeConference()
                    Toast.makeText(context, "Merging into Group Call...", Toast.LENGTH_SHORT).show()
                    return true
                }

                val target = primary.conferenceableCalls.firstOrNull() ?: secondary
                if (target != null) {
                    primary.conference(target)
                    Toast.makeText(context, "Merging into Group Call...", Toast.LENGTH_SHORT).show()
                    return true
                }
            } catch (_: Exception) {
            }

            Toast.makeText(
                context,
                "Your mobile carrier or SIM does not allow merging these calls",
                Toast.LENGTH_LONG
            ).show()
            return false
        }

        fun splitParticipantFromConference(childCall: Call) {
            try {
                childCall.splitFromConference()
            } catch (_: Exception) {
            }
        }

        fun disconnectParticipant(childCall: Call) {
            try {
                childCall.disconnect()
            } catch (_: Exception) {
            }
        }

        fun playDtmf(digit: Char) {
            val call = getPrimaryCall() ?: return
            try {
                call.playDtmfTone(digit)
                mainHandler.postDelayed({
                    try {
                        call.stopDtmfTone()
                    } catch (_: Exception) {
                    }
                }, 220L)
            } catch (_: Exception) {
            }
        }

        fun isMuted(): Boolean {
            val audio = currentAudioState ?: run {
                @Suppress("DEPRECATION")
                instance?.callAudioState
            }
            return audio?.isMuted ?: false
        }

        fun toggleMute(): Boolean {
            val svc = instance ?: return false
            val nextMuted = !isMuted()
            svc.setMuted(nextMuted)
            return nextMuted
        }

        fun getAudioRoute(): Int {
            val audio = currentAudioState ?: run {
                @Suppress("DEPRECATION")
                instance?.callAudioState
            }
            return audio?.route ?: CallAudioState.ROUTE_EARPIECE
        }

        fun getSupportedAudioRoutes(): Int {
            val audio = currentAudioState ?: run {
                @Suppress("DEPRECATION")
                instance?.callAudioState
            }
            return audio?.supportedRouteMask ?: (CallAudioState.ROUTE_EARPIECE or CallAudioState.ROUTE_SPEAKER)
        }

        fun isBluetoothAvailable(): Boolean =
            (getSupportedAudioRoutes() and CallAudioState.ROUTE_BLUETOOTH) != 0

        fun isWiredHeadsetAvailable(): Boolean =
            (getSupportedAudioRoutes() and CallAudioState.ROUTE_WIRED_HEADSET) != 0

        fun getActiveBluetoothName(): String {
            return try {
                val audio = currentAudioState ?: run {
                    @Suppress("DEPRECATION")
                    instance?.callAudioState
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    @Suppress("DEPRECATION")
                    audio?.activeBluetoothDevice?.name?.takeIf { it.isNotBlank() } ?: "Bluetooth"
                } else {
                    "Bluetooth"
                }
            } catch (_: SecurityException) {
                "Bluetooth"
            } catch (_: Exception) {
                "Bluetooth"
            }
        }

        fun setAudioRouteExplicit(route: Int) {
            val svc = instance ?: return
            try {
                @Suppress("DEPRECATION")
                svc.setAudioRoute(route)
            } catch (_: Exception) {
            }
        }

        fun toggleSpeaker(): Boolean {
            val isSpeaker = getAudioRoute() == CallAudioState.ROUTE_SPEAKER
            val fallback = if (isWiredHeadsetAvailable()) {
                CallAudioState.ROUTE_WIRED_HEADSET
            } else {
                CallAudioState.ROUTE_EARPIECE
            }
            setAudioRouteExplicit(if (isSpeaker) fallback else CallAudioState.ROUTE_SPEAKER)
            return !isSpeaker
        }
    }

    private val callCallback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            if (state == Call.STATE_ACTIVE) {
                CallerIdOverlayHelper.dismiss(applicationContext)
                PrivilegedCallRecorder.onCallBecameActive(applicationContext, call)
            } else if (state == Call.STATE_DISCONNECTED) {
                CallerIdOverlayHelper.dismiss(applicationContext)
                PrivilegedCallRecorder.stopActiveRecording(applicationContext)
            }
            updateCallNotification()
            onCallUpdated?.invoke()
        }

        override fun onDetailsChanged(call: Call, details: Call.Details) {
            updateCallNotification()
            onCallUpdated?.invoke()
        }

        override fun onChildrenChanged(call: Call, children: MutableList<Call>) {
            updateCallNotification()
            onCallUpdated?.invoke()
        }

        override fun onConferenceableCallsChanged(call: Call, conferenceableCalls: MutableList<Call>) {
            onCallUpdated?.invoke()
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onDestroy() {
        PrivilegedCallRecorder.stopActiveRecording(applicationContext)
        cancelCallNotification()
        CallerIdOverlayHelper.dismiss(applicationContext)
        activeCalls.clear()
        if (instance === this) instance = null
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onCallAudioStateChanged(audioState: CallAudioState?) {
        super.onCallAudioStateChanged(audioState)
        currentAudioState = audioState
        if (!isInCallUiVisible && getTopLevelCalls().isNotEmpty()) {
            updateCallNotification()
        }
        onCallUpdated?.invoke()
    }

    private fun buildInCallPendingIntent(): PendingIntent {
        val fullIntent = Intent(this, InCallActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val opts = ActivityOptions.makeBasic().apply {
                pendingIntentCreatorBackgroundActivityStartMode =
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
            }
            PendingIntent.getActivity(this, NOTIF_ID, fullIntent, flags, opts.toBundle())
        } else {
            PendingIntent.getActivity(this, NOTIF_ID, fullIntent, flags)
        }
    }

    private fun launchInCallUiSafely() {
        val uiIntent = Intent(this, InCallActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
        }
        try {
            startActivity(uiIntent)
        } catch (_: Exception) {
        }
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        if (!activeCalls.contains(call)) {
            activeCalls.add(call)
        }
        call.registerCallback(callCallback)

        val number = call.details?.handle?.schemeSpecificPart.orEmpty()
        val isRinging = getCallState(call) == Call.STATE_RINGING

        if (isRinging && number.isNotBlank()) {
            CallerIdOverlayHelper.lookupAndShowForIncoming(applicationContext, number)
        }

        if (isRinging) {
            wakeScreenBrieflyForIncomingCall()
        } else if (getCallState(call) == Call.STATE_ACTIVE) {
            PrivilegedCallRecorder.onCallBecameActive(applicationContext, call)
        }

        // 1. Always post urgent CallStyle + fullScreenIntent BEFORE attempting background startActivity
        //    so Android/MIUI guarantees the call is visible even if direct background activity start is blocked.
        //    The instant InCallActivity opens (onStart/onResume), isInCallUiVisible becomes true and clears it.
        updateCallNotification()

        // 2. Directly launch full-screen InCallActivity
        launchInCallUiSafely()

        // 3. 350ms deep-sleep/lock-screen watchdog: if Xiaomi/MIUI silently blocked InCallActivity,
        //    wake the screen again, retry Activity launch, keep CallStyle active, AND display the
        //    interactive Midnight Frost incoming call card directly over the lock screen!
        if (isRinging) {
            mainHandler.postDelayed({
                val primary = getPrimaryCall()
                if (primary != null && getCallState(primary) == Call.STATE_RINGING && !isInCallUiVisible) {
                    wakeScreenBrieflyForIncomingCall()
                    launchInCallUiSafely()
                    updateCallNotification()
                    val num = primary.details?.handle?.schemeSpecificPart.orEmpty()
                    val resolved = if (num.isNotBlank()) ContactAndCallStore.resolveContactName(applicationContext, num) else "Incoming Caller"
                    CallerIdOverlayHelper.showInteractiveIncomingOverlay(applicationContext, num, resolved)
                }
            }, 350L)
        }

        onCallUpdated?.invoke()
    }

    override fun onCallRemoved(call: Call) {
        super.onCallRemoved(call)
        call.unregisterCallback(callCallback)
        activeCalls.remove(call)
        if (getTopLevelCalls().isEmpty()) {
            PrivilegedCallRecorder.stopActiveRecording(applicationContext)
            cancelCallNotification()
            CallerIdOverlayHelper.dismiss(applicationContext)
        } else {
            updateCallNotification()
        }
        onCallUpdated?.invoke()
    }

    private fun actionBroadcastPending(action: String, reqCode: Int): PendingIntent {
        val i = Intent(this, CallNotificationActionReceiver::class.java).apply {
            this.action = action
        }
        return PendingIntent.getBroadcast(
            this,
            reqCode,
            i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun updateCallNotification() {
        val top = getTopLevelCalls()
        val primary = getPrimaryCall()
        if (top.isEmpty() || primary == null) {
            cancelCallNotification()
            return
        }

        // Rule 1: The moment InCallActivity is ACTUALLY visible on screen, keep zero notification banner on top!
        if (isInCallUiVisible) {
            cancelCallNotification()
            return
        }

        val state = getCallState(primary)
        val isRinging = state == Call.STATE_RINGING || getRingingWaitingCall() != null

        val isConf = isConferenceCall(primary)
        val number = primary.details?.handle?.schemeSpecificPart.orEmpty()
        val name = when {
            isConf -> "Group Call (${primary.children.size.coerceAtLeast(2)} participants)"
            number.isNotBlank() -> ContactAndCallStore.resolveContactName(this, number)
            else -> "Caller"
        }

        val fullPending = buildInCallPendingIntent()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        // Rule 2: Incoming ringing call while InCallActivity is NOT yet visible (locked OR unlocked!) ->
        // NEVER cancel it! Post a real CallStyle incoming-call notification with fullScreenIntent + Answer/Decline.
        // If fullScreenIntent wakes InCallActivity, InCallActivity.onStart() clears this immediately.
        // If Xiaomi/MIUI blocks background launch, the user still sees Caller + Answer/Decline/Tap-to-Open everywhere!
        if (isRinging) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val incomingCh = NotificationChannel(
                    CHANNEL_INCOMING_CALL,
                    "Incoming Calls",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    setBypassDnd(true)
                    enableVibration(false)
                    setSound(null, null)
                }
                nm.createNotificationChannel(incomingCh)
            }

            val callerPerson = Person.Builder()
                .setName(name)
                .setImportant(true)
                .build()

            val answerPending = actionBroadcastPending(ACTION_NOTIF_ANSWER, 9914)
            val declinePending = actionBroadcastPending(ACTION_NOTIF_DECLINE, 9915)

            val incomingNotif = NotificationCompat.Builder(this, CHANNEL_INCOMING_CALL)
                .setSmallIcon(android.R.drawable.sym_action_call)
                .setContentTitle(name)
                .setContentText(if (number.isNotBlank()) "Incoming call • $number" else "Incoming call")
                .setStyle(
                    NotificationCompat.CallStyle.forIncomingCall(
                        callerPerson,
                        declinePending,
                        answerPending
                    )
                )
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setAutoCancel(false)
                .setContentIntent(fullPending)
                .setFullScreenIntent(fullPending, true)
                .build()

            nm.notify(NOTIF_ID, incomingNotif)
            return
        }

        // Rule 3: User minimized / exited InCallActivity while on an active/dialing/held call ->
        // quietly park the caller in the notification shade (IMPORTANCE_LOW = NEVER pops up as a banner!)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val shadeCh = NotificationChannel(
                CHANNEL_ONGOING_SHADE,
                "Minimized Active Calls (Shade Only)",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                enableVibration(false)
                setSound(null, null)
            }
            nm.createNotificationChannel(shadeCh)
        }

        val subText = when {
            isConf -> "Tap to return • Group call"
            state == Call.STATE_HOLDING -> "On Hold • $number"
            state == Call.STATE_DIALING || state == Call.STATE_CONNECTING -> "Calling • $number"
            else -> "Tap to return to call • $number"
        }

        val speakerOn = getAudioRoute() == CallAudioState.ROUTE_SPEAKER
        val muted = isMuted()

        val builder = NotificationCompat.Builder(this, CHANNEL_ONGOING_SHADE)
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setContentTitle(name)
            .setContentText(subText)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSilent(true)
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(fullPending)
            .addAction(
                0,
                if (speakerOn) "Speaker ON" else "Speaker",
                actionBroadcastPending(ACTION_NOTIF_SPEAKER, 9911)
            )
            .addAction(
                0,
                if (muted) "Unmute" else "Mute",
                actionBroadcastPending(ACTION_NOTIF_MUTE, 9912)
            )
            .addAction(
                0,
                "End Call",
                actionBroadcastPending(ACTION_NOTIF_END, 9913)
            )

        val connectMs = primary.details?.connectTimeMillis ?: 0L
        if (state == Call.STATE_ACTIVE && connectMs > 0L) {
            builder.setWhen(connectMs).setUsesChronometer(true).setShowWhen(true)
        }

        nm.notify(NOTIF_ID, builder.build())
    }

    private fun wakeScreenBrieflyForIncomingCall() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            if (!pm.isInteractive) {
                @Suppress("DEPRECATION")
                val wl = pm.newWakeLock(
                    PowerManager.FULL_WAKE_LOCK or
                        PowerManager.ACQUIRE_CAUSES_WAKEUP or
                        PowerManager.ON_AFTER_RELEASE,
                    "SmartComm:IncomingCallScreenWake"
                )
                wl.acquire(15000L)
            }
        } catch (_: Exception) {
        }
    }

    private fun cancelCallNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(NOTIF_ID)
    }
}

class CallNotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            SmartInCallService.ACTION_NOTIF_ANSWER -> {
                SmartInCallService.answerCall()
                try {
                    val ui = Intent(context, InCallActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    }
                    context.startActivity(ui)
                } catch (_: Exception) {
                }
                SmartInCallService.instance?.updateCallNotification()
            }
            SmartInCallService.ACTION_NOTIF_DECLINE -> {
                SmartInCallService.declineOrHangup()
                SmartInCallService.instance?.updateCallNotification()
            }
            SmartInCallService.ACTION_NOTIF_SPEAKER -> {
                SmartInCallService.toggleSpeaker()
                SmartInCallService.instance?.updateCallNotification()
            }
            SmartInCallService.ACTION_NOTIF_MUTE -> {
                SmartInCallService.toggleMute()
                SmartInCallService.instance?.updateCallNotification()
            }
            SmartInCallService.ACTION_NOTIF_END -> {
                SmartInCallService.declineOrHangup()
                SmartInCallService.instance?.updateCallNotification()
            }
        }
    }
}
