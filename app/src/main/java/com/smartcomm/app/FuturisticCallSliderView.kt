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
        strokeWidth = dpF(1.8f)
    }
    private val snowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val orbitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(2.0f)
        strokeCap = Paint.Cap.ROUND
    }
    private val coreFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val coreStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(2.2f)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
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
                orbitAngle = (orbitAngle + 2.2f) % 360f
                invalidate()
            }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredH = dpF(138f).toInt()
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, resolveSize(desiredH, heightMeasureSpec))
    }

    private fun maxTravelPx(): Float {
        val orbRadius = dpF(34f)
        val margin = dpF(14f)
        return ((width / 2f) - margin - orbRadius).coerceAtLeast(dpF(50f))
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
        val cy = height * 0.48f
        val orbRadius = dpF(38f)
        val travel = maxTravelPx()

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Anti-pocket guard: gesture ONLY starts if thumb touches the central glowing core orb
                val dx = event.x - (cx + dragFraction * travel)
                val dy = event.y - cy
                if (dx * dx + dy * dy <= (orbRadius * 1.40f) * (orbRadius * 1.40f)) {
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
        val cy = height * 0.48f
        val trackH = dpF(68f)
        val halfH = trackH / 2f
        val margin = dpF(12f)
        val travel = maxTravelPx()
        val orbX = cx + dragFraction * travel
        val orbR = dpF(30f)

        val rightBias = dragFraction.coerceAtLeast(0f)
        val leftBias = (-dragFraction).coerceAtLeast(0f)

        // 1. Frosted Dark Christmas Capsule Track (Deep Crimson-Coral Left -> Midnight -> Emerald-Cyan Right)
        trackRect.set(margin, cy - halfH, width - margin, cy + halfH)
        trackBgPaint.shader = LinearGradient(
            trackRect.left, cy, trackRect.right, cy,
            intArrayOf(
                Color.argb((225 + 30 * leftBias).toInt(), 73, 42, 57),
                Color.argb(235, 16, 25, 40),
                Color.argb((225 + 30 * rightBias).toInt(), 34, 75, 81)
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(trackRect, halfH, halfH, trackBgPaint)

        // Luminous Rim Border
        trackBorderPaint.shader = LinearGradient(
            trackRect.left, cy, trackRect.right, cy,
            intArrayOf(
                Color.argb((155 + 100 * leftBias).toInt(), 220, 38, 38),
                Color.argb(120, 186, 230, 253),
                Color.argb((150 + 105 * rightBias).toInt(), 45, 212, 191)
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(trackRect, halfH, halfH, trackBorderPaint)

        // 2. Crisp Frosted White Snow Caps Perched on Left & Right Top Edges of Capsule
        snowPaint.color = Color.argb(225, 240, 249, 255)
        val leftSnow = Path().apply {
            moveTo(margin + dpF(26f), cy - halfH + dpF(1f))
            quadTo(margin + dpF(58f), cy - halfH - dpF(7f), margin + dpF(88f), cy - halfH + dpF(1f))
            quadTo(margin + dpF(62f), cy - halfH + dpF(7f), margin + dpF(26f), cy - halfH + dpF(1f))
        }
        canvas.drawPath(leftSnow, snowPaint)

        val rightSnow = Path().apply {
            moveTo(width - margin - dpF(92f), cy - halfH + dpF(1f))
            quadTo(width - margin - dpF(56f), cy - halfH - dpF(7f), width - margin - dpF(24f), cy - halfH + dpF(1f))
            quadTo(width - margin - dpF(56f), cy - halfH + dpF(7f), width - margin - dpF(92f), cy - halfH + dpF(1f))
        }
        canvas.drawPath(rightSnow, snowPaint)

        // 3. Active Energy Beam when sliding
        if (abs(dragFraction) > 0.03f) {
            val beamColor = if (dragFraction > 0f) Color.rgb(45, 212, 191) else Color.rgb(220, 38, 38)
            val beamAlpha = (60 + 145 * abs(dragFraction)).toInt().coerceIn(0, 220)
            glowPaint.shader = LinearGradient(
                cx, cy, orbX, cy,
                Color.argb(20, Color.red(beamColor), Color.green(beamColor), Color.blue(beamColor)),
                Color.argb(beamAlpha, Color.red(beamColor), Color.green(beamColor), Color.blue(beamColor)),
                Shader.TileMode.CLAMP
            )
            val leftBeam = min(cx, orbX)
            val rightBeam = if (cx > orbX) cx else orbX
            canvas.drawRoundRect(
                leftBeam, cy - dpF(14f), rightBeam, cy + dpF(14f),
                dpF(14f), dpF(14f), glowPaint
            )
            glowPaint.shader = null
        }

        // 4. Crisp "<< DECLINE" (left) and "ANSWER >>" (right) Labels Inside Capsule
        labelPaint.textSize = dpF(12.5f)
        val leftLabelX = margin + (cx - margin - orbR) * 0.48f
        val rightLabelX = width - margin - (cx - margin - orbR) * 0.48f

        val declineAlpha = ((1f - rightBias * 0.85f) * 235f).toInt().coerceIn(30, 255)
        labelPaint.color = Color.argb(declineAlpha, 255, 195, 205)
        canvas.drawText("<< DECLINE", leftLabelX, cy + dpF(4.5f), labelPaint)

        val answerAlpha = ((1f - leftBias * 0.85f) * 235f).toInt().coerceIn(30, 255)
        labelPaint.color = Color.argb(answerAlpha, 167, 243, 208)
        canvas.drawText("ANSWER >>", rightLabelX, cy + dpF(4.5f), labelPaint)

        // 5. Delicate Holly & Blossom Sprigs at Bottom-Left & Top-Right Corners of Capsule (matching mockup)
        ChristmasTheme.drawBlossomFlower(canvas, margin + dpF(18f), cy + halfH - dpF(4f), dpF(8f), withHolly = true)
        ChristmasTheme.drawBlossomFlower(canvas, width - margin - dpF(18f), cy - halfH + dpF(4f), dpF(8f), withHolly = true)

        // 6. Dual Neon Cyan-and-Coral Rotating Orbital Arcs Around Core Orb
        val orbitR = orbR + dpF(8f)
        val orbitRect = RectF(orbX - orbitR, cy - orbitR, orbX + orbitR, cy + orbitR)

        canvas.save()
        canvas.rotate(orbitAngle, orbX, cy)
        orbitPaint.pathEffect = null
        orbitPaint.color = Color.argb(215, 56, 189, 248) // Ice Cyan Arc
        canvas.drawArc(orbitRect, -40f, 130f, false, orbitPaint)
        orbitPaint.color = Color.argb(225, 251, 191, 36) // Warm Christmas Gold Arc
        canvas.drawArc(orbitRect, 140f, 130f, false, orbitPaint)
        canvas.restore()

        // Outer subtle radar ripple when idle
        if (!isDragging && !actionCommitted) {
            val rippleR = orbR + dpF(22f) * pulsePhase
            val rippleA = ((1f - pulsePhase) * 95f).toInt().coerceIn(0, 100)
            orbitPaint.pathEffect = DashPathEffect(floatArrayOf(dpF(6f), dpF(6f)), 0f)
            orbitPaint.color = Color.argb(rippleA, 251, 191, 36)
            canvas.drawCircle(orbX, cy, rippleR, orbitPaint)
            orbitPaint.pathEffect = null
        }

        // 7. Translucent Cyan-to-Coral Frosted Glass Core Orb
        coreFillPaint.shader = RadialGradient(
            orbX - dpF(7f), cy - dpF(7f), orbR * 1.45f,
            intArrayOf(
                Color.parseColor("#E0F7FF"),
                when {
                    rightBias > 0.20f -> Color.parseColor("#14B8A6")
                    leftBias > 0.20f -> Color.parseColor("#DC2626")
                    else -> Color.parseColor("#38BDF8")
                },
                when {
                    rightBias > 0.20f -> Color.parseColor("#0F5E55")
                    leftBias > 0.20f -> Color.parseColor("#7F1D1D")
                    else -> Color.parseColor("#B45309")
                }
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(orbX, cy, orbR, coreFillPaint)

        coreStrokePaint.color = Color.argb(235, 240, 249, 255)
        canvas.drawCircle(orbX, cy, orbR, coreStrokePaint)

        // Subtle telemetry hint below capsule
        subTextPaint.textSize = dpF(11f)
        val hintText = when {
            rightBias >= 0.78f -> "RELEASE TO ANSWER CALL"
            leftBias >= 0.78f -> "RELEASE TO DECLINE CALL"
            else -> "Slide glowing orb right to answer • left to decline"
        }
        subTextPaint.color = when {
            rightBias >= 0.78f -> Color.parseColor("#5EEAD4")
            leftBias >= 0.78f -> Color.parseColor("#FCA5A5")
            else -> Color.parseColor("#94A3B8")
        }
        canvas.drawText(hintText, cx, height - dpF(6f), subTextPaint)
    }
}
