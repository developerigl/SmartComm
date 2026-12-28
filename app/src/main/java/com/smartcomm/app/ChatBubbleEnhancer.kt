package com.smartcomm.app

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.style.ClickableSpan
import android.text.util.Linkify
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runtime enhancer for ChatActivity:
 *  - Makes every phone number and shared Contact card inside chat bubbles clickable (Call/Message/Save/Copy)
 *  - Injects inline [Call] [Message] [+ Save] chips inside bubbles containing phone numbers
 *  - Displays real Media Relay upload/SMS error reasons on queued media bubbles
 */
object ChatBubbleEnhancer {

    private const val TAG_ENHANCER_INSTALLED = "sc_chat_enhancer_installed"
    private const val TAG_PHONE_CHIPS_ROW = "sc_phone_chips_row"
    private val lifecycleInstalled = AtomicBoolean(false)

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
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle?) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    fun attachIfChatActivity(activity: Activity) {
        if (activity.javaClass.simpleName != "ChatActivity") return
        val contentRoot = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        if (contentRoot.getTag(TAG_ENHANCER_INSTALLED.hashCode()) == true) {
            contentRoot.post { scanChatTree(activity, contentRoot) }
            return
        }
        contentRoot.setTag(TAG_ENHANCER_INSTALLED.hashCode(), true)
        val listener = ViewTreeObserver.OnGlobalLayoutListener {
            if (!activity.isFinishing && !activity.isDestroyed) scanChatTree(activity, contentRoot)
        }
        contentRoot.viewTreeObserver.addOnGlobalLayoutListener(listener)
        contentRoot.post { scanChatTree(activity, contentRoot) }
    }

    private fun extractPhones(text: String): List<ExtractedContact> {
        val cardName = cardNameRegex.find(text)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val results = ArrayList<ExtractedContact>()
        val seen = HashSet<String>()
        for (m in phoneRegex.findAll(text)) {
            val raw = m.groupValues[1].trim()
            if (dateRegex.matches(raw)) continue
            val cleaned = SmartDialpadSheet.extractDialableNumber(raw)
            if (cleaned.count { it.isDigit() } !in 7..15) continue
            if (seen.add(ContactAndCallStore.normalizeNumber(cleaned))) {
                results.add(ExtractedContact(cleaned, cardName))
            }
        }
        return results
    }

    private fun scanChatTree(activity: Activity, root: ViewGroup) {
        val scrollViews = ArrayList<ScrollView>()
        findScrollViews(root, scrollViews)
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

    private fun findScrollViews(vg: ViewGroup, out: MutableList<ScrollView>) {
        for (i in 0 until vg.childCount) {
            val v = vg.getChildAt(i)
            if (v is ScrollView) out.add(v)
            else if (v is ViewGroup) findScrollViews(v, out)
        }
    }

    private fun enhanceSingleBubble(activity: Activity, bubble: LinearLayout) {
        val existingChips = bubble.findViewWithTag<View>(TAG_PHONE_CHIPS_ROW)
        var detected: List<ExtractedContact> = emptyList()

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
                            .setMessage("$exactErr\n\nTip: Open Security -> Test Photo & Video Media Relay to check your Cloudflare connection.")
                            .setPositiveButton("OK", null).show()
                    }
                }
                continue
            }

            if (rawStr.startsWith("Read more") || rawStr.startsWith("Show less") || rawStr.startsWith("Conversation with ")) continue

            val phones = extractPhones(rawStr)
            if (phones.isEmpty()) continue
            if (detected.isEmpty()) detected = phones

            val stateKey = "sc_phone_linked_${rawStr.hashCode()}"
            if (v.tag == stateKey) continue
            v.tag = stateKey
            v.text = buildClickableSpannable(activity, rawStr)
            attachSpanTouchHandler(v)
        }

        if (detected.isNotEmpty() && existingChips == null) {
            val primary = detected.first()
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
                if (detected.size == 1) UiHelpers.placeCall(activity, primary.number)
                else {
                    val nums = detected.map { it.number }.toTypedArray()
                    AlertDialog.Builder(activity).setTitle("Choose Number to Call").setItems(nums) { _, idx -> UiHelpers.placeCall(activity, nums[idx]) }.show()
                }
            })
            chipRow.addView(makeChip("💬 Message", "#153254", ChristmasTheme.ICE_CYAN) {
                if (detected.size == 1) {
                    val resolved = ContactAndCallStore.resolveContactName(activity, primary.number)
                    val targetName = if (resolved == primary.number && primary.contactName.isNotBlank()) primary.contactName else resolved
                    activity.startActivity(Intent(activity, ChatActivity::class.java).apply {
                        putExtra(ChatActivity.EXTRA_NUMBER, primary.number); putExtra(ChatActivity.EXTRA_NAME, targetName)
                    })
                } else {
                    val nums = detected.map { it.number }.toTypedArray()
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

    private fun buildClickableSpannable(activity: Activity, text: String): SpannableString {
        val sp = SpannableString(text)
        Linkify.addLinks(sp, Linkify.WEB_URLS)
        val cardName = cardNameRegex.find(text)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        for (m in phoneRegex.findAll(text)) {
            val raw = m.groupValues[1].trim()
            if (dateRegex.matches(raw)) continue
            val cleaned = SmartDialpadSheet.extractDialableNumber(raw)
            if (cleaned.count { it.isDigit() } !in 7..15) continue
            val start = m.groups[1]?.range?.first ?: continue
            val end = (m.groups[1]?.range?.last ?: continue) + 1
            if (start < 0 || end > sp.length || start >= end) continue
            val capturedNum = cleaned; val capturedName = cardName
            sp.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) { SmartDialpadSheet.showPhoneNumberActionSheet(activity, capturedNum, capturedName) }
                override fun updateDrawState(ds: TextPaint) {
                    super.updateDrawState(ds); ds.color = Color.parseColor(ChristmasTheme.ICE_CYAN)
                    ds.isUnderlineText = true; ds.isFakeBoldText = true
                }
            }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sp
    }

    private fun attachSpanTouchHandler(tv: TextView) {
        tv.setOnTouchListener { v, event ->
            val widget = v as TextView
            val text = widget.text
            if (text is Spanned && event.action == MotionEvent.ACTION_UP) {
                val layout = widget.layout ?: return@setOnTouchListener false
                val x = (event.x - widget.totalPaddingLeft + widget.scrollX).toInt()
                val y = (event.y - widget.totalPaddingTop + widget.scrollY).toInt()
                val line = layout.getLineForVertical(y)
                val off = layout.getOffsetForHorizontal(line, x.toFloat())
                val spans = text.getSpans(off, off, ClickableSpan::class.java)
                if (spans.isNotEmpty()) { spans[0].onClick(widget); return@setOnTouchListener true }
            }
            false
        }
    }
}
