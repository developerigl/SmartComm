package com.smartcomm.app

import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.provider.Telephony
import android.telecom.TelecomManager
import android.widget.Toast

object DeviceSetupGuard {
    private const val PKG_GOOGLE_DRIVE = "com.google.android.apps.docs"

    fun isDefaultSmsApp(context: Context): Boolean {
        return try {
            val roleHeld = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_SMS) == true
            } else {
                false
            }
            val legacyDefault = Telephony.Sms.getDefaultSmsPackage(context) == context.packageName
            roleHeld || legacyDefault
        } catch (_: Exception) {
            false
        }
    }

    fun isDefaultDialerApp(context: Context): Boolean {
        return try {
            val roleHeld = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_DIALER) == true
            } else {
                false
            }
            val telecom = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            val legacyDefault = telecom?.defaultDialerPackage == context.packageName
            roleHeld || legacyDefault
        } catch (_: Exception) {
            false
        }
    }

    fun canUseFullScreenIntent(context: Context): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val nm = context.getSystemService(NotificationManager::class.java)
                nm?.canUseFullScreenIntent() == true
            } else {
                true
            }
        } catch (_: Exception) {
            true
        }
    }

    fun isBatteryUnrestricted(context: Context): Boolean {
        return try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        } catch (_: Exception) {
            false
        }
    }

    fun isXiaomiDevice(): Boolean {
        val m = Build.MANUFACTURER.orEmpty().lowercase()
        val b = Build.BRAND.orEmpty().lowercase()
        return m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") ||
            b.contains("xiaomi") || b.contains("redmi") || b.contains("poco")
    }

    fun isSamsungDevice(): Boolean {
        val m = Build.MANUFACTURER.orEmpty().lowercase()
        return m.contains("samsung")
    }

    fun isOppoFamilyDevice(): Boolean {
        val m = Build.MANUFACTURER.orEmpty().lowercase()
        return m.contains("oppo") || m.contains("realme") || m.contains("oneplus")
    }

    fun isHuaweiDevice(): Boolean {
        val m = Build.MANUFACTURER.orEmpty().lowercase()
        return m.contains("huawei") || m.contains("honor")
    }

    fun isPackageInstalled(context: Context, pkg: String): Boolean {
        return try {
            context.packageManager.getPackageInfo(pkg, 0)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun isGoogleDriveInstalled(context: Context): Boolean =
        isPackageInstalled(context, PKG_GOOGLE_DRIVE)

    fun isRunningInParallel(context: Context): Boolean =
        !isDefaultSmsApp(context) || !isDefaultDialerApp(context)

    fun allCoreModesActive(context: Context): Boolean =
        isDefaultDialerApp(context) && isDefaultSmsApp(context) && canUseFullScreenIntent(context)

    fun openSystemDefaultApps(activity: Activity) {
        val intents = listOf(
            Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
            Intent(Settings.ACTION_APPLICATION_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (i in intents) {
            try {
                activity.startActivity(i)
                Toast.makeText(
                    activity,
                    "Set Phone (Dial) and SMS (Messaging) directly to SmartComm",
                    Toast.LENGTH_LONG
                ).show()
                return
            } catch (_: Exception) {
            }
        }
    }

    fun openFullScreenIntentSettings(activity: Activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                val i = Intent(
                    Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                    Uri.parse("package:${activity.packageName}")
                )
                activity.startActivity(i)
                Toast.makeText(
                    activity,
                    "Allow full-screen notifications so calls wake your locked screen",
                    Toast.LENGTH_LONG
                ).show()
                return
            } catch (_: Exception) {
            }
        }
        try {
            val i = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
            }
            activity.startActivity(i)
            Toast.makeText(activity, "Allow Lock-screen & Full-screen call notifications", Toast.LENGTH_LONG).show()
        } catch (_: Exception) {
            openAppDetails(activity, "Open Notifications -> allow Lock screen & Full-screen alerts")
        }
    }

    // Automatically adapts to Xiaomi/MIUI, Samsung, Oppo/Realme/OnePlus, Huawei, or Stock Android
    fun openAdaptiveAutostart(activity: Activity) {
        val candidates = mutableListOf<Intent>()
        if (isXiaomiDevice()) {
            candidates.add(Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")))
            candidates.add(Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartDetailManagementActivity")))
        } else if (isOppoFamilyDevice()) {
            candidates.add(Intent().setComponent(ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")))
            candidates.add(Intent().setComponent(ComponentName("com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity")))
        } else if (isHuaweiDevice()) {
            candidates.add(Intent().setComponent(ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")))
        } else if (isSamsungDevice()) {
            candidates.add(Intent().setComponent(ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity")))
        }

        for (i in candidates) {
            try {
                activity.startActivity(i)
                Toast.makeText(activity, "Allow SmartComm background Autostart / Unrestricted running", Toast.LENGTH_LONG).show()
                return
            } catch (_: Exception) {
            }
        }
        openAppDetails(activity, "Open Battery / Autostart and allow SmartComm background activity")
    }

    // Automatically adapts lock screen & background pop-up settings to the phone brand
    fun openAdaptiveLockAndPopups(activity: Activity) {
        if (isXiaomiDevice()) {
            val miuiIntents = listOf(
                Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                    setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
                    putExtra("extra_pkgname", activity.packageName)
                },
                Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                    putExtra("extra_pkgname", activity.packageName)
                }
            )
            for (i in miuiIntents) {
                try {
                    activity.startActivity(i)
                    Toast.makeText(
                        activity,
                        "Set 'Show on Lock screen' and 'Display pop-up windows while running in background' to Always Allow",
                        Toast.LENGTH_LONG
                    ).show()
                    return
                } catch (_: Exception) {
                }
            }
        }
        try {
            val overlay = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${activity.packageName}")
            )
            activity.startActivity(overlay)
            Toast.makeText(activity, "Allow SmartComm to appear on top / background pop-ups", Toast.LENGTH_LONG).show()
        } catch (_: Exception) {
            openAppDetails(activity, "Allow Lock-screen & Background pop-up permissions")
        }
    }

    fun openAppDetails(activity: Activity, hint: String = "Check SmartComm permissions in App Info") {
        try {
            val i = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${activity.packageName}")
            )
            activity.startActivity(i)
            Toast.makeText(activity, hint, Toast.LENGTH_LONG).show()
        } catch (_: Exception) {
        }
    }

    private fun showSystemPermissionsSubDialog(activity: Activity) {
        val brand = Build.MANUFACTURER.orEmpty().replaceFirstChar { it.uppercase() }.ifBlank { "Device" }
        val options = arrayOf(
            "⚡ Enable Autostart ($brand)",
            "🔓 Enable Lock Screen & Background Pop-ups",
            "⚙ Default App Settings"
        )
        AlertDialog.Builder(activity)
            .setTitle("System Permissions ($brand)")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> openAdaptiveAutostart(activity)
                    1 -> openAdaptiveLockAndPopups(activity)
                    2 -> openSystemDefaultApps(activity)
                }
            }
            .setNegativeButton("Back", null)
            .show()
    }

    // Clean, concise 4-item Permissions & Modes dialog
    fun showPermissionsAndModesDialog(
        activity: Activity,
        onRequestSmsRole: () -> Unit,
        onRequestDialerRole: () -> Unit
    ) {
        val phoneOk = isDefaultDialerApp(activity)
        val smsOk = isDefaultSmsApp(activity)
        val fsiOk = canUseFullScreenIntent(activity)

        val labels = arrayOf(
            "${if (phoneOk) "✓" else "✗"} Default Phone App (${if (phoneOk) "Active" else "Tap to Activate"})",
            "${if (smsOk) "✓" else "✗"} Default SMS App (${if (smsOk) "Active" else "Tap to Activate"})",
            "${if (fsiOk) "✓" else "✗"} Lock-Screen Incoming Calls (${if (fsiOk) "Allowed" else "Tap to Allow"})",
            "⚙ System Permissions (Autostart, Pop-ups & Default Apps)"
        )

        AlertDialog.Builder(activity)
            .setTitle("Permissions & Modes")
            .setItems(labels) { _, which ->
                when (which) {
                    0 -> if (phoneOk) openSystemDefaultApps(activity) else onRequestDialerRole()
                    1 -> if (smsOk) openSystemDefaultApps(activity) else onRequestSmsRole()
                    2 -> openFullScreenIntentSettings(activity)
                    3 -> showSystemPermissionsSubDialog(activity)
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    // Backwards-compatible alias
    fun showFixParallelModeDialog(
        activity: Activity,
        onRequestSmsRole: () -> Unit,
        onRequestDialerRole: () -> Unit
    ) = showPermissionsAndModesDialog(activity, onRequestSmsRole, onRequestDialerRole)
}
