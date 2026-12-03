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
    private var activeTask: Runnable? = null
    private var countdownTask: Runnable? = null

    private val pinKeywordsShopee = listOf("hiển thị", "ghim", "hiện", "show", "pin")
    private val pinKeywordsTikTok = listOf("ghim", "pin", "hiển thị", "show")
    private val ignoreKeywords = listOf(
        "bỏ ghim", "hủy ghim", "huỷ ghim", "đang ghim", "đang hiển thị",
        "đã ghim", "ẩn", "unpin", "pinned", "hide", "remove", "xóa", "xoá"
    )

    private val voucherEntryKeywords = listOf(
        "mã giảm giá", "voucher", "phiếu giảm giá", "coupon", "ưu đãi", "khuyến mãi"
    )
    private val voucherActionKeywords = listOf(
        "hiển thị", "phát", "ghim", "tung", "pin", "show"
    )
    private val productTabKeywords = listOf(
        "sản phẩm", "giỏ hàng", "products", "product", "tất cả"
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Không xử lý sự kiện thừa để tránh tốn CPU/lag livestream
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
        PinConfig.updateStatus("Đang khởi động...")
        postTask(900L) { runOneCycle() }
    }

    fun stopLoop() {
        activeTask?.let { handler.removeCallbacks(it) }
        countdownTask?.let { handler.removeCallbacks(it) }
        activeTask = null
        countdownTask = null
    }

    fun triggerVoucherPinNow() {
        PinConfig.updateStatus("Đang tìm & tung Mã GG...")
        handler.post {
            executeVoucherPin { success ->
                val label = if (success) "Đã ghim Mã GG!" else "Không thấy mục Mã GG"
                PinConfig.updateStatus("$label • Đã ghim: ${PinConfig.totalPinned}")
            }
        }
    }

    private fun postTask(delayMs: Long, block: () -> Unit) {
        activeTask?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            if (PinConfig.isRunning) block()
        }
        activeTask = r
        handler.postDelayed(r, delayMs)
    }

    private fun startCountdownAndNext(prefix: String, seconds: Int) {
        countdownTask?.let { handler.removeCallbacks(it) }
        var remain = seconds
        val tick = object : Runnable {
            override fun run() {
                if (!PinConfig.isRunning) return
                if (remain <= 0) {
                    runOneCycle()
                    return
                }
                PinConfig.updateStatus("$prefix • ${remain}s (Tổng: ${PinConfig.totalPinned})")
                remain--
                handler.postDelayed(this, 1000L)
            }
        }
        countdownTask = tick
        handler.post(tick)
    }

    private fun runOneCycle() {
        if (!PinConfig.isRunning) return

        // Kiểm tra chu kỳ tung Mã giảm giá
        if (PinConfig.enableVoucher && PinConfig.pinnedSinceVoucher >= PinConfig.voucherEveryN) {
            PinConfig.pinnedSinceVoucher = 0
            PinConfig.updateStatus("Đang ghim Mã giảm giá...")
            executeVoucherPin { success ->
                val waitSec = PinConfig.nextDelaySeconds()
                val label = if (success) "Đã ghim Mã GG" else "Bỏ qua Mã GG"
                startCountdownAndNext(label, waitSec)
            }
            return
        }

        val targetIndex = PinConfig.nextTargetProduct()
        PinConfig.updateStatus("Đang tìm SP #$targetIndex...")
        findAndPinProduct(targetIndex, attemptsLeft = 7) { success ->
            val waitSec = PinConfig.nextDelaySeconds()
            if (success) {
                PinConfig.totalPinned++
                PinConfig.pinnedSinceVoucher++
                startCountdownAndNext("SP #$targetIndex OK", waitSec)
            } else {
                startCountdownAndNext("Chưa thấy SP #$targetIndex", waitSec)
            }
        }
    }

    private fun findAndPinProduct(
        targetIndex: Int,
        attemptsLeft: Int,
        onComplete: (Boolean) -> Unit
    ) {
        if (!PinConfig.isRunning) return
        val root = rootInActiveWindow
        if (root == null) {
            onComplete(false)
            return
        }

        val allNodes = collectNodes(root)
        val screenHeight = resources.displayMetrics.heightPixels

        // Bước 1: Tìm đúng nhãn số thứ tự SP nằm trong vùng danh sách giỏ hàng
        val indexNode = allNodes.firstOrNull { node ->
            val txt = node.text?.toString()?.trim() ?: return@firstOrNull false
            val rect = Rect().apply { node.getBoundsInScreen(this) }
            rect.top > screenHeight * 0.14 &&
                rect.bottom < screenHeight * 0.96 &&
                isExactProductIndex(txt, targetIndex)
        }

        if (indexNode != null) {
            val pinBtn = findPinButtonNearNode(indexNode, allNodes)
            if (pinBtn != null) {
                tapNodeHumanLike(pinBtn)
                onComplete(true)
                return
            }
        }

        // Bước 2: Fallback khi app ẩn nhãn số thứ tự trên màn hình (nhất là một số bản TikTok Live)
        if (attemptsLeft <= 1) {
            val visiblePins = allNodes
                .filter { isPinButton(it) }
                .sortedBy { node ->
                    val r = Rect()
                    node.getBoundsInScreen(r)
                    r.top
                }
            if (visiblePins.isNotEmpty()) {
                val pickIdx = (targetIndex - 1) % visiblePins.size
                tapNodeHumanLike(visiblePins[pickIdx])
                onComplete(true)
                return
            }
            onComplete(false)
            return
        }

        // Bước 3: Tự xác định hướng cuộn (xuống hay lên) theo các số SP đang thấy
        val visibleIndices = allNodes.mapNotNull { node ->
            val rect = Rect().apply { node.getBoundsInScreen(this) }
            if (rect.top > screenHeight * 0.14 && rect.bottom < screenHeight * 0.96) {
                parseProductIndex(node.text?.toString())
            } else {
                null
            }
        }

        val scrollDown = if (visibleIndices.isNotEmpty()) {
            val maxVisible = visibleIndices.maxOrNull() ?: targetIndex
            val minVisible = visibleIndices.minOrNull() ?: targetIndex
            when {
                targetIndex > maxVisible -> true
                targetIndex < minVisible -> false
                else -> true
            }
        } else {
            attemptsLeft > 3
        }

        swipeListHumanLike(scrollDown)
        postTask(900L) {
            findAndPinProduct(targetIndex, attemptsLeft - 1, onComplete)
        }
    }

    private fun executeVoucherPin(onDone: (Boolean) -> Unit) {
        val root = rootInActiveWindow ?: run { onDone(false); return }
        val allNodes = collectNodes(root)

        val voucherEntry = allNodes.firstOrNull { node ->
            val combined = "${node.text ?: ""} ${node.contentDescription ?: ""}".trim().lowercase()
            combined.length <= 28 && voucherEntryKeywords.any { kw -> combined.contains(kw) }
        }

        if (voucherEntry == null) {
            onDone(false)
            return
        }

        tapNodeHumanLike(voucherEntry)

        handler.postDelayed({
            val popupRoot = rootInActiveWindow
            var pinnedVoucher = false
            if (popupRoot != null) {
                val popupNodes = collectNodes(popupRoot)
                val actionBtn = popupNodes.firstOrNull { node ->
                    val t = node.text?.toString()?.trim()?.lowercase() ?: return@firstOrNull false
                    t.length <= 18 &&
                        voucherActionKeywords.any { kw -> t == kw || t.startsWith(kw) } &&
                        ignoreKeywords.none { bad -> t.contains(bad) }
                }
                if (actionBtn != null) {
                    tapNodeHumanLike(actionBtn)
                    pinnedVoucher = true
                }
            }

            // Tự quay lại tab Sản phẩm nếu đang ở trong tab Voucher
            handler.postDelayed({
                returnToProductListIfNeeded()
                handler.postDelayed({ onDone(pinnedVoucher) }, 600L)
            }, 950L)
        }, 1350L)
    }

    private fun returnToProductListIfNeeded() {
        val root = rootInActiveWindow ?: return
        val allNodes = collectNodes(root)

        // Nếu thấy tab "Sản phẩm" / "Giỏ hàng", chạm để quay về danh sách SP
        val productTab = allNodes.firstOrNull { node ->
            val combined = "${node.text ?: ""} ${node.contentDescription ?: ""}".trim().lowercase()
            combined.length <= 20 && productTabKeywords.any { kw -> combined == kw || combined.startsWith(kw) }
        }
        if (productTab != null) {
            tapNodeHumanLike(productTab)
            return
        }

        // Nếu không thấy nút Ghim SP nào nữa (đang bị popup voucher che), bấm Back 1 lần
        val hasPinButtons = allNodes.any { isPinButton(it) }
        if (!hasPinButtons) {
            performGlobalAction(GLOBAL_ACTION_BACK)
        }
    }

    private fun isExactProductIndex(text: String, target: Int): Boolean {
        val clean = text
            .replace("#", "")
            .replace(".", "")
            .replace("SP", "", ignoreCase = true)
            .trim()
        if (clean.isEmpty() || clean.length > 4) return false
        val num = clean.toIntOrNull() ?: return false
        return num == target
    }

    private fun parseProductIndex(text: String?): Int? {
        if (text.isNullOrBlank() || text.length > 6) return null
        val clean = text
            .replace("#", "")
            .replace(".", "")
            .replace("SP", "", ignoreCase = true)
            .trim()
        return clean.toIntOrNull()?.takeIf { it in 1..500 }
    }

    private fun isPinButton(node: AccessibilityNodeInfo): Boolean {
        val t = node.text?.toString()?.trim()?.lowercase() ?: return false
        if (t.isEmpty() || t.length > 16) return false
        if (ignoreKeywords.any { bad -> t.contains(bad) }) return false

        val keywords = if (PinConfig.platform == Platform.SHOPEE) pinKeywordsShopee else pinKeywordsTikTok
        return keywords.any { kw -> t == kw || t.startsWith(kw) }
    }

    private fun findPinButtonNearNode(
        indexNode: AccessibilityNodeInfo,
        allNodes: List<AccessibilityNodeInfo>
    ): AccessibilityNodeInfo? {
        val idxRect = Rect().apply { indexNode.getBoundsInScreen(this) }
        val maxRowDeltaPx = (145f * resources.displayMetrics.density).toInt()

        return allNodes
            .filter { isPinButton(it) }
            .minByOrNull { btn ->
                val btnRect = Rect().apply { btn.getBoundsInScreen(this) }
                abs(btnRect.centerY() - idxRect.centerY())
            }
            ?.takeIf { btn ->
                val btnRect = Rect().apply { btn.getBoundsInScreen(this) }
                abs(btnRect.centerY() - idxRect.centerY()) <= maxRowDeltaPx
            }
    }

    private fun collectNodes(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val list = mutableListOf<AccessibilityNodeInfo>()
        fun traverse(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 28) return
            list.add(node)
            for (i in 0 until node.childCount) {
                traverse(node.getChild(i), depth + 1)
            }
        }
        traverse(root, 0)
        return list
    }

    private fun tapNodeHumanLike(node: AccessibilityNodeInfo) {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) {
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            return
        }
        val maxJx = (rect.width() / 6).coerceIn(2, 8)
        val maxJy = (rect.height() / 6).coerceIn(2, 8)
        val x = (rect.centerX() + Random.nextInt(-maxJx, maxJx + 1)).toFloat().coerceAtLeast(1f)
        val y = (rect.centerY() + Random.nextInt(-maxJy, maxJy + 1)).toFloat().coerceAtLeast(1f)

        val path = Path().apply { moveTo(x, y) }
        val duration = Random.nextLong(55, 115)
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, duration))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun swipeListHumanLike(scrollDown: Boolean) {
        val metrics = resources.displayMetrics
        val startX = metrics.widthPixels * 0.5f + Random.nextInt(-35, 36)
        val endX = startX + Random.nextInt(-18, 19)
        val startY = if (scrollDown) metrics.heightPixels * 0.78f else metrics.heightPixels * 0.46f
        val endY = if (scrollDown) metrics.heightPixels * 0.44f else metrics.heightPixels * 0.78f

        val path = Path().apply {
            moveTo(startX, startY)
            quadTo(
                (startX + endX) / 2f + Random.nextInt(-12, 13),
                (startY + endY) / 2f,
                endX,
                endY
            )
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, Random.nextLong(280, 430)))
            .build()
        dispatchGesture(gesture, null, null)
    }
}
