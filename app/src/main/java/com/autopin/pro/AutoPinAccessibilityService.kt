package com.autopin.pro

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.abs
import kotlin.random.Random

class AutoPinAccessibilityService : AccessibilityService() {

    companion object {
        var instance: AutoPinAccessibilityService? = null
    }

    private val handler = Handler(Looper.getMainLooper())
    private var currentTask: Runnable? = null

    private val pinButtonKeywords = listOf("ghim", "hiển thị", "pin", "show")
    private val ignorePinKeywords = listOf("bỏ ghim", "đang ghim", "unpin", "đã ghim", "ẩn")
    private val voucherTabKeywords = listOf("mã giảm giá", "voucher", "phiếu giảm giá", "ưu đãi")
    private val voucherActionKeywords = listOf("hiển thị", "ghim", "phát", "pin", "show")

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    }

    override fun onInterrupt() {
        stopLoop()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopLoop()
        instance = null
    }

    fun startLoop() {
        stopLoop()
        PinConfig.updateStatus("Đang bắt đầu...")
        scheduleNextCycle(1200L)
    }

    fun stopLoop() {
        currentTask?.let { handler.removeCallbacks(it) }
        currentTask = null
    }

    fun triggerVoucherPinNow() {
        PinConfig.updateStatus("Đang ghim Mã giảm giá...")
        handler.post {
            executeVoucherPin {
                PinConfig.updateStatus("Hoàn tất ghim Mã giảm giá")
            }
        }
    }

    private fun scheduleNextCycle(delayMs: Long) {
        if (!PinConfig.isRunning) return
        val runnable = Runnable { runOneCycle() }
        currentTask = runnable
        handler.postDelayed(runnable, delayMs)
    }

    private fun runOneCycle() {
        if (!PinConfig.isRunning) return

        if (PinConfig.enableVoucher && PinConfig.pinnedSinceVoucher >= PinConfig.voucherEveryN) {
            PinConfig.pinnedSinceVoucher = 0
            PinConfig.updateStatus("Đến chu kỳ ghim Mã giảm giá...")
            executeVoucherPin {
                val nextDelay = PinConfig.nextDelayMillis()
                PinConfig.updateStatus("Đã ghim Mã GG | Chờ ${nextDelay / 1000}s")
                scheduleNextCycle(nextDelay)
            }
            return
        }

        val targetIndex = PinConfig.nextTargetProduct()
        PinConfig.updateStatus("Đang ghim SP #$targetIndex...")
        findAndPinProduct(targetIndex, attemptsLeft = 6) { success ->
            val nextDelay = PinConfig.nextDelayMillis()
            if (success) {
                PinConfig.pinnedSinceVoucher++
                PinConfig.updateStatus("Đã ghim SP #$targetIndex | Chờ ${nextDelay / 1000}s")
            } else {
                PinConfig.updateStatus("Chưa thấy SP #$targetIndex | Chờ ${nextDelay / 1000}s")
            }
            scheduleNextCycle(nextDelay)
        }
    }

    private fun findAndPinProduct(
        targetIndex: Int,
        attemptsLeft: Int,
        onComplete: (Boolean) -> Unit
    ) {
        if (!PinConfig.isRunning) return

        if (PinConfig.useManualCoords && PinConfig.spPinX > 0f && PinConfig.spPinY > 0f) {
            tapCoordinatesHumanLike(PinConfig.spPinX, PinConfig.spPinY)
            onComplete(true)
            return
        }

        val root = rootInActiveWindow
        if (root == null) {
            if (PinConfig.spPinX > 0f && PinConfig.spPinY > 0f) {
                tapCoordinatesHumanLike(PinConfig.spPinX, PinConfig.spPinY)
                onComplete(true)
            } else {
                onComplete(false)
            }
            return
        }

        val allNodes = collectNodes(root)
        val screenHeight = resources.displayMetrics.heightPixels

        val indexNode = allNodes.firstOrNull { node ->
            val txt = node.text?.toString()?.trim() ?: return@firstOrNull false
            val rect = Rect().apply { node.getBoundsInScreen(this) }
            rect.top > screenHeight * 0.2 && isExactProductIndex(txt, targetIndex)
        }

        if (indexNode != null) {
            val pinBtn = findPinButtonNearNode(indexNode, allNodes)
            if (pinBtn != null) {
                tapNodeHumanLike(pinBtn)
                onComplete(true)
                return
            }
        }

        if (attemptsLeft <= 1) {
            val visiblePinButtons = allNodes.filter { isPinButton(it) }
            if (visiblePinButtons.isNotEmpty()) {
                val pickIdx = (targetIndex - 1).coerceIn(0, visiblePinButtons.lastIndex)
                tapNodeHumanLike(visiblePinButtons[pickIdx])
                onComplete(true)
                return
            }
            if (PinConfig.spPinX > 0f && PinConfig.spPinY > 0f) {
                tapCoordinatesHumanLike(PinConfig.spPinX, PinConfig.spPinY)
                onComplete(true)
                return
            }
            onComplete(false)
            return
        }

        val visibleIndices = allNodes.mapNotNull { parseProductIndex(it.text?.toString()) }
        val scrollDown = if (visibleIndices.isNotEmpty()) {
            val maxVisible = visibleIndices.maxOrNull() ?: targetIndex
            val minVisible = visibleIndices.minOrNull() ?: targetIndex
            when {
                targetIndex > maxVisible -> true
                targetIndex < minVisible -> false
                else -> true
            }
        } else {
            true
        }

        swipeListHumanLike(scrollDown)
        handler.postDelayed({
            findAndPinProduct(targetIndex, attemptsLeft - 1, onComplete)
        }, 950L)
    }

    private fun executeVoucherPin(onDone: () -> Unit) {
        if (PinConfig.voucherOpenX > 0f && PinConfig.voucherOpenY > 0f &&
            PinConfig.voucherPinX > 0f && PinConfig.voucherPinY > 0f
        ) {
            tapCoordinatesHumanLike(PinConfig.voucherOpenX, PinConfig.voucherOpenY)
            handler.postDelayed({
                tapCoordinatesHumanLike(PinConfig.voucherPinX, PinConfig.voucherPinY)
                handler.postDelayed({ onDone() }, 1000L)
            }, 1300L)
            return
        }

        val root = rootInActiveWindow ?: run { onDone(); return }
        val allNodes = collectNodes(root)
        val voucherEntry = allNodes.firstOrNull { node ->
            val text = "${node.text ?: ""} ${node.contentDescription ?: ""}".lowercase()
            voucherTabKeywords.any { kw -> text.contains(kw) }
        }

        if (voucherEntry != null) {
            tapNodeHumanLike(voucherEntry)
            handler.postDelayed({
                val popupRoot = rootInActiveWindow
                if (popupRoot != null) {
                    val popupNodes = collectNodes(popupRoot)
                    val actionBtn = popupNodes.firstOrNull { node ->
                        val t = node.text?.toString()?.trim()?.lowercase() ?: return@firstOrNull false
                        voucherActionKeywords.any { t == it || t.contains(it) } &&
                                ignorePinKeywords.none { t.contains(it) }
                    }
                    if (actionBtn != null) {
                        tapNodeHumanLike(actionBtn)
                    }
                }
                handler.postDelayed({ onDone() }, 1000L)
            }, 1300L)
        } else {
            onDone()
        }
    }

    private fun isExactProductIndex(text: String, target: Int): Boolean {
        val clean = text.replace("#", "").replace("SP", "", ignoreCase = true).trim()
        return clean == target.toString() || clean == target.toString().padStart(2, '0')
    }

    private fun parseProductIndex(text: String?): Int? {
        if (text.isNullOrBlank() || text.length > 5) return null
        val clean = text.replace("#", "").trim()
        return clean.toIntOrNull()?.takeIf { it in 1..500 }
    }

    private fun isPinButton(node: AccessibilityNodeInfo): Boolean {
        val t = node.text?.toString()?.trim()?.lowercase() ?: return false
        if (t.length > 15) return false
        return pinButtonKeywords.any { t == it || t.startsWith(it) } &&
                ignorePinKeywords.none { t.contains(it) }
    }

    private fun findPinButtonNearNode(
        indexNode: AccessibilityNodeInfo,
        allNodes: List<AccessibilityNodeInfo>
    ): AccessibilityNodeInfo? {
        val idxRect = Rect().apply { indexNode.getBoundsInScreen(this) }
        return allNodes
            .filter { isPinButton(it) }
            .minByOrNull { btn ->
                val btnRect = Rect().apply { btn.getBoundsInScreen(this) }
                abs(btnRect.centerY() - idxRect.centerY())
            }
            ?.takeIf { btn ->
                val btnRect = Rect().apply { btn.getBoundsInScreen(this) }
                abs(btnRect.centerY() - idxRect.centerY()) < 260
            }
    }

    private fun collectNodes(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val list = mutableListOf<AccessibilityNodeInfo>()
        fun traverse(node: AccessibilityNodeInfo?) {
            if (node == null) return
            list.add(node)
            for (i in 0 until node.childCount) {
                traverse(node.getChild(i))
            }
        }
        traverse(root)
        return list
    }

    private fun tapNodeHumanLike(node: AccessibilityNodeInfo) {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) {
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            return
        }
        tapCoordinatesHumanLike(rect.centerX().toFloat(), rect.centerY().toFloat())
    }

    private fun tapCoordinatesHumanLike(targetX: Float, targetY: Float) {
        val x = (targetX + Random.nextInt(-6, 7)).coerceAtLeast(1f)
        val y = (targetY + Random.nextInt(-6, 7)).coerceAtLeast(1f)
        val path = Path().apply { moveTo(x, y) }
        val duration = Random.nextLong(55, 115)
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, duration))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun swipeListHumanLike(scrollDown: Boolean) {
        val metrics = resources.displayMetrics
        val x = metrics.widthPixels * 0.5f + Random.nextInt(-30, 31)
        val startY = if (scrollDown) metrics.heightPixels * 0.78f else metrics.heightPixels * 0.48f
        val endY = if (scrollDown) metrics.heightPixels * 0.45f else metrics.heightPixels * 0.80f

        val path = Path().apply {
            moveTo(x, startY)
            lineTo(x + Random.nextInt(-15, 16), endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, Random.nextLong(280, 420)))
            .build()
        dispatchGesture(gesture, null, null)
    }
}
