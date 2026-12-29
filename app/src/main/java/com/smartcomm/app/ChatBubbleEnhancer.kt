package com.smartcomm.app

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.TextWatcher
import android.text.style.ClickableSpan
import android.util.Patterns
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Runtime enhancer for ChatActivity (and reusable sentence auto-capitalizer):
 *  1. Automatic sentence & new-paragraph capitalization on every chat composer EditText.
 *  2. Smart clickable entities inside EVERY message bubble (non-overlapping):
 *     - Phone Numbers   -> Tap prompts Call / Message / Save / Copy (+ inline quick chips).
 *     - Email Addresses -> Opens email app automatically if 1 is installed; prompts chooser if 2+.
 *     - Web Links       -> Always prompts which browser to open the link with.
 *  3. Surfaces exact media upload/SMS failure details on queued media bubbles.
 */
object ChatBubbleEnhancer {

    private const val TAG_PHONE_CHIPS_ROW = "sc_phone_chips_row"
    private val lifecycleInstalled = AtomicBoolean(false)
    private val installedRoots = Collections.newSetFromMap(WeakHashMap<ViewGroup, Boolean>())
    private val autoCapInstalled = Collections.newSetFromMap(WeakHashMap<EditText, Boolean>())
    private val touchHandlerInstalled = Collections.newSetFromMap(WeakHashMap<TextView, Boolean>())

    private data class ExtractedContact(val number: String, val contactName: String)

    private val phoneRegex = Regex("""(?<![\dA-Za-z])(\+?\d[\d\s\-().]{5,18}\d)(?![\dA-Za-z])""")
    private val dateRegex = Regex("""^\d{4}[-/.]\d{2}[-/.]\d{2}$""")
    private val cardNameRegex = Regex("""Contact:\s*([^\n]+)""", RegexOption.IGNORE_CASE)

    fun installGlobally(app: Application) {
        if (!lifecycleInstalled.compareAndSet(false, true)) return
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) { attachIfChatActivity(activity) }
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    fun attachIfChatActivity(activity: Activity) {
        if (activity.javaClass.simpleName != "ChatActivity") return
        val contentRoot = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        if (!installedRoots.add(contentRoot)) {
            contentRoot.post { scanChatTree(activity, contentRoot) }
            return
        }
        val listener = ViewTreeObserver.OnGlobalLayoutListener {
            if (!activity.isFinishing && !activity.isDestroyed) scanChatTree(activity, contentRoot)
        }
        contentRoot.viewTreeObserver.addOnGlobalLayoutListener(listener)
        contentRoot.post { scanChatTree(activity, contentRoot) }
    }

    /**
     * Enables both IME sentence capitalization (TYPE_TEXT_FLAG_CAP_SENTENCES) and a smart
     * non-intrusive TextWatcher fallback so the first character, every new paragraph, and
     * every letter typed after '.', '?', '!', or '…' is always capitalized.
     */
    fun attachSentenceAutoCap(et: EditText) {
        if (!autoCapInstalled.add(et)) return
        val curType = et.inputType
        val cls = curType and InputType.TYPE_MASK_CLASS
        if (cls != 0 && cls != InputType.TYPE_CLASS_TEXT) return
        val variation = curType and InputType.TYPE_MASK_VARIATION
        if (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
            variation == InputType.TYPE_TEXT_VARIATION_URI
        ) return

        val desiredType = (curType and InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS.inv()) or
            InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_AUTO_CORRECT

        if (et.inputType != desiredType) {
            val selS = et.selectionStart
            val selE = et.selectionEnd
            et.inputType = desiredType
            et.isSingleLine = false
            if (selS >= 0 && selE >= 0 && selS <= et.length() && selE <= et.length()) {
                et.setSelection(selS, selE)
            }
        }

        et.addTextChangedListener(object : TextWatcher {
            private var adjusting = false
            private var insertedIndex = -1

            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (adjusting) return
                insertedIndex = if (count == 1 && s != null && start in 0 until s.length && s[start].isLowerCase()) {
                    start
                } else {
                    -1
                }
            }

            override fun afterTextChanged(s: Editable?) {
                if (adjusting || s == null || insertedIndex !in 0 until s.length) return
                val idx = insertedIndex
                insertedIndex = -1
                if (!shouldCapitalizeAt(s, idx)) return
                val upper = s[idx].uppercaseChar().toString()
                adjusting = true
                try {
                    s.replace(idx, idx + 1, upper)
                } finally {
                    adjusting = false
                }
            }
        })
    }

    private fun shouldCapitalizeAt(text: CharSequence, idx: Int): Boolean {
        if (idx == 0) return true
        var j = idx - 1
        var sawSpace = false
        var sawNewline = false

        while (j >= 0) {
            val c = text[j]
            when {
                c == '\n' || c == '\r' -> {
                    sawNewline = true
                    j--
                }
                c == ' ' || c == '\t' -> {
                    sawSpace = true
                    j--
                }
                c == '"' || c == '\'' || c == '(' || c == '[' || c == '“' || c == '‘' -> {
                    j--
                }
                else -> break
            }
        }
        if (j < 0 || sawNewline) return true
        val prev = text[j]
        return (prev == '.' || prev == '?' || prev == '!' || prev == '…') && sawSpace
    }

    /**
     * Opens an email address:
     *  - If exactly 1 email app is installed, opens it automatically.
     *  - If 2+ email apps are installed, prompts the user which email app to use.
     */
    private fun openEmailSmart(activity: Activity, email: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        val emailIntent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:${email.trim()}")
        }
        try {
            val pm = activity.packageManager
            val handlers = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(emailIntent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(emailIntent, PackageManager.MATCH_ALL)
            }
            val uniquePackages = handlers.mapNotNull { it.activityInfo?.packageName }.distinct()
            when {
                uniquePackages.size == 1 -> {
                    emailIntent.setPackage(uniquePackages.first())
                    activity.startActivity(emailIntent)
                }
                uniquePackages.size > 1 -> {
                    activity.startActivity(Intent.createChooser(emailIntent, "Choose email app"))
                }
                else -> {
                    // Fallback when OEM restricts query visibility
                    activity.startActivity(Intent.createChooser(emailIntent, "Choose email app"))
                }
            }
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, "No email app found on this device", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            try {
                activity.startActivity(Intent.createChooser(emailIntent, "Choose email app"))
            } catch (_: Exception) {
                Toast.makeText(activity, "Unable to open email app", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * Opens a web link and ALWAYS prompts which browser to use (even if a default browser is set).
     */
    private fun openWebLinkWithBrowserChooser(activity: Activity, rawUrl: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        val trimmed = rawUrl.trim().trimEnd('.', ',', ';', ')', ']')
        val normalized = if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            trimmed
        } else {
            "https://$trimmed"
        }
        val uri = try {
            Uri.parse(normalized)
        } catch (_: Exception) {
            Toast.makeText(activity, "Invalid link", Toast.LENGTH_SHORT).show()
            return
        }
        val viewIntent = Intent(Intent.ACTION_VIEW, uri).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        try {
            val chooser = Intent.createChooser(viewIntent, "Open link with browser")
            activity.startActivity(chooser)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, "No web browser found on this device", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(activity, "Unable to open link", Toast.LENGTH_SHORT).show()
        }
    }

    private fun extractNonOverlappingRanges(text: String): Triple<List<Pair<IntRange, String>>, List<Pair<IntRange, String>>, List<Pair<IntRange, ExtractedContact>>> {
        val occupied = ArrayList<IntRange>()
        fun overlaps(r: IntRange): Boolean = occupied.any { o -> r.first <= o.last && o.first <= r.last }

        // 1. Emails first (so email domains aren't misread as web links or phone numbers)
        val emails = ArrayList<Pair<IntRange, String>>()
        val emailMatcher = Patterns.EMAIL_ADDRESS.matcher(text)
        while (emailMatcher.find()) {
            val s = emailMatcher.start()
            val e = emailMatcher.end()
            if (s < 0 || e > text.length || s >= e) continue
            val range = s until e
            if (!overlaps(range)) {
                occupied.add(range)
                emails.add(Pair(range, text.substring(s, e)))
            }
        }

        // 2. Web URLs next (so numeric IDs inside URLs aren't misread as phone numbers)
        val urls = ArrayList<Pair<IntRange, String>>()
        val urlMatcher = Patterns.WEB_URL.matcher(text)
        while (urlMatcher.find()) {
            val s = urlMatcher.start()
            val e = urlMatcher.end()
            if (s < 0 || e > text.length || s >= e) continue
            // Skip if immediately preceded by '@' (part of an email address)
            if (s > 0 && text[s - 1] == '@') continue
            val range = s until e
            if (!overlaps(range)) {
                val rawUrl = text.substring(s, e)
                // Ignore pure decimal numbers or tiny false positives without a dot
                if (!rawUrl.contains('.')) continue
                occupied.add(range)
                urls.add(Pair(range, rawUrl))
            }
        }

        // 3. Phone numbers last (skipping anything overlapping an email or URL)
        val cardName = cardNameRegex.find(text)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val phones = ArrayList<Pair<IntRange, ExtractedContact>>()
        for (m in phoneRegex.findAll(text)) {
            val grp = m.groups[1] ?: continue
            val raw = grp.value.trim()
            if (dateRegex.matches(raw)) continue
            val cleaned = SmartDialpadSheet.extractDialableNumber(raw)
            if (cleaned.count { it.isDigit() } !in 7..15) continue
            val range = grp.range
            if (range.first < 0 || range.last >= text.length || overlaps(range)) continue
            occupied.add(range)
            phones.add(Pair(range, ExtractedContact(cleaned, cardName)))
        }

        return Triple(emails, urls, phones)
    }

    private fun scanChatTree(activity: Activity, root: ViewGroup) {
        val scrollViews = ArrayList<ScrollView>()
        val editTexts = ArrayList<EditText>()
        collectChatViews(root, scrollViews, editTexts)

        for (et in editTexts) {
            attachSentenceAutoCap(et)
        }

        for (sv in scrollViews) {
            val child = if (sv.childCount > 0) sv.getChildAt(0) else null
            if (child is LinearLayout) {
                for (i in 0 until child.childCount) {
                    val outer = child.getChildAt(i) as? LinearLayout ?: continue
                    val bubble = if (outer.childCount > 0) outer.getChildAt(0) as? LinearLayout else null
                    if (bubble != null) enhanceSingleBubble(activity, bubble)
                }
            }
        }
    }

    private fun collectChatViews(vg: ViewGroup, scrollOut: MutableList<ScrollView>, editOut: MutableList<EditText>) {
        for (i in 0 until vg.childCount) {
            val v = vg.getChildAt(i)
            when (v) {
                is EditText -> editOut.add(v)
                is ScrollView -> scrollOut.add(v)
                is ViewGroup -> collectChatViews(v, scrollOut, editOut)
            }
        }
    }

    private fun enhanceSingleBubble(activity: Activity, bubble: LinearLayout) {
        val existingChips = bubble.findViewWithTag<View>(TAG_PHONE_CHIPS_ROW)
        val detectedPhones = ArrayList<ExtractedContact>()
        val seenPhoneKeys = HashSet<String>()

        for (j in 0 until bubble.childCount) {
            val v = bubble.getChildAt(j)
            if (v !is TextView || v is EditText) continue
            val rawStr = v.text?.toString().orEmpty()
            if (rawStr.isBlank()) continue

            if (rawStr.startsWith("Waiting for network") || rawStr.startsWith("Waiting for data connection")) {
                val exactErr = MessageStore.getLastSendErrorLatest()
                if (exactErr.isNotBlank() && v.tag != "sc_err_upgraded") {
                    v.tag = "sc_err_upgraded"
                    v.text = "⚠ $exactErr • Tap for details"
                    v.setOnClickListener {
                        AlertDialog.Builder(activity)
                            .setTitle("Media Send Status")
                            .setMessage(exactErr)
                            .setPositiveButton("OK", null).show()
                    }
                }
                continue
            }

            if (rawStr.startsWith("Read more") || rawStr.startsWith("Show less") || rawStr.startsWith("Conversation with ")) continue

            val (emails, urls, phones) = extractNonOverlappingRanges(rawStr)
            for ((_, contact) in phones) {
                if (seenPhoneKeys.add(ContactAndCallStore.normalizeNumber(contact.number))) {
                    detectedPhones.add(contact)
                }
            }

            if (emails.isEmpty() && urls.isEmpty() && phones.isEmpty()) continue

            val stateKey = "sc_entities_v272_${rawStr.hashCode()}"
            if (v.tag == stateKey) continue
            v.tag = stateKey
            v.autoLinkMask = 0
            v.text = buildRichEntitySpannable(activity, rawStr, emails, urls, phones)
            attachSpanTouchHandler(v)
        }

        if (detectedPhones.isNotEmpty() && existingChips == null) {
            val primary = detectedPhones.first()
            val chipRow = LinearLayout(activity).apply {
                tag = TAG_PHONE_CHIPS_ROW
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = UiHelpers.dp(activity, 8); bottomMargin = UiHelpers.dp(activity, 2)
                }
            }

            fun makeChip(label: String, bgHex: String, strokeHex: String, onClick: () -> Unit): TextView = TextView(activity).apply {
                text = label; textSize = 11.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
                background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor(bgHex), 14, Color.parseColor(strokeHex))
                setPadding(UiHelpers.dp(activity, 10), UiHelpers.dp(activity, 5), UiHelpers.dp(activity, 10), UiHelpers.dp(activity, 5))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = UiHelpers.dp(activity, 6)
                }
                setOnClickListener { onClick() }
            }

            chipRow.addView(makeChip("📞 Call", "#0D3B2E", ChristmasTheme.HOLLY_EMERALD) {
                if (detectedPhones.size == 1) UiHelpers.placeCall(activity, primary.number)
                else {
                    val nums = detectedPhones.map { it.number }.toTypedArray()
                    AlertDialog.Builder(activity).setTitle("Choose Number to Call").setItems(nums) { _, idx -> UiHelpers.placeCall(activity, nums[idx]) }.show()
                }
            })
            chipRow.addView(makeChip("💬 Message", "#153254", ChristmasTheme.ICE_CYAN) {
                if (detectedPhones.size == 1) {
                    val resolved = ContactAndCallStore.resolveContactName(activity, primary.number)
                    val targetName = if (resolved == primary.number && primary.contactName.isNotBlank()) primary.contactName else resolved
                    activity.startActivity(Intent(activity, ChatActivity::class.java).apply {
                        putExtra(ChatActivity.EXTRA_NUMBER, primary.number); putExtra(ChatActivity.EXTRA_NAME, targetName)
                    })
                } else {
                    val nums = detectedPhones.map { it.number }.toTypedArray()
                    AlertDialog.Builder(activity).setTitle("Choose Number to Message").setItems(nums) { _, idx ->
                        val n = nums[idx]
                        activity.startActivity(Intent(activity, ChatActivity::class.java).apply {
                            putExtra(ChatActivity.EXTRA_NUMBER, n); putExtra(ChatActivity.EXTRA_NAME, ContactAndCallStore.resolveContactName(activity, n))
                        })
                    }.show()
                }
            })
            chipRow.addView(makeChip("+ Save", "#24344A", ChristmasTheme.WARM_GOLD) {
                SmartDialpadSheet.showSaveContactDialog(activity, primary.number, primary.contactName)
            })
            val insertIdx = (bubble.childCount - 1).coerceAtLeast(0)
            bubble.addView(chipRow, insertIdx)
        }
    }

    private fun buildRichEntitySpannable(
        activity: Activity,
        text: String,
        emails: List<Pair<IntRange, String>>,
        urls: List<Pair<IntRange, String>>,
        phones: List<Pair<IntRange, ExtractedContact>>
    ): SpannableString {
        val sp = SpannableString(text)

        // 1. Email spans (Warm Champagne Gold — auto-opens 1 email app or prompts if 2+)
        for ((range, emailAddr) in emails) {
            sp.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) { openEmailSmart(activity, emailAddr) }
                override fun updateDrawState(ds: TextPaint) {
                    super.updateDrawState(ds)
                    ds.color = Color.parseColor(ChristmasTheme.GOLD_SOFT)
                    ds.isUnderlineText = true
                    ds.isFakeBoldText = true
                }
            }, range.first, range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        // 2. Web Link spans (Sky Cyan — always prompts browser chooser)
        for ((range, rawUrl) in urls) {
            sp.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) { openWebLinkWithBrowserChooser(activity, rawUrl) }
                override fun updateDrawState(ds: TextPaint) {
                    super.updateDrawState(ds)
                    ds.color = Color.parseColor("#80D8FF")
                    ds.isUnderlineText = true
                    ds.isFakeBoldText = true
                }
            }, range.first, range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        // 3. Phone Number spans (Bright Ice Cyan — prompts Call / Message / Save / Copy)
        for ((range, contact) in phones) {
            sp.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) {
                    SmartDialpadSheet.showPhoneNumberActionSheet(activity, contact.number, contact.contactName)
                }
                override fun updateDrawState(ds: TextPaint) {
                    super.updateDrawState(ds)
                    ds.color = Color.parseColor(ChristmasTheme.ICE_CYAN)
                    ds.isUnderlineText = true
                    ds.isFakeBoldText = true
                }
            }, range.first, range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        return sp
    }

    private fun findHitSpan(widget: TextView, event: MotionEvent): ClickableSpan? {
        val text = widget.text as? Spanned ?: return null
        val layout = widget.layout ?: return null
        val x = event.x - widget.totalPaddingLeft + widget.scrollX
        val y = (event.y - widget.totalPaddingTop + widget.scrollY).toInt()
        if (y < 0 || y >= layout.height) return null
        val line = layout.getLineForVertical(y)
        if (x < layout.getLineLeft(line) || x > layout.getLineRight(line)) return null
        val off = layout.getOffsetForHorizontal(line, x)
        val spans = text.getSpans(off, off, ClickableSpan::class.java)
        return spans.firstOrNull()
    }

    private fun attachSpanTouchHandler(tv: TextView) {
        if (!touchHandlerInstalled.add(tv)) return
        val touchSlop = ViewConfiguration.get(tv.context).scaledTouchSlop
        var downSpan: ClickableSpan? = null
        var downX = 0f
        var downY = 0f

        tv.setOnTouchListener { v, event ->
            val widget = v as TextView
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    val hit = findHitSpan(widget, event)
                    if (hit != null) {
                        downSpan = hit
                        downX = event.x
                        downY = event.y
                        true // Claim gesture so parent bubble does not steal ACTION_UP
                    } else {
                        downSpan = null
                        false // Pass plain-text taps straight through to parent bubble actions
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (downSpan != null && (abs(event.x - downX) > touchSlop || abs(event.y - downY) > touchSlop)) {
                        downSpan = null
                    }
                    downSpan != null
                }
                MotionEvent.ACTION_UP -> {
                    val target = downSpan
                    downSpan = null
                    if (target != null) {
                        target.onClick(widget)
                        true
                    } else {
                        false
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    downSpan = null
                    false
                }
                else -> false
            }
        }
    }
}
