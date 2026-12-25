package com.smartcomm.app

import android.app.AlertDialog
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class StatusViewerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ID = "st_id"
        const val EXTRA_DEVICE_ID = "st_device_id"
        const val EXTRA_NAME = "st_name"
        const val EXTRA_TYPE = "st_type"
        const val EXTRA_CAPTION = "st_caption"
        const val EXTRA_BG = "st_bg"
        const val EXTRA_URL = "st_url"
        const val EXTRA_SIZE = "st_size"
        const val EXTRA_FILENAME = "st_filename"
        const val EXTRA_CREATED = "st_created"
    }

    private lateinit var mediaHost: LinearLayout
    private lateinit var tvStatusState: TextView
    private var videoView: VideoView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityVault.applyScreenProtection(this)

        val statusId = intent.getStringExtra(EXTRA_ID).orEmpty()
        val deviceId = intent.getStringExtra(EXTRA_DEVICE_ID).orEmpty()
        val authorName = intent.getStringExtra(EXTRA_NAME).orEmpty().ifBlank { "SmartComm User" }
        val mediaType = intent.getStringExtra(EXTRA_TYPE).orEmpty().ifBlank { "text" }
        val caption = intent.getStringExtra(EXTRA_CAPTION).orEmpty()
        val bgHex = intent.getStringExtra(EXTRA_BG).orEmpty().ifBlank { "#131C2B" }
        val mediaUrl = intent.getStringExtra(EXTRA_URL).orEmpty()
        val sizeBytes = intent.getLongExtra(EXTRA_SIZE, 0L)
        val fileName = intent.getStringExtra(EXTRA_FILENAME).orEmpty()
        val createdAt = intent.getLongExtra(EXTRA_CREATED, System.currentTimeMillis())

        val isMine = deviceId == SmartCommIdentity.getOrCreateDeviceId(this)
        val bgColor = try { Color.parseColor(bgHex) } catch (_: Exception) { Color.parseColor(ChristmasTheme.BG_NIGHT) }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(if (mediaType == "text") bgColor else Color.parseColor(ChristmasTheme.BG_NIGHT))
            val p = UiHelpers.dp(this@StatusViewerActivity, 18)
            setPadding(p, UiHelpers.dp(this@StatusViewerActivity, 28), p, p)
        }

        // Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiHelpers.dp(this@StatusViewerActivity, 14) }
        }
        val btnBack = TextView(this).apply {
            text = "←"
            textSize = 22f
            setTextColor(Color.WHITE)
            setPadding(0, 0, UiHelpers.dp(this@StatusViewerActivity, 14), 0)
            setOnClickListener { finish() }
        }
        val metaCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val tvAuthor = TextView(this).apply {
            text = if (isMine) "$authorName (My Status)" else authorName
            setTextColor(Color.WHITE)
            textSize = 16f
        }
        val fmt = SimpleDateFormat("dd MMM • HH:mm", Locale.getDefault())
        val tvTime = TextView(this).apply {
            text = fmt.format(Date(createdAt))
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12f
        }
        metaCol.addView(tvAuthor)
        metaCol.addView(tvTime)
        topBar.addView(btnBack)
        topBar.addView(metaCol)

        if (isMine) {
            val btnDel = TextView(this).apply {
                text = "Delete"
                textSize = 12f
                setTextColor(Color.parseColor("#FCA5A5"))
                background = UiHelpers.makeRoundedDrawable(this@StatusViewerActivity, Color.parseColor("#450A0A"), 12)
                setPadding(
                    UiHelpers.dp(this@StatusViewerActivity, 12),
                    UiHelpers.dp(this@StatusViewerActivity, 7),
                    UiHelpers.dp(this@StatusViewerActivity, 12),
                    UiHelpers.dp(this@StatusViewerActivity, 7)
                )
                setOnClickListener {
                    AlertDialog.Builder(this@StatusViewerActivity)
                        .setTitle("Delete Status?")
                        .setMessage("Remove this status update for everyone?")
                        .setPositiveButton("Delete") { _, _ ->
                            Thread {
                                val ok = StatusHubManager.deleteStatusSync(this@StatusViewerActivity, statusId)
                                runOnUiThread {
                                    Toast.makeText(
                                        this@StatusViewerActivity,
                                        if (ok) "Status deleted" else "Could not delete status",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    if (ok) finish()
                                }
                            }.start()
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            }
            topBar.addView(btnDel)
        }
        root.addView(topBar)

        mediaHost = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        root.addView(mediaHost)

        tvStatusState = TextView(this).apply {
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, UiHelpers.dp(this@StatusViewerActivity, 10), 0, UiHelpers.dp(this@StatusViewerActivity, 8))
            visibility = View.GONE
        }
        root.addView(tvStatusState)

        if (mediaType == "text") {
            val tvBody = TextView(this).apply {
                text = caption
                setTextColor(Color.WHITE)
                textSize = 24f
                gravity = Gravity.CENTER
                setPadding(
                    UiHelpers.dp(this@StatusViewerActivity, 16),
                    UiHelpers.dp(this@StatusViewerActivity, 20),
                    UiHelpers.dp(this@StatusViewerActivity, 16),
                    UiHelpers.dp(this@StatusViewerActivity, 20)
                )
            }
            mediaHost.addView(tvBody)
        } else {
            val cached = StatusHubManager.findCachedStatusMedia(this, statusId, fileName)
            if (cached != null) {
                renderDownloadedMedia(cached, mediaType, caption)
            } else {
                renderDataSaverDownloadPrompt(statusId, mediaType, mediaUrl, fileName, sizeBytes, caption)
            }
        }

        setContentView(root)
        ChristmasTheme.attachGentleSnowfall(this)
    }

    private fun renderDataSaverDownloadPrompt(
        statusId: String,
        mediaType: String,
        mediaUrl: String,
        fileName: String,
        sizeBytes: Long,
        caption: String
    ) {
        mediaHost.removeAllViews()
        val label = if (mediaType == "video") "Video Clip" else "Photo"
        val sizeTxt = StatusHubManager.formatBytes(sizeBytes).ifBlank { "Data Saver" }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = UiHelpers.makeRoundedDrawable(
                this@StatusViewerActivity,
                Color.parseColor(ChristmasTheme.CARD_DARK),
                20,
                Color.parseColor(ChristmasTheme.BLOSSOM_PINK)
            )
            val p = UiHelpers.dp(this@StatusViewerActivity, 22)
            setPadding(p, p, p, p)
        }
        val tvIcon = TextView(this).apply {
            text = if (mediaType == "video") "🎬" else "🖼"
            textSize = 42f
        }
        val tvInfo = TextView(this).apply {
            text = "$label Status ($sizeTxt)\nZero auto-download enabled to protect your MBs."
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, UiHelpers.dp(this@StatusViewerActivity, 10), 0, UiHelpers.dp(this@StatusViewerActivity, 16))
        }
        val btnDl = TextView(this).apply {
            text = "⬇ Download & View ($sizeTxt)"
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = UiHelpers.makeRoundedDrawable(
                this@StatusViewerActivity,
                Color.parseColor(ChristmasTheme.HOLLY_EMERALD),
                16
            )
            setPadding(
                UiHelpers.dp(this@StatusViewerActivity, 22),
                UiHelpers.dp(this@StatusViewerActivity, 12),
                UiHelpers.dp(this@StatusViewerActivity, 22),
                UiHelpers.dp(this@StatusViewerActivity, 12)
            )
            setOnClickListener {
                if (!MediaRelayHelper.isDataAvailable(this@StatusViewerActivity)) {
                    Toast.makeText(this@StatusViewerActivity, "Connect mobile data or Wi-Fi to download", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                isEnabled = false
                text = "Downloading..."
                StatusHubManager.downloadStatusMediaOnDemand(
                    this@StatusViewerActivity,
                    statusId,
                    mediaUrl,
                    fileName
                ) { file ->
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        if (file != null) {
                            renderDownloadedMedia(file, mediaType, caption)
                        } else {
                            isEnabled = true
                            text = "Retry Download ($sizeTxt)"
                            Toast.makeText(this@StatusViewerActivity, "Download failed — check connection", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
        card.addView(tvIcon)
        card.addView(tvInfo)
        card.addView(btnDl)
        mediaHost.addView(card)

        if (caption.isNotBlank()) {
            tvStatusState.text = caption
            tvStatusState.visibility = View.VISIBLE
        }
    }

    private fun renderDownloadedMedia(file: File, mediaType: String, caption: String) {
        mediaHost.removeAllViews()
        if (mediaType == "video") {
            val vv = VideoView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.MATCH_PARENT
                )
                setVideoURI(Uri.fromFile(file))
                setOnPreparedListener { mp ->
                    mp.isLooping = true
                    start()
                }
                setOnClickListener {
                    if (isPlaying) pause() else start()
                }
            }
            videoView = vv
            mediaHost.addView(vv)
        } else {
            val iv = ImageView(this).apply {
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.MATCH_PARENT
                )
            }
            val bmp = BitmapFactory.decodeFile(file.absolutePath)
            if (bmp != null) {
                iv.setImageBitmap(bmp)
            }
            mediaHost.addView(iv)
        }
        if (caption.isNotBlank()) {
            tvStatusState.text = caption
            tvStatusState.visibility = View.VISIBLE
        }
    }

    override fun onDestroy() {
        try { videoView?.stopPlayback() } catch (_: Exception) {}
        super.onDestroy()
    }
}
