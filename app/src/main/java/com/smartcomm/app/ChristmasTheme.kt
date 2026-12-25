package com.smartcomm.app

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import kotlin.math.sin
import kotlin.random.Random

object ChristmasTheme {
    private const val PREFS = "smartcomm_christmas_theme"

    const val BG_NIGHT = "#0B111C"
    const val CARD_DARK = "#131C2B"
    const val CARD_STROKE = "#273852"
    const val FROST_WHITE = "#E2F1FF"
    const val BLOSSOM_PINK = "#F48FB1"
    const val BLOSSOM_CORAL = "#FB7185"
    const val HOLLY_EMERALD = "#10B981"
    const val ICE_CYAN = "#38BDF8"
    const val WARM_GOLD = "#FBBF24"

    fun isSnowfallEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean("snowfall_enabled", true)

    fun setSnowfallEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean("snowfall_enabled", enabled).apply()
    }

    fun attachGentleSnowfall(activity: Activity): ChristmasSnowfallView? {
        return try {
            val contentRoot = activity.findViewById<ViewGroup>(android.R.id.content) ?: return null
            val existing = contentRoot.findViewWithTag<ChristmasSnowfallView>("smartcomm_snowfall_overlay")
            if (existing != null) {
                existing.setSnowActive(isSnowfallEnabled(activity))
                return existing
            }
            val snow = ChristmasSnowfallView(activity).apply {
                tag = "smartcomm_snowfall_overlay"
                isClickable = false
                isFocusable = false
                isFocusableInTouchMode = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            contentRoot.addView(snow)
            snow.setSnowActive(isSnowfallEnabled(activity))
            snow
        } catch (_: Exception) {
            null
        }
    }
}

class ChristmasSnowfallView(context: Context) : View(context) {

    private data class Flake(
        var x: Float,
        var y: Float,
        val radius: Float,
        val speedY: Float,
        val driftAmp: Float,
        val driftFreq: Float,
        var phase: Float,
        val alpha: Int,
        val isBlossomTint: Boolean
    )

    private val density = resources.displayMetrics.density
    private fun dpF(v: Float): Float = v * density

    private val flakes = mutableListOf<Flake>()
    private val rng = Random(System.currentTimeMillis())
    private val flakePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val frostTopPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var snowActive = true
    private var running = false

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!running || !snowActive || visibility != VISIBLE) return
            stepFlakes()
            invalidate()
            postDelayed(this, 34L) // ~30 FPS gentle drift, ultra-low CPU
        }
    }

    fun setSnowActive(active: Boolean) {
        snowActive = active
        visibility = if (active) VISIBLE else GONE
        if (active && isAttachedToWindow) {
            startSnow()
        } else {
            stopSnow()
        }
    }

    private fun startSnow() {
        if (running || !snowActive) return
        running = true
        removeCallbacks(tickRunnable)
        post(tickRunnable)
    }

    private fun stopSnow() {
        running = false
        removeCallbacks(tickRunnable)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (snowActive) startSnow()
    }

    override fun onDetachedFromWindow() {
        stopSnow()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && snowActive && isAttachedToWindow) {
            startSnow()
        } else {
            stopSnow()
        }
    }

    // Never intercept or block any taps/gestures underneath
    override fun onTouchEvent(event: MotionEvent?): Boolean = false

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        frostTopPaint.shader = LinearGradient(
            0f, 0f, 0f, dpF(26f),
            Color.argb(26, 224, 242, 254),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP
        )
        if (flakes.isEmpty()) {
            repeat(28) {
                flakes.add(spawnFlake(w, h, randomY = true))
            }
        }
    }

    private fun spawnFlake(w: Int, h: Int, randomY: Boolean): Flake {
        val r = dpF(1.1f + rng.nextFloat() * 1.9f)
        return Flake(
            x = rng.nextFloat() * w,
            y = if (randomY) rng.nextFloat() * h else -r * 2f,
            radius = r,
            speedY = dpF(0.45f + rng.nextFloat() * 0.85f),
            driftAmp = dpF(0.20f + rng.nextFloat() * 0.45f),
            driftFreq = 0.015f + rng.nextFloat() * 0.025f,
            phase = rng.nextFloat() * 6.28f,
            alpha = 26 + rng.nextInt(48), // Subtle & non-distracting (10%-29% opacity)
            isBlossomTint = rng.nextInt(5) == 0 // 20% soft pink winter blossom shimmer
        )
    }

    private fun stepFlakes() {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        for (i in flakes.indices) {
            val f = flakes[i]
            f.phase += f.driftFreq
            f.y += f.speedY
            f.x += sin(f.phase.toDouble()).toFloat() * f.driftAmp
            if (f.y > h + f.radius * 2f) {
                flakes[i] = spawnFlake(w, h, randomY = false)
            } else if (f.x < -10f) {
                f.x = w + 8f
            } else if (f.x > w + 10f) {
                f.x = -8f
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!snowActive || width <= 0 || height <= 0) return

        // Delicate frosted top shimmer
        canvas.drawRect(0f, 0f, width.toFloat(), dpF(26f), frostTopPaint)

        for (f in flakes) {
            flakePaint.color = if (f.isBlossomTint) {
                Color.argb(f.alpha, 251, 207, 232) // Soft Cherishing Blossom Pink
            } else {
                Color.argb(f.alpha, 235, 248, 255) // Crisp Frost White
            }
            canvas.drawCircle(f.x, f.y, f.radius, flakePaint)
        }
    }
}
