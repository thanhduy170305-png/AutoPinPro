package com.autopin.pro

import android.content.Context
import kotlin.random.Random

enum class Platform { SHOPEE, TIKTOK }
enum class PinMode { SEQUENTIAL, RANDOM, CUSTOM_LIST }

object PinConfig {
    @Volatile var platform: Platform = Platform.SHOPEE
    @Volatile var mode: PinMode = PinMode.SEQUENTIAL
    @Volatile var maxCount: Int = 10
    @Volatile var customList: List<Int> = listOf(1, 2, 3, 5)
    @Volatile var intervalSec: Int = 30
    @Volatile var jitterSec: Int = 5
    @Volatile var enableVoucher: Boolean = true
    @Volatile var voucherEveryN: Int = 3
    @Volatile var useManualCoords: Boolean = false
    @Volatile var isRunning: Boolean = false

    @Volatile var spPinX: Float = 0f
    @Volatile var spPinY: Float = 0f
    @Volatile var voucherOpenX: Float = 0f
    @Volatile var voucherOpenY: Float = 0f
    @Volatile var voucherPinX: Float = 0f
    @Volatile var voucherPinY: Float = 0f

    private var seqCursor: Int = 0
    private var customCursor: Int = 0
    private var lastRandom: Int = -1
    var pinnedSinceVoucher: Int = 0

    var onStatusUpdate: ((String) -> Unit)? = null

    fun saveCoords(context: Context) {
        val prefs = context.getSharedPreferences("autopin_coords", Context.MODE_PRIVATE)
        prefs.edit()
            .putFloat("spPinX", spPinX)
            .putFloat("spPinY", spPinY)
            .putFloat("voucherOpenX", voucherOpenX)
            .putFloat("voucherOpenY", voucherOpenY)
            .putFloat("voucherPinX", voucherPinX)
            .putFloat("voucherPinY", voucherPinY)
            .apply()
    }

    fun loadCoords(context: Context) {
        val prefs = context.getSharedPreferences("autopin_coords", Context.MODE_PRIVATE)
        spPinX = prefs.getFloat("spPinX", 0f)
        spPinY = prefs.getFloat("spPinY", 0f)
        voucherOpenX = prefs.getFloat("voucherOpenX", 0f)
        voucherOpenY = prefs.getFloat("voucherOpenY", 0f)
        voucherPinX = prefs.getFloat("voucherPinX", 0f)
        voucherPinY = prefs.getFloat("voucherPinY", 0f)
    }

    fun resetSession() {
        seqCursor = 0
        customCursor = 0
        lastRandom = -1
        pinnedSinceVoucher = 0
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

    fun nextDelayMillis(): Long {
        val delta = if (jitterSec > 0) Random.nextInt(-jitterSec, jitterSec + 1) else 0
        val finalSec = (intervalSec + delta).coerceAtLeast(5)
        return finalSec * 1000L
    }

    fun updateStatus(msg: String) {
        onStatusUpdate?.invoke(msg)
    }
}
