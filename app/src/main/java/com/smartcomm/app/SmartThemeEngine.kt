package com.smartcomm.app

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.io.FileOutputStream
import kotlin.math.sin
import kotlin.random.Random

/**
 * SmartComm v2.7.5 Visual Theme Engine:
 *  - Classic Dark is the normal default theme.
 *  - App-Wide Themes selectable in Security & Privacy -> App Theme.
 *  - Per-Chat Themes selectable inside any individual conversation.
 *  - 100% visual only — never overrides device ringtones or notification sounds.
 */
object SmartThemeEngine {

    private const val PREFS = "smartcomm_theme_engine_v275"
    private const val KEY_APP_THEME = "app_theme_id"
    private const val TAG_THEME_OVERLAY = "sc_v275_theme_overlay"

    const val APP_CLASSIC_DARK = "classic_dark"
    const val APP_CHRISTMAS = "christmas"
    const val APP_NEW_YEAR = "new_year"
    const val APP_NEON_DRIFT = "neon_drift"
    const val APP_SERENE_WATER = "serene_water"
    const val APP_MIDNIGHT_EMERALD = "midnight_emerald"
    const val APP_ROYAL_GOLD = "royal_gold"
    const val APP_CUSTOM_PHOTO = "custom_photo"

    const val CHAT_DEFAULT = "default"
    const val CHAT_LOVE = "love"
    const val CHAT_WATERFALL = "waterfall"
    const val CHAT_DESERT = "desert"
    const val CHAT_STARRY_NIGHT = "starry_night"
    const val CHAT_FOREST_RAIN = "forest_rain"
    const val CHAT_CUSTOM_PHOTO = "chat_custom_photo"

    data class ThemeOption(
        val id: String,
        val title: String,
        val subtitle: String,
        val previewHex: String,
        val accentHex: String
    )

    val appThemeOptions = listOf(
        ThemeOption(APP_CLASSIC_DARK, "Classic Dark (Default)", "Clean 2027 deep slate — calm & distraction-free", "#0B1320", "#38BDF8"),
        ThemeOption(APP_NEON_DRIFT, "Neon Drift (Sports Car)", "Animated night highway & drifting neon tail-lights", "#0D0B1F", "#F43F5E"),
        ThemeOption(APP_SERENE_WATER, "Serene Water (Ripples)", "Calm moonlit water reflections & floating ripples", "#071B24", "#2DD4BF"),
        ThemeOption(APP_MIDNIGHT_EMERALD, "Midnight Emerald", "Sleek deep emerald night palette", "#081C18", "#10B981"),
        ThemeOption(APP_ROYAL_GOLD, "Royal Gold", "Obsidian black & warm gold accents", "#14110B", "#FBBF24"),
        ThemeOption(APP_CHRISTMAS, "Christmas Snowfall", "Winter night backdrop with gentle snowfall (visual only)", "#0B1A26", "#38BDF8"),
        ThemeOption(APP_NEW_YEAR, "Happy New Year Fireworks", "Celebration sparkles & fireworks (visual only)", "#120E24", "#F59E0B"),
        ThemeOption(APP_CUSTOM_PHOTO, "Custom Gallery Photo", "Pick any favorite photo from your phone gallery", "#1E293B", "#60A5FA")
    )

    val chatThemeOptions = listOf(
        ThemeOption(CHAT_DEFAULT, "Default (Follow App Theme)", "Clean standard conversation background", "#0B1320", "#38BDF8"),
        ThemeOption(CHAT_LOVE, "Love (Floating Hearts)", "Soft rose twilight with gently rising hearts", "#230C1A", "#FB7185"),
        ThemeOption(CHAT_WATERFALL, "Waterfall (Flowing Water)", "Animated cascading aqua streams & mist", "#071E29", "#38BDF8"),
        ThemeOption(CHAT_DESERT, "Desert Dunes", "Warm sunset dunes under desert stars", "#24160C", "#F59E0B"),
        ThemeOption(CHAT_STARRY_NIGHT, "Starry Night", "Deep cosmos with twinkling starfield", "#090D1F", "#818CF8"),
        ThemeOption(CHAT_FOREST_RAIN, "Forest Rain", "Deep pine night with fine rainfall streaks", "#081C15", "#34D399"),
        ThemeOption(CHAT_CUSTOM_PHOTO, "Custom Photo From Gallery", "Set a personal wallpaper just for this chat", "#1E293B", "#60A5FA")
    )

    fun getAppTheme(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_APP_THEME, APP_CLASSIC_DARK).orEmpty().ifBlank { APP_CLASSIC_DARK }

    fun setAppTheme(context: Context, themeId: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_APP_THEME, themeId).apply()
    }

    fun getAppThemeTitle(context: Context): String {
        val cur = getAppTheme(context)
        return appThemeOptions.firstOrNull { it.id == cur }?.title ?: "Classic Dark (Default)"
    }

    fun getChatTheme(context: Context, number: String): String {
        val key = ContactAndCallStore.normalizeNumber(number)
        if (key.isBlank()) return CHAT_DEFAULT
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("chat_theme_$key", CHAT_DEFAULT).orEmpty().ifBlank { CHAT_DEFAULT }
    }

    fun setChatTheme(context: Context, number: String, themeId: String) {
        val key = ContactAndCallStore.normalizeNumber(number)
        if (key.isBlank()) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("chat_theme_$key", themeId).apply()
    }

    fun getAppPhotoFile(context: Context): File = File(context.filesDir, "sc_app_theme_bg.jpg")

    fun getChatPhotoFile(context: Context, number: String): File {
        val key = ContactAndCallStore.normalizeNumber(number).ifBlank { "default" }
        return File(context.filesDir, "sc_chat_bg_$key.jpg")
    }

    fun saveGalleryUriToFile(context: Context, uri: Uri, dest: File): Boolean {
        return try {
            val optsBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, optsBounds) }
            var sample = 1
            while (optsBounds.outWidth / sample > 1280 || optsBounds.outHeight / sample > 1920) sample *= 2
            val optsDecode = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, optsDecode) }
                ?: return false
            FileOutputStream(dest).use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 86, out)
            }
            bmp.recycle()
            true
        } catch (_: Exception) {
            false
        }
    }

    fun createBackgroundDrawable(context: Context, themeId: String, photoFile: File?): Drawable {
        if ((themeId == APP_CUSTOM_PHOTO || themeId == CHAT_CUSTOM_PHOTO) && photoFile != null && photoFile.exists()) {
            try {
                val bmp = BitmapFactory.decodeFile(photoFile.absolutePath)
                if (bmp != null) {
                    val bd = BitmapDrawable(context.resources, bmp).apply { gravity = Gravity.FILL }
                    val scrim = ColorDrawable(Color.argb(155, 8, 13, 22))
                    return LayerDrawable(arrayOf(bd, scrim))
                }
            } catch (_: Exception) {
            }
        }
        val colors = when (themeId) {
            APP_NEON_DRIFT -> intArrayOf(Color.parseColor("#0B081B"), Color.parseColor("#180D2B"), Color.parseColor("#0B1120"))
            APP_SERENE_WATER -> intArrayOf(Color.parseColor("#051923"), Color.parseColor("#0A2938"), Color.parseColor("#081B26"))
            APP_MIDNIGHT_EMERALD -> intArrayOf(Color.parseColor("#061714"), Color.parseColor("#0B251F"), Color.parseColor("#071412"))
            APP_ROYAL_GOLD -> intArrayOf(Color.parseColor("#14110A"), Color.parseColor("#1F180D"), Color.parseColor("#0E0C08"))
            APP_CHRISTMAS -> intArrayOf(Color.parseColor("#0A1726"), Color.parseColor("#0F2338"), Color.parseColor("#09131F"))
            APP_NEW_YEAR -> intArrayOf(Color.parseColor("#110D24"), Color.parseColor("#1A1336"), Color.parseColor("#0C0E1E"))
            CHAT_LOVE -> intArrayOf(Color.parseColor("#210A18"), Color.parseColor("#2E1023"), Color.parseColor("#160813"))
            CHAT_WATERFALL -> intArrayOf(Color.parseColor("#061D2A"), Color.parseColor("#0B2F42"), Color.parseColor("#061621"))
            CHAT_DESERT -> intArrayOf(Color.parseColor("#1F130B"), Color.parseColor("#331D10"), Color.parseColor("#180E08"))
            CHAT_STARRY_NIGHT -> intArrayOf(Color.parseColor("#070B1A"), Color.parseColor("#101835"), Color.parseColor("#060914"))
            CHAT_FOREST_RAIN -> intArrayOf(Color.parseColor("#071913"), Color.parseColor("#0E2A20"), Color.parseColor("#06140F"))
            else -> intArrayOf(Color.parseColor("#0B1320"), Color.parseColor("#0F192B"), Color.parseColor("#09101B"))
        }
        return GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors)
    }

    fun applyAppThemeToActivity(activity: Activity, targetRoot: View? = null) {
        val themeId = getAppTheme(activity)
        val photo = if (themeId == APP_CUSTOM_PHOTO) getAppPhotoFile(activity) else null
        val rootView = targetRoot ?: (activity.findViewById<ViewGroup>(android.R.id.content)?.getChildAt(0))
        rootView?.background = createBackgroundDrawable(activity, themeId, photo)

        val decorContent = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
        val existing = decorContent.findViewWithTag<SmartThemeOverlayView>(TAG_THEME_OVERLAY)
        val needsAnim = themeId in setOf(APP_CHRISTMAS, APP_NEW_YEAR, APP_NEON_DRIFT, APP_SERENE_WATER)

        if (!needsAnim) {
            if (existing != null) decorContent.removeView(existing)
            return
        }
        if (existing != null) {
            existing.setThemeMode(themeId)
        } else {
            val overlay = SmartThemeOverlayView(activity, themeId).apply {
                tag = TAG_THEME_OVERLAY
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            decorContent.addView(overlay)
        }
    }

    fun applyChatThemeToActivity(activity: Activity, number: String) {
        val chatTheme = getChatTheme(activity, number)
        val effectiveTheme = if (chatTheme == CHAT_DEFAULT) getAppTheme(activity) else chatTheme
        val photo = when (effectiveTheme) {
            CHAT_CUSTOM_PHOTO -> getChatPhotoFile(activity, number)
            APP_CUSTOM_PHOTO -> getAppPhotoFile(activity)
            else -> null
        }

        val decorContent = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
        val mainRoot = decorContent.getChildAt(0)
        mainRoot?.background = createBackgroundDrawable(activity, effectiveTheme, photo)

        val existing = decorContent.findViewWithTag<SmartThemeOverlayView>(TAG_THEME_OVERLAY)
        val animThemes = setOf(
            APP_CHRISTMAS, APP_NEW_YEAR, APP_NEON_DRIFT, APP_SERENE_WATER,
            CHAT_LOVE, CHAT_WATERFALL, CHAT_DESERT, CHAT_STARRY_NIGHT, CHAT_FOREST_RAIN
        )
        if (effectiveTheme !in animThemes) {
            if (existing != null) decorContent.removeView(existing)
            return
        }
        if (existing != null) {
            existing.setThemeMode(effectiveTheme)
        } else {
            val overlay = SmartThemeOverlayView(activity, effectiveTheme).apply {
                tag = TAG_THEME_OVERLAY
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            decorContent.addView(overlay)
        }
    }

    fun showAppThemePickerDialog(activity: Activity, onApplied: () -> Unit) {
        showThemePickerSheet(
            activity = activity,
            title = "🎨 App Theme",
            subtitle = "Applies across SmartComm (never changes your ringtones)",
            options = appThemeOptions,
            currentId = getAppTheme(activity)
        ) { chosen ->
            if (chosen.id == APP_CUSTOM_PHOTO) {
                ThemePhotoPickerActivity.launchForApp(activity)
            } else {
                setAppTheme(activity, chosen.id)
                applyAppThemeToActivity(activity)
                Toast.makeText(activity, "Theme set: ${chosen.title}", Toast.LENGTH_SHORT).show()
                onApplied()
            }
        }
    }

    fun showChatThemePickerDialog(activity: Activity, number: String, contactName: String, onApplied: () -> Unit) {
        showThemePickerSheet(
            activity = activity,
            title = "🎨 Chat Theme • $contactName",
            subtitle = "Personalize the background for this conversation only",
            options = chatThemeOptions,
            currentId = getChatTheme(activity, number)
        ) { chosen ->
            if (chosen.id == CHAT_CUSTOM_PHOTO) {
                ThemePhotoPickerActivity.launchForChat(activity, number)
            } else {
                setChatTheme(activity, number, chosen.id)
                applyChatThemeToActivity(activity, number)
                Toast.makeText(activity, "Chat theme set: ${chosen.title}", Toast.LENGTH_SHORT).show()
                onApplied()
            }
        }
    }

    private fun showThemePickerSheet(
        activity: Activity,
        title: String,
        subtitle: String,
        options: List<ThemeOption>,
        currentId: String,
        onSelected: (ThemeOption) -> Unit
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = UiHelpers.dp(activity, 24).toFloat()
                setColor(Color.parseColor("#111A2B"))
                setStroke(UiHelpers.dp(activity, 1), Color.parseColor("#2A3F5F"))
            }
            val pad = UiHelpers.dp(activity, 18)
            setPadding(pad, pad, pad, pad)
        }

        card.addView(TextView(activity).apply {
            text = title
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        })
        card.addView(TextView(activity).apply {
            text = subtitle
            textSize = 12f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, UiHelpers.dp(activity, 3), 0, UiHelpers.dp(activity, 12))
        })

        val sv = ScrollView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiHelpers.dp(activity, 380))
        }
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        for (opt in options) {
            val selected = (opt.id == currentId)
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = UiHelpers.dp(activity, 14).toFloat()
                    setColor(Color.parseColor(if (selected) "#1A2E4A" else "#162133"))
                    setStroke(
                        UiHelpers.dp(activity, if (selected) 2 else 1),
                        Color.parseColor(if (selected) opt.accentHex else "#24354E")
                    )
                }
                val rp = UiHelpers.dp(activity, 12)
                setPadding(rp, rp, rp, rp)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = UiHelpers.dp(activity, 8)
                }
                setOnClickListener {
                    dialog.dismiss()
                    onSelected(opt)
                }
            }

            val swatch = View(activity).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor(opt.previewHex))
                    setStroke(UiHelpers.dp(activity, 2), Color.parseColor(opt.accentHex))
                }
                layoutParams = LinearLayout.LayoutParams(UiHelpers.dp(activity, 30), UiHelpers.dp(activity, 30)).apply {
                    marginEnd = UiHelpers.dp(activity, 12)
                }
            }
            val col = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            col.addView(TextView(activity).apply {
                text = if (selected) "${opt.title} ✓" else opt.title
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
            })
            col.addView(TextView(activity).apply {
                text = opt.subtitle
                textSize = 11.5f
                setTextColor(Color.parseColor("#94A3B8"))
                setPadding(0, UiHelpers.dp(activity, 2), 0, 0)
            })
            row.addView(swatch)
            row.addView(col)
            list.addView(row)
        }
        sv.addView(list)
        card.addView(sv)

        val closeBtn = TextView(activity).apply {
            text = "Close"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#BAE6FD"))
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = UiHelpers.dp(activity, 18).toFloat()
                setColor(Color.parseColor("#1D2C43"))
            }
            setPadding(UiHelpers.dp(activity, 24), UiHelpers.dp(activity, 9), UiHelpers.dp(activity, 24), UiHelpers.dp(activity, 9))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = UiHelpers.dp(activity, 10)
            }
            setOnClickListener { dialog.dismiss() }
        }
        card.addView(closeBtn)

        dialog.setContentView(card)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout((activity.resources.displayMetrics.widthPixels * 0.92f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.CENTER)
        }
        dialog.show()
    }
}

class SmartThemeOverlayView(context: Context, private var mode: String) : View(context) {

    private data class Particle(var x: Float, var y: Float, var vx: Float, var vy: Float, var size: Float, var alpha: Int, var phase: Float)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val particles = ArrayList<Particle>()
    private var tick = 0f
    private var active = true

    init {
        isClickable = false
        isFocusable = false
        seedParticles()
    }

    fun setThemeMode(newMode: String) {
        mode = newMode
        seedParticles()
        invalidate()
    }

    private fun seedParticles() {
        particles.clear()
        val count = when (mode) {
            SmartThemeEngine.CHAT_FOREST_RAIN, SmartThemeEngine.CHAT_WATERFALL -> 42
            SmartThemeEngine.CHAT_STARRY_NIGHT, SmartThemeEngine.APP_NEW_YEAR -> 34
            SmartThemeEngine.APP_CHRISTMAS -> 36
            else -> 22
        }
        for (i in 0 until count) {
            particles.add(
                Particle(
                    x = Random.nextFloat(),
                    y = Random.nextFloat(),
                    vx = (Random.nextFloat() - 0.5f) * 0.004f,
                    vy = 0.002f + Random.nextFloat() * 0.008f,
                    size = 2f + Random.nextFloat() * 5f,
                    alpha = 40 + Random.nextInt(95),
                    phase = Random.nextFloat() * 6.28f
                )
            )
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        active = true
        postInvalidateOnAnimation()
    }

    override fun onDetachedFromWindow() {
        active = false
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        tick += 0.04f

        when (mode) {
            SmartThemeEngine.APP_CHRISTMAS -> drawSnowfall(canvas, w, h)
            SmartThemeEngine.APP_NEW_YEAR -> drawFireworks(canvas, w, h)
            SmartThemeEngine.APP_NEON_DRIFT -> drawNeonDrift(canvas, w, h)
            SmartThemeEngine.APP_SERENE_WATER -> drawSereneWater(canvas, w, h)
            SmartThemeEngine.CHAT_LOVE -> drawFloatingHearts(canvas, w, h)
            SmartThemeEngine.CHAT_WATERFALL -> drawWaterfall(canvas, w, h)
            SmartThemeEngine.CHAT_DESERT -> drawDesertDunes(canvas, w, h)
            SmartThemeEngine.CHAT_STARRY_NIGHT -> drawStarryNight(canvas, w, h)
            SmartThemeEngine.CHAT_FOREST_RAIN -> drawForestRain(canvas, w, h)
        }

        if (active) {
            postDelayed({ if (active) invalidate() }, 42L)
        }
    }

    private fun drawSnowfall(c: Canvas, w: Float, h: Float) {
        paint.style = Paint.Style.FILL
        for (p in particles) {
            p.y += p.vy * 0.55f
            p.x += sin(tick + p.phase) * 0.0012f
            if (p.y > 1f) { p.y = 0f; p.x = Random.nextFloat() }
            paint.color = Color.argb(p.alpha, 226, 242, 255)
            c.drawCircle(p.x * w, p.y * h, p.size, paint)
        }
    }

    private fun drawFireworks(c: Canvas, w: Float, h: Float) {
        paint.style = Paint.Style.FILL
        val colors = intArrayOf(Color.rgb(251, 191, 36), Color.rgb(56, 189, 248), Color.rgb(244, 114, 182), Color.rgb(110, 231, 183))
        for ((idx, p) in particles.withIndex()) {
            val pulse = ((sin(tick * 1.4f + p.phase) + 1f) * 0.5f)
            val a = (25 + pulse * 100).toInt()
            val col = colors[idx % colors.size]
            paint.color = Color.argb(a, Color.red(col), Color.green(col), Color.blue(col))
            c.drawCircle(p.x * w, p.y * h, p.size * (0.6f + pulse * 0.8f), paint)
        }
    }

    private fun drawNeonDrift(c: Canvas, w: Float, h: Float) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.2f
        val horizonY = h * 0.68f
        val vanishX = w * (0.5f + 0.08f * sin(tick * 0.5f))
        paint.color = Color.argb(42, 56, 189, 248)
        for (i in -3..3) {
            c.drawLine(vanishX, horizonY, w * 0.5f + i * w * 0.28f, h, paint)
        }
        val gridPhase = (tick * 0.35f) % 1f
        for (k in 0..4) {
            val t = ((k / 5f) + gridPhase) % 1f
            val y = horizonY + (h - horizonY) * t * t
            paint.color = Color.argb((20 + t * 55).toInt(), 244, 63, 94)
            c.drawLine(0f, y, w, y, paint)
        }
        val driftX = w * (0.52f + 0.14f * sin(tick * 0.8f))
        val carY = h * 0.83f
        paint.strokeWidth = 5f
        paint.color = Color.argb(72, 244, 63, 94)
        path.reset()
        path.moveTo(driftX - 42f, carY)
        path.quadTo(driftX - 110f, carY + 60f, driftX - 180f, h)
        c.drawPath(path, paint)
        path.reset()
        path.moveTo(driftX + 42f, carY)
        path.quadTo(driftX - 20f, carY + 60f, driftX - 80f, h)
        c.drawPath(path, paint)
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(95, 251, 113, 133)
        c.drawRoundRect(RectF(driftX - 44f, carY - 5f, driftX + 44f, carY + 5f), 5f, 5f, paint)
    }

    private fun drawSereneWater(c: Canvas, w: Float, h: Float) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f
        for (i in 0..3) {
            val progress = ((tick * 0.25f) + i * 0.25f) % 1f
            val rx = w * (0.08f + progress * 0.36f)
            val ry = rx * 0.32f
            val alpha = ((1f - progress) * 75f).toInt().coerceIn(0, 75)
            paint.color = Color.argb(alpha, 94, 234, 212)
            c.drawOval(RectF(w * 0.5f - rx, h * 0.72f - ry, w * 0.5f + rx, h * 0.72f + ry), paint)
        }
        paint.style = Paint.Style.FILL
        for (p in particles.take(14)) {
            val shimmer = ((sin(tick * 1.2f + p.phase) + 1f) * 0.5f)
            paint.color = Color.argb((20 + shimmer * 55).toInt(), 153, 246, 228)
            val y = h * (0.55f + p.y * 0.42f)
            c.drawRoundRect(RectF(p.x * w - 12f, y, p.x * w + 12f, y + 2.5f), 2f, 2f, paint)
        }
    }

    private fun drawFloatingHearts(c: Canvas, w: Float, h: Float) {
        paint.style = Paint.Style.FILL
        for (p in particles) {
            p.y -= p.vy * 0.45f
            if (p.y < -0.05f) { p.y = 1.05f; p.x = Random.nextFloat() }
            val cx = (p.x + sin(tick + p.phase) * 0.015f) * w
            val cy = p.y * h
            val s = p.size * 2.1f
            paint.color = Color.argb((p.alpha * 0.65f).toInt(), 251, 113, 133)
            path.reset()
            path.moveTo(cx, cy + s * 0.6f)
            path.cubicTo(cx - s, cy - s * 0.1f, cx - s * 0.6f, cy - s, cx, cy - s * 0.35f)
            path.cubicTo(cx + s * 0.6f, cy - s, cx + s, cy - s * 0.1f, cx, cy + s * 0.6f)
            c.drawPath(path, paint)
        }
    }

    private fun drawWaterfall(c: Canvas, w: Float, h: Float) {
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        for (p in particles) {
            p.y += p.vy * 1.4f
            if (p.y > 1.05f) { p.y = -0.08f; p.x = Random.nextFloat() }
            paint.strokeWidth = p.size * 0.7f
            paint.color = Color.argb((p.alpha * 0.55f).toInt(), 56, 189, 248)
            val x = p.x * w
            val y = p.y * h
            c.drawLine(x, y, x, y + 36f + p.size * 6f, paint)
        }
    }

    private fun drawDesertDunes(c: Canvas, w: Float, h: Float) {
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(46, 217, 119, 6)
        path.reset()
        path.moveTo(0f, h)
        path.lineTo(0f, h * 0.78f)
        path.quadTo(w * 0.32f, h * 0.66f, w * 0.68f, h * 0.79f)
        path.quadTo(w * 0.88f, h * 0.86f, w, h * 0.75f)
        path.lineTo(w, h)
        path.close()
        c.drawPath(path, paint)

        paint.color = Color.argb(56, 180, 83, 9)
        path.reset()
        path.moveTo(0f, h)
        path.lineTo(0f, h * 0.88f)
        path.quadTo(w * 0.55f, h * 0.76f, w, h * 0.89f)
        path.lineTo(w, h)
        path.close()
        c.drawPath(path, paint)
    }

    private fun drawStarryNight(c: Canvas, w: Float, h: Float) {
        paint.style = Paint.Style.FILL
        for (p in particles) {
            val tw = ((sin(tick * 1.6f + p.phase) + 1f) * 0.5f)
            paint.color = Color.argb((25 + tw * 105).toInt(), 199, 210, 254)
            c.drawCircle(p.x * w, p.y * h, p.size * 0.45f, paint)
        }
    }

    private fun drawForestRain(c: Canvas, w: Float, h: Float) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.6f
        for (p in particles) {
            p.y += p.vy * 1.8f
            p.x -= 0.002f
            if (p.y > 1.05f) { p.y = -0.05f; p.x = Random.nextFloat() }
            if (p.x < 0f) p.x = 1f
            paint.color = Color.argb((p.alpha * 0.5f).toInt(), 52, 211, 153)
            val x = p.x * w
            val y = p.y * h
            c.drawLine(x, y, x - 5f, y + 26f, paint)
        }
    }
}

class ThemePhotoPickerActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_MODE = "mode"
        private const val EXTRA_NUMBER = "number"
        private const val MODE_APP = "app"
        private const val MODE_CHAT = "chat"

        fun launchForApp(context: Context) {
            context.startActivity(Intent(context, ThemePhotoPickerActivity::class.java).apply {
                putExtra(EXTRA_MODE, MODE_APP)
                if (context !is Activity) flags = Intent.FLAG_ACTIVITY_NEW_TASK
            })
        }

        fun launchForChat(context: Context, number: String) {
            context.startActivity(Intent(context, ThemePhotoPickerActivity::class.java).apply {
                putExtra(EXTRA_MODE, MODE_CHAT)
                putExtra(EXTRA_NUMBER, number)
                if (context !is Activity) flags = Intent.FLAG_ACTIVITY_NEW_TASK
            })
        }
    }

    private val picker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_APP
        val number = intent.getStringExtra(EXTRA_NUMBER).orEmpty()
        if (uri != null) {
            val dest = if (mode == MODE_CHAT) SmartThemeEngine.getChatPhotoFile(this, number)
            else SmartThemeEngine.getAppPhotoFile(this)
            val ok = SmartThemeEngine.saveGalleryUriToFile(this, uri, dest)
            if (ok) {
                if (mode == MODE_CHAT) SmartThemeEngine.setChatTheme(this, number, SmartThemeEngine.CHAT_CUSTOM_PHOTO)
                else SmartThemeEngine.setAppTheme(this, SmartThemeEngine.APP_CUSTOM_PHOTO)
                Toast.makeText(this, "Custom wallpaper applied!", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Could not load selected image", Toast.LENGTH_SHORT).show()
            }
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        picker.launch("image/*")
    }
}
