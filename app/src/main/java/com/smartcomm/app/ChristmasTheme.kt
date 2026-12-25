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

    // Exact Sampled Vibrant Midnight Christmas Palette
    const val BG_NIGHT = "#141F31"
    const val BG_NIGHT_MID = "#161F30"
    const val BG_NIGHT_DEEP = "#0D1522"
    const val CARD_DARK = "#182132"
    const val CARD_DARK_UNREAD = "#1D2C42"
    const val CARD_STROKE = "#2E435C"
    const val SEARCH_BG = "#233144"
    const val NAV_DARK = "#182333"
    const val FROST_WHITE = "#E6F4FF"
    const val HOLLY_EMERALD = "#10B981"
    const val HOLLY_DARK = "#059669"
    const val PINE_DEEP = "#0D3B2E"
    const val XMAS_CRIMSON = "#B91C1C"
    const val XMAS_RED = "#DC2626"
    const val ICE_CYAN = "#38BDF8"
    const val WARM_GOLD = "#FBBF24"
    const val GOLD_SOFT = "#FCD34D"
    const val TEXT_MUTED = "#94A3B8"

    // Legacy constant aliases mapped to classic gender-neutral Christmas Gold & Evergreen/Crimson
    const val BLOSSOM_PINK = WARM_GOLD
    const val BLOSSOM_CORAL = XMAS_CRIMSON
    const val BLOSSOM_WARM = GOLD_SOFT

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

    // Active throughout Christmas all the way through Happy New Year (Dec 1 - Jan 5)
    fun isChristmasNewYearSeason(): Boolean {
        val cal = java.util.Calendar.getInstance()
        val month = cal.get(java.util.Calendar.MONTH) // 0-indexed: Dec = 11, Jan = 0
        val day = cal.get(java.util.Calendar.DAY_OF_MONTH)
        return month == java.util.Calendar.DECEMBER || (month == java.util.Calendar.JANUARY && day <= 5)
    }

    fun shouldPlayFestiveCallAudio(context: Context): Boolean =
        isSantaFlightEnabled(context) && isChristmasNewYearSeason()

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

    // Crisp 5-point Warm Gold Christmas Star
    fun drawChristmasStar(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val star = Path()
        for (i in 0 until 10) {
            val angle = Math.toRadians(i * 36.0 - 90.0)
            val r = if (i % 2 == 0) radius else radius * 0.44f
            val px = cx + (cos(angle) * r).toFloat()
            val py = cy + (sin(angle) * r).toFloat()
            if (i == 0) star.moveTo(px, py) else star.lineTo(px, py)
        }
        star.close()
        paint.color = Color.parseColor("#F59E0B")
        canvas.drawPath(star, paint)

        val inner = Path()
        for (i in 0 until 10) {
            val angle = Math.toRadians(i * 36.0 - 90.0)
            val r = if (i % 2 == 0) radius * 0.72f else radius * 0.30f
            val px = cx + (cos(angle) * r).toFloat()
            val py = cy + (sin(angle) * r).toFloat()
            if (i == 0) inner.moveTo(px, py) else inner.lineTo(px, py)
        }
        inner.close()
        paint.color = Color.parseColor("#FEF08A")
        canvas.drawPath(inner, paint)
    }

    // Crisp Evergreen Holly Leaves + 3 Glossy Red Christmas Berries (or Golden Christmas Star when compact)
    fun drawChristmasOrnament(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        withHolly: Boolean = false
    ) {
        if (!withHolly) {
            drawChristmasStar(canvas, cx, cy, radius * 1.05f)
            return
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        // Evergreen holly leaves
        paint.color = Color.parseColor(HOLLY_EMERALD)
        val leaf1 = Path().apply {
            moveTo(cx, cy)
            quadTo(cx + radius * 1.45f, cy - radius * 1.25f, cx + radius * 2.25f, cy - radius * 0.42f)
            quadTo(cx + radius * 1.15f, cy + radius * 0.35f, cx, cy)
        }
        canvas.drawPath(leaf1, paint)

        paint.color = Color.parseColor(HOLLY_DARK)
        val leaf2 = Path().apply {
            moveTo(cx, cy)
            quadTo(cx - radius * 1.45f, cy + radius * 0.38f, cx - radius * 1.95f, cy + radius * 1.25f)
            quadTo(cx - radius * 0.62f, cy + radius * 1.28f, cx, cy)
        }
        canvas.drawPath(leaf2, paint)

        paint.color = Color.parseColor("#34D399")
        val leaf3 = Path().apply {
            moveTo(cx, cy)
            quadTo(cx + radius * 0.92f, cy + radius * 1.18f, cx + radius * 1.80f, cy + radius * 1.42f)
            quadTo(cx + radius * 0.58f, cy + radius * 1.72f, cx, cy)
        }
        canvas.drawPath(leaf3, paint)

        // 3 glossy classic Christmas crimson holly berries + snow glint
        val br = radius * 0.36f
        val berries = arrayOf(
            Pair(cx - radius * 0.30f, cy + radius * 0.16f),
            Pair(cx + radius * 0.30f, cy + radius * 0.18f),
            Pair(cx, cy - radius * 0.24f)
        )
        for ((bx, by) in berries) {
            paint.color = Color.parseColor("#DC2626")
            canvas.drawCircle(bx, by, br, paint)
            paint.color = Color.argb(215, 255, 240, 240)
            canvas.drawCircle(bx - br * 0.28f, by - br * 0.28f, br * 0.26f, paint)
        }
    }

    // Compatibility wrapper redirecting all calls to authentic gender-neutral Christmas holly/stars
    fun drawBlossomFlower(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        withHolly: Boolean = false
    ) = drawChristmasOrnament(canvas, cx, cy, radius, withHolly)
}

/** Deep Winter Pine Midnight backdrop with crisp ice-aurora & warm candlelight-gold bokeh */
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
                Color.parseColor("#141F31"),
                Color.parseColor("#161F30"),
                Color.parseColor("#0D1522")
            ),
            floatArrayOf(0f, 0.44f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(b, bgPaint)

        // Crisp frost-cyan winter sky shimmer near top-left
        bokehPaint.shader = RadialGradient(
            w * 0.22f, h * 0.06f, w * 0.62f,
            intArrayOf(Color.argb(34, 56, 189, 248), Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(w * 0.22f, h * 0.06f, w * 0.62f, bokehPaint)

        // Subtle warm Christmas gold & evergreen pine glow near top-right
        bokehPaint.shader = RadialGradient(
            w * 0.84f, h * 0.13f, w * 0.48f,
            intArrayOf(Color.argb(26, 245, 158, 11), Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(w * 0.84f, h * 0.13f, w * 0.48f, bokehPaint)

        bokehPaint.shader = RadialGradient(
            w * 0.50f, h * 0.88f, w * 0.55f,
            intArrayOf(Color.argb(20, 16, 185, 129), Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(w * 0.50f, h * 0.88f, w * 0.55f, bokehPaint)

        // Subtle out-of-focus holiday fairy-light bokeh orbs along the upper winter night sky
        val fairyLights = arrayOf(
            Triple(w * 0.14f, h * 0.045f, Color.argb(46, 251, 191, 36)),
            Triple(w * 0.34f, h * 0.032f, Color.argb(38, 16, 185, 129)),
            Triple(w * 0.62f, h * 0.040f, Color.argb(42, 56, 189, 248)),
            Triple(w * 0.82f, h * 0.055f, Color.argb(40, 220, 38, 38)),
            Triple(w * 0.91f, h * 0.028f, Color.argb(44, 251, 191, 36))
        )
        for ((bx, by, col) in fairyLights) {
            val br = w * 0.085f
            bokehPaint.shader = RadialGradient(
                bx, by, br,
                intArrayOf(col, Color.TRANSPARENT),
                null,
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(bx, by, br, bokehPaint)
        }
        bokehPaint.shader = null
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}

/** Dark midnight winter slate card with frosted rim and subtle curved Christmas snow cap */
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
            snowPaint.color = Color.argb(215, 234, 246, 255)
            canvas.drawPath(capPath, snowPaint)
        }
    }

    override fun setAlpha(alpha: Int) { fillPaint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { fillPaint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** Circular avatar glowing luminous Christmas halo (matching exact design rings + holly & berries) */
class BlossomRingDrawable(
    context: Context,
    private val innerFillColor: Int,
    private val ringWidthDp: Float = 3.0f,
    private val showBlossomBadge: Boolean = true,
    private val doubleBlossom: Boolean = false,
    private val ringAccentColor: Int? = null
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

        if (ringAccentColor != null) {
            // Vibrant single-color luminous ring (Evergreen / Gold / Ice Cyan status rings)
            glowPaint.strokeWidth = rw * 2.0f
            glowPaint.shader = null
            glowPaint.color = Color.argb(82, Color.red(ringAccentColor), Color.green(ringAccentColor), Color.blue(ringAccentColor))
            canvas.drawCircle(cx, cy, outerR, glowPaint)

            fillPaint.color = innerFillColor
            canvas.drawCircle(cx, cy, outerR - rw * 0.65f, fillPaint)

            ringPaint.strokeWidth = rw
            ringPaint.shader = null
            ringPaint.color = ringAccentColor
            canvas.drawCircle(cx, cy, outerR, ringPaint)
        } else {
            // Signature Glowing Ice-Cyan -> Crimson-Coral -> Warm Gold Halo (Incoming Call & Hero Rings)
            glowPaint.strokeWidth = rw * 2.2f
            glowPaint.shader = SweepGradient(
                cx, cy,
                intArrayOf(
                    Color.argb(95, 56, 189, 248),
                    Color.argb(100, 239, 68, 68),
                    Color.argb(95, 251, 191, 36),
                    Color.argb(95, 56, 189, 248)
                ),
                null
            )
            canvas.drawCircle(cx, cy, outerR, glowPaint)

            fillPaint.color = innerFillColor
            canvas.drawCircle(cx, cy, outerR - rw * 0.65f, fillPaint)

            ringPaint.strokeWidth = rw
            ringPaint.shader = SweepGradient(
                cx, cy,
                intArrayOf(
                    Color.parseColor("#38BDF8"),
                    Color.parseColor("#EF4444"),
                    Color.parseColor("#FBBF24"),
                    Color.parseColor("#38BDF8")
                ),
                null
            )
            canvas.drawCircle(cx, cy, outerR, ringPaint)
        }

        if (doubleBlossom) {
            // Evergreen Holly & Glossy Red Christmas Berries at bottom-right of incoming caller avatar (matches mockup!)
            val bx2 = cx + outerR * 0.68f
            val by2 = cy + outerR * 0.68f
            ChristmasTheme.drawChristmasOrnament(canvas, bx2, by2, (outerR * 0.22f).coerceIn(5.5f * d, 11f * d), withHolly = true)
        } else if (showBlossomBadge) {
            val bx = cx + outerR * 0.70f
            val by = cy - outerR * 0.70f
            ChristmasTheme.drawChristmasStar(canvas, bx, by, (outerR * 0.24f).coerceIn(4.8f * d, 10f * d))
        }
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** Frosted snow-drifted bottom navigation bar */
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
            Color.parseColor("#182333"),
            Color.parseColor("#0F1826"),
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
            ChristmasTheme.drawChristmasStar(canvas, cx + r * 0.85f, cy - r * 0.75f, 4.4f * d)
        }
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** Crisp Evergreen Holly & Red Christmas Berries sprig for SmartComm header */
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
        ChristmasTheme.drawChristmasOrnament(
            canvas,
            width * 0.46f,
            height * 0.48f,
            min(width, height) * 0.25f,
            withHolly = true
        )
    }
}

/** Glowing festive Emerald-Gold-Crimson underline bar with crisp Golden Christmas Star */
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
                Color.parseColor("#10B981"),
                Color.parseColor("#FBBF24"),
                Color.parseColor("#DC2626"),
                Color.TRANSPARENT
            ),
            null,
            Shader.TileMode.CLAMP
        )
        linePaint.strokeWidth = 2.4f * d
        linePaint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(pad, cy, width - pad, cy, linePaint)
        ChristmasTheme.drawChristmasStar(canvas, width / 2f, cy, 4.8f * d)
    }
}

/** Top snow-lined frosted banner for InCallActivity ("SmartComm • Incoming Call") with Evergreen Holly & Berries */
class CallScreenHeaderBannerView(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val snowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E6F4FF")
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
        textSize = 14f * d
    }
    var bannerText: String = "SmartComm • Incoming Call ❄"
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
        if (w <= 0f) return

        canvas.drawText(bannerText, w / 2f, 20f * d, textPaint)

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

        // Evergreen Holly & Red Christmas Berries sprig on top-left
        ChristmasTheme.drawChristmasOrnament(canvas, 28f * d, snowY + 2f * d, 8.5f * d, withHolly = true)
    }
}

/** Gentle continuous non-blocking snowfall overlay (Frost White + Ice Crystals + Subtle Warm Gold Starlight) */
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
        val isGoldGlint: Boolean,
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
            repeat(48) { flakes.add(spawnFlake(w, h, randomY = true)) }
        }
    }

    private fun spawnFlake(w: Int, h: Int, randomY: Boolean): Flake {
        val isStar = rng.nextInt(4) == 0
        val r = dpF(if (isStar) (3.2f + rng.nextFloat() * 2.0f) else (1.2f + rng.nextFloat() * 2.1f))
        return Flake(
            x = rng.nextFloat() * w,
            y = if (randomY) rng.nextFloat() * h else -r * 2f,
            radius = r,
            speedY = dpF(0.42f + rng.nextFloat() * 0.80f),
            driftAmp = dpF(0.18f + rng.nextFloat() * 0.42f),
            driftFreq = 0.014f + rng.nextFloat() * 0.022f,
            phase = rng.nextFloat() * 6.28f,
            alpha = 52 + rng.nextInt(88),
            isGoldGlint = !isStar && rng.nextInt(6) == 0,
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
                crystalPaint.color = Color.argb((f.alpha + 40).coerceAtMost(175), 224, 245, 255)
                val r = f.radius
                canvas.drawLine(f.x - r, f.y, f.x + r, f.y, crystalPaint)
                canvas.drawLine(f.x, f.y - r, f.x, f.y + r, crystalPaint)
                val dr = r * 0.7f
                canvas.drawLine(f.x - dr, f.y - dr, f.x + dr, f.y + dr, crystalPaint)
                canvas.drawLine(f.x - dr, f.y + dr, f.x + dr, f.y - dr, crystalPaint)
            } else {
                flakePaint.color = if (f.isGoldGlint) {
                    Color.argb(f.alpha, 254, 240, 138) // Subtle Warm Christmas Starlight Gold
                } else {
                    Color.argb(f.alpha, 235, 248, 255) // Crisp Frost White Snow
                }
                canvas.drawCircle(f.x, f.y, f.radius, flakePaint)
            }
        }
    }
}
