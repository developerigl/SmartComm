package com.smartcomm.app

import android.Manifest
import android.accounts.AccountManager
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ComponentName
import android.content.ContentProviderOperation
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.ContactsContract
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import java.util.Locale

data class ContactSaveAccount(
    val label: String,
    val accountName: String?,
    val accountType: String?
)

data class FullContactDetails(
    val contactId: Long = -1L,
    val rawContactId: Long = -1L,
    val lookupKey: String = "",
    val accountName: String = "",
    val accountType: String = "",
    val name: String = "",
    val primaryPhone: String = "",
    val secondaryPhone: String = "",
    val email: String = "",
    val organization: String = "",
    val jobTitle: String = "",
    val address: String = "",
    val note: String = "",
    val isStarred: Boolean = false
)

/**
 * Evolved 2027 Native SmartComm Contact Editor:
 *  - Modern full-screen dark sheet with circular avatar header and clean outlined fields.
 *  - Top "Save Contact To ▼" account selector defaulting to SmartComm's linked Gmail account,
 *    listing all synced email accounts on the handset or local Device storage.
 *  - 100% native inside SmartComm.
 */
object SmartContactEditor {

    fun discoverSaveAccounts(context: Context): List<ContactSaveAccount> {
        val list = ArrayList<ContactSaveAccount>()
        val seen = HashSet<String>()

        fun addUnique(label: String, name: String?, type: String?) {
            val k = "${type.orEmpty()}|${name.orEmpty()}".lowercase(Locale.US)
            if (seen.add(k)) list.add(ContactSaveAccount(label, name, type))
        }

        val linkedGmail = ContactAndCallStore.getLinkedGmail(context).trim()
        if (linkedGmail.isNotBlank()) {
            addUnique("$linkedGmail (SmartComm Default)", linkedGmail, "com.google")
        }

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
            try {
                context.contentResolver.query(
                    ContactsContract.RawContacts.CONTENT_URI,
                    arrayOf(ContactsContract.RawContacts.ACCOUNT_NAME, ContactsContract.RawContacts.ACCOUNT_TYPE),
                    null, null, null
                )?.use { c ->
                    while (c.moveToNext()) {
                        val accName = c.getString(0)?.trim().orEmpty()
                        val accType = c.getString(1)?.trim().orEmpty()
                        if (accName.contains("@") && accType.isNotBlank()) {
                            val tag = if (accType.contains("google", ignoreCase = true)) "Google" else accType.substringAfterLast(".")
                            addUnique("$accName ($tag)", accName, accType)
                        }
                    }
                }
            } catch (_: Exception) {}
        }

        try {
            val am = AccountManager.get(context)
            for (acc in am.accounts) {
                if (acc.name.contains("@")) {
                    val tag = if (acc.type.contains("google", ignoreCase = true)) "Google" else acc.type.substringAfterLast(".")
                    addUnique("${acc.name} ($tag)", acc.name, acc.type)
                }
            }
        } catch (_: Exception) {}

        addUnique("Device (Phone Storage)", null, null)
        return list
    }

    fun loadDetailsByNumber(context: Context, number: String): FullContactDetails? {
        if (number.isBlank()) return null
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null

        var contactId = -1L; var lookupKey = ""; var displayName = ""; var isStarred = false
        try {
            val lookupUri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number.trim()))
            context.contentResolver.query(
                lookupUri,
                arrayOf(ContactsContract.PhoneLookup.CONTACT_ID, ContactsContract.PhoneLookup.LOOKUP_KEY, ContactsContract.PhoneLookup.DISPLAY_NAME, ContactsContract.PhoneLookup.STARRED),
                null, null, null
            )?.use { c ->
                if (c.moveToFirst()) {
                    contactId = c.getLong(0); lookupKey = c.getString(1).orEmpty()
                    displayName = c.getString(2).orEmpty(); isStarred = c.getInt(3) == 1
                }
            }
        } catch (_: Exception) { return null }
        if (contactId <= 0L) return null

        var rawContactId = -1L; var accName = ""; var accType = ""
        val phones = ArrayList<String>()
        var email = ""; var org = ""; var title = ""; var addr = ""; var note = ""
        try {
            context.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(
                    ContactsContract.Data.RAW_CONTACT_ID,
                    ContactsContract.Data.MIMETYPE,
                    ContactsContract.Data.DATA1,
                    ContactsContract.Data.DATA4,
                    ContactsContract.RawContacts.ACCOUNT_NAME,
                    ContactsContract.RawContacts.ACCOUNT_TYPE
                ),
                "${ContactsContract.Data.CONTACT_ID} = ?",
                arrayOf(contactId.toString()), null
            )?.use { c ->
                while (c.moveToNext()) {
                    if (rawContactId <= 0L) {
                        rawContactId = c.getLong(0)
                        accName = c.getString(4).orEmpty().trim()
                        accType = c.getString(5).orEmpty().trim()
                    }
                    val mime = c.getString(1).orEmpty()
                    val d1 = c.getString(2).orEmpty().trim()
                    val d4 = c.getString(3).orEmpty().trim()
                    when (mime) {
                        ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE -> if (d1.isNotBlank()) displayName = d1
                        ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE -> if (d1.isNotBlank() && phones.none { ContactAndCallStore.normalizeNumber(it) == ContactAndCallStore.normalizeNumber(d1) }) phones.add(d1)
                        ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE -> if (email.isBlank() && d1.isNotBlank()) email = d1
                        ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE -> {
                            if (org.isBlank() && d1.isNotBlank()) org = d1
                            if (title.isBlank() && d4.isNotBlank()) title = d4
                        }
                        ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE -> if (addr.isBlank() && d1.isNotBlank()) addr = d1
                        ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE -> if (note.isBlank() && d1.isNotBlank()) note = d1
                    }
                }
            }
        } catch (_: Exception) {}

        return FullContactDetails(
            contactId = contactId, rawContactId = rawContactId, lookupKey = lookupKey,
            accountName = accName, accountType = accType,
            name = displayName, primaryPhone = phones.getOrElse(0) { number.trim() },
            secondaryPhone = phones.getOrElse(1) { "" }, email = email,
            organization = org, jobTitle = title, address = addr, note = note, isStarred = isStarred
        )
    }

    fun openNewContact(activity: Activity, onSaved: () -> Unit = {}) {
        openEditOrAddContact(activity, "", "", onSaved)
    }

    private fun roundedBg(context: Context, fillHex: String, radiusDp: Int, strokeHex: String? = null): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = UiHelpers.dp(context, radiusDp).toFloat()
            setColor(Color.parseColor(fillHex))
            if (strokeHex != null) setStroke(UiHelpers.dp(context, 1), Color.parseColor(strokeHex))
        }
    }

    fun openEditOrAddContact(activity: Activity, number: String, fallbackName: String = "", onChanged: () -> Unit = {}) {
        if (activity.isFinishing || activity.isDestroyed) return
        val existing = if (number.isNotBlank()) loadDetailsByNumber(activity, number) else null
        val isEditing = existing != null && existing.contactId > 0L

        val accounts = discoverSaveAccounts(activity)
        var selectedAccount = if (isEditing && existing != null && existing.accountName.isNotBlank()) {
            accounts.firstOrNull { it.accountName.equals(existing.accountName, ignoreCase = true) }
                ?: ContactSaveAccount(existing.accountName, existing.accountName, existing.accountType.ifBlank { "com.google" })
        } else {
            accounts.first()
        }

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(activity, "#0D1524", 24, "#243752")
        }

        val topBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#111C2F"))
            setPadding(UiHelpers.dp(activity, 14), UiHelpers.dp(activity, 14), UiHelpers.dp(activity, 14), UiHelpers.dp(activity, 14))
        }
        topBar.addView(TextView(activity).apply {
            text = "←"; textSize = 21f; setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(UiHelpers.dp(activity, 4), 0, UiHelpers.dp(activity, 14), 0)
            setOnClickListener { dialog.dismiss() }
        })
        topBar.addView(TextView(activity).apply {
            text = if (isEditing) "Edit Contact" else "New Contact"
            textSize = 18f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (isEditing && existing != null) {
            topBar.addView(TextView(activity).apply {
                text = "🗑"; textSize = 18f; setTextColor(Color.parseColor("#FCA5A5"))
                setPadding(UiHelpers.dp(activity, 8), 0, UiHelpers.dp(activity, 4), 0)
                setOnClickListener {
                    AlertDialog.Builder(activity)
                        .setTitle("Delete ${existing.name}?")
                        .setMessage("Permanently remove this contact from your phonebook?")
                        .setPositiveButton("Delete") { _, _ ->
                            if (deleteContact(activity, existing)) {
                                dialog.dismiss()
                                Toast.makeText(activity, "Contact deleted", Toast.LENGTH_SHORT).show()
                                onChanged()
                            } else {
                                Toast.makeText(activity, "Could not delete contact", Toast.LENGTH_SHORT).show()
                            }
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            })
        }
        root.addView(topBar)

        val sv = ScrollView(activity).apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f) }
        val form = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = UiHelpers.dp(activity, 18)
            setPadding(pad, UiHelpers.dp(activity, 14), pad, UiHelpers.dp(activity, 14))
        }

        val saveToCard = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = roundedBg(activity, "#142238", 14, "#2A4366")
            setPadding(UiHelpers.dp(activity, 14), UiHelpers.dp(activity, 10), UiHelpers.dp(activity, 14), UiHelpers.dp(activity, 10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = UiHelpers.dp(activity, 16) }
        }
        val saveToCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        saveToCol.addView(TextView(activity).apply { text = "Save Contact To"; textSize = 11f; setTextColor(Color.parseColor("#8A9EB8")) })
        val tvSelectedAccount = TextView(activity).apply {
            text = if (selectedAccount.accountName != null) "G  ${selectedAccount.label}" else "📱  ${selectedAccount.label}"
            textSize = 13.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.parseColor("#BAE6FD")); isSingleLine = true
            setPadding(0, UiHelpers.dp(activity, 2), 0, 0)
        }
        saveToCol.addView(tvSelectedAccount)
        saveToCard.addView(saveToCol)
        saveToCard.addView(TextView(activity).apply { text = "▼"; textSize = 13f; setTextColor(Color.parseColor("#7DD3FC")); setPadding(UiHelpers.dp(activity, 8), 0, 0, 0) })
        saveToCard.setOnClickListener {
            val labels = accounts.map { it.label }.toTypedArray()
            AlertDialog.Builder(activity)
                .setTitle("Save Contact To Account")
                .setItems(labels) { _, idx ->
                    selectedAccount = accounts[idx]
                    tvSelectedAccount.text = if (selectedAccount.accountName != null) "G  ${selectedAccount.label}" else "📱  ${selectedAccount.label}"
                }
                .show()
        }
        form.addView(saveToCard)

        val initialName = existing?.name?.ifBlank { fallbackName } ?: fallbackName
        val initialPhone = existing?.primaryPhone?.ifBlank { number } ?: number

        val avatarWrap = LinearLayout(activity).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = UiHelpers.dp(activity, 16) }
        }
        avatarWrap.addView(TextView(activity).apply {
            text = UiHelpers.initialFor(initialName.ifBlank { "New" })
            textSize = 26f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(UiHelpers.avatarColorFor(initialName.ifBlank { "New" })) }
            layoutParams = LinearLayout.LayoutParams(UiHelpers.dp(activity, 68), UiHelpers.dp(activity, 68))
        })
        form.addView(avatarWrap)

        fun makeLabeledField(label: String, hintStr: String, value: String, inputTypeFlag: Int): EditText {
            form.addView(TextView(activity).apply {
                text = label; textSize = 11.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.parseColor("#8CA3BF"))
                setPadding(UiHelpers.dp(activity, 4), 0, 0, UiHelpers.dp(activity, 4))
            })
            val et = EditText(activity).apply {
                hint = hintStr; setText(value); inputType = inputTypeFlag
                setTextColor(Color.WHITE); setHintTextColor(Color.parseColor("#64748B")); textSize = 14.5f
                background = roundedBg(activity, "#141F32", 14, "#263B59")
                val ep = UiHelpers.dp(activity, 13)
                setPadding(ep, UiHelpers.dp(activity, 11), ep, UiHelpers.dp(activity, 11))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = UiHelpers.dp(activity, 12) }
            }
            form.addView(et)
            return et
        }

        val etName = makeLabeledField("Full Name", "e.g. Cuthbert BME", initialName, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val etPhone1 = makeLabeledField("Primary Phone", "+255...", initialPhone, InputType.TYPE_CLASS_PHONE)
        val etPhone2 = makeLabeledField("Second Phone (Optional)", "Work or alternate line", existing?.secondaryPhone.orEmpty(), InputType.TYPE_CLASS_PHONE)
        val etEmail = makeLabeledField("Email Address (Optional)", "name@email.com", existing?.email.orEmpty(), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        val etOrg = makeLabeledField("Company / Organization", "Optional", existing?.organization.orEmpty(), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val etTitle = makeLabeledField("Job Title / Role", "Optional", existing?.jobTitle.orEmpty(), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val etAddress = makeLabeledField("Address / Location", "Optional", existing?.address.orEmpty(), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val etNote = makeLabeledField("Notes", "Optional", existing?.note.orEmpty(), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE)

        var isStarredNow = existing?.isStarred == true
        val btnFavPill = TextView(activity).apply {
            gravity = Gravity.CENTER; textSize = 13f; typeface = Typeface.DEFAULT_BOLD
            setPadding(UiHelpers.dp(activity, 16), UiHelpers.dp(activity, 9), UiHelpers.dp(activity, 16), UiHelpers.dp(activity, 9))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = UiHelpers.dp(activity, 2); bottomMargin = UiHelpers.dp(activity, 6) }
        }
        fun refreshFavPill() {
            btnFavPill.text = if (isStarredNow) "★ Favorite Contact" else "☆ Add to Favorites"
            btnFavPill.setTextColor(Color.parseColor(if (isStarredNow) "#FEF3C7" else "#94A3B8"))
            btnFavPill.background = roundedBg(activity, if (isStarredNow) "#2E2410" else "#162133", 18, if (isStarredNow) "#FBBF24" else "#2A3E5B")
        }
        refreshFavPill()
        btnFavPill.setOnClickListener { isStarredNow = !isStarredNow; refreshFavPill() }
        form.addView(btnFavPill)

        sv.addView(form)
        root.addView(sv)

        val bottomBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#111C2F"))
            setPadding(UiHelpers.dp(activity, 16), UiHelpers.dp(activity, 12), UiHelpers.dp(activity, 16), UiHelpers.dp(activity, 14))
        }
        val btnSave = TextView(activity).apply {
            text = if (isEditing) "Save Changes" else "Save Contact"
            textSize = 14.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = roundedBg(activity, "#1D6BFF", 16, "#60A5FA")
            setPadding(0, UiHelpers.dp(activity, 12), 0, UiHelpers.dp(activity, 12))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f).apply { marginEnd = UiHelpers.dp(activity, 10) }
            setOnClickListener {
                val payload = FullContactDetails(
                    contactId = existing?.contactId ?: -1L,
                    rawContactId = existing?.rawContactId ?: -1L,
                    lookupKey = existing?.lookupKey.orEmpty(),
                    accountName = selectedAccount.accountName.orEmpty(),
                    accountType = selectedAccount.accountType.orEmpty(),
                    name = etName.text.toString().trim(),
                    primaryPhone = etPhone1.text.toString().trim(),
                    secondaryPhone = etPhone2.text.toString().trim(),
                    email = etEmail.text.toString().trim(),
                    organization = etOrg.text.toString().trim(),
                    jobTitle = etTitle.text.toString().trim(),
                    address = etAddress.text.toString().trim(),
                    note = etNote.text.toString().trim(),
                    isStarred = isStarredNow
                )
                if (payload.name.isBlank() || payload.primaryPhone.isBlank()) {
                    Toast.makeText(activity, "Enter both Full Name and Primary Phone", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (saveOrUpdateFullContact(activity, payload, selectedAccount)) {
                    dialog.dismiss()
                    Toast.makeText(activity, if (isEditing) "Updated ${payload.name}" else "Saved ${payload.name}", Toast.LENGTH_SHORT).show()
                    onChanged()
                } else {
                    Toast.makeText(activity, "Allow Contacts permission in Permissions & Setup to save contacts", Toast.LENGTH_LONG).show()
                }
            }
        }
        val btnCancel = TextView(activity).apply {
            text = "Cancel"; textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.parseColor("#CBD5E1")); gravity = Gravity.CENTER
            background = roundedBg(activity, "#1B2940", 16, "#2D4260")
            setPadding(0, UiHelpers.dp(activity, 12), 0, UiHelpers.dp(activity, 12))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f)
            setOnClickListener { dialog.dismiss() }
        }
        bottomBar.addView(btnSave); bottomBar.addView(btnCancel)
        root.addView(bottomBar)

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            val dm = activity.resources.displayMetrics
            setLayout((dm.widthPixels * 0.95f).toInt(), (dm.heightPixels * 0.90f).toInt())
            setGravity(Gravity.CENTER)
        }
        dialog.show()
    }

    fun saveOrUpdateFullContact(context: Context, details: FullContactDetails, targetAccount: ContactSaveAccount? = null): Boolean {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CONTACTS) != PackageManager.PERMISSION_GRANTED) return false
        return try {
            val ops = ArrayList<ContentProviderOperation>()
            if (details.rawContactId > 0L && details.contactId > 0L) {
                val rawIdStr = details.rawContactId.toString()
                val editableMimes = listOf(
                    ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE,
                    ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE,
                    ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE,
                    ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE,
                    ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE,
                    ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE
                )
                for (mime in editableMimes) {
                    ops.add(
                        ContentProviderOperation.newDelete(ContactsContract.Data.CONTENT_URI)
                            .withSelection("${ContactsContract.Data.RAW_CONTACT_ID} = ? AND ${ContactsContract.Data.MIMETYPE} = ?", arrayOf(rawIdStr, mime))
                            .build()
                    )
                }
                appendDataOps(ops, details, useBackRef = false, existingRawId = details.rawContactId)
                context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)

                val cv = ContentValues().apply { put(ContactsContract.Contacts.STARRED, if (details.isStarred) 1 else 0) }
                context.contentResolver.update(ContactsContract.Contacts.CONTENT_URI, cv, "${ContactsContract.Contacts._ID} = ?", arrayOf(details.contactId.toString()))
            } else {
                val accName = targetAccount?.accountName ?: ContactAndCallStore.getLinkedGmail(context).ifBlank { null }
                val accType = targetAccount?.accountType ?: if (accName != null) "com.google" else null
                ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                        .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, accType)
                        .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, accName)
                        .withValue(ContactsContract.RawContacts.STARRED, if (details.isStarred) 1 else 0)
                        .build()
                )
                appendDataOps(ops, details, useBackRef = true, existingRawId = -1L)
                context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
            }
            ContactAndCallStore.invalidateContactsCache()
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun appendDataOps(ops: MutableList<ContentProviderOperation>, d: FullContactDetails, useBackRef: Boolean, existingRawId: Long) {
        fun baseInsert(mime: String): ContentProviderOperation.Builder {
            val b = ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
            if (useBackRef) b.withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
            else b.withValue(ContactsContract.Data.RAW_CONTACT_ID, existingRawId)
            return b.withValue(ContactsContract.Data.MIMETYPE, mime)
        }
        if (d.name.isNotBlank()) ops.add(baseInsert(ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE).withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, d.name).build())
        if (d.primaryPhone.isNotBlank()) ops.add(baseInsert(ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE).withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, d.primaryPhone).withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE).build())
        if (d.secondaryPhone.isNotBlank()) ops.add(baseInsert(ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE).withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, d.secondaryPhone).withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_WORK).build())
        if (d.email.isNotBlank()) ops.add(baseInsert(ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE).withValue(ContactsContract.CommonDataKinds.Email.ADDRESS, d.email).withValue(ContactsContract.CommonDataKinds.Email.TYPE, ContactsContract.CommonDataKinds.Email.TYPE_WORK).build())
        if (d.organization.isNotBlank() || d.jobTitle.isNotBlank()) ops.add(baseInsert(ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE).withValue(ContactsContract.CommonDataKinds.Organization.COMPANY, d.organization).withValue(ContactsContract.CommonDataKinds.Organization.TITLE, d.jobTitle).withValue(ContactsContract.CommonDataKinds.Organization.TYPE, ContactsContract.CommonDataKinds.Organization.TYPE_WORK).build())
        if (d.address.isNotBlank()) ops.add(baseInsert(ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE).withValue(ContactsContract.CommonDataKinds.StructuredPostal.FORMATTED_ADDRESS, d.address).withValue(ContactsContract.CommonDataKinds.StructuredPostal.TYPE, ContactsContract.CommonDataKinds.StructuredPostal.TYPE_HOME).build())
        if (d.note.isNotBlank()) ops.add(baseInsert(ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE).withValue(ContactsContract.CommonDataKinds.Note.NOTE, d.note).build())
    }

    private fun deleteContact(context: Context, existing: FullContactDetails): Boolean {
        if (existing.contactId <= 0L) return false
        return try {
            val uri = ContactsContract.Contacts.getLookupUri(existing.contactId, existing.lookupKey)
            val rows = if (uri != null) context.contentResolver.delete(uri, null, null)
            else context.contentResolver.delete(ContactsContract.RawContacts.CONTENT_URI, "${ContactsContract.RawContacts.CONTACT_ID} = ?", arrayOf(existing.contactId.toString()))
            ContactAndCallStore.invalidateContactsCache()
            rows > 0
        } catch (_: Exception) { false }
    }
}

object UniversalOemHelper {

    fun openBackgroundReliabilityDialog(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        val mfr = (Build.MANUFACTURER ?: "").lowercase(Locale.US)
        val pm = activity.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val ignoringBattery = pm?.isIgnoringBatteryOptimizations(activity.packageName) == true

        val oemGuide = when {
            mfr.contains("xiaomi") || mfr.contains("redmi") || mfr.contains("poco") ->
                "Detected Xiaomi / MIUI / HyperOS:\n• Enable Autostart for SmartComm\n• Battery Saver -> No Restrictions\n• Lock Screen -> Wake Lock screen for notifications"
            mfr.contains("samsung") ->
                "Detected Samsung One UI:\n• Battery -> Unrestricted (remove from Sleeping apps)\n• Notifications -> Brief pop-up -> Show even while screen is off\n• Floating notifications -> Bubbles"
            mfr.contains("tecno") || mfr.contains("infinix") || mfr.contains("itel") ->
                "Detected Tecno / Infinix / Itel (HiOS / XOS):\n• Phone Master -> Auto-start Management -> Enable SmartComm\n• Battery Lab -> Unrestrict SmartComm"
            mfr.contains("huawei") || mfr.contains("honor") ->
                "Detected Huawei / Honor (EMUI / HarmonyOS):\n• Settings -> Battery -> App Launch -> SmartComm -> Manage Manually"
            mfr.contains("oppo") || mfr.contains("realme") || mfr.contains("oneplus") ->
                "Detected Oppo / Realme / OnePlus:\n• Battery -> Allow background activity & Auto-launch for SmartComm"
            mfr.contains("vivo") ->
                "Detected Vivo:\n• Battery -> Background power consumption -> High background power usage for SmartComm"
            else ->
                "Detected ${Build.MANUFACTURER ?: "Android"}:\n• Set Battery usage for SmartComm to Unrestricted\n• Ensure Notifications & Floating Bubbles are enabled"
        }

        val statusLine = if (ignoringBattery) "Battery Exemption: ACTIVE ✓" else "Battery Exemption: Not set yet (Tap Allow Battery below)"

        AlertDialog.Builder(activity)
            .setTitle("Background Sync & Alert Setup")
            .setMessage("$statusLine\n\n$oemGuide")
            .setPositiveButton("Allow Unrestricted Battery") { _, _ -> requestIgnoreBatteryOptimizations(activity) }
            .setNeutralButton("Open OEM Autostart") { _, _ -> openOemAutoStartOrAppSettings(activity) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun requestIgnoreBatteryOptimizations(activity: Activity) {
        try {
            activity.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply { data = Uri.parse("package:${activity.packageName}") })
        } catch (_: Exception) { openOemAutoStartOrAppSettings(activity) }
    }

    private fun openOemAutoStartOrAppSettings(activity: Activity) {
        val candidates = listOf(
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
            ComponentName("com.transsion.phonemaster", "com.cyin.himgr.autostart.AutoStartActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
            ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity")
        )
        for (cn in candidates) {
            try {
                val i = Intent().setComponent(cn)
                if (activity.packageManager.resolveActivity(i, 0) != null) { activity.startActivity(i); return }
            } catch (_: Exception) {}
        }
        try {
            activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply { data = Uri.parse("package:${activity.packageName}") })
        } catch (_: Exception) {}
    }
}
