package com.smartcomm.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.ContentProviderOperation
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.ContactsContract
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import java.util.Locale

data class FullContactDetails(
    val contactId: Long = -1L,
    val rawContactId: Long = -1L,
    val lookupKey: String = "",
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

object SmartContactEditor {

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

        var rawContactId = -1L
        val phones = ArrayList<String>()
        var email = ""; var org = ""; var title = ""; var addr = ""; var note = ""
        try {
            context.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(ContactsContract.Data.RAW_CONTACT_ID, ContactsContract.Data.MIMETYPE, ContactsContract.Data.DATA1, ContactsContract.Data.DATA4),
                "${ContactsContract.Data.CONTACT_ID} = ?",
                arrayOf(contactId.toString()), null
            )?.use { c ->
                while (c.moveToNext()) {
                    if (rawContactId <= 0L) rawContactId = c.getLong(0)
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
            name = displayName, primaryPhone = phones.getOrElse(0) { number.trim() },
            secondaryPhone = phones.getOrElse(1) { "" }, email = email,
            organization = org, jobTitle = title, address = addr, note = note, isStarred = isStarred
        )
    }

    fun openNewContact(activity: Activity, onSaved: () -> Unit = {}) {
        openEditOrAddContact(activity, "", "", onSaved)
    }

    fun openEditOrAddContact(activity: Activity, number: String, fallbackName: String = "", onChanged: () -> Unit = {}) {
        if (activity.isFinishing || activity.isDestroyed) return
        val existing = if (number.isNotBlank()) loadDetailsByNumber(activity, number) else null
        val isEditing = existing != null && existing.contactId > 0L

        val pad = UiHelpers.dp(activity, 16)
        val sv = ScrollView(activity)
        val form = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, UiHelpers.dp(activity, 10), pad, UiHelpers.dp(activity, 8)) }

        fun makeField(hintStr: String, value: String, inputTypeFlag: Int): EditText = EditText(activity).apply {
            hint = hintStr; setText(value); inputType = inputTypeFlag
            setTextColor(Color.WHITE); setHintTextColor(Color.parseColor("#94A3B8")); textSize = 14f
            background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor(ChristmasTheme.CARD_DARK), 12, Color.parseColor(ChristmasTheme.CARD_STROKE))
            val ep = UiHelpers.dp(activity, 11); setPadding(ep, ep, ep, ep)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = UiHelpers.dp(activity, 9) }
        }

        val initialName = existing?.name?.ifBlank { fallbackName } ?: fallbackName
        val initialPhone = existing?.primaryPhone?.ifBlank { number } ?: number

        val etName = makeField("Full Name", initialName, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val etPhone1 = makeField("Phone Number (Primary)", initialPhone, InputType.TYPE_CLASS_PHONE)
        val etPhone2 = makeField("Second Phone Number (Optional)", existing?.secondaryPhone.orEmpty(), InputType.TYPE_CLASS_PHONE)
        val etEmail = makeField("Email Address (Optional)", existing?.email.orEmpty(), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        val etOrg = makeField("Organization / Company (Optional)", existing?.organization.orEmpty(), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val etTitle = makeField("Job Title / Role (Optional)", existing?.jobTitle.orEmpty(), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val etAddress = makeField("Address / Location (Optional)", existing?.address.orEmpty(), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val etNote = makeField("Notes (Optional)", existing?.note.orEmpty(), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE)

        val cbStarred = CheckBox(activity).apply {
            text = "Add to Favorites ★"; isChecked = existing?.isStarred == true
            setTextColor(Color.parseColor("#FEF3C7")); textSize = 13.5f
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = UiHelpers.dp(activity, 6) }
        }

        form.addView(etName); form.addView(etPhone1); form.addView(etPhone2); form.addView(etEmail)
        form.addView(etOrg); form.addView(etTitle); form.addView(etAddress); form.addView(etNote); form.addView(cbStarred)

        if (isEditing && existing != null) {
            val btnDelete = TextView(activity).apply {
                text = "🗑 Delete Contact"; textSize = 13f; typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#FCA5A5")); gravity = Gravity.CENTER
                background = UiHelpers.makeRoundedDrawable(activity, Color.parseColor("#3B1520"), 12, Color.parseColor("#E11D48"))
                val dp = UiHelpers.dp(activity, 10); setPadding(dp, dp, dp, dp)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = UiHelpers.dp(activity, 4) }
            }
            form.addView(btnDelete)
            sv.addView(form)

            val dlg = AlertDialog.Builder(activity)
                .setTitle("Edit Contact Profile")
                .setView(sv)
                .setPositiveButton("Save Changes") { _, _ ->
                    val updated = FullContactDetails(
                        contactId = existing.contactId, rawContactId = existing.rawContactId, lookupKey = existing.lookupKey,
                        name = etName.text.toString().trim(), primaryPhone = etPhone1.text.toString().trim(),
                        secondaryPhone = etPhone2.text.toString().trim(), email = etEmail.text.toString().trim(),
                        organization = etOrg.text.toString().trim(), jobTitle = etTitle.text.toString().trim(),
                        address = etAddress.text.toString().trim(), note = etNote.text.toString().trim(),
                        isStarred = cbStarred.isChecked
                    )
                    if (updated.name.isBlank() || updated.primaryPhone.isBlank()) {
                        Toast.makeText(activity, "Name and phone number are required", Toast.LENGTH_SHORT).show(); return@setPositiveButton
                    }
                    if (saveOrUpdateFullContact(activity, updated)) {
                        Toast.makeText(activity, "Updated ${updated.name}", Toast.LENGTH_SHORT).show(); onChanged()
                    } else {
                        Toast.makeText(activity, "Allow Contacts permission or use Phone Editor", Toast.LENGTH_LONG).show()
                    }
                }
                .setNeutralButton("Phone Editor") { _, _ -> launchSystemContactEditor(activity, existing, initialPhone) }
                .setNegativeButton("Cancel", null)
                .create()

            btnDelete.setOnClickListener {
                AlertDialog.Builder(activity)
                    .setTitle("Delete ${existing.name}?")
                    .setMessage("Remove this contact from your phonebook?")
                    .setPositiveButton("Delete") { _, _ ->
                        if (deleteContact(activity, existing)) {
                            dlg.dismiss(); Toast.makeText(activity, "Contact deleted", Toast.LENGTH_SHORT).show(); onChanged()
                        } else {
                            Toast.makeText(activity, "Could not delete contact", Toast.LENGTH_SHORT).show()
                        }
                    }
                    .setNegativeButton("Cancel", null).show()
            }
            dlg.show()
        } else {
            sv.addView(form)
            AlertDialog.Builder(activity)
                .setTitle(if (number.isBlank()) "Create New Contact" else "Add to Contacts")
                .setView(sv)
                .setPositiveButton("Save Contact") { _, _ ->
                    val created = FullContactDetails(
                        name = etName.text.toString().trim(), primaryPhone = etPhone1.text.toString().trim(),
                        secondaryPhone = etPhone2.text.toString().trim(), email = etEmail.text.toString().trim(),
                        organization = etOrg.text.toString().trim(), jobTitle = etTitle.text.toString().trim(),
                        address = etAddress.text.toString().trim(), note = etNote.text.toString().trim(),
                        isStarred = cbStarred.isChecked
                    )
                    if (created.name.isBlank() || created.primaryPhone.isBlank()) {
                        Toast.makeText(activity, "Enter both name and phone number", Toast.LENGTH_SHORT).show(); return@setPositiveButton
                    }
                    if (saveOrUpdateFullContact(activity, created)) {
                        Toast.makeText(activity, "Saved ${created.name}", Toast.LENGTH_SHORT).show(); onChanged()
                    } else {
                        Toast.makeText(activity, "Allow Contacts permission or tap Phone Editor", Toast.LENGTH_LONG).show()
                    }
                }
                .setNeutralButton("Phone Editor") { _, _ -> launchSystemContactEditor(activity, null, etPhone1.text.toString().trim().ifBlank { number }) }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    fun launchSystemContactEditor(activity: Activity, existing: FullContactDetails?, phoneNumber: String) {
        try {
            val intent = if (existing != null && existing.contactId > 0L && existing.lookupKey.isNotBlank()) {
                val uri = ContactsContract.Contacts.getLookupUri(existing.contactId, existing.lookupKey)
                Intent(Intent.ACTION_EDIT).apply {
                    setDataAndType(uri, ContactsContract.Contacts.CONTENT_ITEM_TYPE)
                    putExtra("finishActivityOnSaveCompleted", true)
                }
            } else if (phoneNumber.isNotBlank()) {
                Intent(Intent.ACTION_INSERT_OR_EDIT).apply {
                    type = ContactsContract.Contacts.CONTENT_ITEM_TYPE
                    putExtra(ContactsContract.Intents.Insert.PHONE, phoneNumber)
                    putExtra("finishActivityOnSaveCompleted", true)
                }
            } else {
                Intent(Intent.ACTION_INSERT, ContactsContract.Contacts.CONTENT_URI).apply {
                    putExtra("finishActivityOnSaveCompleted", true)
                }
            }
            activity.startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(activity, "No built-in Contacts editor found on this device", Toast.LENGTH_SHORT).show()
        }
    }

    fun saveOrUpdateFullContact(context: Context, details: FullContactDetails): Boolean {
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
                val linkedGmail = ContactAndCallStore.getLinkedGmail(context)
                val rawBuilder = ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                if (linkedGmail.isNotBlank()) {
                    rawBuilder.withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, "com.google")
                        .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, linkedGmail)
                } else {
                    rawBuilder.withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                        .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                }
                rawBuilder.withValue(ContactsContract.RawContacts.STARRED, if (details.isStarred) 1 else 0)
                ops.add(rawBuilder.build())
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
                "Detected Huawei / Honor (EMUI / HarmonyOS):\n• Settings -> Battery -> App Launch -> SmartComm -> Manage Manually (Auto-launch, Secondary launch, Run in background)"
            mfr.contains("oppo") || mfr.contains("realme") || mfr.contains("oneplus") ->
                "Detected Oppo / Realme / OnePlus:\n• Battery -> Allow background activity & Auto-launch for SmartComm"
            mfr.contains("vivo") ->
                "Detected Vivo:\n• Battery -> Background power consumption -> High background power usage for SmartComm"
            else ->
                "Detected ${Build.MANUFACTURER ?: "Android"}:\n• Set Battery usage for SmartComm to Unrestricted\n• Ensure Notifications & Floating Bubbles are enabled"
        }

        val statusLine = if (ignoringBattery) "Battery Exemption: ACTIVE ✓" else "Battery Exemption: Not set yet (Tap Allow Battery below)"

        AlertDialog.Builder(activity)
            .setTitle("Universal Background & Alert Setup")
            .setMessage("$statusLine\n\n$oemGuide")
            .setPositiveButton("Allow Unrestricted Battery") { _, _ -> requestIgnoreBatteryOptimizations(activity) }
            .setNeutralButton("Open OEM Autostart") { _, _ -> openOemAutoStartOrAppSettings(activity) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun requestIgnoreBatteryOptimizations(activity: Activity) {
        try {
            activity.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply { data = Uri.parse("package:${activity.packageName}") })
        } catch (_: Exception) {
            openOemAutoStartOrAppSettings(activity)
        }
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
