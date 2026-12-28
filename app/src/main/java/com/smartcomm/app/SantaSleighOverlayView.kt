package com.smartcomm.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Animated New Year 2027 Golden & Cyan Fireworks Celebration Overlay for incoming calls.
 * Plays bundled CC0 New Year fireworks + champagne toast audio gently behind the ringtone
 * (strictly respecting Silent/Vibrate mode and stopping immediately when answered/declined/ended).
 */
class SantaSleighOverlayView(context: Context) : View(context) {

    private data class FireworkParticle(
        var x: Float, var y: Float, var vx: Float, var vy: Float,
        val color: Int, var life: Float, val decay: Float, val radius: Float
    )

    private val d = resources.displayMetrics.density
    private fun dpF(v: Float): Float = v * d

    private val particles = mutableListOf<FireworkParticle>()
    private val rng = Random(System.currentTimeMillis())
    private val handler = Handler(Looper.getMainLooper())

    private var active = false
    private var burstPhase = 0f
    private var frameTick = 0

    private var fireworksPlayer: MediaPlayer? = null
    private var toastPlayer: MediaPlayer? = null
    private var fireworksResId: Int = 0
    private var toastResId: Int = 0
    private var audioResolved = false

    private val fwColors = intArrayOf(
        Color.rgb(245, 196, 81), Color.rgb(56, 189, 248), Color.rgb(254, 243, 199),
        Color.rgb(192, 132, 252), Color.rgb(16, 185, 129), Color.rgb(251, 113, 133)
    )

    private val sparkPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FEF3C7")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
        textSize = dpF(16f)
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F5C451")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
        textSize = dpF(11.5f)
    }

    private val animTick = object : Runnable {
        override fun run() {
            if (!active) return
            frameTick++
            burstPhase += 0.032f
            if (width > 0 && height > 0 && (frameTick == 1 || frameTick % 38 == 0)) {
                spawnFireworkBurst(width * (0.16f + rng.nextFloat() * 0.68f), height * (0.14f + rng.nextFloat() * 0.48f))
            }
            val it = particles.iterator()
            while (it.hasNext()) {
                val p = it.next()
                p.x += p.vx; p.y += p.vy
                p.vx *= 0.965f; p.vy = p.vy * 0.965f + dpF(0.055f)
                p.life -= p.decay
                if (p.life <= 0f) it.remove()
            }
            invalidate()
            handler.postDelayed(this, 28L)
        }
    }

    private fun spawnFireworkBurst(cx: Float, cy: Float) {
        val primary = fwColors[rng.nextInt(fwColors.size)]
        val secondary = fwColors[rng.nextInt(fwColors.size)]
        for (i in 0 until 28) {
            val angle = (2.0 * Math.PI * i / 28) + (rng.nextDouble() - 0.5) * 0.16
            val speed = dpF(1.8f + rng.nextFloat() * 3.4f)
            particles.add(
                FireworkParticle(
                    cx, cy, (cos(angle) * speed).toFloat(), (sin(angle) * speed).toFloat(),
                    if (i % 3 == 0) secondary else primary, 1.0f, 0.022f + rng.nextFloat() * 0.016f, dpF(1.6f + rng.nextFloat() * 1.9f)
                )
            )
        }
    }

    fun startFlightWithLaugh() {
        if (active) return
        active = true; frameTick = 0; burstPhase = 0f; particles.clear()
        visibility = VISIBLE
        resolveFestiveAudioResIds()
        if (ChristmasTheme.shouldPlayFestiveCallAudio(context) && isRingerNormal()) {
            startFireworksLoop()
            triggerChampagneToast()
        }
        handler.removeCallbacks(animTick)
        handler.post(animTick)
    }

    fun stopFlightAndLaugh() {
        active = false
        handler.removeCallbacks(animTick)
        particles.clear()
        stopAllFestiveAudioNow()
        visibility = GONE
        invalidate()
    }

    fun releaseResources() { stopFlightAndLaugh() }

    private fun resolveFestiveAudioResIds() {
        if (audioResolved) return
        audioResolved = true
        fireworksResId = try { resources.getIdentifier("newyear_fireworks", "raw", context.packageName) } catch (_: Exception) { 0 }
        toastResId = try { resources.getIdentifier("newyear_toast", "raw", context.packageName) } catch (_: Exception) { 0 }
    }

    private fun isRingerNormal(): Boolean {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        return am?.ringerMode == AudioManager.RINGER_MODE_NORMAL
    }

    private fun startFireworksLoop() {
        if (fireworksResId == 0 || fireworksPlayer != null) return
        try {
            val afd = context.resources.openRawResourceFd(fireworksResId) ?: return
            fireworksPlayer = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                afd.close()
                isLooping = true
                setVolume(0.55f, 0.55f)
                setOnErrorListener { player, _, _ ->
                    try { player.release() } catch (_: Exception) {}
                    if (fireworksPlayer === player) fireworksPlayer = null
                    true
                }
                prepare(); start()
            }
        } catch (_: Exception) { stopFireworksNow() }
    }

    private fun triggerChampagneToast() {
        if (toastResId == 0 || !active) return
        stopToastNow()
        try {
            val afd = context.resources.openRawResourceFd(toastResId) ?: return
            toastPlayer = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                afd.close()
                isLooping = false
                setVolume(0.78f, 0.78f)
                setOnCompletionListener { player ->
                    try { player.release() } catch (_: Exception) {}
                    if (toastPlayer === player) toastPlayer = null
                }
                setOnErrorListener { player, _, _ ->
                    try { player.release() } catch (_: Exception) {}
                    if (toastPlayer === player) toastPlayer = null
                    true
                }
                prepare(); start()
            }
        } catch (_: Exception) { stopToastNow() }
    }

    private fun stopFireworksNow() {
        val mp = fireworksPlayer; fireworksPlayer = null
        try { mp?.stop() } catch (_: Exception) {}
        try { mp?.release() } catch (_: Exception) {}
    }

    private fun stopToastNow() {
        val mp = toastPlayer; toastPlayer = null
        try { mp?.stop() } catch (_: Exception) {}
        try { mp?.release() } catch (_: Exception) {}
    }

    private fun stopAllFestiveAudioNow() { stopFireworksNow(); stopToastNow() }
    override fun onDetachedFromWindow() { stopFlightAndLaugh(); super.onDetachedFromWindow() }
    override fun onTouchEvent(event: MotionEvent?): Boolean = false

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!active || width <= 0 || height <= 0) return
        for (p in particles) {
            val a = (p.life * 240f).toInt().coerceIn(0, 255)
            sparkPaint.color = Color.argb(a, Color.red(p.color), Color.green(p.color), Color.blue(p.color))
            canvas.drawCircle(p.x, p.y, p.radius * (0.5f + 0.5f * p.life), sparkPaint)
            sparkPaint.color = Color.argb((a * 0.45f).toInt(), 254, 243, 199)
            sparkPaint.strokeWidth = p.radius * 0.65f
            canvas.drawLine(p.x, p.y, p.x - p.vx * 2.4f, p.y - p.vy * 2.4f, sparkPaint)
        }
        val pulse = 0.72f + 0.28f * sin(burstPhase.toDouble()).toFloat()
        titlePaint.alpha = (pulse * 225f).toInt().coerceIn(80, 240)
        subPaint.alpha = (pulse * 195f).toInt().coerceIn(70, 220)
        canvas.drawText("✨ 2027 ✨", width / 2f, dpF(26f), titlePaint)
        canvas.drawText("HAPPY NEW YEAR", width / 2f, dpF(42f), subPaint)
    }
}
