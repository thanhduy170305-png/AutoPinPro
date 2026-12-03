package com.autopin.pro

import android.content.Context
import android.graphics.Rect
import kotlin.random.Random

enum class Platform { SHOPEE, TIKTOK }
enum class PinMode { SEQUENTIAL, RANDOM, CUSTOM_LIST }

object PinConfig {
    @Volatile var platform: Platform = Platform.SHOPEE
    @Volatile var mode: PinMode = PinMode.SEQUENTIAL
    @Volatile var maxCount: Int = 10
    @Volatile var customList: List<Int> = listOf(1, 2, 1, 3, 5)
    @Volatile var intervalSec: Int = 30
    @Volatile var jitterSec: Int = 4
    @Volatile var enableVoucher: Boolean = true
    @Volatile var voucherEveryN: Int = 3
    @Volatile var autoCloseCart: Boolean = true
    @Volatile var enableCommentScan: Boolean = true

    // Seeding thời gian nhấp & vuốt (ms)
    @Volatile var tapDurationMs: Int = 85
    @Volatile var swipeDurationMs: Int = 520
    @Volatile var stepDelayMs: Int = 1100

    @Volatile var isRunning: Boolean = false
    @Volatile var totalPinned: Int = 0
    @Volatile var detectedCartCount: Int = 0

    @Volatile var panelBounds: Rect = Rect()

    private var seqCursor: Int = 0
    private var customCursor: Int = 0
    private var lastRandom: Int = -1
    var pinnedSinceVoucher: Int = 0

    var onStatusUpdate: ((String) -> Unit)? = null

    fun saveSettings(context: Context) {
        val prefs = context.getSharedPreferences("autopin_v7_prefs", Context.MODE_PRIVATE)
        prefs.edit()
            .putString("platform", platform.name)
            .putString("mode", mode.name)
            .putInt("maxCount", maxCount)
            .putString("customList", customList.joinToString(", "))
            .putInt("intervalSec", intervalSec)
            .putInt("jitterSec", jitterSec)
            .putBoolean("enableVoucher", enableVoucher)
            .putInt("voucherEveryN", voucherEveryN)
            .putBoolean("autoCloseCart", autoCloseCart)
            .putBoolean("enableCommentScan", enableCommentScan)
            .putInt("tapDurationMs", tapDurationMs)
            .putInt("swipeDurationMs", swipeDurationMs)
            .putInt("stepDelayMs", stepDelayMs)
            .apply()
    }

    fun loadSettings(context: Context) {
        val prefs = context.getSharedPreferences("autopin_v7_prefs", Context.MODE_PRIVATE)
        platform = runCatching {
            Platform.valueOf(prefs.getString("platform", Platform.SHOPEE.name) ?: Platform.SHOPEE.name)
        }.getOrDefault(Platform.SHOPEE)

        mode = runCatching {
            PinMode.valueOf(prefs.getString("mode", PinMode.SEQUENTIAL.name) ?: PinMode.SEQUENTIAL.name)
        }.getOrDefault(PinMode.SEQUENTIAL)

        maxCount = prefs.getInt("maxCount", 10).coerceAtLeast(1)
        val rawCustom = prefs.getString("customList", "1, 2, 1, 3, 5") ?: "1, 2, 1, 3, 5"
        customList = rawCustom.split(",", " ", ";")
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it > 0 }
            .ifEmpty { listOf(1) }

        intervalSec = prefs.getInt("intervalSec", 30).coerceAtLeast(5)
        jitterSec = prefs.getInt("jitterSec", 4).coerceAtLeast(0)
        enableVoucher = prefs.getBoolean("enableVoucher", true)
        voucherEveryN = prefs.getInt("voucherEveryN", 3).coerceAtLeast(1)
        autoCloseCart = prefs.getBoolean("autoCloseCart", true)
        enableCommentScan = prefs.getBoolean("enableCommentScan", true)

        tapDurationMs = prefs.getInt("tapDurationMs", 85).coerceIn(40, 280)
        swipeDurationMs = prefs.getInt("swipeDurationMs", 520).coerceIn(220, 1400)
        stepDelayMs = prefs.getInt("stepDelayMs", 1100).coerceIn(500, 3500)
    }

    fun resetSession() {
        seqCursor = 0
        customCursor = 0
        lastRandom = -1
        pinnedSinceVoucher = 0
        totalPinned = 0
    }

    fun maxAllowedCommentProduct(): Int {
        if (detectedCartCount > 0) return detectedCartCount
        val customMax = customList.maxOrNull() ?: 0
        return maxOf(maxCount, customMax).coerceAtLeast(1)
    }

    fun seededTapDurationMs(): Long {
        val base = tapDurationMs.coerceIn(40, 280)
        val spread = (base * 0.22f).toInt().coerceAtLeast(10)
        return (base + Random.nextInt(-spread, spread + 1)).coerceIn(35, 320).toLong()
    }

    fun seededSwipeDurationMs(smallStep: Boolean = false): Long {
        val base = if (smallStep) (swipeDurationMs * 0.78f).toInt() else swipeDurationMs
        val clamped = base.coerceIn(200, 1400)
        val spread = (clamped * 0.14f).toInt().coerceAtLeast(20)
        return (clamped + Random.nextInt(-spread, spread + 1)).coerceIn(180, 1600).toLong()
    }

    fun seededStepDelayMs(multiplier: Float = 1.0f): Long {
        val base = (stepDelayMs * multiplier).toInt().coerceIn(450, 4000)
        val spread = (base * 0.15f).toInt().coerceAtLeast(60)
        return (base + Random.nextInt(-spread, spread + 1)).coerceIn(400, 4500).toLong()
    }

    fun nextTargetProduct(): Int {
        val safeMax = maxCount.coerceAtLeast(1)
        return when (mode) {
            PinMode.SEQUENTIAL -> {
                seqCursor = (seqCursor % safeMax) + 1
                seqCursor
            }
            PinMode.RANDOM -> {
                if (safeMax == 1) return 1
                var pick: Int
                do {
                    pick = Random.nextInt(1, safeMax + 1)
                } while (pick == lastRandom)
                lastRandom = pick
                pick
            }
            PinMode.CUSTOM_LIST -> {
                val list = if (customList.isNotEmpty()) customList else listOf(1)
                val target = list[customCursor % list.size]
                customCursor++
                target
            }
        }
    }

    fun nextDelaySeconds(): Int {
        val delta = if (jitterSec > 0) Random.nextInt(-jitterSec, jitterSec + 1) else 0
        return (intervalSec + delta).coerceAtLeast(5)
    }

    fun updateStatus(msg: String) {
        onStatusUpdate?.invoke(msg)
    }
}
