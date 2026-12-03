package com.autopin.pro

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import kotlin.math.abs

class FloatingControlService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var floatingView: View
    private lateinit var layoutParams: WindowManager.LayoutParams
    private val mainHandler = Handler(Looper.getMainLooper())

    private var tvPlatformTitle: TextView? = null
    private var tvStatus: TextView? = null
    private var btnToggleRun: Button? = null
    private var vStatusDot: View? = null
    private var vBubbleDot: View? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForegroundNotification()
        setupFloatingPanel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        updateHeaderLabel()
        return START_STICKY
    }

    private fun startForegroundNotification() {
        val channelId = "autopin_v6_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "AutoPin Pro Live Control",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }

        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("AutoPin Pro v6 đang hoạt động")
            .setContentText("Đang quản lý ghim SP & bắt số bình luận Live")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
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

        layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 180
        }

        val panelExpanded = floatingView.findViewById<View>(R.id.panelExpanded)
        val panelCollapsed = floatingView.findViewById<View>(R.id.panelCollapsed)
        tvPlatformTitle = floatingView.findViewById(R.id.tvPlatformTitle)
        tvStatus = floatingView.findViewById(R.id.tvStatus)
        btnToggleRun = floatingView.findViewById(R.id.btnToggleRun)
        vStatusDot = floatingView.findViewById(R.id.vStatusDot)
        vBubbleDot = floatingView.findViewById(R.id.vBubbleDot)

        val btnVoucher = floatingView.findViewById<Button>(R.id.btnPinVoucherNow)
        val btnMinimize = floatingView.findViewById<View>(R.id.btnMinimize)
        val btnClose = floatingView.findViewById<View>(R.id.btnClosePanel)

        updateHeaderLabel()
        updateRunStateVisual(PinConfig.isRunning)

        PinConfig.onStatusUpdate = { msg ->
            mainHandler.post {
                tvStatus?.text = msg
            }
        }

        btnToggleRun?.setOnClickListener {
            val accService = AutoPinAccessibilityService.instance
            if (accService == null) {
                Toast.makeText(this, "Vui lòng bật Quyền Trợ Năng cho AutoPin Pro!", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }

            if (!PinConfig.isRunning) {
                PinConfig.isRunning = true
                PinConfig.resetSession()
                updateRunStateVisual(true)
                accService.startLoop()
            } else {
                PinConfig.isRunning = false
                updateRunStateVisual(false)
                accService.stopLoop()
                tvStatus?.text = "Đã dừng • Đã ghim: ${PinConfig.totalPinned}"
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

        btnMinimize.setOnClickListener {
            panelExpanded.visibility = View.GONE
            panelCollapsed.visibility = View.VISIBLE
            floatingView.post { syncPanelBounds() }
        }

        btnClose.setOnClickListener {
            PinConfig.isRunning = false
            AutoPinAccessibilityService.instance?.stopLoop()
            stopSelf()
        }

        attachDragListener(panelExpanded, onTap = null)
        attachDragListener(panelCollapsed) {
            panelCollapsed.visibility = View.GONE
            panelExpanded.visibility = View.VISIBLE
            floatingView.post { syncPanelBounds() }
        }

        floatingView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            syncPanelBounds()
        }

        windowManager.addView(floatingView, layoutParams)
        floatingView.post { syncPanelBounds() }
    }

    private fun syncPanelBounds() {
        if (!::floatingView.isInitialized) return
        val loc = IntArray(2)
        floatingView.getLocationOnScreen(loc)
        PinConfig.panelBounds = Rect(
            loc[0],
            loc[1],
            loc[0] + floatingView.width,
            loc[1] + floatingView.height
        )
    }

    private fun updateHeaderLabel() {
        val platName = if (PinConfig.platform == Platform.SHOPEE) "SHOPEE" else "TIKTOK"
        val modeTag = if (PinConfig.enableCommentScan) " • BẮT SỐ" else ""
        tvPlatformTitle?.text = "AUTOPIN • $platName$modeTag"
    }

    private fun updateRunStateVisual(running: Boolean) {
        val dotColor = if (running) Color.parseColor("#00E676") else Color.parseColor("#FFAB40")
        (vStatusDot?.background?.mutate() as? GradientDrawable)?.setColor(dotColor)
        (vBubbleDot?.background?.mutate() as? GradientDrawable)?.setColor(dotColor)

        if (running) {
            btnToggleRun?.text = "⏸ DỪNG"
            btnToggleRun?.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FF5252"))
            btnToggleRun?.setTextColor(Color.WHITE)
        } else {
            btnToggleRun?.text = "▶ CHẠY"
            btnToggleRun?.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#00E676"))
            btnToggleRun?.setTextColor(Color.parseColor("#0A120E"))
        }
    }

    private fun attachDragListener(targetView: View, onTap: (() -> Unit)?) {
        targetView.setOnTouchListener(object : View.OnTouchListener {
            private var initialX = 0
            private var initialY = 0
            private var touchX = 0f
            private var touchY = 0f
            private var moved = false

            override fun onTouch(v: View?, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = layoutParams.x
                        initialY = layoutParams.y
                        touchX = event.rawX
                        touchY = event.rawY
                        moved = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - touchX).toInt()
                        val dy = (event.rawY - touchY).toInt()
                        if (abs(dx) > 8 || abs(dy) > 8) {
                            moved = true
                        }
                        layoutParams.x = initialX + dx
                        layoutParams.y = initialY + dy
                        windowManager.updateViewLayout(floatingView, layoutParams)
                        syncPanelBounds()
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        syncPanelBounds()
                        if (!moved) {
                            onTap?.invoke()
                        }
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
        PinConfig.panelBounds = Rect()
        if (::floatingView.isInitialized) {
            try {
                windowManager.removeView(floatingView)
            } catch (_: Exception) {
            }
        }
    }
}
