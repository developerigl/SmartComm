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
import android.view.ViewGroup
import android.view.Window
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * New Year 2027 Midnight Gold Dialpad with native long-press Paste, cursor editing,
 * and a dedicated one-tap Paste button that extracts phone numbers from any copied text.
 */
object SmartDialpadSheet {

    private val PHONE_CANDIDATE_REGEX = Regex("""(?:\+?\d[\d\s\-().]{5,18}\d)""")

    fun extractDialableNumber(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return ""
        val pure = trimmed.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
        if (trimmed.none { it.isLetter() } && pure.isNotBlank()) {
            return normalizeLeadingPlus(pure)
        }
        val match = PHONE_CANDIDATE_REGEX.find(trimmed)
        if (match != null) {
            val cleaned = match.value.filter { it.isDigit() || it == '+' }
            if (cleaned.count { it.isDigit() } in 7..15) {
                return normalizeLeadingPlus(cleaned)
            }
        }
        return if (pure.count { it.isDigit() } >= 3) normalizeLeadingPlus(pure) else ""
    }

    private fun normalizeLeadingPlus(s: String): String {
        if (s.isEmpty()) return s
        val startsPlus = s.startsWith("+")
        val rest = s.replace("+", "")
        return if (startsPlus) "+$rest" else rest
    }

    fun showPhoneNumberActionSheet(
        activity: Activity,
        number: String,
        guessedName: String = "",
        onSaved: () -> Unit = {}
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        val resolved = ContactAndCallStore.resolveContactName(activity, number)
        val displayTitle = when {
            resolved != number && resolved != "Unknown" -> "$resolved ($number)"
            guessedName.isNotBlank() -> "$guessedName ($number)"
            else -> number
        }
        val items = arrayOf("📞 Call $number", "💬 Message $number", "👤 Save to Contacts", "📋 Copy Number")
        AlertDialog.Builder(activity)
            .setTitle(displayTitle)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> UiHelpers.placeCall(activity, number)
                    1 -> {
                        val targetName = if (resolved != number && resolved != "Unknown") resolved else guessedName.ifBlank { number }
                        activity.startActivity(
                            Intent(activity, ChatActivity::class.java).apply {
                                putExtra(ChatActivity.EXTRA_NUMBER, number)
                                putExtra(ChatActivity.EXTRA_NAME, targetName)
                            }
                        )
                    }
                    2 -> {
                        val preName = if (resolved != number && resolved != "Unknown") resolved else guessedName
                        showSaveContactDialog(activity, number, preName, onSaved)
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
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = SnowCapCardDrawable(
                activity,
                fillColor = Color.parseColor(ChristmasTheme.BG_NIGHT),
                strokeColor = Color.parseColor(ChristmasTheme.WARM_GOLD),
                cornerDp = 22f,
                showSnowCap = true
            )
            val pad = UiHelpers.dp(activity, 16)
            setPadding(pad, UiHelpers.dp(activity, 18), pad, UiHelpers.dp(activity, 16))
        }

        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiHelpers.dp(activity, 10)
            }
        }
        headerRow.addView(TextView(activity).apply {
            text = "✨ SmartComm Dialpad • 2027"
            setTextColor(Color.parseColor(ChristmasTheme.WARM_GOLD))
            textSize = 14f; typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        headerRow.addView(TextView(activity).apply {
            text = "✕"; textSize = 16f; setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(UiHelpers.dp(activity, 10), UiHelpers.dp(activity, 4), UiHelpers.dp(activity, 4), UiHelpers.dp(activity, 4))
            setOnClickListener { dialog.dismiss() }
        })
        root.addView(headerRow)

        val inputRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor(ChristmasTheme.SEARCH_BG), 16, Color.parseColor(ChristmasTheme.CARD_STROKE))
            setPadding(UiHelpers.dp(activity, 12), UiHelpers.dp(activity, 6), UiHelpers.dp(activity, 8), UiHelpers.dp(activity, 6))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiHelpers.dp(activity, 6)
            }
        }

        val etNumber = EditText(activity).apply {
            hint = "Enter or paste number"
            setTextColor(Color.WHITE); setHintTextColor(Color.parseColor("#7D8DA6"))
            textSize = 21f; typeface = Typeface.DEFAULT_BOLD; background = null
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

        val btnPaste = TextView(activity).apply {
            text = "Paste"; textSize = 12f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FEF3C7")); gravity = Gravity.CENTER
            background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor("#2A2212"), 12, Color.parseColor(ChristmasTheme.WARM_GOLD))
            setPadding(UiHelpers.dp(activity, 10), UiHelpers.dp(activity, 7), UiHelpers.dp(activity, 10), UiHelpers.dp(activity, 7))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = UiHelpers.dp(activity, 6)
            }
            setOnClickListener {
                val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(activity)?.toString().orEmpty()
                if (clipText.isBlank()) {
                    Toast.makeText(activity, "Clipboard is empty", Toast.LENGTH_SHORT).show(); return@setOnClickListener
                }
                val extracted = extractDialableNumber(clipText)
                if (extracted.isBlank()) {
                    Toast.makeText(activity, "No phone number found in clipboard text", Toast.LENGTH_SHORT).show(); return@setOnClickListener
                }
                etNumber.setText(extracted); etNumber.setSelection(extracted.length)
                Toast.makeText(activity, "Pasted: $extracted", Toast.LENGTH_SHORT).show()
            }
        }

        val btnBackspace = TextView(activity).apply {
            text = "⌫"; textSize = 18f; setTextColor(Color.parseColor("#CBD5E1")); gravity = Gravity.CENTER
            setPadding(UiHelpers.dp(activity, 10), UiHelpers.dp(activity, 6), UiHelpers.dp(activity, 6), UiHelpers.dp(activity, 6))
            setOnClickListener {
                val txt = etNumber.text ?: return@setOnClickListener
                val s = etNumber.selectionStart.coerceAtLeast(0); val e = etNumber.selectionEnd.coerceAtLeast(0)
                if (s != e) txt.delete(minOf(s, e), maxOf(s, e))
                else if (s > 0) txt.delete(s - 1, s)
                else if (txt.isNotEmpty()) txt.delete(txt.length - 1, txt.length)
            }
            setOnLongClickListener { etNumber.setText(""); true }
        }

        inputRow.addView(etNumber); inputRow.addView(btnPaste); inputRow.addView(btnBackspace)
        root.addView(inputRow)

        val tvMatchHint = TextView(activity).apply {
            text = "Long-press box or tap Paste to dial any copied number"
            textSize = 11.5f; setTextColor(Color.parseColor("#94A3B8")); gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiHelpers.dp(activity, 10)
            }
        }
        root.addView(tvMatchHint)

        var sanitizing = false
        fun refreshMatchHint(current: String) {
            val clean = current.trim()
            if (clean.count { it.isDigit() } >= 5) {
                val resolved = ContactAndCallStore.resolveContactName(activity, clean)
                if (resolved != clean && resolved != "Unknown") {
                    tvMatchHint.text = "Saved Contact: $resolved"
                    tvMatchHint.setTextColor(Color.parseColor("#6EE7B7"))
                } else {
                    tvMatchHint.text = "Ready to Call, Chat, or Save"
                    tvMatchHint.setTextColor(Color.parseColor(ChristmasTheme.WARM_GOLD))
                }
            } else {
                tvMatchHint.text = "Long-press box or tap Paste to dial any copied number"
                tvMatchHint.setTextColor(Color.parseColor("#94A3B8"))
            }
        }
        refreshMatchHint(etNumber.text.toString())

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
                        refreshMatchHint(cleaned); return
                    }
                }
                refreshMatchHint(raw)
            }
        })

        fun insertChar(ch: String) {
            val txt = etNumber.text ?: return
            val s = etNumber.selectionStart.coerceIn(0, txt.length)
            val e = etNumber.selectionEnd.coerceIn(0, txt.length)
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
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = UiHelpers.dp(activity, 8)
                }
            }
            for ((digit, sub) in rowData) {
                val keyBtn = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                    background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor(ChristmasTheme.CARD_DARK), 16, Color.parseColor(ChristmasTheme.CARD_STROKE))
                    layoutParams = LinearLayout.LayoutParams(0, UiHelpers.dp(activity, 56), 1f).apply {
                        marginStart = UiHelpers.dp(activity, 4); marginEnd = UiHelpers.dp(activity, 4)
                    }
                    setOnClickListener { insertChar(digit) }
                    if (digit == "0") setOnLongClickListener { insertChar("+"); true }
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
                if (num.isBlank()) { Toast.makeText(activity, "Enter or paste a phone number first", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
                dialog.dismiss()
                activity.startActivity(Intent(activity, ChatActivity::class.java).apply {
                    putExtra(ChatActivity.EXTRA_NUMBER, num)
                    putExtra(ChatActivity.EXTRA_NAME, ContactAndCallStore.resolveContactName(activity, num))
                })
            }
        })
        actionRow.addView(TextView(activity).apply {
            text = "📞 Call"; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor(ChristmasTheme.HOLLY_EMERALD), 16, Color.parseColor(ChristmasTheme.WARM_GOLD))
            layoutParams = LinearLayout.LayoutParams(0, UiHelpers.dp(activity, 50), 1.35f).apply { marginStart = UiHelpers.dp(activity, 4); marginEnd = UiHelpers.dp(activity, 4) }
            setOnClickListener {
                val num = extractDialableNumber(etNumber.text.toString()).ifBlank { etNumber.text.toString().trim() }
                if (num.isBlank()) { Toast.makeText(activity, "Enter or paste a phone number first", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
                dialog.dismiss(); UiHelpers.placeCall(activity, num)
            }
        })
        actionRow.addView(TextView(activity).apply {
            text = "+ Save"; textSize = 13.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor("#24344A"), 16, Color.parseColor(ChristmasTheme.CARD_STROKE))
            layoutParams = LinearLayout.LayoutParams(0, UiHelpers.dp(activity, 50), 0.9f).apply { marginStart = UiHelpers.dp(activity, 6) }
            setOnClickListener {
                val num = extractDialableNumber(etNumber.text.toString()).ifBlank { etNumber.text.toString().trim() }
                dialog.dismiss(); showSaveContactDialog(activity, num, "", onContactChanged)
            }
        })
        root.addView(actionRow)

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout((activity.resources.displayMetrics.widthPixels * 0.94f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
        }
        dialog.show()
    }

    fun showSaveContactDialog(activity: Activity, prefillNumber: String = "", prefillName: String = "", onSaved: () -> Unit = {}) {
        if (activity.isFinishing || activity.isDestroyed) return
        val pad = UiHelpers.dp(activity, 18)
        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, UiHelpers.dp(activity, 12), pad, UiHelpers.dp(activity, 4)) }
        val etName = EditText(activity).apply {
            hint = "Contact Full Name"; setText(prefillName); setTextColor(Color.WHITE); setHintTextColor(Color.parseColor("#94A3B8"))
            background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor(ChristmasTheme.CARD_DARK), 12, Color.parseColor(ChristmasTheme.CARD_STROKE))
            val ep = UiHelpers.dp(activity, 12); setPadding(ep, ep, ep, ep)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = UiHelpers.dp(activity, 10) }
        }
        val etNum = EditText(activity).apply {
            hint = "Phone Number (e.g. +2557...)"; inputType = InputType.TYPE_CLASS_PHONE
            setText(extractDialableNumber(prefillNumber).ifBlank { prefillNumber.trim() })
            setTextColor(Color.WHITE); setHintTextColor(Color.parseColor("#94A3B8"))
            background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor(ChristmasTheme.CARD_DARK), 12, Color.parseColor(ChristmasTheme.CARD_STROKE))
            val ep = UiHelpers.dp(activity, 12); setPadding(ep, ep, ep, ep)
        }
        box.addView(etName); box.addView(etNum)
        AlertDialog.Builder(activity)
            .setTitle("Save Contact").setView(box)
            .setPositiveButton("Save") { _, _ ->
                val name = etName.text.toString().trim()
                val num = extractDialableNumber(etNum.text.toString()).ifBlank { etNum.text.toString().trim() }
                if (name.isBlank() || num.isBlank()) { Toast.makeText(activity, "Enter both name and phone number", Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                if (ContactAndCallStore.saveContactToGmail(activity, name, num)) {
                    Toast.makeText(activity, "Saved $name ($num)", Toast.LENGTH_SHORT).show(); onSaved()
                } else {
                    Toast.makeText(activity, "Allow Contacts permission to save contacts", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Cancel", null).show()
    }
}
