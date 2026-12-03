package com.esp32.mirror

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    companion object {
        private const val PROJECTION_REQUEST = 1001
        private const val NOTIFICATION_REQUEST = 1002
        private const val PREFS = "mirror"
    }

    private lateinit var host: EditText
    private lateinit var port: EditText
    private lateinit var crop: CheckBox
    private lateinit var swapRedBlue: CheckBox
    private lateinit var fastMode: CheckBox
    private lateinit var action: Button
    private lateinit var statusText: TextView
    private lateinit var accessibilityStatus: TextView
    private lateinit var navigationStatus: TextView
    private var pendingStart = false
    private val statusHandler = Handler(Looper.getMainLooper())
    private val statusUpdater = object : Runnable {
        override fun run() {
            updateServiceState()
            statusHandler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val pad = (20 * resources.displayMetrics.density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            gravity = Gravity.CENTER_HORIZONTAL
        }
        root.addView(TextView(this).apply {
            text = "moto助手"
            textSize = 28f
            gravity = Gravity.CENTER
        }, matchWrap())
        root.addView(TextView(this).apply {
            text = "先连接 xshixiong 热点，再开始传屏（无需密码）。\n" +
                "导航时可切到后台，通过通知停止传屏。\n" +
                "导航锁屏更新需要开启通知读取和高德界面读取权限。\n" +
                "如果手机提示热点无网络，请保留连接并开启移动数据。"
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(0, pad / 2, 0, pad)
        }, matchWrap())

        host = EditText(this).apply {
            hint = "ESP32 IP"
            setText(prefs.getString("host", "192.168.4.1"))
            inputType = InputType.TYPE_CLASS_TEXT
            isSingleLine = true
        }
        root.addView(host, matchWrap())

        port = EditText(this).apply {
            hint = "Mirror port"
            setText(prefs.getInt("port", 81).toString())
            inputType = InputType.TYPE_CLASS_NUMBER
            isSingleLine = true
        }
        root.addView(port, matchWrap())

        crop = CheckBox(this).apply {
            text = "中央裁切（推荐，导航画面更大）"
            isChecked = prefs.getBoolean("crop", true)
        }
        root.addView(crop, matchWrap())

        swapRedBlue = CheckBox(this).apply {
            text = "红蓝互换（颜色不对时再勾选）"
            isChecked = prefs.getBoolean("swap_rb", false)
        }
        root.addView(swapRedBlue, matchWrap())

        fastMode = CheckBox(this).apply {
            text = "极速模式（8 位色，延迟更低）"
            isChecked = prefs.getBoolean("fast_mode", true)
        }
        root.addView(fastMode, matchWrap())

        accessibilityStatus = TextView(this).apply {
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, pad / 2, 0, 0)
        }
        root.addView(accessibilityStatus, matchWrap())
        root.addView(Button(this).apply {
            text = "开启远程触控权限"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }, matchWrap())
        navigationStatus = TextView(this).apply {
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, pad / 2, 0, 0)
        }
        root.addView(navigationStatus, matchWrap())
        root.addView(Button(this).apply {
            text = "开启高德锁屏导航权限"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }, matchWrap())
        root.addView(Button(this).apply {
            text = "测试导航面板"
            setOnClickListener {
                MirrorService.offerTestNavigation()
                Toast.makeText(
                    this@MainActivity,
                    "已发送 15 秒测试导航",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }, matchWrap())
        root.addView(Button(this).apply {
            text = "退出导航显示"
            setOnClickListener {
                MirrorService.clearNavigation()
            }
        }, matchWrap())

        action = Button(this).apply {
            text = if (MirrorService.running) "停止传屏" else "开始传屏"
            setOnClickListener { toggleMirror() }
        }
        root.addView(action, matchWrap())

        statusText = TextView(this).apply {
            text = MirrorService.status
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, pad / 2, 0, 0)
        }
        root.addView(statusText, matchWrap())

        setContentView(root)
        maybeRequestNotifications()
    }

    override fun onResume() {
        super.onResume()
        updateServiceState()
        statusHandler.removeCallbacks(statusUpdater)
        statusHandler.post(statusUpdater)
    }

    override fun onPause() {
        statusHandler.removeCallbacks(statusUpdater)
        super.onPause()
    }

    private fun updateServiceState() {
        action.text = if (MirrorService.running) "停止传屏" else "开始传屏"
        statusText.text = MirrorService.status
        accessibilityStatus.text =
            if (MirrorAccessibilityService.isEnabled(this)) {
                "远程触控 + 高德界面读取：已开启"
            } else {
                "远程触控 + 高德界面读取：未开启"
            }
        navigationStatus.text =
            if (MirrorNotificationListenerService.isEnabled(this)) {
                "高德通知/锁屏读取：已开启"
            } else {
                "高德通知/锁屏读取：未开启"
            }
    }

    private fun toggleMirror() {
        if (MirrorService.running) {
            startService(Intent(this, MirrorService::class.java).setAction(MirrorService.ACTION_STOP))
            action.text = "开始传屏"
            return
        }
        saveSettings()
        pendingStart = true
        maybeRequestNotifications()
        if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED) {
            requestProjection()
        }
    }

    private fun requestProjection() {
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), PROJECTION_REQUEST)
    }

    private fun maybeRequestNotifications() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) {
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
            putExtra("crop", prefs.getBoolean("crop", true))
            putExtra("swap_rb", prefs.getBoolean("swap_rb", false))
            putExtra("fast_mode", prefs.getBoolean("fast_mode", true))
        }
        startForegroundService(intent)
    }

    private fun saveSettings() {
        val portNumber = port.text.toString().toIntOrNull()?.coerceIn(1, 65535) ?: 81
        port.setText(portNumber.toString())
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString("host", host.text.toString().trim().ifEmpty { "192.168.4.1" })
            .putInt("port", portNumber)
            .putBoolean("crop", crop.isChecked)
            .putBoolean("swap_rb", swapRedBlue.isChecked)
            .putBoolean("fast_mode", fastMode.isChecked)
            .apply()
    }

    private fun matchWrap(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
}
