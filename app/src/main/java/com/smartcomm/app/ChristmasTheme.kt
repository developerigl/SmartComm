package com.smartcomm.app

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

object ChristmasTheme {
    private const val PREFS = "smartcomm_christmas_theme"

    const val BG_NIGHT = "#0B121F"
    const val BG_NIGHT_DEEP = "#080D17"
    const val CARD_DARK = "#141F30"
    const val CARD_DARK_UNREAD = "#18283E"
    const val CARD_STROKE = "#2B3F5E"
    const val FROST_WHITE = "#E6F4FF"
    const val BLOSSOM_PINK = "#F9A8D4"
    const val BLOSSOM_CORAL = "#FB7185"
    const val BLOSSOM_WARM = "#FDA4AF"
    const val HOLLY_EMERALD = "#10B981"
    const val HOLLY_DARK = "#059669"
    const val ICE_CYAN = "#38BDF8"
    const val WARM_GOLD = "#FBBF24"
    const val TEXT_MUTED = "#94A3B8"

    fun isSnowfallEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean("snowfall_enabled", true)

    fun setSnowfallEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean("snowfall_enabled", enabled).apply()
    }

    fun isSantaFlightEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean("santa_flight_enabled", true)

    fun setSantaFlightEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean("santa_flight_enabled", enabled).apply()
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

    // Shared helper to paint a crisp 5-petal Cherishing Winter Blossom + optional holly leaves
    fun drawBlossomFlower(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        withHolly: Boolean = false
    ) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        if (withHolly) {
            paint.color = Color.parseColor(HOLLY_EMERALD)
            val leaf1 = Path().apply {
                moveTo(cx, cy)
                quadTo(cx + radius * 1.4f, cy - radius * 1.3f, cx + radius * 2.2f, cy - radius * 0.5f)
                quadTo(cx + radius * 1.2f, cy + radius * 0.3f, cx, cy)
            }
            canvas.drawPath(leaf1, paint)
            paint.color = Color.parseColor(HOLLY_DARK)
            val leaf2 = Path().apply {
                moveTo(cx, cy)
                quadTo(cx - radius * 1.4f, cy + radius * 0.4f, cx - radius * 1.9f, cy + radius * 1.3f)
                quadTo(cx - radius * 0.6f, cy + radius * 1.3f, cx, cy)
            }
            canvas.drawPath(leaf2, paint)
            paint.color = Color.parseColor("#34D399")
            val leaf3 = Path().apply {
                moveTo(cx, cy)
                quadTo(cx + radius * 0.9f, cy + radius * 1.2f, cx + radius * 1.8f, cy + radius * 1.5f)
                quadTo(cx + radius * 0.6f, cy + radius * 1.8f, cx, cy)
            }
            canvas.drawPath(leaf3, paint)
        }

        val petalDist = radius * 0.62f
        val petalR = radius * 0.48f
        for (i in 0 until 5) {
            val angle = Math.toRadians((i * 72.0) - 90.0)
            val px = cx + (cos(angle) * petalDist).toFloat()
            val py = cy + (sin(angle) * petalDist).toFloat()
            paint.color = if (i % 2 == 0) Color.parseColor("#FBCFE8") else Color.parseColor("#F9A8D4")
            canvas.drawCircle(px, py, petalR, paint)
        }
        paint.color = Color.parseColor("#FDE047")
        canvas.drawCircle(cx, cy, radius * 0.32f, paint)
    }
}

/** Deep Midnight Winter Night backdrop with delicate warm Christmas bokeh glow */
class WinterNightBackgroundDrawable : Drawable() {
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bokehPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        if (w <= 0f || h <= 0f) return

        bgPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(
                Color.parseColor("#0F1A2C"),
                Color.parseColor("#0B121F"),
                Color.parseColor("#080D17")
            ),
            floatArrayOf(0f, 0.42f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(b, bgPaint)

        // Soft ice-cyan aurora shimmer near top
        bokehPaint.shader = RadialGradient(
            w * 0.25f, h * 0.06f, w * 0.65f,
            intArrayOf(Color.argb(38, 56, 189, 248), Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(w * 0.25f, h * 0.06f, w * 0.65f, bokehPaint)

        // Soft warm festive blossom glow near top-right
        bokehPaint.shader = RadialGradient(
            w * 0.85f, h * 0.14f, w * 0.50f,
            intArrayOf(Color.argb(26, 251, 113, 133), Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(w * 0.85f, h * 0.14f, w * 0.50f, bokehPaint)
        bokehPaint.shader = null
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}

/** Dark midnight glass card with frosted rim and subtle curved Christmas snow cap */
class SnowCapCardDrawable(
    context: Context,
    private val fillColor: Int = Color.parseColor(ChristmasTheme.CARD_DARK),
    private val strokeColor: Int = Color.parseColor(ChristmasTheme.CARD_STROKE),
    private val cornerDp: Float = 18f,
    private val showSnowCap: Boolean = true,
    private val snowCapRightBias: Boolean = true
) : Drawable() {
    private val d = context.resources.displayMetrics.density
    private val rect = RectF()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * d
    }
    private val snowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    override fun draw(canvas: Canvas) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return
        val r = cornerDp * d
        val inset = 1.2f * d
        rect.set(inset, inset, w - inset, h - inset)

        fillPaint.color = fillColor
        canvas.drawRoundRect(rect, r, r, fillPaint)

        strokePaint.color = strokeColor
        canvas.drawRoundRect(rect, r, r, strokePaint)

        if (showSnowCap && w > 80f * d) {
            val capPath = Path()
            if (snowCapRightBias) {
                val startX = w * 0.56f
                val endX = w - r * 0.7f
                capPath.moveTo(startX, inset + 0.5f * d)
                capPath.quadTo((startX + endX) * 0.5f, inset - 1.5f * d, endX, inset + 0.8f * d)
                capPath.quadTo(endX - 10f * d, inset + 5.2f * d, (startX + endX) * 0.52f, inset + 3.8f * d)
                capPath.quadTo(startX + 12f * d, inset + 5.0f * d, startX, inset + 0.5f * d)
            } else {
                val startX = r * 0.7f
                val endX = w * 0.42f
                capPath.moveTo(startX, inset + 0.8f * d)
                capPath.quadTo((startX + endX) * 0.5f, inset - 1.2f * d, endX, inset + 0.5f * d)
                capPath.quadTo(endX - 12f * d, inset + 4.8f * d, (startX + endX) * 0.48f, inset + 3.6f * d)
                capPath.quadTo(startX + 10f * d, inset + 5.0f * d, startX, inset + 0.8f * d)
            }
            snowPaint.color = Color.argb(210, 232, 245, 255)
            canvas.drawPath(capPath, snowPaint)
        }
    }

    override fun setAlpha(alpha: Int) { fillPaint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { fillPaint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** Circular avatar glowing cyan-to-blossom-coral neon halo with delicate winter blossom accent */
class BlossomRingDrawable(
    context: Context,
    private val innerFillColor: Int,
    private val ringWidthDp: Float = 3.0f,
    private val showBlossomBadge: Boolean = true,
    private val doubleBlossom: Boolean = false
) : Drawable() {
    private val d = context.resources.displayMetrics.density
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    override fun draw(canvas: Canvas) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w / 2f
        val cy = h / 2f
        val rw = ringWidthDp * d
        val outerR = (min(w, h) / 2f) - rw - 1.5f * d

        // Soft outer halo
        glowPaint.strokeWidth = rw * 2.1f
        glowPaint.shader = SweepGradient(
            cx, cy,
            intArrayOf(
                Color.argb(75, 56, 189, 248),
                Color.argb(85, 251, 113, 133),
                Color.argb(75, 249, 168, 212),
                Color.argb(75, 56, 189, 248)
            ),
            null
        )
        canvas.drawCircle(cx, cy, outerR, glowPaint)

        // Inner circular background
        fillPaint.color = innerFillColor
        canvas.drawCircle(cx, cy, outerR - rw * 0.7f, fillPaint)

        // Crisp neon gradient ring
        ringPaint.strokeWidth = rw
        ringPaint.shader = SweepGradient(
            cx, cy,
            intArrayOf(
                Color.parseColor("#38BDF8"),
                Color.parseColor("#FB7185"),
                Color.parseColor("#F9A8D4"),
                Color.parseColor("#38BDF8")
            ),
            null
        )
        canvas.drawCircle(cx, cy, outerR, ringPaint)

        if (showBlossomBadge) {
            val bx = cx + outerR * 0.70f
            val by = cy - outerR * 0.70f
            ChristmasTheme.drawBlossomFlower(canvas, bx, by, (outerR * 0.24f).coerceIn(4.5f * d, 11f * d), withHolly = false)
        }
        if (doubleBlossom) {
            val bx2 = cx - outerR * 0.72f
            val by2 = cy + outerR * 0.68f
            ChristmasTheme.drawBlossomFlower(canvas, bx2, by2, (outerR * 0.20f).coerceIn(4.5f * d, 9.5f * d), withHolly = true)
        }
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** Frosted snow-drifted bottom navigation bar matching the Cherishing Blossom design */
class SnowDriftBottomBarDrawable(context: Context) : Drawable() {
    private val d = context.resources.displayMetrics.density
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val snowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val snowShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return

        bgPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            Color.parseColor("#111B2E"),
            Color.parseColor("#0A101C"),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 5f * d, w, h, bgPaint)

        // Delicate wavy snowdrift along top border of bottom nav
        val snowPath = Path().apply {
            moveTo(0f, 9f * d)
            cubicTo(w * 0.14f, 1f * d, w * 0.26f, 10f * d, w * 0.42f, 5f * d)
            cubicTo(w * 0.58f, 0.5f * d, w * 0.72f, 9.5f * d, w * 0.88f, 3.5f * d)
            quadTo(w * 0.95f, 1.5f * d, w, 6.5f * d)
            lineTo(w, 11.5f * d)
            cubicTo(w * 0.80f, 14f * d, w * 0.60f, 8.5f * d, w * 0.40f, 12f * d)
            cubicTo(w * 0.20f, 15f * d, w * 0.10f, 10f * d, 0f, 13f * d)
            close()
        }
        snowShadowPaint.color = Color.argb(55, 56, 189, 248)
        canvas.drawPath(snowPath, snowShadowPaint)

        snowPaint.shader = LinearGradient(
            0f, 0f, 0f, 13f * d,
            Color.argb(235, 248, 252, 255),
            Color.argb(160, 186, 230, 253),
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(snowPath, snowPaint)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** Crisp custom-drawn vector icons for Bottom Nav & Call Controls */
enum class BlossomIconType {
    CALLS, CHATS, STATUS, GROUPS, SECURITY, DIALPAD, MESSAGE, SPEAKER, MUTE
}

class BlossomIconDrawable(
    context: Context,
    private val type: BlossomIconType,
    private val tintColor: Int,
    private val activeBlossomAccent: Boolean = false
) : Drawable() {
    private val d = context.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tintColor
        style = Paint.Style.STROKE
        strokeWidth = 2.0f * d
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tintColor
        style = Paint.Style.FILL
    }

    override fun draw(canvas: Canvas) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w / 2f
        val cy = h / 2f
        val r = min(w, h) * 0.36f
        p.color = tintColor
        fill.color = tintColor

        when (type) {
            BlossomIconType.CALLS -> {
                val path = Path().apply {
                    moveTo(cx - r * 0.72f, cy - r * 0.65f)
                    quadTo(cx - r * 0.85f, cy + r * 0.25f, cx + r * 0.15f, cy + r * 0.78f)
                    lineTo(cx + r * 0.68f, cy + r * 0.55f)
                    lineTo(cx + r * 0.45f, cy + r * 0.12f)
                    lineTo(cx + r * 0.10f, cy + r * 0.22f)
                    quadTo(cx - r * 0.20f, cy + r * 0.05f, cx - r * 0.26f, cy - r * 0.22f)
                    lineTo(cx - r * 0.12f, cy - r * 0.52f)
                    close()
                }
                canvas.drawPath(path, p)
            }
            BlossomIconType.CHATS, BlossomIconType.MESSAGE -> {
                val rect = RectF(cx - r, cy - r * 0.82f, cx + r, cy + r * 0.62f)
                canvas.drawRoundRect(rect, r * 0.45f, r * 0.45f, p)
                val tail = Path().apply {
                    moveTo(cx - r * 0.42f, cy + r * 0.62f)
                    lineTo(cx - r * 0.72f, cy + r * 0.98f)
                    lineTo(cx - r * 0.08f, cy + r * 0.62f)
                }
                canvas.drawPath(tail, p)
                canvas.drawCircle(cx - r * 0.38f, cy - r * 0.10f, 1.4f * d, fill)
                canvas.drawCircle(cx, cy - r * 0.10f, 1.4f * d, fill)
                canvas.drawCircle(cx + r * 0.38f, cy - r * 0.10f, 1.4f * d, fill)
            }
            BlossomIconType.STATUS -> {
                val arcRect = RectF(cx - r, cy - r, cx + r, cy + r)
                canvas.drawArc(arcRect, -70f, 100f, false, p)
                canvas.drawArc(arcRect, 50f, 100f, false, p)
                canvas.drawArc(arcRect, 170f, 100f, false, p)
                canvas.drawCircle(cx, cy, r * 0.35f, p)
            }
            BlossomIconType.GROUPS -> {
                canvas.drawCircle(cx - r * 0.35f, cy - r * 0.35f, r * 0.32f, p)
                canvas.drawCircle(cx + r * 0.42f, cy - r * 0.22f, r * 0.26f, p)
                val arc1 = RectF(cx - r * 0.95f, cy + r * 0.12f, cx + r * 0.25f, cy + r * 1.15f)
                canvas.drawArc(arc1, 180f, 180f, false, p)
                val arc2 = RectF(cx + r * 0.05f, cy + r * 0.20f, cx + r * 0.95f, cy + r * 1.05f)
                canvas.drawArc(arc2, 200f, 150f, false, p)
            }
            BlossomIconType.SECURITY -> {
                val shield = Path().apply {
                    moveTo(cx, cy - r)
                    lineTo(cx + r * 0.85f, cy - r * 0.60f)
                    lineTo(cx + r * 0.78f, cy + r * 0.15f)
                    quadTo(cx + r * 0.55f, cy + r * 0.72f, cx, cy + r)
                    quadTo(cx - r * 0.55f, cy + r * 0.72f, cx - r * 0.78f, cy + r * 0.15f)
                    lineTo(cx - r * 0.85f, cy - r * 0.60f)
                    close()
                }
                canvas.drawPath(shield, p)
                val check = Path().apply {
                    moveTo(cx - r * 0.32f, cy + r * 0.02f)
                    lineTo(cx - r * 0.06f, cy + r * 0.28f)
                    lineTo(cx + r * 0.38f, cy - r * 0.22f)
                }
                canvas.drawPath(check, p)
            }
            BlossomIconType.DIALPAD -> {
                val sp = r * 0.62f
                val dotR = 2.1f * d
                for (row in -1..1) {
                    for (col in -1..1) {
                        canvas.drawCircle(cx + col * sp, cy + row * sp - 1.5f * d, dotR, fill)
                    }
                }
                canvas.drawCircle(cx, cy + sp * 1.75f, dotR, fill)
            }
            BlossomIconType.SPEAKER -> {
                val cone = Path().apply {
                    moveTo(cx - r * 0.78f, cy - r * 0.28f)
                    lineTo(cx - r * 0.32f, cy - r * 0.28f)
                    lineTo(cx + r * 0.15f, cy - r * 0.72f)
                    lineTo(cx + r * 0.15f, cy + r * 0.72f)
                    lineTo(cx - r * 0.32f, cy + r * 0.28f)
                    lineTo(cx - r * 0.78f, cy + r * 0.28f)
                    close()
                }
                canvas.drawPath(cone, p)
                val wave1 = RectF(cx + r * 0.18f, cy - r * 0.40f, cx + r * 0.65f, cy + r * 0.40f)
                canvas.drawArc(wave1, -55f, 110f, false, p)
                val wave2 = RectF(cx + r * 0.35f, cy - r * 0.68f, cx + r * 0.95f, cy + r * 0.68f)
                canvas.drawArc(wave2, -55f, 110f, false, p)
            }
            BlossomIconType.MUTE -> {
                val mic = RectF(cx - r * 0.32f, cy - r * 0.82f, cx + r * 0.32f, cy + r * 0.16f)
                canvas.drawRoundRect(mic, r * 0.32f, r * 0.32f, p)
                val cup = RectF(cx - r * 0.62f, cy - r * 0.30f, cx + r * 0.62f, cy + r * 0.48f)
                canvas.drawArc(cup, 15f, 150f, false, p)
                canvas.drawLine(cx, cy + r * 0.48f, cx, cy + r * 0.85f, p)
                canvas.drawLine(cx - r * 0.75f, cy - r * 0.75f, cx + r * 0.75f, cy + r * 0.75f, p)
            }
        }

        if (activeBlossomAccent) {
            ChristmasTheme.drawBlossomFlower(canvas, cx + r * 0.85f, cy - r * 0.75f, 4.2f * d, withHolly = false)
        }
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** Small painted holly + Cherishing Blossom sprig for the SmartComm title & Call screen top banner */
class BlossomSprigView(
    context: Context,
    private val widthDp: Int = 28,
    private val heightDp: Int = 24
) : View(context) {
    private val d = resources.displayMetrics.density

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension((widthDp * d).toInt(), (heightDp * d).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        ChristmasTheme.drawBlossomFlower(
            canvas,
            width * 0.46f,
            height * 0.48f,
            min(width, height) * 0.25f,
            withHolly = true
        )
    }
}

/** Glowing festive underline bar with tiny central winter blossom for the active top tab */
class ActiveTabBlossomUnderlineView(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    var isActiveTab: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, (14f * d).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!isActiveTab || width <= 0) return
        val cy = height * 0.52f
        val pad = width * 0.10f
        linePaint.shader = LinearGradient(
            pad, cy, width - pad, cy,
            intArrayOf(
                Color.TRANSPARENT,
                Color.parseColor("#FB7185"),
                Color.parseColor("#FDE047"),
                Color.parseColor("#FB7185"),
                Color.TRANSPARENT
            ),
            null,
            Shader.TileMode.CLAMP
        )
        linePaint.strokeWidth = 2.4f * d
        linePaint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(pad, cy, width - pad, cy, linePaint)
        ChristmasTheme.drawBlossomFlower(canvas, width / 2f, cy, 4.4f * d, withHolly = false)
    }
}

/** Top snow-lined frosted banner for the InCallActivity ("SmartComm • Incoming Call") */
class CallScreenHeaderBannerView(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val snowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E6F4FF")
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
        textSize = 14f * d
    }
    var bannerText: String = "SmartComm • Incoming Call"
        set(value) {
            field = value
            invalidate()
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, (52f * d).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f) return

        canvas.drawText(bannerText, w / 2f, 20f * d, textPaint)

        // Crisp frosted snow wave line below title
        val snowY = 30f * d
        val snowPath = Path().apply {
            moveTo(10f * d, snowY)
            cubicTo(w * 0.22f, snowY - 4f * d, w * 0.36f, snowY + 5f * d, w * 0.54f, snowY - 1f * d)
            cubicTo(w * 0.72f, snowY - 5f * d, w * 0.84f, snowY + 4f * d, w - 10f * d, snowY)
            lineTo(w - 10f * d, snowY + 3.5f * d)
            cubicTo(w * 0.78f, snowY + 7f * d, w * 0.50f, snowY + 1.5f * d, w * 0.26f, snowY + 6.5f * d)
            lineTo(10f * d, snowY + 3.5f * d)
            close()
        }
        snowPaint.color = Color.argb(220, 236, 248, 255)
        canvas.drawPath(snowPath, snowPaint)

        // Corner holly & pink blossom sprigs on top-left
        ChristmasTheme.drawBlossomFlower(canvas, 28f * d, snowY + 2f * d, 8.5f * d, withHolly = true)
    }
}

/** Gentle continuous non-blocking snowfall overlay */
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
        val isBlossomTint: Boolean,
        val isStarCrystal: Boolean
    )

    private val density = resources.displayMetrics.density
    private fun dpF(v: Float): Float = v * density

    private val flakes = mutableListOf<Flake>()
    private val rng = Random(System.currentTimeMillis())
    private val flakePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val crystalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = dpF(1.0f)
        strokeCap = Paint.Cap.ROUND
    }
    private val frostTopPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var snowActive = true
    private var running = false

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!running || !snowActive || visibility != VISIBLE) return
            stepFlakes()
            invalidate()
            postDelayed(this, 34L)
        }
    }

    fun setSnowActive(active: Boolean) {
        snowActive = active
        visibility = if (active) VISIBLE else GONE
        if (active && isAttachedToWindow) startSnow() else stopSnow()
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
        if (visibility == VISIBLE && snowActive && isAttachedToWindow) startSnow() else stopSnow()
    }

    override fun onTouchEvent(event: MotionEvent?): Boolean = false

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        frostTopPaint.shader = LinearGradient(
            0f, 0f, 0f, dpF(28f),
            Color.argb(30, 224, 242, 254),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP
        )
        if (flakes.isEmpty()) {
            repeat(32) { flakes.add(spawnFlake(w, h, randomY = true)) }
        }
    }

    private fun spawnFlake(w: Int, h: Int, randomY: Boolean): Flake {
        val isStar = rng.nextInt(8) == 0
        val r = dpF(if (isStar) 2.6f else (1.0f + rng.nextFloat() * 1.9f))
        return Flake(
            x = rng.nextFloat() * w,
            y = if (randomY) rng.nextFloat() * h else -r * 2f,
            radius = r,
            speedY = dpF(0.42f + rng.nextFloat() * 0.80f),
            driftAmp = dpF(0.18f + rng.nextFloat() * 0.42f),
            driftFreq = 0.014f + rng.nextFloat() * 0.022f,
            phase = rng.nextFloat() * 6.28f,
            alpha = 32 + rng.nextInt(54),
            isBlossomTint = !isStar && rng.nextInt(5) == 0,
            isStarCrystal = isStar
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

        canvas.drawRect(0f, 0f, width.toFloat(), dpF(28f), frostTopPaint)

        for (f in flakes) {
            if (f.isStarCrystal) {
                crystalPaint.color = Color.argb((f.alpha + 25).coerceAtMost(120), 232, 246, 255)
                val r = f.radius
                canvas.drawLine(f.x - r, f.y, f.x + r, f.y, crystalPaint)
                canvas.drawLine(f.x, f.y - r, f.x, f.y + r, crystalPaint)
                val dr = r * 0.7f
                canvas.drawLine(f.x - dr, f.y - dr, f.x + dr, f.y + dr, crystalPaint)
                canvas.drawLine(f.x - dr, f.y + dr, f.x + dr, f.y - dr, crystalPaint)
            } else {
                flakePaint.color = if (f.isBlossomTint) {
                    Color.argb(f.alpha, 251, 207, 232)
                } else {
                    Color.argb(f.alpha, 235, 248, 255)
                }
                canvas.drawCircle(f.x, f.y, f.radius, flakePaint)
            }
        }
    }
}
