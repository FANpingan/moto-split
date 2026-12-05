package com.esp32.mirror

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.res.Configuration
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.media.projection.MediaProjectionConfig
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.esp32.mirror.profile.AppProfile
import com.esp32.mirror.profile.AppProfileRepository
import com.esp32.mirror.ui.UiTheme
import kotlin.math.roundToInt

class MainActivity : Activity() {
    companion object {
        private const val PROJECTION_REQUEST = 1001
        private const val NOTIFICATION_REQUEST = 1002
        private const val PREFS = "mirror"
    }

    private lateinit var host: EditText
    private lateinit var port: EditText
    private lateinit var fastMode: CheckBox
    private lateinit var smartEnabled: CheckBox
    private lateinit var smartAutoApply: CheckBox
    private lateinit var smartManualLock: CheckBox
    private lateinit var action: Button
    private lateinit var deviceAction: Button
    private lateinit var statusText: TextView
    private lateinit var deviceStatusText: TextView
    private lateinit var accessibilityStatus: TextView
    private lateinit var smartStatus: TextView
    private lateinit var profilePickerButton: Button
    private lateinit var profileStatus: TextView
    private lateinit var foregroundPermissionButton: Button
    private lateinit var homeBadge: TextView
    private lateinit var homeTitle: TextView
    private lateinit var homeDetail: TextView
    private lateinit var homeTarget: TextView
    private lateinit var homeViewport: TextView
    private lateinit var topStatus: TextView
    private var pages: List<View> = emptyList()
    private var navItems: List<NavItem> = emptyList()
    private var currentPage = 0
    private var pendingStart = false
    private var cachedProfiles: List<AppProfile> = emptyList()
    private val profileRepository by lazy { AppProfileRepository(this) }
    private val statusHandler = Handler(Looper.getMainLooper())
    private val statusUpdater = object : Runnable {
        override fun run() {
            updateServiceState()
            statusHandler.postDelayed(this, 500)
        }
    }

    private data class NavItem(
        val root: LinearLayout,
        val icon: TextView,
        val label: TextView,
        val title: String
    )

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiTheme.background()
        }
        root.addView(buildTopBar(), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        val pageContainer = FrameLayout(this)
        pages = buildPages(prefs)
        pages.forEach { page ->
            page.visibility = View.GONE
            pageContainer.addView(
                page,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
        root.addView(
            pageContainer,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )
        root.addView(buildBottomNavigation(), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        root.setOnApplyWindowInsetsListener { view, insets ->
            val top: Int
            val bottom: Int
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                top = bars.top
                bottom = bars.bottom
            } else {
                @Suppress("DEPRECATION")
                top = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                bottom = insets.systemWindowInsetBottom
            }
            view.setPadding(0, top, 0, bottom)
            insets
        }
        setContentView(root)
        root.requestApplyInsets()
        switchPage(0, animate = false)
        syncSmartControls()
        updateServiceState()
        maybeRequestNotifications()
    }

    private fun buildTopBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(8))
        }
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        titles.addView(TextView(this).apply {
            text = "moto助手"
            setTextColor(UiTheme.TEXT)
            textSize = 19f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        titles.addView(TextView(this).apply {
            text = "SMART VIEWPORT"
            setTextColor(UiTheme.CYAN)
            textSize = 9f
            letterSpacing = 0.16f
        })
        bar.addView(titles, LinearLayout.LayoutParams(
            0,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            1f
        ))
        topStatus = TextView(this).apply {
            text = "待机"
            setTextColor(UiTheme.MUTED)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = pill(UiTheme.SURFACE_RAISED, UiTheme.BORDER)
        }
        bar.addView(topStatus)
        return bar
    }

    private fun buildBottomNavigation(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(10), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.rgb(8, 20, 34))
                setStroke(dp(1), UiTheme.BORDER)
            }
        }
        navItems = listOf(
            "⌂" to "首页",
            "◉" to "设备",
            "▣" to "取景",
            "•••" to "更多"
        ).mapIndexed { index, (iconText, title) ->
            val itemRoot = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(5), dp(6), dp(5))
                isClickable = true
                setOnClickListener { switchPage(index) }
            }
            val icon = TextView(this).apply {
                text = iconText
                gravity = Gravity.CENTER
                textSize = 19f
                setTextColor(UiTheme.MUTED)
            }
            val label = TextView(this).apply {
                text = title
                gravity = Gravity.CENTER
                textSize = 10f
                setTextColor(UiTheme.MUTED)
            }
            itemRoot.addView(icon)
            itemRoot.addView(label)
            bar.addView(itemRoot, LinearLayout.LayoutParams(0, dp(56), 1f))
            NavItem(itemRoot, icon, label, title)
        }
        return bar
    }

    private fun buildPages(prefs: android.content.SharedPreferences): List<View> {
        return listOf(
            buildHomePage(),
            buildDevicePage(prefs),
            buildViewportPage(),
            buildMorePage()
        )
    }

    private fun page(title: String, subtitle: String): Pair<ScrollView, LinearLayout> {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(18))
            addView(TextView(this@MainActivity).apply {
                text = title
                setTextColor(UiTheme.TEXT)
                textSize = 24f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            })
            addView(TextView(this@MainActivity).apply {
                text = subtitle
                setTextColor(UiTheme.MUTED)
                textSize = 12f
                setPadding(0, dp(2), 0, dp(12))
            })
        }
        return ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            addView(content)
        } to content
    }

    private fun buildHomePage(): View {
        val (page, content) = page("控制中心", "设备状态与常用操作")
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(14, 59, 77), Color.rgb(14, 27, 63))
            ).apply {
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1), Color.rgb(35, 110, 137))
            }
        }
        homeBadge = TextView(this).apply {
            text = "●  设备待机"
            setTextColor(UiTheme.AMBER)
            textSize = 11f
            letterSpacing = 0.06f
        }
        hero.addView(homeBadge)
        homeTitle = TextView(this).apply {
            text = "准备好开始传屏"
            setTextColor(UiTheme.TEXT)
            textSize = 27f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, dp(10), 0, 0)
        }
        hero.addView(homeTitle)
        homeDetail = TextView(this).apply {
            text = "连接 xshixiong 后，一键把手机画面发送到 ESP32。"
            setTextColor(UiTheme.TEXT_SECONDARY)
            textSize = 13f
            setPadding(0, dp(7), 0, 0)
        }
        hero.addView(homeDetail)
        content.addView(hero, cardParams())

        val statusCard = UiTheme.cardLayout(this, "实时状态")
        homeTarget = statusRow(statusCard, "当前应用", "尚未识别")
        homeViewport = statusRow(statusCard, "取景模式", "经典视野")
        statusRow(statusCard, "设备地址", "192.168.4.1")
        statusText = TextView(this).apply {
            text = MirrorService.status
            setTextColor(UiTheme.MUTED)
            textSize = 11f
            setPadding(0, dp(10), 0, 0)
        }
        statusCard.addView(statusText, matchWrap())
        content.addView(statusCard, cardParams())

        val quick = UiTheme.cardLayout(this, "快速操作")
        action = Button(this).apply {
            text = if (MirrorService.running) "停止传屏" else "开始传屏"
            setOnClickListener { toggleMirror() }
        }
        UiTheme.primaryButton(this, action)
        quick.addView(action, matchWrap())
        quick.addView(Button(this).apply {
            text = "悬浮实时选区"
            setOnClickListener { openOverlayEditor() }
        }.also { UiTheme.secondaryButton(this, it) }, matchWrap().apply {
            topMargin = dp(8)
        })
        content.addView(quick, cardParams())
        return page
    }

    private fun buildDevicePage(prefs: android.content.SharedPreferences): View {
        val (page, content) = page("设备连接", "ESP32 地址、传输质量与权限")
        val deviceCard = UiTheme.cardLayout(this, "连接参数")
        host = EditText(this).apply {
            hint = "ESP32 IP"
            setText(prefs.getString("host", "192.168.4.1"))
            inputType = InputType.TYPE_CLASS_TEXT
            isSingleLine = true
            contentDescription = "ESP32 地址"
        }
        UiTheme.styleField(this, host)
        deviceCard.addView(host, matchWrap().apply { topMargin = dp(8) })
        port = EditText(this).apply {
            hint = "UDP 端口"
            setText(prefs.getInt("port", 81).toString())
            inputType = InputType.TYPE_CLASS_NUMBER
            isSingleLine = true
            contentDescription = "传屏端口"
        }
        UiTheme.styleField(this, port)
        deviceCard.addView(port, matchWrap().apply { topMargin = dp(8) })
        content.addView(deviceCard, cardParams())

        val qualityCard = UiTheme.cardLayout(this, "画面与传输")
        fastMode = CheckBox(this).apply {
            text = "极速模式  RGB332 更低延迟"
            isChecked = prefs.getBoolean("fast_mode", true)
        }
        UiTheme.styleCheck(this, fastMode)
        qualityCard.addView(fastMode, matchWrap())
        content.addView(qualityCard, cardParams())

        val permissionCard = UiTheme.cardLayout(this, "连接与权限")
        deviceStatusText = TextView(this).apply {
            text = MirrorService.status
            setTextColor(UiTheme.MUTED)
            textSize = 12f
        }
        permissionCard.addView(deviceStatusText)
        accessibilityStatus = TextView(this).apply {
            textSize = 13f
            setTextColor(UiTheme.TEXT_SECONDARY)
            setPadding(0, dp(10), 0, 0)
        }
        permissionCard.addView(accessibilityStatus)
        permissionCard.addView(Button(this).apply {
            text = "开启远程触控权限"
            setOnClickListener { openAccessibilitySettings() }
        }.also { UiTheme.secondaryButton(this, it) }, matchWrap().apply {
            topMargin = dp(10)
        })
        deviceAction = Button(this).apply {
            text = if (MirrorService.running) "停止传屏" else "开始传屏"
            setOnClickListener { toggleMirror() }
        }
        UiTheme.primaryButton(this, deviceAction)
        permissionCard.addView(deviceAction, matchWrap().apply {
            topMargin = dp(10)
        })
        content.addView(permissionCard, cardParams())
        return page
    }

    private fun buildViewportPage(): View {
        val (page, content) = page("智能取景", "自由构图、应用配置与实时选区")
        val smartCard = UiTheme.cardLayout(this, "取景引擎")
        smartEnabled = CheckBox(this).apply {
            text = "启用智能自由取景"
            isChecked = profileRepository.isSmartEnabled()
        }
        smartAutoApply = CheckBox(this).apply {
            text = "按前台应用自动切换"
            isChecked = profileRepository.isAutoApplyEnabled()
        }
        smartManualLock = CheckBox(this).apply {
            text = "锁定当前布局"
            isChecked = profileRepository.isManualLocked()
        }
        listOf(smartEnabled, smartAutoApply, smartManualLock).forEach {
            UiTheme.styleCheck(this, it)
            smartCard.addView(it, matchWrap())
        }
        smartEnabled.setOnCheckedChangeListener { _, _ -> saveSmartSettings() }
        smartAutoApply.setOnCheckedChangeListener { _, _ -> saveSmartSettings() }
        smartManualLock.setOnCheckedChangeListener { _, _ -> saveSmartSettings() }
        smartStatus = TextView(this).apply {
            textSize = 12f
            setTextColor(UiTheme.TEXT_SECONDARY)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(UiTheme.SURFACE_RAISED)
            }
        }
        smartCard.addView(smartStatus, matchWrap().apply {
            topMargin = dp(10)
        })
        content.addView(smartCard, cardParams())

        val profileCard = UiTheme.cardLayout(this, "配置方案")
        profileStatus = TextView(this).apply {
            setTextColor(UiTheme.TEXT_SECONDARY)
            textSize = 12f
            setPadding(0, dp(8), 0, dp(10))
        }
        profileCard.addView(profileStatus, matchWrap())
        profilePickerButton = Button(this).apply {
            setOnClickListener { showProfilePicker() }
        }
        UiTheme.secondaryButton(this, profilePickerButton)
        profileCard.addView(profilePickerButton, matchWrap())
        profileCard.addView(Button(this).apply {
            text = "删除已保存配置"
            setOnClickListener { showDeleteProfileDialog() }
        }.also {
            UiTheme.secondaryButton(this, it)
            it.setTextColor(UiTheme.RED)
        }, matchWrap().apply {
            topMargin = dp(8)
        })
        profileCard.addView(Button(this).apply {
            text = "保存当前为配置"
            setOnClickListener { showSaveProfileDialog() }
        }.also { UiTheme.primaryButton(this, it) }, matchWrap().apply {
            topMargin = dp(8)
        })
        foregroundPermissionButton = Button(this).apply {
            text = "开启前台识别权限"
            setOnClickListener { openAccessibilitySettings() }
        }
        UiTheme.secondaryButton(this, foregroundPermissionButton)
        profileCard.addView(foregroundPermissionButton, matchWrap().apply {
            topMargin = dp(8)
        })
        profileCard.addView(UiTheme.body(
            this,
            "应用配置后可直接切换不同构图；开启前台识别后，进入已保存配置的应用会"
                + "自动应用对应构图。"
        ).apply {
            setPadding(0, dp(12), 0, 0)
        })
        content.addView(profileCard, cardParams())

        val editCard = UiTheme.cardLayout(this, "选区编辑器")
        editCard.addView(Button(this).apply {
            text = "悬浮实时选区"
            setOnClickListener { openOverlayEditor() }
        }.also { UiTheme.primaryButton(this, it) }, matchWrap())
        editCard.addView(UiTheme.body(
            this,
            "悬浮模式只在选区与工具栏上拦截触摸，选区外可继续操作目标 App。\n" +
                "编辑器中可切换圆屏或方屏遮罩。"
        ).apply {
            setPadding(0, dp(12), 0, 0)
        })
        content.addView(editCard, cardParams())
        return page
    }

    private fun buildMorePage(): View {
        val (page, content) = page("更多", "使用说明与安全提示")
        val about = UiTheme.cardLayout(this, "关于 moto助手")
        val appVersion = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull() ?: ""
        about.addView(UiTheme.body(
            this,
            "版本 $appVersion\n" +
                "ESP32-C3 无线显示与智能取景控制端"
        ))
        content.addView(about, cardParams())

        val security = UiTheme.cardLayout(this, "开放热点提示")
        security.addView(UiTheme.body(
            this,
            "当前热点 xshixiong 为开放网络，无连接密码。\n" +
                "建议仅在可信环境中使用；开放热点不提供链路加密保护。",
            UiTheme.AMBER
        ))
        content.addView(security, cardParams())

        val guide = UiTheme.cardLayout(this, "兼容性")
        guide.addView(UiTheme.body(
            this,
            "Android 14 及以上会在启动时显示系统录屏授权框；moto助手会锁定"
                + "“整个屏幕”，单个应用选项由系统禁用。\n"
                + "自动切换应用配置需要开启“远程触控与前台应用识别”无障碍服务。"
        ))
        content.addView(guide, cardParams())
        return page
    }

    private fun statusRow(parent: LinearLayout, label: String, value: String): TextView {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(7), 0, dp(7))
        }
        row.addView(TextView(this).apply {
            text = label
            setTextColor(UiTheme.MUTED)
            textSize = 12f
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val valueView = TextView(this).apply {
            text = value
            setTextColor(UiTheme.TEXT)
            textSize = 12f
            gravity = Gravity.END
            maxLines = 1
        }
        row.addView(valueView)
        parent.addView(row, matchWrap())
        return valueView
    }

    @Suppress("DEPRECATION")
    private fun switchPage(index: Int, animate: Boolean = true) {
        if (index !in pages.indices) return
        val previous = currentPage
        currentPage = index
        pages.forEachIndexed { pageIndex, page ->
            if (pageIndex == index) {
                page.visibility = View.VISIBLE
                if (animate) {
                    page.alpha = 0f
                    page.translationY = dp(8).toFloat()
                    page.animate().alpha(1f).translationY(0f).setDuration(180).start()
                } else {
                    page.alpha = 1f
                    page.translationY = 0f
                }
            } else if (page.visibility != View.GONE) {
                page.animate().cancel()
                page.visibility = View.GONE
            }
        }
        navItems.forEachIndexed { navIndex, item ->
            val selected = navIndex == index
            item.icon.setTextColor(if (selected) UiTheme.CYAN else UiTheme.MUTED)
            item.label.setTextColor(if (selected) UiTheme.CYAN else UiTheme.MUTED)
            item.root.background = if (selected) {
                GradientDrawable().apply {
                    cornerRadius = dp(15).toFloat()
                    setColor(Color.rgb(11, 42, 62))
                }
            } else {
                null
            }
        }
        if (previous != index) {
            window.decorView.announceForAccessibility(navItems[index].title)
        }
    }

    override fun onResume() {
        super.onResume()
        syncSmartControls()
        refreshProfileControls()
        updateServiceState()
        statusHandler.removeCallbacks(statusUpdater)
        statusHandler.post(statusUpdater)
    }

    override fun onPause() {
        statusHandler.removeCallbacks(statusUpdater)
        saveSmartSettings()
        super.onPause()
    }

    private fun updateServiceState() {
        val running = MirrorService.running
        action.text = if (running) "停止传屏" else "开始传屏"
        deviceAction.text = action.text
        statusText.text = MirrorService.status
        deviceStatusText.text = MirrorService.status
        topStatus.text = if (running) "●  传输中" else "●  待机"
        topStatus.setTextColor(if (running) UiTheme.GREEN else UiTheme.AMBER)
        topStatus.background = pill(
            if (running) Color.rgb(13, 52, 45) else Color.rgb(48, 39, 22),
            if (running) Color.rgb(38, 110, 87) else Color.rgb(116, 87, 36)
        )
        homeBadge.text = if (running) "●  无线显示运行中" else "●  设备待机"
        homeBadge.setTextColor(if (running) UiTheme.GREEN else UiTheme.AMBER)
        homeTitle.text = if (running) "画面正在传输" else "准备好开始传屏"
        homeDetail.text = if (running) {
            "ESP32 已连接，当前画面由智能取景引擎实时合成。"
        } else {
            "连接 xshixiong 后，一键把手机画面发送到 ESP32。"
        }

        accessibilityStatus.text =
            if (MirrorAccessibilityService.isEnabled(this)) {
                "远程触控与前台应用识别：已开启"
            } else {
                "远程触控与前台应用识别：未开启"
            }
        accessibilityStatus.setTextColor(
            if (MirrorAccessibilityService.isEnabled(this)) UiTheme.GREEN else UiTheme.RED
        )
        val packageName = profileRepository.lastForegroundPackage()
            .ifBlank { "尚未识别" }
        val recognition = when {
            !profileRepository.isSmartEnabled() -> "智能取景未启用"
            !profileRepository.isAutoApplyEnabled() -> "自动切换已关闭"
            !MirrorAccessibilityService.isEnabled(this) -> "等待前台识别权限"
            profileRepository.isManualLocked() -> "当前布局已锁定"
            else -> "自动切换运行中"
        }
        smartStatus.text =
            "当前应用  $packageName\n" +
                "取景状态  ${if (profileRepository.isSmartEnabled()) "智能取景" else "经典视野"}\n" +
                "运行策略  $recognition" +
                MirrorService.currentProfileLabel()
                    .takeIf { it.isNotBlank() }
                    ?.let { "\n当前配置  $it" }
                    .orEmpty()
        homeTarget.text = packageName
        homeViewport.text = if (profileRepository.isSmartEnabled()) {
            "智能取景" + MirrorService.currentProfileLabel()
                .takeIf { it.isNotBlank() }
                ?.let { " · $it" }
                .orEmpty()
        } else {
            "经典视野"
        }
    }

    private fun syncSmartControls() {
        smartEnabled.isChecked = profileRepository.isSmartEnabled()
        smartAutoApply.isChecked = profileRepository.isAutoApplyEnabled()
        smartManualLock.isChecked = profileRepository.isManualLocked()
    }

    private fun toggleMirror() {
        if (MirrorService.running) {
            startService(
                Intent(this, MirrorService::class.java).setAction(MirrorService.ACTION_STOP)
            )
            updateServiceState()
            return
        }
        saveSettings()
        saveSmartSettings()
        pendingStart = true
        maybeRequestNotifications()
        if (Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            requestProjection()
        }
    }

    private fun requestProjection() {
        val manager =
            getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val captureIntent = if (Build.VERSION.SDK_INT >= 34) {
            manager.createScreenCaptureIntent(
                MediaProjectionConfig.createConfigForDefaultDisplay()
            )
        } else {
            manager.createScreenCaptureIntent()
        }
        startActivityForResult(captureIntent, PROJECTION_REQUEST)
    }

    private fun maybeRequestNotifications() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                NOTIFICATION_REQUEST
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == NOTIFICATION_REQUEST && pendingStart) {
            requestProjection()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PROJECTION_REQUEST) return
        pendingStart = false
        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(this, "未授予屏幕录制权限", Toast.LENGTH_SHORT).show()
            return
        }
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val intent = Intent(this, MirrorService::class.java).apply {
            action = MirrorService.ACTION_START
            putExtra("resultCode", resultCode)
            putExtra("resultData", data)
            putExtra("host", prefs.getString("host", "192.168.4.1"))
            putExtra("port", prefs.getInt("port", 81))
            putExtra("fast_mode", prefs.getBoolean("fast_mode", true))
        }
        startForegroundService(intent)
    }

    private fun saveSettings() {
        val portNumber = port.text.toString().toIntOrNull()
            ?.coerceIn(1, 65535) ?: 81
        port.setText(portNumber.toString())
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString(
                "host",
                host.text.toString().trim().ifEmpty { "192.168.4.1" }
            )
            .putInt("port", portNumber)
            .putBoolean("fast_mode", fastMode.isChecked)
            .apply()
    }

    private fun saveSmartSettings() {
        profileRepository.setSmartEnabled(smartEnabled.isChecked)
        profileRepository.setAutoApplyEnabled(smartAutoApply.isChecked)
        profileRepository.setManualLocked(smartManualLock.isChecked)
        MirrorService.refreshSmartSettings()
        refreshProfileControls()
    }

    private fun refreshProfileControls() {
        if (!::profilePickerButton.isInitialized || !::profileStatus.isInitialized) return
        cachedProfiles = profileRepository.listProfiles().sortedWith(
            compareBy<AppProfile>(
                { it.packageName == AppProfile.GLOBAL_PACKAGE },
                { profileTargetLabel(it.packageName) },
                { it.profileName }
            )
        )
        val active = profileRepository.activeProfile()
            ?: cachedProfiles.firstOrNull()
        profilePickerButton.text = active?.let {
            "切换配置 · ${profileDisplayLabel(it)}"
        } ?: "切换配置"
        val foregroundPackage = profileRepository.lastForegroundPackage()
        val foregroundLabel = foregroundPackage
            .ifBlank { "尚未识别" }
            .let(::profileTargetLabel)
        val autoState = when {
            !profileRepository.isSmartEnabled() -> "智能取景未启用"
            !profileRepository.isAutoApplyEnabled() -> "已关闭"
            !MirrorAccessibilityService.isEnabled(this) -> "需要开启前台识别权限"
            profileRepository.isManualLocked() -> "当前布局已锁定"
            else -> "运行中"
        }
        profileStatus.text =
            "已保存 ${cachedProfiles.size} 套配置\n" +
                "当前前台 $foregroundLabel\n" +
                "自动切换 $autoState"
        foregroundPermissionButton.visibility =
            if (MirrorAccessibilityService.isEnabled(this)) View.GONE else View.VISIBLE
    }

    private fun showProfilePicker() {
        refreshProfileControls()
        if (cachedProfiles.isEmpty()) {
            Toast.makeText(this, "还没有可用的配置", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = cachedProfiles.map(::profileDisplayLabel).toTypedArray()
        val activeIndex = cachedProfiles.indexOfFirst {
            it.profileId == profileRepository.activeProfileId()
        }.coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("切换配置")
            .setSingleChoiceItems(labels, activeIndex) { dialog, index ->
                cachedProfiles.getOrNull(index)?.let(::applyProfile)
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun applyProfile(profile: AppProfile) {
        val updated = profileRepository.save(profile)
        profileRepository.setSmartEnabled(true)
        profileRepository.setActiveProfile(updated.profileId)
        MirrorService.applySmartLayout(updated.layout, updated.profileName)
        syncSmartControls()
        refreshProfileControls()
        updateServiceState()
        val message = if (MirrorService.running) {
            "已应用配置：${updated.profileName}"
        } else {
            "已设为下次启动配置：${updated.profileName}"
        }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun showDeleteProfileDialog() {
        refreshProfileControls()
        val deletable = cachedProfiles.filter {
            it.packageName != AppProfile.GLOBAL_PACKAGE
        }
        if (deletable.isEmpty()) {
            Toast.makeText(this, "还没有可删除的应用配置", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = deletable.map(::profileDisplayLabel).toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("选择要删除的配置")
            .setItems(labels) { _, index ->
                val profile = deletable.getOrNull(index) ?: return@setItems
                AlertDialog.Builder(this)
                    .setTitle("删除配置？")
                    .setMessage(profileDisplayLabel(profile))
                    .setPositiveButton("删除") { _, _ ->
                        val activeWasDeleted =
                            profileRepository.activeProfileId() == profile.profileId
                        if (profileRepository.delete(profile.profileId)) {
                            MirrorService.refreshSmartSettings()
                            refreshProfileControls()
                            updateServiceState()
                            val suffix = if (activeWasDeleted) {
                                "，已回退到全局默认"
                            } else {
                                ""
                            }
                            Toast.makeText(
                                this,
                                "已删除 ${profile.profileName}$suffix",
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            Toast.makeText(
                                this,
                                "该配置无法删除",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showSaveProfileDialog() {
        val active = profileRepository.activeProfile()
            ?: profileRepository.globalDefault()
        val foregroundPackage = profileRepository.lastForegroundPackage()
            .ifBlank { active.packageName }
            .ifBlank { AppProfile.GLOBAL_PACKAGE }
        val orientation = profileRepository.lastForegroundOrientation()
            .takeIf { it != Configuration.ORIENTATION_UNDEFINED && it != 0 }
            ?: active.orientation.takeIf { it != 0 }
            ?: resources.configuration.orientation
        val layout = MirrorService.currentSmartLayout()?.layout ?: active.layout
        val existingForTarget = cachedProfiles.count { it.packageName == foregroundPackage }
        val input = EditText(this).apply {
            hint = "配置名称"
            setText("${profileTargetLabel(foregroundPackage)} ${existingForTarget + 1}")
            setSelectAllOnFocus(true)
        }
        AlertDialog.Builder(this)
            .setTitle("保存当前配置")
            .setMessage(
                "将当前构图保存为「${profileTargetLabel(foregroundPackage)}」的独立方案。"
            )
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                val name = input.text.toString().trim()
                    .ifBlank { "${profileTargetLabel(foregroundPackage)} 配置" }
                val saved = profileRepository.save(
                    AppProfile(
                        profileName = name,
                        packageName = foregroundPackage,
                        orientation = orientation,
                        layout = layout,
                        autoApply = true
                    )
                )
                profileRepository.setSmartEnabled(true)
                profileRepository.setActiveProfile(saved.profileId)
                MirrorService.applySmartLayout(saved.layout, saved.profileName)
                refreshProfileControls()
                updateServiceState()
                Toast.makeText(
                    this,
                    "已保存配置：${saved.profileName}",
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun profileDisplayLabel(profile: AppProfile): String {
        val target = profileTargetLabel(profile.packageName)
        val orientation = orientationLabel(profile.orientation)
        val base = profile.profileName.replace(profile.packageName, target)
        return buildString {
            append(base)
            if (!contains(target)) append(" · ").append(target)
            if (!contains(orientation)) append(" · ").append(orientation)
        }
    }

    private fun profileTargetLabel(packageName: String): String = when (packageName) {
        AppProfile.GLOBAL_PACKAGE -> "所有应用"
        "com.autonavi.minimap" -> "高德地图"
        "tv.danmaku.bili" -> "哔哩哔哩"
        "com.tencent.mm" -> "微信"
        "com.ss.android.ugc.aweme" -> "抖音"
        else -> runCatching {
            val info = packageManager.getApplicationInfo(packageName, 0)
            packageManager.getApplicationLabel(info).toString()
        }.getOrElse { packageName }
    }

    private fun orientationLabel(orientation: Int): String = when (orientation) {
        Configuration.ORIENTATION_PORTRAIT -> "竖屏"
        Configuration.ORIENTATION_LANDSCAPE -> "横屏"
        else -> "横竖屏通用"
    }

    private fun openAccessibilitySettings() {
        Toast.makeText(
            this,
            "在列表中找到 moto助手，并开启“远程触控与前台识别”",
            Toast.LENGTH_LONG
        ).show()
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun openOverlayEditor() {
        if (!MirrorService.running) {
            Toast.makeText(this, "请先开始传屏", Toast.LENGTH_LONG).show()
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
            }
            Toast.makeText(
                this,
                "允许后再次点击“悬浮实时选区”",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        startService(
            Intent(this, ViewportOverlayService::class.java)
                .setAction(ViewportOverlayService.ACTION_START)
        )
    }

    private fun pill(fill: Int, stroke: Int): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            setColor(fill)
            setStroke(dp(1), stroke)
        }

    private fun cardParams(): LinearLayout.LayoutParams =
        matchWrap().apply {
            bottomMargin = dp(14)
        }

    private fun matchWrap(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).roundToInt()
}
