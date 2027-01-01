package com.smartcomm.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import android.telephony.SubscriptionManager
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat

/**
 * Rounded-edge SIM / eSIM Call Picker Popup:
 *  - Soft 24dp rounded floating card (no sharp corners)
 *  - Distinguishes physical SIM vs eSIM automatically across all Android brands
 *  - Optional "Remember choice for <Contact>" per-contact preference
 */
object SmartSimCallPicker {

    private const val PREFS_SIM_PREF = "smartcomm_sim_call_prefs"

    data class CallableSimAccount(
        val handle: PhoneAccountHandle,
        val slotNumber: Int,
        val isEsim: Boolean,
        val carrierName: String,
        val lineNumber: String,
        val isDefault: Boolean
    ) {
        val headerTitle: String
            get() {
                val prefix = if (isEsim) "eSIM $slotNumber" else "SIM $slotNumber"
                return if (carrierName.isNotBlank()) "$prefix — $carrierName" else prefix
            }

        val subtitleText: String
            get() {
                val base = lineNumber.ifBlank { if (isEsim) "Embedded SIM" else "Mobile Line $slotNumber" }
                return if (isDefault) "$base (Default)" else base
            }
    }

    private fun roundedBg(context: Context, fillHex: String, radiusDp: Float, strokeHex: String? = null, strokeWidthDp: Float = 1f): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = UiHelpers.dp(context, radiusDp.toInt()).toFloat()
            setColor(Color.parseColor(fillHex))
            if (strokeHex != null) {
                setStroke(UiHelpers.dp(context, strokeWidthDp.toInt()).coerceAtLeast(1), Color.parseColor(strokeHex))
            }
        }
    }

    private fun circleBg(fillColor: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fillColor)
        }
    }

    fun getRememberedHandleId(context: Context, keyOrNumber: String): String {
        val k = ContactAndCallStore.normalizeNumber(keyOrNumber)
        if (k.isBlank()) return ""
        return context.getSharedPreferences(PREFS_SIM_PREF, Context.MODE_PRIVATE)
            .getString("sim_$k", "").orEmpty()
    }

    fun setRememberedHandleId(context: Context, keyOrNumber: String, handleId: String) {
        val k = ContactAndCallStore.normalizeNumber(keyOrNumber)
        if (k.isBlank()) return
        context.getSharedPreferences(PREFS_SIM_PREF, Context.MODE_PRIVATE)
            .edit().putString("sim_$k", handleId).apply()
    }

    fun clearRememberedSim(context: Context, keyOrNumber: String) {
        val k = ContactAndCallStore.normalizeNumber(keyOrNumber)
        if (k.isBlank()) return
        context.getSharedPreferences(PREFS_SIM_PREF, Context.MODE_PRIVATE)
            .edit().remove("sim_$k").apply()
    }

    @SuppressLint("MissingPermission")
    fun getCallableSimAccounts(context: Context): List<CallableSimAccount> {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return emptyList()
        }

        val tm = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager ?: return emptyList()
        val handles = try {
            tm.callCapablePhoneAccounts ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        if (handles.isEmpty()) return emptyList()

        val defaultHandle = try {
            tm.getDefaultOutgoingPhoneAccount(Uri.fromParts("tel", "0", null).scheme)
        } catch (_: Exception) {
            null
        }

        val sm = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
        val activeSubs = try {
            sm?.activeSubscriptionInfoList ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }

        val results = ArrayList<CallableSimAccount>()
        for ((idx, handle) in handles.withIndex()) {
            val acc = try { tm.getPhoneAccount(handle) } catch (_: Exception) { null }
            val accId = handle.id.orEmpty()
            val matchedSub = activeSubs.firstOrNull { sub ->
                accId == sub.subscriptionId.toString() ||
                    accId.contains(sub.subscriptionId.toString()) ||
                    (!sub.iccId.isNullOrBlank() && accId.contains(sub.iccId, ignoreCase = true))
            } ?: activeSubs.getOrNull(idx)

            val slotNum = (matchedSub?.simSlotIndex ?: idx) + 1
            val isEsim = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                matchedSub?.isEmbedded == true
            } else {
                false
            }
            val carrier = matchedSub?.carrierName?.toString()?.trim().orEmpty()
                .ifBlank { matchedSub?.displayName?.toString()?.trim().orEmpty() }
                .ifBlank { acc?.label?.toString()?.trim().orEmpty() }
                .ifBlank { "Carrier $slotNum" }

            var lineNum = ""
            if (matchedSub != null) {
                lineNum = try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && sm != null) {
                        sm.getPhoneNumber(matchedSub.subscriptionId).orEmpty().trim()
                    } else {
                        @Suppress("DEPRECATION")
                        matchedSub.number?.trim().orEmpty()
                    }
                } catch (_: Exception) {
                    ""
                }
            }
            if (lineNum.isBlank()) {
                lineNum = acc?.address?.schemeSpecificPart?.trim().orEmpty()
            }

            results.add(
                CallableSimAccount(
                    handle = handle,
                    slotNumber = slotNum,
                    isEsim = isEsim,
                    carrierName = carrier,
                    lineNumber = lineNum,
                    isDefault = (defaultHandle != null && defaultHandle == handle)
                )
            )
        }
        return results
    }

    /**
     * Universal smart call dispatcher:
     *  - Single SIM -> dials immediately.
     *  - Remembered SIM (when !forcePicker) -> dials immediately on that SIM.
     *  - Dual SIM / eSIM -> opens the rounded dark-navy SIM/eSIM selector card.
     */
    fun placeCallSmart(
        activity: Activity,
        number: String,
        contactName: String = "",
        forcePicker: Boolean = false
    ) {
        val cleanNum = number.trim()
        if (cleanNum.isBlank() || activity.isFinishing || activity.isDestroyed) return

        val accounts = getCallableSimAccounts(activity)
        if (accounts.size <= 1) {
            if (accounts.size == 1) {
                dialWithAccount(activity, cleanNum, accounts.first().handle, isVideo = false)
            } else {
                UiHelpers.placeCall(activity, cleanNum)
            }
            return
        }

        if (!forcePicker) {
            val savedId = getRememberedHandleId(activity, cleanNum)
            if (savedId.isNotBlank()) {
                val remembered = accounts.firstOrNull { it.handle.id == savedId }
                if (remembered != null) {
                    dialWithAccount(activity, cleanNum, remembered.handle, isVideo = false)
                    return
                }
            }
        }

        val displayName = contactName.trim().ifBlank {
            ContactAndCallStore.resolveContactName(activity, cleanNum)
        }.ifBlank { cleanNum }

        showRoundedSimPickerDialog(activity, cleanNum, displayName, accounts, isVideo = false)
    }

    fun placeVideoCallSmart(activity: Activity, number: String, contactName: String = "") {
        val cleanNum = number.trim()
        if (cleanNum.isBlank() || activity.isFinishing || activity.isDestroyed) return
        val accounts = getCallableSimAccounts(activity)
        if (accounts.size > 1) {
            val displayName = contactName.trim().ifBlank { ContactAndCallStore.resolveContactName(activity, cleanNum) }.ifBlank { cleanNum }
            showRoundedSimPickerDialog(activity, cleanNum, displayName, accounts, isVideo = true)
        } else {
            dialWithAccount(activity, cleanNum, accounts.firstOrNull()?.handle, isVideo = true)
        }
    }

    private fun showRoundedSimPickerDialog(
        activity: Activity,
        number: String,
        contactName: String,
        accounts: List<CallableSimAccount>,
        isVideo: Boolean
    ) {
        if (activity.isFinishing || activity.isDestroyed) return

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(activity, "#121C2E", 24f, "#2B4160", 1.2f)
            val padH = UiHelpers.dp(activity, 20)
            val padV = UiHelpers.dp(activity, 20)
            setPadding(padH, padV, padH, padV)
        }

        // 1. Header Row: Circular Call Icon + Contact Mini-Badge + Title & Subtitle
        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiHelpers.dp(activity, 18) }
        }

        val iconBadge = TextView(activity).apply {
            text = if (isVideo) "📹" else "📞"
            textSize = 18f
            gravity = Gravity.CENTER
            background = circleBg(Color.parseColor("#23334B"))
            layoutParams = LinearLayout.LayoutParams(UiHelpers.dp(activity, 44), UiHelpers.dp(activity, 44)).apply {
                marginEnd = UiHelpers.dp(activity, 12)
            }
        }

        val titleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(activity).apply {
            text = UiHelpers.initialFor(contactName)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = circleBg(UiHelpers.avatarColorFor(contactName))
            layoutParams = LinearLayout.LayoutParams(UiHelpers.dp(activity, 20), UiHelpers.dp(activity, 20)).apply {
                marginEnd = UiHelpers.dp(activity, 7)
            }
        })
        titleRow.addView(TextView(activity).apply {
            text = if (isVideo) "Video call $contactName" else "Call $contactName"
            textSize = 17.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            isSingleLine = true
        })
        titleCol.addView(titleRow)
        titleCol.addView(TextView(activity).apply {
            text = "Choose SIM or eSIM to make this call"
            textSize = 12.5f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, UiHelpers.dp(activity, 3), 0, 0)
        })
        headerRow.addView(iconBadge)
        headerRow.addView(titleCol)
        card.addView(headerRow)

        // 2. Remember Choice Checkbox (initialized early so SIM rows can read its checked state)
        val rememberBox = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBg(activity, "#18253A", 14f, "#2A3E5B", 1f)
            setPadding(UiHelpers.dp(activity, 12), UiHelpers.dp(activity, 10), UiHelpers.dp(activity, 12), UiHelpers.dp(activity, 10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = UiHelpers.dp(activity, 4)
                bottomMargin = UiHelpers.dp(activity, 16)
            }
        }
        val cbRemember = CheckBox(activity).apply {
            text = "Remember choice for $contactName"
            textSize = 13f
            setTextColor(Color.parseColor("#E2E8F0"))
            isChecked = getRememberedHandleId(activity, number).isNotBlank()
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        rememberBox.addView(cbRemember)

        // 3. Rounded SIM / eSIM Option Cards
        for (acc in accounts) {
            val simCard = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundedBg(activity, "#1A2940", 18f, "#30496B", 1f)
                setPadding(UiHelpers.dp(activity, 14), UiHelpers.dp(activity, 12), UiHelpers.dp(activity, 12), UiHelpers.dp(activity, 12))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = UiHelpers.dp(activity, 10) }
                setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    if (cbRemember.isChecked) {
                        setRememberedHandleId(activity, number, acc.handle.id.orEmpty())
                    } else {
                        clearRememberedSim(activity, number)
                    }
                    dialog.dismiss()
                    dialWithAccount(activity, number, acc.handle, isVideo = isVideo)
                }
            }

            // SIM / eSIM slot badge on left
            val slotPill = TextView(activity).apply {
                text = if (acc.isEsim) "e${acc.slotNumber}" else "${acc.slotNumber}"
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#0B1320"))
                gravity = Gravity.CENTER
                background = roundedBg(activity, if (acc.isEsim) "#7DD3FC" else "#CBD5E1", 8f)
                layoutParams = LinearLayout.LayoutParams(UiHelpers.dp(activity, 30), UiHelpers.dp(activity, 34)).apply {
                    marginEnd = UiHelpers.dp(activity, 12)
                }
            }

            val infoCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            infoCol.addView(TextView(activity).apply {
                text = acc.headerTitle
                textSize = 14.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                isSingleLine = true
            })
            infoCol.addView(TextView(activity).apply {
                text = acc.subtitleText
                textSize = 12f
                setTextColor(Color.parseColor("#94A3B8"))
                isSingleLine = true
                setPadding(0, UiHelpers.dp(activity, 2), 0, 0)
            })

            val callCircle = TextView(activity).apply {
                text = if (isVideo) "📹" else "📞"
                textSize = 15f
                gravity = Gravity.CENTER
                background = circleBg(Color.parseColor("#2A5C78"))
                layoutParams = LinearLayout.LayoutParams(UiHelpers.dp(activity, 38), UiHelpers.dp(activity, 38)).apply {
                    marginStart = UiHelpers.dp(activity, 10)
                }
            }

            simCard.addView(slotPill)
            simCard.addView(infoCol)
            simCard.addView(callCircle)
            card.addView(simCard)
        }

        card.addView(rememberBox)

        // 4. Centered Rounded Pill CANCEL Button
        val cancelWrap = LinearLayout(activity).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val btnCancel = TextView(activity).apply {
            text = "CANCEL"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#BAE6FD"))
            gravity = Gravity.CENTER
            background = roundedBg(activity, "#1D2C43", 22f, "#32496A", 1f)
            setPadding(UiHelpers.dp(activity, 30), UiHelpers.dp(activity, 10), UiHelpers.dp(activity, 30), UiHelpers.dp(activity, 10))
            setOnClickListener { dialog.dismiss() }
        }
        cancelWrap.addView(btnCancel)
        card.addView(cancelWrap)

        dialog.setContentView(card)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            val widthPx = (activity.resources.displayMetrics.widthPixels * 0.90f).toInt()
            setLayout(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.CENTER)
        }
        dialog.show()
    }

    @SuppressLint("MissingPermission")
    private fun dialWithAccount(activity: Activity, number: String, handle: PhoneAccountHandle?, isVideo: Boolean) {
        val uri = Uri.fromParts("tel", number.trim(), null)
        val hasCallPerm = ContextCompat.checkSelfPermission(activity, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        if (hasCallPerm) {
            try {
                val tm = activity.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
                if (tm != null && handle != null) {
                    val extras = Bundle().apply {
                        putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle)
                        if (isVideo) {
                            putInt(TelecomManager.EXTRA_START_CALL_WITH_VIDEO_STATE, VideoProfile.STATE_BIDIRECTIONAL)
                        }
                    }
                    tm.placeCall(uri, extras)
                    return
                }
            } catch (_: Exception) {
            }
            try {
                val i = Intent(Intent.ACTION_CALL, uri).apply {
                    if (handle != null) putExtra(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle)
                    if (isVideo) putExtra(TelecomManager.EXTRA_START_CALL_WITH_VIDEO_STATE, VideoProfile.STATE_BIDIRECTIONAL)
                }
                activity.startActivity(i)
                return
            } catch (_: Exception) {
            }
        }
        if (isVideo) {
            Toast.makeText(activity, "Allow Phone permission to place carrier video calls", Toast.LENGTH_SHORT).show()
        }
        UiHelpers.placeCall(activity, number)
    }
}
