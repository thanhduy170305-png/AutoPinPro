package com.autopin.pro

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var tvAccStatus: TextView
    private lateinit var tvOverlayStatus: TextView

    private lateinit var btnPlatformShopee: TextView
    private lateinit var btnPlatformTikTok: TextView

    private lateinit var swAutoCloseCart: SwitchCompat
    private lateinit var swCommentScan: SwitchCompat

    private lateinit var btnSpeedFast: TextView
    private lateinit var btnSpeedBalanced: TextView
    private lateinit var btnSpeedSmooth: TextView
    private lateinit var etTapMs: EditText
    private lateinit var etSwipeMs: EditText
    private lateinit var etStepDelayMs: EditText

    private lateinit var btnModeSeq: TextView
    private lateinit var btnModeRand: TextView
    private lateinit var btnModeSeed: TextView

    private lateinit var boxMaxCount: LinearLayout
    private lateinit var boxCustomList: LinearLayout
    private lateinit var etMaxCount: EditText
    private lateinit var etCustomList: EditText

    private lateinit var btnPreset15: TextView
    private lateinit var btnPreset30: TextView
    private lateinit var btnPreset45: TextView
    private lateinit var btnPreset60: TextView

    private lateinit var etInterval: EditText
    private lateinit var etJitter: EditText
    private lateinit var swVoucher: SwitchCompat
    private lateinit var boxVoucherCycle: LinearLayout
    private lateinit var etVoucherCycle: EditText

    private var selectedPlatform = Platform.SHOPEE
    private var selectedMode = PinMode.SEQUENTIAL

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        PinConfig.loadSettings(this)
        bindViews()
        applySavedSettingsToUi()
        setupListeners()
        requestNotificationPermissionIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionBadges()
    }

    private fun bindViews() {
        tvAccStatus = findViewById(R.id.tvAccStatus)
        tvOverlayStatus = findViewById(R.id.tvOverlayStatus)

        btnPlatformShopee = findViewById(R.id.btnPlatformShopee)
        btnPlatformTikTok = findViewById(R.id.btnPlatformTikTok)

        swAutoCloseCart = findViewById(R.id.swAutoCloseCart)
        swCommentScan = findViewById(R.id.swCommentScan)

        btnSpeedFast = findViewById(R.id.btnSpeedFast)
        btnSpeedBalanced = findViewById(R.id.btnSpeedBalanced)
        btnSpeedSmooth = findViewById(R.id.btnSpeedSmooth)
        etTapMs = findViewById(R.id.etTapMs)
        etSwipeMs = findViewById(R.id.etSwipeMs)
        etStepDelayMs = findViewById(R.id.etStepDelayMs)

        btnModeSeq = findViewById(R.id.btnModeSeq)
        btnModeRand = findViewById(R.id.btnModeRand)
        btnModeSeed = findViewById(R.id.btnModeSeed)

        boxMaxCount = findViewById(R.id.boxMaxCount)
        boxCustomList = findViewById(R.id.boxCustomList)
        etMaxCount = findViewById(R.id.etMaxCount)
        etCustomList = findViewById(R.id.etCustomList)

        btnPreset15 = findViewById(R.id.btnPreset15)
        btnPreset30 = findViewById(R.id.btnPreset30)
        btnPreset45 = findViewById(R.id.btnPreset45)
        btnPreset60 = findViewById(R.id.btnPreset60)

        etInterval = findViewById(R.id.etInterval)
        etJitter = findViewById(R.id.etJitter)
        swVoucher = findViewById(R.id.swVoucher)
        boxVoucherCycle = findViewById(R.id.boxVoucherCycle)
        etVoucherCycle = findViewById(R.id.etVoucherCycle)
    }

    private fun applySavedSettingsToUi() {
        selectedPlatform = PinConfig.platform
        selectedMode = PinConfig.mode

        swAutoCloseCart.isChecked = PinConfig.autoCloseCart
        swCommentScan.isChecked = PinConfig.enableCommentScan

        etTapMs.setText(PinConfig.tapDurationMs.toString())
        etSwipeMs.setText(PinConfig.swipeDurationMs.toString())
        etStepDelayMs.setText(PinConfig.stepDelayMs.toString())
        highlightSpeedPreset(PinConfig.swipeDurationMs)

        etMaxCount.setText(PinConfig.maxCount.toString())
        etCustomList.setText(PinConfig.customList.joinToString(", "))
        etInterval.setText(PinConfig.intervalSec.toString())
        etJitter.setText(PinConfig.jitterSec.toString())
        swVoucher.isChecked = PinConfig.enableVoucher
        boxVoucherCycle.visibility = if (PinConfig.enableVoucher) View.VISIBLE else View.GONE
        etVoucherCycle.setText(PinConfig.voucherEveryN.toString())

        updatePlatformUi()
        updateModeUi()
        highlightPreset(PinConfig.intervalSec)
    }

    private fun setupListeners() {
        findViewById<View>(R.id.rowAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            Toast.makeText(this, "Tìm 'AutoPin Pro' trong Dịch vụ đã cài đặt và bật lên", Toast.LENGTH_LONG).show()
        }

        findViewById<View>(R.id.rowOverlay).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } else {
                Toast.makeText(this, "Đã cấp quyền bảng điều khiển nổi!", Toast.LENGTH_SHORT).show()
            }
        }

        btnPlatformShopee.setOnClickListener {
            selectedPlatform = Platform.SHOPEE
            updatePlatformUi()
        }

        btnPlatformTikTok.setOnClickListener {
            selectedPlatform = Platform.TIKTOK
            updatePlatformUi()
        }

        swCommentScan.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked && !swAutoCloseCart.isChecked) {
                swAutoCloseCart.isChecked = true
            }
        }

        btnSpeedFast.setOnClickListener { applySpeedPreset(65, 360, 850) }
        btnSpeedBalanced.setOnClickListener { applySpeedPreset(85, 520, 1100) }
        btnSpeedSmooth.setOnClickListener { applySpeedPreset(115, 700, 1500) }

        btnModeSeq.setOnClickListener {
            selectedMode = PinMode.SEQUENTIAL
            updateModeUi()
        }

        btnModeRand.setOnClickListener {
            selectedMode = PinMode.RANDOM
            updateModeUi()
        }

        btnModeSeed.setOnClickListener {
            selectedMode = PinMode.CUSTOM_LIST
            updateModeUi()
        }

        btnPreset15.setOnClickListener { setPresetSeconds(15) }
        btnPreset30.setOnClickListener { setPresetSeconds(30) }
        btnPreset45.setOnClickListener { setPresetSeconds(45) }
        btnPreset60.setOnClickListener { setPresetSeconds(60) }

        swVoucher.setOnCheckedChangeListener { _, isChecked ->
            boxVoucherCycle.visibility = if (isChecked) View.VISIBLE else View.GONE
        }

        findViewById<Button>(R.id.btnLaunchPanel).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Vui lòng bật mục 2 (Hiển thị bảng điều khiển nổi) trước!", Toast.LENGTH_LONG).show()
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
                return@setOnClickListener
            }

            if (!isAccessibilityEnabled()) {
                Toast.makeText(this, "Vui lòng bật mục 1 (Quyền Trợ Năng) cho AutoPin Pro!", Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                return@setOnClickListener
            }

            saveCurrentSettings()

            val serviceIntent = Intent(this, FloatingControlService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
            moveTaskToBack(true)
        }
    }

    private fun applySpeedPreset(tapMs: Int, swipeMs: Int, stepDelayMs: Int) {
        etTapMs.setText(tapMs.toString())
        etSwipeMs.setText(swipeMs.toString())
        etStepDelayMs.setText(stepDelayMs.toString())
        highlightSpeedPreset(swipeMs)
    }

    private fun highlightSpeedPreset(swipeMs: Int) {
        val list = listOf(
            Triple(btnSpeedFast, "Nhanh", swipeMs <= 420),
            Triple(btnSpeedBalanced, "Chuẩn", swipeMs in 421..600),
            Triple(btnSpeedSmooth, "Mượt / Chậm", swipeMs > 600)
        )
        for ((btn, label, active) in list) {
            if (active) {
                btn.setBackgroundResource(R.drawable.bg_chip_selected)
                btn.setTextColor(Color.parseColor("#00E676"))
                btn.text = "$label ✓"
            } else {
                btn.setBackgroundResource(R.drawable.bg_chip_normal)
                btn.setTextColor(Color.parseColor("#C9D1D9"))
                btn.text = label
            }
        }
    }

    private fun saveCurrentSettings() {
        PinConfig.platform = selectedPlatform
        PinConfig.mode = selectedMode
        PinConfig.autoCloseCart = swAutoCloseCart.isChecked
        PinConfig.enableCommentScan = swCommentScan.isChecked

        PinConfig.tapDurationMs = etTapMs.text.toString().toIntOrNull()?.coerceIn(40, 280) ?: 85
        PinConfig.swipeDurationMs = etSwipeMs.text.toString().toIntOrNull()?.coerceIn(220, 1400) ?: 520
        PinConfig.stepDelayMs = etStepDelayMs.text.toString().toIntOrNull()?.coerceIn(500, 3500) ?: 1100

        PinConfig.maxCount = etMaxCount.text.toString().toIntOrNull()?.coerceAtLeast(1) ?: 10
        PinConfig.customList = etCustomList.text.toString()
            .split(",", " ", ";")
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it > 0 }
            .ifEmpty { listOf(1) }
        PinConfig.intervalSec = etInterval.text.toString().toIntOrNull()?.coerceAtLeast(5) ?: 30
        PinConfig.jitterSec = etJitter.text.toString().toIntOrNull()?.coerceAtLeast(0) ?: 4
        PinConfig.enableVoucher = swVoucher.isChecked
        PinConfig.voucherEveryN = etVoucherCycle.text.toString().toIntOrNull()?.coerceAtLeast(1) ?: 3
        PinConfig.saveSettings(this)
    }

    private fun updatePlatformUi() {
        if (selectedPlatform == Platform.SHOPEE) {
            btnPlatformShopee.setBackgroundResource(R.drawable.bg_chip_shopee)
            btnPlatformShopee.setTextColor(Color.parseColor("#FF7043"))
            btnPlatformTikTok.setBackgroundResource(R.drawable.bg_chip_normal)
            btnPlatformTikTok.setTextColor(Color.parseColor("#8B949E"))
        } else {
            btnPlatformTikTok.setBackgroundResource(R.drawable.bg_chip_tiktok)
            btnPlatformTikTok.setTextColor(Color.parseColor("#00F2EA"))
            btnPlatformShopee.setBackgroundResource(R.drawable.bg_chip_normal)
            btnPlatformShopee.setTextColor(Color.parseColor("#8B949E"))
        }
    }

    private fun updateModeUi() {
        val modes = listOf(
            PinMode.SEQUENTIAL to btnModeSeq,
            PinMode.RANDOM to btnModeRand,
            PinMode.CUSTOM_LIST to btnModeSeed
        )
        for ((mode, btn) in modes) {
            if (mode == selectedMode) {
                btn.setBackgroundResource(R.drawable.bg_chip_selected)
                btn.setTextColor(Color.parseColor("#00E676"))
            } else {
                btn.setBackgroundResource(R.drawable.bg_chip_normal)
                btn.setTextColor(Color.parseColor("#8B949E"))
            }
        }
        val isCustom = selectedMode == PinMode.CUSTOM_LIST
        boxCustomList.visibility = if (isCustom) View.VISIBLE else View.GONE
        boxMaxCount.visibility = if (isCustom) View.GONE else View.VISIBLE
    }

    private fun setPresetSeconds(sec: Int) {
        etInterval.setText(sec.toString())
        highlightPreset(sec)
    }

    private fun highlightPreset(sec: Int) {
        val presets = listOf(
            15 to btnPreset15,
            30 to btnPreset30,
            45 to btnPreset45,
            60 to btnPreset60
        )
        for ((value, btn) in presets) {
            if (value == sec) {
                btn.setBackgroundResource(R.drawable.bg_chip_selected)
                btn.setTextColor(Color.parseColor("#00E676"))
            } else {
                btn.setBackgroundResource(R.drawable.bg_chip_normal)
                btn.setTextColor(Color.parseColor("#C9D1D9"))
            }
        }
    }

    private fun refreshPermissionBadges() {
        if (isAccessibilityEnabled()) {
            tvAccStatus.text = "ĐÃ BẬT ✓"
            tvAccStatus.setTextColor(Color.parseColor("#00E676"))
            tvAccStatus.setBackgroundResource(R.drawable.bg_badge_ok)
        } else {
            tvAccStatus.text = "CHƯA BẬT"
            tvAccStatus.setTextColor(Color.parseColor("#FF5252"))
            tvAccStatus.setBackgroundResource(R.drawable.bg_badge_warn)
        }

        if (Settings.canDrawOverlays(this)) {
            tvOverlayStatus.text = "ĐÃ BẬT ✓"
            tvOverlayStatus.setTextColor(Color.parseColor("#00E676"))
            tvOverlayStatus.setBackgroundResource(R.drawable.bg_badge_ok)
        } else {
            tvOverlayStatus.text = "CHƯA BẬT"
            tvOverlayStatus.setTextColor(Color.parseColor("#FF5252"))
            tvOverlayStatus.setBackgroundResource(R.drawable.bg_badge_warn)
        }
    }

    private fun isAccessibilityEnabled(): Boolean {
        if (AutoPinAccessibilityService.instance != null) return true
        val expected = ComponentName(this, AutoPinAccessibilityService::class.java).flattenToString()
        val enabledServices = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabledServices.split(":").any {
            it.equals(expected, ignoreCase = true) ||
                it.endsWith("/.AutoPinAccessibilityService", ignoreCase = true)
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    1001
                )
            }
        }
    }
}
