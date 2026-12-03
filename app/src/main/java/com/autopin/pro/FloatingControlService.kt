package com.autopin.pro

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.*
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat

class FloatingControlService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var floatingView: View
    private val mainHandler = Handler(Looper.getMainLooper())
    private val markerViews = mutableListOf<Pair<String, View>>()
    private var isSettingCoords = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        PinConfig.loadCoords(this)
        startForegroundNotification()
        setupFloatingPanel()
    }

    private fun startForegroundNotification() {
        val channelId = "autopin_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "AutoPin Pro Running",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("AutoPin Pro v2 đang chạy")
            .setContentText("Bảng điều khiển ghim sản phẩm đang mở")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(101, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(101, notification)
        }
    }

    private fun overlayWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            WindowManager.LayoutParams.TYPE_PHONE
    }

    private fun setupFloatingPanel() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val themedContext = ContextThemeWrapper(
            this,
            com.google.android.material.R.style.Theme_Material3_Dark_NoActionBar
        )
        floatingView = LayoutInflater.from(themedContext).inflate(R.layout.layout_floating_panel, null)

        val bg = GradientDrawable().apply {
            setColor(Color.parseColor("#E61A1A1A"))
            cornerRadius = 28f
            setStroke(2, Color.parseColor("#00E676"))
        }
        floatingView.background = bg

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 30
            y = 180
        }

        val tvStatus = floatingView.findViewById<TextView>(R.id.tvStatus)
        val btnToggleRun = floatingView.findViewById<Button>(R.id.btnToggleRun)
        val btnVoucher = floatingView.findViewById<Button>(R.id.btnPinVoucherNow)
        val btnSetCoords = floatingView.findViewById<Button>(R.id.btnSetCoords)
        val btnClose = floatingView.findViewById<Button>(R.id.btnClosePanel)

        PinConfig.onStatusUpdate = { msg ->
            mainHandler.post { tvStatus.text = msg }
        }

        btnToggleRun.setOnClickListener {
            val accService = AutoPinAccessibilityService.instance
            if (accService == null) {
                Toast.makeText(this, "Chưa bật Quyền Trợ Năng (Bước 1)!", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (isSettingCoords) {
                saveAndHideMarkers(btnSetCoords, tvStatus)
            }

            if (!PinConfig.isRunning) {
                PinConfig.isRunning = true
                PinConfig.resetSession()
                btnToggleRun.text = "DỪNG"
                btnToggleRun.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FF5252"))
                accService.startLoop()
            } else {
                PinConfig.isRunning = false
                btnToggleRun.text = "CHẠY"
                btnToggleRun.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#00C853"))
                accService.stopLoop()
                tvStatus.text = "Đã tạm dừng"
            }
        }

        btnVoucher.setOnClickListener {
            val accService = AutoPinAccessibilityService.instance
            if (accService == null) {
                Toast.makeText(this, "Chưa bật Quyền Trợ Năng!", Toast.LENGTH_SHORT).show()
            } else {
                accService.triggerVoucherPinNow()
            }
        }

        btnSetCoords.setOnClickListener {
            if (!isSettingCoords) {
                showTargetMarkers(btnSetCoords, tvStatus)
            } else {
                saveAndHideMarkers(btnSetCoords, tvStatus)
            }
        }

        btnClose.setOnClickListener {
            PinConfig.isRunning = false
            AutoPinAccessibilityService.instance?.stopLoop()
            removeAllMarkers()
            stopSelf()
        }

        makeDraggable(floatingView, params)
        windowManager.addView(floatingView, params)
    }

    private fun showTargetMarkers(btnSetCoords: Button, tvStatus: TextView) {
        removeAllMarkers()
        isSettingCoords = true
        btnSetCoords.text = "LƯU"
        btnSetCoords.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#76FF03"))
        tvStatus.text = "Kéo 3 tâm vào nút SP, Mở Mã, Ghim Mã rồi bấm LƯU"

        val spX = if (PinConfig.spPinX > 0f) PinConfig.spPinX.toInt() - 55 else 520
        val spY = if (PinConfig.spPinY > 0f) PinConfig.spPinY.toInt() - 55 else 750
        val v1X = if (PinConfig.voucherOpenX > 0f) PinConfig.voucherOpenX.toInt() - 55 else 180
        val v1Y = if (PinConfig.voucherOpenY > 0f) PinConfig.voucherOpenY.toInt() - 55 else 1050
        val v2X = if (PinConfig.voucherPinX > 0f) PinConfig.voucherPinX.toInt() - 55 else 520
        val v2Y = if (PinConfig.voucherPinY > 0f) PinConfig.voucherPinY.toInt() - 55 else 1050

        addMarker("SP", "#CC00E676", spX, spY)
        addMarker("MÃ 1", "#CCFFB300", v1X, v1Y)
        addMarker("MÃ 2", "#CCFF5722", v2X, v2Y)
    }

    private fun addMarker(label: String, bgHex: String, initX: Int, initY: Int) {
        val marker = TextView(this).apply {
            text = label
            setTextColor(Color.BLACK)
            textSize = 11f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(bgHex))
                setStroke(4, Color.WHITE)
            }
        }

        val sizePx = 110
        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initX.coerceAtLeast(10)
            y = initY.coerceAtLeast(80)
        }

        makeDraggable(marker, params)
        windowManager.addView(marker, params)
        markerViews.add(label to marker)
    }

    private fun saveAndHideMarkers(btnSetCoords: Button, tvStatus: TextView) {
        for ((tag, view) in markerViews) {
            val loc = IntArray(2)
            view.getLocationOnScreen(loc)
            val centerX = loc[0] + view.width / 2f
            val centerY = loc[1] + view.height / 2f
            when (tag) {
                "SP" -> {
                    PinConfig.spPinX = centerX
                    PinConfig.spPinY = centerY
                }
                "MÃ 1" -> {
                    PinConfig.voucherOpenX = centerX
                    PinConfig.voucherOpenY = centerY
                }
                "MÃ 2" -> {
                    PinConfig.voucherPinX = centerX
                    PinConfig.voucherPinY = centerY
                }
            }
        }
        PinConfig.saveCoords(this)
        removeAllMarkers()
        isSettingCoords = false
        btnSetCoords.text = "TỌA ĐỘ"
        btnSetCoords.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#29B6F6"))
        tvStatus.text = "Đã lưu tọa độ SP & Mã GG!"
        Toast.makeText(this, "Đã lưu 3 tọa độ thành công!", Toast.LENGTH_SHORT).show()
    }

    private fun removeAllMarkers() {
        for ((_, view) in markerViews) {
            try {
                windowManager.removeView(view)
            } catch (_: Exception) {
            }
        }
        markerViews.clear()
    }

    private fun makeDraggable(view: View, params: WindowManager.LayoutParams) {
        view.setOnTouchListener(object : View.OnTouchListener {
            private var initialX = 0
            private var initialY = 0
            private var touchX = 0f
            private var touchY = 0f

            override fun onTouch(v: View?, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x
                        initialY = params.y
                        touchX = event.rawX
                        touchY = event.rawY
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = initialX + (event.rawX - touchX).toInt()
                        params.y = initialY + (event.rawY - touchY).toInt()
                        windowManager.updateViewLayout(view, params)
                        return true
                    }
                }
                return false
            }
        })
    }

    override fun onDestroy() {
        super.onDestroy()
        PinConfig.onStatusUpdate = null
        removeAllMarkers()
        if (::floatingView.isInitialized) {
            try {
                windowManager.removeView(floatingView)
            } catch (_: Exception) {
            }
        }
    }
}
