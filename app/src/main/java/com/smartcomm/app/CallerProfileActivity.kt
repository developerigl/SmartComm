package com.smartcomm.app

import android.Manifest
import android.app.AlertDialog
import android.app.Dialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.CallLog
import android.provider.ContactsContract
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class CallerProfileActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_NUMBER = "extra_number"
        const val EXTRA_NAME = "extra_name"
        private const val PREFS_VOICEMAIL = "smartcomm_voicemail_prefs"
    }

    private data class ContactNumberEntry(
        val number: String,
        val normalized: String,
        val label: String,
        val isDefault: Boolean,
        val hasWhatsApp: Boolean = false,
        val whatsAppDataId: Long = -1L,
        val hasWhatsAppBusiness: Boolean = false,
        val whatsAppBizDataId: Long = -1L,
        val hasTelegram: Boolean = false,
        val telegramDataId: Long = -1L
    )

    private data class ProfileSnapshot(
        val contactId: Long,
        val lookupKey: String,
        val displayName: String,
        val isSaved: Boolean,
        val isStarred: Boolean,
        val sendToVoicemail: Boolean,
        val numbers: List<ContactNumberEntry>,
        val callLogs: List<CallRecord>
    )

    private var primaryNumber: String = ""
    private var initialName: String = ""
    private var currentSnap: ProfileSnapshot? = null
    private var showAllCalls: Boolean = false

    // Persistent pinned top bar views
    private lateinit var tvTopMiniAvatar: TextView
    private lateinit var tvTopTitle: TextView
    private lateinit var btnTopStar: TextView
    private lateinit var btnTopEdit: TextView
    private lateinit var btnTopMore: TextView
    private lateinit var scrollView: ScrollView
    private lateinit var llBody: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        primaryNumber = intent.getStringExtra(EXTRA_NUMBER).orEmpty().trim()
        initialName = intent.getStringExtra(EXTRA_NAME).orEmpty().trim()

        if (primaryNumber.isBlank()) {
            finish()
            return
        }

        window.statusBarColor = Color.parseColor("#0B1320")
        window.navigationBarColor = Color.parseColor("#0B1320")

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B1320"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // 1. Pinned Top Bar (Back + Title/Mini-Avatar + Star + Edit + More)
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#0E1726"))
            setPadding(UiHelpers.dp(this@CallerProfileActivity, 10), UiHelpers.dp(this@CallerProfileActivity, 12), UiHelpers.dp(this@CallerProfileActivity, 10), UiHelpers.dp(this@CallerProfileActivity, 12))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        val btnBack = TextView(this).apply {
            text = "←"
            textSize = 22f
            setTextColor(Color.parseColor("#E2E8F0"))
            gravity = Gravity.CENTER
            setPadding(UiHelpers.dp(this@CallerProfileActivity, 8), UiHelpers.dp(this@CallerProfileActivity, 4), UiHelpers.dp(this@CallerProfileActivity, 12), UiHelpers.dp(this@CallerProfileActivity, 4))
            setOnClickListener { finish() }
        }

        tvTopMiniAvatar = TextView(this).apply {
            text = UiHelpers.initialFor(initialName.ifBlank { primaryNumber })
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(UiHelpers.dp(this@CallerProfileActivity, 28), UiHelpers.dp(this@CallerProfileActivity, 28)).apply {
                marginEnd = UiHelpers.dp(this@CallerProfileActivity, 10)
            }
        }

        tvTopTitle = TextView(this).apply {
            text = "Contact Info"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            isSingleLine = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        fun topIconBtn(symbol: String): TextView = TextView(this).apply {
            text = symbol
            textSize = 20f
            setTextColor(Color.parseColor("#CBD5E1"))
            gravity = Gravity.CENTER
            setPadding(UiHelpers.dp(this@CallerProfileActivity, 10), UiHelpers.dp(this@CallerProfileActivity, 4), UiHelpers.dp(this@CallerProfileActivity, 10), UiHelpers.dp(this@CallerProfileActivity, 4))
        }

        btnTopStar = topIconBtn("☆")
        btnTopEdit = topIconBtn("✎")
        btnTopMore = topIconBtn("⋮")

        topBar.addView(btnBack)
        topBar.addView(tvTopMiniAvatar)
        topBar.addView(tvTopTitle)
        topBar.addView(btnTopStar)
        topBar.addView(btnTopEdit)
        topBar.addView(btnTopMore)
        root.addView(topBar)

        // Subtle divider below pinned top bar
        root.addView(View(this).apply {
            setBackgroundColor(Color.parseColor("#1D2C44"))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
        })

        // 2. Scrollable Body
        scrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            isFillViewport = true
        }
        llBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = UiHelpers.dp(this@CallerProfileActivity, 16)
            setPadding(p, UiHelpers.dp(this@CallerProfileActivity, 20), p, UiHelpers.dp(this@CallerProfileActivity, 28))
        }
        scrollView.addView(llBody)
        root.addView(scrollView)

        scrollView.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            val snap = currentSnap ?: return@setOnScrollChangeListener
            val threshold = UiHelpers.dp(this, 118)
            if (scrollY > threshold) {
                tvTopMiniAvatar.visibility = View.VISIBLE
                tvTopTitle.text = snap.displayName
            } else {
                tvTopMiniAvatar.visibility = View.GONE
                tvTopTitle.text = "Contact Info"
            }
        }

        setContentView(root)
        reloadProfile()
    }

    override fun onResume() {
        super.onResume()
        reloadProfile()
    }

    private fun roundedCardBg(fillHex: String, radiusDp: Int, strokeHex: String? = null): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = UiHelpers.dp(this@CallerProfileActivity, radiusDp).toFloat()
            setColor(Color.parseColor(fillHex))
            if (strokeHex != null) setStroke(UiHelpers.dp(this@CallerProfileActivity, 1).coerceAtLeast(1), Color.parseColor(strokeHex))
        }
    }

    private fun circleDrawable(colorInt: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(colorInt)
        }
    }

    private fun reloadProfile() {
        ContactAndCallStore.invalidateContactsCache()
        val snap = loadFullProfileSnapshot(primaryNumber, initialName)
        currentSnap = snap
        renderProfile(snap)
    }

    private fun loadFullProfileSnapshot(number: String, fallbackName: String): ProfileSnapshot {
        val normPrimary = ContactAndCallStore.normalizeNumber(number)
        var contactId = -1L
        var lookupKey = ""
        var displayName = fallbackName.ifBlank { ContactAndCallStore.resolveContactName(this, number) }
        var isStarred = false
        var sendToVoicemail = getLocalVoicemailFlag(normPrimary)

        val hasReadContacts = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        if (hasReadContacts) {
            try {
                val lookupUri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
                contentResolver.query(
                    lookupUri,
                    arrayOf(
                        ContactsContract.PhoneLookup.CONTACT_ID,
                        ContactsContract.PhoneLookup.LOOKUP_KEY,
                        ContactsContract.PhoneLookup.DISPLAY_NAME,
                        ContactsContract.PhoneLookup.STARRED,
                        ContactsContract.PhoneLookup.SEND_TO_VOICEMAIL
                    ),
                    null, null, null
                )?.use { c ->
                    if (c.moveToFirst()) {
                        contactId = c.getLong(0)
                        lookupKey = c.getString(1).orEmpty()
                        val dn = c.getString(2).orEmpty().trim()
                        if (dn.isNotBlank()) displayName = dn
                        isStarred = c.getInt(3) == 1
                        sendToVoicemail = c.getInt(4) == 1
                    }
                }
            } catch (_: Exception) {
            }
        }

        val isSaved = contactId > 0L
        if (displayName.isBlank() || displayName == "Unknown") displayName = number

        // Gather all phone numbers listed under this contact AND detect per-number WhatsApp / Telegram links!
        val rawNumbers = ArrayList<Triple<String, String, Boolean>>() // number, label, isDefault
        val waMap = HashMap<String, Long>()
        val waBizMap = HashMap<String, Long>()
        val tgMap = HashMap<String, Long>()

        if (isSaved && hasReadContacts) {
            try {
                contentResolver.query(
                    ContactsContract.Data.CONTENT_URI,
                    arrayOf(
                        ContactsContract.Data._ID,
                        ContactsContract.Data.MIMETYPE,
                        ContactsContract.Data.DATA1,
                        ContactsContract.Data.DATA2,
                        ContactsContract.Data.DATA3,
                        ContactsContract.Data.IS_SUPER_PRIMARY,
                        ContactsContract.Data.IS_PRIMARY,
                        ContactsContract.RawContacts.ACCOUNT_TYPE
                    ),
                    "${ContactsContract.Data.CONTACT_ID} = ?",
                    arrayOf(contactId.toString()),
                    null
                )?.use { c ->
                    while (c.moveToNext()) {
                        val dataId = c.getLong(0)
                        val mime = c.getString(1).orEmpty()
                        val d1 = c.getString(2).orEmpty().trim()
                        val d2 = c.getInt(3)
                        val d3 = c.getString(4).orEmpty().trim()
                        val isSuperPrimary = c.getInt(5) == 1
                        val isPrimary = c.getInt(6) == 1
                        val accType = c.getString(7).orEmpty().lowercase(Locale.US)

                        when {
                            mime == ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE && d1.isNotBlank() -> {
                                val lbl = ContactsContract.CommonDataKinds.Phone.getTypeLabel(resources, d2, d3).toString().ifBlank { "Mobile" }
                                rawNumbers.add(Triple(d1, lbl, isSuperPrimary || isPrimary))
                            }
                            mime.contains("com.whatsapp.w4b", ignoreCase = true) || accType == "com.whatsapp.w4b" -> {
                                val k = extractPhoneNormFromSyncData(d1, d3)
                                if (k.isNotBlank() && !waBizMap.containsKey(k)) waBizMap[k] = dataId
                            }
                            mime.contains("com.whatsapp", ignoreCase = true) || accType == "com.whatsapp" -> {
                                val k = extractPhoneNormFromSyncData(d1, d3)
                                if (k.isNotBlank() && !waMap.containsKey(k)) waMap[k] = dataId
                            }
                            mime.contains("telegram", ignoreCase = true) || accType.contains("telegram") || accType.contains("challegram") -> {
                                val k = extractPhoneNormFromSyncData(d1, d3)
                                if (k.isNotBlank() && !tgMap.containsKey(k)) tgMap[k] = dataId
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        // Deduplicate numbers under this contact while keeping primary/default first
        val seenNorms = LinkedHashMap<String, Triple<String, String, Boolean>>()
        for (item in rawNumbers) {
            val norm = ContactAndCallStore.normalizeNumber(item.first)
            if (norm.isBlank()) continue
            val existing = seenNorms[norm]
            if (existing == null || (!existing.third && item.third)) {
                seenNorms[norm] = item
            }
        }
        if (seenNorms.isEmpty() || !seenNorms.containsKey(normPrimary)) {
            seenNorms[normPrimary] = Triple(number, "Mobile", seenNorms.isEmpty())
        }

        // If WhatsApp or Telegram was linked to the contact without matching exact suffix on a single-number contact, bind cleanly
        val entries = seenNorms.entries.mapIndexed { idx, (norm, triple) ->
            val tail9 = norm.takeLast(9)
            val waId = waMap[norm] ?: waMap.entries.firstOrNull { it.key.endsWith(tail9) || tail9.endsWith(it.key) }?.value
                ?: if (seenNorms.size == 1) waMap.values.firstOrNull() else null
            val waBizId = waBizMap[norm] ?: waBizMap.entries.firstOrNull { it.key.endsWith(tail9) || tail9.endsWith(it.key) }?.value
                ?: if (seenNorms.size == 1) waBizMap.values.firstOrNull() else null
            val tgId = tgMap[norm] ?: tgMap.entries.firstOrNull { it.key.endsWith(tail9) || tail9.endsWith(it.key) }?.value
                ?: if (seenNorms.size == 1) tgMap.values.firstOrNull() else null

            ContactNumberEntry(
                number = triple.first,
                normalized = norm,
                label = triple.second,
                isDefault = triple.third || (idx == 0 && seenNorms.values.none { it.third }),
                hasWhatsApp = waId != null,
                whatsAppDataId = waId ?: -1L,
                hasWhatsAppBusiness = waBizId != null,
                whatsAppBizDataId = waBizId ?: -1L,
                hasTelegram = tgId != null,
                telegramDataId = tgId ?: -1L
            )
        }.sortedByDescending { it.isDefault }

        // Gather recent call logs for ALL numbers belonging to this contact
        val normSet = entries.map { it.normalized }.toSet()
        val allCalls = try {
            ContactAndCallStore.getCallLogs(applicationContext, null)
        } catch (_: Exception) {
            emptyList()
        }
        val matchingCalls = allCalls.filter { rec ->
            val n = ContactAndCallStore.normalizeNumber(rec.number)
            normSet.contains(n) || normSet.any { it.takeLast(9) == n.takeLast(9) && n.length >= 7 }
        }.sortedByDescending { it.date }

        return ProfileSnapshot(
            contactId = contactId,
            lookupKey = lookupKey,
            displayName = displayName,
            isSaved = isSaved,
            isStarred = isStarred,
            sendToVoicemail = sendToVoicemail,
            numbers = entries,
            callLogs = matchingCalls
        )
    }

    private fun extractPhoneNormFromSyncData(d1: String, d3: String): String {
        val candidate = if (d1.count { it.isDigit() } >= 7) d1 else d3
        val digits = candidate.substringBefore("@").filter { it.isDigit() }
        return if (digits.length >= 7) ContactAndCallStore.normalizeNumber(digits) else ""
    }

    private fun renderProfile(snap: ProfileSnapshot) {
        // Update Top Bar Controls
        val avatarColor = UiHelpers.avatarColorFor(snap.displayName)
        tvTopMiniAvatar.text = UiHelpers.initialFor(snap.displayName)
        tvTopMiniAvatar.background = circleDrawable(avatarColor)

        btnTopStar.text = if (snap.isStarred) "★" else "☆"
        btnTopStar.setTextColor(Color.parseColor(if (snap.isStarred) "#FBBF24" else "#CBD5E1"))
        btnTopStar.setOnClickListener { toggleStarred(snap) }

        btnTopEdit.setOnClickListener {
            val passName = if (snap.isSaved) snap.displayName else ""
            SmartContactEditor.openEditOrAddContact(this, snap.numbers.first().number, passName) {
                reloadProfile()
            }
        }

        btnTopMore.setOnClickListener { showMoreMenu(snap) }

        llBody.removeAllViews()

        // =====================================================================
        // 1. HERO AVATAR + NAME + 3 PRIMARY CIRCULAR ACTION BUTTONS
        // =====================================================================
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiHelpers.dp(this@CallerProfileActivity, 20)
            }
        }

        hero.addView(TextView(this).apply {
            text = UiHelpers.initialFor(snap.displayName)
            textSize = 32f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = circleDrawable(avatarColor)
            layoutParams = LinearLayout.LayoutParams(UiHelpers.dp(this@CallerProfileActivity, 78), UiHelpers.dp(this@CallerProfileActivity, 78)).apply {
                bottomMargin = UiHelpers.dp(this@CallerProfileActivity, 14)
            }
        })

        hero.addView(TextView(this).apply {
            text = snap.displayName
            textSize = 23f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiHelpers.dp(this@CallerProfileActivity, if (snap.isSaved) 18 else 8)
            }
        })

        if (!snap.isSaved) {
            hero.addView(TextView(this).apply {
                text = "+ Add to Contacts"
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#7DD3FC"))
                background = roundedCardBg("#16263D", 16, "#2E4A6F")
                setPadding(UiHelpers.dp(this@CallerProfileActivity, 14), UiHelpers.dp(this@CallerProfileActivity, 6), UiHelpers.dp(this@CallerProfileActivity, 14), UiHelpers.dp(this@CallerProfileActivity, 6))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = UiHelpers.dp(this@CallerProfileActivity, 16)
                }
                setOnClickListener {
                    SmartContactEditor.openEditOrAddContact(this@CallerProfileActivity, primaryNumber, "") { reloadProfile() }
                }
            })
        }

        val primaryNum = snap.numbers.first().number
        val actionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        fun makeActionCircle(iconText: String, label: String, onClick: () -> Unit, onLongClick: (() -> Unit)? = null): LinearLayout {
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(UiHelpers.dp(this@CallerProfileActivity, 84), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = UiHelpers.dp(this@CallerProfileActivity, 8)
                    marginEnd = UiHelpers.dp(this@CallerProfileActivity, 8)
                }
                val circle = TextView(this@CallerProfileActivity).apply {
                    text = iconText
                    textSize = 20f
                    gravity = Gravity.CENTER
                    setTextColor(Color.parseColor("#BAE6FD"))
                    background = circleDrawable(Color.parseColor("#1B334E"))
                    layoutParams = LinearLayout.LayoutParams(UiHelpers.dp(this@CallerProfileActivity, 50), UiHelpers.dp(this@CallerProfileActivity, 50)).apply {
                        bottomMargin = UiHelpers.dp(this@CallerProfileActivity, 6)
                    }
                }
                val tvLbl = TextView(this@CallerProfileActivity).apply {
                    text = label
                    textSize = 12f
                    setTextColor(Color.parseColor("#94A3B8"))
                    gravity = Gravity.CENTER
                }
                addView(circle)
                addView(tvLbl)
                setOnClickListener { onClick() }
                if (onLongClick != null) {
                    setOnLongClickListener {
                        it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        onLongClick()
                        true
                    }
                }
            }
        }

        actionsRow.addView(
            makeActionCircle(
                "📞", "Call",
                onClick = { SmartSimCallPicker.placeCallSmart(this, primaryNum, snap.displayName) },
                onLongClick = { SmartSimCallPicker.placeCallSmart(this, primaryNum, snap.displayName, forcePicker = true) }
            )
        )
        actionsRow.addView(
            makeActionCircle("💬", "Message", onClick = {
                startActivity(Intent(this, ChatActivity::class.java).apply {
                    putExtra(ChatActivity.EXTRA_NUMBER, primaryNum)
                    putExtra(ChatActivity.EXTRA_NAME, snap.displayName)
                })
            })
        )
        actionsRow.addView(
            makeActionCircle("📹", "Video", onClick = {
                SmartSimCallPicker.placeVideoCallSmart(this, primaryNum, snap.displayName)
            })
        )
        hero.addView(actionsRow)
        llBody.addView(hero)

        // =====================================================================
        // 2. CARD 1: NUMBERS UNDER THIS CONTACT (+ Per-Number WhatsApp / Telegram)
        // =====================================================================
        val numbersCard = makeSectionCard("NUMBERS UNDER THIS CONTACT")
        for ((idx, numEntry) in snap.numbers.withIndex()) {
            if (idx > 0) numbersCard.addView(makeHairlineDivider())
            val rowWrap = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(UiHelpers.dp(this@CallerProfileActivity, 14), UiHelpers.dp(this@CallerProfileActivity, 12), UiHelpers.dp(this@CallerProfileActivity, 12), UiHelpers.dp(this@CallerProfileActivity, 12))
            }

            val topLine = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val leftCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { SmartSimCallPicker.placeCallSmart(this@CallerProfileActivity, numEntry.number, snap.displayName) }
                setOnLongClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    copyToClipboard(numEntry.number)
                    true
                }
            }
            leftCol.addView(TextView(this).apply {
                text = numEntry.number
                textSize = 15.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
            })
            val labelTxt = if (numEntry.isDefault && snap.numbers.size > 1) "${numEntry.label} • Default" else numEntry.label
            leftCol.addView(TextView(this).apply {
                text = "$labelTxt • Long-press to copy"
                textSize = 11.5f
                setTextColor(Color.parseColor("#94A3B8"))
                setPadding(0, UiHelpers.dp(this@CallerProfileActivity, 2), 0, 0)
            })

            val quickCall = TextView(this).apply {
                text = "📞"
                textSize = 16f
                gravity = Gravity.CENTER
                background = circleDrawable(Color.parseColor("#1D334A"))
                layoutParams = LinearLayout.LayoutParams(UiHelpers.dp(this@CallerProfileActivity, 36), UiHelpers.dp(this@CallerProfileActivity, 36)).apply {
                    marginEnd = UiHelpers.dp(this@CallerProfileActivity, 8)
                }
                setOnClickListener { SmartSimCallPicker.placeCallSmart(this@CallerProfileActivity, numEntry.number, snap.displayName) }
                setOnLongClickListener {
                    it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    SmartSimCallPicker.placeCallSmart(this@CallerProfileActivity, numEntry.number, snap.displayName, forcePicker = true)
                    true
                }
            }
            val quickMsg = TextView(this).apply {
                text = "💬"
                textSize = 16f
                gravity = Gravity.CENTER
                background = circleDrawable(Color.parseColor("#1D334A"))
                layoutParams = LinearLayout.LayoutParams(UiHelpers.dp(this@CallerProfileActivity, 36), UiHelpers.dp(this@CallerProfileActivity, 36))
                setOnClickListener {
                    startActivity(Intent(this@CallerProfileActivity, ChatActivity::class.java).apply {
                        putExtra(ChatActivity.EXTRA_NUMBER, numEntry.number)
                        putExtra(ChatActivity.EXTRA_NAME, snap.displayName)
                    })
                }
            }

            topLine.addView(leftCol)
            topLine.addView(quickCall)
            topLine.addView(quickMsg)
            rowWrap.addView(topLine)

            // Connected Apps Pills directly under THIS number (WhatsApp, WA Business, Telegram)
            if (numEntry.hasWhatsApp || numEntry.hasWhatsAppBusiness || numEntry.hasTelegram) {
                val appRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = UiHelpers.dp(this@CallerProfileActivity, 9)
                    }
                }
                if (numEntry.hasWhatsApp) {
                    appRow.addView(makeAppPill("WhatsApp", "#113524", "#22C55E", "#86EFAC") {
                        openWhatsAppForNumber(numEntry.number, numEntry.whatsAppDataId, business = false)
                    })
                }
                if (numEntry.hasWhatsAppBusiness) {
                    appRow.addView(makeAppPill("WA Business", "#11352D", "#10B981", "#6EE7B7") {
                        openWhatsAppForNumber(numEntry.number, numEntry.whatsAppBizDataId, business = true)
                    })
                }
                if (numEntry.hasTelegram) {
                    appRow.addView(makeAppPill("Telegram", "#112C44", "#38BDF8", "#7DD3FC") {
                        openTelegramForNumber(numEntry.number, numEntry.telegramDataId)
                    })
                }
                rowWrap.addView(appRow)
            }

            numbersCard.addView(rowWrap)
        }
        llBody.addView(numbersCard)

        // =====================================================================
        // 3. CARD 2: RECENT CALL LOGS (Call History Only for This Contact)
        // =====================================================================
        val logsCard = makeSectionCard("RECENT CALL LOGS")
        if (snap.callLogs.isEmpty()) {
            logsCard.addView(TextView(this).apply {
                text = "No recent calls with this contact yet."
                textSize = 13f
                setTextColor(Color.parseColor("#8A94A6"))
                setPadding(UiHelpers.dp(this@CallerProfileActivity, 14), UiHelpers.dp(this@CallerProfileActivity, 14), UiHelpers.dp(this@CallerProfileActivity, 14), UiHelpers.dp(this@CallerProfileActivity, 14))
            })
        } else {
            val visibleCalls = if (showAllCalls) snap.callLogs.take(25) else snap.callLogs.take(5)
            val dateFmt = SimpleDateFormat("EEE h:mm a", Locale.getDefault())
            val oldDateFmt = SimpleDateFormat("dd MMM, h:mm a", Locale.getDefault())
            val weekAgo = System.currentTimeMillis() - 6L * 24L * 3600_000L

            for ((idx, rec) in visibleCalls.withIndex()) {
                if (idx > 0) logsCard.addView(makeHairlineDivider())
                val (arrow, title, tintHex) = when (rec.type) {
                    CallLog.Calls.OUTGOING_TYPE -> Triple("↗", "Outgoing Call", "#7DD3FC")
                    CallLog.Calls.INCOMING_TYPE -> Triple("↙", "Incoming Call", "#6EE7B7")
                    CallLog.Calls.MISSED_TYPE -> Triple("✕", "Missed Call", "#FB7185")
                    CallLog.Calls.REJECTED_TYPE -> Triple("⊘", "Declined Call", "#FBBF24")
                    else -> Triple("•", "Call", "#94A3B8")
                }
                val whenStr = if (rec.date >= weekAgo) dateFmt.format(Date(rec.date)) else oldDateFmt.format(Date(rec.date))
                val durStr = if (rec.durationSec > 0L) " • ${UiHelpers.formatDuration(rec.durationSec)}" else ""

                val logRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(UiHelpers.dp(this@CallerProfileActivity, 14), UiHelpers.dp(this@CallerProfileActivity, 11), UiHelpers.dp(this@CallerProfileActivity, 14), UiHelpers.dp(this@CallerProfileActivity, 11))
                    setOnClickListener { SmartSimCallPicker.placeCallSmart(this@CallerProfileActivity, rec.number, snap.displayName) }
                }
                logRow.addView(TextView(this).apply {
                    text = arrow
                    textSize = 17f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.parseColor(tintHex))
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(UiHelpers.dp(this@CallerProfileActivity, 28), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = UiHelpers.dp(this@CallerProfileActivity, 10)
                    }
                })
                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                col.addView(TextView(this).apply {
                    text = title
                    textSize = 14f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.WHITE)
                })
                col.addView(TextView(this).apply {
                    text = "$whenStr$durStr\n${rec.number}"
                    textSize = 11.5f
                    setTextColor(Color.parseColor("#94A3B8"))
                    setPadding(0, UiHelpers.dp(this@CallerProfileActivity, 2), 0, 0)
                })
                logRow.addView(col)
                logsCard.addView(logRow)
            }

            if (snap.callLogs.size > 5) {
                logsCard.addView(makeHairlineDivider())
                logsCard.addView(TextView(this).apply {
                    text = if (showAllCalls) "Show fewer calls" else "View all ${snap.callLogs.size} calls"
                    textSize = 12.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.parseColor("#7DD3FC"))
                    gravity = Gravity.CENTER
                    setPadding(0, UiHelpers.dp(this@CallerProfileActivity, 11), 0, UiHelpers.dp(this@CallerProfileActivity, 11))
                    setOnClickListener {
                        showAllCalls = !showAllCalls
                        renderProfile(snap)
                    }
                })
            }
        }
        llBody.addView(logsCard)

        // =====================================================================
        // 4. CARD 3: CONTACT SETTINGS (Strictly 4 Clean Items Only!)
        //    1. Reminder
        //    2. Send to voicemail
        //    3. Block number
        //    4. Delete number
        // =====================================================================
        val settingsCard = makeSectionCard("CONTACT SETTINGS")

        // 4a. Reminder
        settingsCard.addView(
            makeSettingRow("🔔", "Reminder", "Set callback or follow-up reminder", "#CBD5E1") {
                showReminderPickerDialog(snap)
            }
        )
        settingsCard.addView(makeHairlineDivider())

        // 4b. Send to voicemail (Toggle Switch)
        val vmRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(UiHelpers.dp(this@CallerProfileActivity, 14), UiHelpers.dp(this@CallerProfileActivity, 12), UiHelpers.dp(this@CallerProfileActivity, 14), UiHelpers.dp(this@CallerProfileActivity, 12))
        }
        vmRow.addView(TextView(this).apply {
            text = "📼"
            textSize = 17f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(UiHelpers.dp(this@CallerProfileActivity, 28), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = UiHelpers.dp(this@CallerProfileActivity, 12)
            }
        })
        val vmCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        vmCol.addView(TextView(this).apply {
            text = "Send to voicemail"
            textSize = 14.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        })
        vmCol.addView(TextView(this).apply {
            text = "Route incoming calls to voicemail"
            textSize = 11.5f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, UiHelpers.dp(this@CallerProfileActivity, 2), 0, 0)
        })
        val swVoicemail = Switch(this).apply {
            isChecked = snap.sendToVoicemail
            setOnCheckedChangeListener { _, checked ->
                updateSendToVoicemail(snap, checked)
            }
        }
        vmRow.addView(vmCol)
        vmRow.addView(swVoicemail)
        settingsCard.addView(vmRow)
        settingsCard.addView(makeHairlineDivider())

        // 4c. Block number
        val isBlocked = snap.numbers.any { MessageStore.isNumberBlocked(this, it.number) }
        settingsCard.addView(
            makeSettingRow(
                "⊘",
                if (isBlocked) "Unblock number" else "Block number",
                if (isBlocked) "Calls & alerts are currently blocked" else "Block calls from this contact",
                if (isBlocked) "#6EE7B7" else "#FB7185"
            ) {
                toggleBlockContact(snap, isBlocked)
            }
        )
        settingsCard.addView(makeHairlineDivider())

        // 4d. Delete number
        settingsCard.addView(
            makeSettingRow(
                "🗑",
                "Delete number",
                if (snap.isSaved) "Remove contact from device" else "Delete call logs for this number",
                "#FB7185"
            ) {
                confirmDeleteContactOrLogs(snap)
            }
        )

        llBody.addView(settingsCard)
    }

    private fun makeSectionCard(headerTitle: String): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedCardBg("#131D2E", 18, "#22334D")
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiHelpers.dp(this@CallerProfileActivity, 14)
            }
        }
        card.addView(TextView(this).apply {
            text = headerTitle
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#7E92AE"))
            letterSpacing = 0.08f
            setPadding(UiHelpers.dp(this@CallerProfileActivity, 14), UiHelpers.dp(this@CallerProfileActivity, 12), UiHelpers.dp(this@CallerProfileActivity, 14), UiHelpers.dp(this@CallerProfileActivity, 4))
        })
        return card
    }

    private fun makeHairlineDivider(): View = View(this).apply {
        setBackgroundColor(Color.parseColor("#1E2E46"))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
            marginStart = UiHelpers.dp(this@CallerProfileActivity, 14)
            marginEnd = UiHelpers.dp(this@CallerProfileActivity, 14)
        }
    }

    private fun makeAppPill(label: String, bgHex: String, strokeHex: String, textHex: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = "● $label"
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(textHex))
            background = roundedCardBg(bgHex, 14, strokeHex)
            setPadding(UiHelpers.dp(this@CallerProfileActivity, 10), UiHelpers.dp(this@CallerProfileActivity, 5), UiHelpers.dp(this@CallerProfileActivity, 10), UiHelpers.dp(this@CallerProfileActivity, 5))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = UiHelpers.dp(this@CallerProfileActivity, 8)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makeSettingRow(icon: String, title: String, subtitle: String, titleHex: String, onClick: () -> Unit): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(UiHelpers.dp(this@CallerProfileActivity, 14), UiHelpers.dp(this@CallerProfileActivity, 12), UiHelpers.dp(this@CallerProfileActivity, 14), UiHelpers.dp(this@CallerProfileActivity, 12))
            setOnClickListener { onClick() }

            addView(TextView(this@CallerProfileActivity).apply {
                text = icon
                textSize = 17f
                setTextColor(Color.parseColor(titleHex))
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(UiHelpers.dp(this@CallerProfileActivity, 28), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = UiHelpers.dp(this@CallerProfileActivity, 12)
                }
            })
            val col = LinearLayout(this@CallerProfileActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            col.addView(TextView(this@CallerProfileActivity).apply {
                text = title
                textSize = 14.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor(titleHex))
            })
            col.addView(TextView(this@CallerProfileActivity).apply {
                text = subtitle
                textSize = 11.5f
                setTextColor(Color.parseColor("#94A3B8"))
                setPadding(0, UiHelpers.dp(this@CallerProfileActivity, 2), 0, 0)
            })
            addView(col)
        }
    }

    // -------------------------------------------------------------------------
    // Actions: Connected Apps (WhatsApp / Telegram), Star, Voicemail, Reminder,
    //          Block, Delete, More Options
    // -------------------------------------------------------------------------
    private fun openWhatsAppForNumber(number: String, dataId: Long, business: Boolean) {
        val pkg = if (business) "com.whatsapp.w4b" else "com.whatsapp"
        if (dataId > 0L) {
            try {
                val uri = ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, dataId)
                val i = Intent(Intent.ACTION_VIEW, uri).apply { setPackage(pkg) }
                startActivity(i)
                return
            } catch (_: Exception) {
            }
        }
        val cleanDigits = number.filter { it.isDigit() }
        val url = "https://wa.me/$cleanDigits"
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply { setPackage(pkg) })
        } catch (_: Exception) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (_: Exception) {
                Toast.makeText(this, "WhatsApp is not installed on this device", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openTelegramForNumber(number: String, dataId: Long) {
        if (dataId > 0L) {
            try {
                val uri = ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, dataId)
                startActivity(Intent(Intent.ACTION_VIEW, uri))
                return
            } catch (_: Exception) {
            }
        }
        val cleanDigits = number.filter { it.isDigit() }
        val url = "https://t.me/+$cleanDigits"
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            Toast.makeText(this, "Telegram is not installed on this device", Toast.LENGTH_SHORT).show()
        }
    }

    private fun toggleStarred(snap: ProfileSnapshot) {
        if (!snap.isSaved) {
            Toast.makeText(this, "Save this contact first to add to Favorites", Toast.LENGTH_SHORT).show()
            SmartContactEditor.openEditOrAddContact(this, primaryNumber, "") { reloadProfile() }
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Allow Contacts permission to favorite contacts", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val next = !snap.isStarred
            val cv = ContentValues().apply { put(ContactsContract.Contacts.STARRED, if (next) 1 else 0) }
            contentResolver.update(ContactsContract.Contacts.CONTENT_URI, cv, "${ContactsContract.Contacts._ID} = ?", arrayOf(snap.contactId.toString()))
            ContactAndCallStore.invalidateContactsCache()
            Toast.makeText(this, if (next) "Added to Favorites ★" else "Removed from Favorites", Toast.LENGTH_SHORT).show()
            reloadProfile()
        } catch (_: Exception) {
            Toast.makeText(this, "Could not update Favorite status", Toast.LENGTH_SHORT).show()
        }
    }

    private fun getLocalVoicemailFlag(normNumber: String): Boolean =
        getSharedPreferences(PREFS_VOICEMAIL, Context.MODE_PRIVATE).getBoolean("vm_$normNumber", false)

    private fun updateSendToVoicemail(snap: ProfileSnapshot, enabled: Boolean) {
        val prefs = getSharedPreferences(PREFS_VOICEMAIL, Context.MODE_PRIVATE).edit()
        for (n in snap.numbers) prefs.putBoolean("vm_${n.normalized}", enabled)
        prefs.apply()

        if (snap.isSaved && ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
            try {
                val cv = ContentValues().apply { put(ContactsContract.Contacts.SEND_TO_VOICEMAIL, if (enabled) 1 else 0) }
                contentResolver.update(ContactsContract.Contacts.CONTENT_URI, cv, "${ContactsContract.Contacts._ID} = ?", arrayOf(snap.contactId.toString()))
                ContactAndCallStore.invalidateContactsCache()
            } catch (_: Exception) {
            }
        }
        Toast.makeText(
            this,
            if (enabled) "Incoming calls from ${snap.displayName} will route to voicemail" else "Send to voicemail turned OFF",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun showReminderPickerDialog(snap: ProfileSnapshot) {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedCardBg("#121C2E", 24, "#2B4160")
            val pad = UiHelpers.dp(this@CallerProfileActivity, 20)
            setPadding(pad, pad, pad, pad)
        }

        card.addView(TextView(this).apply {
            text = "🔔 Callback Reminder"
            textSize = 17.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
        })
        card.addView(TextView(this).apply {
            text = "Remind me to follow up with ${snap.displayName}"
            textSize = 12.5f; setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, UiHelpers.dp(this@CallerProfileActivity, 3), 0, UiHelpers.dp(this@CallerProfileActivity, 12))
        })

        val etNote = EditText(this).apply {
            hint = "Optional note (e.g. Follow up on quotation)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setTextColor(Color.WHITE); setHintTextColor(Color.parseColor("#7D8DA6"))
            background = roundedCardBg("#18253A", 14, "#2A3E5B")
            val ep = UiHelpers.dp(this@CallerProfileActivity, 12); setPadding(ep, ep, ep, ep)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiHelpers.dp(this@CallerProfileActivity, 12)
            }
        }
        card.addView(etNote)

        fun schedule(delayMinutes: Long, label: String) {
            val note = etNote.text.toString().trim()
            val data = Data.Builder()
                .putString("number", snap.numbers.first().number)
                .putString("name", snap.displayName)
                .putString("note", note)
                .build()
            val req = OneTimeWorkRequestBuilder<ContactCallbackReminderWorker>()
                .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
                .setInputData(data)
                .build()
            WorkManager.getInstance(applicationContext).enqueue(req)
            dialog.dismiss()
            Toast.makeText(this, "Reminder set for ${snap.displayName} ($label)", Toast.LENGTH_LONG).show()
        }

        val nowCal = Calendar.getInstance()
        val tomorrow9 = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, 9); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0)
        }
        val tomorrowMins = ((tomorrow9.timeInMillis - nowCal.timeInMillis) / 60_000L).coerceAtLeast(30L)

        val presets = listOf(
            "In 15 minutes" to 15L,
            "In 1 hour" to 60L,
            "In 3 hours" to 180L,
            "Tomorrow at 9:00 AM" to tomorrowMins
        )
        for ((lbl, mins) in presets) {
            card.addView(TextView(this).apply {
                text = lbl
                textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                background = roundedCardBg("#1A2940", 16, "#30496B")
                setPadding(0, UiHelpers.dp(this@CallerProfileActivity, 11), 0, UiHelpers.dp(this@CallerProfileActivity, 11))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = UiHelpers.dp(this@CallerProfileActivity, 8)
                }
                setOnClickListener { schedule(mins, lbl) }
            })
        }

        val cancelWrap = LinearLayout(this).apply { gravity = Gravity.CENTER }
        cancelWrap.addView(TextView(this).apply {
            text = "CANCEL"; textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.parseColor("#BAE6FD")); gravity = Gravity.CENTER
            background = roundedCardBg("#1D2C43", 22, "#32496A")
            setPadding(UiHelpers.dp(this@CallerProfileActivity, 28), UiHelpers.dp(this@CallerProfileActivity, 9), UiHelpers.dp(this@CallerProfileActivity, 28), UiHelpers.dp(this@CallerProfileActivity, 9))
            setOnClickListener { dialog.dismiss() }
        })
        card.addView(cancelWrap)

        dialog.setContentView(card)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout((resources.displayMetrics.widthPixels * 0.90f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.CENTER)
        }
        dialog.show()
    }

    private fun toggleBlockContact(snap: ProfileSnapshot, currentlyBlocked: Boolean) {
        if (currentlyBlocked) {
            for (n in snap.numbers) MessageStore.setNumberBlocked(this, n.number, false)
            Toast.makeText(this, "Unblocked ${snap.displayName}", Toast.LENGTH_SHORT).show()
            reloadProfile()
        } else {
            AlertDialog.Builder(this)
                .setTitle("Block ${snap.displayName}?")
                .setMessage("Block calls and hide message alerts from ${snap.numbers.joinToString(", ") { it.number }}?")
                .setPositiveButton("Block") { _, _ ->
                    for (n in snap.numbers) MessageStore.setNumberBlocked(this, n.number, true)
                    Toast.makeText(this, "Blocked ${snap.displayName}", Toast.LENGTH_SHORT).show()
                    reloadProfile()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun confirmDeleteContactOrLogs(snap: ProfileSnapshot) {
        if (snap.isSaved) {
            AlertDialog.Builder(this)
                .setTitle("Delete ${snap.displayName}?")
                .setMessage("Permanently remove this contact and its numbers from your device?")
                .setPositiveButton("Delete") { _, _ ->
                    val ok = try {
                        val uri = ContactsContract.Contacts.getLookupUri(snap.contactId, snap.lookupKey)
                        val rows = if (uri != null) contentResolver.delete(uri, null, null)
                        else contentResolver.delete(ContactsContract.RawContacts.CONTENT_URI, "${ContactsContract.RawContacts.CONTACT_ID} = ?", arrayOf(snap.contactId.toString()))
                        ContactAndCallStore.invalidateContactsCache()
                        rows > 0
                    } catch (_: Exception) {
                        false
                    }
                    if (ok) {
                        Toast.makeText(this, "Contact deleted", Toast.LENGTH_SHORT).show()
                        finish()
                    } else {
                        Toast.makeText(this, "Allow Contacts permission to delete contacts", Toast.LENGTH_LONG).show()
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        } else {
            AlertDialog.Builder(this)
                .setTitle("Delete Call History?")
                .setMessage("Remove all recent call logs for ${snap.displayName}?")
                .setPositiveButton("Delete") { _, _ ->
                    for (rec in snap.callLogs) {
                        ContactAndCallStore.deleteSingleCallRecord(this, rec)
                    }
                    ContactAndCallStore.invalidateCallLogCache()
                    Toast.makeText(this, "Call history deleted", Toast.LENGTH_SHORT).show()
                    finish()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun showMoreMenu(snap: ProfileSnapshot) {
        val opts = arrayOf(
            "Share contact details",
            "Copy primary number",
            "Reset remembered calling SIM",
            "Open Phone Contacts Editor"
        )
        AlertDialog.Builder(this)
            .setTitle(snap.displayName)
            .setItems(opts) { _, which ->
                when (which) {
                    0 -> {
                        val shareTxt = buildString {
                            append("Contact: ${snap.displayName}\n")
                            snap.numbers.forEach { append("${it.label}: ${it.number}\n") }
                        }.trim()
                        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, shareTxt)
                        }, "Share contact"))
                    }
                    1 -> copyToClipboard(snap.numbers.first().number)
                    2 -> {
                        for (n in snap.numbers) SmartSimCallPicker.clearRememberedSim(this, n.number)
                        Toast.makeText(this, "Calling SIM preference cleared for ${snap.displayName}", Toast.LENGTH_SHORT).show()
                    }
                    3 -> {
                        val details = SmartContactEditor.loadDetailsByNumber(this, snap.numbers.first().number)
                        SmartContactEditor.launchSystemContactEditor(this, details, snap.numbers.first().number)
                    }
                }
            }
            .show()
    }

    private fun copyToClipboard(number: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("Phone Number", number))
        Toast.makeText(this, "Copied $number", Toast.LENGTH_SHORT).show()
    }
}

class ContactCallbackReminderWorker(appContext: Context, params: WorkerParameters) :
    CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val number = inputData.getString("number").orEmpty().trim()
        val name = inputData.getString("name").orEmpty().ifBlank { number }
        val note = inputData.getString("note").orEmpty().trim()
        if (number.isBlank()) return Result.success()

        try {
            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val chId = "smartcomm_callback_reminders"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(
                    NotificationChannel(chId, "Contact Callback Reminders", NotificationManager.IMPORTANCE_HIGH)
                )
            }
            val openProfile = Intent(applicationContext, CallerProfileActivity::class.java).apply {
                putExtra(CallerProfileActivity.EXTRA_NUMBER, number)
                putExtra(CallerProfileActivity.EXTRA_NAME, name)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val notifId = (number.hashCode() and 0x0FFFFFFF) xor 0x4C21
            val pi = PendingIntent.getActivity(
                applicationContext, notifId, openProfile,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val bodyText = if (note.isNotBlank()) "Follow up with $name: $note" else "Time to call back $name ($number)"
            val notif = NotificationCompat.Builder(applicationContext, chId)
                .setSmallIcon(android.R.drawable.sym_action_call)
                .setContentTitle("Callback Reminder • $name")
                .setContentText(bodyText)
                .setStyle(NotificationCompat.BigTextStyle().bigText(bodyText))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(notifId, notif)
        } catch (_: Exception) {
        }
        return Result.success()
    }
}
