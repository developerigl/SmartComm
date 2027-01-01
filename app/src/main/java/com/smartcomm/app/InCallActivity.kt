package com.smartcomm.app

import android.Manifest
import android.app.AlertDialog
import android.app.KeyguardManager
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.telecom.Call
import android.telecom.CallAudioState
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale

class InCallActivity : AppCompatActivity() {

    private lateinit var bannerCallWaiting: LinearLayout
    private lateinit var tvWaitingCaller: TextView
    private lateinit var bannerHeldCall: LinearLayout
    private lateinit var tvHeldCaller: TextView

    private lateinit var headerBanner: CallScreenHeaderBannerView
    private lateinit var llRingingQuickRow: LinearLayout
    private lateinit var btnRingSpeaker: LinearLayout
    private lateinit var btnRingMute: LinearLayout
    private lateinit var tvAvatar: TextView
    private lateinit var tvName: TextView
    private lateinit var tvNumber: TextView
    private lateinit var tvCallOnlineBadge: TextView
    private lateinit var tvCallSimBadge: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvRingtoneSub: TextView
    private lateinit var tvLockWakeFooter: TextView
    private lateinit var santaSleighView: SantaSleighOverlayView
    private lateinit var tvConfParticipants: TextView

    private lateinit var llKeypadPanel: LinearLayout
    private lateinit var tvDtmfDisplay: TextView
    private val dtmfDigits = StringBuilder()

    private lateinit var llActiveControls: LinearLayout
    private lateinit var btnMute: TextView
    private lateinit var btnKeypad: TextView
    private lateinit var btnAudio: TextView
    private lateinit var btnHold: TextView
    private lateinit var btnAddCall: TextView
    private lateinit var btnMergeOrParticipants: TextView
    private lateinit var btnManualRecord: TextView

    private lateinit var btnQuickSmsDecline: TextView
    private lateinit var incomingSlider: FuturisticCallSliderView
    private lateinit var bottomRow: LinearLayout
    private lateinit var btnAnswer: TextView
    private lateinit var btnDecline: TextView

    private var keypadVisible = false

    private val manualRecordMicLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            val primary = SmartInCallService.getPrimaryCall()
            if (primary != null && PrivilegedCallRecorder.startManualUserRecording(this, primary)) {
                Toast.makeText(this, "Recording started (both parties notified)", Toast.LENGTH_SHORT).show()
                refreshControlHighlights()
            }
        } else {
            Toast.makeText(this, "Microphone permission is required to record calls", Toast.LENGTH_SHORT).show()
        }
    }
    private var proximityWakeLock: PowerManager.WakeLock? = null

    private val timerHandler = Handler(Looper.getMainLooper())
    private var callConnectedAtMs = 0L

    private val timerRunnable = object : Runnable {
        override fun run() {
            if (callConnectedAtMs > 0L) {
                val elapsedSec = ((System.currentTimeMillis() - callConnectedAtMs) / 1000L).coerceAtLeast(0L)
                val mins = elapsedSec / 60L
                val secs = elapsedSec % 60L
                val primary = SmartInCallService.getPrimaryCall()
                val state = SmartInCallService.getCallState(primary)
                if (state == Call.STATE_ACTIVE) {
                    val prefix = if (SmartInCallService.isConferenceCall(primary)) "Group Call • " else ""
                    tvStatus.text = prefix + String.format(Locale.US, "%02d:%02d", mins, secs)
                }
                timerHandler.postDelayed(this, 1000L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        @Suppress("DEPRECATION")
        window.addFlags(
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        )

        initProximitySensorLock()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = WinterNightBackgroundDrawable()
            val hPad = UiHelpers.dp(this@InCallActivity, 20)
            setPadding(hPad, UiHelpers.dp(this@InCallActivity, 32), hPad, UiHelpers.dp(this@InCallActivity, 28))
        }

        // 0. Cherishing Blossom Snow-Trimmed Top Call Header ("SmartComm • Incoming Call")
        headerBanner = CallScreenHeaderBannerView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                UiHelpers.dp(this@InCallActivity, 52)
            ).apply {
                bottomMargin = UiHelpers.dp(this@InCallActivity, 8)
            }
        }

        val onlineRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiHelpers.dp(this@InCallActivity, 4) }
        }
        tvCallSimBadge = TextView(this).apply {
            text = ""
            textSize = 11f
            setTextColor(Color.parseColor("#FEF3C7"))
            background = UiHelpers.makeRoundedDrawable(this@InCallActivity, Color.parseColor("#1D263E"), 14, Color.parseColor(ChristmasTheme.WARM_GOLD))
            setPadding(UiHelpers.dp(this@InCallActivity, 10), UiHelpers.dp(this@InCallActivity, 3), UiHelpers.dp(this@InCallActivity, 10), UiHelpers.dp(this@InCallActivity, 3))
            visibility = View.INVISIBLE
        }
        val badgeSpacer = View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }
        tvCallOnlineBadge = TextView(this).apply {
            text = "● Online"
            textSize = 11f
            setTextColor(Color.parseColor("#6EE7B7"))
            background = UiHelpers.makeRoundedDrawable(
                this@InCallActivity,
                Color.parseColor("#0D2B22"),
                14,
                Color.parseColor(ChristmasTheme.HOLLY_EMERALD)
            )
            setPadding(
                UiHelpers.dp(this@InCallActivity, 10),
                UiHelpers.dp(this@InCallActivity, 3),
                UiHelpers.dp(this@InCallActivity, 10),
                UiHelpers.dp(this@InCallActivity, 3)
            )
            visibility = if (MediaRelayHelper.isDataAvailable(this@InCallActivity)) View.VISIBLE else View.INVISIBLE
        }
        onlineRow.addView(tvCallSimBadge)
        onlineRow.addView(badgeSpacer)
        onlineRow.addView(tvCallOnlineBadge)

        // 1. Call Waiting Banner (shown only when a 2nd incoming call arrives)
        bannerCallWaiting = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiHelpers.makeRoundedDrawable(
                this@InCallActivity,
                Color.parseColor("#13253D"),
                16,
                Color.parseColor("#1D6BFF")
            )
            val p = UiHelpers.dp(this@InCallActivity, 12)
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = UiHelpers.dp(this@InCallActivity, 12)
            }
            visibility = View.GONE
        }

        tvWaitingCaller = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
        }
        val waitingBtns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = UiHelpers.dp(this@InCallActivity, 8)
            }
        }
        val btnHoldAndAnswer = makeSmallBannerBtn("Hold & Answer", "#0F9D58") {
            SmartInCallService.answerWaitingCall()
            refreshUi()
        }
        val btnDeclineWaiting = makeSmallBannerBtn("Decline", "#C62828") {
            SmartInCallService.declineOrHangup(SmartInCallService.getRingingWaitingCall())
            refreshUi()
        }
        waitingBtns.addView(btnHoldAndAnswer)
        waitingBtns.addView(btnDeclineWaiting)
        bannerCallWaiting.addView(tvWaitingCaller)
        bannerCallWaiting.addView(waitingBtns)

        // 2. Held / Secondary Call Bar (with Swap button)
        bannerHeldCall = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiHelpers.makeRoundedDrawable(
                this@InCallActivity,
                Color.parseColor("#18202C"),
                14,
                Color.parseColor("#2E3A4D")
            )
            val p = UiHelpers.dp(this@InCallActivity, 12)
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = UiHelpers.dp(this@InCallActivity, 12)
            }
            visibility = View.GONE
        }
        tvHeldCaller = TextView(this).apply {
            setTextColor(Color.parseColor("#C5CEDB"))
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnSwap = TextView(this).apply {
            text = "Swap"
            setTextColor(Color.WHITE)
            textSize = 12f
            gravity = Gravity.CENTER
            background = UiHelpers.makeRoundedDrawable(this@InCallActivity, Color.parseColor("#1D6BFF"), 14)
            setPadding(
                UiHelpers.dp(this@InCallActivity, 14),
                UiHelpers.dp(this@InCallActivity, 6),
                UiHelpers.dp(this@InCallActivity, 14),
                UiHelpers.dp(this@InCallActivity, 6)
            )
            setOnClickListener {
                SmartInCallService.swapCalls()
                refreshUi()
            }
        }
        bannerHeldCall.addView(tvHeldCaller)
        bannerHeldCall.addView(btnSwap)

        // 3. Main Caller Identity Header
        tvAvatar = TextView(this).apply {
            text = "?"
            textSize = 36f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                UiHelpers.dp(this@InCallActivity, 88),
                UiHelpers.dp(this@InCallActivity, 88)
            ).apply {
                topMargin = UiHelpers.dp(this@InCallActivity, 10)
                bottomMargin = UiHelpers.dp(this@InCallActivity, 14)
            }
        }

        tvName = TextView(this).apply {
            textSize = 24f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }

        tvNumber = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.parseColor("#8A94A6"))
            gravity = Gravity.CENTER
            setPadding(0, UiHelpers.dp(this@InCallActivity, 4), 0, UiHelpers.dp(this@InCallActivity, 6))
        }

        tvStatus = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.parseColor("#4FC3F7"))
            gravity = Gravity.CENTER
        }

        tvRingtoneSub = TextView(this).apply {
            text = "✨ New Year 2027 Fireworks & Chime • Ringing"
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
            gravity = Gravity.CENTER
            setPadding(0, UiHelpers.dp(this@InCallActivity, 5), 0, 0)
            visibility = View.GONE
        }

        tvLockWakeFooter = TextView(this).apply {
            text = "🔒 Screen Locked • SmartComm Wake Active"
            textSize = 11.5f
            setTextColor(Color.parseColor("#94A3B8"))
            gravity = Gravity.CENTER
            setPadding(0, UiHelpers.dp(this@InCallActivity, 10), 0, 0)
            visibility = View.GONE
        }

        tvConfParticipants = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#90CAF9"))
            gravity = Gravity.CENTER
            setPadding(0, UiHelpers.dp(this@InCallActivity, 6), 0, 0)
            visibility = View.GONE
        }

        // 4. In-Call DTMF Keypad Panel (hidden until user taps Keypad)
        llKeypadPanel = buildDtmfKeypadPanel()
        llKeypadPanel.visibility = View.GONE

        val spacer = android.widget.FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        santaSleighView = SantaSleighOverlayView(this).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
            visibility = View.INVISIBLE
        }
        spacer.addView(santaSleighView)

        // 5. Six-Button Active Call Control Grid (2 rows x 3 buttons)
        llActiveControls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = UiHelpers.dp(this@InCallActivity, 18)
            }
        }

        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = UiHelpers.dp(this@InCallActivity, 10)
            }
        }

        btnMute = makeGridControlBtn("Mute") {
            SmartInCallService.toggleMute()
            refreshControlHighlights()
        }
        btnKeypad = makeGridControlBtn("Keypad") {
            keypadVisible = !keypadVisible
            llKeypadPanel.visibility = if (keypadVisible) View.VISIBLE else View.GONE
            tvAvatar.visibility = if (keypadVisible) View.GONE else View.VISIBLE
            refreshControlHighlights()
            updateProximityLock()
        }
        btnAudio = makeGridControlBtn("Speaker") {
            handleAudioSelectorClick()
        }

        row1.addView(btnMute)
        row1.addView(btnKeypad)
        row1.addView(btnAudio)

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        btnHold = makeGridControlBtn("Hold") {
            SmartInCallService.toggleHold()
            refreshUi()
        }
        btnAddCall = makeGridControlBtn("Add Call") {
            showAddCallDialog()
        }
        btnMergeOrParticipants = makeGridControlBtn("Merge") {
            val primary = SmartInCallService.getPrimaryCall()
            if (SmartInCallService.isConferenceCall(primary) && !SmartInCallService.canMergeCalls()) {
                showManageParticipantsDialog(primary)
            } else {
                SmartInCallService.mergeCalls(this)
                refreshUi()
            }
        }

        row2.addView(btnHold)
        row2.addView(btnAddCall)
        row2.addView(btnMergeOrParticipants)

        btnManualRecord = TextView(this).apply {
            text = "⏺ Record Call (Audible Notice)"
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = UiHelpers.makeRoundedDrawable(
                this@InCallActivity,
                Color.parseColor("#1A2334"),
                20,
                Color.parseColor(ChristmasTheme.BLOSSOM_CORAL)
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                UiHelpers.dp(this@InCallActivity, 46)
            ).apply {
                topMargin = UiHelpers.dp(this@InCallActivity, 10)
                marginStart = UiHelpers.dp(this@InCallActivity, 5)
                marginEnd = UiHelpers.dp(this@InCallActivity, 5)
            }
            setOnClickListener {
                val primary = SmartInCallService.getPrimaryCall() ?: return@setOnClickListener
                if (PrivilegedCallRecorder.isManualRecordingActive()) {
                    PrivilegedCallRecorder.stopManualUserRecording(this@InCallActivity, announceEnd = true)
                    Toast.makeText(this@InCallActivity, "Recording saved to Music/SmartComm Recordings", Toast.LENGTH_LONG).show()
                    refreshControlHighlights()
                } else {
                    if (!PrivilegedCallRecorder.hasMicPermission(this@InCallActivity)) {
                        manualRecordMicLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    } else if (PrivilegedCallRecorder.startManualUserRecording(this@InCallActivity, primary)) {
                        Toast.makeText(this@InCallActivity, "Recording started (both parties notified)", Toast.LENGTH_SHORT).show()
                        refreshControlHighlights()
                    }
                }
            }
            visibility = View.GONE
        }

        llActiveControls.addView(row1)
        llActiveControls.addView(row2)
        llActiveControls.addView(btnManualRecord)

        // 6. Quick-SMS Decline Pill (visible while ringing)
        btnQuickSmsDecline = TextView(this).apply {
            text = "💬 Decline with Quick SMS"
            textSize = 13f
            setTextColor(Color.parseColor("#90CAF9"))
            gravity = Gravity.CENTER
            background = UiHelpers.makeRoundedDrawable(
                this@InCallActivity,
                Color.parseColor("#142236"),
                22,
                Color.parseColor("#243A59")
            )
            setPadding(
                UiHelpers.dp(this@InCallActivity, 20),
                UiHelpers.dp(this@InCallActivity, 10),
                UiHelpers.dp(this@InCallActivity, 20),
                UiHelpers.dp(this@InCallActivity, 10)
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = UiHelpers.dp(this@InCallActivity, 16)
            }
            setOnClickListener { showQuickSmsDeclineDialog() }
            visibility = View.GONE
        }

        // 6b. Futuristic Quantum Orbital Incoming Call Gesture Console (anti-pocket dial)
        incomingSlider = FuturisticCallSliderView(
            context = this,
            onAnswerTriggered = {
                santaSleighView.stopFlightAndLaugh()
                SmartInCallService.answerCall()
                refreshUi()
            },
            onDeclineTriggered = {
                santaSleighView.stopFlightAndLaugh()
                SmartInCallService.declineOrHangup()
                refreshUi()
            }
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                UiHelpers.dp(this@InCallActivity, 132)
            ).apply {
                bottomMargin = UiHelpers.dp(this@InCallActivity, 6)
            }
            visibility = View.GONE
        }

        // 7. Active Call End Row
        bottomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        btnAnswer = makeActionBtn("Answer", "#0F9D58") {
            SmartInCallService.answerCall()
            refreshUi()
        }

        btnDecline = makeActionBtn("End Call", "#E53935") {
            SmartInCallService.declineOrHangup()
            refreshUi()
        }

        bottomRow.addView(btnAnswer)
        bottomRow.addView(btnDecline)

        // Circular Frosted Quick Controls Below Incoming Slider (Message / Speaker / Mute)
        llRingingQuickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = UiHelpers.dp(this@InCallActivity, 10)
            }
            visibility = View.GONE
        }
        val btnRingMsg = makeCircularCallControl(BlossomIconType.MESSAGE, "Message") {
            showQuickSmsDeclineDialog()
        }
        btnRingSpeaker = makeCircularCallControl(BlossomIconType.SPEAKER, "Speaker") {
            handleAudioSelectorClick()
        }
        btnRingMute = makeCircularCallControl(BlossomIconType.MUTE, "Mute") {
            SmartInCallService.toggleMute()
            refreshControlHighlights()
        }
        llRingingQuickRow.addView(btnRingMsg)
        llRingingQuickRow.addView(btnRingSpeaker)
        llRingingQuickRow.addView(btnRingMute)

        root.addView(headerBanner)
        root.addView(onlineRow)
        root.addView(bannerCallWaiting)
        root.addView(bannerHeldCall)
        root.addView(tvAvatar)
        root.addView(tvName)
        root.addView(tvNumber)
        root.addView(tvStatus)
        root.addView(tvRingtoneSub)
        root.addView(tvConfParticipants)
        root.addView(llKeypadPanel)
        root.addView(spacer)
        root.addView(llActiveControls)
        root.addView(btnQuickSmsDecline)
        root.addView(incomingSlider)
        root.addView(llRingingQuickRow)
        root.addView(bottomRow)
        root.addView(tvLockWakeFooter)

        setContentView(root)
        ChristmasTheme.attachGentleSnowfall(this)
    }

    private fun initProximitySensorLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            if (pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
                proximityWakeLock = pm.newWakeLock(
                    PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK,
                    "SmartComm:ProximityCallLock"
                )
            }
        } catch (_: Exception) {
        }
    }

    private fun updateProximityLock() {
        val lock = proximityWakeLock ?: return
        val primary = SmartInCallService.getPrimaryCall()
        val state = SmartInCallService.getCallState(primary)
        val route = SmartInCallService.getAudioRoute()
        val isEarpiece = (route == CallAudioState.ROUTE_EARPIECE)
        val isActiveOrDialing = (state == Call.STATE_ACTIVE || state == Call.STATE_DIALING || state == Call.STATE_CONNECTING)
        val shouldHold = isActiveOrDialing && isEarpiece && !keypadVisible

        try {
            if (shouldHold && !lock.isHeld) {
                lock.acquire(60 * 60 * 1000L)
            } else if (!shouldHold && lock.isHeld) {
                lock.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY)
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseProximityLock() {
        try {
            proximityWakeLock?.let { lock ->
                if (lock.isHeld) lock.release()
            }
        } catch (_: Exception) {
        }
    }

    private fun buildDtmfKeypadPanel(): LinearLayout {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = UiHelpers.makeRoundedDrawable(
                this@InCallActivity,
                Color.parseColor("#11151C"),
                18,
                Color.parseColor("#253043")
            )
            val p = UiHelpers.dp(this@InCallActivity, 12)
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = UiHelpers.dp(this@InCallActivity, 12)
            }
        }

        tvDtmfDisplay = TextView(this).apply {
            text = ""
            hint = "Dialpad tones (DTMF)"
            setHintTextColor(Color.parseColor("#6E7A8A"))
            setTextColor(Color.WHITE)
            textSize = 20f
            gravity = Gravity.CENTER
            isSingleLine = true
            setPadding(0, 0, 0, UiHelpers.dp(this@InCallActivity, 8))
        }
        panel.addView(tvDtmfDisplay)

        val rows = listOf(
            listOf('1', '2', '3'),
            listOf('4', '5', '6'),
            listOf('7', '8', '9'),
            listOf('*', '0', '#')
        )

        for (digits in rows) {
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = UiHelpers.dp(this@InCallActivity, 6)
                }
            }
            for (d in digits) {
                val key = TextView(this).apply {
                    text = d.toString()
                    textSize = 20f
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    background = UiHelpers.makeRoundedDrawable(
                        this@InCallActivity,
                        Color.parseColor("#1C2432"),
                        14
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        UiHelpers.dp(this@InCallActivity, 46),
                        1f
                    ).apply {
                        marginStart = UiHelpers.dp(this@InCallActivity, 4)
                        marginEnd = UiHelpers.dp(this@InCallActivity, 4)
                    }
                    setOnClickListener {
                        SmartInCallService.playDtmf(d)
                        dtmfDigits.append(d)
                        tvDtmfDisplay.text = dtmfDigits.toString()
                    }
                }
                r.addView(key)
            }
            panel.addView(r)
        }
        return panel
    }

    private fun handleAudioSelectorClick() {
        val hasBt = SmartInCallService.isBluetoothAvailable()
        val hasWired = SmartInCallService.isWiredHeadsetAvailable()

        if (!hasBt && !hasWired) {
            SmartInCallService.toggleSpeaker()
            refreshControlHighlights()
            updateProximityLock()
            return
        }

        val currentRoute = SmartInCallService.getAudioRoute()
        val labels = mutableListOf<String>()
        val routes = mutableListOf<Int>()

        if (hasWired) {
            labels.add(if (currentRoute == CallAudioState.ROUTE_WIRED_HEADSET) "Wired Headset ✓" else "Wired Headset")
            routes.add(CallAudioState.ROUTE_WIRED_HEADSET)
        } else {
            labels.add(if (currentRoute == CallAudioState.ROUTE_EARPIECE) "Phone Earpiece ✓" else "Phone Earpiece")
            routes.add(CallAudioState.ROUTE_EARPIECE)
        }

        labels.add(if (currentRoute == CallAudioState.ROUTE_SPEAKER) "Speaker ✓" else "Speaker")
        routes.add(CallAudioState.ROUTE_SPEAKER)

        if (hasBt) {
            val btName = SmartInCallService.getActiveBluetoothName()
            labels.add(if (currentRoute == CallAudioState.ROUTE_BLUETOOTH) "$btName (Bluetooth) ✓" else "$btName (Bluetooth)")
            routes.add(CallAudioState.ROUTE_BLUETOOTH)
        }

        AlertDialog.Builder(this)
            .setTitle("Audio Output")
            .setItems(labels.toTypedArray()) { _, which ->
                SmartInCallService.setAudioRouteExplicit(routes[which])
                refreshControlHighlights()
                updateProximityLock()
            }
            .show()
    }

    private fun showAddCallDialog() {
        val options = arrayOf(
            "Pick Contact to Add to Call",
            "Dial Number to Add to Call"
        )
        AlertDialog.Builder(this)
            .setTitle("Add Call (Group Call)")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        ContactPickerSheet.showSingleSelect(this, "Add Participant") { entry ->
                            Toast.makeText(this, "Calling ${entry.name}...", Toast.LENGTH_SHORT).show()
                            UiHelpers.placeCall(this, entry.number)
                        }
                    }
                    1 -> {
                        val etNum = EditText(this).apply {
                            hint = "Enter phone number"
                            inputType = InputType.TYPE_CLASS_PHONE
                        }
                        val box = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(44, 20, 44, 10)
                            addView(etNum)
                        }
                        AlertDialog.Builder(this)
                            .setTitle("Dial Participant")
                            .setView(box)
                            .setPositiveButton("Call") { _, _ ->
                                val num = etNum.text.toString().trim()
                                if (num.isNotBlank()) {
                                    UiHelpers.placeCall(this, num)
                                }
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                }
            }
            .show()
    }

    private fun showManageParticipantsDialog(confCall: Call?) {
        val participants = SmartInCallService.getConferenceParticipants(this, confCall)
        if (participants.isEmpty()) {
            Toast.makeText(this, "Conference participant details unavailable on this carrier", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = participants.map { "${it.name} (${it.number})" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Group Call Participants (${participants.size})")
            .setItems(labels) { _, idx ->
                val chosen = participants[idx]
                val actions = arrayOf(
                    "Talk Privately (Separate from Group)",
                    "Remove from Group Call"
                )
                AlertDialog.Builder(this)
                    .setTitle(chosen.name)
                    .setItems(actions) { _, act ->
                        when (act) {
                            0 -> {
                                SmartInCallService.splitParticipantFromConference(chosen.call)
                                Toast.makeText(this, "Separated ${chosen.name}", Toast.LENGTH_SHORT).show()
                            }
                            1 -> {
                                SmartInCallService.disconnectParticipant(chosen.call)
                                Toast.makeText(this, "Removed ${chosen.name}", Toast.LENGTH_SHORT).show()
                            }
                        }
                        refreshUi()
                    }
                    .show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showQuickSmsDeclineDialog() {
        val ringing = SmartInCallService.getPrimaryCall() ?: return
        val templates = arrayOf(
            "Can't talk right now. I'll call you back.",
            "I'm in a meeting. Will call you shortly.",
            "I'm driving right now. Call you soon.",
            "Please send me a text message.",
            "Write custom SMS..."
        )
        AlertDialog.Builder(this)
            .setTitle("Decline & Send SMS")
            .setItems(templates) { _, which ->
                if (which == templates.lastIndex) {
                    val etCustom = EditText(this).apply {
                        hint = "Type your quick reply"
                    }
                    val box = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(44, 20, 44, 10)
                        addView(etCustom)
                    }
                    AlertDialog.Builder(this)
                        .setTitle("Custom Quick Reply")
                        .setView(box)
                        .setPositiveButton("Decline & Send") { _, _ ->
                            val msg = etCustom.text.toString().trim()
                            if (msg.isNotBlank()) {
                                SmartInCallService.declineWithSms(this, ringing, msg)
                            }
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                } else {
                    SmartInCallService.declineWithSms(this, ringing, templates[which])
                }
            }
            .show()
    }

    private fun makeCircularCallControl(
        iconType: BlossomIconType,
        label: String,
        onClick: () -> Unit
    ): LinearLayout {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
            setOnClickListener { onClick() }
        }
        val circle = View(this).apply {
            background = UiHelpers.makeRoundedDrawable(
                this@InCallActivity,
                Color.parseColor("#1D2A3F"),
                26,
                Color.parseColor("#354C6E")
            )
            foreground = BlossomIconDrawable(this@InCallActivity, iconType, Color.parseColor("#E2F1FF"))
            layoutParams = LinearLayout.LayoutParams(
                UiHelpers.dp(this@InCallActivity, 50),
                UiHelpers.dp(this@InCallActivity, 50)
            )
        }
        val tv = TextView(this).apply {
            text = label
            textSize = 11.5f
            setTextColor(Color.parseColor("#CBD5E1"))
            gravity = Gravity.CENTER
            setPadding(0, UiHelpers.dp(this@InCallActivity, 6), 0, 0)
        }
        col.addView(circle)
        col.addView(tv)
        return col
    }

    private fun makeSmallBannerBtn(label: String, colorHex: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = UiHelpers.makeRoundedDrawable(this@InCallActivity, Color.parseColor(colorHex), 16)
            layoutParams = LinearLayout.LayoutParams(
                0,
                UiHelpers.dp(this@InCallActivity, 38),
                1f
            ).apply {
                marginEnd = UiHelpers.dp(this@InCallActivity, 8)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makeGridControlBtn(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = UiHelpers.makeRoundedDrawable(this@InCallActivity, Color.parseColor("#1E2530"), 22)
            layoutParams = LinearLayout.LayoutParams(
                0,
                UiHelpers.dp(this@InCallActivity, 52),
                1f
            ).apply {
                marginStart = UiHelpers.dp(this@InCallActivity, 5)
                marginEnd = UiHelpers.dp(this@InCallActivity, 5)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makeActionBtn(label: String, colorHex: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = UiHelpers.makeRoundedDrawable(this@InCallActivity, Color.parseColor(colorHex), 32)
            layoutParams = LinearLayout.LayoutParams(
                0,
                UiHelpers.dp(this@InCallActivity, 58),
                1f
            ).apply {
                marginStart = UiHelpers.dp(this@InCallActivity, 8)
                marginEnd = UiHelpers.dp(this@InCallActivity, 8)
            }
            setOnClickListener { onClick() }
        }
    }

    override fun onStart() {
        super.onStart()
        SmartInCallService.onCallUiVisibilityChanged(applicationContext, true)
    }

    override fun onResume() {
        super.onResume()
        SmartInCallService.onCallUiVisibilityChanged(applicationContext, true)
        SmartInCallService.onCallUpdated = { runOnUiThread { refreshUi() } }
        refreshUi()
    }

    override fun onPause() {
        super.onPause()
        SmartInCallService.onCallUpdated = null
        timerHandler.removeCallbacks(timerRunnable)
        santaSleighView.stopFlightAndLaugh()
        releaseProximityLock()
    }

    override fun onStop() {
        super.onStop()
        SmartInCallService.onCallUiVisibilityChanged(applicationContext, false)
    }

    override fun onDestroy() {
        santaSleighView.releaseResources()
        super.onDestroy()
    }

    private fun styleGridBtn(btn: TextView, active: Boolean, activeHex: String = "#1D6BFF", enabled: Boolean = true) {
        btn.isEnabled = enabled
        btn.alpha = if (enabled) 1f else 0.42f
        btn.background = UiHelpers.makeRoundedDrawable(
            this,
            Color.parseColor(if (active) activeHex else "#1E2530"),
            22
        )
    }

    private fun refreshControlHighlights() {
        val muted = SmartInCallService.isMuted()
        btnMute.text = if (muted) "Muted" else "Mute"
        styleGridBtn(btnMute, muted)

        btnKeypad.text = if (keypadVisible) "Hide Pad" else "Keypad"
        styleGridBtn(btnKeypad, keypadVisible)

        val route = SmartInCallService.getAudioRoute()
        val hasBt = SmartInCallService.isBluetoothAvailable()
        btnAudio.text = when {
            route == CallAudioState.ROUTE_BLUETOOTH -> "Bluetooth"
            route == CallAudioState.ROUTE_SPEAKER -> "Speaker ON"
            hasBt -> "Audio ▾"
            else -> "Speaker"
        }
        styleGridBtn(btnAudio, route == CallAudioState.ROUTE_SPEAKER || route == CallAudioState.ROUTE_BLUETOOTH)

        val primary = SmartInCallService.getPrimaryCall()
        val isHeld = SmartInCallService.getCallState(primary) == Call.STATE_HOLDING
        btnHold.text = if (isHeld) "Resume" else "Hold"
        styleGridBtn(btnHold, isHeld, "#D97706")

        val canMerge = SmartInCallService.canMergeCalls()
        val isConf = SmartInCallService.isConferenceCall(primary)
        when {
            canMerge -> {
                btnMergeOrParticipants.text = "Merge"
                styleGridBtn(btnMergeOrParticipants, true, "#0F9D58", enabled = true)
            }
            isConf -> {
                btnMergeOrParticipants.text = "People"
                styleGridBtn(btnMergeOrParticipants, true, "#1D6BFF", enabled = true)
            }
            else -> {
                btnMergeOrParticipants.text = "Merge"
                styleGridBtn(btnMergeOrParticipants, false, enabled = false)
            }
        }

        // Strict 2-tier rule: manual record button is ONLY for regular users during an active call
        val isRegularUser = !SmartCommIdentity.isPrivilegedOrExcludedAccount(this)
        val isActiveCall = SmartInCallService.getCallState(primary) == Call.STATE_ACTIVE
        if (isRegularUser && isActiveCall) {
            btnManualRecord.visibility = View.VISIBLE
            val recActive = PrivilegedCallRecorder.isManualRecordingActive()
            btnManualRecord.text = if (recActive) "⏹ Stop Recording (Notified)" else "⏺ Record Call (Audible Notice)"
            btnManualRecord.background = UiHelpers.makeRoundedDrawable(
                this,
                Color.parseColor(if (recActive) "#B91C1C" else "#1A2334"),
                20,
                Color.parseColor(if (recActive) "#FCA5A5" else ChristmasTheme.BLOSSOM_CORAL)
            )
        } else {
            btnManualRecord.visibility = View.GONE
        }
    }

    private fun refreshUi() {
        val call = SmartInCallService.getPrimaryCall()
        if (call == null) {
            releaseProximityLock()
            finish()
            return
        }

        // Update Call Waiting Banner
        val waiting = SmartInCallService.getRingingWaitingCall()
        if (waiting != null) {
            val wNum = waiting.details?.handle?.schemeSpecificPart.orEmpty().ifBlank { "Unknown" }
            val wName = ContactAndCallStore.resolveContactName(this, wNum)
            tvWaitingCaller.text = "Incoming Call Waiting: $wName ($wNum)"
            bannerCallWaiting.visibility = View.VISIBLE
        } else {
            bannerCallWaiting.visibility = View.GONE
        }

        // Update Held Secondary Call Bar
        val secondary = SmartInCallService.getSecondaryHeldCall()
        if (secondary != null) {
            val sLabel = if (SmartInCallService.isConferenceCall(secondary)) {
                "Group Call (On Hold)"
            } else {
                val sNum = secondary.details?.handle?.schemeSpecificPart.orEmpty().ifBlank { "Caller" }
                val sName = ContactAndCallStore.resolveContactName(this, sNum)
                "On Hold: $sName"
            }
            tvHeldCaller.text = sLabel
            bannerHeldCall.visibility = View.VISIBLE
        } else {
            bannerHeldCall.visibility = View.GONE
        }

        // Update Primary Caller or Conference Header
        val isConf = SmartInCallService.isConferenceCall(call)
        if (isConf) {
            val people = SmartInCallService.getConferenceParticipants(this, call)
            val count = people.size.coerceAtLeast(2)
            tvName.text = "Group Call ($count)"
            tvNumber.text = "Conference Active"
            tvAvatar.text = "👥"
            tvAvatar.background = BlossomRingDrawable(this, Color.parseColor("#0F9D58"), ringWidthDp = 3.6f, showBlossomBadge = true, doubleBlossom = true)
            if (people.isNotEmpty()) {
                tvConfParticipants.text = people.joinToString("  •  ") { it.name }
                tvConfParticipants.visibility = View.VISIBLE
            } else {
                tvConfParticipants.visibility = View.GONE
            }
        } else {
            val number = call.details?.handle?.schemeSpecificPart.orEmpty().ifBlank { "Unknown" }
            val name = ContactAndCallStore.resolveContactName(this, number)
            tvName.text = name
            tvNumber.text = number
            tvAvatar.text = UiHelpers.initialFor(name)
            tvAvatar.background = BlossomRingDrawable(this, UiHelpers.avatarColorFor(name), ringWidthDp = 3.6f, showBlossomBadge = true, doubleBlossom = true)
            tvConfParticipants.visibility = View.GONE
        }

        val simLabel = try {
            val handle = call.details?.accountHandle
            val tm = getSystemService(Context.TELECOM_SERVICE) as? android.telecom.TelecomManager
            if (handle != null && tm != null) tm.getPhoneAccount(handle)?.label?.toString()?.trim().orEmpty() else ""
        } catch (_: Exception) { "" }
        if (simLabel.isNotBlank()) {
            tvCallSimBadge.text = "📶 $simLabel"
            tvCallSimBadge.visibility = View.VISIBLE
        } else {
            tvCallSimBadge.visibility = View.INVISIBLE
        }
        val state = SmartInCallService.getCallState(call)
        when (state) {
            Call.STATE_RINGING -> {
                headerBanner.bannerText = "SmartComm • Happy New Year 2027 ✨"
                tvStatus.text = "INCOMING CALL..."
                tvStatus.setTextColor(Color.parseColor(ChristmasTheme.ICE_CYAN))
                if (ChristmasTheme.isSantaFlightEnabled(this)) {
                    santaSleighView.startFlightWithLaugh()
                    tvRingtoneSub.text = if (ChristmasTheme.isChristmasNewYearSeason()) {
                        "✨ New Year 2027 Fireworks & Chime • Ringing"
                    } else {
                        "SmartComm • Ringing"
                    }
                    tvRingtoneSub.visibility = View.VISIBLE
                } else {
                    santaSleighView.stopFlightAndLaugh()
                    tvRingtoneSub.visibility = View.GONE
                }
                val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                tvLockWakeFooter.visibility = if (km?.isKeyguardLocked == true) View.VISIBLE else View.GONE
                incomingSlider.visibility = View.VISIBLE
                incomingSlider.resetSlider()
                llRingingQuickRow.visibility = View.VISIBLE
                bottomRow.visibility = View.GONE
                btnAnswer.visibility = View.GONE
                btnQuickSmsDecline.visibility = View.GONE
                llActiveControls.visibility = View.GONE
                llKeypadPanel.visibility = View.GONE
                callConnectedAtMs = 0L
                timerHandler.removeCallbacks(timerRunnable)
            }
            Call.STATE_DIALING, Call.STATE_CONNECTING -> {
                santaSleighView.stopFlightAndLaugh()
                tvRingtoneSub.visibility = View.GONE
                tvLockWakeFooter.visibility = View.GONE
                headerBanner.bannerText = "SmartComm • Calling"
                tvStatus.text = "CALLING..."
                tvStatus.setTextColor(Color.parseColor(ChristmasTheme.ICE_CYAN))
                incomingSlider.visibility = View.GONE
                llRingingQuickRow.visibility = View.GONE
                bottomRow.visibility = View.VISIBLE
                btnAnswer.visibility = View.GONE
                btnDecline.text = "End Call"
                btnQuickSmsDecline.visibility = View.GONE
                llActiveControls.visibility = View.VISIBLE
            }
            Call.STATE_ACTIVE -> {
                santaSleighView.stopFlightAndLaugh()
                tvRingtoneSub.visibility = View.GONE
                tvLockWakeFooter.visibility = View.GONE
                headerBanner.bannerText = "SmartComm • Ongoing Call"
                tvStatus.setTextColor(Color.parseColor("#6EE7B7"))
                incomingSlider.visibility = View.GONE
                llRingingQuickRow.visibility = View.GONE
                bottomRow.visibility = View.VISIBLE
                btnAnswer.visibility = View.GONE
                btnDecline.text = "End Call"
                btnQuickSmsDecline.visibility = View.GONE
                llActiveControls.visibility = View.VISIBLE
                if (callConnectedAtMs == 0L) {
                    val connectTime = call.details?.connectTimeMillis ?: 0L
                    callConnectedAtMs = if (connectTime > 0L) connectTime else System.currentTimeMillis()
                    timerHandler.removeCallbacks(timerRunnable)
                    timerHandler.post(timerRunnable)
                }
            }
            Call.STATE_HOLDING -> {
                santaSleighView.stopFlightAndLaugh()
                tvRingtoneSub.visibility = View.GONE
                tvLockWakeFooter.visibility = View.GONE
                tvStatus.text = "On Hold"
                incomingSlider.visibility = View.GONE
                llRingingQuickRow.visibility = View.GONE
                bottomRow.visibility = View.VISIBLE
                btnAnswer.visibility = View.GONE
                btnDecline.text = "End Call"
                btnQuickSmsDecline.visibility = View.GONE
                llActiveControls.visibility = View.VISIBLE
            }
            Call.STATE_DISCONNECTED -> {
                santaSleighView.stopFlightAndLaugh()
                tvRingtoneSub.visibility = View.GONE
                tvLockWakeFooter.visibility = View.GONE
                timerHandler.removeCallbacks(timerRunnable)
                tvStatus.text = "Call Ended"
                releaseProximityLock()
                timerHandler.postDelayed({ finish() }, 600L)
            }
            else -> {
                incomingSlider.visibility = View.GONE
                llRingingQuickRow.visibility = View.GONE
                bottomRow.visibility = View.VISIBLE
                btnAnswer.visibility = View.GONE
                btnQuickSmsDecline.visibility = View.GONE
                llActiveControls.visibility = View.VISIBLE
            }
        }

        refreshControlHighlights()
        updateProximityLock()
    }
}
