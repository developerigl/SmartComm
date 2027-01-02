package com.smartcomm.app

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.util.EnumMap

object PassScanQrSheet {

    private const val PREFS = "smartcomm_owner_passscan_card"

    data class OwnerCard(
        val name: String,
        val phone: String,
        val email: String
    )

    fun loadOwnerCard(context: Context): OwnerCard {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val savedName = prefs.getString("owner_name", "").orEmpty().trim()
        val savedPhone = prefs.getString("owner_phone", "").orEmpty().trim()
        val savedEmail = prefs.getString("owner_email", "").orEmpty().trim()

        val fallbackEmail = savedEmail.ifBlank { ContactAndCallStore.getLinkedGmail(context).trim() }
        val fallbackPhone = savedPhone.ifBlank {
            try {
                SmartSimCallPicker.getCallableSimAccounts(context).firstOrNull { it.lineNumber.isNotBlank() }?.lineNumber.orEmpty()
            } catch (_: Exception) {
                ""
            }
        }
        val fallbackName = savedName.ifBlank {
            val statusName = try { StatusHubManager.getDisplayName(context).trim() } catch (_: Exception) { "" }
            if (statusName.isNotBlank() && !statusName.equals("My Status", ignoreCase = true)) statusName
            else if (fallbackEmail.contains("@")) fallbackEmail.substringBefore("@").replace('.', ' ').replaceFirstChar { it.uppercase() }
            else "My Contact"
        }
        return OwnerCard(fallbackName, fallbackPhone, fallbackEmail)
    }

    fun saveOwnerCard(context: Context, card: OwnerCard) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("owner_name", card.name.trim())
            .putString("owner_phone", card.phone.trim())
            .putString("owner_email", card.email.trim())
            .apply()
    }

    private fun buildCleanVcard(card: OwnerCard): String {
        val sb = StringBuilder()
        sb.append("BEGIN:VCARD\n")
        sb.append("VERSION:3.0\n")
        sb.append("FN:").append(card.name.trim().ifBlank { "My Contact" }).append("\n")
        if (card.phone.isNotBlank()) sb.append("TEL;TYPE=CELL:").append(card.phone.trim()).append("\n")
        if (card.email.isNotBlank()) sb.append("EMAIL:").append(card.email.trim()).append("\n")
        sb.append("END:VCARD")
        return sb.toString()
    }

    private fun generateQrBitmap(content: String, sizePx: Int = 560): Bitmap? {
        return try {
            val hints = EnumMap<EncodeHintType, Any>(EncodeHintType::class.java).apply {
                put(EncodeHintType.CHARACTER_SET, "UTF-8")
                put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M)
                put(EncodeHintType.MARGIN, 2)
            }
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val pixels = IntArray(sizePx * sizePx)
            for (y in 0 until sizePx) {
                val offset = y * sizePx
                for (x in 0 until sizePx) {
                    pixels[offset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun show(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = UiHelpers.dp(activity, 24).toFloat()
                setColor(Color.parseColor("#111A2B"))
                setStroke(UiHelpers.dp(activity, 1), Color.parseColor("#2B4160"))
            }
            val pad = UiHelpers.dp(activity, 20)
            setPadding(pad, UiHelpers.dp(activity, 16), pad, pad)
        }

        val topRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiHelpers.dp(activity, 14)
            }
        }
        topRow.addView(TextView(activity).apply {
            text = "My Contact PassScan QR"
            textSize = 17.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        topRow.addView(TextView(activity).apply {
            text = "✕"
            textSize = 18f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(UiHelpers.dp(activity, 8), UiHelpers.dp(activity, 2), UiHelpers.dp(activity, 2), UiHelpers.dp(activity, 2))
            setOnClickListener { dialog.dismiss() }
        })
        root.addView(topRow)

        val tvAvatar = TextView(activity).apply {
            textSize = 20f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(UiHelpers.dp(activity, 52), UiHelpers.dp(activity, 52)).apply { bottomMargin = UiHelpers.dp(activity, 8) }
        }
        val tvName = TextView(activity).apply { textSize = 18f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); gravity = Gravity.CENTER }
        val tvPhone = TextView(activity).apply { textSize = 13.5f; setTextColor(Color.parseColor("#7DD3FC")); gravity = Gravity.CENTER; setPadding(0, UiHelpers.dp(activity, 3), 0, 0) }
        val tvEmail = TextView(activity).apply { textSize = 12.5f; setTextColor(Color.parseColor("#94A3B8")); gravity = Gravity.CENTER; setPadding(0, UiHelpers.dp(activity, 2), 0, UiHelpers.dp(activity, 14)) }

        val qrFrame = LinearLayout(activity).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = UiHelpers.dp(activity, 18).toFloat()
                setColor(Color.WHITE)
                setStroke(UiHelpers.dp(activity, 2), Color.parseColor("#38BDF8"))
            }
            val qp = UiHelpers.dp(activity, 10); setPadding(qp, qp, qp, qp)
            layoutParams = LinearLayout.LayoutParams(UiHelpers.dp(activity, 224), UiHelpers.dp(activity, 224)).apply { bottomMargin = UiHelpers.dp(activity, 12) }
        }
        val ivQr = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        qrFrame.addView(ivQr)

        val tvHint = TextView(activity).apply {
            text = "Scan with any phone camera to instantly save my number & email • Offline"
            textSize = 11.5f; setTextColor(Color.parseColor("#94A3B8")); gravity = Gravity.CENTER
            setPadding(UiHelpers.dp(activity, 6), 0, UiHelpers.dp(activity, 6), UiHelpers.dp(activity, 14))
        }

        root.addView(tvAvatar); root.addView(tvName); root.addView(tvPhone); root.addView(tvEmail); root.addView(qrFrame); root.addView(tvHint)

        var currentCard = loadOwnerCard(activity)
        fun bindCard(card: OwnerCard) {
            currentCard = card
            tvAvatar.text = UiHelpers.initialFor(card.name)
            tvAvatar.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(UiHelpers.avatarColorFor(card.name)) }
            tvName.text = card.name
            tvPhone.text = card.phone.ifBlank { "Tap 'Edit My Contact Card' to add your number" }
            tvEmail.text = card.email.ifBlank { "Tap 'Edit My Contact Card' to add your email" }
            val bmp = generateQrBitmap(buildCleanVcard(card))
            if (bmp != null) ivQr.setImageBitmap(bmp)
        }
        bindCard(currentCard)

        fun makePillBtn(label: String, fillHex: String, strokeHex: String, onClick: () -> Unit): TextView {
            return TextView(activity).apply {
                text = label; textSize = 13.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = UiHelpers.dp(activity, 14).toFloat()
                    setColor(Color.parseColor(fillHex))
                    setStroke(UiHelpers.dp(activity, 1), Color.parseColor(strokeHex))
                }
                setPadding(0, UiHelpers.dp(activity, 11), 0, UiHelpers.dp(activity, 11))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = UiHelpers.dp(activity, 8) }
                setOnClickListener { onClick() }
            }
        }

        root.addView(makePillBtn("✏️ Edit My Contact Card", "#1D4ED8", "#60A5FA") {
            showEditOwnerDialog(activity, currentCard) { updated ->
                saveOwnerCard(activity, updated)
                bindCard(updated)
                Toast.makeText(activity, "Your PassScan QR card updated!", Toast.LENGTH_SHORT).show()
            }
        })
        root.addView(makePillBtn("📤 Share My Contact", "#18273E", "#2F486B") {
            val txt = buildString {
                append(currentCard.name)
                if (currentCard.phone.isNotBlank()) append("\nPhone: ${currentCard.phone}")
                if (currentCard.email.isNotBlank()) append("\nEmail: ${currentCard.email}")
            }
            activity.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"; putExtra(Intent.EXTRA_TEXT, txt)
            }, "Share My Contact"))
        })
        root.addView(makePillBtn("📋 Copy Number & Email", "#152033", "#263954") {
            val txt = listOf(currentCard.name, currentCard.phone, currentCard.email).filter { it.isNotBlank() }.joinToString(" • ")
            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("My Contact", txt))
            Toast.makeText(activity, "Copied your contact details", Toast.LENGTH_SHORT).show()
        })

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout((activity.resources.displayMetrics.widthPixels * 0.92f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.CENTER)
        }
        dialog.show()
    }

    private fun showEditOwnerDialog(activity: Activity, existing: OwnerCard, onSaved: (OwnerCard) -> Unit) {
        val pad = UiHelpers.dp(activity, 18)
        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, UiHelpers.dp(activity, 12), pad, UiHelpers.dp(activity, 6)) }
        fun field(hintStr: String, valStr: String, typeFlag: Int): EditText = EditText(activity).apply {
            hint = hintStr; setText(valStr); inputType = typeFlag
            setTextColor(Color.WHITE); setHintTextColor(Color.parseColor("#8A94A6")); textSize = 14f
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = UiHelpers.dp(activity, 12).toFloat()
                setColor(Color.parseColor("#162133"))
                setStroke(UiHelpers.dp(activity, 1), Color.parseColor("#2B4160"))
            }
            val ep = UiHelpers.dp(activity, 12); setPadding(ep, ep, ep, ep)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = UiHelpers.dp(activity, 10) }
        }
        val etName = field("Your Full Name (e.g. Clara)", existing.name, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val etPhone = field("Your Phone Number", existing.phone, InputType.TYPE_CLASS_PHONE)
        val etEmail = field("Your Email Address", existing.email, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        box.addView(etName); box.addView(etPhone); box.addView(etEmail)

        AlertDialog.Builder(activity)
            .setTitle("My PassScan Contact Details")
            .setView(box)
            .setPositiveButton("Save & Update QR") { _, _ ->
                val name = etName.text.toString().trim()
                val phone = etPhone.text.toString().trim()
                val email = etEmail.text.toString().trim()
                if (name.isBlank() && phone.isBlank()) {
                    Toast.makeText(activity, "Enter at least your name or phone number", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                onSaved(OwnerCard(name.ifBlank { "My Contact" }, phone, email))
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
