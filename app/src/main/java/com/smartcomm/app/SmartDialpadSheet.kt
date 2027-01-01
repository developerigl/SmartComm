package com.smartcomm.app

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

object SmartDialpadSheet {

    private val PHONE_CANDIDATE_REGEX = Regex("""(?:\+?\d[\d\s\-().]{5,18}\d)""")

    fun extractDialableNumber(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return ""
        val pure = trimmed.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
        if (trimmed.none { it.isLetter() } && pure.isNotBlank()) return normalizeLeadingPlus(pure)
        val match = PHONE_CANDIDATE_REGEX.find(trimmed)
        if (match != null) {
            val cleaned = match.value.filter { it.isDigit() || it == '+' }
            if (cleaned.count { it.isDigit() } in 7..15) return normalizeLeadingPlus(cleaned)
        }
        return if (pure.count { it.isDigit() } >= 3) normalizeLeadingPlus(pure) else ""
    }

    private fun normalizeLeadingPlus(s: String): String {
        if (s.isEmpty()) return s
        val startsPlus = s.startsWith("+")
        val rest = s.replace("+", "")
        return if (startsPlus) "+$rest" else rest
    }

    private fun nameToT9Digits(name: String): String {
        val sb = StringBuilder(name.length)
        for (ch in name.lowercase(Locale.US)) {
            when (ch) {
                'a', 'b', 'c' -> sb.append('2')
                'd', 'e', 'f' -> sb.append('3')
                'g', 'h', 'i' -> sb.append('4')
                'j', 'k', 'l' -> sb.append('5')
                'm', 'n', 'o' -> sb.append('6')
                'p', 'q', 'r', 's' -> sb.append('7')
                't', 'u', 'v' -> sb.append('8')
                'w', 'x', 'y', 'z' -> sb.append('9')
                in '0'..'9' -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun readClipboardPhoneNumber(context: Context): String {
        return try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return ""
            if (!cm.hasPrimaryClip()) return ""
            val clipText = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            if (clipText.isBlank()) return ""
            val extracted = extractDialableNumber(clipText)
            if (extracted.count { it.isDigit() } in 7..15) extracted else ""
        } catch (_: Exception) { "" }
    }

    fun showPhoneNumberActionSheet(activity: Activity, number: String, guessedName: String = "", onSaved: () -> Unit = {}) {
        if (activity.isFinishing || activity.isDestroyed) return
        val resolved = ContactAndCallStore.resolveContactName(activity, number)
        val isSaved = ContactAndCallStore.isSavedInContacts(activity, number)
        val displayTitle = when {
            resolved != number && resolved != "Unknown" -> "$resolved ($number)"
            guessedName.isNotBlank() -> "$guessedName ($number)"
            else -> number
        }
        val items = arrayOf(
            "📞 Call $number",
            "💬 Message $number",
            if (isSaved) "✏️ Edit Contact" else "👤 Add to Contacts",
            "📋 Copy Number"
        )
        AlertDialog.Builder(activity)
            .setTitle(displayTitle)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> SmartSimCallPicker.placeCallSmart(activity, number, resolved)
                    1 -> {
                        val targetName = if (resolved != number && resolved != "Unknown") resolved else guessedName.ifBlank { number }
                        activity.startActivity(Intent(activity, ChatActivity::class.java).apply {
                            putExtra(ChatActivity.EXTRA_NUMBER, number); putExtra(ChatActivity.EXTRA_NAME, targetName)
                        })
                    }
                    2 -> {
                        val preName = if (resolved != number && resolved != "Unknown") resolved else guessedName
                        SmartContactEditor.openEditOrAddContact(activity, number, preName, onSaved)
                    }
                    3 -> {
                        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Phone Number", number))
                        Toast.makeText(activity, "Copied $number", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun show(activity: Activity, initialNumber: String = "", onContactChanged: () -> Unit = {}) {
        if (activity.isFinishing || activity.isDestroyed) return

        var allContacts: List<ContactEntry> = emptyList()
        Thread {
            try { allContacts = ContactAndCallStore.getAllContacts(activity.applicationContext, "") } catch (_: Exception) {}
        }.start()

        var clipboardPromptChecked = false
        var checkClipboardPrompt: (() -> Unit)? = null

        val dialog = object : Dialog(activity) {
            override fun onWindowFocusChanged(hasFocus: Boolean) {
                super.onWindowFocusChanged(hasFocus)
                if (hasFocus && !clipboardPromptChecked) checkClipboardPrompt?.invoke()
            }
        }
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = SnowCapCardDrawable(activity, fillColor = Color.parseColor(ChristmasTheme.BG_NIGHT), strokeColor = Color.parseColor(ChristmasTheme.WARM_GOLD), cornerDp = 22f, showSnowCap = true)
            val pad = UiHelpers.dp(activity, 16)
            setPadding(pad, UiHelpers.dp(activity, 14), pad, UiHelpers.dp(activity, 16))
        }

        val topRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = UiHelpers.dp(activity, 8) }
        }
        topRow.addView(View(activity).apply { layoutParams = LinearLayout.LayoutParams(UiHelpers.dp(activity, 32), 1) })
        val handleWrap = LinearLayout(activity).apply { gravity = Gravity.CENTER; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        handleWrap.addView(View(activity).apply {
            background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor("#3B4D6B"), 4)
            layoutParams = LinearLayout.LayoutParams(UiHelpers.dp(activity, 42), UiHelpers.dp(activity, 4))
        })
        topRow.addView(handleWrap)
        topRow.addView(TextView(activity).apply {
            text = "✕"; textSize = 16f; setTextColor(Color.parseColor("#CBD5E1")); gravity = Gravity.CENTER
            setPadding(UiHelpers.dp(activity, 8), UiHelpers.dp(activity, 2), UiHelpers.dp(activity, 4), UiHelpers.dp(activity, 2))
            setOnClickListener { dialog.dismiss() }
        })
        root.addView(topRow)

        val inputRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor(ChristmasTheme.SEARCH_BG), 16, Color.parseColor(ChristmasTheme.CARD_STROKE))
            setPadding(UiHelpers.dp(activity, 14), UiHelpers.dp(activity, 8), UiHelpers.dp(activity, 8), UiHelpers.dp(activity, 8))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = UiHelpers.dp(activity, 8) }
        }

        val etNumber = EditText(activity).apply {
            hint = "Enter phone number"
            setTextColor(Color.WHITE); setHintTextColor(Color.parseColor("#7D8DA6"))
            textSize = 22f; typeface = Typeface.DEFAULT_BOLD; background = null
            isSingleLine = true; gravity = Gravity.CENTER_VERTICAL
            inputType = InputType.TYPE_CLASS_PHONE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) showSoftInputOnFocus = false
            setTextIsSelectable(true)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            if (initialNumber.isNotBlank()) {
                val cleaned = extractDialableNumber(initialNumber).ifBlank { initialNumber.trim() }
                setText(cleaned); setSelection(cleaned.length)
            }
        }

        val btnBackspace = TextView(activity).apply {
            text = "⌫"; textSize = 19f; setTextColor(Color.parseColor("#CBD5E1")); gravity = Gravity.CENTER
            setPadding(UiHelpers.dp(activity, 12), UiHelpers.dp(activity, 6), UiHelpers.dp(activity, 8), UiHelpers.dp(activity, 6))
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                val txt = etNumber.text ?: return@setOnClickListener
                val s = etNumber.selectionStart.coerceAtLeast(0); val e = etNumber.selectionEnd.coerceAtLeast(0)
                if (s != e) txt.delete(minOf(s, e), maxOf(s, e))
                else if (s > 0) txt.delete(s - 1, s)
                else if (txt.isNotEmpty()) txt.delete(txt.length - 1, txt.length)
            }
            setOnLongClickListener { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); etNumber.setText(""); true }
        }
        inputRow.addView(etNumber); inputRow.addView(btnBackspace)
        root.addView(inputRow)

        var detectedClipboardNumber = ""
        val clipPromptCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor("#18253E"), 14, Color.parseColor(ChristmasTheme.WARM_GOLD))
            val cp = UiHelpers.dp(activity, 10); setPadding(cp, cp, cp, cp)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = UiHelpers.dp(activity, 8) }
        }
        val tvClipPromptTitle = TextView(activity).apply { textSize = 12.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.parseColor("#FEF3C7")) }
        val tvClipPromptSub = TextView(activity).apply {
            text = "Do you want to paste this number here?"; textSize = 11.5f; setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, UiHelpers.dp(activity, 2), 0, UiHelpers.dp(activity, 8))
        }
        val clipBtnRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        clipBtnRow.addView(TextView(activity).apply {
            text = "No"; textSize = 12f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.parseColor("#CBD5E1")); gravity = Gravity.CENTER
            background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor("#24344A"), 10, Color.parseColor(ChristmasTheme.CARD_STROKE))
            setPadding(UiHelpers.dp(activity, 16), UiHelpers.dp(activity, 6), UiHelpers.dp(activity, 16), UiHelpers.dp(activity, 6))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiHelpers.dp(activity, 8) }
            setOnClickListener { clipPromptCard.visibility = View.GONE }
        })
        clipBtnRow.addView(TextView(activity).apply {
            text = "Yes, Paste"; textSize = 12f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor(ChristmasTheme.HOLLY_EMERALD), 10, Color.parseColor(ChristmasTheme.WARM_GOLD))
            setPadding(UiHelpers.dp(activity, 16), UiHelpers.dp(activity, 6), UiHelpers.dp(activity, 16), UiHelpers.dp(activity, 6))
            setOnClickListener {
                if (detectedClipboardNumber.isNotBlank()) { etNumber.setText(detectedClipboardNumber); etNumber.setSelection(detectedClipboardNumber.length) }
                clipPromptCard.visibility = View.GONE
            }
        })
        clipPromptCard.addView(tvClipPromptTitle); clipPromptCard.addView(tvClipPromptSub); clipPromptCard.addView(clipBtnRow)
        root.addView(clipPromptCard)

        val llT9Matches = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = UiHelpers.dp(activity, 8) }
        }
        root.addView(llT9Matches)

        var sanitizing = false
        fun refreshT9Matches(current: String) {
            val clean = current.trim()
            if (clean.isNotEmpty()) clipPromptCard.visibility = View.GONE
            val digitsOnly = clean.filter { it.isDigit() }
            if (digitsOnly.length < 2) { llT9Matches.removeAllViews(); llT9Matches.visibility = View.GONE; return }

            val matches = allContacts.filter { c ->
                c.number.filter { it.isDigit() }.contains(digitsOnly) || nameToT9Digits(c.name).contains(digitsOnly)
            }.take(3)

            llT9Matches.removeAllViews()
            if (matches.isEmpty()) {
                val exact = if (digitsOnly.length >= 5) ContactAndCallStore.resolveContactName(activity, clean) else clean
                if (exact != clean && exact != "Unknown") {
                    llT9Matches.addView(TextView(activity).apply { text = "Saved Contact: $exact"; textSize = 12f; setTextColor(Color.parseColor("#6EE7B7")); gravity = Gravity.CENTER })
                    llT9Matches.visibility = View.VISIBLE
                } else {
                    llT9Matches.visibility = View.GONE
                }
                return
            }

            for (entry in matches) {
                val chip = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor("#16233A"), 12, Color.parseColor(ChristmasTheme.CARD_STROKE))
                    setPadding(UiHelpers.dp(activity, 12), UiHelpers.dp(activity, 7), UiHelpers.dp(activity, 12), UiHelpers.dp(activity, 7))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = UiHelpers.dp(activity, 4) }
                    setOnClickListener {
                        sanitizing = true; etNumber.setText(entry.number); etNumber.setSelection(entry.number.length); sanitizing = false
                        llT9Matches.visibility = View.GONE
                    }
                }
                chip.addView(TextView(activity).apply { text = entry.name; textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); isSingleLine = true; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
                chip.addView(TextView(activity).apply { text = entry.number; textSize = 12f; setTextColor(Color.parseColor(ChristmasTheme.ICE_CYAN)) })
                llT9Matches.addView(chip)
            }
            llT9Matches.visibility = View.VISIBLE
        }
        refreshT9Matches(etNumber.text.toString())

        etNumber.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (sanitizing) return
                val raw = s?.toString().orEmpty()
                if (raw.any { !it.isDigit() && it != '+' && it != '*' && it != '#' }) {
                    val cleaned = extractDialableNumber(raw)
                    if (cleaned.isNotBlank() && cleaned != raw) {
                        sanitizing = true; etNumber.setText(cleaned); etNumber.setSelection(cleaned.length); sanitizing = false
                        refreshT9Matches(cleaned); return
                    }
                }
                refreshT9Matches(raw)
            }
        })

        checkClipboardPrompt = {
            if (!clipboardPromptChecked && etNumber.text.isNullOrBlank()) {
                val found = readClipboardPhoneNumber(activity)
                if (found.isNotBlank()) {
                    clipboardPromptChecked = true; detectedClipboardNumber = found
                    val resolved = ContactAndCallStore.resolveContactName(activity, found)
                    val label = if (resolved != found && resolved != "Unknown") "$resolved ($found)" else found
                    tvClipPromptTitle.text = "📋 Copied number: $label"
                    clipPromptCard.visibility = View.VISIBLE
                }
            }
        }

        fun insertChar(view: View, ch: String) {
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            val txt = etNumber.text ?: return
            val s = etNumber.selectionStart.coerceIn(0, txt.length); val e = etNumber.selectionEnd.coerceIn(0, txt.length)
            txt.replace(minOf(s, e), maxOf(s, e), ch)
        }

        val rows = listOf(
            listOf("1" to "", "2" to "ABC", "3" to "DEF"),
            listOf("4" to "GHI", "5" to "JKL", "6" to "MNO"),
            listOf("7" to "PQRS", "8" to "TUV", "9" to "WXYZ"),
            listOf("*" to "", "0" to "+", "#" to "")
        )
        for (rowData in rows) {
            val rowLayout = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = UiHelpers.dp(activity, 8) }
            }
            for ((digit, sub) in rowData) {
                val keyBtn = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                    background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor(ChristmasTheme.CARD_DARK), 16, Color.parseColor(ChristmasTheme.CARD_STROKE))
                    layoutParams = LinearLayout.LayoutParams(0, UiHelpers.dp(activity, 56), 1f).apply { marginStart = UiHelpers.dp(activity, 4); marginEnd = UiHelpers.dp(activity, 4) }
                    setOnClickListener { insertChar(it, digit) }
                    if (digit == "0") setOnLongClickListener { insertChar(it, "+"); true }
                }
                keyBtn.addView(TextView(activity).apply { text = digit; textSize = 21f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); gravity = Gravity.CENTER })
                if (sub.isNotEmpty()) keyBtn.addView(TextView(activity).apply { text = sub; textSize = 9.5f; setTextColor(Color.parseColor("#94A3B8")); gravity = Gravity.CENTER })
                rowLayout.addView(keyBtn)
            }
            root.addView(rowLayout)
        }

        val actionRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = UiHelpers.dp(activity, 8) }
        }
        actionRow.addView(TextView(activity).apply {
            text = "💬 Chat"; textSize = 13.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor("#1D4E89"), 16, Color.parseColor(ChristmasTheme.ICE_CYAN))
            layoutParams = LinearLayout.LayoutParams(0, UiHelpers.dp(activity, 50), 1f).apply { marginEnd = UiHelpers.dp(activity, 6) }
            setOnClickListener {
                val num = extractDialableNumber(etNumber.text.toString()).ifBlank { etNumber.text.toString().trim() }
                if (num.isBlank()) { Toast.makeText(activity, "Enter a phone number first", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
                dialog.dismiss()
                activity.startActivity(Intent(activity, ChatActivity::class.java).apply {
                    putExtra(ChatActivity.EXTRA_NUMBER, num); putExtra(ChatActivity.EXTRA_NAME, ContactAndCallStore.resolveContactName(activity, num))
                })
            }
        })
        actionRow.addView(TextView(activity).apply {
            text = "📞 Call"; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor(ChristmasTheme.HOLLY_EMERALD), 16, Color.parseColor(ChristmasTheme.WARM_GOLD))
            layoutParams = LinearLayout.LayoutParams(0, UiHelpers.dp(activity, 50), 1.35f).apply { marginStart = UiHelpers.dp(activity, 4); marginEnd = UiHelpers.dp(activity, 4) }
            setOnClickListener {
                val num = extractDialableNumber(etNumber.text.toString()).ifBlank { etNumber.text.toString().trim() }
                if (num.isBlank()) { Toast.makeText(activity, "Enter a phone number first", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
                dialog.dismiss(); SmartSimCallPicker.placeCallSmart(activity, num)
            }
        })
        actionRow.addView(TextView(activity).apply {
            text = "+ Save"; textSize = 13.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor("#24344A"), 16, Color.parseColor(ChristmasTheme.CARD_STROKE))
            layoutParams = LinearLayout.LayoutParams(0, UiHelpers.dp(activity, 50), 0.9f).apply { marginStart = UiHelpers.dp(activity, 6) }
            setOnClickListener {
                val num = extractDialableNumber(etNumber.text.toString()).ifBlank { etNumber.text.toString().trim() }
                dialog.dismiss(); SmartContactEditor.openEditOrAddContact(activity, num, "", onContactChanged)
            }
        })
        root.addView(actionRow)

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout((activity.resources.displayMetrics.widthPixels * 0.94f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
        }
        dialog.setOnShowListener { root.postDelayed({ checkClipboardPrompt?.invoke() }, 120L) }
        dialog.show()
    }

    fun showSaveContactDialog(activity: Activity, prefillNumber: String = "", prefillName: String = "", onSaved: () -> Unit = {}) {
        SmartContactEditor.openEditOrAddContact(activity, prefillNumber, prefillName, onSaved)
    }
}
