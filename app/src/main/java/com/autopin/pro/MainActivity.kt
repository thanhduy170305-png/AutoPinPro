package com.autopin.pro

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        PinConfig.loadCoords(this)

        val rgPlatform = findViewById<RadioGroup>(R.id.rgPlatform)
        val rgMode = findViewById<RadioGroup>(R.id.rgMode)
        val etMaxCount = findViewById<EditText>(R.id.etMaxCount)
        val etCustomList = findViewById<EditText>(R.id.etCustomList)
        val cbUseManualCoords = findViewById<CheckBox>(R.id.cbUseManualCoords)
        val etInterval = findViewById<EditText>(R.id.etInterval)
        val etJitter = findViewById<EditText>(R.id.etJitter)
        val cbVoucher = findViewById<CheckBox>(R.id.cbVoucher)
        val etVoucherCycle = findViewById<EditText>(R.id.etVoucherCycle)

        rgMode.setOnCheckedChangeListener { _, checkedId ->
            val isCustom = checkedId == R.id.rbCustom
            etCustomList.visibility = if (isCustom) View.VISIBLE else View.GONE
            etMaxCount.visibility = if (isCustom) View.GONE else View.VISIBLE
        }

        findViewById<Button>(R.id.btnAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            Toast.makeText(this, "Tìm 'AutoPin Pro' và bật lên", Toast.LENGTH_LONG).show()
        }

        findViewById<Button>(R.id.btnOverlay).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } else {
                Toast.makeText(this, "Đã cấp quyền hiển thị nổi!", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnLaunchPanel).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Vui lòng cấp quyền hiển thị ở Bước 2 trước!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            PinConfig.platform = if (rgPlatform.checkedRadioButtonId == R.id.rbShopee) {
                Platform.SHOPEE
            } else {
                Platform.TIKTOK
            }

            PinConfig.mode = when (rgMode.checkedRadioButtonId) {
                R.id.rbRandom -> PinMode.RANDOM
                R.id.rbCustom -> PinMode.CUSTOM_LIST
                else -> PinMode.SEQUENTIAL
            }

            PinConfig.maxCount = etMaxCount.text.toString().toIntOrNull()?.coerceAtLeast(1) ?: 10
            PinConfig.customList = etCustomList.text.toString()
                .split(",", " ", ";")
                .mapNotNull { it.trim().toIntOrNull() }
                .filter { it > 0 }
                .ifEmpty { listOf(1) }

            PinConfig.useManualCoords = cbUseManualCoords.isChecked
            PinConfig.intervalSec = etInterval.text.toString().toIntOrNull()?.coerceAtLeast(5) ?: 30
            PinConfig.jitterSec = etJitter.text.toString().toIntOrNull()?.coerceAtLeast(0) ?: 5
            PinConfig.enableVoucher = cbVoucher.isChecked
            PinConfig.voucherEveryN = etVoucherCycle.text.toString().toIntOrNull()?.coerceAtLeast(1) ?: 3

            val serviceIntent = Intent(this, FloatingControlService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
            moveTaskToBack(true)
        }
    }
}
