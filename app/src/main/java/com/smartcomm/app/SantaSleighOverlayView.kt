package com.smartcomm.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.media.MediaPlayer
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class SantaSleighOverlayView(context: Context) : View(context) {

    private data class Sparkle(
        val x: Float,
        val y: Float,
        val birthTime: Long,
        val radius: Float,
        val isGold: Boolean
    )

    private val d = resources.displayMetrics.density
    private fun dpF(v: Float): Float = v * d

    private var flightProgress = 0f // 0f (bottom-left above slider) -> 1f (top-right near incoming caller)
    private var gallopPhase = 0f
    private var isAnimating = false
    private var lastPassIndex = -1
    private var flightAnimator: ValueAnimator? = null
    private val sparkles = ArrayDeque<Sparkle>(48)

    // Real studio-recorded CC0 Christmas Ringtone + Human Santa Laugh players (strictly respect Silent/Vibrate)
    @Volatile
    private var laughPlayer: MediaPlayer? = null
    @Volatile
    private var ringtonePlayer: MediaPlayer? = null
    private var laughResId: Int = 0
    private var ringtoneResId: Int = 0
    private var audioResResolved = false

    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val reinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FDE68A")
        style = Paint.Style.STROKE
        strokeWidth = dpF(1.3f)
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val laughTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FEF08A")
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    fun startFlightWithLaugh() {
        if (isAnimating) return
        isAnimating = true
        visibility = VISIBLE
        lastPassIndex = -1
        sparkles.clear()

        if (ChristmasTheme.shouldPlayFestiveCallAudio(context)) {
            startChristmasRingtoneLoop()
        }

        flightAnimator?.cancel()
        flightAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 6200L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                if (!isAnimating) return@addUpdateListener
                val p = anim.animatedValue as Float
                if (p < flightProgress) {
                    sparkles.clear()
                    if (ChristmasTheme.shouldPlayFestiveCallAudio(context)) {
                        triggerSantaLaughBehindRingtone()
                    }
                } else if (lastPassIndex == -1 && p > 0.04f) {
                    lastPassIndex = 0
                    if (ChristmasTheme.shouldPlayFestiveCallAudio(context)) {
                        triggerSantaLaughBehindRingtone()
                    }
                }
                flightProgress = p
                gallopPhase = (gallopPhase + 0.24f) % (2f * PI.toFloat())
                invalidate()
            }
            start()
        }
    }

    fun stopFlightAndLaugh() {
        isAnimating = false
        flightAnimator?.cancel()
        flightAnimator = null
        sparkles.clear()
        stopAllFestiveAudioNow()
        visibility = INVISIBLE
    }

    fun releaseResources() {
        stopFlightAndLaugh()
    }

    private fun resolveFestiveAudioResIds() {
        if (!audioResResolved) {
            audioResResolved = true
            laughResId = try {
                resources.getIdentifier("santa_laugh", "raw", context.packageName)
            } catch (_: Exception) {
                0
            }
            ringtoneResId = try {
                resources.getIdentifier("christmas_ringtone", "raw", context.packageName)
            } catch (_: Exception) {
                0
            }
        }
    }

    private fun isRingerNormal(): Boolean {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return am.ringerMode == AudioManager.RINGER_MODE_NORMAL
    }

    private fun startChristmasRingtoneLoop() {
        if (!isAnimating || !isRingerNormal()) return
        resolveFestiveAudioResIds()
        if (ringtoneResId == 0 || ringtonePlayer != null) return
        try {
            val afd = context.resources.openRawResourceFd(ringtoneResId) ?: return
            val mp = MediaPlayer().apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                }
                setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                afd.close()
                isLooping = true
                setVolume(0.55f, 0.55f) // Festive Christmas melody/bells cleanly blended during ringing
                setOnErrorListener { player, _, _ ->
                    try { player.release() } catch (_: Exception) {}
                    if (ringtonePlayer === player) ringtonePlayer = null
                    true
                }
                prepare()
                start()
            }
            ringtonePlayer = mp
        } catch (_: Exception) {
            stopRingtonePlayerNow()
        }
    }

    private fun triggerSantaLaughBehindRingtone() {
        if (!isAnimating || !isRingerNormal()) return
        resolveFestiveAudioResIds()
        if (laughResId == 0) return

        stopLaughPlayerNow()
        try {
            val afd = context.resources.openRawResourceFd(laughResId) ?: return
            val mp = MediaPlayer().apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                }
                setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                afd.close()
                setVolume(0.84f, 0.84f) // Clear real human Santa "Ho! Ho! Ho!" over the Christmas ringtone
                setOnCompletionListener { player ->
                    try { player.release() } catch (_: Exception) {}
                    if (laughPlayer === player) laughPlayer = null
                }
                setOnErrorListener { player, _, _ ->
                    try { player.release() } catch (_: Exception) {}
                    if (laughPlayer === player) laughPlayer = null
                    true
                }
                prepare()
                start()
            }
            laughPlayer = mp
        } catch (_: Exception) {
            stopLaughPlayerNow()
        }
    }

    private fun stopLaughPlayerNow() {
        val mp = laughPlayer
        laughPlayer = null
        if (mp != null) {
            try { if (mp.isPlaying) mp.stop() } catch (_: Exception) {}
            try { mp.release() } catch (_: Exception) {}
        }
    }

    private fun stopRingtonePlayerNow() {
        val mp = ringtonePlayer
        ringtonePlayer = null
        if (mp != null) {
            try { if (mp.isPlaying) mp.stop() } catch (_: Exception) {}
            try { mp.release() } catch (_: Exception) {}
        }
    }

    private fun stopAllFestiveAudioNow() {
        stopLaughPlayerNow()
        stopRingtonePlayerNow()
    }

    override fun onDetachedFromWindow() {
        stopFlightAndLaugh()
        super.onDetachedFromWindow()
    }

    private fun flightPoint(t: Float, w: Float, h: Float): Pair<Float, Float> {
        // Curved ascent from bottom-left (just above left of slider) -> top-right (just below "INCOMING CALL...")
        val startX = -dpF(78f)
        val endX = w + dpF(95f)
        val x = startX + (endX - startX) * t

        val startY = h * 0.84f
        val endY = h * 0.16f
        val baseLineY = startY + (endY - startY) * t
        val gracefulWave = sin(t * PI * 1.35).toFloat() * (h * 0.10f)
        val y = baseLineY - gracefulWave
        return Pair(x, y)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!isAnimating || width <= 0 || height <= 0) return

        val w = width.toFloat()
        val h = height.toFloat()
        val now = System.currentTimeMillis()

        // Smooth fade-in at entry and fade-out as Santa flies off top-right
        val alphaFactor = when {
            flightProgress < 0.08f -> (flightProgress / 0.08f).coerceIn(0f, 1f)
            flightProgress > 0.88f -> ((1f - flightProgress) / 0.12f).coerceIn(0f, 1f)
            else -> 1f
        }
        val masterAlpha = (alphaFactor * 255f).toInt().coerceIn(0, 255)

        val (sleighX, sleighY) = flightPoint(flightProgress, w, h)
        val (aheadX, aheadY) = flightPoint((flightProgress + 0.02f).coerceAtMost(1f), w, h)
        val angleRad = kotlin.math.atan2((aheadY - sleighY).toDouble(), (aheadX - sleighX).toDouble())
        val angleDeg = Math.toDegrees(angleRad).toFloat().coerceIn(-35f, 10f)

        // Spawn golden stardust behind the sleigh runners
        if (sparkles.size < 44 && flightProgress in 0.03f..0.95f) {
            val jitterY = sin(gallopPhase * 2.3f) * dpF(6f)
            sparkles.addLast(
                Sparkle(
                    x = sleighX - dpF(26f),
                    y = sleighY + dpF(8f) + jitterY,
                    birthTime = now,
                    radius = dpF(1.6f + (now % 3) * 0.7f),
                    isGold = (now % 2L == 0L)
                )
            )
        }
        while (sparkles.isNotEmpty() && now - sparkles.first().birthTime > 1250L) {
            sparkles.removeFirst()
        }

        // 1. Draw Shimmering Stardust Trail
        for (sp in sparkles) {
            val life = 1f - ((now - sp.birthTime) / 1250f).coerceIn(0f, 1f)
            val a = (life * masterAlpha * 0.85f).toInt().coerceIn(0, 220)
            trailPaint.color = if (sp.isGold) Color.argb(a, 253, 224, 71) else Color.argb(a, 224, 242, 254)
            canvas.drawCircle(sp.x, sp.y, sp.radius * (0.4f + 0.6f * life), trailPaint)
        }

        // 2. Draw Floating "Ha! Ha! Ha!" Text Sparkles trailing gently behind Santa
        if (flightProgress in 0.12f..0.85f) {
            val laughWave = sin(flightProgress * PI * 4.0).toFloat()
            val textAlpha = ((0.55f + 0.45f * kotlin.math.abs(laughWave)) * masterAlpha).toInt().coerceIn(0, 240)
            laughTextPaint.textSize = dpF(11.5f)
            laughTextPaint.color = Color.argb(textAlpha, 254, 240, 138)
            canvas.drawText(
                "Ha! Ha! Ha!",
                sleighX - dpF(36f),
                sleighY - dpF(26f) - (laughWave * dpF(4f)),
                laughTextPaint
            )
            laughTextPaint.textSize = dpF(9f)
            laughTextPaint.color = Color.argb((textAlpha * 0.80f).toInt(), 224, 242, 254)
            canvas.drawText(
                "Ho! Ho!",
                sleighX - dpF(66f),
                sleighY - dpF(14f) + (laughWave * dpF(3f)),
                laughTextPaint
            )
        }

        // 3. Draw Complete Sleigh + Santa + 2 Galloping Reindeer oriented along the flight arc
        canvas.save()
        canvas.translate(sleighX, sleighY)
        canvas.rotate(angleDeg)

        // Subtle warm golden aura behind sleigh
        fillPaint.shader = RadialGradient(
            dpF(18f), 0f, dpF(64f),
            intArrayOf(Color.argb((masterAlpha * 0.28f).toInt(), 253, 224, 71), Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(dpF(18f), 0f, dpF(64f), fillPaint)
        fillPaint.shader = null

        // Draw Golden Reins connecting Santa's hands to both reindeer
        reinPaint.alpha = (masterAlpha * 0.85f).toInt()
        val reinPath = Path().apply {
            moveTo(dpF(8f), -dpF(8f))
            quadTo(dpF(34f), -dpF(2f), dpF(56f), -dpF(10f))
            quadTo(dpF(74f), -dpF(6f), dpF(92f), -dpF(12f))
        }
        canvas.drawPath(reinPath, reinPaint)

        // Draw 2 Galloping Reindeer in front of the sleigh
        drawReindeer(canvas, dpF(54f), -dpF(2f), gallopPhase, isRudolph = false, masterAlpha = masterAlpha)
        drawReindeer(canvas, dpF(90f), -dpF(5f), gallopPhase + 1.35f, isRudolph = true, masterAlpha = masterAlpha)

        // Draw Ornate Crimson & Gold Sleigh + Santa Claus sitting inside
        drawSantaAndSleigh(canvas, masterAlpha)

        canvas.restore()
    }

    private fun drawSantaAndSleigh(canvas: Canvas, masterAlpha: Int) {
        // Gift Sack overflowing in the back of the sleigh
        fillPaint.color = Color.argb(masterAlpha, 16, 185, 129) // Festive emerald gift sack
        canvas.drawCircle(-dpF(18f), -dpF(10f), dpF(10f), fillPaint)
        fillPaint.color = Color.argb(masterAlpha, 251, 191, 36) // Gold parcel peeking out
        canvas.drawRect(-dpF(24f), -dpF(21f), -dpF(14f), -dpF(13f), fillPaint)
        fillPaint.color = Color.argb(masterAlpha, 220, 38, 38) // Classic red Christmas gift
        canvas.drawRect(-dpF(15f), -dpF(20f), -dpF(7f), -dpF(12f), fillPaint)

        // Santa's Red Coat Torso sitting proudly in sleigh
        fillPaint.color = Color.argb(masterAlpha, 220, 38, 38)
        canvas.drawRoundRect(RectF(-dpF(10f), -dpF(18f), dpF(8f), -dpF(1f)), dpF(6f), dpF(6f), fillPaint)

        // Santa's Waving Arm (waves cheerfully up & down as he flies!)
        val waveLift = sin(gallopPhase * 1.4f) * dpF(4f)
        strokePaint.color = Color.argb(masterAlpha, 220, 38, 38)
        strokePaint.strokeWidth = dpF(4.2f)
        canvas.drawLine(-dpF(4f), -dpF(13f), -dpF(12f), -dpF(23f) - waveLift, strokePaint)
        // White mitten
        fillPaint.color = Color.argb(masterAlpha, 255, 255, 255)
        canvas.drawCircle(-dpF(12.5f), -dpF(24f) - waveLift, dpF(2.8f), fillPaint)

        // Santa's Head + Rosy Face
        fillPaint.color = Color.argb(masterAlpha, 254, 215, 170)
        canvas.drawCircle(dpF(0f), -dpF(23f), dpF(5.5f), fillPaint)

        // Fluffy White Beard
        fillPaint.color = Color.argb(masterAlpha, 255, 255, 255)
        val beard = Path().apply {
            moveTo(-dpF(4f), -dpF(22f))
            quadTo(dpF(2f), -dpF(11f), dpF(7.5f), -dpF(19f))
            close()
        }
        canvas.drawPath(beard, fillPaint)

        // Iconic Red Santa Hat + White Brim + Trailing White Pom-Pom
        fillPaint.color = Color.argb(masterAlpha, 220, 38, 38)
        val hat = Path().apply {
            moveTo(-dpF(5.5f), -dpF(26.5f))
            quadTo(-dpF(2f), -dpF(37f), -dpF(13f), -dpF(31f))
            lineTo(dpF(5.5f), -dpF(26.5f))
            close()
        }
        canvas.drawPath(hat, fillPaint)
        fillPaint.color = Color.argb(masterAlpha, 255, 255, 255)
        canvas.drawRoundRect(RectF(-dpF(6.5f), -dpF(28.5f), dpF(6.5f), -dpF(25f)), dpF(2f), dpF(2f), fillPaint)
        canvas.drawCircle(-dpF(13.5f), -dpF(31f), dpF(2.6f), fillPaint)

        // Crimson Sleigh Body
        fillPaint.color = Color.argb(masterAlpha, 190, 18, 60)
        val body = Path().apply {
            moveTo(-dpF(28f), -dpF(11f))
            lineTo(-dpF(22f), dpF(6f))
            lineTo(dpF(16f), dpF(6f))
            quadTo(dpF(26f), dpF(4f), dpF(28f), -dpF(8f))
            quadTo(dpF(21f), -dpF(3f), dpF(12f), -dpF(5f))
            lineTo(-dpF(10f), -dpF(5f))
            quadTo(-dpF(22f), -dpF(6f), -dpF(28f), -dpF(11f))
            close()
        }
        canvas.drawPath(body, fillPaint)

        // Gold Sleigh Trim Rim
        strokePaint.color = Color.argb(masterAlpha, 251, 191, 36)
        strokePaint.strokeWidth = dpF(2.0f)
        canvas.drawPath(body, strokePaint)

        // Curved Golden Sleigh Runners + Struts
        strokePaint.color = Color.argb(masterAlpha, 253, 224, 71)
        strokePaint.strokeWidth = dpF(2.2f)
        val runner = Path().apply {
            moveTo(-dpF(27f), dpF(11f))
            lineTo(dpF(22f), dpF(11f))
            quadTo(dpF(33f), dpF(10f), dpF(32f), dpF(1f))
        }
        canvas.drawPath(runner, strokePaint)
        canvas.drawLine(-dpF(14f), dpF(6f), -dpF(14f), dpF(11f), strokePaint)
        canvas.drawLine(dpF(10f), dpF(6f), dpF(10f), dpF(11f), strokePaint)
    }

    private fun drawReindeer(
        canvas: Canvas,
        rx: Float,
        ry: Float,
        phase: Float,
        isRudolph: Boolean,
        masterAlpha: Int
    ) {
        val bounceY = sin(phase) * dpF(3.5f)
        val legSwing = sin(phase) * dpF(7.5f)
        val cx = rx
        val cy = ry + bounceY

        // Animated Bounding Legs
        strokePaint.color = Color.argb(masterAlpha, 146, 94, 54)
        strokePaint.strokeWidth = dpF(2.2f)
        // Hind legs
        canvas.drawLine(cx - dpF(8f), cy + dpF(2f), cx - dpF(13f) - legSwing * 0.7f, cy + dpF(12f), strokePaint)
        canvas.drawLine(cx - dpF(5f), cy + dpF(2f), cx - dpF(7f) + legSwing * 0.6f, cy + dpF(12f), strokePaint)
        // Front legs
        canvas.drawLine(cx + dpF(7f), cy + dpF(1f), cx + dpF(13f) + legSwing * 0.8f, cy + dpF(10f), strokePaint)
        canvas.drawLine(cx + dpF(5f), cy + dpF(2f), cx + dpF(8f) - legSwing * 0.6f, cy + dpF(11f), strokePaint)

        // Deer Body & Neck
        fillPaint.color = Color.argb(masterAlpha, 180, 120, 72)
        canvas.drawOval(RectF(cx - dpF(11f), cy - dpF(5f), cx + dpF(10f), cy + dpF(4.5f)), fillPaint)
        // Small fluffy tail
        fillPaint.color = Color.argb(masterAlpha, 254, 243, 199)
        canvas.drawCircle(cx - dpF(11.5f), cy - dpF(2f), dpF(2.2f), fillPaint)

        // Neck + Head
        fillPaint.color = Color.argb(masterAlpha, 180, 120, 72)
        val neckHead = Path().apply {
            moveTo(cx + dpF(5f), cy - dpF(2f))
            lineTo(cx + dpF(11f), cy - dpF(12f))
            lineTo(cx + dpF(17f), cy - dpF(11f))
            lineTo(cx + dpF(15f), cy - dpF(7f))
            lineTo(cx + dpF(10f), cy + dpF(1f))
            close()
        }
        canvas.drawPath(neckHead, fillPaint)

        // Festive Crimson Harness Collar
        strokePaint.color = Color.argb(masterAlpha, 239, 68, 68)
        strokePaint.strokeWidth = dpF(2.0f)
        canvas.drawLine(cx + dpF(5f), cy - dpF(5f), cx + dpF(9f), cy + dpF(2f), strokePaint)

        // Branching Golden-Brown Antlers
        strokePaint.color = Color.argb(masterAlpha, 253, 230, 138)
        strokePaint.strokeWidth = dpF(1.4f)
        canvas.drawLine(cx + dpF(10f), cy - dpF(12f), cx + dpF(7f), cy - dpF(20f), strokePaint)
        canvas.drawLine(cx + dpF(8.5f), cy - dpF(16f), cx + dpF(12f), cy - dpF(19f), strokePaint)
        canvas.drawLine(cx + dpF(12f), cy - dpF(12f), cx + dpF(13f), cy - dpF(19f), strokePaint)

        // Rudolph's Glowing Red Nose on the Lead Reindeer!
        if (isRudolph) {
            fillPaint.color = Color.argb((masterAlpha * 0.45f).toInt(), 255, 65, 85)
            canvas.drawCircle(cx + dpF(17.5f), cy - dpF(10.5f), dpF(5.5f), fillPaint)
            fillPaint.color = Color.argb(masterAlpha, 255, 50, 75)
            canvas.drawCircle(cx + dpF(17.5f), cy - dpF(10.5f), dpF(2.4f), fillPaint)
        }
    }
}
