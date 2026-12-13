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
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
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
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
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
    private lateinit var fastMode: Switch
    private lateinit var smartEnabled: Switch
    private lateinit var smartAutoApply: Switch
    private lateinit var smartManualLock: Switch
    private lateinit var action: Button
    private lateinit var deviceAction: Button
    private lateinit var statusText: TextView
    private lateinit var deviceStatusText: TextView
    private lateinit var accessibilityStatus: TextView
    private lateinit var notificationPermissionStatus: TextView
    private lateinit var smartStatus: TextView
    private lateinit var profilePickerButton: Button
    private lateinit var profileStatus: TextView
    private lateinit var foregroundPermissionButton: Button
    private lateinit var navigationDashboardButton: Switch
    private lateinit var navigationDashboardStatus: TextView
    private lateinit var navigationCaptureButton: Switch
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
    private lateinit var viewportLivePreview: ImageView
    private lateinit var viewportLivePreviewStatus: TextView
    private lateinit var bottomBar: View
    private lateinit var homeModeMirror: TextView
    private lateinit var homeModeDashboard: TextView
    private lateinit var latencyMetric: TextView
    private lateinit var fpsMetric: TextView
    private lateinit var lossMetric: TextView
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
            if (currentPage == 2 || currentPage == 3) {
                refreshNavigationLivePreview(MirrorService.running)
            }
            statusHandler.postDelayed(this, 250)
        }
    }

    private data class NavItem(
        val root: LinearLayout,
        val icon: MotoIconView,
        val label: TextView,
        val title: String,
        val pageIndex: Int
    )

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        window.statusBarColor = UiTheme.BACKGROUND_TOP
        window.navigationBarColor = Color.WHITE
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
                View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.setSystemBarsAppearance(
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            )
        }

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
        bottomBar = buildBottomNavigation()
        root.addView(bottomBar, LinearLayout.LayoutParams(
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
            setPadding(dp(22), 0, dp(22), 0)
            minimumHeight = dp(48)
        }
        val brand = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        brand.addView(TextView(this).apply {
            text = "moto"
            setTextColor(UiTheme.TEXT)
            textSize = 22f
            letterSpacing = -0.06f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        })
        brand.addView(TextView(this).apply {
            text = "."
            setTextColor(UiTheme.BLUE)
            textSize = 25f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        })
        bar.addView(brand, LinearLayout.LayoutParams(
            0,
            dp(48),
            1f
        ))
        val version = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull().orEmpty()
        bar.addView(TextView(this).apply {
            text = "•••"
            gravity = Gravity.CENTER
            setTextColor(UiTheme.TEXT_SECONDARY)
            textSize = 18f
            letterSpacing = -0.05f
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(UiTheme.SURFACE_RAISED)
            }
            isClickable = true
            contentDescription = "关于与更多"
            setOnClickListener { showSupportAbout(version) }
        }, LinearLayout.LayoutParams(dp(34), dp(34)))
        topStatus = TextView(this).apply {
            visibility = View.GONE
        }
        return bar
    }

    private fun buildBottomNavigation(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(8), dp(16), dp(10))
            background = GradientDrawable().apply {
                setColor(UiTheme.SURFACE)
                setStroke(dp(1), Color.rgb(218, 218, 224))
            }
            minimumHeight = dp(78)
        }
        navItems = listOf(
            Triple(MotoIconView.OVERVIEW, "首页", 0),
            Triple(MotoIconView.DEVICE, "设备", 1),
            Triple(MotoIconView.CROP, "取景", 2)
        ).map { (iconType, title, pageIndex) ->
            val itemRoot = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(4), dp(4), dp(4), dp(4))
                isClickable = true
                setOnClickListener { switchPage(pageIndex) }
            }
            val icon = MotoIconView(this, iconType, UiTheme.MUTED)
            val label = TextView(this).apply {
                text = title
                gravity = Gravity.CENTER
                textSize = 10f
                setTextColor(UiTheme.MUTED)
            }
            itemRoot.addView(icon, LinearLayout.LayoutParams(dp(23), dp(23)))
            itemRoot.addView(label)
            bar.addView(itemRoot, LinearLayout.LayoutParams(0, dp(58), 1f))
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
            setPadding(dp(19), dp(9), dp(19), dp(28))
            addView(TextView(this@MainActivity).apply {
                text = title
                setTextColor(UiTheme.TEXT)
                textSize = 34f
                letterSpacing = -0.045f
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
            })
            if (subtitle.isNotBlank()) {
                addView(TextView(this@MainActivity).apply {
                    text = subtitle
                    setTextColor(UiTheme.TEXT_SECONDARY)
                    textSize = 12.5f
                    setPadding(0, dp(6), 0, dp(20))
                })
            } else {
                addView(View(this@MainActivity), LinearLayout.LayoutParams(1, dp(20)))
            }
        }
        return ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            addView(content)
        } to content
    }

    private fun whiteCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = UiTheme.card(this@MainActivity)
        elevation = dp(1).toFloat()
    }

    private fun sectionHeading(
        title: String,
        trailing: String? = null
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(3), dp(22), dp(3), dp(10))
        addView(TextView(this@MainActivity).apply {
            text = title
            setTextColor(UiTheme.TEXT)
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }, LinearLayout.LayoutParams(
            0,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            1f
        ))
        trailing?.takeIf { it.isNotBlank() }?.let {
            addView(TextView(this@MainActivity).apply {
                text = it
                setTextColor(UiTheme.MUTED)
                textSize = 11f
            })
        }
    }

    private fun dividerView(startDp: Int = 0): View =
        View(this).apply {
            setBackgroundColor(UiTheme.BORDER)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(1)
            ).apply {
                marginStart = dp(startDp)
            }
        }

    private fun settingSwitchRow(
        title: String,
        subtitle: String,
        control: Switch
    ): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(11), dp(16), dp(11))
        minimumHeight = dp(64)
        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@MainActivity).apply {
                text = title
                setTextColor(UiTheme.TEXT)
                textSize = 13f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            })
            addView(TextView(this@MainActivity).apply {
                text = subtitle
                setTextColor(UiTheme.MUTED)
                textSize = 11f
                setPadding(0, dp(4), 0, 0)
            })
        }, LinearLayout.LayoutParams(
            0,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            1f
        ))
        addView(control, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = dp(14)
        })
    }

    private fun compactSwitch(checked: Boolean): Switch =
        MotoSwitch(this, checked)

    private fun segmentChoice(label: String): TextView = TextView(this).apply {
        text = label
        gravity = Gravity.CENTER
        setTextColor(Color.rgb(108, 108, 112))
        textSize = 11.5f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = GradientDrawable().apply {
            cornerRadius = dp(8).toFloat()
            setColor(Color.TRANSPARENT)
        }
    }

    private fun metricColumn(
        caption: String,
        unit: String
    ): Pair<TextView, LinearLayout> {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val value = TextView(this).apply {
            text = "–"
            setTextColor(UiTheme.TEXT)
            textSize = 23f
            letterSpacing = -0.05f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
        }
        root.addView(value)
        root.addView(TextView(this).apply {
            text = "$caption · $unit"
            setTextColor(UiTheme.MUTED)
            textSize = 10.5f
            gravity = Gravity.CENTER
            setPadding(0, dp(5), 0, 0)
        })
        return value to root
    }

    private fun verticalDivider(heightDp: Int): View = View(this).apply {
        setBackgroundColor(UiTheme.BORDER)
        minimumHeight = dp(heightDp)
    }

    private fun permissionRow(
        label: String,
        value: TextView,
        subtitle: String,
        click: () -> Unit
    ): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(12), dp(16), dp(12))
        minimumHeight = dp(61)
        isClickable = true
        setOnClickListener { click() }
        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@MainActivity).apply {
                text = label
                setTextColor(UiTheme.TEXT)
                textSize = 13f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            })
            addView(TextView(this@MainActivity).apply {
                text = subtitle
                setTextColor(UiTheme.MUTED)
                textSize = 10.5f
                setPadding(0, dp(4), 0, 0)
            })
        }, LinearLayout.LayoutParams(
            0,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            1f
        ))
        addView(value)
        addView(TextView(this@MainActivity).apply {
            text = "  ›"
            setTextColor(Color.rgb(193, 193, 198))
            textSize = 12f
        })
    }

    private fun presetCard(
        title: String,
        subtitle: String,
        selected: Boolean,
        iconType: Int,
        click: () -> Unit
    ): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        isClickable = true
        background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(
                if (selected) Color.rgb(235, 244, 255) else Color.WHITE
            )
            setStroke(
                dp(if (selected) 2 else 1),
                if (selected) UiTheme.BLUE else UiTheme.BORDER
            )
        }
        setOnClickListener { click() }
        addView(MotoIconView(
            this@MainActivity,
            iconType,
            if (selected) UiTheme.BLUE else UiTheme.TEXT_SECONDARY
        ), LinearLayout.LayoutParams(dp(22), dp(22)))
        addView(TextView(this@MainActivity).apply {
            text = title
            setTextColor(if (selected) UiTheme.BLUE else UiTheme.TEXT_SECONDARY)
            textSize = 10.5f
            gravity = Gravity.CENTER
            setPadding(0, dp(7), 0, 0)
        })
        addView(TextView(this@MainActivity).apply {
            text = subtitle
            setTextColor(UiTheme.MUTED)
            textSize = 8f
            gravity = Gravity.CENTER
            setPadding(dp(2), dp(2), dp(2), 0)
            maxLines = 1
        })
    }

    private fun selectDisplayMode(dashboard: Boolean) {
        if (!MirrorService.running) {
            Toast.makeText(
                this,
                "请先开始传屏",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        if (dashboard) {
            ensureNavigationCaptureRunning()
            MirrorService.enterNavigationDashboardMode()
        } else {
            MirrorService.resumeScreenMirroring()
        }
        statusHandler.postDelayed({ updateServiceState() }, 220L)
    }

    private fun renderModeButtons(dashboard: Boolean) {
        if (!::homeModeMirror.isInitialized ||
            !::homeModeDashboard.isInitialized
        ) {
            return
        }
        listOf(
            homeModeMirror to !dashboard,
            homeModeDashboard to dashboard
        ).forEach { (view, selected) ->
            view.setTextColor(
                if (selected) UiTheme.TEXT else Color.rgb(108, 108, 112)
            )
            view.background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(if (selected) Color.WHITE else Color.TRANSPARENT)
            }
            view.elevation = if (selected) dp(1).toFloat() else 0f
        }
    }

    private fun buildHomePage(): View {
        val (page, content) = page("首页", "")
        val hero = whiteCard().apply {
            setPadding(dp(18), dp(18), dp(18), dp(18))
        }
        val intro = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val artFrame = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(21).toFloat()
                setColor(Color.rgb(242, 244, 248))
            }
        }
        artFrame.addView(MotoDeviceArtView(this, 82), FrameLayout.LayoutParams(
            dp(82),
            dp(82),
            Gravity.CENTER
        ))
        intro.addView(artFrame, LinearLayout.LayoutParams(dp(104), dp(104)))
        val meta = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(17), 0, 0, 0)
        }
        meta.addView(TextView(this).apply {
            text = "ESP32 · 240 × 240"
            setTextColor(UiTheme.MUTED)
            textSize = 10f
        })
        homeTitle = TextView(this).apply {
            text = "moto 圆屏"
            setTextColor(UiTheme.TEXT)
            textSize = 18f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, dp(7), 0, dp(7))
        }
        meta.addView(homeTitle)
        homeBadge = TextView(this).apply {
            text = "●  设备待机"
            setTextColor(UiTheme.MUTED)
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        meta.addView(homeBadge)
        homeDetail = TextView(this).apply {
            text = "Wi-Fi 无线显示"
            setTextColor(UiTheme.MUTED)
            textSize = 10f
            setPadding(0, dp(4), 0, 0)
        }
        meta.addView(homeDetail)
        intro.addView(meta, LinearLayout.LayoutParams(
            0,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            1f
        ))
        hero.addView(intro)
        hero.addView(dividerView(), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(1)
        ).apply {
            topMargin = dp(17)
            bottomMargin = dp(14)
        })
        hero.addView(TextView(this).apply {
            text = "显示模式"
            setTextColor(UiTheme.TEXT_SECONDARY)
            textSize = 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        val segment = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = GradientDrawable().apply {
                cornerRadius = dp(11).toFloat()
                setColor(Color.rgb(239, 239, 243))
            }
        }
        homeModeMirror = segmentChoice("▦  屏幕镜像")
        homeModeDashboard = segmentChoice("↱  导航仪表")
        homeModeMirror.setOnClickListener { selectDisplayMode(false) }
        homeModeDashboard.setOnClickListener { selectDisplayMode(true) }
        segment.addView(homeModeMirror, LinearLayout.LayoutParams(0, dp(36), 1f))
        segment.addView(homeModeDashboard, LinearLayout.LayoutParams(0, dp(36), 1f).apply {
            marginStart = dp(3)
        })
        hero.addView(segment, matchWrap().apply { topMargin = dp(9) })
        action = Button(this).apply {
            text = if (MirrorService.running) "停止传屏" else "开始传屏"
            setOnClickListener { toggleMirror() }
        }
        UiTheme.primaryButton(this, action)
        hero.addView(action, matchWrap().apply { topMargin = dp(14) })
        content.addView(hero, cardParams())

        content.addView(sectionHeading("连接质量", "实时"))
        val metrics = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = UiTheme.card(this@MainActivity)
            setPadding(0, dp(18), 0, dp(18))
        }
        val latency = metricColumn("延迟", "ms")
        latencyMetric = latency.first
        metrics.addView(latency.second, LinearLayout.LayoutParams(0, dp(70), 1f))
        metrics.addView(verticalDivider(dp(45)), LinearLayout.LayoutParams(dp(1), dp(45)))
        val fps = metricColumn("帧率", "fps")
        fpsMetric = fps.first
        metrics.addView(fps.second, LinearLayout.LayoutParams(0, dp(70), 1f))
        metrics.addView(verticalDivider(dp(45)), LinearLayout.LayoutParams(dp(1), dp(45)))
        val loss = metricColumn("待修复分包", "包")
        lossMetric = loss.first
        metrics.addView(loss.second, LinearLayout.LayoutParams(0, dp(70), 1f))
        content.addView(metrics, matchWrap())

        content.addView(sectionHeading("快捷访问"))
        val quick = whiteCard()
        val monitorRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            minimumHeight = dp(64)
            isClickable = true
            setOnClickListener { switchPage(3) }
        }
        monitorRow.addView(TextView(this).apply {
            text = "↱"
            gravity = Gravity.CENTER
            setTextColor(UiTheme.BLUE)
            textSize = 18f
            background = GradientDrawable().apply {
                cornerRadius = dp(9).toFloat()
                setColor(Color.rgb(235, 244, 255))
            }
        }, LinearLayout.LayoutParams(dp(33), dp(33)).apply {
            marginEnd = dp(13)
        })
        monitorRow.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@MainActivity).apply {
                text = "导航监看"
                setTextColor(UiTheme.TEXT)
                textSize = 13f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            })
            addView(TextView(this@MainActivity).apply {
                text = "查看 ESP32 圆形导航画面"
                setTextColor(UiTheme.MUTED)
                textSize = 11f
                setPadding(0, dp(4), 0, 0)
            })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        monitorRow.addView(TextView(this).apply {
            text = "›"
            setTextColor(Color.rgb(193, 193, 198))
            textSize = 23f
        })
        quick.addView(monitorRow)
        homeTarget = TextView(this).apply {
            setTextColor(UiTheme.MUTED)
            textSize = 10f
            setPadding(dp(16), 0, dp(16), dp(2))
        }
        homeViewport = TextView(this).apply {
            setTextColor(UiTheme.MUTED)
            textSize = 10f
            setPadding(dp(16), dp(2), dp(16), dp(12))
        }
        quick.addView(dividerView())
        quick.addView(homeTarget)
        quick.addView(homeViewport)
        content.addView(quick, matchWrap())

        statusText = TextView(this).apply {
            text = MirrorService.status
            setTextColor(UiTheme.MUTED)
            textSize = 10.5f
            setPadding(dp(4), dp(12), dp(4), 0)
        }
        content.addView(statusText)

        navigationDashboardStatus = TextView(this).apply {
            setTextColor(UiTheme.TEXT_SECONDARY)
            textSize = 12f
            setPadding(0, dp(8), 0, dp(10))
        }
        navigationDashboardButton = compactSwitch(
            MirrorService.navigationDashboardEnabled
        ).apply {
            setOnClickListener {
                toggleNavigationDashboard()
                updateServiceState()
            }
        }
        navigationCaptureButton = compactSwitch(
            NavigationCaptureService.running
        ).apply {
            setOnClickListener {
                toggleNavigationCapture()
                updateServiceState()
            }
        }
        navigationPermissionButton = Button(this).apply {
            text = "开启通知读取权限（可选）"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }
        UiTheme.secondaryButton(this, navigationPermissionButton)
        navigationPermissionButton.visibility = View.GONE
        return page
    }

    private fun buildDevicePage(prefs: android.content.SharedPreferences): View {
        val (page, content) = page("设备", "传输质量、连接与系统权限")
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

        val summary = whiteCard().apply {
            setPadding(dp(17), dp(17), dp(17), dp(17))
        }
        val summaryRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        summaryRow.addView(MotoDeviceArtView(this, 69), LinearLayout.LayoutParams(
            dp(69),
            dp(69)
        ))
        val summaryMeta = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, 0, 0)
        }
        summaryMeta.addView(TextView(this).apply {
            text = "moto 圆屏"
            setTextColor(UiTheme.TEXT)
            textSize = 16f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        summaryMeta.addView(TextView(this).apply {
            text = "ESP32 · Wi-Fi"
            setTextColor(UiTheme.MUTED)
            textSize = 10f
            setPadding(0, dp(5), 0, dp(6))
        })
        deviceStatusText = TextView(this).apply {
            text = MirrorService.status
            setTextColor(UiTheme.GREEN)
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        summaryMeta.addView(deviceStatusText)
        summaryRow.addView(summaryMeta, LinearLayout.LayoutParams(
            0,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            1f
        ))
        summary.addView(summaryRow)
        content.addView(summary, matchWrap())

        content.addView(sectionHeading("传输选项"))
        val qualityCard = whiteCard()
        fastMode = compactSwitch(prefs.getBoolean("fast_mode", true))
        qualityCard.addView(settingSwitchRow(
            "极速模式",
            "RGB332 · 优先降低延迟",
            fastMode
        ))
        qualityCard.addView(dividerView())
        qualityCard.addView(settingSwitchRow(
            "后台导航",
            "允许 LinkSDK 持续更新导航数据",
            navigationCaptureButton
        ))
        qualityCard.addView(dividerView())
        qualityCard.addView(settingSwitchRow(
            "熄屏导航接力",
            "亮屏投屏，熄屏后自动切换导航副屏",
            navigationDashboardButton
        ))
        content.addView(qualityCard)
        navigationDashboardStatus.setTextColor(UiTheme.MUTED)
        navigationDashboardStatus.textSize = 10.5f
        navigationDashboardStatus.setPadding(dp(5), dp(7), dp(5), 0)
        content.addView(navigationDashboardStatus)

        content.addView(sectionHeading("权限状态"))
        val permissionCard = whiteCard()
        accessibilityStatus = TextView(this).apply {
            textSize = 12f
            setTextColor(UiTheme.MUTED)
        }
        permissionCard.addView(permissionRow(
            "前台应用识别",
            accessibilityStatus,
            "根据前台应用自动切换取景配置"
        ) {
            openAccessibilitySettings()
        })
        permissionCard.addView(dividerView())
        notificationPermissionStatus = TextView(this).apply {
            text = if (MirrorNotificationListenerService.isEnabled(this@MainActivity)) {
                "已开启"
            } else {
                "未开启"
            }
            setTextColor(
                if (MirrorNotificationListenerService.isEnabled(this@MainActivity)) {
                    UiTheme.GREEN
                } else {
                    UiTheme.MUTED
                }
            )
            textSize = 12f
        }
        permissionCard.addView(permissionRow(
            "通知读取",
            notificationPermissionStatus,
            "用于消息、媒体及高德通知兜底"
        ) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        content.addView(permissionCard)

        val permissionButton = Button(this).apply {
            text = "如何开启系统权限"
            setOnClickListener { openAccessibilitySettings() }
        }
        UiTheme.secondaryButton(this, permissionButton)
        content.addView(permissionButton, matchWrap().apply {
            topMargin = dp(12)
        })
        deviceAction = Button(this).apply {
            text = if (MirrorService.running) "停止传屏" else "开始传屏"
            setOnClickListener { toggleMirror() }
        }
        UiTheme.primaryButton(this, deviceAction)
        content.addView(deviceAction, matchWrap().apply {
            topMargin = dp(10)
        })
        content.addView(TextView(this).apply {
            text = "连接地址已保存，不在主界面展示；扫码或蓝牙连接逻辑保持不变。"
            setTextColor(UiTheme.MUTED)
            textSize = 10.5f
            setPadding(dp(4), dp(12), dp(4), 0)
        })
        return page
    }

    private fun buildViewportPage(): View {
        val (page, content) = page("取景", "让手机画面适配圆形屏幕")
        val previewCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(18), dp(18), dp(18), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(23).toFloat()
                setColor(Color.rgb(236, 239, 244))
            }
        }
        val ring = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.rgb(18, 21, 28))
                setStroke(dp(1), Color.rgb(133, 142, 152))
            }
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        viewportLivePreview = CircularImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(Color.rgb(8, 11, 16))
            contentDescription = "ESP32 当前取景画面"
        }
        ring.addView(viewportLivePreview, FrameLayout.LayoutParams(
            dp(208),
            dp(208),
            Gravity.CENTER
        ))
        previewCard.addView(ring, LinearLayout.LayoutParams(dp(224), dp(224)))
        viewportLivePreviewStatus = TextView(this).apply {
            text = if (MirrorService.running) "实时取景预览" else "传屏未运行"
            setTextColor(UiTheme.MUTED)
            textSize = 10.5f
            setPadding(0, dp(9), 0, 0)
        }
        previewCard.addView(viewportLivePreviewStatus)
        content.addView(previewCard, matchWrap())

        content.addView(sectionHeading("取景方式"))
        val presetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val currentSmart = profileRepository.isSmartEnabled()
        presetRow.addView(presetCard(
            "原始",
            "关闭取景处理",
            !currentSmart,
            MotoIconView.ORIGINAL
        ) {
            smartEnabled.isChecked = false
            saveSmartSettings()
            updateServiceState()
        }, LinearLayout.LayoutParams(0, dp(76), 1f))
        presetRow.addView(presetCard(
            "智能",
            "圆屏自动适配",
            currentSmart,
            MotoIconView.CIRCLE
        ) {
            smartEnabled.isChecked = true
            saveSmartSettings()
            updateServiceState()
        }, LinearLayout.LayoutParams(0, dp(76), 1f).apply {
            marginStart = dp(8)
        })
        presetRow.addView(presetCard(
            "配置",
            "选择已保存方案",
            false,
            MotoIconView.CONFIG
        ) {
            showProfilePicker()
        }, LinearLayout.LayoutParams(0, dp(76), 1f).apply {
            marginStart = dp(8)
        })
        presetRow.addView(presetCard(
            "自由",
            "悬浮调整选区",
            false,
            MotoIconView.CROP
        ) {
            openOverlayEditor()
        }, LinearLayout.LayoutParams(0, dp(76), 1f).apply {
            marginStart = dp(8)
        })
        content.addView(presetRow)

        content.addView(sectionHeading("取景调整"))
        val smartCard = whiteCard()
        smartEnabled = compactSwitch(profileRepository.isSmartEnabled())
            .apply { showText = false }
        smartAutoApply = compactSwitch(profileRepository.isAutoApplyEnabled())
            .apply { showText = false }
        smartManualLock = compactSwitch(profileRepository.isManualLocked())
            .apply { showText = false }
        smartEnabled.setOnCheckedChangeListener { _, _ -> saveSmartSettings() }
        smartAutoApply.setOnCheckedChangeListener { _, _ -> saveSmartSettings() }
        smartManualLock.setOnCheckedChangeListener { _, _ -> saveSmartSettings() }
        smartCard.addView(settingSwitchRow(
            "启用智能取景",
            "根据设备圆屏自动裁切画面",
            smartEnabled
        ))
        smartCard.addView(dividerView())
        smartCard.addView(settingSwitchRow(
            "按前台应用自动切换",
            "进入已保存配置的应用时自动应用",
            smartAutoApply
        ))
        smartCard.addView(dividerView())
        smartCard.addView(settingSwitchRow(
            "锁定当前布局",
            "保持当前构图，不随前台应用变化",
            smartManualLock
        ))
        smartStatus = TextView(this).apply {
            textSize = 12f
            setTextColor(UiTheme.TEXT_SECONDARY)
            setPadding(dp(16), dp(10), dp(16), dp(13))
            setLineSpacing(dp(2).toFloat(), 1f)
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
            }
        }
        smartCard.addView(dividerView())
        smartCard.addView(smartStatus)
        content.addView(smartCard, cardParams())

        content.addView(sectionHeading("配置方案"))
        val profileCard = whiteCard().apply {
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        profileStatus = TextView(this).apply {
            setTextColor(UiTheme.TEXT_SECONDARY)
            textSize = 12f
            setPadding(0, 0, 0, dp(10))
        }
        profileCard.addView(profileStatus, matchWrap())
        profilePickerButton = Button(this).apply {
            setOnClickListener { showProfilePicker() }
        }
        UiTheme.primaryButton(this, profilePickerButton)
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
        content.addView(profileCard, cardParams())

        return page
    }

    private fun buildNavigationMonitorPage(): View {
        val (page, content) = page(
            "导航监看",
            "查看 ESP32 实际收到的导航画面与解析数据"
        )
        content.addView(TextView(this).apply {
            text = "‹  返回概览"
            setTextColor(UiTheme.BLUE)
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, 0, 0, dp(12))
            isClickable = true
            setOnClickListener { switchPage(0) }
        })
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
            setTextColor(Color.WHITE)
            textSize = 27f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, dp(10), 0, 0)
        }
        hero.addView(monitorAction)
        monitorDistance = TextView(this).apply {
            text = "--"
            setTextColor(Color.rgb(142, 197, 255))
            textSize = 20f
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            setPadding(0, dp(5), 0, 0)
        }
        hero.addView(monitorDistance)
        monitorSource = TextView(this).apply {
            text = "尚未收到高德数据"
            setTextColor(Color.rgb(190, 204, 221))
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
            "非商业使用 · 商业需书面授权"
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
                + "本项目仅允许非商业用途。未经授权禁止销售、预装交付、"
                + "收费部署、企业内部生产使用或产品集成；商业使用必须事先"
                + "取得 FANpingan 的单独书面授权。\n\n"
                + "第三方组件和资源遵循各自声明。"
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
            item.icon.setColor(if (selected) UiTheme.BLUE else UiTheme.MUTED)
            item.label.setTextColor(if (selected) UiTheme.CYAN else UiTheme.MUTED)
            item.root.background = null
        }
        if (::bottomBar.isInitialized) {
            bottomBar.visibility =
                if (index == 3 || index == 4) View.GONE else View.VISIBLE
        }
        (pages[index] as? ScrollView)?.scrollTo(0, 0)
        if (previous != index) {
            navItems.firstOrNull { it.pageIndex == index }
                ?.let { window.decorView.announceForAccessibility(it.title) }
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (currentPage == 3 || currentPage == 4) {
            switchPage(0)
            return
        }
        super.onBackPressed()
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
        deviceStatusText.text = when {
            navigationDashboardOutput -> "● 已连接 · 导航副屏"
            running -> "● 已连接 · 传输中"
            navigationCaptureRunning -> "● 已连接 · 导航采集中"
            else -> "● 设备待机"
        }
        deviceStatusText.setTextColor(
            if (running || navigationCaptureRunning) UiTheme.GREEN else UiTheme.MUTED
        )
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
            running -> "●  已连接 · 传输中"
            navigationCaptureRunning -> "●  已连接 · 导航采集中"
            else -> "●  设备待机"
        }
        homeBadge.setTextColor(
            if (running || navigationCaptureRunning) UiTheme.GREEN else UiTheme.AMBER
        )
        homeTitle.text = "moto 圆屏"
        homeDetail.text = "Wi-Fi 无线显示"
        renderModeButtons(navigationDashboardOutput)
        val statusMetrics = Regex("设备\\s+(\\d+)\\s*ms")
            .find(MirrorService.status)
            ?.groupValues
            ?.getOrNull(1)
        latencyMetric.text = if (running) statusMetrics ?: "–" else "–"
        fpsMetric.text = if (running) "30" else "–"
        lossMetric.text = if (running) {
            Regex("缺包\\s+(\\d+)/")
                .find(MirrorService.status)
                ?.groupValues
                ?.getOrNull(1)
                ?: "0"
        } else {
            "–"
        }

        accessibilityStatus.text =
            if (MirrorAccessibilityService.isEnabled(this)) {
                "已开启"
            } else {
                "未开启"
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
        homeTarget.text = "当前应用 · $packageName"
        homeViewport.text = if (profileRepository.isSmartEnabled()) {
            "取景模式 · 智能取景" + MirrorService.currentProfileLabel()
                .takeIf { it.isNotBlank() }
                ?.let { " · $it" }
                .orEmpty()
        } else {
            "取景模式 · 原始画面"
        }
        val navigationEnabled = MirrorService.navigationDashboardEnabled
        navigationDashboardButton.isChecked = navigationEnabled
        navigationCaptureButton.isChecked = navigationCaptureRunning
        val notificationReaderEnabled =
            MirrorNotificationListenerService.isEnabled(this)
        notificationPermissionStatus.text =
            if (notificationReaderEnabled) "已开启" else "未开启"
        notificationPermissionStatus.setTextColor(
            if (notificationReaderEnabled) UiTheme.GREEN else UiTheme.MUTED
        )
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
            if (::viewportLivePreview.isInitialized) {
                viewportLivePreview.setImageBitmap(bitmap)
                viewportLivePreview.invalidate()
            }
            navigationPreviewHasFrame = true
            navigationLivePreviewStatus.text =
                "实时刷新 · ${when {
                    MirrorService.navigationDashboardForced -> "导航副屏"
                    MirrorService.navigationDashboardActive -> "熄屏导航副屏"
                    else -> "手机传屏"
                }}"
            navigationLivePreviewStatus.setTextColor(UiTheme.GREEN)
            if (::viewportLivePreviewStatus.isInitialized) {
                viewportLivePreviewStatus.text = "实时刷新 · ESP32 当前画面"
                viewportLivePreviewStatus.setTextColor(UiTheme.GREEN)
            }
            return
        }
        if (!running) {
            if (navigationPreviewHasFrame) {
                navigationLivePreview.setImageDrawable(null)
                if (::viewportLivePreview.isInitialized) {
                    viewportLivePreview.setImageDrawable(null)
                }
                navigationPreviewHasFrame = false
            }
            navigationLivePreviewStatus.text = "传屏已停止 · 后台导航采集继续运行"
            navigationLivePreviewStatus.setTextColor(UiTheme.AMBER)
            if (::viewportLivePreviewStatus.isInitialized) {
                viewportLivePreviewStatus.text = "传屏未运行"
                viewportLivePreviewStatus.setTextColor(UiTheme.AMBER)
            }
        } else {
            navigationLivePreviewStatus.text = "等待首个传输帧"
            navigationLivePreviewStatus.setTextColor(UiTheme.TEXT_SECONDARY)
            if (::viewportLivePreviewStatus.isInitialized) {
                viewportLivePreviewStatus.text = "等待首个传输帧"
                viewportLivePreviewStatus.setTextColor(UiTheme.TEXT_SECONDARY)
            }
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

    private class MotoSwitch(
        context: android.content.Context,
        checked: Boolean
    ) : Switch(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        init {
            isChecked = checked
            showText = false
            background = null
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val density = resources.displayMetrics.density
            setMeasuredDimension(
                resolveSize((48 * density).roundToInt(), widthMeasureSpec),
                resolveSize((29 * density).roundToInt(), heightMeasureSpec)
            )
        }

        override fun onDraw(canvas: Canvas) {
            val density = resources.displayMetrics.density
            val radius = height / 2f
            paint.color = if (isChecked) UiTheme.GREEN else Color.rgb(209, 209, 214)
            canvas.drawRoundRect(
                0f,
                0f,
                width.toFloat(),
                height.toFloat(),
                radius,
                radius,
                paint
            )
            val inset = 2f * density
            val knob = height - inset * 2f
            val left = if (isChecked) width - knob - inset else inset
            paint.color = Color.WHITE
            paint.setShadowLayer(2f * density, 0f, density, 0x33000000)
            canvas.drawCircle(
                left + knob / 2f,
                height / 2f,
                knob / 2f,
                paint
            )
            paint.clearShadowLayer()
        }
    }

    private class MotoIconView(
        context: android.content.Context,
        private val type: Int,
        private var color: Int
    ) : View(context) {
        companion object {
            const val OVERVIEW = 0
            const val DEVICE = 1
            const val CROP = 2
            const val ORIGINAL = 3
            const val CIRCLE = 4
            const val CONFIG = 5
        }

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = resources.displayMetrics.density * 1.7f
        }

        fun setColor(value: Int) {
            color = value
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            paint.color = color
            val d = resources.displayMetrics.density
            val left = width * 0.14f
            val top = height * 0.14f
            val right = width * 0.86f
            val bottom = height * 0.86f
            val cx = width / 2f
            val cy = height / 2f
            when (type) {
                OVERVIEW -> {
                    val gap = 2.3f * d
                    val cell = (right - left - gap) / 2f
                    listOf(
                        RectF(left, top, left + cell, top + cell),
                        RectF(left + cell + gap, top, right, top + cell),
                        RectF(left, top + cell + gap, left + cell, bottom),
                        RectF(
                            left + cell + gap,
                            top + cell + gap,
                            right,
                            bottom
                        )
                    ).forEach {
                        canvas.drawRoundRect(it, 2.5f * d, 2.5f * d, paint)
                    }
                }
                DEVICE -> {
                    canvas.drawCircle(cx, cy, (right - left) / 2f, paint)
                    canvas.drawCircle(cx, cy, (right - left) * 0.29f, paint)
                    canvas.drawLine(cx, cy, cx, cy - 4.5f * d, paint)
                    canvas.drawLine(cx, cy, cx + 4f * d, cy + 2f * d, paint)
                }
                CROP -> {
                    val arm = 5f * d
                    canvas.drawLine(left, top, left + arm, top, paint)
                    canvas.drawLine(left, top, left, top + arm, paint)
                    canvas.drawLine(right, top, right - arm, top, paint)
                    canvas.drawLine(right, top, right, top + arm, paint)
                    canvas.drawLine(left, bottom, left + arm, bottom, paint)
                    canvas.drawLine(left, bottom, left, bottom - arm, paint)
                    canvas.drawLine(right, bottom, right - arm, bottom, paint)
                    canvas.drawLine(right, bottom, right, bottom - arm, paint)
                    canvas.drawRoundRect(
                        RectF(
                            cx - 4.5f * d,
                            cy - 4.5f * d,
                            cx + 4.5f * d,
                            cy + 4.5f * d
                        ),
                        1.5f * d,
                        1.5f * d,
                        paint
                    )
                }
                ORIGINAL -> {
                    canvas.drawRoundRect(
                        RectF(cx - 5f * d, top, cx + 5f * d, bottom),
                        1.8f * d,
                        1.8f * d,
                        paint
                    )
                    canvas.drawLine(cx - 3f * d, top + 3f * d, cx + 3f * d, top + 3f * d, paint)
                }
                CIRCLE -> {
                    canvas.drawCircle(cx, cy, (right - left) / 2f, paint)
                    canvas.drawCircle(cx, cy, (right - left) * 0.28f, paint)
                }
                CONFIG -> {
                    canvas.drawLine(left, top + 2f * d, right, top + 2f * d, paint)
                    canvas.drawLine(left, cy, right, cy, paint)
                    canvas.drawLine(left, bottom - 2f * d, right, bottom - 2f * d, paint)
                    paint.style = Paint.Style.FILL
                    canvas.drawCircle(cx - 2f * d, top + 2f * d, 2f * d, paint)
                    canvas.drawCircle(cx + 2f * d, cy, 2f * d, paint)
                    paint.style = Paint.Style.STROKE
                }
            }
        }
    }

    private class MotoDeviceArtView(
        context: android.content.Context,
        private val requestedSizeDp: Int
    ) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val density = resources.displayMetrics.density
            val size = (requestedSizeDp * density).roundToInt()
            setMeasuredDimension(
                resolveSize(size, widthMeasureSpec),
                resolveSize(size, heightMeasureSpec)
            )
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val d = resources.displayMetrics.density
            val cx = width / 2f
            val cy = height / 2f
            val radius = minOf(width, height) / 2f - d
            paint.style = Paint.Style.FILL
            paint.color = Color.rgb(20, 23, 29)
            canvas.drawCircle(cx, cy, radius, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 5f * d
            paint.color = Color.rgb(102, 112, 124)
            canvas.drawCircle(cx, cy, radius - 2.5f * d, paint)
            paint.style = Paint.Style.FILL
            paint.color = Color.rgb(50, 71, 104)
            canvas.drawCircle(cx, cy, radius * 0.73f, paint)
            paint.color = Color.rgb(161, 198, 235)
            val screen = RectF(
                cx - radius * 0.32f,
                cy - radius * 0.32f,
                cx + radius * 0.32f,
                cy + radius * 0.32f
            )
            canvas.drawRoundRect(screen, 4f * d, 4f * d, paint)
            paint.color = Color.rgb(26, 47, 75)
            canvas.drawRoundRect(
                RectF(
                    screen.left + 4f * d,
                    screen.top + 4f * d,
                    screen.right - 4f * d,
                    screen.bottom - 4f * d
                ),
                2f * d,
                2f * d,
                paint
            )
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = d
            paint.color = Color.argb(90, 255, 255, 255)
            canvas.drawCircle(cx, cy, radius * 0.85f, paint)
        }
    }

    private class CircularImageView(context: android.content.Context) : ImageView(context) {
        private val clip = Path()
        private val bounds = RectF()

        override fun onDraw(canvas: Canvas) {
            clip.reset()
            bounds.set(0f, 0f, width.toFloat(), height.toFloat())
            clip.addOval(bounds, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clip)
            super.onDraw(canvas)
            canvas.restore()
        }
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
