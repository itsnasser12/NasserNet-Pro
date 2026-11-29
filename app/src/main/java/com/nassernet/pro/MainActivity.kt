
package com.nassernet.pro

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.content.res.ColorStateList
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.net.Uri
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    companion object {
        private const val VPN_REQUEST_CODE = 501
        private const val NOTIFICATION_REQUEST_CODE = 502
    }

    private val backgroundColor = Color.rgb(6, 13, 27)
    private val cardColor = Color.rgb(14, 27, 46)
    private val cardLightColor = Color.rgb(19, 39, 65)
    private val accentColor = Color.rgb(48, 177, 255)
    private val accentDarkColor = Color.rgb(24, 125, 190)
    private val textColor = Color.WHITE
    private val secondaryColor = Color.rgb(151, 172, 193)
    private val greenColor = Color.rgb(36, 190, 126)
    private val redColor = Color.rgb(220, 75, 85)
    private val warningColor = Color.rgb(255, 190, 65)

    private lateinit var repository: InstalledAppsRepository

    // Reuse application rows instead of recreating icons and controls.
    // Keep only the most recently used rows to limit retained view/icon memory.
    private val maxCachedAppRows = 40
    private val appRowCache =
        LinkedHashMap<String, LinearLayout>(48, 0.75f, true)
    private val appCheckBoxCache = mutableMapOf<String, CheckBox>()

    // Track every checkbox currently displayed, including rows evicted from the LRU cache.
    private val visibleAppCheckBoxes = mutableListOf<CheckBox>()

    // Premium tab-based navigation.
    private lateinit var pageContainer: LinearLayout
    private lateinit var navBar: LinearLayout
    private lateinit var activityLogText: TextView
    private val activityEvents = mutableListOf<String>()
    private var activePage = 0
    private val navButtons = mutableListOf<TextView>()

    private val searchHandler = Handler(Looper.getMainLooper())
    private var pendingSearch: Runnable? = null
    private val searchDebounceMs = 200L

    private lateinit var appList: LinearLayout
    private lateinit var protectionStatusText: TextView
    private lateinit var protectionDescriptionText: TextView
    private lateinit var userAppsButton: Button
    private lateinit var systemAppsButton: Button
    private lateinit var searchInput: EditText
    private lateinit var startButton: Button
    private lateinit var stopButton: Button
    private lateinit var selectedCountText: TextView
    private lateinit var homeAllowedCountText: TextView
    private lateinit var homeProtectedCountText: TextView
    private lateinit var sectionCountText: TextView

    // Battery optimization UI
    private lateinit var batteryStatusText: TextView
    private lateinit var batteryDescriptionText: TextView
    private lateinit var batteryActionButton: Button

    private var showingSystemApps = false
    private var protectionRequestPending = false
    private var receiverRegistered = false

    // Both sections start collapsed.
    private var selectedSectionExpanded = false
    private var otherSectionExpanded = false

    private var protectionState =
        GameFirewallVpnService.STATUS_STOPPED

    private val selectedGames = mutableSetOf<String>()

    private val vpnStatusReceiver = object : BroadcastReceiver() {

        override fun onReceive(
            context: Context?,
            intent: Intent?
        ) {

            if (
                intent?.action !=
                GameFirewallVpnService.ACTION_STATUS
            ) {
                return
            }

            val newStatus = intent.getStringExtra(
                GameFirewallVpnService.EXTRA_STATUS
            ) ?: return

            val message = intent.getStringExtra(
                GameFirewallVpnService.EXTRA_MESSAGE
            ) ?: ""

            protectionState = newStatus
            addActivityEvent("$newStatus  •  $message")

            runOnUiThread {

                updateProtectionUi()

                if (
                    newStatus ==
                    GameFirewallVpnService.STATUS_FAILED
                ) {
                    Toast.makeText(
                        this@MainActivity,
                        message,
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    // --------------------------------------------------
    // UI helpers
    // --------------------------------------------------

    private fun dp(value: Int): Int {
        return (
            value * resources.displayMetrics.density
        ).toInt()
    }

    private fun makeText(
        value: String,
        size: Float,
        color: Int,
        bold: Boolean = false
    ): TextView {

        return TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)

            if (bold) {
                setTypeface(null, Typeface.BOLD)
            }
        }
    }

    private fun makeCard(
        color: Int = cardColor,
        radius: Int = 16
    ): GradientDrawable {

        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }
    }

    private fun makeOutline(
        color: Int,
        strokeColor: Int,
        radius: Int = 14
    ): GradientDrawable {

        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
            setStroke(dp(1), strokeColor)
        }
    }

    private fun makeButton(
        value: String,
        backgroundColor: Int,
        textColor: Int = Color.WHITE
    ): Button {

        return Button(this).apply {
            text = value
            textSize = 13f
            isAllCaps = false
            setTextColor(textColor)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER

            background = makeCard(backgroundColor, 13)

            setPadding(
                dp(8),
                dp(4),
                dp(8),
                dp(4)
            )

            stateListAnimator = null
        }
    }

    private fun makeSectionTitle(
        value: String
    ): TextView {

        return makeText(
            value,
            16f,
            textColor,
            true
        )
    }

    private fun addVerticalSpace(
        parent: LinearLayout,
        height: Int
    ) {

        parent.addView(
            View(this),
            LinearLayout.LayoutParams(
                1,
                dp(height)
            )
        )
    }

    // --------------------------------------------------
    // Activity lifecycle
    // --------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = backgroundColor
        window.navigationBarColor = backgroundColor

        if (Build.VERSION.SDK_INT >= 29) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }

        repository = InstalledAppsRepository(this)

        selectedGames.addAll(
            AppPrefs.getSelectedGames(this)
        )

        buildScreen()
        showApps()
        updateProtectionUi()
        updateBatteryOptimizationUi()
    }

    override fun onStart() {
        super.onStart()

        registerVpnStatusReceiver()
        requestCurrentVpnStatus()
    }

    override fun onResume() {
        super.onResume()

        // Refresh battery status after returning from Android settings.
        if (::batteryStatusText.isInitialized) {
            updateBatteryOptimizationUi()
        }
    }

    override fun onStop() {
        unregisterVpnStatusReceiver()
        super.onStop()
    }

    override fun onDestroy() {
        pendingSearch?.let(searchHandler::removeCallbacks)
        pendingSearch = null
        super.onDestroy()
    }

    // --------------------------------------------------
    // VPN status receiver
    // --------------------------------------------------

    private fun registerVpnStatusReceiver() {

        if (receiverRegistered) return

        val filter = IntentFilter(
            GameFirewallVpnService.ACTION_STATUS
        )

        if (Build.VERSION.SDK_INT >= 33) {

            registerReceiver(
                vpnStatusReceiver,
                filter,
                Context.RECEIVER_NOT_EXPORTED
            )

        } else {

            @Suppress("DEPRECATION")
            registerReceiver(
                vpnStatusReceiver,
                filter
            )
        }

        receiverRegistered = true
    }

    private fun requestCurrentVpnStatus() {

        val intent = Intent(
            this,
            GameFirewallVpnService::class.java
        ).apply {
            action = GameFirewallVpnService.ACTION_STATUS
        }

        try {
            startService(intent)
        } catch (exception: Exception) {

            protectionState =
                GameFirewallVpnService.STATUS_FAILED

            updateProtectionUi()

            Toast.makeText(
                this,
                "Unable to retrieve VPN status: ${exception.message}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun unregisterVpnStatusReceiver() {

        if (!receiverRegistered) return

        try {
            unregisterReceiver(vpnStatusReceiver)
        } catch (exception: Exception) {
            // Receiver may already be unregistered.
        }

        receiverRegistered = false
    }

    // --------------------------------------------------
    // Main screen
    // --------------------------------------------------

    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(8))
            setBackgroundColor(backgroundColor)
        }

        val header = buildPremiumHeader()
        root.addView(header, LinearLayout.LayoutParams(-1, dp(66)))
        addVerticalSpace(root, 10)

        val scrollView = ScrollView(this).apply {
            isFillViewport = false
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_NEVER
            setPadding(0, 0, 0, dp(12))
        }

        pageContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val homePage = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        buildProtectionCard(homePage)
        buildProtectionButtons(homePage)
        buildHomeStats(homePage)
        pageContainer.addView(homePage, pageLayout())

        val appsPage = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        buildApplicationsSection(appsPage)
        pageContainer.addView(appsPage, pageLayout())

        val activityPage = buildActivityPage()
        pageContainer.addView(activityPage, pageLayout())

        val settingsPage = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        buildBatteryOptimizationCard(settingsPage)
        buildAboutCard(settingsPage)
        pageContainer.addView(settingsPage, pageLayout())

        scrollView.addView(pageContainer)
        root.addView(scrollView, LinearLayout.LayoutParams(-1, 0, 1f))

        navBar = buildBottomNavigation()
        root.addView(navBar, LinearLayout.LayoutParams(-1, dp(68)))
        setContentView(root)
        showPage(0)
    }

    private fun pageLayout() = LinearLayout.LayoutParams(-1, -2)

    private fun buildPremiumHeader(): View {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val logo = ImageView(this).apply {
            setImageResource(R.mipmap.ic_launcher)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = makeOutline(Color.rgb(13, 34, 61), Color.rgb(28, 112, 190), 16)
            clipToOutline = true
        }
        header.addView(logo, LinearLayout.LayoutParams(dp(50), dp(50)))
        val title = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        title.addView(makeText("NasserNet Pro", 22f, textColor, true))
        title.addView(makeText("NETWORK FIREWALL", 10f, accentColor, true))
        header.addView(title, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(11) })
        val version = makeText("PRO", 10f, accentColor, true).apply {
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = makeOutline(Color.rgb(14, 43, 72), Color.rgb(34, 117, 190), 18)
        }
        header.addView(version)
        return header
    }

    private fun buildHomeStats(parent: LinearLayout) {
        addVerticalSpace(parent, 14)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val blocked = buildStatCard("▦", "${repository.getUserApps().size + repository.getSystemApps().size - selectedGames.size}", "APPS PROTECTED", accentColor)
        val allowed = buildStatCard("●", "${selectedGames.size}", "ALLOWED APPS", greenColor)
        row.addView(blocked, LinearLayout.LayoutParams(0, dp(92), 1f).apply { marginEnd = dp(6) })
        row.addView(allowed, LinearLayout.LayoutParams(0, dp(92), 1f).apply { marginStart = dp(6) })
        parent.addView(row)
        addVerticalSpace(parent, 14)
        val shortcut = makeButton("▣    MANAGE APPLICATIONS", Color.rgb(17, 54, 91))
        shortcut.setOnClickListener { showPage(1) }
        parent.addView(shortcut, LinearLayout.LayoutParams(-1, dp(50)))
        addVerticalSpace(parent, 10)
        parent.addView(makeText("Choose which apps can access the internet while protection is active.", 12f, secondaryColor))
    }

    private fun buildStatCard(icon: String, value: String, label: String, color: Int): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = makeOutline(cardColor, Color.rgb(38, 67, 99), 16)
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        val valueView = makeText("$icon  $value", 23f, color, true)
        if (label == "ALLOWED APPS") homeAllowedCountText = valueView
        if (label == "APPS PROTECTED") homeProtectedCountText = valueView
        card.addView(valueView)
        card.addView(makeText(label, 10f, secondaryColor, true))
        return card
    }

    private fun buildActivityPage(): LinearLayout {
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(makeText("PROTECTION ACTIVITY", 18f, textColor, true))
        addVerticalSpace(page, 6)
        page.addView(makeText("Events recorded during this app session.", 12f, secondaryColor))
        addVerticalSpace(page, 14)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = makeCard(cardColor, 16)
            setPadding(dp(15), dp(15), dp(15), dp(15))
        }
        activityLogText = makeText("No activity recorded yet.", 13f, secondaryColor)
        card.addView(activityLogText)
        page.addView(card, LinearLayout.LayoutParams(-1, -2))
        return page
    }

    private fun buildAboutCard(parent: LinearLayout) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = makeCard(cardColor, 16)
            setPadding(dp(15), dp(14), dp(15), dp(14))
        }
        card.addView(makeText("ABOUT NASSERNET PRO", 12f, accentColor, true))
        addVerticalSpace(card, 8)
        card.addView(makeText("Local Network Firewall", 16f, textColor, true))
        addVerticalSpace(card, 4)
        card.addView(makeText("Allows selected applications to bypass the local VPN tunnel and blocks network traffic from other applications while protection is active.", 12f, secondaryColor))
        addVerticalSpace(parent, 14)
        parent.addView(card)
    }

    private fun buildBottomNavigation(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = makeOutline(Color.rgb(13, 27, 46), Color.rgb(32, 58, 86), 20)
            setPadding(dp(5), dp(5), dp(5), dp(5))
        }
        val labels = listOf("⌂\nHOME", "▦\nAPPS", "◷\nACTIVITY", "⚙\nSETTINGS")
        labels.forEachIndexed { index, label ->
            val item = TextView(this).apply {
                text = label
                textSize = 10f
                gravity = Gravity.CENTER
                setLineSpacing(dp(2).toFloat(), 1f)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(3), dp(5), dp(3), dp(5))
                setOnClickListener { showPage(index) }
            }
            navButtons.add(item)
            bar.addView(item, LinearLayout.LayoutParams(0, -1, 1f))
        }
        return bar
    }

    private fun showPage(index: Int) {
        activePage = index.coerceIn(0, 3)
        if (!::pageContainer.isInitialized) return
        for (i in 0 until pageContainer.childCount) {
            pageContainer.getChildAt(i).visibility = if (i == activePage) View.VISIBLE else View.GONE
        }
        navButtons.forEachIndexed { i, button ->
            val selected = i == activePage
            button.setTextColor(if (selected) accentColor else secondaryColor)
            button.background = if (selected) makeCard(Color.rgb(18, 54, 88), 14) else makeCard(Color.TRANSPARENT, 14)
        }
    }

    private fun addActivityEvent(message: String) {
        if (message.isBlank()) return
        val time = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        activityEvents.add(0, "$time  •  $message")
        while (activityEvents.size > 30) activityEvents.removeAt(activityEvents.lastIndex)
        if (::activityLogText.isInitialized) {
            activityLogText.text = activityEvents.joinToString("\n\n")
        }
    }

    // --------------------------------------------------
    // Header
    // --------------------------------------------------

    private fun buildHeader(
        parent: LinearLayout
    ) {

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        titleContainer.addView(
            makeText(
                "NasserNet Pro",
                27f,
                textColor,
                true
            )
        )

        titleContainer.addView(
            makeText(
                "NETWORK FIREWALL",
                11f,
                accentColor,
                true
            ),
            LinearLayout.LayoutParams(
                -2,
                -2
            ).apply {
                topMargin = dp(3)
            }
        )

        header.addView(
            titleContainer,
            LinearLayout.LayoutParams(
                0,
                -2,
                1f
            )
        )

        val shield = TextView(this).apply {
            text = "✦"
            textSize = 27f
            gravity = Gravity.CENTER
            setTextColor(accentColor)
            background = makeOutline(
                cardLightColor,
                accentDarkColor,
                15
            )
        }

        header.addView(
            shield,
            LinearLayout.LayoutParams(
                dp(50),
                dp(50)
            )
        )

        parent.addView(header)
        addVerticalSpace(parent, 22)
    }

    // --------------------------------------------------
    // Protection card
    // --------------------------------------------------

    private fun buildProtectionCard(
        parent: LinearLayout
    ) {

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL

            setPadding(
                dp(16),
                dp(15),
                dp(16),
                dp(15)
            )

            background = makeCard(cardColor, 17)
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        topRow.addView(
            makeText(
                "PROTECTION STATUS",
                12f,
                secondaryColor,
                true
            ),
            LinearLayout.LayoutParams(
                0,
                -2,
                1f
            )
        )

        protectionStatusText = makeText(
            "OFF",
            12f,
            warningColor,
            true
        ).apply {
            gravity = Gravity.CENTER

            setPadding(
                dp(12),
                dp(5),
                dp(12),
                dp(5)
            )

            background = makeCard(
                Color.rgb(65, 52, 30),
                20
            )
        }

        topRow.addView(protectionStatusText)
        card.addView(topRow)

        val countRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        selectedCountText = makeText(
            "${selectedGames.size}",
            30f,
            textColor,
            true
        )

        countRow.addView(selectedCountText)

        countRow.addView(
            makeText(
                "Apps Selected",
                14f,
                secondaryColor,
                true
            ),
            LinearLayout.LayoutParams(
                -2,
                -2
            ).apply {
                marginStart = dp(9)
            }
        )

        card.addView(
            countRow,
            LinearLayout.LayoutParams(
                -1,
                -2
            ).apply {
                topMargin = dp(10)
            }
        )

        protectionDescriptionText = makeText(
            "Your gaming apps are ready for protection",
            11f,
            secondaryColor
        )

        card.addView(
            protectionDescriptionText,
            LinearLayout.LayoutParams(
                -1,
                -2
            ).apply {
                topMargin = dp(3)
            }
        )

        val progressBackground = View(this).apply {
            background = makeCard(
                Color.rgb(39, 57, 76),
                10
            )
        }

        card.addView(
            progressBackground,
            LinearLayout.LayoutParams(
                -1,
                dp(5)
            ).apply {
                topMargin = dp(14)
            }
        )

        parent.addView(card)
        addVerticalSpace(parent, 13)
    }

    // --------------------------------------------------
    // Protection buttons
    // --------------------------------------------------

    private fun buildProtectionButtons(
        parent: LinearLayout
    ) {

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        startButton = makeButton(
            "▶   START PROTECTION",
            greenColor
        ).apply {
            setOnClickListener {
                requestVpnPermission()
            }
        }

        stopButton = makeButton(
            "■   STOP PROTECTION",
            Color.rgb(48, 62, 80),
            secondaryColor
        ).apply {
            setOnClickListener {
                stopProtection()
            }
        }

        buttons.addView(
            startButton,
            LinearLayout.LayoutParams(
                0,
                dp(52),
                1f
            ).apply {
                marginEnd = dp(5)
            }
        )

        buttons.addView(
            stopButton,
            LinearLayout.LayoutParams(
                0,
                dp(52),
                1f
            ).apply {
                marginStart = dp(5)
            }
        )

        parent.addView(buttons)
        addVerticalSpace(parent, 16)
    }

    // --------------------------------------------------
    // Battery optimization card
    // --------------------------------------------------

    private fun buildBatteryOptimizationCard(
        parent: LinearLayout
    ) {

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL

            setPadding(
                dp(15),
                dp(13),
                dp(15),
                dp(13)
            )

            background = makeCard(cardColor, 15)
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        header.addView(
            makeText(
                "BATTERY OPTIMIZATION",
                12f,
                secondaryColor,
                true
            ),
            LinearLayout.LayoutParams(
                0,
                -2,
                1f
            )
        )

        batteryStatusText = makeText(
            "CHECKING",
            10f,
            warningColor,
            true
        ).apply {
            gravity = Gravity.CENTER

            setPadding(
                dp(9),
                dp(5),
                dp(9),
                dp(5)
            )

            background = makeCard(
                Color.rgb(65, 52, 30),
                20
            )
        }

        header.addView(batteryStatusText)
        card.addView(header)

        batteryDescriptionText = makeText(
            "Check whether Android battery optimization may restrict background activity.",
            11f,
            secondaryColor
        )

        card.addView(
            batteryDescriptionText,
            LinearLayout.LayoutParams(
                -1,
                -2
            ).apply {
                topMargin = dp(8)
            }
        )

        batteryActionButton = makeButton(
            "CHECK BATTERY SETTINGS",
            accentDarkColor
        ).apply {
            setOnClickListener {
                requestBatteryOptimizationExemption()
            }
        }

        card.addView(
            batteryActionButton,
            LinearLayout.LayoutParams(
                -1,
                dp(44)
            ).apply {
                topMargin = dp(12)
            }
        )

        parent.addView(card)
        addVerticalSpace(parent, 22)
    }

    private fun isBatteryOptimizationIgnored(): Boolean {

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return true
        }

        val powerManager =
            getSystemService(Context.POWER_SERVICE) as PowerManager

        return powerManager.isIgnoringBatteryOptimizations(
            packageName
        )
    }

    private fun updateBatteryOptimizationUi() {

        if (!::batteryStatusText.isInitialized) return

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {

            batteryStatusText.text = "NOT REQUIRED"
            batteryStatusText.setTextColor(greenColor)

            batteryDescriptionText.text =
                "Battery optimization exemption is not required on this Android version."

            batteryActionButton.text = "NOT REQUIRED"
            batteryActionButton.isEnabled = false
            batteryActionButton.alpha = 0.55f

            return
        }

        val isIgnored = try {
            isBatteryOptimizationIgnored()
        } catch (exception: Exception) {
            false
        }

        if (isIgnored) {

            batteryStatusText.text = "PROTECTED"
            batteryStatusText.setTextColor(greenColor)

            batteryStatusText.background = makeCard(
                Color.rgb(20, 66, 52),
                20
            )

            batteryDescriptionText.text =
                "NasserNet Pro is excluded from standard battery optimization."

            batteryActionButton.text = "BATTERY EXEMPTION ENABLED"
            batteryActionButton.isEnabled = false
            batteryActionButton.alpha = 0.65f

        } else {

            batteryStatusText.text = "OPTIMIZATION ACTIVE"
            batteryStatusText.setTextColor(warningColor)

            batteryStatusText.background = makeCard(
                Color.rgb(65, 52, 30),
                20
            )

            batteryDescriptionText.text =
                "Android may restrict background activity. You can request a battery optimization exemption."

            batteryActionButton.text =
                "DISABLE BATTERY OPTIMIZATION"

            batteryActionButton.isEnabled = true
            batteryActionButton.alpha = 1f
        }
    }

    private fun requestBatteryOptimizationExemption() {

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            updateBatteryOptimizationUi()
            return
        }

        if (isBatteryOptimizationIgnored()) {
            updateBatteryOptimizationUi()
            return
        }

        try {

            val intent = Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
            ).apply {
                data = Uri.parse("package:$packageName")
            }

            startActivity(intent)

        } catch (exception: Exception) {

            // Fallback: open the general battery optimization list.
            try {

                val fallbackIntent = Intent(
                    Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS
                )

                startActivity(fallbackIntent)

            } catch (fallbackException: Exception) {

                Toast.makeText(
                    this,
                    "Unable to open battery settings: ${fallbackException.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    // --------------------------------------------------
    // Applications section
    // --------------------------------------------------

    private fun buildApplicationsSection(
        parent: LinearLayout
    ) {

        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        heading.addView(
            makeSectionTitle("Your Applications"),
            LinearLayout.LayoutParams(
                0,
                -2,
                1f
            )
        )

        sectionCountText = makeText(
            "${selectedGames.size} SELECTED",
            10f,
            accentColor,
            true
        ).apply {
            gravity = Gravity.CENTER

            setPadding(
                dp(10),
                dp(6),
                dp(10),
                dp(6)
            )

            background = makeCard(
                Color.rgb(20, 52, 77),
                20
            )
        }

        heading.addView(sectionCountText)
        parent.addView(heading)

        addVerticalSpace(parent, 13)

        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        userAppsButton = makeButton(
            "User Apps & Games",
            accentDarkColor
        )

        systemAppsButton = makeButton(
            "System Apps",
            cardColor,
            secondaryColor
        )

        tabs.addView(
            userAppsButton,
            LinearLayout.LayoutParams(
                0,
                dp(46),
                1f
            ).apply {
                marginEnd = dp(5)
            }
        )

        tabs.addView(
            systemAppsButton,
            LinearLayout.LayoutParams(
                0,
                dp(46),
                1f
            ).apply {
                marginStart = dp(5)
            }
        )

        parent.addView(tabs)

        userAppsButton.setOnClickListener {
            showingSystemApps = false
            updateTabButtons()
            showApps()
        }

        systemAppsButton.setOnClickListener {
            showingSystemApps = true
            updateTabButtons()
            showApps()
        }

        addVerticalSpace(parent, 12)

        searchInput = EditText(this).apply {
            hint = "⌕   Search applications..."
            setHintTextColor(secondaryColor)
            setTextColor(textColor)
            textSize = 14f
            setSingleLine(true)

            inputType =
                android.text.InputType.TYPE_CLASS_TEXT

            imeOptions = EditorInfo.IME_ACTION_SEARCH

            setPadding(
                dp(15),
                dp(8),
                dp(15),
                dp(8)
            )

            background = makeOutline(
                cardColor,
                Color.rgb(49, 105, 145),
                13
            )
        }

        parent.addView(
            searchInput,
            LinearLayout.LayoutParams(
                -1,
                dp(52)
            )
        )

        searchInput.addTextChangedListener(
            object : TextWatcher {

                override fun beforeTextChanged(
                    s: CharSequence?,
                    start: Int,
                    count: Int,
                    after: Int
                ) {}

                override fun onTextChanged(
                    s: CharSequence?,
                    start: Int,
                    before: Int,
                    count: Int
                ) {
                    pendingSearch?.let(searchHandler::removeCallbacks)

                    val task = Runnable {
                        showApps()
                    }

                    pendingSearch = task
                    searchHandler.postDelayed(task, searchDebounceMs)
                }

                override fun afterTextChanged(s: Editable?) {}
            }
        )

        addVerticalSpace(parent, 13)

        appList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        parent.addView(appList)

        updateTabButtons()
    }

    // --------------------------------------------------
    // Collapsible group header
    // --------------------------------------------------

    private fun createGroupHeader(
        title: String,
        count: Int,
        expanded: Boolean,
        selectedGroup: Boolean,
        onClick: () -> Unit
    ): LinearLayout {

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL

            setPadding(
                dp(13),
                dp(12),
                dp(13),
                dp(12)
            )

            background = makeCard(
                if (selectedGroup) {
                    Color.rgb(19, 48, 70)
                } else {
                    cardLightColor
                },
                12
            )

            isClickable = true
            isFocusable = true

            setOnClickListener {
                onClick()
            }
        }

        val indicator = View(this).apply {
            background = makeCard(
                if (selectedGroup) {
                    accentColor
                } else {
                    secondaryColor
                },
                4
            )
        }

        header.addView(
            indicator,
            LinearLayout.LayoutParams(
                dp(4),
                dp(23)
            )
        )

        header.addView(
            makeText(
                title,
                12f,
                if (selectedGroup) accentColor else textColor,
                true
            ),
            LinearLayout.LayoutParams(
                0,
                -2,
                1f
            ).apply {
                marginStart = dp(10)
            }
        )

        val countText = makeText(
            "$count",
            11f,
            secondaryColor,
            true
        ).apply {
            gravity = Gravity.CENTER

            setPadding(
                dp(9),
                dp(4),
                dp(9),
                dp(4)
            )

            background = makeCard(
                Color.rgb(39, 57, 76),
                20
            )
        }

        header.addView(countText)

        header.addView(
            makeText(
                if (expanded) "⌃" else "⌄",
                20f,
                secondaryColor,
                true
            ).apply {
                gravity = Gravity.CENTER
            },
            LinearLayout.LayoutParams(
                dp(30),
                dp(30)
            ).apply {
                marginStart = dp(5)
            }
        )

        return header
    }

    // --------------------------------------------------
    // VPN permission flow
    // --------------------------------------------------

    private fun requestVpnPermission() {

        if (
            protectionState ==
                GameFirewallVpnService.STATUS_ACTIVE ||
            protectionState ==
                GameFirewallVpnService.STATUS_STARTING ||
            protectionRequestPending
        ) {
            return
        }

        if (selectedGames.isEmpty()) {

            Toast.makeText(
                this,
                "Select at least one game first",
                Toast.LENGTH_LONG
            ).show()

            return
        }

        if (
            Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {

            protectionRequestPending = true
            updateProtectionUi()

            requestPermissions(
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                NOTIFICATION_REQUEST_CODE
            )

            return
        }

        continueVpnPermissionFlow()
    }

    private fun continueVpnPermissionFlow() {

        val permissionIntent = VpnService.prepare(this)

        if (permissionIntent != null) {

            protectionRequestPending = true
            updateProtectionUi()

            startActivityForResult(
                permissionIntent,
                VPN_REQUEST_CODE
            )

        } else {

            startVpnService()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {

        super.onRequestPermissionsResult(
            requestCode,
            permissions,
            grantResults
        )

        if (requestCode == NOTIFICATION_REQUEST_CODE) {

            protectionRequestPending = false

            val granted =
                grantResults.isNotEmpty() &&
                grantResults[0] == PackageManager.PERMISSION_GRANTED

            if (granted) {

                updateProtectionUi()
                continueVpnPermissionFlow()

            } else {

                updateProtectionUi()

                Toast.makeText(
                    this,
                    "Notification permission is required for visible VPN status",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    @Deprecated("Using Activity result API for VPN consent")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {

        super.onActivityResult(
            requestCode,
            resultCode,
            data
        )

        if (requestCode == VPN_REQUEST_CODE) {

            protectionRequestPending = false

            if (resultCode == RESULT_OK) {

                startVpnService()

            } else {

                protectionState =
                    GameFirewallVpnService.STATUS_STOPPED

                updateProtectionUi()

                Toast.makeText(
                    this,
                    "VPN permission was not granted",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    // --------------------------------------------------
    // Start VPN
    // --------------------------------------------------

    private fun startVpnService() {

        val intent = Intent(
            this,
            GameFirewallVpnService::class.java
        ).apply {
            action = GameFirewallVpnService.ACTION_START
        }

        try {

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }

            protectionState =
                GameFirewallVpnService.STATUS_STARTING
            addActivityEvent("Protection start requested")

            updateProtectionUi()

        } catch (exception: Exception) {

            protectionState =
                GameFirewallVpnService.STATUS_FAILED

            updateProtectionUi()

            Toast.makeText(
                this,
                "Unable to start VPN service: ${exception.message}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    // --------------------------------------------------
    // Stop VPN
    // --------------------------------------------------

    private fun stopProtection() {

        if (
            protectionState ==
                GameFirewallVpnService.STATUS_STOPPED ||
            protectionState ==
                GameFirewallVpnService.STATUS_FAILED
        ) {
            return
        }

        val intent = Intent(
            this,
            GameFirewallVpnService::class.java
        ).apply {
            action = GameFirewallVpnService.ACTION_STOP
        }

        try {
            startService(intent)
            addActivityEvent("Protection stop requested")
        } catch (exception: Exception) {

            Toast.makeText(
                this,
                "Unable to stop VPN service: ${exception.message}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    // --------------------------------------------------
    // Update protection UI
    // --------------------------------------------------

    private fun updateProtectionUi() {

        val isActive =
            protectionState ==
                GameFirewallVpnService.STATUS_ACTIVE

        val isStarting =
            protectionState ==
                GameFirewallVpnService.STATUS_STARTING

        val isFailed =
            protectionState ==
                GameFirewallVpnService.STATUS_FAILED

        when {

            isStarting -> {

                protectionStatusText.text = "STARTING"
                protectionStatusText.setTextColor(accentColor)

                protectionDescriptionText.text =
                    "Establishing secure local VPN tunnel"

                protectionStatusText.background = makeCard(
                    Color.rgb(20, 52, 77),
                    20
                )
            }

            isActive -> {

                protectionStatusText.text = "ACTIVE"
                protectionStatusText.setTextColor(greenColor)

                protectionDescriptionText.text =
                    "Gaming network protection is running"

                protectionStatusText.background = makeCard(
                    Color.rgb(20, 66, 52),
                    20
                )
            }

            isFailed -> {

                protectionStatusText.text = "FAILED"
                protectionStatusText.setTextColor(redColor)

                protectionDescriptionText.text =
                    "Unable to start protection"

                protectionStatusText.background = makeCard(
                    Color.rgb(75, 34, 43),
                    20
                )
            }

            else -> {

                protectionStatusText.text = "OFF"
                protectionStatusText.setTextColor(warningColor)

                protectionDescriptionText.text =
                    "Your gaming apps are ready for protection"

                protectionStatusText.background = makeCard(
                    Color.rgb(65, 52, 30),
                    20
                )
            }
        }

        val isLocked =
            isStarting ||
            isActive ||
            protectionRequestPending

        startButton.isEnabled = !isLocked
        stopButton.isEnabled = isLocked

        startButton.alpha =
            if (isLocked) 0.45f else 1f

        stopButton.alpha =
            if (isLocked) 1f else 0.55f

        startButton.background = makeCard(
            if (isLocked) {
                Color.rgb(48, 76, 75)
            } else {
                greenColor
            },
            13
        )

        stopButton.background = makeCard(
            if (isLocked) {
                redColor
            } else {
                Color.rgb(48, 62, 80)
            },
            13
        )

        updateCachedRowsEnabled()
        updateSelectedCounters()
    }

    private fun updateCachedRowsEnabled() {
        val enabled =
            protectionState != GameFirewallVpnService.STATUS_ACTIVE &&
            protectionState != GameFirewallVpnService.STATUS_STARTING &&
            !protectionRequestPending

        visibleAppCheckBoxes.forEach { checkBox ->
            checkBox.isEnabled = enabled
        }
    }

    // --------------------------------------------------
    // Tabs
    // --------------------------------------------------

    private fun updateTabButtons() {

        userAppsButton.background = makeCard(
            if (!showingSystemApps) {
                accentDarkColor
            } else {
                cardColor
            },
            13
        )

        systemAppsButton.background = makeCard(
            if (showingSystemApps) {
                accentDarkColor
            } else {
                cardColor
            },
            13
        )

        userAppsButton.setTextColor(
            if (!showingSystemApps) {
                Color.WHITE
            } else {
                secondaryColor
            }
        )

        systemAppsButton.setTextColor(
            if (showingSystemApps) {
                Color.WHITE
            } else {
                secondaryColor
            }
        )
    }

    // --------------------------------------------------
    // Bulk selection controls
    // --------------------------------------------------

    private fun createBulkActionButton(
        label: String,
        selectedGroup: Boolean,
        onClick: () -> Unit
    ): Button {
        return makeButton(
            label,
            if (selectedGroup) Color.rgb(75, 48, 55) else Color.rgb(20, 83, 119),
            if (selectedGroup) Color.rgb(255, 170, 175) else Color.WHITE
        ).apply {
            textSize = 11f
            isEnabled =
                protectionState != GameFirewallVpnService.STATUS_ACTIVE &&
                protectionState != GameFirewallVpnService.STATUS_STARTING &&
                !protectionRequestPending
            alpha = if (isEnabled) 1f else 0.5f
            setOnClickListener {
                if (
                    protectionState == GameFirewallVpnService.STATUS_ACTIVE ||
                    protectionState == GameFirewallVpnService.STATUS_STARTING ||
                    protectionRequestPending
                ) {
                    return@setOnClickListener
                }
                onClick()
            }
        }
    }

    private fun applyBulkSelection(
        apps: List<AppInfo>,
        select: Boolean
    ) {
        if (
            protectionState == GameFirewallVpnService.STATUS_ACTIVE ||
            protectionState == GameFirewallVpnService.STATUS_STARTING ||
            protectionRequestPending ||
            apps.isEmpty()
        ) {
            return
        }

        apps.forEach { app ->
            if (select) {
                selectedGames.add(app.packageName)
            } else {
                selectedGames.remove(app.packageName)
            }

            // Rebuild affected rows so checkbox state and selected styling stay in sync.
            appRowCache.remove(app.packageName)
            appCheckBoxCache.remove(app.packageName)
        }

        AppPrefs.saveSelectedGames(this, selectedGames)
        showApps()
    }

    // --------------------------------------------------
    // Application list
    // --------------------------------------------------

    private fun showApps() {

        // Detach existing views but keep their instances in the cache.
        // Cached rows are reattached below, avoiding repeated icon/control creation.
        appList.removeAllViews()
        visibleAppCheckBoxes.clear()

        val allApps = if (showingSystemApps) {
            repository.getSystemApps()
        } else {
            repository.getUserApps()
        }

        val query = searchInput.text.toString().trim()

        val filteredApps = if (query.isEmpty()) {
            allApps
        } else {
            allApps.filter { app ->
                app.appName.contains(query, ignoreCase = true) ||
                    app.packageName.contains(query, ignoreCase = true)
            }
        }

        val selectedApps = filteredApps.filter {
            selectedGames.contains(it.packageName)
        }

        val otherApps = filteredApps.filter {
            !selectedGames.contains(it.packageName)
        }

        if (filteredApps.isEmpty()) {

            val emptyContainer = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER

                setPadding(
                    dp(15),
                    dp(30),
                    dp(15),
                    dp(30)
                )

                background = makeCard(cardColor, 15)
            }

            emptyContainer.addView(
                makeText(
                    "No applications found",
                    15f,
                    textColor,
                    true
                )
            )

            emptyContainer.addView(
                makeText(
                    "Try another search term",
                    12f,
                    secondaryColor
                ),
                LinearLayout.LayoutParams(
                    -2,
                    -2
                ).apply {
                    topMargin = dp(5)
                }
            )

            appList.addView(
                emptyContainer,
                LinearLayout.LayoutParams(
                    -1,
                    -2
                )
            )

            updateSelectedCounters()
            return
        }

        if (selectedApps.isNotEmpty()) {

            val selectedHeader = createGroupHeader(
                title = "SELECTED APPS",
                count = selectedApps.size,
                expanded = selectedSectionExpanded,
                selectedGroup = true
            ) {
                selectedSectionExpanded = !selectedSectionExpanded
                showApps()
            }

            appList.addView(
                selectedHeader,
                LinearLayout.LayoutParams(
                    -1,
                    -2
                ).apply {
                    bottomMargin = dp(8)
                }
            )

            if (selectedSectionExpanded) {
                appList.addView(
                    createBulkActionButton(
                        "DESELECT ALL (${selectedApps.size})",
                        selectedGroup = true
                    ) {
                        applyBulkSelection(selectedApps, select = false)
                    },
                    LinearLayout.LayoutParams(
                        -1,
                        dp(38)
                    ).apply {
                        bottomMargin = dp(8)
                    }
                )

                selectedApps.forEach { app ->
                    val row = getCachedAppRow(app)

                    appList.addView(
                        row,
                        LinearLayout.LayoutParams(
                            -1,
                            dp(65)
                        ).apply {
                            bottomMargin = dp(7)
                        }
                    )
                }

                addVerticalSpace(appList, 12)
            }
        }

        if (otherApps.isNotEmpty()) {

            val otherHeader = createGroupHeader(
                title = "OTHER APPLICATIONS",
                count = otherApps.size,
                expanded = otherSectionExpanded,
                selectedGroup = false
            ) {
                otherSectionExpanded = !otherSectionExpanded
                showApps()
            }

            appList.addView(
                otherHeader,
                LinearLayout.LayoutParams(
                    -1,
                    -2
                ).apply {
                    bottomMargin = dp(8)
                }
            )

            if (otherSectionExpanded) {
                appList.addView(
                    createBulkActionButton(
                        "SELECT ALL (${otherApps.size})",
                        selectedGroup = false
                    ) {
                        applyBulkSelection(otherApps, select = true)
                    },
                    LinearLayout.LayoutParams(
                        -1,
                        dp(38)
                    ).apply {
                        bottomMargin = dp(8)
                    }
                )

                otherApps.forEach { app ->
                    val row = getCachedAppRow(app)

                    appList.addView(
                        row,
                        LinearLayout.LayoutParams(
                            -1,
                            dp(65)
                        ).apply {
                            bottomMargin = dp(7)
                        }
                    )
                }
            }
        }

        updateSelectedCounters()
    }

    // Reuse recently displayed rows, while bounding the cache to control memory use.
    private fun getCachedAppRow(app: AppInfo): LinearLayout {
        appRowCache[app.packageName]?.let { cachedRow ->
            appCheckBoxCache[app.packageName]?.let { checkBox ->
                visibleAppCheckBoxes.add(checkBox)
            }
            return cachedRow
        }

        val row = createAppRow(app)
        appRowCache[app.packageName] = row
        appCheckBoxCache[app.packageName]?.let { checkBox ->
            visibleAppCheckBoxes.add(checkBox)
        }

        while (appRowCache.size > maxCachedAppRows) {
            val oldestPackage = appRowCache.entries.iterator().next().key
            appRowCache.remove(oldestPackage)
            appCheckBoxCache.remove(oldestPackage)
        }

        return row
    }

    // Creates a row once. showApps() reuses cached instances while they remain in the LRU cache.
    private fun createAppRow(app: AppInfo): LinearLayout {

        val isSelected = selectedGames.contains(app.packageName)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL

            setPadding(
                dp(12),
                dp(8),
                dp(12),
                dp(8)
            )

            background = makeCard(
                if (isSelected) {
                    Color.rgb(20, 43, 64)
                } else {
                    cardColor
                },
                14
            )
        }

        val icon = ImageView(this).apply {
            setImageDrawable(app.appIcon)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }

        row.addView(
            icon,
            LinearLayout.LayoutParams(
                dp(43),
                dp(43)
            )
        )

        val checkBox = CheckBox(this).apply {

            text = app.appName
            textSize = 13.5f

            setTextColor(
                if (isSelected) {
                    Color.WHITE
                } else {
                    Color.rgb(222, 232, 242)
                }
            )

            typeface = if (isSelected) {
                Typeface.DEFAULT_BOLD
            } else {
                Typeface.DEFAULT
            }

            isChecked = isSelected

            buttonTintList = ColorStateList(
                arrayOf(
                    intArrayOf(android.R.attr.state_checked),
                    intArrayOf()
                ),
                intArrayOf(
                    accentColor,
                    Color.rgb(105, 133, 158)
                )
            )

            isEnabled =
                protectionState != GameFirewallVpnService.STATUS_ACTIVE &&
                protectionState != GameFirewallVpnService.STATUS_STARTING &&
                !protectionRequestPending

            setPadding(
                dp(5),
                0,
                0,
                0
            )

            setOnCheckedChangeListener { _, checked ->

                if (
                    protectionState == GameFirewallVpnService.STATUS_ACTIVE ||
                    protectionState == GameFirewallVpnService.STATUS_STARTING ||
                    protectionRequestPending
                ) {
                    return@setOnCheckedChangeListener
                }

                if (checked) {
                    selectedGames.add(app.packageName)
                } else {
                    selectedGames.remove(app.packageName)
                }

                AppPrefs.saveSelectedGames(
                    this@MainActivity,
                    selectedGames
                )

                // Recreate only the row whose selected styling/group changed.
                appRowCache.remove(app.packageName)
                appCheckBoxCache.remove(app.packageName)

                showApps()
            }
        }

        appCheckBoxCache[app.packageName] = checkBox

        row.addView(
            checkBox,
            LinearLayout.LayoutParams(
                0,
                dp(52),
                1f
            ).apply {
                marginStart = dp(7)
            }
        )

        if (isSelected) {

            val selectedIndicator = TextView(this).apply {
                text = "✓"
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(accentColor)
                gravity = Gravity.CENTER
            }

            row.addView(
                selectedIndicator,
                LinearLayout.LayoutParams(
                    dp(24),
                    dp(24)
                )
            )
        }

        return row
    }

    // --------------------------------------------------
    // Selected counters
    // --------------------------------------------------

    private fun updateSelectedCounters() {

        val count = selectedGames.size

        if (::selectedCountText.isInitialized) {
            selectedCountText.text = count.toString()
        }

        if (::sectionCountText.isInitialized) {
            sectionCountText.text = "$count SELECTED"
        }
        if (::homeAllowedCountText.isInitialized) {
            homeAllowedCountText.text = "●  $count"
        }
        if (::homeProtectedCountText.isInitialized) {
            val total = repository.getUserApps().size + repository.getSystemApps().size
            homeProtectedCountText.text = "▦  ${maxOf(0, total - count)}"
        }
    }
}
