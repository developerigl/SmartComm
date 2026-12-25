package com.smartcomm.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class FuturisticCallSliderView(
    context: Context,
    private val onAnswerTriggered: () -> Unit,
    private val onDeclineTriggered: () -> Unit
) : View(context) {

    private val density = resources.displayMetrics.density
    private fun dpF(v: Float): Float = v * density

    private var pulsePhase = 0f
    private var orbitAngle = 0f
    private var dragFraction = 0f // -1f = DECLINE (left), +1f = ANSWER (right)
    private var isDragging = false
    private var actionCommitted = false
    private var lockHapticFired = false
    private var touchStartX = 0f

    private var pulseAnimator: ValueAnimator? = null
    private var snapAnimator: ValueAnimator? = null

    private val trackRect = RectF()
    private val trackBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trackBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(1.6f)
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val chevronPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(2.4f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val orbitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(1.8f)
    }
    private val ringTargetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(2.2f)
    }
    private val coreFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val coreStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(2.2f)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val phoneIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = dpF(2.8f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    init {
        isClickable = true
        isFocusable = true
    }

    fun resetSlider() {
        actionCommitted = false
        isDragging = false
        lockHapticFired = false
        dragFraction = 0f
        snapAnimator?.cancel()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startAmbientAnimations()
    }

    override fun onDetachedFromWindow() {
        pulseAnimator?.cancel()
        snapAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    private fun startAmbientAnimations() {
        pulseAnimator?.cancel()
        pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2200L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                pulsePhase = anim.animatedValue as Float
                orbitAngle = (orbitAngle + 2.4f) % 360f
                invalidate()
            }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredH = dpF(132f).toInt()
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, resolveSize(desiredH, heightMeasureSpec))
    }

    private fun maxTravelPx(): Float {
        val trackH = dpF(80f)
        val orbRadius = trackH * 0.42f
        val margin = dpF(12f)
        return ((width / 2f) - margin - orbRadius).coerceAtLeast(dpF(48f))
    }

    private fun triggerHaptic(ms: Long, amp: Int) {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(ms, amp.coerceIn(1, 255)))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(ms)
            }
        } catch (_: Exception) {
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (actionCommitted) return true
        val cx = width / 2f
        val cy = height * 0.46f
        val orbRadius = dpF(36f)
        val travel = maxTravelPx()

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Anti-pocket guard: touch MUST start directly on the central core orb
                val dx = event.x - (cx + dragFraction * travel)
                val dy = event.y - cy
                if (dx * dx + dy * dy <= (orbRadius * 1.45f) * (orbRadius * 1.45f)) {
                    snapAnimator?.cancel()
                    isDragging = true
                    lockHapticFired = false
                    touchStartX = event.x
                    parent?.requestDisallowInterceptTouchEvent(true)
                    triggerHaptic(18L, 120)
                    invalidate()
                    return true
                }
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!isDragging) return false
                val deltaX = event.x - touchStartX
                dragFraction = (deltaX / travel).coerceIn(-1f, 1f)
                if (abs(dragFraction) >= 0.78f && !lockHapticFired) {
                    lockHapticFired = true
                    triggerHaptic(32L, 220)
                } else if (abs(dragFraction) < 0.72f) {
                    lockHapticFired = false
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!isDragging) return false
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                if (dragFraction >= 0.78f) {
                    actionCommitted = true
                    dragFraction = 1f
                    triggerHaptic(55L, 255)
                    invalidate()
                    postDelayed({ onAnswerTriggered() }, 110L)
                } else if (dragFraction <= -0.78f) {
                    actionCommitted = true
                    dragFraction = -1f
                    triggerHaptic(55L, 255)
                    invalidate()
                    postDelayed({ onDeclineTriggered() }, 110L)
                } else {
                    animateSnapBack()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun animateSnapBack() {
        snapAnimator?.cancel()
        val start = dragFraction
        snapAnimator = ValueAnimator.ofFloat(start, 0f).apply {
            duration = 280L
            interpolator = DecelerateInterpolator(2.2f)
            addUpdateListener {
                dragFraction = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        val cx = width / 2f
        val cy = height * 0.46f
        val trackH = dpF(80f)
        val halfH = trackH / 2f
        val margin = dpF(8f)
        val travel = maxTravelPx()
        val orbX = cx + dragFraction * travel
        val orbR = dpF(33f)

        val rightBias = dragFraction.coerceAtLeast(0f)
        val leftBias = (-dragFraction).coerceAtLeast(0f)

        trackRect.set(margin, cy - halfH, width - margin, cy + halfH)
        trackBgPaint.shader = LinearGradient(
            trackRect.left, cy, trackRect.right, cy,
            intArrayOf(
                Color.argb((175 + 65 * leftBias).toInt(), 58, 12, 24),
                Color.argb(230, 12, 18, 28),
                Color.argb((175 + 65 * rightBias).toInt(), 8, 52, 42)
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(trackRect, halfH, halfH, trackBgPaint)

        trackBorderPaint.shader = LinearGradient(
            trackRect.left, cy, trackRect.right, cy,
            intArrayOf(
                Color.argb((110 + 145 * leftBias).toInt(), 255, 59, 92),
                Color.argb(135, 244, 143, 177),
                Color.argb((110 + 145 * rightBias).toInt(), 16, 232, 162)
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(trackRect, halfH, halfH, trackBorderPaint)

        if (abs(dragFraction) > 0.03f) {
            val beamColor = if (dragFraction > 0f) Color.rgb(16, 232, 162) else Color.rgb(255, 59, 92)
            val beamAlpha = (50 + 150 * abs(dragFraction)).toInt().coerceIn(0, 220)
            glowPaint.shader = LinearGradient(
                cx, cy, orbX, cy,
                Color.argb(15, Color.red(beamColor), Color.green(beamColor), Color.blue(beamColor)),
                Color.argb(beamAlpha, Color.red(beamColor), Color.green(beamColor), Color.blue(beamColor)),
                Shader.TileMode.CLAMP
            )
            val leftBeam = min(cx, orbX)
            val rightBeam = if (cx > orbX) cx else orbX
            canvas.drawRoundRect(
                leftBeam,
                cy - dpF(16f),
                rightBeam,
                cy + dpF(16f),
                dpF(16f),
                dpF(16f),
                glowPaint
            )
            glowPaint.shader = null
        }

        val leftTargetX = cx - travel
        val rightTargetX = cx + travel
        val targetR = dpF(25f)

        ringTargetPaint.color = Color.argb((120 + 135 * leftBias).toInt(), 255, 65, 95)
        ringTargetPaint.strokeWidth = dpF(2f + 1.8f * leftBias)
        canvas.drawCircle(leftTargetX, cy, targetR + dpF(4f * leftBias), ringTargetPaint)
        textPaint.textSize = dpF(11f)
        textPaint.color = Color.argb((170 + 85 * leftBias).toInt(), 255, 130, 150)
        canvas.drawText("✕", leftTargetX, cy + dpF(4f), textPaint)

        ringTargetPaint.color = Color.argb((120 + 135 * rightBias).toInt(), 16, 235, 165)
        ringTargetPaint.strokeWidth = dpF(2f + 1.8f * rightBias)
        canvas.drawCircle(rightTargetX, cy, targetR + dpF(4f * rightBias), ringTargetPaint)
        textPaint.textSize = dpF(12f)
        textPaint.color = Color.argb((170 + 85 * rightBias).toInt(), 110, 255, 205)
        canvas.drawText("✓", rightTargetX, cy + dpF(4.5f), textPaint)

        val chevronCount = 3
        val span = (travel - orbR - targetR).coerceAtLeast(dpF(20f))
        for (i in 0 until chevronCount) {
            val wave = ((pulsePhase * 3f + i * 0.33f) % 1f)
            val alphaWave = (sin(wave * Math.PI).toFloat() * 190f).toInt().coerceIn(28, 210)
            val frac = (i + 1f) / (chevronCount + 1f)

            val rx = cx + orbR * 0.9f + span * frac
            if (rx > orbX + orbR * 0.7f) {
                chevronPaint.color = Color.argb(
                    (alphaWave * (1f - leftBias * 0.8f)).toInt(),
                    20, 235, 170
                )
                drawChevron(canvas, rx, cy, dpF(6.5f), pointingRight = true)
            }

            val lx = cx - orbR * 0.9f - span * frac
            if (lx < orbX - orbR * 0.7f) {
                chevronPaint.color = Color.argb(
                    (alphaWave * (1f - rightBias * 0.8f)).toInt(),
                    255, 70, 105
                )
                drawChevron(canvas, lx, cy, dpF(6.5f), pointingRight = false)
            }
        }

        if (!isDragging && !actionCommitted) {
            val rippleR = orbR + dpF(24f) * pulsePhase
            val rippleA = ((1f - pulsePhase) * 115f).toInt().coerceIn(0, 120)
            orbitPaint.pathEffect = null
            orbitPaint.color = Color.argb(rippleA, 56, 189, 248)
            canvas.drawCircle(orbX, cy, rippleR, orbitPaint)
        }

        val accentColor = when {
            rightBias > 0.15f -> Color.rgb(16, 235, 165)
            leftBias > 0.15f -> Color.rgb(255, 59, 92)
            else -> Color.rgb(244, 143, 177)
        }

        canvas.save()
        canvas.rotate(orbitAngle, orbX, cy)
        orbitPaint.color = Color.argb(190, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
        orbitPaint.pathEffect = DashPathEffect(floatArrayOf(dpF(10f), dpF(7f)), 0f)
        canvas.drawCircle(orbX, cy, orbR + dpF(5f), orbitPaint)
        canvas.restore()

        canvas.save()
        canvas.rotate(-orbitAngle * 1.4f, orbX, cy)
        orbitPaint.color = Color.argb(120, 255, 255, 255)
        orbitPaint.pathEffect = DashPathEffect(floatArrayOf(dpF(5f), dpF(11f)), 0f)
        canvas.drawCircle(orbX, cy, orbR - dpF(5f), orbitPaint)
        canvas.restore()
        orbitPaint.pathEffect = null

        coreFillPaint.shader = RadialGradient(
            orbX - dpF(6f), cy - dpF(6f), orbR * 1.35f,
            intArrayOf(
                Color.argb(255, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)),
                Color.parseColor("#0D1B2A")
            ),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(orbX, cy, orbR, coreFillPaint)
        coreStrokePaint.color = Color.argb(235, 255, 255, 255)
        canvas.drawCircle(orbX, cy, orbR, coreStrokePaint)

        canvas.save()
        val tilt = when {
            rightBias > 0.05f -> -25f * rightBias
            leftBias > 0.05f -> 135f * leftBias
            else -> sin(pulsePhase * Math.PI * 4.0).toFloat() * 7f
        }
        canvas.rotate(tilt, orbX, cy)
        drawHandsetGlyph(canvas, orbX, cy, dpF(11f))
        canvas.restore()

        subTextPaint.textSize = dpF(11.5f)
        val hintText = when {
            rightBias >= 0.78f -> "RELEASE TO CONNECT CALL"
            leftBias >= 0.78f -> "RELEASE TO DECLINE CALL"
            rightBias > 0.12f -> "SLIDING TO ANSWER  >>>"
            leftBias > 0.12f -> "<<<  SLIDING TO DECLINE"
            else -> "<<< DECLINE   ❄   SLIDE CORE   ❄   ANSWER >>>"
        }
        subTextPaint.color = when {
            rightBias >= 0.78f -> Color.rgb(16, 235, 165)
            leftBias >= 0.78f -> Color.rgb(255, 85, 115)
            else -> Color.parseColor("#94A3B8")
        }
        canvas.drawText(hintText, cx, height - dpF(10f), subTextPaint)
    }

    private fun drawChevron(canvas: Canvas, x: Float, y: Float, size: Float, pointingRight: Boolean) {
        val dir = if (pointingRight) 1f else -1f
        val p = Path().apply {
            moveTo(x - dir * size * 0.6f, y - size)
            lineTo(x + dir * size * 0.6f, y)
            lineTo(x - dir * size * 0.6f, y + size)
        }
        canvas.drawPath(p, chevronPaint)
    }

    private fun drawHandsetGlyph(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val p = Path()
        val steps = 16
        for (i in 0..steps) {
            val angleDeg = 210.0 + (120.0 * i / steps)
            val rad = Math.toRadians(angleDeg)
            val px = cx + (cos(rad) * r).toFloat()
            val py = cy + (sin(rad) * r).toFloat() + dpF(3f)
            if (i == 0) p.moveTo(px, py) else p.lineTo(px, py)
        }
        canvas.drawPath(p, phoneIconPaint)
    }
}
