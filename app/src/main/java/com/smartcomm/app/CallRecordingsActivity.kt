package com.smartcomm.app

import android.app.AlertDialog
import android.graphics.Color
import android.media.MediaPlayer
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CallRecordingsActivity : AppCompatActivity() {

    private lateinit var llList: LinearLayout
    private lateinit var tabPending: TextView
    private lateinit var tabSaved: TextView
    private var showingSaved = false

    private var player: MediaPlayer? = null
    private var playingId: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!SmartCommIdentity.isPrivilegedOrExcludedAccount(this)) {
            finish()
            return
        }
        SecurityVault.applyScreenProtection(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B0E14"))
            val p = UiHelpers.dp(this@CallRecordingsActivity, 16)
            setPadding(p, UiHelpers.dp(this@CallRecordingsActivity, 24), p, p)
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiHelpers.dp(this@CallRecordingsActivity, 14) }
        }
        val btnBack = TextView(this).apply {
            text = "←"
            textSize = 22f
            setTextColor(Color.WHITE)
            setPadding(0, 0, UiHelpers.dp(this@CallRecordingsActivity, 14), 0)
            setOnClickListener { finish() }
        }
        val title = TextView(this).apply {
            text = "Call Recordings Vault (11 PM Review)"
            textSize = 18f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        header.addView(btnBack)
        header.addView(title)
        root.addView(header)

        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiHelpers.dp(this@CallRecordingsActivity, 12) }
        }
        tabPending = makeTabBtn("Pending Review") {
            showingSaved = false
            refreshList()
        }
        tabSaved = makeTabBtn("Saved to Phone") {
            showingSaved = true
            refreshList()
        }
        tabRow.addView(tabPending)
        tabRow.addView(tabSaved)
        root.addView(tabRow)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        llList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(llList)
        root.addView(scroll)

        setContentView(root)
        refreshList()
    }

    private fun makeTabBtn(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                0,
                UiHelpers.dp(this@CallRecordingsActivity, 42),
                1f
            ).apply {
                marginStart = UiHelpers.dp(this@CallRecordingsActivity, 4)
                marginEnd = UiHelpers.dp(this@CallRecordingsActivity, 4)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun stopPlayback() {
        try { player?.stop() } catch (_: Exception) {}
        try { player?.release() } catch (_: Exception) {}
        player = null
        playingId = null
    }

    private fun togglePlay(entry: CallRecordingEntry) {
        if (playingId == entry.id) {
            stopPlayback()
            refreshList()
            return
        }
        stopPlayback()
        try {
            val mp = MediaPlayer().apply {
                setDataSource(entry.filePath)
                prepare()
                start()
                setOnCompletionListener {
                    stopPlayback()
                    refreshList()
                }
            }
            player = mp
            playingId = entry.id
            refreshList()
        } catch (e: Exception) {
            Toast.makeText(this, "Could not play recording: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshList() {
        val pending = PrivilegedCallRecorder.getPendingReviewRecordings(this)
        val saved = PrivilegedCallRecorder.getSavedRecordings(this)

        tabPending.text = "Pending Review (${pending.size})"
        tabSaved.text = "Saved (${saved.size})"
        tabPending.background = UiHelpers.makeRoundedDrawable(
            this,
            Color.parseColor(if (!showingSaved) "#1D6BFF" else "#1E2530"),
            14
        )
        tabSaved.background = UiHelpers.makeRoundedDrawable(
            this,
            Color.parseColor(if (showingSaved) "#0F9D58" else "#1E2530"),
            14
        )

        llList.removeAllViews()
        val items = if (showingSaved) saved else pending

        if (!showingSaved && pending.isNotEmpty()) {
            val clearAllBtn = TextView(this).apply {
                text = "🗑 Delete All ${pending.size} Unsaved Nonsense Recordings"
                textSize = 13f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                background = UiHelpers.makeRoundedDrawable(this@CallRecordingsActivity, Color.parseColor("#7F1D1D"), 14)
                val p = UiHelpers.dp(this@CallRecordingsActivity, 12)
                setPadding(p, p, p, p)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = UiHelpers.dp(this@CallRecordingsActivity, 12) }
                setOnClickListener {
                    AlertDialog.Builder(this@CallRecordingsActivity)
                        .setTitle("Delete All Unsaved Recordings?")
                        .setMessage("This permanently removes all ${pending.size} unreviewed recordings. Your saved recordings stay safe.")
                        .setPositiveButton("Delete All") { _, _ ->
                            stopPlayback()
                            val n = PrivilegedCallRecorder.deleteAllPendingNonsense(this@CallRecordingsActivity)
                            Toast.makeText(this@CallRecordingsActivity, "Deleted $n recordings", Toast.LENGTH_SHORT).show()
                            refreshList()
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            }
            llList.addView(clearAllBtn)
        }

        if (items.isEmpty()) {
            val empty = TextView(this).apply {
                text = if (showingSaved) "No saved call recordings yet." else "No pending calls to review."
                setTextColor(Color.parseColor("#8A94A6"))
                textSize = 14f
                gravity = Gravity.CENTER
                setPadding(0, UiHelpers.dp(this@CallRecordingsActivity, 48), 0, 0)
            }
            llList.addView(empty)
            return
        }

        val fmt = SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault())
        for (entry in items) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = UiHelpers.makeRoundedDrawable(
                    this@CallRecordingsActivity,
                    Color.parseColor("#141923"),
                    16,
                    Color.parseColor("#243044")
                )
                val p = UiHelpers.dp(this@CallRecordingsActivity, 14)
                setPadding(p, p, p, p)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = UiHelpers.dp(this@CallRecordingsActivity, 10) }
            }

            val mins = entry.durationSec / 60L
            val secs = entry.durationSec % 60L
            val durStr = String.format(Locale.US, "%02d:%02d", mins, secs)
            val dirIcon = if (entry.direction == "OUTGOING") "↗" else "↙"

            val tvTop = TextView(this).apply {
                text = "$dirIcon ${entry.contactName} (${entry.number})"
                setTextColor(Color.WHITE)
                textSize = 15f
            }
            val tvMeta = TextView(this).apply {
                text = "${fmt.format(Date(entry.startedAtMs))} • Duration $durStr"
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 12f
                setPadding(0, UiHelpers.dp(this@CallRecordingsActivity, 4), 0, UiHelpers.dp(this@CallRecordingsActivity, 10))
            }

            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }

            val isPlaying = playingId == entry.id
            val btnPlay = makeSmallBtn(if (isPlaying) "⏹ Stop" else "▶ Play", if (isPlaying) "#D97706" else "#1D6BFF") {
                togglePlay(entry)
            }
            btnRow.addView(btnPlay)

            if (!entry.isSaved) {
                val btnSave = makeSmallBtn("💾 Save", "#0F9D58") {
                    stopPlayback()
                    val ok = PrivilegedCallRecorder.saveRecordingToPhone(this, entry)
                    Toast.makeText(
                        this,
                        if (ok) "Saved to Music/SmartComm Recordings" else "Could not save recording",
                        Toast.LENGTH_SHORT
                    ).show()
                    refreshList()
                }
                btnRow.addView(btnSave)
            }

            val btnDel = makeSmallBtn("🗑 Delete", "#B91C1C") {
                if (playingId == entry.id) stopPlayback()
                PrivilegedCallRecorder.deleteRecording(this, entry)
                refreshList()
            }
            btnRow.addView(btnDel)

            card.addView(tvTop)
            card.addView(tvMeta)
            card.addView(btnRow)
            llList.addView(card)
        }
    }

    private fun makeSmallBtn(label: String, colorHex: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = UiHelpers.makeRoundedDrawable(this@CallRecordingsActivity, Color.parseColor(colorHex), 12)
            layoutParams = LinearLayout.LayoutParams(
                0,
                UiHelpers.dp(this@CallRecordingsActivity, 38),
                1f
            ).apply {
                marginEnd = UiHelpers.dp(this@CallRecordingsActivity, 6)
            }
            setOnClickListener { onClick() }
        }
    }

    override fun onDestroy() {
        stopPlayback()
        super.onDestroy()
    }
}
