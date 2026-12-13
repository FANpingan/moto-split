package com.esp32.mirror

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ContentValues
import android.content.res.Configuration
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.RippleDrawable
import android.media.MediaScannerConnection
import android.media.projection.MediaProjectionManager
import android.media.projection.MediaProjectionConfig
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.provider.MediaStore
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.esp32.mirror.profile.AppProfile
import com.esp32.mirror.profile.AppProfileRepository
import com.esp32.mirror.ui.UiTheme
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : Activity() {
    companion object {
        private const val PROJECTION_REQUEST = 1001
        private const val NOTIFICATION_REQUEST = 1002
        private const val STORAGE_REQUEST = 1003
        private const val PREFS = "mirror"
        private const val DOUYIN_PROFILE_URL = "https://v.douyin.com/Oo8Ewf7N7bg/"
        private const val DOUYIN_ID = "77348714032"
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
    private lateinit var navigationDashboardButton: Button
    private lateinit var navigationDashboardStatus: TextView
    private lateinit var navigationCaptureButton: Button
    private lateinit var navigationPermissionButton: Button
    private lateinit var homeBadge: TextView
    private lateinit var homeTitle: TextView
    private lateinit var homeDetail: TextView
    private lateinit var homeTarget: TextView
    private lateinit var homeViewport: TextView
    private lateinit var topStatus: TextView
    private lateinit var monitorStatus: TextView
    private lateinit var monitorAction: TextView
    private lateinit var monitorDistance: TextView
    private lateinit var monitorSource: TextView
    private lateinit var monitorCurrentRoad: TextView
    private lateinit var monitorNextRoad: TextView
    private lateinit var monitorRemaining: TextView
    private lateinit var monitorEta: TextView
    private lateinit var monitorLane: TextView
    private lateinit var monitorLight: TextView
    private lateinit var monitorRaw: TextView
    private lateinit var monitorHistory: TextView
    private lateinit var monitorPermissionButton: Button
    private lateinit var navigationLivePreview: ImageView
    private lateinit var navigationLivePreviewStatus: TextView
    private var pages: List<View> = emptyList()
    private var navItems: List<NavItem> = emptyList()
    private var currentPage = 0
    private var pendingStart = false
    private var launchMirrorRequested = false
    private var pendingNavigationCaptureStart = false
    private var startNavigationAfterProjection = false
    private var pendingQrResource = 0
    private var pendingQrFileName = ""
    private var navigationPreviewHasFrame = false
    private var navigationPreviewBitmap: Bitmap? = null
    private var cachedProfiles: List<AppProfile> = emptyList()
    private var lastListenerReconnectAt = 0L
    private val profileRepository by lazy { AppProfileRepository(this) }
    private val statusHandler = Handler(Looper.getMainLooper())
    private val statusUpdater = object : Runnable {
        override fun run() {
            updateServiceState()
            statusHandler.postDelayed(this, 500)
        }
    }
    private val previewUpdater = object : Runnable {
        override fun run() {
            if (currentPage == 3) {
                refreshNavigationLivePreview(MirrorService.running)
            }
            statusHandler.postDelayed(this, 250)
        }
    }

    private data class NavItem(
        val root: LinearLayout,
        val icon: TextView,
        val label: TextView,
        val title: String,
        val pageIndex: Int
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
        ensureNavigationCaptureRunning()
        statusHandler.postDelayed({ startMirrorOnLaunch() }, 350L)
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
            text = "WIRELESS COMPANION"
            setTextColor(UiTheme.MUTED)
            textSize = 9.5f
            letterSpacing = 0.08f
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
                setColor(UiTheme.SURFACE)
                setStroke(dp(1), UiTheme.BORDER)
            }
        }
        navItems = listOf(
            Triple("⌂", "首页", 0),
            Triple("◉", "设备", 1),
            Triple("▣", "取景", 2),
            Triple("•••", "更多", 4)
        ).map { (iconText, title, pageIndex) ->
            val itemRoot = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(5), dp(6), dp(5))
                isClickable = true
                setOnClickListener { switchPage(pageIndex) }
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
            bar.addView(itemRoot, LinearLayout.LayoutParams(0, dp(62), 1f))
            NavItem(itemRoot, icon, label, title, pageIndex)
        }
        return bar
    }

    private fun buildPages(prefs: android.content.SharedPreferences): List<View> {
        return listOf(
            buildHomePage(),
            buildDevicePage(prefs),
            buildViewportPage(),
            buildNavigationMonitorPage(),
            buildMorePage()
        )
    }

    private fun page(title: String, subtitle: String): Pair<ScrollView, LinearLayout> {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(22))
            addView(TextView(this@MainActivity).apply {
                text = title
                setTextColor(UiTheme.TEXT)
                textSize = 30f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            })
            addView(TextView(this@MainActivity).apply {
                text = subtitle
                setTextColor(UiTheme.MUTED)
                textSize = 12f
                setPadding(0, dp(4), 0, dp(18))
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
            setPadding(dp(22), dp(20), dp(22), dp(20))
            background = GradientDrawable().apply {
                cornerRadius = dp(28).toFloat()
                setColor(UiTheme.SURFACE_RAISED)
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
        content.addView(quick, cardParams())

        val navigationCard = UiTheme.cardLayout(this, "熄屏自动副屏")
        navigationDashboardStatus = TextView(this).apply {
            setTextColor(UiTheme.TEXT_SECONDARY)
            textSize = 12f
            setPadding(0, dp(8), 0, dp(10))
        }
        navigationCard.addView(navigationDashboardStatus, matchWrap())
        navigationDashboardButton = Button(this).apply {
            setOnClickListener { toggleNavigationDashboard() }
        }
        UiTheme.primaryButton(this, navigationDashboardButton)
        navigationCard.addView(navigationDashboardButton, matchWrap())
        navigationCaptureButton = Button(this).apply {
            text = "后台采集导航（不录屏）"
            setOnClickListener { toggleNavigationCapture() }
        }
        UiTheme.secondaryButton(this, navigationCaptureButton)
        navigationCard.addView(navigationCaptureButton, matchWrap().apply {
            topMargin = dp(8)
        })
        navigationPermissionButton = Button(this).apply {
            text = "开启通知读取权限（可选）"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }
        UiTheme.secondaryButton(this, navigationPermissionButton)
        navigationCard.addView(navigationPermissionButton, matchWrap().apply {
            topMargin = dp(8)
        })
        navigationCard.addView(UiTheme.body(
            this,
            "“后台采集导航”优先连接高德 LinkSDK，并保留广播和导航通知兜底；"
                + "不需要录屏授权，适合先验证熄屏数据。"
                + "“熄屏接力”则在亮屏时保持实时投屏；手机熄屏后自动切换到自绘副屏，"
                + "亮屏后立即恢复投屏。\n"
                + "在 ESP32 上左右滑动切换页面；媒体页可点击上一曲、播放/暂停和下一曲。"
        ).apply {
            setPadding(0, dp(12), 0, 0)
        })
        navigationCard.visibility = View.GONE
        content.addView(navigationCard, cardParams())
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
        deviceCard.visibility = View.GONE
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

    private fun buildNavigationMonitorPage(): View {
        val (page, content) = page(
            "导航监看",
            "查看 ESP32 实际收到的导航画面与解析数据"
        )
        val previewCard = UiTheme.cardLayout(this, "ESP32 实时目标帧")
        val previewFrame = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.BLACK)
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), UiTheme.BORDER)
            }
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        navigationLivePreview = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "ESP32 当前传输画面"
        }
        previewFrame.addView(
            navigationLivePreview,
            FrameLayout.LayoutParams(dp(220), dp(220), Gravity.CENTER)
        )
        previewCard.addView(previewFrame, matchWrap())
        navigationLivePreviewStatus = UiTheme.body(
            this,
            if (MirrorService.running) "等待首个传输帧" else "传屏未运行"
        ).apply {
            setPadding(0, dp(10), 0, 0)
        }
        previewCard.addView(navigationLivePreviewStatus, matchWrap())
        previewCard.addView(UiTheme.body(
            this,
            "这里显示当前发往 ESP32 的 240×240 目标帧，包含亮屏传屏、智能取景和熄屏导航画面。"
        ).apply {
            setPadding(0, dp(8), 0, 0)
            textSize = 11f
        }, matchWrap())
        content.addView(previewCard, cardParams())

        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(10, 45, 69), Color.rgb(16, 30, 63))
            ).apply {
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1), Color.rgb(43, 137, 174))
            }
        }
        monitorStatus = TextView(this).apply {
            text = "●  检查通知权限"
            setTextColor(UiTheme.AMBER)
            textSize = 11f
            letterSpacing = 0.05f
        }
        hero.addView(monitorStatus)
        monitorAction = TextView(this).apply {
            text = "等待导航"
            setTextColor(UiTheme.TEXT)
            textSize = 27f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, dp(10), 0, 0)
        }
        hero.addView(monitorAction)
        monitorDistance = TextView(this).apply {
            text = "--"
            setTextColor(UiTheme.CYAN)
            textSize = 20f
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            setPadding(0, dp(5), 0, 0)
        }
        hero.addView(monitorDistance)
        monitorSource = TextView(this).apply {
            text = "尚未收到高德数据"
            setTextColor(UiTheme.TEXT_SECONDARY)
            textSize = 11.5f
            setPadding(0, dp(8), 0, 0)
        }
        hero.addView(monitorSource)
        content.addView(hero, cardParams())

        val fields = UiTheme.cardLayout(this, "解析结果")
        monitorCurrentRoad = statusRow(fields, "当前道路", "--")
        monitorNextRoad = statusRow(fields, "下一道路", "--")
        monitorRemaining = statusRow(fields, "剩余里程 / 时间", "--")
        monitorEta = statusRow(fields, "ETA / 速度", "--")
        monitorLane = statusRow(fields, "车道", "--")
        monitorLane.maxLines = 2
        monitorLane.textSize = 11.5f
        monitorLight = statusRow(fields, "红绿灯", "--")
        content.addView(fields, cardParams())

        val rawCard = UiTheme.cardLayout(this, "最近一条原始导航消息")
        monitorRaw = UiTheme.body(this, "尚未收到高德导航消息").apply {
            typeface = Typeface.MONOSPACE
            textSize = 10.5f
            setTextIsSelectable(true)
            setPadding(0, dp(8), 0, 0)
        }
        rawCard.addView(monitorRaw, matchWrap())
        content.addView(rawCard, cardParams())

        val historyCard = UiTheme.cardLayout(this, "最近导航消息")
        monitorHistory = UiTheme.body(this, "暂无记录").apply {
            typeface = Typeface.MONOSPACE
            textSize = 10.5f
            setPadding(0, dp(8), 0, 0)
        }
        historyCard.addView(monitorHistory, matchWrap())
        content.addView(historyCard, cardParams())

        val actions = UiTheme.cardLayout(this, "通知读取")
        actions.addView(Button(this).apply {
            text = "立即刷新当前通知"
            setOnClickListener {
                if (!MirrorNotificationListenerService.refreshSnapshot()) {
                    Toast.makeText(
                        this@MainActivity,
                        "通知监听尚未连接，请先开启通知使用权",
                        Toast.LENGTH_LONG
                    ).show()
                }
                updateServiceState()
            }
        }.also { UiTheme.primaryButton(this, it) }, matchWrap())
        monitorPermissionButton = Button(this).apply {
            text = "打开通知使用权设置"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }
        UiTheme.secondaryButton(this, monitorPermissionButton)
        actions.addView(monitorPermissionButton, matchWrap().apply {
            topMargin = dp(8)
        })
        actions.addView(Button(this).apply {
            text = "清空本次监看记录"
            setOnClickListener {
                NavigationMonitorRepository.clearEvents()
                updateServiceState()
            }
        }.also { UiTheme.secondaryButton(this, it) }, matchWrap().apply {
            topMargin = dp(8)
        })
        actions.addView(UiTheme.body(
            this,
            "读取高德导航广播、普通导航通知和骑行/步行副屏 res_id 通知，"
                + "内容仅保存在当前 App 内存中，"
                + "不会写入磁盘。左转、右转、车道和红绿灯必须由高德实际发送，"
                + "缺失字段不会补造。"
        ).apply {
            setPadding(0, dp(12), 0, 0)
        })
        content.addView(actions, cardParams())
        return page
    }

    private fun buildMorePage(): View {
        val (page, content) = page("更多", "关注、赞赏与关于")
        val group = supportGroup("支持")
        val card = supportCard(group)
        val version = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull().orEmpty()
        supportSettingRow(
            card = card,
            iconText = "♥",
            accent = Color.rgb(186, 54, 80),
            label = "关注作者",
            detail = "抖音 · $DOUYIN_ID",
            external = true
        ) {
            openDouyinProfile()
        }
        supportRule(card)
        supportSettingRow(
            card = card,
            iconText = "☕",
            accent = Color.rgb(185, 80, 13),
            label = "请我喝杯咖啡",
            detail = "微信 / 支付宝"
        ) {
            showSupportCoffee()
        }
        supportRule(card)
        supportSettingRow(
            card = card,
            iconText = "ⓘ",
            accent = Color.rgb(49, 123, 230),
            label = "关于 moto助手",
            detail = version
        ) {
            showSupportAbout(version)
        }
        content.addView(group, cardParams())
        return page
    }

    private fun supportGroup(title: String? = null): LinearLayout {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        if (!title.isNullOrBlank()) {
            root.addView(TextView(this).apply {
                text = title
                setTextColor(UiTheme.TEXT_SECONDARY)
                textSize = 13f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(dp(18), 0, dp(18), dp(7))
            })
        }
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiTheme.card(this@MainActivity)
        }, matchWrap())
        root.tag = root.getChildAt(root.childCount - 1)
        return root
    }

    private fun supportCard(group: LinearLayout): LinearLayout =
        group.tag as LinearLayout

    private fun supportSettingRow(
        card: LinearLayout,
        iconText: String,
        accent: Int,
        label: String,
        detail: String? = null,
        external: Boolean = false,
        onClick: () -> Unit
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(10))
            minimumHeight = dp(56)
            isClickable = true
            background = RippleDrawable(
                android.content.res.ColorStateList.valueOf(
                    Color.argb(45, 255, 255, 255)
                ),
                GradientDrawable().apply {
                    setColor(Color.TRANSPARENT)
                },
                null
            )
            setOnClickListener { onClick() }
        }
        row.addView(TextView(this).apply {
            text = iconText
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            textSize = 16f
            background = GradientDrawable().apply {
                cornerRadius = dp(7).toFloat()
                setColor(accent)
            }
        }, LinearLayout.LayoutParams(dp(29), dp(29)).apply {
            marginEnd = dp(12)
        })
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        texts.addView(TextView(this).apply {
            text = label
            setTextColor(UiTheme.TEXT)
            textSize = 16f
        })
        if (!detail.isNullOrBlank()) {
            texts.addView(TextView(this).apply {
                text = detail
                setTextColor(UiTheme.TEXT_SECONDARY)
                textSize = 12f
                setPadding(0, dp(1), 0, 0)
                maxLines = 1
            })
        }
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(this).apply {
            text = if (external) "↗" else "›"
            setTextColor(UiTheme.TEXT_SECONDARY)
            textSize = if (external) 17f else 25f
            gravity = Gravity.CENTER
        })
        card.addView(row, matchWrap())
    }

    private fun supportRule(card: LinearLayout) {
        card.addView(View(this).apply {
            setBackgroundColor(UiTheme.BORDER)
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(1)
        ).apply {
            marginStart = dp(59)
            marginEnd = dp(18)
        })
    }

    private fun showSupportAbout(version: String) {
        val packageInfo = runCatching {
            packageManager.getPackageInfo(packageName, 0)
        }.getOrNull()
        val versionCode = if (Build.VERSION.SDK_INT >= 28) {
            packageInfo?.longVersionCode ?: 0L
        } else {
            @Suppress("DEPRECATION")
            packageInfo?.versionCode?.toLong() ?: 0L
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val brand = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(26), dp(24), dp(26))
            background = UiTheme.card(this@MainActivity)
        }
        brand.addView(ImageView(this@MainActivity).apply {
            setImageResource(R.mipmap.ic_launcher)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "moto助手图标"
        }, LinearLayout.LayoutParams(dp(76), dp(76)))
        brand.addView(TextView(this@MainActivity).apply {
            text = "moto助手"
            setTextColor(UiTheme.TEXT)
            textSize = 24f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, dp(10), 0, 0)
        })
        brand.addView(TextView(this@MainActivity).apply {
            text = "版本 $version（$versionCode）"
            setTextColor(UiTheme.TEXT_SECONDARY)
            textSize = 13f
            setPadding(0, dp(4), 0, 0)
        })
        brand.addView(TextView(this@MainActivity).apply {
            text = "ESP32-C3 无线显示、导航副屏与智能取景控制端"
            setTextColor(UiTheme.TEXT_SECONDARY)
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(10), dp(8), 0)
        })
        content.addView(brand, cardParams())

        val group = supportGroup("项目与支持")
        val card = supportCard(group)
        supportSettingRow(
            card,
            "♥",
            Color.rgb(186, 54, 80),
            "关注作者",
            "抖音 · $DOUYIN_ID",
            external = true
        ) {
            openDouyinProfile()
        }
        supportRule(card)
        supportSettingRow(
            card,
            "☕",
            Color.rgb(185, 80, 13),
            "赞赏与支持",
            "微信 / 支付宝"
        ) {
            showSupportCoffee()
        }
        supportRule(card)
        supportSettingRow(
            card,
            "©",
            Color.rgb(120, 110, 180),
            "第三方许可",
            "非商业许可与车道图标授权"
        ) {
            showThirdPartyNotices()
        }
        content.addView(group, cardParams())
        content.addView(TextView(this).apply {
            text = "Copyright © 2026 FANpingan"
            setTextColor(UiTheme.MUTED)
            textSize = 12f
            setPadding(dp(8), 0, dp(8), dp(4))
        }, matchWrap())
        showSupportDialog("关于", content)
    }

    private fun showSupportCoffee() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val intro = UiTheme.cardLayout(this, "感谢你的支持")
        intro.addView(UiTheme.body(
            this,
            "赞赏完全自愿，感谢每一份心意。所有支持都会用于项目的持续开发与维护。"
        ))
        content.addView(intro, cardParams())

        val payments = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        payments.addView(
            supportPaymentCard(
                title = "微信赞赏",
                resource = R.drawable.wechat_support_qr,
                fileName = "wechat-support",
                accent = Color.rgb(23, 67, 45),
                contentColor = UiTheme.GREEN
            ),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        payments.addView(View(this), LinearLayout.LayoutParams(dp(12), 1))
        payments.addView(
            supportPaymentCard(
                title = "支付宝",
                resource = R.drawable.alipay_support_qr,
                fileName = "alipay-support",
                accent = Color.rgb(22, 52, 83),
                contentColor = Color.rgb(211, 232, 255)
            ),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        content.addView(payments, matchWrap().apply { bottomMargin = dp(22) })
        content.addView(UiTheme.body(
            this,
            "长按或点击二维码可查看完整图片。保存后可在微信或支付宝的扫一扫中从相册选择。"
        ).apply {
            setPadding(dp(8), 0, dp(8), dp(4))
            textSize = 12f
        }, matchWrap())
        showSupportDialog("请我喝杯咖啡", content)
    }

    private fun supportPaymentCard(
        title: String,
        resource: Int,
        fileName: String,
        accent: Int,
        contentColor: Int
    ): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(10), dp(14), dp(10), dp(14))
            background = UiTheme.card(this@MainActivity, 25)
        }
        card.addView(TextView(this).apply {
            text = title
            setTextColor(UiTheme.TEXT)
            textSize = 16f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
        })
        card.addView(ImageView(this).apply {
            setImageResource(resource)
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            setBackgroundColor(Color.WHITE)
            contentDescription = title
            setOnClickListener {
                showPaymentCode(title, resource, fileName)
            }
        }, LinearLayout.LayoutParams(dp(132), dp(132)).apply {
            topMargin = dp(12)
            bottomMargin = dp(12)
        })
        card.addView(Button(this).apply {
            text = "保存赞赏码"
            isAllCaps = false
            textSize = 13f
            minHeight = dp(46)
            setTextColor(contentColor)
            background = RippleDrawable(
                android.content.res.ColorStateList.valueOf(
                    Color.argb(55, 255, 255, 255)
                ),
                GradientDrawable().apply {
                    cornerRadius = dp(18).toFloat()
                    setColor(accent)
                },
                null
            )
            setOnClickListener {
                saveQrToGallery(resource, fileName)
            }
        }, matchWrap())
        return card
    }

    private fun showThirdPartyNotices() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val license = UiTheme.cardLayout(this, "moto助手")
        license.addView(UiTheme.body(
            this,
            "PolyForm Noncommercial License 1.0.0\n"
                + "Copyright © 2026 FANpingan\n\n"
                + "本项目仅允许非商业用途。第三方组件和资源遵循各自声明。"
        ))
        content.addView(license, cardParams())
        showSupportDialog("第三方许可", content)
    }

    private fun showSupportDialog(title: String, content: LinearLayout) {
        val dialog = Dialog(this)
        val shell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(28).toFloat()
                setColor(UiTheme.BACKGROUND_TOP)
                setStroke(dp(1), UiTheme.BORDER)
            }
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(14), dp(14), dp(10))
        }
        header.addView(TextView(this).apply {
            text = title
            setTextColor(UiTheme.TEXT)
            textSize = 20f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(this).apply {
            text = "完成"
            setTextColor(UiTheme.CYAN)
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(10), dp(16), dp(10))
            isClickable = true
            setOnClickListener { dialog.dismiss() }
        })
        shell.addView(header, matchWrap())
        shell.addView(ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            addView(content.apply {
                setPadding(dp(20), dp(8), dp(20), dp(24))
            })
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        ))
        dialog.setContentView(shell)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.94f).roundToInt(),
            (resources.displayMetrics.heightPixels * 0.88f).roundToInt()
        )
    }

    private fun openDouyinProfile() {
        val opened = runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(DOUYIN_PROFILE_URL)))
        }.isSuccess
        if (!opened) {
            Toast.makeText(this, "未找到可用浏览器，请复制抖音号后搜索", Toast.LENGTH_LONG).show()
        }
    }

    private fun showPaymentCode(title: String, resource: Int, fileName: String) {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val image = ImageView(this).apply {
            setImageResource(resource)
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            background = GradientDrawable().apply { setColor(Color.WHITE) }
            contentDescription = title
        }
        val frame = FrameLayout(this).apply {
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(22).toFloat()
                setColor(UiTheme.SURFACE)
            }
            addView(
                image,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    minOf(
                        dp(520),
                        (resources.displayMetrics.heightPixels * 0.52f).roundToInt()
                    ),
                    Gravity.CENTER
                )
            )
        }
        content.addView(frame, cardParams())
        content.addView(UiTheme.body(
            this,
            "保存后可在微信或支付宝的扫一扫中从相册选择。"
        ).apply {
            setPadding(dp(8), 0, dp(8), dp(12))
        }, matchWrap())
        content.addView(Button(this).apply {
            text = "保存到相册"
            setOnClickListener {
                saveQrToGallery(resource, fileName)
            }
        }.also { UiTheme.primaryButton(this, it) }, matchWrap())
        showSupportDialog(title, content)
    }

    private fun saveQrToGallery(resource: Int, fileName: String) {
        if (Build.VERSION.SDK_INT < 29 &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            pendingQrResource = resource
            pendingQrFileName = fileName
            requestPermissions(
                arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE),
                STORAGE_REQUEST
            )
            return
        }
        pendingQrResource = 0
        pendingQrFileName = ""
        Thread {
            val saved = runCatching {
                val bitmap = checkNotNull(BitmapFactory.decodeResource(resources, resource))
                try {
                    saveBitmapToGallery(bitmap, fileName)
                } finally {
                    bitmap.recycle()
                }
            }.isSuccess
            runOnUiThread {
                Toast.makeText(
                    this,
                    if (saved) "收款码已保存到相册" else "保存失败，请检查存储空间",
                    Toast.LENGTH_LONG
                ).show()
            }
        }.start()
    }

    @SuppressLint("InlinedApi")
    private fun saveBitmapToGallery(bitmap: Bitmap, baseName: String) {
        val name = "$baseName-${System.currentTimeMillis()}.png"
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/moto助手")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = checkNotNull(
                resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            )
            try {
                checkNotNull(resolver.openOutputStream(uri)).use { output ->
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                check(resolver.update(uri, values, null, null) == 1)
            } catch (failure: Exception) {
                resolver.delete(uri, null, null)
                throw failure
            }
            return
        }
        val folder = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
            "moto助手"
        )
        check(folder.isDirectory || folder.mkdirs())
        val file = File(folder, name)
        try {
            file.outputStream().use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            }
            MediaScannerConnection.scanFile(this, arrayOf(file.path), arrayOf("image/png"), null)
        } catch (failure: Exception) {
            file.delete()
            throw failure
        }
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
        navItems.forEach { item ->
            val selected = item.pageIndex == index
            item.icon.setTextColor(if (selected) UiTheme.CYAN else UiTheme.MUTED)
            item.label.setTextColor(if (selected) UiTheme.CYAN else UiTheme.MUTED)
            item.root.background = if (selected) {
                GradientDrawable().apply {
                    cornerRadius = dp(15).toFloat()
                    setColor(UiTheme.SURFACE_RAISED)
                }
            } else {
                null
            }
        }
        if (previous != index) {
            navItems.firstOrNull { it.pageIndex == index }
                ?.let { window.decorView.announceForAccessibility(it.title) }
        }
    }

    override fun onResume() {
        super.onResume()
        syncSmartControls()
        refreshProfileControls()
        updateServiceState()
        statusHandler.removeCallbacks(statusUpdater)
        statusHandler.removeCallbacks(previewUpdater)
        statusHandler.post(statusUpdater)
        statusHandler.post(previewUpdater)
    }

    override fun onPause() {
        statusHandler.removeCallbacks(statusUpdater)
        statusHandler.removeCallbacks(previewUpdater)
        saveSmartSettings()
        super.onPause()
    }

    private fun updateServiceState() {
        val running = MirrorService.running
        val navigationCaptureRunning = NavigationCaptureService.running
        val navigationDashboardOutput =
            running && MirrorService.navigationDashboardForced
        action.text = when {
            navigationDashboardOutput -> "恢复传屏"
            running -> "停止传屏"
            pendingStart -> "等待录屏授权…"
            else -> "开始传屏"
        }
        action.isEnabled = !pendingStart
        deviceAction.text = action.text
        statusText.text = MirrorService.status
        deviceStatusText.text = MirrorService.status
        topStatus.text = when {
            navigationDashboardOutput -> "●  导航副屏"
            running -> "●  传输中"
            navigationCaptureRunning -> "●  导航采集中"
            else -> "●  待机"
        }
        topStatus.setTextColor(
            if (running || navigationCaptureRunning) UiTheme.GREEN else UiTheme.AMBER
        )
        topStatus.background = pill(
            if (running || navigationCaptureRunning) {
                Color.rgb(13, 52, 45)
            } else {
                Color.rgb(48, 39, 22)
            },
            if (running || navigationCaptureRunning) {
                Color.rgb(38, 110, 87)
            } else {
                Color.rgb(116, 87, 36)
            }
        )
        refreshNavigationLivePreview(running)
        homeBadge.text = when {
            navigationDashboardOutput -> "●  导航副屏传输中"
            running -> "●  无线显示运行中"
            navigationCaptureRunning -> "●  高德导航采集中"
            else -> "●  设备待机"
        }
        homeBadge.setTextColor(
            if (running || navigationCaptureRunning) UiTheme.GREEN else UiTheme.AMBER
        )
        homeTitle.text = when {
            navigationDashboardOutput -> "导航画面正在传输"
            running -> "画面正在传输"
            navigationCaptureRunning -> "正在读取高德导航"
            else -> "准备好开始传屏"
        }
        homeDetail.text = when {
            navigationDashboardOutput ->
                "手机画面投屏已暂停，ESP32 正在直接显示导航副屏。"
            running -> "ESP32 已连接，当前画面由智能取景引擎实时合成。"
            navigationCaptureRunning -> "后台服务不录屏，熄屏后继续等待高德广播或导航通知。"
            else -> "连接 xshixiong 后，一键把手机画面发送到 ESP32。"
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
        val navigationEnabled = MirrorService.navigationDashboardEnabled
        navigationDashboardButton.text =
            if (navigationEnabled) "关闭熄屏接力" else "开启熄屏接力"
        navigationCaptureButton.text =
            if (navigationCaptureRunning) "停止后台导航采集" else "后台采集导航（不录屏）"
        val notificationReaderEnabled =
            MirrorNotificationListenerService.isEnabled(this)
        navigationDashboardStatus.text =
            if (navigationCaptureRunning) {
                "后台采集运行中 · ${NavigationCaptureService.status}"
            } else if (navigationEnabled) {
                "已开启 · ${MirrorService.navigationDashboardStatus()}"
            } else if (!notificationReaderEnabled) {
                "LinkSDK 可接收导航；通知权限仅用于消息和媒体"
            } else {
                "亮屏实时投屏 · 熄屏后自动切换副屏"
            }
        navigationPermissionButton.visibility =
            if (notificationReaderEnabled) View.GONE else View.VISIBLE
        refreshNavigationMonitor()
    }

    private fun refreshNavigationLivePreview(running: Boolean) {
        if (!::navigationLivePreview.isInitialized ||
            !::navigationLivePreviewStatus.isInitialized
        ) {
            return
        }
        val bitmap = navigationPreviewBitmap
            ?: Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888).also {
                navigationPreviewBitmap = it
            }
        val hasFrame = running &&
            MirrorService.copyLatestTransmittedPreviewInto(bitmap)
        if (hasFrame) {
            navigationLivePreview.setImageBitmap(bitmap)
            navigationLivePreview.invalidate()
            navigationPreviewHasFrame = true
            navigationLivePreviewStatus.text =
                "实时刷新 · ${when {
                    MirrorService.navigationDashboardForced -> "导航副屏"
                    MirrorService.navigationDashboardActive -> "熄屏导航副屏"
                    else -> "手机传屏"
                }}"
            navigationLivePreviewStatus.setTextColor(UiTheme.GREEN)
            return
        }
        if (!running) {
            if (navigationPreviewHasFrame) {
                navigationLivePreview.setImageDrawable(null)
                navigationPreviewHasFrame = false
            }
            navigationLivePreviewStatus.text = "传屏已停止 · 后台导航采集继续运行"
            navigationLivePreviewStatus.setTextColor(UiTheme.AMBER)
        } else {
            navigationLivePreviewStatus.text = "等待首个传输帧"
            navigationLivePreviewStatus.setTextColor(UiTheme.TEXT_SECONDARY)
        }
    }

    override fun onDestroy() {
        statusHandler.removeCallbacksAndMessages(null)
        if (::navigationLivePreview.isInitialized) {
            navigationLivePreview.setImageDrawable(null)
        }
        navigationPreviewBitmap?.recycle()
        navigationPreviewBitmap = null
        super.onDestroy()
    }

    private fun refreshNavigationMonitor() {
        if (!::monitorStatus.isInitialized) return
        val readerEnabled = MirrorNotificationListenerService.isEnabled(this)
        val captureRunning = NavigationCaptureService.running
        val snapshot = NavigationMonitorRepository.snapshot()
        val latest = snapshot.latestEvent
        val nowElapsed = SystemClock.elapsedRealtime()
        if (readerEnabled && !snapshot.listenerConnected &&
            nowElapsed - lastListenerReconnectAt >= 3_000L
        ) {
            lastListenerReconnectAt = nowElapsed
            MirrorNotificationListenerService.requestReconnect(this)
        }
        val state = latest?.state
        val activeState = state?.takeIf {
            it.active && !it.isStale(nowElapsed)
        }
        val active = activeState != null

        monitorStatus.text = when {
            active && latest?.source == NavigationMonitorSource.AMAP_LINK ->
                "●  高德 LinkSDK 已捕获 · 熄屏可用"
            active && latest?.source == NavigationMonitorSource.AMAP_BROADCAST &&
                captureRunning -> "●  高德广播已捕获 · 熄屏采集运行中"
            latest?.source == NavigationMonitorSource.AMAP_NOTIFICATION &&
                active -> "●  高德导航通知已捕获"
            captureRunning && !readerEnabled ->
                "●  后台采集运行中 · 等待高德导航"
            captureRunning -> "●  后台采集运行中 · 等待导航"
            !readerEnabled -> "●  通知读取权限未开启"
            !snapshot.listenerConnected -> "●  监听服务未连接"
            snapshot.visiblePackages.any(AmapBroadcastParser::isAmapPackage) ->
                "●  高德通知可见"
            latest?.source == NavigationMonitorSource.NAVIGATION_NOTIFICATION ->
                "●  导航通知已识别"
            else -> "●  监听已连接 · 高德通知不可见"
        }
        monitorStatus.setTextColor(
            if (active) UiTheme.GREEN
            else if (readerEnabled && snapshot.listenerConnected) UiTheme.AMBER
            else UiTheme.RED
        )
        monitorAction.text = when {
            activeState != null -> navigationDirectionLabel(activeState.maneuver)
            latest != null -> "数据已过期"
            else -> "等待导航"
        }
        monitorDistance.text = if (activeState != null) {
            formatMonitorDistance(activeState.maneuverDistanceMeters)
        } else {
            "--"
        }
        monitorSource.text = buildString {
            if (latest == null) {
                append("尚未收到高德通知")
            } else {
                append(latest.source.label)
                append(" · ")
                append(formatEventTime(latest.receivedAtWallMs))
                if (state != null && state.isStale(nowElapsed)) {
                    append(" · 已过期")
                }
            }
            append("\n当前可见 ")
            append(snapshot.activeNotificationCount)
            append(" 条：")
            append(
                snapshot.visiblePackages
                    .take(8)
                    .joinToString(", ")
                    .ifBlank { "无" }
            )
            if (snapshot.listenerError.isNotBlank()) {
                append("\n诊断：")
                append(snapshot.listenerError)
            }
            append("\n后台采集：")
            append(if (captureRunning) NavigationCaptureService.status else "未启动")
            append("\nLinkSDK：")
            append(
                if (captureRunning) {
                    NavigationCaptureService.linkStatus
                } else {
                    "未启动"
                }
            )
            append(" · 通知权限：")
            append(if (readerEnabled) "已开启" else "未开启")
        }

        monitorCurrentRoad.text = state?.currentRoad
            ?.takeIf { it.isNotBlank() }
            ?: "--"
        monitorNextRoad.text = state?.nextRoad
            ?.takeIf { it.isNotBlank() }
            ?: "--"
        monitorRemaining.text = if (activeState != null) {
            listOf(
                activeState.remainingDistanceMeters
                    ?.let(::formatMonitorDistance) ?: "--",
                activeState.remainingDurationSeconds
                    ?.let(::formatMonitorDuration) ?: "--"
            ).joinToString(" · ")
        } else {
            "--"
        }
        monitorEta.text = if (activeState != null) {
            listOf(
                activeState.etaText.ifBlank { "--" },
                activeState.currentSpeedKph?.let { "$it km/h" } ?: "-- km/h"
            ).joinToString(" · ")
        } else {
            "--"
        }
        monitorLane.text = if (activeState != null) {
            formatLaneGuidance(activeState, latest)
        } else {
            "--"
        }
        monitorLight.text = if (activeState != null) {
            formatTrafficLight(activeState, nowElapsed)
                .takeIf { it != "--" }
                ?: activeState.remainingTrafficLights
                    ?.let { "沿途 $it 个红绿灯" }
                ?: "--"
        } else {
            "--"
        }

        monitorRaw.text = if (latest == null) {
            "尚未收到高德通知。\n\n若高德正在播报但这里仍为空，说明系统没有把这条导航通知交给 moto助手。"
        } else {
            buildString {
                append("title: ").append(latest.title.ifBlank { "--" })
                append("\ntext: ").append(latest.text.ifBlank { "--" })
                if (latest.fields.isEmpty()) {
                    append("\n\n未发现可读取的扩展字段")
                } else {
                    latest.fields.take(24).forEach { field ->
                        append('\n')
                        append(field.key)
                        append(" = ")
                        append(field.value)
                        append(" [")
                        append(field.type)
                        append(']')
                    }
                }
            }
        }
        monitorHistory.text = if (snapshot.events.isEmpty()) {
            "暂无记录"
        } else {
            snapshot.events.take(8).joinToString("\n\n") { event ->
                val eventState = event.state
                buildString {
                    append(formatEventTime(event.receivedAtWallMs))
                    append("  ")
                    append(event.source.label)
                    append("  ")
                    append(
                        if (eventState == null) {
                            "无解析结果"
                        } else {
                            navigationDirectionLabel(eventState.maneuver)
                        }
                    )
                    if (eventState?.maneuverDistanceMeters != null) {
                        append("  ")
                        append(formatMonitorDistance(eventState.maneuverDistanceMeters))
                    }
                    append('\n')
                    append(event.text.ifBlank { event.title }.take(180))
                }
            }
        }
        monitorPermissionButton.visibility =
            if (readerEnabled) View.GONE else View.VISIBLE
    }

    private fun navigationDirectionLabel(direction: Int): String = when (direction) {
        NavigationUpdate.DIRECTION_STRAIGHT -> "直行"
        NavigationUpdate.DIRECTION_LEFT -> "左转"
        NavigationUpdate.DIRECTION_RIGHT -> "右转"
        NavigationUpdate.DIRECTION_SLIGHT_LEFT -> "向左前方"
        NavigationUpdate.DIRECTION_SLIGHT_RIGHT -> "向右前方"
        NavigationUpdate.DIRECTION_UTURN -> "掉头"
        NavigationUpdate.DIRECTION_ARRIVE -> "已到达"
        NavigationUpdate.DIRECTION_MERGE -> "汇入道路"
        NavigationUpdate.DIRECTION_EXIT -> "驶出道路"
        else -> "导航进行中"
    }

    private fun formatMonitorDistance(meters: Int?): String {
        if (meters == null) return "--"
        return if (meters >= 1_000) {
            String.format(Locale.ROOT, "%.1f km", meters / 1_000.0)
        } else {
            "$meters m"
        }
    }

    private fun formatMonitorDuration(seconds: Int?): String {
        if (seconds == null) return "--"
        val minutes = (seconds + 59) / 60
        return if (minutes >= 60) {
            "${minutes / 60}小时${minutes % 60}分"
        } else {
            "${minutes}分钟"
        }
    }

    private fun formatLaneGuidance(
        state: NavigationState,
        event: NavigationMonitorEvent?
    ): String {
        val fromState = state.laneGuidance.firstOrNull()
            ?.let(RoundNavFormat::laneGuidance)
        if (!fromState.isNullOrBlank()) return fromState
        val keyed = event?.fields
            ?.filter {
                it.key.contains("lane", true) || it.key.contains("车道")
            }
            ?.joinToString(" · ") { it.value }
            .orEmpty()
        if (keyed.isNotBlank()) return keyed.take(80)
        return event?.text
            ?.split('，', ',', '。', '；', ';', '\n')
            ?.firstOrNull { it.contains("车道") }
            ?.trim()
            ?.take(48)
            ?.ifBlank { null }
            ?: "--"
    }

    private fun formatTrafficLight(
        state: NavigationState,
        nowElapsedMs: Long
    ): String {
        val light = state.trafficLight ?: return "--"
        val remaining = light.remainingSeconds(nowElapsedMs)
        if (remaining == null) return "--"
        val color = when (light.color) {
            TrafficLightColor.RED -> "红灯"
            TrafficLightColor.GREEN -> "绿灯"
            TrafficLightColor.YELLOW -> "黄灯"
            else -> "信号灯"
        }
        val direction = when (light.direction) {
            TrafficLightDirection.LEFT -> "左转 "
            TrafficLightDirection.STRAIGHT -> "直行 "
            TrafficLightDirection.RIGHT -> "右转 "
            TrafficLightDirection.U_TURN -> "掉头 "
            else -> ""
        }
        return "$direction$color ${remaining}s"
    }

    private fun formatEventTime(timestampMs: Long): String =
        Instant.ofEpochMilli(timestampMs)
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("HH:mm:ss"))

    private fun syncSmartControls() {
        smartEnabled.isChecked = profileRepository.isSmartEnabled()
        smartAutoApply.isChecked = profileRepository.isAutoApplyEnabled()
        smartManualLock.isChecked = profileRepository.isManualLocked()
    }

    private fun toggleMirror() {
        if (MirrorService.running) {
            if (MirrorService.navigationDashboardForced) {
                MirrorService.resumeScreenMirroring()
                Toast.makeText(
                    this,
                    "正在恢复手机画面传屏",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                ensureNavigationCaptureRunning()
                MirrorService.enterNavigationDashboardMode()
                Toast.makeText(
                    this,
                    "手机画面投屏已停止，导航副屏开始传输",
                    Toast.LENGTH_LONG
                ).show()
            }
            statusHandler.postDelayed({ updateServiceState() }, 250L)
            return
        }
        startMirrorFlow()
    }

    private fun startMirrorOnLaunch() {
        if (launchMirrorRequested) return
        launchMirrorRequested = true
        if (MirrorService.running) return
        startMirrorFlow()
    }

    private fun startMirrorFlow() {
        ensureNavigationCaptureRunning()
        startNavigationAfterProjection = true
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

    private fun toggleNavigationDashboard() {
        if (MirrorService.navigationDashboardEnabled) {
            MirrorService.setNavigationDashboardEnabled(false)
            updateServiceState()
            return
        }
        ensureNavigationCaptureRunning()
        if (!MirrorNotificationListenerService.isEnabled(this)) {
            Toast.makeText(
                this,
                "导航广播不需要通知权限；开启通知权限后才能同步消息和媒体",
                Toast.LENGTH_LONG
            ).show()
        }
        if (!MirrorService.running) {
            startNavigationAfterProjection = true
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
            return
        }
        MirrorService.setNavigationDashboardEnabled(true)
        updateServiceState()
        Toast.makeText(
            this,
            "熄屏接力已开启：亮屏继续投屏，熄屏后自动切换到副屏",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun ensureNavigationCaptureRunning() {
        if (NavigationCaptureService.running) return
        runCatching {
            startForegroundService(
                Intent(this, NavigationCaptureService::class.java).apply {
                    action = NavigationCaptureService.ACTION_START
                }
            )
        }
    }

    private fun toggleNavigationCapture() {
        if (NavigationCaptureService.running) {
            startService(
                Intent(this, NavigationCaptureService::class.java)
                    .setAction(NavigationCaptureService.ACTION_STOP)
            )
            updateServiceState()
            return
        }
        if (!MirrorNotificationListenerService.isEnabled(this)) {
            Toast.makeText(
                this,
                "高德 LinkSDK 仍可采集；通知权限未开启只影响消息与媒体同步",
                Toast.LENGTH_LONG
            ).show()
        }
        saveSettings()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            pendingNavigationCaptureStart = true
            maybeRequestNotifications()
            return
        }
        launchNavigationCapture()
    }

    private fun launchNavigationCapture() {
        pendingNavigationCaptureStart = false
        requestBatteryOptimizationExemption()
        startForegroundService(Intent(this, NavigationCaptureService::class.java).apply {
            action = NavigationCaptureService.ACTION_START
        })
        updateServiceState()
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryOptimizationExemption() {
        val power = getSystemService(POWER_SERVICE) as? PowerManager ?: return
        if (power.isIgnoringBatteryOptimizations(packageName)) return
        runCatching {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
            )
        }.onFailure {
            runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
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
        if (requestCode == STORAGE_REQUEST && pendingQrResource != 0) {
            val resource = pendingQrResource
            val fileName = pendingQrFileName
            pendingQrResource = 0
            pendingQrFileName = ""
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                saveQrToGallery(resource, fileName)
            } else {
                Toast.makeText(this, "未授予存储权限，无法保存收款码", Toast.LENGTH_LONG).show()
            }
            return
        }
        if (requestCode == NOTIFICATION_REQUEST && pendingNavigationCaptureStart) {
            pendingNavigationCaptureStart = false
            launchNavigationCapture()
            return
        }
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
            startNavigationAfterProjection = false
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
            putExtra("navigation_dashboard", startNavigationAfterProjection)
        }
        startNavigationAfterProjection = false
        ensureNavigationCaptureRunning()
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
        "com.autonavi.amapauto" -> "高德地图车机版"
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
            bottomMargin = dp(22)
        }

    private fun matchWrap(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).roundToInt()
}
