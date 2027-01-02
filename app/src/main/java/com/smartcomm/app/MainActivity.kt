package com.smartcomm.app

import android.Manifest
import android.accounts.AccountManager
import android.app.Activity
import android.app.AlertDialog
import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import android.provider.Settings
import android.provider.Telephony
import android.telecom.Call
import android.telecom.TelecomManager
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import androidx.activity.OnBackPressedCallback
import android.view.inputmethod.InputMethodManager
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class MainActivity : AppCompatActivity() {

    private enum class ActiveTab { CALLS, MESSAGES, STATUS, GROUPS, SECURITY }
    private enum class CallSubMode { HISTORY, CONTACTS, FAVORITES }

    private sealed class DirectoryRow {
        data class LetterHeader(val letter: String) : DirectoryRow()
        data class ContactItem(val entry: ContactEntry) : DirectoryRow()
    }

    private enum class MsgFilter { ALL, UNREAD, SNOOZED, ARCHIVED }

    private data class ThreadUiModel(
        val thread: ContactThread,
        val alertBadge: String,
        val e2eeOn: Boolean,
        val previewText: String,
        val isEncrypted: Boolean,
        val isUnread: Boolean,
        val unreadCount: Int,
        val snoozeUntilMs: Long
    )

    private var activeTab = ActiveTab.CALLS
    private var callSubMode = CallSubMode.HISTORY
    private var callFilter: Int? = null
    private var msgFilter = MsgFilter.ALL
    private var searchQuery: String = ""
    private var initialIntentHandled = false
    private var dismissedParallelBanner = false

    // Separate fast local pool from HTTP network pool so network calls NEVER stall Calls <-> Chats switching
    private val bgExecutor = Executors.newFixedThreadPool(2)
    private val networkExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val callsRenderGen = AtomicLong(0L)
    private val messagesRenderGen = AtomicLong(0L)
    private val statusRenderGen = AtomicLong(0L)
    private val renderGeneration = AtomicLong(0L)
    private var pendingSearchRunnable: Runnable? = null
    private var lastSearchClearedAtMs: Long = 0L
    private var viewingRemoteProfile: Boolean = false
    private lateinit var llProfileSwitcherBar: LinearLayout
    private lateinit var btnProfileLocal: TextView
    private lateinit var btnProfileRemote: TextView
    private lateinit var btnProfileSyncNow: TextView
    private val remotePollRunnable = object : Runnable {
        override fun run() {
            if (!isFinishing && !isDestroyed && viewingRemoteProfile && LinkedDevicesManager.isLinked(this@MainActivity)) {
                LinkedDevicesManager.refreshDemandLeaseIfNeeded(this@MainActivity)
                LinkedDevicesManager.triggerBackgroundSyncNow(this@MainActivity) { ok, _ ->
                    if (ok && viewingRemoteProfile && !isFinishing && !isDestroyed) {
                        updateProfileSwitcherUi()
                        refreshCurrentTab(forceRebuild = true)
                    }
                }
                mainHandler.postDelayed(this, 5_000L)
            }
        }
    }
    private val searchCooldownResetRunnable = Runnable { updateSearchBackState() }

    // Per-tab dirty flags & rendered keys for microsecond (0 ms) visibility-flip switching
    private var callsDirty = true
    private var messagesDirty = true
    private var statusDirty = true
    private var groupsDirty = true
    private var securityDirty = true
    private var lastCallsRenderedKey = ""
    private var lastMessagesRenderedKey = ""
    private var lastStatusRenderedKey = ""
    private var lastGroupsRenderedKey = ""

    // In-memory hot snapshots for instant sub-millisecond search & back-clear restoration
    @Volatile
    private var cachedChatModels: List<ThreadUiModel>? = null
    @Volatile
    private var cachedCallLogsSnap: List<CallRecord>? = null
    @Volatile
    private var cachedFrequentSnap: List<Pair<String, String>>? = null

    private lateinit var etSearch: EditText
    private lateinit var btnClearSearch: TextView
    private lateinit var searchBackCallback: OnBackPressedCallback
    private lateinit var btnQuickAction: TextView
    private lateinit var hsvFilters: HorizontalScrollView
    private lateinit var llFilterBar: LinearLayout
    private lateinit var hsvFrequent: HorizontalScrollView
    private lateinit var llFrequentContacts: LinearLayout

    // Dedicated persistent per-tab ScrollViews + LinearLayouts (switching tabs = instant visibility flip!)
    private lateinit var tabPagesHost: android.widget.FrameLayout
    private lateinit var svCallsPage: ScrollView
    private lateinit var llCallsList: LinearLayout
    private lateinit var svMessagesPage: ScrollView
    private lateinit var llMessagesList: LinearLayout
    private lateinit var svStatusPage: ScrollView
    private lateinit var llStatusList: LinearLayout
    private lateinit var svGroupsPage: ScrollView
    private lateinit var llGroupsList: LinearLayout
    private lateinit var svSecurityPage: ScrollView
    private lateinit var llSecurityList: LinearLayout
    private lateinit var svMainContent: ScrollView
    private lateinit var llMainList: LinearLayout

    private lateinit var llContactsDirectoryContainer: LinearLayout
    private lateinit var tvContactsCountHeader: TextView
    private lateinit var btnAddNewContactInline: TextView
    private lateinit var lvContactsDirectory: ListView

    private lateinit var llFloatingBottomBar: LinearLayout
    private lateinit var llCallModePill: LinearLayout
    private lateinit var btnModeHistory: ImageView
    private lateinit var btnModeContacts: ImageView
    private lateinit var btnModeFavorites: ImageView
    private lateinit var btnDialpadFab: ImageView

    private lateinit var searchContainer: LinearLayout
    private lateinit var tvHeaderOnlinePill: TextView
    private lateinit var tabCalls: TextView
    private lateinit var tabMessages: TextView
    private lateinit var tabStatus: TextView
    private lateinit var tabGroups: TextView
    private lateinit var tabSecurity: TextView
    private lateinit var indCalls: ActiveTabBlossomUnderlineView
    private lateinit var indMessages: ActiveTabBlossomUnderlineView
    private lateinit var indStatus: ActiveTabBlossomUnderlineView
    private lateinit var indGroups: ActiveTabBlossomUnderlineView
    private lateinit var indSecurity: ActiveTabBlossomUnderlineView
    private lateinit var navCallsIcon: View
    private lateinit var navChatsIcon: View
    private lateinit var navStatusIcon: View
    private lateinit var navGroupsIcon: View
    private lateinit var navSecurityIcon: View
    private lateinit var navCallsLabel: TextView
    private lateinit var navChatsLabel: TextView
    private lateinit var navStatusLabel: TextView
    private lateinit var navGroupsLabel: TextView
    private lateinit var navSecurityLabel: TextView
    private var snowfallView: ChristmasSnowfallView? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (!SecurityVault.isSessionLocked(this)) {
            if (TamperDefenseGuard.enforceOrShowLockScreen(this)) return@registerForActivityResult
            ContactAndCallStore.invalidateCallLogCache()
            ContactAndCallStore.invalidateContactsCache()
            ContactAndCallStore.syncSystemSmsIfNeeded(this)
            refreshCurrentTab()
            promptGmailLinkOnFirstLaunchIfNeeded()
        }
    }

    private val roleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        ContactAndCallStore.syncSystemSmsIfNeeded(this)
        refreshCurrentTab()
    }

    private val gmailAccountLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val accountName = result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)?.trim()
            if (!accountName.isNullOrBlank()) {
                ContactAndCallStore.saveLinkedGmail(this, accountName)
                DirectoryAndAnalyticsSync.scheduleBackgroundSync(this)
        GoogleDriveBackupManager.scheduleAutoBackupIfConfigured(this)
        PrivilegedCallRecorder.scheduleNightlyReview(this)
                Toast.makeText(this, "Linked Gmail: $accountName", Toast.LENGTH_LONG).show()
                refreshCurrentTab()
            }
        }
    }

    private val restoreBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            GoogleDriveBackupManager.restoreFromBackupUri(this, uri) {
                ContactAndCallStore.invalidateCallLogCache()
                refreshCurrentTab()
            }
        }
    }

    private val callRecMicLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            PrivilegedCallRecorder.setAutoRecordEnabled(this, true)
            Toast.makeText(this, "Silent Auto Call Recording active (11:00 PM review scheduled)", Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(this, "Microphone permission is required for call recording", Toast.LENGTH_LONG).show()
        }
        renderSecurityTab()
    }

    private val statusPhotoPicker = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            promptStatusCaptionAndPost(uri, "photo")
        }
    }

    private val statusVideoPicker = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            promptStatusCaptionAndPost(uri, "video")
        }
    }

    private val newMessageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            cachedChatModels = null
            messagesDirty = true
            if (!SecurityVault.isSessionLocked(this@MainActivity)) {
                renderMessagesTab(forceRebuild = true)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecurityVault.applyScreenProtection(this)
        if (TamperDefenseGuard.enforceOrShowLockScreen(this)) return
        buildCherishingBlossomMainUi()
        MessageNotifications.ensureChannels(this)
        ChatBubbleEnhancer.installGlobally(application)
        LinkedDevicesManager.schedulePeriodicSync(this)
        LinkedDevicesManager.ensureLiveRelayIfEnabled(this)
        SmartThemeEngine.applyAppThemeToActivity(this)

        searchBackCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                if (isSearchActive() || etSearch.hasFocus()) {
                    clearSearchAndRestoreNormalView()
                    return
                }
                if (SystemClock.uptimeMillis() - lastSearchClearedAtMs < 450L) {
                    // Swallow any duplicate back event dispatched right after clearing search
                    return
                }
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        }
        onBackPressedDispatcher.addCallback(this, searchBackCallback)

        etSearch.setOnFocusChangeListener { _, _ -> updateSearchBackState() }

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val nextQuery = s?.toString()?.trim().orEmpty()
                val changed = (nextQuery != searchQuery)
                searchQuery = nextQuery
                updateSearchBackState()
                pendingSearchRunnable?.let { mainHandler.removeCallbacks(it) }
        mainHandler.removeCallbacks(searchCooldownResetRunnable)
        mainHandler.removeCallbacks(remotePollRunnable)
                if (!changed) return
                if (nextQuery.isEmpty()) {
                    // Instant 0ms restore when search is cleared
                    refreshCurrentTab(forceRebuild = true)
                } else {
                    val r = Runnable { refreshCurrentTab(forceRebuild = true) }
                    pendingSearchRunnable = r
                    mainHandler.postDelayed(r, 35L)
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        btnQuickAction.setOnClickListener { PassScanQrSheet.show(this) }
        btnDialpadFab.setOnClickListener {
            SmartDialpadSheet.show(this) { refreshCurrentTab() }
        }
        btnAddNewContactInline.setOnClickListener {
            SmartContactEditor.openNewContact(this) { markAllTabsDirty(); refreshCurrentTab(forceRebuild = true) }
        }

        btnModeHistory.setOnClickListener {
            callSubMode = CallSubMode.HISTORY
            renderCallsTab()
        }
        btnModeContacts.setOnClickListener {
            callSubMode = CallSubMode.CONTACTS
            renderCallsTab()
        }
        btnModeFavorites.setOnClickListener {
            callSubMode = CallSubMode.FAVORITES
            renderCallsTab()
        }

        tabCalls.setOnClickListener { switchTab(ActiveTab.CALLS) }
        tabMessages.setOnClickListener { switchTab(ActiveTab.MESSAGES) }
        tabStatus.setOnClickListener { switchTab(ActiveTab.STATUS) }
        tabGroups.setOnClickListener { switchTab(ActiveTab.GROUPS) }
        tabSecurity.setOnClickListener { switchTab(ActiveTab.SECURITY) }

        // Initialize Cherishing Blossom top underline, snow-capped bottom nav icons & Calls-only dialpad on frame 1
        switchTab(ActiveTab.CALLS)

        requestRequiredPermissions()
        scheduleMonthlyGroupsWorker()
        TamperDefenseGuard.runSilentStartupCheck(this)
        DirectoryAndAnalyticsSync.scheduleBackgroundSync(this)
        GoogleDriveBackupManager.scheduleAutoBackupIfConfigured(this)

        if (SecurityVault.isSessionLocked(this)) {
            findViewById<View>(android.R.id.content).visibility = View.INVISIBLE
        }
    }

    override fun onDestroy() {
        pendingSearchRunnable?.let { mainHandler.removeCallbacks(it) }
        try { bgExecutor.shutdownNow() } catch (_: Exception) {}
        try { networkExecutor.shutdownNow() } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!SecurityVault.isSessionLocked(this)) {
            handleExternalIntent(intent)
        }
    }

    override fun onResume() {
        super.onResume()
        SmartThemeEngine.applyAppThemeToActivity(this)
        SecurityVault.applyScreenProtection(this)
        val ringingCall = SmartInCallService.getPrimaryCall()
        if (ringingCall != null && SmartInCallService.getCallState(ringingCall) == Call.STATE_RINGING) {
            try {
                startActivity(
                    Intent(this, InCallActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    }
                )
                return
            } catch (_: Exception) {
            }
        }
        ContextCompat.registerReceiver(
            this,
            newMessageReceiver,
            IntentFilter("com.smartcomm.app.NEW_MESSAGE"),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        SecurityVault.enforceLockIfNeeded(this, findViewById(android.R.id.content)) {
            if (TamperDefenseGuard.enforceOrShowLockScreen(this)) return@enforceLockIfNeeded
            ContactAndCallStore.invalidateCallLogCache()
            ContactAndCallStore.syncSystemSmsIfNeeded(this)
            markAllTabsDirty()
            if (!initialIntentHandled) {
                initialIntentHandled = true
                handleExternalIntent(intent)
            }
            updateSearchBackState()
            updateProfileSwitcherUi()
            if (viewingRemoteProfile && LinkedDevicesManager.isLinked(this)) {
                LinkedDevicesManager.setOnDemandViewingActive(this, true)
                mainHandler.removeCallbacks(remotePollRunnable)
                mainHandler.post(remotePollRunnable)
            }
            refreshCurrentTab(forceRebuild = true)
            prewarmAdjacentTabInBackground()
            ForceUpdater.maybeCheckForBannerUpdateAsync(this) { banner ->
                if (banner != null && activeTab == ActiveTab.SECURITY && !isFinishing && !isDestroyed) {
                    runOnUiThread { renderSecurityTab() }
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        mainHandler.removeCallbacks(remotePollRunnable)
        if (viewingRemoteProfile) {
            LinkedDevicesManager.setOnDemandViewingActive(this, false)
        }
        try {
            unregisterReceiver(newMessageReceiver)
        } catch (_: Exception) {
        }
    }

    private fun promptGmailLinkOnFirstLaunchIfNeeded() {
        if (ContactAndCallStore.hasPromptedGmailSetup(this)) return
        if (ContactAndCallStore.getLinkedGmail(this).isNotBlank()) return
        if (isFinishing) return

        ContactAndCallStore.markGmailPrompted(this)
        AlertDialog.Builder(this)
            .setTitle("Link Your Gmail Account")
            .setMessage(
                "Choose your Gmail account so SmartComm can show your online synced Google Contacts and automatically save every new contact to that email."
            )
            .setPositiveButton("Select Gmail") { _, _ -> launchGmailAccountPicker() }
            .setNegativeButton("Later", null)
            .show()
    }

    private fun launchGmailAccountPicker() {
        try {
            val intent = AccountManager.newChooseAccountIntent(
                null,
                null,
                arrayOf("com.google"),
                "Choose your Gmail account for SmartComm contacts",
                null,
                null,
                null
            )
            gmailAccountLauncher.launch(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "No Google Account picker found on this device", Toast.LENGTH_LONG).show()
        }
    }

    private fun handleExternalIntent(inIntent: Intent?) {
        val action = inIntent?.action ?: return
        when (action) {
            Intent.ACTION_SENDTO, Intent.ACTION_SEND -> {
                val target = inIntent.data?.schemeSpecificPart?.trim().orEmpty()
                if (target.isNotBlank()) {
                    openChat(target, ContactAndCallStore.resolveContactName(this, target))
                }
            }
            Intent.ACTION_DIAL, Intent.ACTION_VIEW -> {
                if (inIntent.data?.scheme == "tel" || action == Intent.ACTION_DIAL) {
                    val num = inIntent.data?.schemeSpecificPart?.trim().orEmpty()
                    switchTab(ActiveTab.CALLS)
                    SmartDialpadSheet.show(this, num) { refreshCurrentTab() }
                }
            }
        }
    }

    private fun requestRequiredPermissions() {
        val perms = mutableListOf(
            Manifest.permission.SEND_SMS,
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_SMS,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.WRITE_CONTACTS,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.WRITE_CALL_LOG,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_PHONE_NUMBERS,
            Manifest.permission.CALL_PHONE
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permissionLauncher.launch(perms.toTypedArray())
    }

    private fun updateHeaderOnlineBadge() {
        val online = MediaRelayHelper.isDataAvailable(this)
        tvHeaderOnlinePill.text = if (online) "● Online" else "○ Offline"
        tvHeaderOnlinePill.setTextColor(Color.parseColor(if (online) "#6EE7B7" else "#FCA5A5"))
        tvHeaderOnlinePill.background = UiHelpers.makeRoundedDrawable(
            this,
            Color.parseColor(if (online) "#0D2B22" else "#2E151B"),
            16,
            Color.parseColor(if (online) "#10B981" else "#DC2626")
        )
    }

    private fun switchTab(tab: ActiveTab) {
        val tabChanged = (activeTab != tab)
        activeTab = tab
        if (tabChanged && isSearchActive()) {
            searchQuery = ""
            if (::etSearch.isInitialized && etSearch.text?.isNotEmpty() == true) etSearch.setText("")
            etSearch.clearFocus()
            updateSearchBackState()
        }
        updateHeaderOnlineBadge()
        val activeColor = Color.parseColor(ChristmasTheme.BLOSSOM_WARM)
        val inactiveColor = Color.parseColor("#8B9BB4")

        tabCalls.setTextColor(if (tab == ActiveTab.CALLS) activeColor else inactiveColor)
        tabMessages.setTextColor(if (tab == ActiveTab.MESSAGES) activeColor else inactiveColor)
        tabStatus.setTextColor(if (tab == ActiveTab.STATUS) activeColor else inactiveColor)
        tabGroups.setTextColor(if (tab == ActiveTab.GROUPS) activeColor else inactiveColor)
        tabSecurity.setTextColor(if (tab == ActiveTab.SECURITY) activeColor else inactiveColor)

        indCalls.isActiveTab = (tab == ActiveTab.CALLS)
        indMessages.isActiveTab = (tab == ActiveTab.MESSAGES)
        indStatus.isActiveTab = (tab == ActiveTab.STATUS)
        indGroups.isActiveTab = (tab == ActiveTab.GROUPS)
        indSecurity.isActiveTab = (tab == ActiveTab.SECURITY)

        fun styleBottomNav(iconView: View, labelView: TextView, iconType: BlossomIconType, selected: Boolean) {
            val tint = if (selected) Color.parseColor(ChristmasTheme.BLOSSOM_PINK) else Color.parseColor("#94A3B8")
            iconView.background = BlossomIconDrawable(this, iconType, tint, activeBlossomAccent = selected)
            labelView.setTextColor(if (selected) Color.WHITE else Color.parseColor("#94A3B8"))
            labelView.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
        }
        styleBottomNav(navCallsIcon, navCallsLabel, BlossomIconType.CALLS, tab == ActiveTab.CALLS)
        styleBottomNav(navChatsIcon, navChatsLabel, BlossomIconType.CHATS, tab == ActiveTab.MESSAGES)
        styleBottomNav(navStatusIcon, navStatusLabel, BlossomIconType.STATUS, tab == ActiveTab.STATUS)
        styleBottomNav(navGroupsIcon, navGroupsLabel, BlossomIconType.GROUPS, tab == ActiveTab.GROUPS)
        styleBottomNav(navSecurityIcon, navSecurityLabel, BlossomIconType.SECURITY, tab == ActiveTab.SECURITY)

        // Search bar ONLY on Calls, Chats, Status, and Groups — REMOVED on Security!
        searchContainer.visibility = if (tab == ActiveTab.SECURITY) View.GONE else View.VISIBLE
        etSearch.hint = when (tab) {
            ActiveTab.CALLS -> "Search calls & contacts..."
            ActiveTab.MESSAGES -> "Search chats & messages..."
            ActiveTab.STATUS -> "Search statuses..."
            ActiveTab.GROUPS -> "Search offline SMS groups..."
            ActiveTab.SECURITY -> ""
        }

        // Dialpad FAB ONLY on Calls tab (never on Chats or any other tab!)
        llFloatingBottomBar.visibility = if (tab == ActiveTab.CALLS) View.VISIBLE else View.GONE
        llCallModePill.visibility = if (tab == ActiveTab.CALLS) View.VISIBLE else View.GONE
        btnDialpadFab.visibility = if (tab == ActiveTab.CALLS) View.VISIBLE else View.GONE

        // Microsecond visibility flip between persistent per-tab ScrollViews (preserves scroll position & 0ms switch!)
        svCallsPage.visibility = if (tab == ActiveTab.CALLS && callSubMode == CallSubMode.HISTORY) View.VISIBLE else View.GONE
        svMessagesPage.visibility = if (tab == ActiveTab.MESSAGES) View.VISIBLE else View.GONE
        svStatusPage.visibility = if (tab == ActiveTab.STATUS) View.VISIBLE else View.GONE
        svGroupsPage.visibility = if (tab == ActiveTab.GROUPS) View.VISIBLE else View.GONE
        svSecurityPage.visibility = if (tab == ActiveTab.SECURITY) View.VISIBLE else View.GONE

        svMainContent = when (tab) {
            ActiveTab.CALLS -> svCallsPage
            ActiveTab.MESSAGES -> svMessagesPage
            ActiveTab.STATUS -> svStatusPage
            ActiveTab.GROUPS -> svGroupsPage
            ActiveTab.SECURITY -> svSecurityPage
        }
        llMainList = when (tab) {
            ActiveTab.CALLS -> llCallsList
            ActiveTab.MESSAGES -> llMessagesList
            ActiveTab.STATUS -> llStatusList
            ActiveTab.GROUPS -> llGroupsList
            ActiveTab.SECURITY -> llSecurityList
        }

        if (tab == ActiveTab.CALLS) {
            val isDir = (callSubMode == CallSubMode.CONTACTS || callSubMode == CallSubMode.FAVORITES)
            hsvFilters.visibility = if (isDir) View.GONE else View.VISIBLE
            hsvFrequent.visibility = if (isDir || llFrequentContacts.childCount == 0) View.GONE else View.VISIBLE
            llContactsDirectoryContainer.visibility = if (isDir) View.VISIBLE else View.GONE
            tabPagesHost.visibility = if (isDir) View.GONE else View.VISIBLE
        } else {
            hsvFilters.visibility = View.GONE
            hsvFrequent.visibility = View.GONE
            llContactsDirectoryContainer.visibility = View.GONE
            tabPagesHost.visibility = View.VISIBLE
        }

        // Only rebuild if this tab's data or search query actually changed
        refreshCurrentTab(forceRebuild = false)
    }

    private fun isSearchActive(): Boolean =
        searchQuery.isNotEmpty() || (::etSearch.isInitialized && etSearch.text?.isNotEmpty() == true)

    private fun updateSearchBackState() {
        val hasText = isSearchActive()
        val inCooldown = (SystemClock.uptimeMillis() - lastSearchClearedAtMs) < 450L
        if (::btnClearSearch.isInitialized) {
            btnClearSearch.visibility = if (hasText) View.VISIBLE else View.GONE
        }
        if (::searchBackCallback.isInitialized) {
            searchBackCallback.isEnabled = hasText || (::etSearch.isInitialized && etSearch.hasFocus()) || inCooldown
        }
    }

    private fun clearSearchAndRestoreNormalView() {
        pendingSearchRunnable?.let { mainHandler.removeCallbacks(it) }
        mainHandler.removeCallbacks(searchCooldownResetRunnable)
        val hadQuery = isSearchActive()
        lastSearchClearedAtMs = SystemClock.uptimeMillis()
        searchQuery = ""
        if (::etSearch.isInitialized && etSearch.text?.isNotEmpty() == true) {
            etSearch.setText("")
        }
        if (::etSearch.isInitialized) {
            etSearch.clearFocus()
            try {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.hideSoftInputFromWindow(etSearch.windowToken, 0)
            } catch (_: Exception) {
            }
        }
        updateSearchBackState()
        mainHandler.postDelayed(searchCooldownResetRunnable, 460L)
        if (hadQuery) {
            refreshCurrentTab(forceRebuild = true)
            try {
                svMainContent.scrollTo(0, 0)
            } catch (_: Exception) {
            }
        }
    }

    private fun markAllTabsDirty() {
        callsDirty = true
        messagesDirty = true
        statusDirty = true
        groupsDirty = true
        securityDirty = true
        cachedChatModels = null
        cachedCallLogsSnap = null
    }

    private fun prewarmAdjacentTabInBackground() {
        // Quietly pre-warm contacts + Chats page in RAM while user is on Calls so switching to Chats is 0ms!
        bgExecutor.execute {
            ContactAndCallStore.prewarmContactNameCache(applicationContext)
            MessageStore.getArchivedMessages(applicationContext)
            if (activeTab != ActiveTab.MESSAGES && (messagesDirty || llMessagesList.childCount == 0)) {
                val prebuilt = buildChatThreadModelsSync()
                cachedChatModels = prebuilt
                mainHandler.post {
                    if (!isFinishing && !isDestroyed && (messagesDirty || llMessagesList.childCount == 0)) {
                        renderMessagesFromModels(prebuilt, searchQuery, msgFilter)
                    }
                }
            }
            if (activeTab != ActiveTab.CALLS && (callsDirty || llCallsList.childCount == 0)) {
                val allLogs = ContactAndCallStore.getCallLogs(applicationContext, null)
                val freq = ContactAndCallStore.getFrequentContactsFromLogs(allLogs, 8)
                cachedCallLogsSnap = allLogs
                cachedFrequentSnap = freq
                mainHandler.post {
                    if (!isFinishing && !isDestroyed && (callsDirty || llCallsList.childCount == 0)) {
                        populateCallsUi(allLogs, freq, emptyList(), searchQuery, callFilter, "$callFilter|$searchQuery|$dismissedParallelBanner")
                    }
                }
            }
        }
    }

    private fun refreshCurrentTab(forceRebuild: Boolean = true) {
        when (activeTab) {
            ActiveTab.CALLS -> renderCallsTab(forceRebuild)
            ActiveTab.MESSAGES -> renderMessagesTab(forceRebuild)
            ActiveTab.STATUS -> renderStatusTab(forceRebuild)
            ActiveTab.GROUPS -> renderGroupsTab(forceRebuild)
            ActiveTab.SECURITY -> renderSecurityTab(forceRebuild)
        }
    }

    private fun updateCallModePillHighlight() {
        fun styleBtn(btn: ImageView, active: Boolean) {
            btn.background = if (active) {
                UiHelpers.makeRoundedDrawable(this, Color.parseColor("#2B3548"), 21)
            } else {
                null
            }
            btn.setColorFilter(if (active) Color.WHITE else Color.parseColor("#8A94A6"))
        }
        styleBtn(btnModeHistory, callSubMode == CallSubMode.HISTORY)
        styleBtn(btnModeContacts, callSubMode == CallSubMode.CONTACTS)
        styleBtn(btnModeFavorites, callSubMode == CallSubMode.FAVORITES)
    }

    private fun renderCallsTab(forceRebuild: Boolean = true) {
        if (viewingRemoteProfile && LinkedDevicesManager.isLinked(this)) {
            hsvFilters.visibility = View.GONE
            hsvFrequent.visibility = View.GONE
            llContactsDirectoryContainer.visibility = View.GONE
            tabPagesHost.visibility = View.VISIBLE
            svCallsPage.visibility = View.VISIBLE
            renderRemoteCallsProfile()
            return
        }
        updateCallModePillHighlight()

        if (callSubMode == CallSubMode.CONTACTS || callSubMode == CallSubMode.FAVORITES) {
            hsvFilters.visibility = View.GONE
            hsvFrequent.visibility = View.GONE
            tabPagesHost.visibility = View.GONE
            llContactsDirectoryContainer.visibility = View.VISIBLE
            renderFullContactsDirectory(favoritesOnly = (callSubMode == CallSubMode.FAVORITES))
            return
        }

        llContactsDirectoryContainer.visibility = View.GONE
        tabPagesHost.visibility = View.VISIBLE
        svCallsPage.visibility = View.VISIBLE
        hsvFilters.visibility = View.VISIBLE

        val renderKey = "$callFilter|$searchQuery|$dismissedParallelBanner"
        if (!forceRebuild && !callsDirty && lastCallsRenderedKey == renderKey && llCallsList.childCount > 0) {
            hsvFrequent.visibility = if (llFrequentContacts.childCount > 0) View.VISIBLE else View.GONE
            return
        }

        renderCallFilters()
        val gen = callsRenderGen.incrementAndGet()
        val querySnap = searchQuery
        val filterSnap = callFilter

        // Instant synchronous RAM path when logs are already loaded & search is cleared!
        val fastLogs = cachedCallLogsSnap
        val fastFreq = cachedFrequentSnap
        if (!callsDirty && fastLogs != null && fastFreq != null && querySnap.isBlank()) {
            populateCallsUi(fastLogs, fastFreq, emptyList(), querySnap, filterSnap, renderKey)
            return
        }

        bgExecutor.execute {
            val allLogsUnfiltered = if (!callsDirty && fastLogs != null) {
                fastLogs
            } else {
                ContactAndCallStore.getCallLogs(applicationContext, null).also {
                    cachedCallLogsSnap = it
                    cachedFrequentSnap = ContactAndCallStore.getFrequentContactsFromLogs(it, 8)
                }
            }
            val freq = cachedFrequentSnap ?: ContactAndCallStore.getFrequentContactsFromLogs(allLogsUnfiltered, 8)
            val matchedContacts = if (querySnap.isNotBlank()) {
                ContactAndCallStore.getAllContacts(applicationContext, querySnap).take(8)
            } else {
                emptyList()
            }

            mainHandler.post {
                if (isFinishing || isDestroyed || callsRenderGen.get() != gen) {
                    return@post
                }
                populateCallsUi(allLogsUnfiltered, freq, matchedContacts, querySnap, filterSnap, renderKey)
            }
        }
    }

    private fun populateCallsUi(
        allLogsUnfiltered: List<CallRecord>,
        freq: List<Pair<String, String>>,
        matchedContacts: List<ContactEntry>,
        querySnap: String,
        filterSnap: Int?,
        renderKey: String
    ) {
        val typeFiltered = if (filterSnap == null) {
            allLogsUnfiltered
        } else {
            allLogsUnfiltered.filter { it.type == filterSnap }
        }
        val filtered = if (querySnap.isBlank()) {
            typeFiltered.take(80)
        } else {
            typeFiltered.filter {
                it.name.contains(querySnap, ignoreCase = true) ||
                    it.number.contains(querySnap, ignoreCase = true)
            }.take(80)
        }

        callsDirty = false
        lastCallsRenderedKey = renderKey
        if (activeTab == ActiveTab.CALLS && callSubMode == CallSubMode.HISTORY) {
            renderFrequentContacts(freq)
        }
        llCallsList.removeAllViews()
        addParallelModeBannerIfNeeded(llCallsList)
        addPastedNumberQuickActionCardIfApplicable(llCallsList, querySnap)

        if (matchedContacts.isNotEmpty()) {
            val tvHeader = TextView(this).apply {
                text = "Matching Contacts"
                setTextColor(Color.parseColor("#4FC3F7"))
                textSize = 13f
                setPadding(0, UiHelpers.dp(this@MainActivity, 6), 0, UiHelpers.dp(this@MainActivity, 8))
            }
            llCallsList.addView(tvHeader)
            for (entry in matchedContacts) {
                llCallsList.addView(createContactRowView(entry))
            }
        }

        if (filtered.isEmpty()) {
            if (querySnap.isBlank()) {
                addEmptyMessage(
                    "No call history shown yet.\nTap the Contacts icon below to browse your full contact list.",
                    llCallsList
                )
            } else if (matchedContacts.isEmpty()) {
                addEmptyMessage("No calls or contacts match \"$querySnap\".", llCallsList)
            }
            return
        }

        var currentHeader = ""
                for (rec in filtered) {
                    val header = UiHelpers.dayGroupHeader(rec.date)
                    if (header != currentHeader) {
                        currentHeader = header
                        val tvHeader = TextView(this).apply {
                            text = header
                            setTextColor(Color.parseColor("#8A94A6"))
                            textSize = 13f
                            setPadding(0, UiHelpers.dp(this@MainActivity, 12), 0, UiHelpers.dp(this@MainActivity, 8))
                        }
                        llCallsList.addView(tvHeader)
                    }

                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        val vPad = UiHelpers.dp(this@MainActivity, 10)
                        setPadding(0, vPad, 0, vPad)
                        setOnClickListener { openCallerProfile(rec.number, rec.name) }
                    }

                    val avatar = TextView(this).apply {
                        text = UiHelpers.initialFor(rec.name)
                        setTextColor(Color.WHITE)
                        textSize = 18f
                        gravity = Gravity.CENTER
                        background = UiHelpers.makeCircleDrawable(UiHelpers.avatarColorFor(rec.name))
                        layoutParams = LinearLayout.LayoutParams(
                            UiHelpers.dp(this@MainActivity, 46),
                            UiHelpers.dp(this@MainActivity, 46)
                        )
                    }

                    val info = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginStart = UiHelpers.dp(this@MainActivity, 12)
                            marginEnd = UiHelpers.dp(this@MainActivity, 8)
                        }
                    }

                    val tvName = TextView(this).apply {
                        text = rec.name
                        setTextColor(Color.WHITE)
                        textSize = 15f
                        isSingleLine = true
                    }

                    val (arrow, arrowColor) = when (rec.type) {
                        CallLog.Calls.OUTGOING_TYPE -> Pair("↗", Color.parseColor("#4FC3F7"))
                        CallLog.Calls.INCOMING_TYPE -> Pair("↙", Color.parseColor("#4CAF50"))
                        CallLog.Calls.MISSED_TYPE -> Pair("↙", Color.parseColor("#EF5350"))
                        else -> Pair("•", Color.parseColor("#FFA726"))
                    }
                    val durText = if (rec.type == CallLog.Calls.MISSED_TYPE) {
                        "Missed"
                    } else {
                        UiHelpers.formatDuration(rec.durationSec)
                    }
                    val timeText = UiHelpers.formatTimeShort(rec.date)
                    val tvSub = TextView(this).apply {
                        text = if (durText.isNotBlank()) "$arrow  $timeText  •  $durText" else "$arrow  $timeText"
                        setTextColor(arrowColor)
                        textSize = 12f
                    }

                    info.addView(tvName)
                    info.addView(tvSub)

                    val btnCallRow = TextView(this).apply {
                        text = "Call"
                        setTextColor(Color.WHITE)
                        textSize = 12f
                        gravity = Gravity.CENTER
                        background = UiHelpers.makeRoundedDrawable(
                            this@MainActivity,
                            Color.parseColor("#1A2230"),
                            16,
                            Color.parseColor("#2A3548")
                        )
                        setPadding(
                            UiHelpers.dp(this@MainActivity, 12),
                            UiHelpers.dp(this@MainActivity, 7),
                            UiHelpers.dp(this@MainActivity, 12),
                            UiHelpers.dp(this@MainActivity, 7)
                        )
                        setOnClickListener { SmartSimCallPicker.placeCallSmart(this@MainActivity, rec.number, rec.name) }
                        setOnLongClickListener { SmartSimCallPicker.placeCallSmart(this@MainActivity, rec.number, rec.name, forcePicker = true); true }
                    }

                    row.addView(avatar)
                    row.addView(info)
                    row.addView(btnCallRow)
                    llCallsList.addView(row)
                }
    }

    private fun renderFullContactsDirectory(favoritesOnly: Boolean) {
        val gen = renderGeneration.incrementAndGet()
        val querySnap = searchQuery

        bgExecutor.execute {
            val contacts = ContactAndCallStore.getAllContacts(
                applicationContext,
                querySnap,
                starredOnly = favoritesOnly
            )
            val gmail = ContactAndCallStore.getLinkedGmail(applicationContext)

            val rows = mutableListOf<DirectoryRow>()
            var lastLetter = ""
            for (entry in contacts) {
                val firstChar = entry.name.trim().firstOrNull()?.uppercaseChar()
                val letter = if (firstChar != null && firstChar.isLetter()) firstChar.toString() else "#"
                if (letter != lastLetter) {
                    lastLetter = letter
                    rows.add(DirectoryRow.LetterHeader(letter))
                }
                rows.add(DirectoryRow.ContactItem(entry))
            }

            mainHandler.post {
                if (isFinishing || isDestroyed || renderGeneration.get() != gen || activeTab != ActiveTab.CALLS) {
                    return@post
                }

                tvContactsCountHeader.text = when {
                    favoritesOnly -> "Favorite Contacts (${contacts.size})"
                    gmail.isNotBlank() -> "All Contacts (${contacts.size}) • $gmail"
                    else -> "All Contacts (${contacts.size})"
                }

                if (rows.isEmpty()) {
                    lvContactsDirectory.adapter = object : BaseAdapter() {
                        override fun getCount(): Int = 1
                        override fun getItem(position: Int): Any = ""
                        override fun getItemId(position: Int): Long = 0L
                        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                            return TextView(this@MainActivity).apply {
                                text = if (favoritesOnly) {
                                    "No starred favorite contacts yet.\nStar a contact in Google Contacts or tap the middle Contacts icon to view all contacts."
                                } else {
                                    "No contacts found.\nTap '+ New Contact' above to save one directly to your Gmail."
                                }
                                setTextColor(Color.parseColor("#8A94A6"))
                                textSize = 14f
                                gravity = Gravity.CENTER
                                setPadding(
                                    UiHelpers.dp(this@MainActivity, 20),
                                    UiHelpers.dp(this@MainActivity, 44),
                                    UiHelpers.dp(this@MainActivity, 20),
                                    0
                                )
                            }
                        }
                    }
                    return@post
                }

                lvContactsDirectory.adapter = object : BaseAdapter() {
                    override fun getCount(): Int = rows.size
                    override fun getItem(position: Int): DirectoryRow = rows[position]
                    override fun getItemId(position: Int): Long = position.toLong()
                    override fun getViewTypeCount(): Int = 2
                    override fun getItemViewType(position: Int): Int =
                        if (rows[position] is DirectoryRow.LetterHeader) 0 else 1

                    override fun isEnabled(position: Int): Boolean = rows[position] is DirectoryRow.ContactItem

                    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                        return when (val item = rows[position]) {
                            is DirectoryRow.LetterHeader -> {
                                val tv = (convertView as? TextView) ?: TextView(this@MainActivity).apply {
                                    setTextColor(Color.parseColor("#4FC3F7"))
                                    textSize = 13f
                                    setPadding(
                                        UiHelpers.dp(this@MainActivity, 4),
                                        UiHelpers.dp(this@MainActivity, 12),
                                        0,
                                        UiHelpers.dp(this@MainActivity, 4)
                                    )
                                }
                                tv.text = item.letter
                                tv
                            }
                            is DirectoryRow.ContactItem -> createContactRowView(item.entry)
                        }
                    }
                }
            }
        }
    }

    private fun createContactRowView(entry: ContactEntry): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val vPad = UiHelpers.dp(this@MainActivity, 10)
            setPadding(0, vPad, 0, vPad)
            setOnClickListener { openCallerProfile(entry.number, entry.name) }
        }

        val avatar = TextView(this).apply {
            text = UiHelpers.initialFor(entry.name)
            setTextColor(Color.WHITE)
            textSize = 18f
            gravity = Gravity.CENTER
            background = UiHelpers.makeCircleDrawable(UiHelpers.avatarColorFor(entry.name))
            layoutParams = LinearLayout.LayoutParams(
                UiHelpers.dp(this@MainActivity, 44),
                UiHelpers.dp(this@MainActivity, 44)
            )
        }

        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = UiHelpers.dp(this@MainActivity, 12)
                marginEnd = UiHelpers.dp(this@MainActivity, 8)
            }
        }

        val tvName = TextView(this).apply {
            text = if (entry.isStarred) "${entry.name} ★" else entry.name
            setTextColor(Color.WHITE)
            textSize = 15f
            isSingleLine = true
        }
        val tvSub = TextView(this).apply {
            text = entry.number
            setTextColor(Color.parseColor("#8A94A6"))
            textSize = 12f
            isSingleLine = true
        }
        info.addView(tvName)
        info.addView(tvSub)

        val btnMsg = TextView(this).apply {
            text = "Msg"
            setTextColor(Color.parseColor("#90CAF9"))
            textSize = 12f
            gravity = Gravity.CENTER
            background = UiHelpers.makeRoundedDrawable(
                this@MainActivity,
                Color.parseColor("#142236"),
                16,
                Color.parseColor("#243A59")
            )
            setPadding(
                UiHelpers.dp(this@MainActivity, 11),
                UiHelpers.dp(this@MainActivity, 7),
                UiHelpers.dp(this@MainActivity, 11),
                UiHelpers.dp(this@MainActivity, 7)
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = UiHelpers.dp(this@MainActivity, 6)
            }
            setOnClickListener { openChat(entry.number, entry.name) }
        }

        val btnCall = TextView(this).apply {
            text = "Call"
            setTextColor(Color.WHITE)
            textSize = 12f
            gravity = Gravity.CENTER
            background = UiHelpers.makeRoundedDrawable(
                this@MainActivity,
                Color.parseColor("#1A2230"),
                16,
                Color.parseColor("#2A3548")
            )
            setPadding(
                UiHelpers.dp(this@MainActivity, 12),
                UiHelpers.dp(this@MainActivity, 7),
                UiHelpers.dp(this@MainActivity, 12),
                UiHelpers.dp(this@MainActivity, 7)
            )
            setOnClickListener { SmartSimCallPicker.placeCallSmart(this@MainActivity, entry.number, entry.name) }
            setOnLongClickListener { SmartSimCallPicker.placeCallSmart(this@MainActivity, entry.number, entry.name, forcePicker = true); true }
        }

        row.addView(avatar)
        row.addView(info)
        row.addView(btnMsg)
        row.addView(btnCall)
        return row
    }

    private fun renderCallFilters() {
        llFilterBar.removeAllViews()
        val pills = listOf(
            Pair("All", null),
            Pair("Missed", CallLog.Calls.MISSED_TYPE),
            Pair("Incoming", CallLog.Calls.INCOMING_TYPE),
            Pair("Outgoing", CallLog.Calls.OUTGOING_TYPE)
        )
        for ((label, filterVal) in pills) {
            val selected = (callFilter == filterVal)
            val pill = TextView(this).apply {
                text = label
                textSize = 13f
                setTextColor(if (selected) Color.WHITE else Color.parseColor("#C5CEDB"))
                background = UiHelpers.makeRoundedDrawable(
                    this@MainActivity,
                    if (selected) Color.parseColor("#0284C7") else Color.parseColor(ChristmasTheme.CARD_DARK),
                    20
                )
                setPadding(
                    UiHelpers.dp(this@MainActivity, 16),
                    UiHelpers.dp(this@MainActivity, 8),
                    UiHelpers.dp(this@MainActivity, 16),
                    UiHelpers.dp(this@MainActivity, 8)
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = UiHelpers.dp(this@MainActivity, 8)
                }
                setOnClickListener {
                    callFilter = filterVal
                    renderCallsTab()
                }
            }
            llFilterBar.addView(pill)
        }
    }

    private fun renderFrequentContacts(freq: List<Pair<String, String>>) {
        llFrequentContacts.removeAllViews()
        if (freq.isEmpty()) {
            hsvFrequent.visibility = View.GONE
            return
        }
        hsvFrequent.visibility = View.VISIBLE
        val festiveRings = intArrayOf(
            Color.parseColor(ChristmasTheme.HOLLY_EMERALD),
            Color.parseColor(ChristmasTheme.WARM_GOLD),
            Color.parseColor(ChristmasTheme.ICE_CYAN)
        )
        for ((idx, pair) in freq.withIndex()) {
            val (name, number) = pair
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    UiHelpers.dp(this@MainActivity, 76),
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = UiHelpers.dp(this@MainActivity, 6)
                }
                setOnClickListener { openCallerProfile(number, name) }
            }

            val circle = TextView(this).apply {
                text = UiHelpers.initialFor(name)
                setTextColor(Color.WHITE)
                textSize = 24f
                gravity = Gravity.CENTER
                background = BlossomRingDrawable(this@MainActivity, UiHelpers.avatarColorFor(name), ringWidthDp = 2.8f, showBlossomBadge = false, ringAccentColor = festiveRings[idx % festiveRings.size])
                layoutParams = LinearLayout.LayoutParams(
                    UiHelpers.dp(this@MainActivity, 60),
                    UiHelpers.dp(this@MainActivity, 60)
                )
            }

            val tvName = TextView(this).apply {
                text = name.split(" ").firstOrNull() ?: name
                setTextColor(Color.WHITE)
                textSize = 12f
                isSingleLine = true
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = UiHelpers.dp(this@MainActivity, 6)
                }
            }

            val tvLabel = TextView(this).apply {
                text = "Mobile"
                setTextColor(Color.parseColor("#8A94A6"))
                textSize = 10f
                gravity = Gravity.CENTER
            }

            item.addView(circle)
            item.addView(tvName)
            item.addView(tvLabel)
            llFrequentContacts.addView(item)
        }
    }

    private fun formatThreadPreview(rawDisplayText: String): String {
        val media = MediaRelayHelper.parsePayload(rawDisplayText) ?: return rawDisplayText
        val tag = when (media.type) {
            "photo" -> "🖼 Photo"
            "video" -> "🎬 Video"
            "audio" -> "🎵 Audio"
            else -> "📄 ${media.fileName}"
        }
        return if (media.caption.isBlank()) tag else "$tag • ${media.caption}"
    }

    private fun formatSnoozeLabel(untilMs: Long): String {
        val calNow = Calendar.getInstance()
        val calTarget = Calendar.getInstance().apply { timeInMillis = untilMs }
        val sameDay = calNow.get(Calendar.YEAR) == calTarget.get(Calendar.YEAR) &&
            calNow.get(Calendar.DAY_OF_YEAR) == calTarget.get(Calendar.DAY_OF_YEAR)
        val fmt = if (sameDay) {
            SimpleDateFormat("HH:mm", Locale.getDefault())
        } else {
            SimpleDateFormat("dd MMM HH:mm", Locale.getDefault())
        }
        return "⏰ Snoozed until ${fmt.format(Date(untilMs))}"
    }

    private fun buildChatThreadModelsSync(): List<ThreadUiModel> {
        val allThreads = MessageStore.getThreads(applicationContext)
        val allModels = ArrayList<ThreadUiModel>(allThreads.size)
        for (thread in allThreads) {
            val previewResolved = SmsCrypto.resolveForDisplay(
                applicationContext,
                thread.displayNumber,
                thread.lastMessage.body
            )
            val friendlyPreview = formatThreadPreview(previewResolved.displayText)
            val alertMode = MessageNotifications.getAlertMode(applicationContext, thread.displayNumber)
            val badge = MessageNotifications.alertBadge(alertMode)
            val e2eeOn = SmsCrypto.isE2eeEnabled(applicationContext, thread.displayNumber)
            val isUnread = MessageStore.isThreadUnread(applicationContext, thread)
            val unreadCount = if (isUnread) MessageStore.getUnreadIncomingCount(applicationContext, thread) else 0
            val snoozeUntil = MessageStore.getSnoozeUntil(applicationContext, thread.displayNumber)
            val previewText = if (previewResolved.isEncrypted && previewResolved.decryptedOk) {
                "🔒 $friendlyPreview"
            } else {
                friendlyPreview
            }
            allModels.add(
                ThreadUiModel(
                    thread = thread,
                    alertBadge = badge,
                    e2eeOn = e2eeOn,
                    previewText = previewText,
                    isEncrypted = previewResolved.isEncrypted,
                    isUnread = isUnread,
                    unreadCount = unreadCount,
                    snoozeUntilMs = snoozeUntil
                )
            )
        }
        return allModels
    }

    private fun renderMessagesTab(forceRebuild: Boolean = true) {
        if (viewingRemoteProfile && LinkedDevicesManager.isLinked(this)) {
            renderRemoteMessagesProfile()
            return
        }
        ContactAndCallStore.syncSystemSmsIfNeeded(this)
        val querySnap = searchQuery
        val filterSnap = msgFilter
        val renderKey = "$filterSnap|$querySnap|$dismissedParallelBanner"

        // Microsecond fast-path #1: Chats page is already rendered & clean for this exact query/filter
        if (!forceRebuild && !messagesDirty && lastMessagesRenderedKey == renderKey && llMessagesList.childCount > 0) {
            return
        }

        // Microsecond fast-path #2: thread models already in RAM -> filter & bind synchronously in <1ms!
        val cached = cachedChatModels
        if (!messagesDirty && cached != null) {
            renderMessagesFromModels(cached, querySnap, filterSnap)
            return
        }

        val gen = messagesRenderGen.incrementAndGet()
        bgExecutor.execute {
            val allModels = buildChatThreadModelsSync()
            cachedChatModels = allModels
            MessageStore.getArchivedMessages(applicationContext)

            mainHandler.post {
                if (isFinishing || isDestroyed || messagesRenderGen.get() != gen) {
                    return@post
                }
                renderMessagesFromModels(allModels, querySnap, filterSnap)
            }
        }
    }

    private fun renderMessagesFromModels(
        allModels: List<ThreadUiModel>,
        querySnap: String,
        filterSnap: MsgFilter
    ) {
        val totalUnread = allModels.count { it.isUnread }
        val totalSnoozed = allModels.count { it.snoozeUntilMs > 0L }

        val pinnedKeys = MessageStore.getPinnedKeys(this)
        val blockedKeys = MessageStore.getBlockedNumbers(this)
        val uiModels = allModels.filter { m ->
            if (blockedKeys.contains(m.thread.normalizedKey)) return@filter false
            val matchesFilter = when (filterSnap) {
                MsgFilter.ALL -> true
                MsgFilter.UNREAD -> m.isUnread
                MsgFilter.SNOOZED -> m.snoozeUntilMs > 0L
                MsgFilter.ARCHIVED -> false
            }
            if (!matchesFilter) return@filter false
            if (querySnap.isBlank()) return@filter true
            m.thread.displayName.contains(querySnap, ignoreCase = true) ||
                m.thread.displayNumber.contains(querySnap, ignoreCase = true) ||
                m.previewText.contains(querySnap, ignoreCase = true)
        }.sortedWith(
            compareByDescending<ThreadUiModel> { pinnedKeys.contains(it.thread.normalizedKey) }
                .thenByDescending { it.thread.lastMessage.timestamp }
        )

        messagesDirty = false
        lastMessagesRenderedKey = "$filterSnap|$querySnap|$dismissedParallelBanner"
        llMessagesList.removeAllViews()
        updateHeaderOnlineBadge()
        addParallelModeBannerIfNeeded(llMessagesList)
        addPastedNumberQuickActionCardIfApplicable(llMessagesList, querySnap)
        addCompactStatusStripToChats(llMessagesList)

                val archivedList = MessageStore.getArchivedMessages(this)

                // Message Filter Bar: All | Unread | Snoozed | Archived
                val filterRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = UiHelpers.dp(this@MainActivity, 10)
                    }
                }
                val pills = listOf(
                    Triple("All (${allModels.size})", MsgFilter.ALL, false),
                    Triple("Unread ($totalUnread)", MsgFilter.UNREAD, totalUnread > 0),
                    Triple("Snoozed ($totalSnoozed)", MsgFilter.SNOOZED, false),
                    Triple("Archived (${archivedList.size})", MsgFilter.ARCHIVED, false)
                )
                for ((label, mode, highlight) in pills) {
                    val selected = (msgFilter == mode)
                    val bgHex = when {
                        selected -> ChristmasTheme.HOLLY_DARK
                        highlight -> "#1C2E4A"
                        else -> ChristmasTheme.CARD_DARK
                    }
                    val pill = TextView(this).apply {
                        text = label
                        textSize = 12f
                        setTextColor(if (selected || highlight) Color.WHITE else Color.parseColor("#C5CEDB"))
                        background = UiHelpers.makeRoundedDrawable(this@MainActivity, Color.parseColor(bgHex), 18)
                        setPadding(
                            UiHelpers.dp(this@MainActivity, 14),
                            UiHelpers.dp(this@MainActivity, 7),
                            UiHelpers.dp(this@MainActivity, 14),
                            UiHelpers.dp(this@MainActivity, 7)
                        )
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply {
                            marginEnd = UiHelpers.dp(this@MainActivity, 8)
                        }
                        setOnClickListener {
                            msgFilter = mode
                            renderMessagesTab(forceRebuild = true)
                        }
                    }
                    filterRow.addView(pill)
                }
                llMessagesList.addView(filterRow)

                if (msgFilter == MsgFilter.ARCHIVED) {
                    renderArchivedMessagesInList(archivedList, querySnap, llMessagesList)
                    return
                }

                if (uiModels.isEmpty()) {
                    val emptyMsg = when (msgFilter) {
                        MsgFilter.UNREAD -> "All caught up — no unread chats."
                        MsgFilter.SNOOZED -> "No snoozed chats right now.\nHold any chat to Snooze it for later."
                        MsgFilter.ARCHIVED -> "No archived messages yet."
                        MsgFilter.ALL -> "No chats yet.\nTap + at the top right to start a new chat."
                    }
                    addEmptyMessage(emptyMsg, llMessagesList)
                    return
                }

                val tip = TextView(this).apply {
                    text = "Hold any conversation to Mark Unread, Snooze, Mute, or Delete"
                    setTextColor(Color.parseColor("#6E7A8A"))
                    textSize = 11f
                    setPadding(UiHelpers.dp(this@MainActivity, 4), 0, 0, UiHelpers.dp(this@MainActivity, 8))
                }
                llMessagesList.addView(tip)

                for (model in uiModels) {
                    val thread = model.thread
                    val lockPrefix = if (model.e2eeOn) "🔒 " else ""
                    val isUnread = model.isUnread
                    val isSnoozed = model.snoozeUntilMs > 0L

                    val cardBg = Color.parseColor(ChristmasTheme.CARD_DARK)
                    val cardStroke = if (isSnoozed) Color.parseColor("#D97706") else Color.parseColor(ChristmasTheme.CARD_STROKE)
                    val isSnowTheme = SmartThemeEngine.getAppTheme(this) == SmartThemeEngine.APP_CHRISTMAS

                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        background = SnowCapCardDrawable(this@MainActivity, cardBg, cardStroke, cornerDp = 16f, showSnowCap = isSnowTheme)
                        val pad = UiHelpers.dp(this@MainActivity, 12)
                        setPadding(pad, pad, pad, pad)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply {
                            setMargins(0, 0, 0, UiHelpers.dp(this@MainActivity, 10))
                        }
                        setOnClickListener {
                            MessageStore.markThreadRead(this@MainActivity, thread.displayNumber)
                            cachedChatModels = null
                            messagesDirty = true
                            openChat(thread.displayNumber, thread.displayName)
                        }
                        setOnLongClickListener {
                            showConversationOptionsDialog(model)
                            true
                        }
                    }

                    val avatar = TextView(this).apply {
                        text = UiHelpers.initialFor(thread.displayName)
                        setTextColor(Color.WHITE)
                        textSize = 18f
                        gravity = Gravity.CENTER
                        background = UiHelpers.makeCircleDrawable(UiHelpers.avatarColorFor(thread.displayName))
                        layoutParams = LinearLayout.LayoutParams(
                            UiHelpers.dp(this@MainActivity, 46),
                            UiHelpers.dp(this@MainActivity, 46)
                        )
                        setOnClickListener { openCallerProfile(thread.displayNumber, thread.displayName) }
                    }

                    val mid = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginStart = UiHelpers.dp(this@MainActivity, 12)
                        }
                    }

                    val topLine = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }

                    val tvName = TextView(this).apply {
                        val pinPrefix = if (pinnedKeys.contains(thread.normalizedKey)) "📌 " else ""
                        text = "$pinPrefix$lockPrefix${thread.displayName}${model.alertBadge}"
                        setTextColor(Color.WHITE)
                        textSize = 15f
                        setTypeface(null, if (isUnread) Typeface.BOLD else Typeface.NORMAL)
                        isSingleLine = true
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    }

                    val tvTime = TextView(this).apply {
                        text = UiHelpers.formatTimeShort(thread.lastMessage.timestamp)
                        setTextColor(if (isUnread) Color.parseColor("#60A5FA") else Color.parseColor("#8A94A6"))
                        setTypeface(null, if (isUnread) Typeface.BOLD else Typeface.NORMAL)
                        textSize = 11f
                    }
                    topLine.addView(tvName)
                    topLine.addView(tvTime)

                    val bottomLine = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply {
                            topMargin = UiHelpers.dp(this@MainActivity, 4)
                        }
                    }

                    if (!thread.lastMessage.isIncoming) {
                        val ivTick = ImageView(this).apply {
                            setImageResource(UiHelpers.statusDrawableRes(thread.lastMessage.status))
                            layoutParams = LinearLayout.LayoutParams(
                                UiHelpers.dp(this@MainActivity, 17),
                                UiHelpers.dp(this@MainActivity, 14)
                            ).apply {
                                marginEnd = UiHelpers.dp(this@MainActivity, 5)
                            }
                        }
                        bottomLine.addView(ivTick)
                    }

                    val tvPreview = TextView(this).apply {
                        val draftTxt = MessageStore.getDraft(this@MainActivity, thread.displayNumber)
                        text = if (draftTxt.isNotBlank()) "Draft: ${draftTxt.replace("\n", " ")}" else model.previewText.replace("\n", " ")
                        setTextColor(
                            when {
                                isUnread -> Color.WHITE
                                model.isEncrypted -> Color.parseColor("#A5D6A7")
                                else -> Color.parseColor("#9AA4B2")
                            }
                        )
                        setTypeface(null, if (isUnread) Typeface.BOLD else Typeface.NORMAL)
                        textSize = 13f
                        isSingleLine = true
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    bottomLine.addView(tvPreview)

                    if (isUnread) {
                        val displayCount = model.unreadCount.coerceAtLeast(1)
                        val badgeStr = displayCount.toString()
                        val minSizePx = UiHelpers.dp(this@MainActivity, 21)
                        val hPad = if (badgeStr.length == 1) 0 else UiHelpers.dp(this@MainActivity, 6)
                        val unreadBadge = TextView(this).apply {
                            text = badgeStr
                            setTextColor(Color.parseColor("#0B1320"))
                            textSize = 11f
                            setTypeface(null, Typeface.BOLD)
                            gravity = Gravity.CENTER
                            minWidth = minSizePx
                            minHeight = minSizePx
                            background = UiHelpers.makeRoundedDrawable(
                                this@MainActivity,
                                Color.parseColor("#7DD3FC"),
                                14
                            )
                            setPadding(hPad, 0, hPad, 0)
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                                minSizePx
                            ).apply {
                                marginStart = UiHelpers.dp(this@MainActivity, 10)
                            }
                        }
                        bottomLine.addView(unreadBadge)
                    }

                    mid.addView(topLine)
                    mid.addView(bottomLine)

                    if (isSnoozed) {
                        val tvSnooze = TextView(this).apply {
                            text = formatSnoozeLabel(model.snoozeUntilMs)
                            setTextColor(Color.parseColor("#FBBF24"))
                            textSize = 11f
                            setPadding(0, UiHelpers.dp(this@MainActivity, 4), 0, 0)
                        }
                        mid.addView(tvSnooze)
                    }

                    row.addView(avatar)
                    row.addView(mid)
                    llMessagesList.addView(row)
                }
    }

    private fun showSnoozePickerDialog(thread: ContactThread) {
        val options = arrayOf(
            "Snooze for 15 minutes",
            "Snooze for 1 hour",
            "Snooze for 3 hours",
            "Snooze until Tomorrow 8:00 AM"
        )
        AlertDialog.Builder(this)
            .setTitle("Snooze ${thread.displayName}")
            .setItems(options) { _, which ->
                val now = System.currentTimeMillis()
                val wakeAt = when (which) {
                    0 -> now + 15L * 60L * 1000L
                    1 -> now + 60L * 60L * 1000L
                    2 -> now + 3L * 60L * 60L * 1000L
                    else -> {
                        Calendar.getInstance().apply {
                            add(Calendar.DAY_OF_YEAR, 1)
                            set(Calendar.HOUR_OF_DAY, 8)
                            set(Calendar.MINUTE, 0)
                            set(Calendar.SECOND, 0)
                            set(Calendar.MILLISECOND, 0)
                        }.timeInMillis
                    }
                }
                MessageStore.snoozeThread(this, thread.displayNumber, thread.displayName, wakeAt)
                cachedChatModels = null
                messagesDirty = true
                Toast.makeText(this, "Conversation snoozed (${formatSnoozeLabel(wakeAt)})", Toast.LENGTH_LONG).show()
                renderMessagesTab(forceRebuild = true)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showConversationOptionsDialog(model: ThreadUiModel) {
        val thread = model.thread
        val currentMode = MessageNotifications.getAlertMode(this, thread.displayNumber)
        val isUnread = model.isUnread
        val isSnoozed = model.snoozeUntilMs > 0L

        val isPinned = MessageStore.isThreadPinned(this, thread.displayNumber)
        val options = mutableListOf(
            if (isUnread) "Mark as Read" else "Mark as Unread",
            if (isSnoozed) "Cancel Snooze" else "Snooze Conversation",
            "Delete Conversation",
            if (currentMode == MessageNotifications.ALERT_MUTE) "Mute Conversation ✓" else "Mute Conversation",
            if (currentMode == MessageNotifications.ALERT_VIBRATE) "Vibrate Only ✓" else "Vibrate Only",
            if (currentMode == MessageNotifications.ALERT_NORMAL) "Normal Alerts (Sound + Pop-up) ✓" else "Normal Alerts (Sound + Pop-up)",
            if (isPinned) "Unpin Conversation" else "📌 Pin to Top",
            "🚫 Block Number"
        )

        AlertDialog.Builder(this)
            .setTitle(thread.displayName)
            .setItems(options.toTypedArray()) { _, which ->
                when (which) {
                    0 -> {
                        if (isUnread) {
                            MessageStore.markThreadRead(this, thread.displayNumber); cachedChatModels = null; messagesDirty = true
                            Toast.makeText(this, "Marked as Read", Toast.LENGTH_SHORT).show()
                        } else {
                            MessageStore.markThreadUnread(this, thread.displayNumber); cachedChatModels = null; messagesDirty = true
                            Toast.makeText(this, "Marked as Unread", Toast.LENGTH_SHORT).show()
                        }
                        renderMessagesTab()
                    }
                    1 -> {
                        if (isSnoozed) {
                            MessageStore.cancelSnooze(this, thread.displayNumber); cachedChatModels = null; messagesDirty = true
                            Toast.makeText(this, "Snooze cancelled", Toast.LENGTH_SHORT).show()
                            renderMessagesTab()
                        } else {
                            showSnoozePickerDialog(thread)
                        }
                    }
                    2 -> {
                        AlertDialog.Builder(this)
                            .setTitle("Delete Conversation?")
                            .setMessage("Permanently delete all messages with ${thread.displayName}?")
                            .setPositiveButton("Delete") { _, _ ->
                                MessageStore.cancelSnooze(this, thread.displayNumber); cachedChatModels = null; messagesDirty = true
                                MessageStore.deleteConversation(this, thread.displayNumber); cachedChatModels = null; messagesDirty = true
                                Toast.makeText(this, "Conversation deleted", Toast.LENGTH_SHORT).show()
                                renderMessagesTab()
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                    3 -> {
                        cachedChatModels = null; messagesDirty = true; MessageNotifications.setAlertMode(this, thread.displayNumber, MessageNotifications.ALERT_MUTE)
                        Toast.makeText(this, "${thread.displayName} muted", Toast.LENGTH_SHORT).show()
                        renderMessagesTab()
                    }
                    4 -> {
                        cachedChatModels = null; messagesDirty = true; MessageNotifications.setAlertMode(this, thread.displayNumber, MessageNotifications.ALERT_VIBRATE)
                        Toast.makeText(this, "${thread.displayName} set to Vibrate Only", Toast.LENGTH_SHORT).show()
                        renderMessagesTab()
                    }
                    5 -> {
                        cachedChatModels = null; messagesDirty = true; MessageNotifications.setAlertMode(this, thread.displayNumber, MessageNotifications.ALERT_NORMAL)
                        Toast.makeText(this, "${thread.displayName} alerts restored to Normal", Toast.LENGTH_SHORT).show()
                        renderMessagesTab()
                    }
                    6 -> {
                        val (_, msg) = MessageStore.togglePinThread(this, thread.displayNumber)
                        cachedChatModels = null; messagesDirty = true
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                        renderMessagesTab(forceRebuild = true)
                    }
                    7 -> {
                        AlertDialog.Builder(this)
                            .setTitle("Block ${thread.displayName}?")
                            .setMessage("Hide messages and suppress alerts from ${thread.displayNumber}? You can unblock anytime in Security.")
                            .setPositiveButton("Block") { _, _ ->
                                MessageStore.setNumberBlocked(this, thread.displayNumber, true)
                                cachedChatModels = null; messagesDirty = true; callsDirty = true
                                Toast.makeText(this, "Blocked ${thread.displayName}", Toast.LENGTH_SHORT).show()
                                renderMessagesTab(forceRebuild = true)
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                }
            }
            .show()
    }

    private fun renderGroupsTab(forceRebuild: Boolean = true) {
        val renderKey = "$searchQuery"
        if (!forceRebuild && !groupsDirty && lastGroupsRenderedKey == renderKey && llGroupsList.childCount > 0) {
            return
        }
        groupsDirty = false
        lastGroupsRenderedKey = renderKey
        llGroupsList.removeAllViews()
        updateHeaderOnlineBadge()

        val infoCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = SnowCapCardDrawable(
                this@MainActivity,
                Color.parseColor(ChristmasTheme.CARD_DARK),
                Color.parseColor(ChristmasTheme.CARD_STROKE),
                cornerDp = 16f,
                showSnowCap = true
            )
            val p = UiHelpers.dp(this@MainActivity, 14)
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiHelpers.dp(this@MainActivity, 10) }
        }
        infoCard.addView(TextView(this).apply {
            text = "Offline SMS Groups (Zero Data Required)"
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
        })
        infoCard.addView(TextView(this).apply {
            text = "Message and chat with groups over standard SMS — works without mobile data even while online or offline."
            setTextColor(Color.parseColor(ChristmasTheme.TEXT_MUTED))
            textSize = 12f
            setPadding(0, UiHelpers.dp(this@MainActivity, 4), 0, 0)
        })
        llGroupsList.addView(infoCard)

        val btnNewGroup = createDarkButton("+ Create Offline SMS Group", ChristmasTheme.BLOSSOM_CORAL) {
            showCreateGroupDialog()
        }
        llGroupsList.addView(btnNewGroup)

        val groups = MessageStore.getGroups(this)
        if (groups.isEmpty()) {
            addEmptyMessage("No offline SMS groups yet.\nTap '+ Create Offline SMS Group' above to add contacts and send messages anytime with zero data.", llGroupsList)
            return
        }

        groups.forEachIndexed { idx, group ->
            if (searchQuery.isNotBlank() &&
                !group.name.contains(searchQuery, ignoreCase = true) &&
                !group.messageTemplate.contains(searchQuery, ignoreCase = true)
            ) {
                return@forEachIndexed
            }

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = SnowCapCardDrawable(this@MainActivity, Color.parseColor(ChristmasTheme.CARD_DARK), Color.parseColor(ChristmasTheme.CARD_STROKE), cornerDp = 16f, showSnowCap = true)
                val pad = UiHelpers.dp(this@MainActivity, 16)
                setPadding(pad, pad, pad, pad)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(0, UiHelpers.dp(this@MainActivity, 10), 0, 0)
                }
                setOnClickListener { showGroupActionsDialog(groups, idx) }
            }

            val tvTitle = TextView(this).apply {
                text = "${group.name}  (${group.recipients.size} contacts)"
                setTextColor(Color.WHITE)
                textSize = 16f
            }
            val memberPreview = group.recipients.take(4)
                .joinToString(", ") { ContactAndCallStore.resolveContactName(this, it) }
            val extra = if (group.recipients.size > 4) " +${group.recipients.size - 4} more" else ""
            val tvMembers = TextView(this).apply {
                text = "$memberPreview$extra"
                setTextColor(Color.parseColor("#4FC3F7"))
                textSize = 12f
                setPadding(0, UiHelpers.dp(this@MainActivity, 4), 0, 0)
            }
            val tvBody = TextView(this).apply {
                text = group.messageTemplate
                setTextColor(Color.parseColor("#9AA4B2"))
                textSize = 13f
                setPadding(0, UiHelpers.dp(this@MainActivity, 6), 0, UiHelpers.dp(this@MainActivity, 6))
            }
            val tvHint = TextView(this).apply {
                text = "Auto-sends monthly  •  Tap to Send Now, Add/Remove Contacts, Edit, or Delete"
                setTextColor(Color.parseColor("#8A94A6"))
                textSize = 11f
            }

            card.addView(tvTitle)
            card.addView(tvMembers)
            card.addView(tvBody)
            card.addView(tvHint)
            llGroupsList.addView(card)
        }
    }

    private fun showCreateGroupDialog() {
        val selectedNumbers = mutableListOf<String>()

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = UiHelpers.dp(this@MainActivity, 18)
            setPadding(pad, pad, pad, UiHelpers.dp(this@MainActivity, 8))
        }

        val etName = EditText(this).apply {
            hint = "Group Name (e.g. Monthly Clients)"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#8A94A6"))
            background = UiHelpers.makeRoundedDrawable(this@MainActivity, Color.parseColor("#1A1F29"), 12)
            val p = UiHelpers.dp(this@MainActivity, 12)
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = UiHelpers.dp(this@MainActivity, 12)
            }
        }

        val btnPickContacts = TextView(this).apply {
            text = "+ Add Contacts from List (0 selected)"
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
            background = UiHelpers.makeRoundedDrawable(
                this@MainActivity,
                Color.parseColor("#142942"),
                12,
                Color.parseColor("#1D6BFF")
            )
            val p = UiHelpers.dp(this@MainActivity, 12)
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = UiHelpers.dp(this@MainActivity, 6)
            }
        }

        val tvSelectedSummary = TextView(this).apply {
            text = "Tap above to open your full contact list, search, and tick contacts one by one."
            setTextColor(Color.parseColor("#8A94A6"))
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = UiHelpers.dp(this@MainActivity, 12)
            }
        }

        val etTemplate = EditText(this).apply {
            hint = "Monthly message text"
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#8A94A6"))
            background = UiHelpers.makeRoundedDrawable(this@MainActivity, Color.parseColor("#1A1F29"), 12)
            val p = UiHelpers.dp(this@MainActivity, 12)
            setPadding(p, p, p, p)
        }

        btnPickContacts.setOnClickListener {
            ContactPickerSheet.showMultiSelect(
                activity = this,
                title = "Add Contacts to Group",
                preselectedNumbers = selectedNumbers
            ) { picked ->
                selectedNumbers.clear()
                selectedNumbers.addAll(picked)
                btnPickContacts.text = "Edit Selected Contacts (${selectedNumbers.size} selected)"
                val names = selectedNumbers.take(5).joinToString(", ") {
                    ContactAndCallStore.resolveContactName(this, it)
                }
                val more = if (selectedNumbers.size > 5) " +${selectedNumbers.size - 5} more" else ""
                tvSelectedSummary.text = "Selected: $names$more"
                tvSelectedSummary.setTextColor(Color.parseColor("#4FC3F7"))
            }
        }

        layout.addView(etName)
        layout.addView(btnPickContacts)
        layout.addView(tvSelectedSummary)
        layout.addView(etTemplate)

        AlertDialog.Builder(this)
            .setTitle("New Monthly SMS Group")
            .setView(layout)
            .setPositiveButton("Save Group") { _, _ ->
                val name = etName.text.toString().trim()
                val template = etTemplate.text.toString().trim()
                if (name.isBlank() || selectedNumbers.isEmpty() || template.isBlank()) {
                    Toast.makeText(
                        this,
                        "Enter a group name, select at least 1 contact, and write the message",
                        Toast.LENGTH_LONG
                    ).show()
                    return@setPositiveButton
                }
                val groups = MessageStore.getGroups(this)
                groups.add(
                    SmsGroup(
                        id = UUID.randomUUID().toString(),
                        name = name,
                        messageTemplate = template,
                        recipients = selectedNumbers.toMutableList(),
                        monthlyEnabled = true
                    )
                )
                MessageStore.saveGroups(this, groups)
                scheduleMonthlyGroupsWorker()
                Toast.makeText(this, "Group '$name' saved (${selectedNumbers.size} contacts)", Toast.LENGTH_SHORT).show()
                if (activeTab == ActiveTab.GROUPS) renderGroupsTab()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showGroupActionsDialog(groups: MutableList<SmsGroup>, index: Int) {
        val group = groups[index]
        val actions = arrayOf(
            "Send Group Message Now",
            "Add / Remove Contacts (Checklist)",
            "Edit Message Text",
            "Delete Group"
        )
        AlertDialog.Builder(this)
            .setTitle(group.name)
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> {
                        val req = OneTimeWorkRequestBuilder<GroupSchedulerWorker>()
                            .setInputData(workDataOf("group_id" to group.id))
                            .build()
                        WorkManager.getInstance(this).enqueue(req)
                        Toast.makeText(this, "Sending to ${group.recipients.size} recipients...", Toast.LENGTH_SHORT).show()
                    }
                    1 -> {
                        ContactPickerSheet.showMultiSelect(
                            activity = this,
                            title = "Contacts in ${group.name}",
                            preselectedNumbers = group.recipients
                        ) { picked ->
                            group.recipients.clear()
                            group.recipients.addAll(picked)
                            MessageStore.saveGroups(this, groups)
                            Toast.makeText(this, "Updated ${group.name} (${picked.size} contacts)", Toast.LENGTH_SHORT).show()
                            renderGroupsTab()
                        }
                    }
                    2 -> {
                        val etMsg = EditText(this).apply { setText(group.messageTemplate) }
                        AlertDialog.Builder(this)
                            .setTitle("Edit Monthly Message")
                            .setView(etMsg)
                            .setPositiveButton("Update") { _, _ ->
                                groups[index] = group.copy(messageTemplate = etMsg.text.toString().trim())
                                MessageStore.saveGroups(this, groups)
                                renderGroupsTab()
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                    3 -> {
                        groups.removeAt(index)
                        MessageStore.saveGroups(this, groups)
                        renderGroupsTab()
                        Toast.makeText(this, "Group deleted", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    private fun renderSecurityTab(forceRebuild: Boolean = true) {
        if (!forceRebuild && !securityDirty && llSecurityList.childCount > 0) {
            return
        }
        securityDirty = false
        llSecurityList.removeAllViews()

        val linkedGmail = ContactAndCallStore.getLinkedGmail(this)
        val lockEnabled = SecurityVault.isAppLockEnabled(this)
        val dualOn = LinkedDevicesManager.isLinked(this)
        val currentThemeName = SmartThemeEngine.getAppThemeTitle(this)

        val heroCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = UiHelpers.makeRoundedDrawable(this@MainActivity, Color.parseColor("#112136"), 18, Color.parseColor("#1E3A5F"))
            val p = UiHelpers.dp(this@MainActivity, 16)
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiHelpers.dp(this@MainActivity, 14)
            }
        }
        heroCard.addView(TextView(this).apply { text = "🛡️"; textSize = 28f; gravity = Gravity.CENTER })
        heroCard.addView(TextView(this).apply {
            text = "Your Connection is Safe & Private"
            textSize = 16.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setPadding(0, UiHelpers.dp(this@MainActivity, 6), 0, UiHelpers.dp(this@MainActivity, 3))
        })
        heroCard.addView(TextView(this).apply {
            text = if (dualOn) "Private encrypted sync active with ${LinkedDevicesManager.getRemoteLabel(this@MainActivity)} • Messages stay on your devices"
            else "All calls and messages remain private on your phone"
            textSize = 12f; setTextColor(Color.parseColor("#94A3B8")); gravity = Gravity.CENTER
        })
        llSecurityList.addView(heroCard)

        fun addSectionLabel(title: String) {
            llSecurityList.addView(TextView(this).apply {
                text = title; textSize = 11.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.parseColor("#7DD3FC"))
                setPadding(UiHelpers.dp(this@MainActivity, 4), UiHelpers.dp(this@MainActivity, 6), 0, UiHelpers.dp(this@MainActivity, 6))
            })
        }

        addSectionLabel("APPEARANCE & THEMES")
        llSecurityList.addView(
            createDarkButton("🎨 App Theme: $currentThemeName", "#16263D") {
                SmartThemeEngine.showAppThemePickerDialog(this) { renderSecurityTab(forceRebuild = true) }
            }
        )

        addSectionLabel("DEVICES & ACCOUNTS")
        val dualLabel = if (dualOn) "🔗 Linked Devices: Connected (${LinkedDevicesManager.getRemoteLabel(this)})" else "🔗 Link a Second Phone (Dual Profiles)"
        llSecurityList.addView(
            createDarkButton(dualLabel, if (dualOn) "#153243" else "#1E2530") {
                LinkedDevicesManager.showLinkedDevicesHubDialog(this) {
                    updateProfileSwitcherUi(); renderSecurityTab(forceRebuild = true); refreshCurrentTab(forceRebuild = true)
                }
            }
        )
        llSecurityList.addView(
            createDarkButton(
                if (linkedGmail.isNotBlank()) "📧 Contacts Account: $linkedGmail" else "📧 Link Google Account for Contacts",
                if (linkedGmail.isNotBlank()) "#12382B" else "#1D4ED8"
            ) { launchGmailAccountPicker() }
        )

        addSectionLabel("PRIVACY & CALL PREFERENCES")
        llSecurityList.addView(
            createDarkButton(
                "🔒 App Lock (PIN / Fingerprint): ${if (lockEnabled) "ON" else "OFF"}",
                if (lockEnabled) "#144535" else "#1E2530"
            ) {
                if (!lockEnabled && !SecurityVault.canUseStrongAuth(this)) {
                    Toast.makeText(this, "Set a phone PIN or fingerprint in Android Settings first", Toast.LENGTH_LONG).show()
                    return@createDarkButton
                }
                SecurityVault.setAppLockEnabled(this, !lockEnabled)
                Toast.makeText(this, "App Lock ${if (!lockEnabled) "enabled" else "disabled"}", Toast.LENGTH_SHORT).show()
                renderSecurityTab()
            }
        )
        if (lockEnabled) {
            llSecurityList.addView(
                createDarkButton("Lock SmartComm Now", "#5C1D24") {
                    SecurityVault.lockNow()
                    SecurityVault.enforceLockIfNeeded(this, findViewById(android.R.id.content)) { renderSecurityTab() }
                }
            )
        }

        val screenProtected = SecurityVault.isAntiScreenshotEnabled(this)
        llSecurityList.addView(
            createDarkButton(
                "🛡 Screen Privacy (Block Screenshots): ${if (screenProtected) "ON" else "OFF"}",
                if (screenProtected) "#144535" else "#1E2530"
            ) {
                SecurityVault.setAntiScreenshotEnabled(this, !screenProtected)
                SecurityVault.applyScreenProtection(this)
                Toast.makeText(this, "Screen Privacy ${if (!screenProtected) "ON" else "OFF"}", Toast.LENGTH_SHORT).show()
                renderSecurityTab()
            }
        )

        val overlayPerm = CallerIdOverlayHelper.canDrawOverlay(this)
        val callerBannerOn = CallerIdOverlayHelper.isEnabled(this) && overlayPerm
        llSecurityList.addView(
            createDarkButton(
                "📞 Caller ID Banner: ${if (callerBannerOn) "ON" else "OFF"}",
                if (callerBannerOn) "#144535" else "#1E2530"
            ) {
                if (!CallerIdOverlayHelper.canDrawOverlay(this)) {
                    CallerIdOverlayHelper.setEnabled(this, true)
                    try {
                        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                        Toast.makeText(this, "Allow 'Display over other apps' for SmartComm", Toast.LENGTH_LONG).show()
                    } catch (_: Exception) {
                        Toast.makeText(this, "Enable 'Display over other apps' in Android Settings", Toast.LENGTH_LONG).show()
                    }
                } else {
                    val next = !CallerIdOverlayHelper.isEnabled(this)
                    CallerIdOverlayHelper.setEnabled(this, next)
                    Toast.makeText(this, "Caller ID Banner ${if (next) "ON" else "OFF"}", Toast.LENGTH_SHORT).show()
                    renderSecurityTab()
                }
            }
        )

        llSecurityList.addView(createDarkButton("🔔 Notification & Bubble Settings", "#1E2530") { openNotificationSettings() })

        val activeSims = SimManager.getActiveSims(this)
        val smsSimLabel = if (activeSims.isEmpty()) "📶 Default SMS Line: System Default"
        else {
            val currentSmsSim = SimManager.getSelectedSmsSim(this)
            val lineCount = if (activeSims.size == 1) "1 line" else "${activeSims.size} lines"
            "📶 Default SMS Line: ${currentSmsSim?.fullLabel ?: "SIM 1"} ($lineCount)"
        }
        llSecurityList.addView(
            createDarkButton(smsSimLabel, "#1E2530") {
                if (activeSims.isEmpty()) Toast.makeText(this, "No active SIM / eSIM lines detected", Toast.LENGTH_SHORT).show()
                else SimManager.showSmsSimPickerDialog(this) { renderSecurityTab() }
            }
        )

        val blockedSet = MessageStore.getBlockedNumbers(this)
        llSecurityList.addView(
            createDarkButton("🚫 Blocked Numbers (${blockedSet.size})", "#1E2530") {
                val list = MessageStore.getBlockedNumbers(this).sorted()
                if (list.isEmpty()) {
                    Toast.makeText(this, "No blocked numbers. Long-press any chat to block.", Toast.LENGTH_LONG).show()
                } else {
                    AlertDialog.Builder(this)
                        .setTitle("Tap a Number to Unblock")
                        .setItems(list.toTypedArray()) { _, idx ->
                            val num = list[idx]
                            MessageStore.setNumberBlocked(this, num, false)
                            cachedChatModels = null; messagesDirty = true; callsDirty = true
                            Toast.makeText(this, "Unblocked $num", Toast.LENGTH_SHORT).show()
                            renderSecurityTab(forceRebuild = true)
                        }
                        .setNegativeButton("Close", null)
                        .show()
                }
            }
        )

        if (SmartCommIdentity.isPrivilegedOrExcludedAccount(this)) {
            val recOn = PrivilegedCallRecorder.isAutoRecordEnabled(this) && PrivilegedCallRecorder.hasMicPermission(this)
            llSecurityList.addView(
                createDarkButton(
                    "🎙 Auto Call Recording: ${if (recOn) "ON (11 PM Review)" else "OFF"}",
                    if (recOn) "#144535" else "#1E2530"
                ) {
                    if (!PrivilegedCallRecorder.hasMicPermission(this)) {
                        callRecMicLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    } else {
                        val next = !PrivilegedCallRecorder.isAutoRecordEnabled(this)
                        PrivilegedCallRecorder.setAutoRecordEnabled(this, next)
                        Toast.makeText(this, if (next) "Auto Call Recording ON" else "Auto Call Recording paused", Toast.LENGTH_SHORT).show()
                        renderSecurityTab()
                    }
                }
            )
            val pendingCount = PrivilegedCallRecorder.getPendingReviewRecordings(this).size
            llSecurityList.addView(
                createDarkButton("📁 Call Recordings (${if (pendingCount > 0) "$pendingCount pending" else "Saved"})", "#1E2530") {
                    startActivity(Intent(this, CallRecordingsActivity::class.java))
                }
            )
        }

        addSectionLabel("BACKUP & APP HEALTH")
        val lastBakMs = GoogleDriveBackupManager.getLastBackupTimeMs(this)
        val bakSub = if (lastBakMs > 0L) "Last: ${SimpleDateFormat("dd MMM HH:mm", Locale.getDefault()).format(Date(lastBakMs))}" else "Chats & Calls"
        llSecurityList.addView(
            createDarkButton("☁ Google Drive Backup & Restore ($bakSub)", "#0F5E4D") {
                GoogleDriveBackupManager.showBackupHubDialog(this) { restoreBackupLauncher.launch(arrayOf("*/*")) }
            }
        )
        val allModesReady = DeviceSetupGuard.allCoreModesActive(this)
        llSecurityList.addView(
            createDarkButton(
                if (allModesReady) "⚙ Default Phone & SMS Permissions (Active ✓)" else "⚙ Permissions & Setup (Action Needed)",
                if (allModesReady) "#14532D" else "#9A3412"
            ) {
                DeviceSetupGuard.showPermissionsAndModesDialog(
                    this,
                    onRequestSmsRole = { requestDefaultSmsRole() },
                    onRequestDialerRole = { requestDefaultDialerRole() }
                )
            }
        )
        llSecurityList.addView(
            createDarkButton("🔋 Background Sync Reliability (All Phone Brands)", "#1E2530") {
                UniversalOemHelper.openBackgroundReliabilityDialog(this)
            }
        )

        // 8. Check for Updates + Directly Attached "New Update Available" Banner (Zero Gap When Active)
        val availableUpdate = ForceUpdater.getAvailableBannerUpdate(this)

        val updateUnit = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, 0, 0, UiHelpers.dp(this@MainActivity, 12))
            }
        }

        val checkBtn = TextView(this).apply {
            text = "Check for Updates (v${ForceUpdater.CURRENT_VERSION})"
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
            val pad = UiHelpers.dp(this@MainActivity, 14)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            if (availableUpdate != null) {
                val rPx = UiHelpers.dp(this@MainActivity, 15).toFloat()
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    setColor(Color.parseColor(ChristmasTheme.CARD_DARK))
                    setStroke(UiHelpers.dp(this@MainActivity, 1), Color.parseColor(ChristmasTheme.CARD_STROKE))
                    cornerRadii = floatArrayOf(rPx, rPx, rPx, rPx, 0f, 0f, 0f, 0f)
                }
            } else {
                background = SnowCapCardDrawable(
                    this@MainActivity,
                    fillColor = Color.parseColor(ChristmasTheme.CARD_DARK),
                    strokeColor = Color.parseColor(ChristmasTheme.CARD_STROKE),
                    cornerDp = 15f,
                    showSnowCap = true
                )
            }
            setOnClickListener {
                ForceUpdater.checkForForceUpdate(this@MainActivity, showUpToDateToast = true) {
                    if (activeTab == ActiveTab.SECURITY && !isFinishing && !isDestroyed) {
                        renderSecurityTab()
                    }
                }
            }
        }
        updateUnit.addView(checkBtn)

        if (availableUpdate != null) {
            val rPx = UiHelpers.dp(this@MainActivity, 15).toFloat()
            val attachedBanner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    setColor(Color.parseColor("#0D4A36"))
                    setStroke(UiHelpers.dp(this@MainActivity, 1), Color.parseColor(ChristmasTheme.WARM_GOLD))
                    cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, rPx, rPx, rPx, rPx)
                }
                val hp = UiHelpers.dp(this@MainActivity, 14)
                val vp = UiHelpers.dp(this@MainActivity, 11)
                setPadding(hp, vp, hp, vp)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                setOnClickListener {
                    ForceUpdater.promptInstallBannerUpdate(this@MainActivity, availableUpdate)
                }
            }
            attachedBanner.addView(TextView(this).apply {
                text = "★ New Update Available (v${availableUpdate.versionTag})"
                setTextColor(Color.parseColor(ChristmasTheme.GOLD_SOFT))
                textSize = 13.5f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
            })
            attachedBanner.addView(TextView(this).apply {
                text = "Tap here to download & install directly inside SmartComm"
                setTextColor(Color.parseColor("#E2F1FF"))
                textSize = 11.5f
                gravity = Gravity.CENTER
                setPadding(0, UiHelpers.dp(this@MainActivity, 2), 0, 0)
            })
            updateUnit.addView(attachedBanner)
        }

        llSecurityList.addView(updateUnit)

        // Quietly run same-day / 7-day update banner check if due
        ForceUpdater.maybeCheckForBannerUpdateAsync(this) { found ->
            if (found != null && found.versionTag != availableUpdate?.versionTag && activeTab == ActiveTab.SECURITY && !isFinishing && !isDestroyed) {
                runOnUiThread { renderSecurityTab() }
            }
        }
    }

    private fun openNotificationSettings() {
        try {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            }
            startActivity(intent)
            Toast.makeText(this, "Enable Bubbles -> All conversations can bubble", Toast.LENGTH_LONG).show()
        } catch (_: Exception) {
            Toast.makeText(this, "Open Android Settings > Apps > SmartComm > Notifications", Toast.LENGTH_LONG).show()
        }
    }

    private fun createDarkButton(label: String, hexColor: String, onClick: () -> Unit): TextView {
        val fill = if (hexColor == "#1E2530") Color.parseColor(ChristmasTheme.CARD_DARK) else Color.parseColor(hexColor)
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
            background = SnowCapCardDrawable(
                this@MainActivity,
                fillColor = fill,
                strokeColor = Color.parseColor(ChristmasTheme.CARD_STROKE),
                cornerDp = 15f,
                showSnowCap = (hexColor == "#1E2530" || hexColor == "#0F5E4D" || hexColor == ChristmasTheme.BLOSSOM_CORAL)
            )
            val pad = UiHelpers.dp(this@MainActivity, 14)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, 0, 0, UiHelpers.dp(this@MainActivity, 10))
            }
            setOnClickListener { onClick() }
        }
    }

    private fun renderStatusTab(forceRebuild: Boolean = true) {
        val renderKey = "$searchQuery"
        if (!forceRebuild && !statusDirty && lastStatusRenderedKey == renderKey && llStatusList.childCount > 0) {
            return
        }
        statusDirty = false
        lastStatusRenderedKey = renderKey
        val gen = statusRenderGen.incrementAndGet()
        llStatusList.removeAllViews()

        val online = MediaRelayHelper.isDataAvailable(this)
        if (!online) {
            val offlineCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                background = UiHelpers.makeRoundedDrawable(
                    this@MainActivity,
                    Color.parseColor(ChristmasTheme.CARD_DARK),
                    18,
                    Color.parseColor("#475569")
                )
                val p = UiHelpers.dp(this@MainActivity, 20)
                setPadding(p, p, p, p)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = UiHelpers.dp(this@MainActivity, 8) }
            }
            val tvTitle = TextView(this).apply {
                text = "Status Unavailable Offline"
                setTextColor(Color.WHITE)
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
            }
            val tvDesc = TextView(this).apply {
                text = "Turn on mobile data or Wi-Fi to post or view 24-hour Status updates. Standard SMS messages and phone calls continue working normally offline."
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 13f
                gravity = Gravity.CENTER
                setPadding(0, UiHelpers.dp(this@MainActivity, 8), 0, UiHelpers.dp(this@MainActivity, 14))
            }
            val btnRetry = createDarkButton("Refresh Connection", "#1E293B") { renderStatusTab() }
            offlineCard.addView(tvTitle)
            offlineCard.addView(tvDesc)
            offlineCard.addView(btnRetry)
            llStatusList.addView(offlineCard)
            return
        }

        // Online: My Status Action Card
        val myStatusCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiHelpers.makeRoundedDrawable(
                this@MainActivity,
                Color.parseColor(ChristmasTheme.CARD_DARK),
                18,
                Color.parseColor(ChristmasTheme.BLOSSOM_PINK)
            )
            val p = UiHelpers.dp(this@MainActivity, 14)
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiHelpers.dp(this@MainActivity, 12) }
            setOnClickListener { showPostStatusChooser() }
        }
        val plusBadge = TextView(this).apply {
            text = "+"
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = UiHelpers.makeCircleDrawable(Color.parseColor(ChristmasTheme.BLOSSOM_CORAL))
            layoutParams = LinearLayout.LayoutParams(
                UiHelpers.dp(this@MainActivity, 42),
                UiHelpers.dp(this@MainActivity, 42)
            ).apply { marginEnd = UiHelpers.dp(this@MainActivity, 12) }
        }
        val myMeta = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        myMeta.addView(TextView(this).apply {
            text = "My Status (${StatusHubManager.getDisplayName(this@MainActivity)})"
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
        })
        myMeta.addView(TextView(this).apply {
            text = "Tap to post Text, Photo, or Video • Data Saver: zero auto-download"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11.5f
        })
        myStatusCard.addView(plusBadge)
        myStatusCard.addView(myMeta)
        llStatusList.addView(myStatusCard)

        val loadingTv = TextView(this).apply {
            text = "Checking status list (metadata only)..."
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, UiHelpers.dp(this@MainActivity, 16), 0, 0)
        }
        llStatusList.addView(loadingTv)

        networkExecutor.execute {
            val (ok, statuses) = StatusHubManager.fetchStatusFeedSync(this, forceRefresh = forceRebuild)
            mainHandler.post {
                if (isFinishing || isDestroyed || activeTab != ActiveTab.STATUS || statusRenderGen.get() != gen) return@post
                llStatusList.removeView(loadingTv)
                if (!ok) {
                    addEmptyMessage("Could not load status list right now. Check your data connection.", llStatusList)
                    return@post
                }
                if (statuses.isEmpty()) {
                    addEmptyMessage("No active 24-hour statuses yet. Tap 'My Status' above to share your first update!", llStatusList)
                    return@post
                }

                val myDeviceId = SmartCommIdentity.getOrCreateDeviceId(this)
                val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
                val filteredStatuses = if (searchQuery.isBlank()) {
                    statuses
                } else {
                    statuses.filter {
                        it.displayName.contains(searchQuery, ignoreCase = true) ||
                            it.caption.contains(searchQuery, ignoreCase = true)
                    }
                }
                if (filteredStatuses.isEmpty()) {
                    addEmptyMessage("No status updates match \"$searchQuery\".", llStatusList)
                    return@post
                }
                for (st in filteredStatuses) {
                    val isMine = st.deviceId == myDeviceId
                    val cached = if (st.mediaType != "text") {
                        StatusHubManager.findCachedStatusMedia(this, st.id, st.fileName) != null
                    } else {
                        true
                    }

                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        background = UiHelpers.makeRoundedDrawable(
                            this@MainActivity,
                            Color.parseColor(ChristmasTheme.CARD_DARK),
                            16,
                            Color.parseColor(if (isMine) ChristmasTheme.HOLLY_EMERALD else ChristmasTheme.CARD_STROKE)
                        )
                        val p = UiHelpers.dp(this@MainActivity, 12)
                        setPadding(p, p, p, p)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = UiHelpers.dp(this@MainActivity, 9) }
                        setOnClickListener {
                            val i = Intent(this@MainActivity, StatusViewerActivity::class.java).apply {
                                putExtra(StatusViewerActivity.EXTRA_ID, st.id)
                                putExtra(StatusViewerActivity.EXTRA_DEVICE_ID, st.deviceId)
                                putExtra(StatusViewerActivity.EXTRA_NAME, st.displayName)
                                putExtra(StatusViewerActivity.EXTRA_TYPE, st.mediaType)
                                putExtra(StatusViewerActivity.EXTRA_CAPTION, st.caption)
                                putExtra(StatusViewerActivity.EXTRA_BG, st.bgColor)
                                putExtra(StatusViewerActivity.EXTRA_URL, st.mediaUrl)
                                putExtra(StatusViewerActivity.EXTRA_SIZE, st.mediaSizeBytes)
                                putExtra(StatusViewerActivity.EXTRA_FILENAME, st.fileName)
                                putExtra(StatusViewerActivity.EXTRA_CREATED, st.createdAtMs)
                            }
                            startActivity(i)
                        }
                    }

                    val ring = TextView(this).apply {
                        text = UiHelpers.initialFor(st.displayName)
                        textSize = 16f
                        setTextColor(Color.WHITE)
                        gravity = Gravity.CENTER
                        background = UiHelpers.makeRoundedDrawable(
                            this@MainActivity,
                            UiHelpers.avatarColorFor(st.displayName),
                            22,
                            Color.parseColor(if (cached) ChristmasTheme.HOLLY_EMERALD else ChristmasTheme.BLOSSOM_PINK)
                        )
                        layoutParams = LinearLayout.LayoutParams(
                            UiHelpers.dp(this@MainActivity, 44),
                            UiHelpers.dp(this@MainActivity, 44)
                        ).apply { marginEnd = UiHelpers.dp(this@MainActivity, 12) }
                    }

                    val infoCol = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    infoCol.addView(TextView(this).apply {
                        text = if (isMine) "${st.displayName} (You)" else st.displayName
                        setTextColor(Color.WHITE)
                        textSize = 15f
                        typeface = Typeface.DEFAULT_BOLD
                    })

                    val sizeTag = StatusHubManager.formatBytes(st.mediaSizeBytes)
                    val subtitle = when (st.mediaType) {
                        "video" -> if (cached) "🎬 Video Clip • Saved in cache • Tap to play" else "🎬 Video Clip ${if (sizeTag.isNotBlank()) "($sizeTag) " else ""}• Tap to download"
                        "photo" -> if (cached) "🖼 Photo • Saved in cache • Tap to view" else "🖼 Photo ${if (sizeTag.isNotBlank()) "($sizeTag) " else ""}• Tap to download"
                        else -> "📝 ${st.caption.take(56)}"
                    }
                    infoCol.addView(TextView(this).apply {
                        text = subtitle
                        setTextColor(Color.parseColor(if (cached) "#6EE7B7" else "#93C5FD"))
                        textSize = 12f
                        isSingleLine = true
                    })

                    val timeTv = TextView(this).apply {
                        text = fmt.format(Date(st.createdAtMs))
                        setTextColor(Color.parseColor("#94A3B8"))
                        textSize = 11f
                        setPadding(UiHelpers.dp(this@MainActivity, 8), 0, 0, 0)
                    }

                    row.addView(ring)
                    row.addView(infoCol)
                    row.addView(timeTv)
                    llStatusList.addView(row)
                }
            }
        }
    }

    private fun showPostStatusChooser() {
        if (!MediaRelayHelper.isDataAvailable(this)) {
            Toast.makeText(this, "Connect mobile data or Wi-Fi to post Status", Toast.LENGTH_LONG).show()
            return
        }
        val options = arrayOf(
            "📝 Post Festive Text Status",
            "🖼 Post Photo Status (Online)",
            "🎬 Post Video Clip Status (Max 15 MB)",
            "✏ Change My Status Display Name"
        )
        AlertDialog.Builder(this)
            .setTitle("Post 24-Hour Status")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showTextStatusDialog()
                    1 -> statusPhotoPicker.launch("image/*")
                    2 -> statusVideoPicker.launch("video/*")
                    3 -> showEditStatusNameDialog()
                }
            }
            .show()
    }

    private fun showTextStatusDialog() {
        val et = EditText(this).apply {
            hint = "Write a daily status update..."
            ChatBubbleEnhancer.attachSentenceAutoCap(this)
            minLines = 3
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(44, 20, 44, 10)
            addView(et)
        }
        AlertDialog.Builder(this)
            .setTitle("Post Text Status")
            .setView(box)
            .setPositiveButton("Post") { _, _ ->
                val text = et.text.toString().trim()
                if (text.isBlank()) return@setPositiveButton
                Toast.makeText(this, "Posting status...", Toast.LENGTH_SHORT).show()
                networkExecutor.execute {
                    val (ok, msg) = StatusHubManager.postTextStatusSync(this, text, "#1B2A41")
                    mainHandler.post {
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                        if (ok && activeTab == ActiveTab.STATUS) renderStatusTab()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun promptStatusCaptionAndPost(uri: Uri, mediaType: String) {
        val et = EditText(this).apply {
            hint = "Optional caption..."
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(44, 20, 44, 10)
            addView(et)
        }
        AlertDialog.Builder(this)
            .setTitle(if (mediaType == "video") "Post Video Status" else "Post Photo Status")
            .setView(box)
            .setPositiveButton("Upload & Post") { _, _ ->
                val cap = et.text.toString().trim()
                Toast.makeText(this, "Uploading $mediaType status...", Toast.LENGTH_LONG).show()
                networkExecutor.execute {
                    val (ok, msg) = StatusHubManager.postMediaStatusSync(this, uri, mediaType, cap)
                    mainHandler.post {
                        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                        if (ok && activeTab == ActiveTab.STATUS) renderStatusTab()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showEditStatusNameDialog() {
        val et = EditText(this).apply {
            hint = "Your Status Display Name"
            setText(StatusHubManager.getDisplayName(this@MainActivity))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(44, 20, 44, 10)
            addView(et)
        }
        AlertDialog.Builder(this)
            .setTitle("Status Display Name")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                StatusHubManager.saveDisplayName(this, et.text.toString())
                if (activeTab == ActiveTab.STATUS) renderStatusTab()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun buildCherishingBlossomMainUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = WinterNightBackgroundDrawable()
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // 1. Cherishing Blossom Top Brand Header ("SmartComm ✿" + "● Online" pill + "+")
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                UiHelpers.dp(this@MainActivity, 16),
                UiHelpers.dp(this@MainActivity, 16),
                UiHelpers.dp(this@MainActivity, 16),
                UiHelpers.dp(this@MainActivity, 8)
            )
        }
        val tvTitle = TextView(this).apply {
            text = "SmartComm"
            setTextColor(Color.WHITE)
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
        }
        val sprig = BlossomSprigView(this, 30, 24).apply {
            layoutParams = LinearLayout.LayoutParams(
                UiHelpers.dp(this@MainActivity, 30),
                UiHelpers.dp(this@MainActivity, 24)
            ).apply { marginStart = UiHelpers.dp(this@MainActivity, 4) }
        }
        val headerSpacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }
        tvHeaderOnlinePill = TextView(this).apply {
            text = "● Online"
            textSize = 11.5f
            setPadding(
                UiHelpers.dp(this@MainActivity, 11),
                UiHelpers.dp(this@MainActivity, 5),
                UiHelpers.dp(this@MainActivity, 11),
                UiHelpers.dp(this@MainActivity, 5)
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = UiHelpers.dp(this@MainActivity, 8) }
            setOnClickListener {
                updateHeaderOnlineBadge()
                Toast.makeText(
                    this@MainActivity,
                    if (MediaRelayHelper.isDataAvailable(this@MainActivity)) "Online • Media, Status & SMS ready"
                    else "Offline • Standard SMS & Calls ready",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        btnQuickAction = TextView(this).apply {
            text = "+"
            textSize = 19f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = UiHelpers.makeRoundedDrawable(
                this@MainActivity,
                Color.parseColor("#142638"),
                14,
                Color.parseColor(ChristmasTheme.ICE_CYAN)
            )
            layoutParams = LinearLayout.LayoutParams(
                UiHelpers.dp(this@MainActivity, 36),
                UiHelpers.dp(this@MainActivity, 34)
            )
        }
        headerRow.addView(tvTitle)
        sprig.visibility = if (SmartThemeEngine.getAppTheme(this) in setOf(SmartThemeEngine.APP_CHRISTMAS, SmartThemeEngine.APP_NEW_YEAR)) View.VISIBLE else View.GONE
        headerRow.addView(sprig)
        headerRow.addView(headerSpacer)
        headerRow.addView(tvHeaderOnlinePill)
        headerRow.addView(btnQuickAction)
        root.addView(headerRow)

        // 1b. WhatsApp-Style Dual Profile Switcher Bar (Visible whenever a 2nd phone is linked!)
        llProfileSwitcherBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(
                    UiHelpers.dp(this@MainActivity, 14),
                    0,
                    UiHelpers.dp(this@MainActivity, 14),
                    UiHelpers.dp(this@MainActivity, 6)
                )
            }
        }
        btnProfileLocal = TextView(this).apply {
            text = "📱 This Phone"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            isSingleLine = true
            setPadding(UiHelpers.dp(this@MainActivity, 9), UiHelpers.dp(this@MainActivity, 4), UiHelpers.dp(this@MainActivity, 9), UiHelpers.dp(this@MainActivity, 4))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = UiHelpers.dp(this@MainActivity, 6)
            }
            setOnClickListener {
                if (viewingRemoteProfile) {
                    viewingRemoteProfile = false
                    mainHandler.removeCallbacks(remotePollRunnable)
                    LinkedDevicesManager.setOnDemandViewingActive(this@MainActivity, false)
                    updateProfileSwitcherUi()
                    refreshCurrentTab(forceRebuild = true)
                }
            }
        }
        btnProfileRemote = TextView(this).apply {
            text = "🔗 Linked Phone"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            isSingleLine = true
            setPadding(UiHelpers.dp(this@MainActivity, 9), UiHelpers.dp(this@MainActivity, 4), UiHelpers.dp(this@MainActivity, 9), UiHelpers.dp(this@MainActivity, 4))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = UiHelpers.dp(this@MainActivity, 6)
            }
            setOnClickListener {
                if (!viewingRemoteProfile) {
                    viewingRemoteProfile = true
                    LinkedDevicesManager.setOnDemandViewingActive(this@MainActivity, true)
                    updateProfileSwitcherUi()
                    refreshCurrentTab(forceRebuild = true)
                    mainHandler.removeCallbacks(remotePollRunnable)
                    mainHandler.post(remotePollRunnable)
                }
            }
        }
        btnProfileSyncNow = TextView(this).apply {
            text = "↻"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(ChristmasTheme.WARM_GOLD))
            gravity = Gravity.CENTER
            background = UiHelpers.makeRoundedDrawable(this@MainActivity, Color.parseColor(ChristmasTheme.CARD_DARK), 14, Color.parseColor(ChristmasTheme.CARD_STROKE))
            layoutParams = LinearLayout.LayoutParams(UiHelpers.dp(this@MainActivity, 30), UiHelpers.dp(this@MainActivity, 27))
            setOnClickListener {
                Toast.makeText(this@MainActivity, "Syncing linked phone...", Toast.LENGTH_SHORT).show()
                LinkedDevicesManager.setOnDemandViewingActive(this@MainActivity, true)
                LinkedDevicesManager.triggerBackgroundSyncNow(this@MainActivity, force = true) { _, msg ->
                    if (!viewingRemoteProfile) LinkedDevicesManager.setOnDemandViewingActive(this@MainActivity, false)
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                    updateProfileSwitcherUi()
                    refreshCurrentTab(forceRebuild = true)
                }
            }
        }
        llProfileSwitcherBar.addView(btnProfileLocal)
        llProfileSwitcherBar.addView(btnProfileRemote)
        llProfileSwitcherBar.addView(btnProfileSyncNow)
        // 2. Frosted Dark Search Bar Container (Shown on Calls, Chats, Status, Groups; HIDDEN on Security)
        searchContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiHelpers.makeRoundedDrawable(
                this@MainActivity,
                Color.parseColor(ChristmasTheme.SEARCH_BG),
                22,
                Color.parseColor(ChristmasTheme.CARD_STROKE)
            )
            setPadding(
                UiHelpers.dp(this@MainActivity, 14),
                UiHelpers.dp(this@MainActivity, 2),
                UiHelpers.dp(this@MainActivity, 14),
                UiHelpers.dp(this@MainActivity, 2)
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                UiHelpers.dp(this@MainActivity, 44)
            ).apply {
                setMargins(
                    UiHelpers.dp(this@MainActivity, 14),
                    UiHelpers.dp(this@MainActivity, 2),
                    UiHelpers.dp(this@MainActivity, 14),
                    UiHelpers.dp(this@MainActivity, 8)
                )
            }
        }
        val tvSearchIcon = TextView(this).apply {
            text = "🔍"
            textSize = 13f
            alpha = 0.72f
            setPadding(0, 0, UiHelpers.dp(this@MainActivity, 8), 0)
        }
        etSearch = object : EditText(this) {
            override fun onKeyPreIme(keyCode: Int, event: KeyEvent?): Boolean {
                if (keyCode == KeyEvent.KEYCODE_BACK && (isSearchActive() || hasFocus())) {
                    if (event?.action == KeyEvent.ACTION_DOWN) {
                        return true // Consume DOWN so Activity never tracks an app-exit back gesture
                    }
                    if (event?.action == KeyEvent.ACTION_UP) {
                        clearSearchAndRestoreNormalView()
                        return true // Fully consumed: clears search, hides keyboard, restores normal page without closing app!
                    }
                }
                return super.onKeyPreIme(keyCode, event)
            }
        }.apply {
            hint = "Search calls & contacts..."
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#7D8DA6"))
            textSize = 14f
            background = null
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    try {
                        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                        imm?.hideSoftInputFromWindow(windowToken, 0)
                    } catch (_: Exception) {
                    }
                    clearFocus()
                    updateSearchBackState()
                    true
                } else {
                    false
                }
            }
        }
        btnClearSearch = TextView(this).apply {
            text = "✕"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = UiHelpers.makeRoundedDrawable(
                this@MainActivity,
                Color.parseColor("#2D425E"),
                15,
                Color.parseColor(ChristmasTheme.ICE_CYAN)
            )
            layoutParams = LinearLayout.LayoutParams(
                UiHelpers.dp(this@MainActivity, 28),
                UiHelpers.dp(this@MainActivity, 28)
            ).apply {
                marginStart = UiHelpers.dp(this@MainActivity, 8)
            }
            visibility = View.GONE
            setOnClickListener { clearSearchAndRestoreNormalView() }
        }
        searchContainer.addView(tvSearchIcon)
        searchContainer.addView(etSearch)
        searchContainer.addView(btnClearSearch)
        root.addView(searchContainer)
        root.addView(llProfileSwitcherBar)

        // 3. Top Tab Strip in EXACT Order: CALLS | CHATS | STATUS | GROUPS | SECURITY
        val topTabStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(
                UiHelpers.dp(this@MainActivity, 6),
                UiHelpers.dp(this@MainActivity, 2),
                UiHelpers.dp(this@MainActivity, 6),
                UiHelpers.dp(this@MainActivity, 2)
            )
        }

        fun makeTopTabCell(label: String): Pair<TextView, ActiveTabBlossomUnderlineView> {
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val tv = TextView(this).apply {
                text = label
                textSize = 11.5f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                isSingleLine = true
                setPadding(0, UiHelpers.dp(this@MainActivity, 4), 0, UiHelpers.dp(this@MainActivity, 2))
            }
            val underline = ActiveTabBlossomUnderlineView(this).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiHelpers.dp(this@MainActivity, 14))
            }
            col.addView(tv)
            col.addView(underline)
            topTabStrip.addView(col)
            return Pair(tv, underline)
        }

        val (tc, icInd) = makeTopTabCell("CALLS")
        val (tm, imInd) = makeTopTabCell("CHATS")
        val (ts, isInd) = makeTopTabCell("STATUS")
        val (tg, igInd) = makeTopTabCell("GROUPS")
        val (tsec, isecInd) = makeTopTabCell("SECURITY")
        tabCalls = tc; indCalls = icInd
        tabMessages = tm; indMessages = imInd
        tabStatus = ts; indStatus = isInd
        tabGroups = tg; indGroups = igInd
        tabSecurity = tsec; indSecurity = isecInd
        root.addView(topTabStrip)

        // Subtle frosted divider under top tab strip
        root.addView(View(this).apply {
            setBackgroundColor(Color.parseColor("#1E2E46"))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiHelpers.dp(this@MainActivity, 1))
        })

        // 4. Center Content Area (ScrollView + Contacts Directory + Floating Calls-Only Bar)
        val contentFrame = android.widget.FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        val mainColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        hsvFilters = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(
                UiHelpers.dp(this@MainActivity, 14),
                UiHelpers.dp(this@MainActivity, 8),
                UiHelpers.dp(this@MainActivity, 14),
                UiHelpers.dp(this@MainActivity, 4)
            )
            clipToPadding = false
        }
        llFilterBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        hsvFilters.addView(llFilterBar)
        mainColumn.addView(hsvFilters)

        hsvFrequent = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(
                UiHelpers.dp(this@MainActivity, 14),
                UiHelpers.dp(this@MainActivity, 4),
                UiHelpers.dp(this@MainActivity, 14),
                UiHelpers.dp(this@MainActivity, 6)
            )
            clipToPadding = false
        }
        llFrequentContacts = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        hsvFrequent.addView(llFrequentContacts)
        mainColumn.addView(hsvFrequent)

        tabPagesHost = android.widget.FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        fun createTabPage(bottomPadDp: Int): Pair<ScrollView, LinearLayout> {
            val sv = ScrollView(this).apply {
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                isVerticalScrollBarEnabled = false
                visibility = View.GONE
            }
            val ll = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(
                    UiHelpers.dp(this@MainActivity, 14),
                    UiHelpers.dp(this@MainActivity, 8),
                    UiHelpers.dp(this@MainActivity, 14),
                    UiHelpers.dp(this@MainActivity, bottomPadDp)
                )
            }
            sv.addView(ll)
            tabPagesHost.addView(sv)
            return Pair(sv, ll)
        }

        val (pCallsSv, pCallsLl) = createTabPage(86)
        val (pMsgSv, pMsgLl) = createTabPage(24)
        val (pStatusSv, pStatusLl) = createTabPage(24)
        val (pGroupsSv, pGroupsLl) = createTabPage(24)
        val (pSecSv, pSecLl) = createTabPage(24)
        svCallsPage = pCallsSv; llCallsList = pCallsLl
        svMessagesPage = pMsgSv; llMessagesList = pMsgLl
        svStatusPage = pStatusSv; llStatusList = pStatusLl
        svGroupsPage = pGroupsSv; llGroupsList = pGroupsLl
        svSecurityPage = pSecSv; llSecurityList = pSecLl

        svMainContent = svCallsPage
        llMainList = llCallsList
        svCallsPage.visibility = View.VISIBLE
        mainColumn.addView(tabPagesHost)

        // Contacts Directory Container (shown for Contacts / Favorites sub-modes in Calls)
        llContactsDirectoryContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            setPadding(
                UiHelpers.dp(this@MainActivity, 14),
                UiHelpers.dp(this@MainActivity, 8),
                UiHelpers.dp(this@MainActivity, 14),
                UiHelpers.dp(this@MainActivity, 72)
            )
        }
        val dirTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiHelpers.dp(this@MainActivity, 8)
            }
        }
        tvContactsCountHeader = TextView(this).apply {
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        btnAddNewContactInline = TextView(this).apply {
            text = "+ New Contact"
            setTextColor(Color.WHITE)
            textSize = 12f
            background = UiHelpers.makeRoundedDrawable(this@MainActivity, Color.parseColor("#1D3354"), 14, Color.parseColor(ChristmasTheme.ICE_CYAN))
            setPadding(
                UiHelpers.dp(this@MainActivity, 12),
                UiHelpers.dp(this@MainActivity, 6),
                UiHelpers.dp(this@MainActivity, 12),
                UiHelpers.dp(this@MainActivity, 6)
            )
        }
        dirTop.addView(tvContactsCountHeader)
        dirTop.addView(btnAddNewContactInline)
        lvContactsDirectory = ListView(this).apply {
            divider = null
            dividerHeight = UiHelpers.dp(this@MainActivity, 6)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        llContactsDirectoryContainer.addView(dirTop)
        llContactsDirectoryContainer.addView(lvContactsDirectory)
        mainColumn.addView(llContactsDirectoryContainer)

        contentFrame.addView(mainColumn)

        // Floating Bottom Bar (Calls Mode Pill + Dialpad FAB — STRICTLY VISIBLE ON CALLS TAB ONLY!)
        llFloatingBottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                UiHelpers.dp(this@MainActivity, 16),
                UiHelpers.dp(this@MainActivity, 6),
                UiHelpers.dp(this@MainActivity, 16),
                UiHelpers.dp(this@MainActivity, 10)
            )
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        }
        llCallModePill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiHelpers.makeRoundedDrawable(
                this@MainActivity,
                Color.parseColor("#152236"),
                26,
                Color.parseColor(ChristmasTheme.CARD_STROKE)
            )
            setPadding(
                UiHelpers.dp(this@MainActivity, 6),
                UiHelpers.dp(this@MainActivity, 4),
                UiHelpers.dp(this@MainActivity, 6),
                UiHelpers.dp(this@MainActivity, 4)
            )
        }
        fun makeModeIcon(resId: Int): ImageView = ImageView(this).apply {
            setImageResource(resId)
            val pad = UiHelpers.dp(this@MainActivity, 9)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(
                UiHelpers.dp(this@MainActivity, 42),
                UiHelpers.dp(this@MainActivity, 42)
            )
        }
        btnModeHistory = makeModeIcon(android.R.drawable.ic_menu_recent_history)
        btnModeContacts = makeModeIcon(android.R.drawable.ic_menu_myplaces)
        btnModeFavorites = makeModeIcon(android.R.drawable.btn_star_big_off)
        llCallModePill.addView(btnModeHistory)
        llCallModePill.addView(btnModeContacts)
        llCallModePill.addView(btnModeFavorites)

        val fabSpacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }
        btnDialpadFab = ImageView(this).apply {
            setImageDrawable(BlossomIconDrawable(this@MainActivity, BlossomIconType.DIALPAD, Color.WHITE))
            background = UiHelpers.makeRoundedDrawable(
                this@MainActivity,
                Color.parseColor(ChristmasTheme.HOLLY_EMERALD),
                20,
                Color.parseColor(ChristmasTheme.WARM_GOLD)
            )
            val pad = UiHelpers.dp(this@MainActivity, 12)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(
                UiHelpers.dp(this@MainActivity, 54),
                UiHelpers.dp(this@MainActivity, 54)
            )
        }
        llFloatingBottomBar.addView(llCallModePill)
        llFloatingBottomBar.addView(fabSpacer)
        llFloatingBottomBar.addView(btnDialpadFab)
        contentFrame.addView(llFloatingBottomBar)

        root.addView(contentFrame)

        // 5. Snow-Capped Bottom Icon Navigation Bar (EXACT Order: Calls | Chats | Status | Groups | Security)
        val bottomNav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#0D1524"))
            setPadding(
                UiHelpers.dp(this@MainActivity, 6),
                UiHelpers.dp(this@MainActivity, 14),
                UiHelpers.dp(this@MainActivity, 6),
                UiHelpers.dp(this@MainActivity, 10)
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                UiHelpers.dp(this@MainActivity, 68)
            )
        }

        fun makeBottomNavTab(label: String, tabTarget: ActiveTab): Pair<View, TextView> {
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                setOnClickListener { switchTab(tabTarget) }
            }
            val icon = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    UiHelpers.dp(this@MainActivity, 26),
                    UiHelpers.dp(this@MainActivity, 26)
                )
            }
            val tv = TextView(this).apply {
                text = label
                textSize = 10.5f
                gravity = Gravity.CENTER
                setPadding(0, UiHelpers.dp(this@MainActivity, 3), 0, 0)
            }
            col.addView(icon)
            col.addView(tv)
            bottomNav.addView(col)
            return Pair(icon, tv)
        }

        val (ncI, ncL) = makeBottomNavTab("Calls", ActiveTab.CALLS)
        val (nchI, nchL) = makeBottomNavTab("Chats", ActiveTab.MESSAGES)
        val (nsI, nsL) = makeBottomNavTab("Status", ActiveTab.STATUS)
        val (ngI, ngL) = makeBottomNavTab("Groups", ActiveTab.GROUPS)
        val (nsecI, nsecL) = makeBottomNavTab("Security", ActiveTab.SECURITY)
        navCallsIcon = ncI; navCallsLabel = ncL
        navChatsIcon = nchI; navChatsLabel = nchL
        navStatusIcon = nsI; navStatusLabel = nsL
        navGroupsIcon = ngI; navGroupsLabel = ngL
        navSecurityIcon = nsecI; navSecurityLabel = nsecL

        root.addView(bottomNav)
        setContentView(root)
        updateHeaderOnlineBadge()
    }

    private fun addCompactStatusStripToChats(targetList: LinearLayout = llMessagesList) {
        val online = MediaRelayHelper.isDataAvailable(this)
        if (!online) return

        // Compact frosted "My Status" card matching 119873.jpg (zero auto-download)
        val myCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = SnowCapCardDrawable(
                this@MainActivity,
                Color.parseColor(ChristmasTheme.CARD_DARK),
                Color.parseColor(ChristmasTheme.CARD_STROKE),
                cornerDp = 16f,
                showSnowCap = false
            )
            val p = UiHelpers.dp(this@MainActivity, 12)
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiHelpers.dp(this@MainActivity, 10) }
            setOnClickListener { showPostStatusChooser() }
        }
        val plusOrb = TextView(this).apply {
            text = "+"
            textSize = 18f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = UiHelpers.makeRoundedDrawable(
                this@MainActivity,
                Color.parseColor("#1D2C44"),
                20,
                Color.parseColor(ChristmasTheme.CARD_STROKE)
            )
            layoutParams = LinearLayout.LayoutParams(
                UiHelpers.dp(this@MainActivity, 38),
                UiHelpers.dp(this@MainActivity, 38)
            ).apply { marginEnd = UiHelpers.dp(this@MainActivity, 12) }
        }
        val myMeta = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        myMeta.addView(TextView(this).apply {
            text = "My Status"
            setTextColor(Color.WHITE)
            textSize = 14.5f
            typeface = Typeface.DEFAULT_BOLD
        })
        myMeta.addView(TextView(this).apply {
            text = "Tap to view (Data Saver) • Zero auto-download"
            setTextColor(Color.parseColor(ChristmasTheme.TEXT_MUTED))
            textSize = 11f
        })
        val openAll = TextView(this).apply {
            text = "›"
            textSize = 20f
            setTextColor(Color.parseColor(ChristmasTheme.BLOSSOM_PINK))
            setPadding(UiHelpers.dp(this@MainActivity, 8), 0, UiHelpers.dp(this@MainActivity, 4), 0)
            setOnClickListener { switchTab(ActiveTab.STATUS) }
        }
        myCard.addView(plusOrb)
        myCard.addView(myMeta)
        myCard.addView(openAll)
        targetList.addView(myCard)

        // Horizontal Blossom Status Rings preview (metadata-only fetch, zero auto-download)
        val hsvRings = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiHelpers.dp(this@MainActivity, 10) }
            visibility = View.GONE
        }
        val ringRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        hsvRings.addView(ringRow)
        targetList.addView(hsvRings)

        val snapGen = messagesRenderGen.get()
        networkExecutor.execute {
            val (ok, statuses) = StatusHubManager.fetchStatusFeedSync(this)
            if (!ok || statuses.isEmpty()) return@execute
            mainHandler.post {
                if (isFinishing || isDestroyed || messagesRenderGen.get() != snapGen) return@post
                ringRow.removeAllViews()
                val statusRingPalette = intArrayOf(
                    Color.parseColor(ChristmasTheme.HOLLY_EMERALD),
                    Color.parseColor(ChristmasTheme.WARM_GOLD),
                    Color.parseColor(ChristmasTheme.ICE_CYAN)
                )
                for ((stIdx, st) in statuses.take(10).withIndex()) {
                    val item = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_HORIZONTAL
                        layoutParams = LinearLayout.LayoutParams(
                            UiHelpers.dp(this@MainActivity, 68),
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { marginEnd = UiHelpers.dp(this@MainActivity, 8) }
                        setOnClickListener {
                            val i = Intent(this@MainActivity, StatusViewerActivity::class.java).apply {
                                putExtra(StatusViewerActivity.EXTRA_ID, st.id)
                                putExtra(StatusViewerActivity.EXTRA_DEVICE_ID, st.deviceId)
                                putExtra(StatusViewerActivity.EXTRA_NAME, st.displayName)
                                putExtra(StatusViewerActivity.EXTRA_TYPE, st.mediaType)
                                putExtra(StatusViewerActivity.EXTRA_CAPTION, st.caption)
                                putExtra(StatusViewerActivity.EXTRA_BG, st.bgColor)
                                putExtra(StatusViewerActivity.EXTRA_URL, st.mediaUrl)
                                putExtra(StatusViewerActivity.EXTRA_SIZE, st.mediaSizeBytes)
                                putExtra(StatusViewerActivity.EXTRA_FILENAME, st.fileName)
                                putExtra(StatusViewerActivity.EXTRA_CREATED, st.createdAtMs)
                            }
                            startActivity(i)
                        }
                    }
                    val ring = TextView(this).apply {
                        text = UiHelpers.initialFor(st.displayName)
                        setTextColor(Color.WHITE)
                        textSize = 18f
                        gravity = Gravity.CENTER
                        background = BlossomRingDrawable(
                            this@MainActivity,
                            UiHelpers.avatarColorFor(st.displayName),
                            ringWidthDp = 2.8f,
                            showBlossomBadge = false,
                            ringAccentColor = statusRingPalette[stIdx % statusRingPalette.size]
                        )
                        layoutParams = LinearLayout.LayoutParams(
                            UiHelpers.dp(this@MainActivity, 54),
                            UiHelpers.dp(this@MainActivity, 54)
                        )
                    }
                    val lbl = TextView(this).apply {
                        text = st.displayName.split(" ").firstOrNull() ?: st.displayName
                        setTextColor(Color.parseColor("#E2E8F0"))
                        textSize = 11f
                        isSingleLine = true
                        gravity = Gravity.CENTER
                        setPadding(0, UiHelpers.dp(this@MainActivity, 4), 0, 0)
                    }
                    item.addView(ring)
                    item.addView(lbl)
                    ringRow.addView(item)
                }
                hsvRings.visibility = View.VISIBLE
            }
        }
    }

    private fun renderArchivedMessagesInList(archived: List<ChatMessage>, query: String, targetList: LinearLayout = llMessagesList) {
        val filtered = if (query.isBlank()) {
            archived
        } else {
            archived.filter {
                it.sender.contains(query, ignoreCase = true) ||
                    it.body.contains(query, ignoreCase = true) ||
                    ContactAndCallStore.resolveContactName(this, it.sender).contains(query, ignoreCase = true)
            }
        }
        if (filtered.isEmpty()) {
            addEmptyMessage("No archived messages yet.\nLong-tap any message inside a chat and select 'Archive Message' to store it here.", targetList)
            return
        }
        val fmt = SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault())
        for (msg in filtered) {
            val contactName = ContactAndCallStore.resolveContactName(this, msg.sender)
            val display = SmsCrypto.resolveForDisplay(this, msg.sender, msg.body)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = SnowCapCardDrawable(
                    this@MainActivity,
                    Color.parseColor(ChristmasTheme.CARD_DARK),
                    Color.parseColor(ChristmasTheme.CARD_STROKE),
                    cornerDp = 16f,
                    showSnowCap = true
                )
                val p = UiHelpers.dp(this@MainActivity, 14)
                setPadding(p, p, p, p)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = UiHelpers.dp(this@MainActivity, 10) }
                setOnClickListener {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Archived • $contactName")
                        .setItems(arrayOf("Restore to Chat", "Delete Permanently")) { _, which ->
                            if (which == 0) {
                                MessageStore.unarchiveMessage(this@MainActivity, msg)
                                Toast.makeText(this@MainActivity, "Restored to $contactName", Toast.LENGTH_SHORT).show()
                            } else {
                                MessageStore.deleteArchivedMessage(this@MainActivity, msg.id)
                                Toast.makeText(this@MainActivity, "Deleted from Archive", Toast.LENGTH_SHORT).show()
                            }
                            renderMessagesTab()
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            }
            card.addView(TextView(this).apply {
                text = "$contactName  •  ${fmt.format(Date(msg.timestamp))}"
                setTextColor(Color.parseColor(ChristmasTheme.BLOSSOM_PINK))
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
            })
            card.addView(TextView(this).apply {
                text = formatThreadPreview(display.displayText)
                setTextColor(Color.WHITE)
                textSize = 14f
                setPadding(0, UiHelpers.dp(this@MainActivity, 5), 0, 0)
            })
            targetList.addView(card)
        }
    }

    private fun updateProfileSwitcherUi() {
        if (!::llProfileSwitcherBar.isInitialized) return
        val linked = LinkedDevicesManager.isLinked(this)
        if (!linked) {
            viewingRemoteProfile = false
            llProfileSwitcherBar.visibility = View.GONE
            return
        }
        llProfileSwitcherBar.visibility = View.VISIBLE
        btnProfileLocal.text = "📱 ${LinkedDevicesManager.getLocalLabel(this)}"
        btnProfileRemote.text = "🔗 ${LinkedDevicesManager.getRemoteLabel(this)}"

        val activeBg = Color.parseColor("#1D2D4D")
        val inactiveBg = Color.parseColor(ChristmasTheme.CARD_DARK)
        val goldStroke = Color.parseColor(ChristmasTheme.WARM_GOLD)
        val dimStroke = Color.parseColor(ChristmasTheme.CARD_STROKE)

        btnProfileLocal.background = UiHelpers.makeRoundedDrawable(this, if (!viewingRemoteProfile) activeBg else inactiveBg, 14, if (!viewingRemoteProfile) goldStroke else dimStroke)
        btnProfileLocal.setTextColor(if (!viewingRemoteProfile) Color.WHITE else Color.parseColor("#94A3B8"))

        btnProfileRemote.background = UiHelpers.makeRoundedDrawable(this, if (viewingRemoteProfile) activeBg else inactiveBg, 14, if (viewingRemoteProfile) goldStroke else dimStroke)
        btnProfileRemote.setTextColor(if (viewingRemoteProfile) Color.parseColor("#FEF3C7") else Color.parseColor("#94A3B8"))
    }

    private fun renderRemoteMessagesProfile() {
        llMessagesList.removeAllViews()
        val snap = LinkedDevicesManager.getCachedRemoteSnapshot(this)
        val remoteName = LinkedDevicesManager.getRemoteLabel(this)
        val q = searchQuery.trim()

        llMessagesList.addView(TextView(this).apply {
            val stamp = if (snap != null && snap.updatedAtMs > 0L) SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(snap.updatedAtMs)) else "never"
            text = "🔗 Viewing $remoteName Chats (E2EE • Synced $stamp)"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(ChristmasTheme.WARM_GOLD))
            setPadding(UiHelpers.dp(this@MainActivity, 4), 0, 0, UiHelpers.dp(this@MainActivity, 10))
        })

        llMessagesList.addView(TextView(this).apply {
            text = "✉ New SMS via $remoteName's SIM"
            textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = UiHelpers.makeRoundedDrawable(this@MainActivity, Color.parseColor("#153254"), 14, Color.parseColor(ChristmasTheme.WARM_GOLD))
            val bp = UiHelpers.dp(this@MainActivity, 10); setPadding(bp, bp, bp, bp)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = UiHelpers.dp(this@MainActivity, 10) }
            setOnClickListener { LinkedDevicesManager.showNewRemoteSmsDialog(this@MainActivity) { refreshCurrentTab(forceRebuild = true) } }
        })

        if (snap == null || snap.threads.isEmpty()) {
            addEmptyMessage("No synced conversations from $remoteName yet.\nTap ↻ above or enable Away Standby on your other phone if it is charging or at home.", llMessagesList)
            return
        }

        val filtered = if (q.isBlank()) snap.threads else snap.threads.filter {
            it.displayName.contains(q, ignoreCase = true) || it.number.contains(q, ignoreCase = true) || it.lastPreview.contains(q, ignoreCase = true)
        }
        if (filtered.isEmpty()) {
            addEmptyMessage("No chats on $remoteName match \"$q\".", llMessagesList)
            return
        }

        val tf = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault())
        val isSnowTheme = SmartThemeEngine.getAppTheme(this) == SmartThemeEngine.APP_CHRISTMAS
        for (th in filtered) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = SnowCapCardDrawable(
                    this@MainActivity,
                    fillColor = Color.parseColor(ChristmasTheme.CARD_DARK),
                    strokeColor = Color.parseColor(ChristmasTheme.CARD_STROKE),
                    cornerDp = 16f,
                    showSnowCap = isSnowTheme
                )
                val p = UiHelpers.dp(this@MainActivity, 12); setPadding(p, p, p, p)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = UiHelpers.dp(this@MainActivity, 8)
                }
                setOnClickListener { LinkedDevicesManager.showRemoteThreadViewerDialog(this@MainActivity, th, remoteName) }
            }
            row.addView(TextView(this).apply {
                text = UiHelpers.initialFor(th.displayName); textSize = 16f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                background = UiHelpers.makeCircleDrawable(UiHelpers.avatarColorFor(th.displayName))
                layoutParams = LinearLayout.LayoutParams(UiHelpers.dp(this@MainActivity, 44), UiHelpers.dp(this@MainActivity, 44))
            })
            val mid = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = UiHelpers.dp(this@MainActivity, 12) }
            }
            val topLine = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            topLine.addView(TextView(this).apply {
                text = th.displayName; textSize = 15f; setTextColor(Color.WHITE); isSingleLine = true
                setTypeface(null, if (th.isUnread) Typeface.BOLD else Typeface.NORMAL)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            topLine.addView(TextView(this).apply {
                text = if (th.lastTimestamp > 0L) tf.format(Date(th.lastTimestamp)) else ""
                textSize = 11f
                setTextColor(if (th.isUnread) Color.parseColor("#7DD3FC") else Color.parseColor("#94A3B8"))
                setTypeface(null, if (th.isUnread) Typeface.BOLD else Typeface.NORMAL)
            })

            val botLine = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = UiHelpers.dp(this@MainActivity, 4)
                }
            }
            val lastMsg = th.messages.maxByOrNull { it.timestamp }
            val statusPrefix = if (lastMsg != null && !lastMsg.isIncoming) "${LinkedDevicesManager.statusBadgeForRemote(lastMsg.status)} • " else ""
            botLine.addView(TextView(this).apply {
                text = "$statusPrefix${th.lastPreview}"; textSize = 12.5f; isSingleLine = true
                setTextColor(if (th.isUnread) Color.WHITE else Color.parseColor("#9AA4B2"))
                setTypeface(null, if (th.isUnread) Typeface.BOLD else Typeface.NORMAL)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (th.isUnread) {
                val uCnt = th.unreadCount.coerceAtLeast(1).toString()
                val minSz = UiHelpers.dp(this@MainActivity, 21)
                val hPad = if (uCnt.length == 1) 0 else UiHelpers.dp(this@MainActivity, 6)
                botLine.addView(TextView(this).apply {
                    text = uCnt; textSize = 11f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.parseColor("#0B1320"))
                    gravity = Gravity.CENTER; minWidth = minSz; minHeight = minSz
                    background = UiHelpers.makeRoundedDrawable(this@MainActivity, Color.parseColor("#7DD3FC"), 14)
                    setPadding(hPad, 0, hPad, 0)
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, minSz).apply { marginStart = UiHelpers.dp(this@MainActivity, 10) }
                })
            }
            mid.addView(topLine)
            mid.addView(botLine)
            row.addView(mid)
            llMessagesList.addView(row)
        }
    }

    private fun renderRemoteCallsProfile() {
        llCallsList.removeAllViews()
        val snap = LinkedDevicesManager.getCachedRemoteSnapshot(this)
        val remoteName = LinkedDevicesManager.getRemoteLabel(this)
        val q = searchQuery.trim()

        llCallsList.addView(TextView(this).apply {
            val stamp = if (snap != null && snap.updatedAtMs > 0L) SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(snap.updatedAtMs)) else "never"
            text = "🔗 Viewing $remoteName Call Logs (E2EE • Synced $stamp)"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(ChristmasTheme.WARM_GOLD))
            setPadding(UiHelpers.dp(this@MainActivity, 4), 0, 0, UiHelpers.dp(this@MainActivity, 10))
        })

        if (snap == null || snap.calls.isEmpty()) {
            addEmptyMessage("No synced call logs from $remoteName yet.\nTap ↻ above to refresh.", llCallsList)
            return
        }

        val filtered = if (q.isBlank()) snap.calls else snap.calls.filter {
            it.name.contains(q, ignoreCase = true) || it.number.contains(q, ignoreCase = true)
        }
        val tf = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault())
        for (c in filtered) {
            val typeTag = when (c.type) {
                CallLog.Calls.MISSED_TYPE -> "↙ Missed"
                CallLog.Calls.OUTGOING_TYPE -> "↗ Outgoing"
                else -> "↘ Incoming"
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = SnowCapCardDrawable(this@MainActivity, fillColor = Color.parseColor(ChristmasTheme.CARD_DARK), strokeColor = Color.parseColor(ChristmasTheme.CARD_STROKE), cornerDp = 16f, showSnowCap = false)
                val p = UiHelpers.dp(this@MainActivity, 12); setPadding(p, p, p, p)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = UiHelpers.dp(this@MainActivity, 8) }
                setOnClickListener { SmartDialpadSheet.showPhoneNumberActionSheet(this@MainActivity, c.number, c.name) }
            }
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
            col.addView(TextView(this).apply { text = c.name; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); isSingleLine = true })
            col.addView(TextView(this).apply {
                text = "$typeTag • ${tf.format(Date(c.date))} • ${UiHelpers.formatDuration(c.durationSec)}"
                textSize = 12f
                setTextColor(if (c.type == CallLog.Calls.MISSED_TYPE) Color.parseColor("#FDA4AF") else Color.parseColor("#94A3B8"))
            })
            row.addView(col)
            row.addView(TextView(this).apply {
                text = "📞"; textSize = 18f; setPadding(UiHelpers.dp(this@MainActivity, 10), 0, UiHelpers.dp(this@MainActivity, 4), 0)
                setOnClickListener { SmartSimCallPicker.placeCallSmart(this@MainActivity, c.number, c.name) }
            })
            llCallsList.addView(row)
        }
    }

    private fun addPastedNumberQuickActionCardIfApplicable(targetList: LinearLayout, querySnap: String) {
        if (querySnap.isBlank()) return
        val extracted = SmartDialpadSheet.extractDialableNumber(querySnap)
        if (extracted.count { it.isDigit() } < 5) return

        val resolved = ContactAndCallStore.resolveContactName(this, extracted)
        val label = if (resolved != extracted && resolved != "Unknown") "$resolved • $extracted" else extracted

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = SnowCapCardDrawable(this@MainActivity, fillColor = Color.parseColor("#131D34"), strokeColor = Color.parseColor(ChristmasTheme.WARM_GOLD), cornerDp = 16f, showSnowCap = true)
            val p = UiHelpers.dp(this@MainActivity, 12); setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = UiHelpers.dp(this@MainActivity, 10) }
        }
        card.addView(TextView(this).apply { text = "✨ Quick Action for Pasted Number"; textSize = 11f; setTextColor(Color.parseColor(ChristmasTheme.WARM_GOLD)) })
        card.addView(TextView(this).apply {
            text = label; textSize = 16f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
            setPadding(0, UiHelpers.dp(this@MainActivity, 2), 0, UiHelpers.dp(this@MainActivity, 8))
        })

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fun makeActionPill(textStr: String, bgHex: String, strokeHex: String, onClick: () -> Unit): TextView = TextView(this).apply {
            text = textStr; textSize = 12.5f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = UiHelpers.makeRoundedDrawable(this@MainActivity, Color.parseColor(bgHex), 14, Color.parseColor(strokeHex))
            layoutParams = LinearLayout.LayoutParams(0, UiHelpers.dp(this@MainActivity, 38), 1f).apply { marginEnd = UiHelpers.dp(this@MainActivity, 6) }
            setOnClickListener { onClick() }
        }
        row.addView(makeActionPill("📞 Call", "#0D3B2E", ChristmasTheme.HOLLY_EMERALD) { SmartSimCallPicker.placeCallSmart(this, extracted) })
        row.addView(makeActionPill("💬 Message", "#153254", ChristmasTheme.ICE_CYAN) { openChat(extracted, if (resolved != "Unknown") resolved else extracted) })
        row.addView(makeActionPill("+ Save", "#24344A", ChristmasTheme.WARM_GOLD) {
            SmartDialpadSheet.showSaveContactDialog(this, extracted, "") { markAllTabsDirty(); refreshCurrentTab(forceRebuild = true) }
        })
        card.addView(row)
        targetList.addView(card)
    }

    private fun addParallelModeBannerIfNeeded(targetList: LinearLayout = llMainList) {
        if (dismissedParallelBanner) return
        if (!DeviceSetupGuard.isRunningInParallel(this)) return

        val missing = mutableListOf<String>()
        if (!DeviceSetupGuard.isDefaultDialerApp(this)) missing.add("Phone")
        if (!DeviceSetupGuard.isDefaultSmsApp(this)) missing.add("SMS")

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiHelpers.makeRoundedDrawable(
                this@MainActivity,
                Color.parseColor("#2E1E0A"),
                14,
                Color.parseColor("#F59E0B")
            )
            val p = UiHelpers.dp(this@MainActivity, 12)
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = UiHelpers.dp(this@MainActivity, 10)
            }
            setOnClickListener {
                DeviceSetupGuard.showFixParallelModeDialog(
                    this@MainActivity,
                    onRequestSmsRole = { requestDefaultSmsRole() },
                    onRequestDialerRole = { requestDefaultDialerRole() }
                )
            }
        }

        val tv = TextView(this).apply {
            text = "⚙ ${missing.joinToString(" & ")} default not active — Tap for Permissions & Modes"
            setTextColor(Color.parseColor("#FDE68A"))
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val closeBtn = TextView(this).apply {
            text = "✕"
            setTextColor(Color.parseColor("#FBBF24"))
            textSize = 14f
            setPadding(UiHelpers.dp(this@MainActivity, 10), 0, 0, 0)
            setOnClickListener {
                dismissedParallelBanner = true
                refreshCurrentTab()
            }
        }

        row.addView(tv)
        row.addView(closeBtn)
        targetList.addView(row)
    }

    private fun addEmptyMessage(msg: String, targetList: LinearLayout = llMainList) {
        val tv = TextView(this).apply {
            text = msg
            setTextColor(Color.parseColor("#8A94A6"))
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(
                UiHelpers.dp(this@MainActivity, 20),
                UiHelpers.dp(this@MainActivity, 40),
                UiHelpers.dp(this@MainActivity, 20),
                0
            )
        }
        targetList.addView(tv)
    }

    private fun openChat(number: String, name: String) {
        val i = Intent(this, ChatActivity::class.java).apply {
            putExtra(ChatActivity.EXTRA_NUMBER, number)
            putExtra(ChatActivity.EXTRA_NAME, name)
        }
        startActivity(i)
    }

    private fun openCallerProfile(number: String, name: String) {
        val i = Intent(this, CallerProfileActivity::class.java).apply {
            putExtra(CallerProfileActivity.EXTRA_NUMBER, number)
            putExtra(CallerProfileActivity.EXTRA_NAME, name)
        }
        startActivity(i)
    }

    private fun showQuickActionMenu() {
        val isPrivileged = SmartCommIdentity.isPrivilegedOrExcludedAccount(this)
        val items = mutableListOf(
            "Open Dialpad / New Message",
            "Save New Contact to Gmail",
            "Create Monthly SMS Group",
            "Google Drive Backup & Restore",
            "Check for Updates"
        )
        if (isPrivileged) {
            items.add("Lookup Detailed vCard (Directory)")
        }
        AlertDialog.Builder(this)
            .setTitle("Quick Actions")
            .setItems(items.toTypedArray()) { _, which ->
                when (which) {
                    0 -> SmartDialpadSheet.show(this) { refreshCurrentTab() }
                    1 -> SmartContactEditor.openNewContact(this) { markAllTabsDirty(); refreshCurrentTab(forceRebuild = true) }
                    2 -> showCreateGroupDialog()
                    3 -> GoogleDriveBackupManager.showBackupHubDialog(this) {
                        restoreBackupLauncher.launch(arrayOf("*/*"))
                    }
                    4 -> ForceUpdater.checkForForceUpdate(this, showUpToDateToast = true)
                    5 -> SecretAdminTools.showDetailedVcardLookupDialog(this)
                }
            }
            .show()
    }

    private fun requestDefaultSmsRole() {
        if (DeviceSetupGuard.isDefaultSmsApp(this)) {
            Toast.makeText(this, "SmartComm is already your Default SMS app", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val rm = getSystemService(RoleManager::class.java)
                if (rm.isRoleAvailable(RoleManager.ROLE_SMS)) {
                    roleLauncher.launch(rm.createRequestRoleIntent(RoleManager.ROLE_SMS))
                    return
                }
            } else {
                val intent = Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT)
                intent.putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, packageName)
                roleLauncher.launch(intent)
                return
            }
        } catch (_: Exception) {
        }
        DeviceSetupGuard.openSystemDefaultApps(this)
    }

    private fun requestDefaultDialerRole() {
        if (DeviceSetupGuard.isDefaultDialerApp(this)) {
            Toast.makeText(this, "SmartComm is already your Default Phone app", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val rm = getSystemService(RoleManager::class.java)
                if (rm.isRoleAvailable(RoleManager.ROLE_DIALER)) {
                    roleLauncher.launch(rm.createRequestRoleIntent(RoleManager.ROLE_DIALER))
                    return
                }
            } else {
                val intent = Intent(TelecomManager.ACTION_CHANGE_DEFAULT_DIALER).apply {
                    putExtra(TelecomManager.EXTRA_CHANGE_DEFAULT_DIALER_PACKAGE_NAME, packageName)
                }
                roleLauncher.launch(intent)
                return
            }
        } catch (_: Exception) {
        }
        DeviceSetupGuard.openSystemDefaultApps(this)
    }

    private fun scheduleMonthlyGroupsWorker() {
        val work = PeriodicWorkRequestBuilder<GroupSchedulerWorker>(30, TimeUnit.DAYS).build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "smartcomm_monthly_groups",
            ExistingPeriodicWorkPolicy.KEEP,
            work
        )
    }
}
