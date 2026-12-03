package com.autopin.pro

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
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
    private val alreadyPinnedKeywords = listOf("đang hiển thị", "đang ghim", "đã ghim", "pinned", "bỏ ghim", "hủy ghim", "huỷ ghim")

    private val hardBlockKeywords = listOf(
        "kết thúc", "xác nhận", "thoát", "dịch vụ hiển thị", "đang chạy dịch vụ",
        "bỏ ghim", "hủy ghim", "huỷ ghim", "đang ghim", "đang hiển thị",
        "đã ghim", "ẩn", "unpin", "pinned", "hide", "remove", "xóa", "xoá", "đấu giá"
    )

    private val voucherEntryKeywords = listOf(
        "30s voucher", "voucher", "mã giảm giá", "phiếu giảm giá", "coupon", "ưu đãi"
    )
    private val voucherActionKeywords = listOf(
        "hiển thị", "hiển thị 30s", "phát", "tung", "bắt đầu", "ghim", "pin", "show"
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Không xử lý sự kiện thừa để tránh tốn CPU và lag livestream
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
        postTask(800L) { runOneCycle() }
    }

    fun stopLoop() {
        activeTask?.let { handler.removeCallbacks(it) }
        countdownTask?.let { handler.removeCallbacks(it) }
        activeTask = null
        countdownTask = null
    }

    fun triggerVoucherPinNow() {
        PinConfig.updateStatus("Đang mở 30s Voucher...")
        handler.post {
            executeVoucherPin { success, reason ->
                val label = if (success) "Đã ghim Mã GG ✓" else reason
                PinConfig.updateStatus("$label • Tổng: ${PinConfig.totalPinned}")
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

        // Tự hủy hộp thoại "Kết thúc Livestream?" nếu chẳng may xuất hiện
        if (dismissEndLiveDialogIfPresent()) {
            postTask(900L) { runOneCycle() }
            return
        }

        // Kiểm tra đến chu kỳ tung Mã giảm giá
        if (PinConfig.enableVoucher && PinConfig.pinnedSinceVoucher >= PinConfig.voucherEveryN) {
            PinConfig.pinnedSinceVoucher = 0
            PinConfig.updateStatus("Đến lượt tung Mã giảm giá...")
            executeVoucherPin { success, reason ->
                val waitSec = PinConfig.nextDelaySeconds()
                val label = if (success) "Đã tung Mã GG ✓" else reason
                startCountdownAndNext(label, waitSec)
            }
            return
        }

        val targetIndex = PinConfig.nextTargetProduct()
        PinConfig.updateStatus("Chuẩn bị ghim SP #$targetIndex...")
        ensureCartOpenAndPin(targetIndex) { success, note ->
            val waitSec = PinConfig.nextDelaySeconds()
            if (success) {
                PinConfig.totalPinned++
                PinConfig.pinnedSinceVoucher++
                startCountdownAndNext("SP #$targetIndex $note", waitSec)
            } else {
                startCountdownAndNext(note, waitSec)
            }
        }
    }

    /**
     * Đảm bảo bảng Giỏ hàng đang mở trước khi quét số SP và bấm Ghim/Hiển thị.
     */
    private fun ensureCartOpenAndPin(
        targetIndex: Int,
        onComplete: (Boolean, String) -> Unit
    ) {
        if (!PinConfig.isRunning) return
        val nodes = collectTargetAppNodes()
        if (nodes.isEmpty()) {
            onComplete(false, "Chưa mở Shopee/TikTok")
            return
        }

        if (isProductSheetOpen(nodes)) {
            PinConfig.updateStatus("Đang tìm SP #$targetIndex...")
            findAndPinInOpenCart(targetIndex, attemptsLeft = 7, onComplete = onComplete)
            return
        }

        // Giỏ hàng chưa mở → tự động mở Giỏ hàng trên màn hình Live
        PinConfig.updateStatus("Đang tự mở Giỏ hàng...")
        val opened = tapOpenCartButton(nodes)
        if (!opened) {
            onComplete(false, "Hãy mở Giỏ hàng Live")
            return
        }

        postTask(1400L) {
            val afterNodes = collectTargetAppNodes()
            if (isProductSheetOpen(afterNodes)) {
                PinConfig.updateStatus("Đang tìm SP #$targetIndex...")
                findAndPinInOpenCart(targetIndex, attemptsLeft = 7, onComplete = onComplete)
            } else {
                onComplete(false, "Không mở được Giỏ hàng")
            }
        }
    }

    private fun isProductSheetOpen(nodes: List<AccessibilityNodeInfo>): Boolean {
        val h = resources.displayMetrics.heightPixels
        val pinOrPinnedInSheet = nodes.count { node ->
            val r = Rect().apply { node.getBoundsInScreen(this) }
            if (r.top < h * 0.22 || r.bottom > h * 0.94) return@count false
            isPinButton(node) || isAlreadyPinnedBadge(node)
        }
        return pinOrPinnedInSheet >= 1
    }

    private fun tapOpenCartButton(nodes: List<AccessibilityNodeInfo>): Boolean {
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels
        val h = metrics.heightPixels

        if (PinConfig.platform == Platform.SHOPEE) {
            // Ưu tiên 1: Nút "Thay đổi" ngay dưới thẻ SP đang ghim góc trái trên
            val changeBtn = nodes.firstOrNull { node ->
                val txt = nodeText(node)
                val r = Rect().apply { node.getBoundsInScreen(this) }
                txt == "thay đổi" && r.centerX() < w * 0.45 && r.centerY() < h * 0.55
            }
            if (changeBtn != null) {
                return safeTapNode(changeBtn)
            }

            // Ưu tiên 2: Biểu tượng giỏ hàng màu cam góc dưới bên trái (chứa số SP như "10" hoặc desc giỏ hàng)
            val bagBtn = nodes.firstOrNull { node ->
                val r = Rect().apply { node.getBoundsInScreen(this) }
                if (r.centerX() > w * 0.24 || r.centerY() < h * 0.80 || r.bottom > h * 0.96) {
                    return@firstOrNull false
                }
                val txt = nodeText(node)
                val desc = nodeDesc(node)
                val isCount = txt.toIntOrNull()?.let { it in 1..999 } == true
                val isBagDesc = desc.contains("giỏ") || desc.contains("sản phẩm") || desc.contains("bag") || desc.contains("product")
                isCount || isBagDesc
            }
            if (bagBtn != null) {
                return safeTapNode(bagBtn)
            }
        } else {
            // TikTok Live: tìm nút Giỏ hàng / Sản phẩm / Cửa hàng ở thanh công cụ dưới
            val tiktokBag = nodes.firstOrNull { node ->
                val r = Rect().apply { node.getBoundsInScreen(this) }
                if (r.centerY() < h * 0.72 || r.bottom > h * 0.97) return@firstOrNull false
                val combined = "${nodeText(node)} ${nodeDesc(node)}"
                combined.contains("sản phẩm") || combined.contains("giỏ hàng") ||
                    combined.contains("cửa hàng") || combined.contains("shop") ||
                    combined.contains("products")
            }
            if (tiktokBag != null) {
                return safeTapNode(tiktokBag)
            }
        }
        return false
    }

    private fun findAndPinInOpenCart(
        targetIndex: Int,
        attemptsLeft: Int,
        onComplete: (Boolean, String) -> Unit
    ) {
        if (!PinConfig.isRunning) return
        if (dismissEndLiveDialogIfPresent()) {
            onComplete(false, "Đã huỷ popup thoát")
            return
        }

        val allNodes = collectTargetAppNodes()
        val h = resources.displayMetrics.heightPixels

        // 1. Tìm đúng số thứ tự sản phẩm trong vùng danh sách giỏ hàng (tránh số 1 của thẻ live phía trên)
        val indexNode = allNodes.firstOrNull { node ->
            val r = Rect().apply { node.getBoundsInScreen(this) }
            r.top > h * 0.25 && r.bottom < h * 0.93 && isExactProductIndex(nodeText(node), targetIndex)
        }

        if (indexNode != null) {
            val pinBtn = findPinButtonNearNode(indexNode, allNodes)
            if (pinBtn != null) {
                if (safeTapNode(pinBtn)) {
                    onComplete(true, "OK ✓")
                    return
                }
            }
            // Nếu dòng đó đã đang ghim sẵn, ghi nhận thành công để chuyển tiếp
            val alreadyPinned = findAlreadyPinnedNearNode(indexNode, allNodes)
            if (alreadyPinned != null) {
                onComplete(true, "đang ghim")
                return
            }
        }

        // 2. Fallback ở lượt cuối: bấm theo vị trí nút Hiển thị/Ghim đang thấy trong giỏ
        if (attemptsLeft <= 1) {
            val visiblePins = allNodes
                .filter { node ->
                    val r = Rect().apply { node.getBoundsInScreen(this) }
                    r.top > h * 0.25 && r.bottom < h * 0.93 && isPinButton(node)
                }
                .sortedBy { node ->
                    val r = Rect()
                    node.getBoundsInScreen(r)
                    r.top
                }
            if (visiblePins.isNotEmpty()) {
                val pickIdx = (targetIndex - 1) % visiblePins.size
                if (safeTapNode(visiblePins[pickIdx])) {
                    onComplete(true, "OK ✓")
                    return
                }
            }
            onComplete(false, "Chưa thấy SP #$targetIndex")
            return
        }

        // 3. Tự cuộn lên hoặc xuống trong vùng danh sách giỏ hàng
        val visibleIndices = allNodes.mapNotNull { node ->
            val r = Rect().apply { node.getBoundsInScreen(this) }
            if (r.top > h * 0.25 && r.bottom < h * 0.93) {
                parseProductIndex(nodeText(node))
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

        swipeCartListHumanLike(scrollDown)
        postTask(950L) {
            findAndPinInOpenCart(targetIndex, attemptsLeft - 1, onComplete)
        }
    }

    /**
     * Tung & ghim Mã giảm giá (30s Voucher) tuyệt đối KHÔNG bấm nút Back.
     */
    private fun executeVoucherPin(onDone: (Boolean, String) -> Unit) {
        if (dismissEndLiveDialogIfPresent()) {
            onDone(false, "Đã huỷ popup thoát")
            return
        }

        val nodes = collectTargetAppNodes()
        if (nodes.isEmpty()) {
            onDone(false, "Chưa mở app Live")
            return
        }

        // Nếu đang ở trong bảng Giỏ hàng (che mất nút 30s Voucher ở thanh dưới),
        // chạm vào vùng trống an toàn phía trên cùng để đóng Giỏ hàng trước (KHÔNG dùng Back)
        val entryNow = findVoucherEntryButton(nodes)
        if (entryNow == null && isProductSheetOpen(nodes)) {
            PinConfig.updateStatus("Đóng giỏ để mở Mã GG...")
            tapSafeDismissSheetArea()
            handler.postDelayed({
                val refreshed = collectTargetAppNodes()
                val entryAfter = findVoucherEntryButton(refreshed)
                if (entryAfter != null) {
                    openVoucherAndTapAction(entryAfter, onDone)
                } else {
                    onDone(false, "Không thấy nút 30s Voucher")
                }
            }, 950L)
            return
        }

        if (entryNow != null) {
            openVoucherAndTapAction(entryNow, onDone)
        } else {
            onDone(false, "Không thấy nút 30s Voucher")
        }
    }

    private fun openVoucherAndTapAction(
        voucherEntry: AccessibilityNodeInfo,
        onDone: (Boolean, String) -> Unit
    ) {
        PinConfig.updateStatus("Đang mở bảng Mã GG...")
        if (!safeTapNode(voucherEntry)) {
            onDone(false, "Không bấm được Mã GG")
            return
        }

        handler.postDelayed({
            if (dismissEndLiveDialogIfPresent()) {
                onDone(false, "Đã huỷ popup thoát")
                return@postDelayed
            }

            val popupNodes = collectTargetAppNodes()
            val h = resources.displayMetrics.heightPixels

            val actionBtn = popupNodes.firstOrNull { node ->
                val r = Rect().apply { node.getBoundsInScreen(this) }
                // Chỉ nhận nút nằm trong bảng popup Mã giảm giá (tránh thanh nav dưới cùng và vùng trên)
                if (r.top < h * 0.28 || r.bottom > h * 0.90) return@firstOrNull false
                val t = nodeText(node)
                if (t.isEmpty() || t.length > 20) return@firstOrNull false
                if (hardBlockKeywords.any { bad -> t.contains(bad) }) return@firstOrNull false
                voucherActionKeywords.any { kw -> t == kw || t.startsWith(kw) }
            }

            if (actionBtn != null && safeTapNode(actionBtn)) {
                handler.postDelayed({
                    onDone(true, "Đã ghim Mã GG ✓")
                }, 700L)
            } else {
                // Nếu mã đang chạy đếm ngược hoặc không có mã khả dụng, KHÔNG bấm Back!
                onDone(false, "Mã đang chạy / hết mã")
            }
        }, 1400L)
    }

    private fun findVoucherEntryButton(nodes: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        val h = resources.displayMetrics.heightPixels
        return nodes.firstOrNull { node ->
            val r = Rect().apply { node.getBoundsInScreen(this) }
            // Nút 30s Voucher / Mã giảm giá luôn nằm ở thanh công cụ dưới hoặc tab trong sheet
            if (r.top < h * 0.25 || r.bottom > h * 0.97) return@firstOrNull false
            val combined = "${nodeText(node)} ${nodeDesc(node)}".trim()
            if (combined.isEmpty() || combined.length > 30) return@firstOrNull false
            if (hardBlockKeywords.any { bad -> combined.contains(bad) }) return@firstOrNull false
            voucherEntryKeywords.any { kw -> combined.contains(kw) }
        }
    }

    /**
     * Chạm vào vùng nền mờ phía trên cùng (giữa trái, tránh nút X góc phải trên và tránh bảng nổi AutoPin)
     * để hạ bottom-sheet Giỏ hàng mà không bao giờ bấm Back.
     */
    private fun tapSafeDismissSheetArea() {
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels.toFloat()
        val h = metrics.heightPixels.toFloat()

        val candidates = listOf(
            Pair(w * 0.50f, h * 0.14f),
            Pair(w * 0.35f, h * 0.16f),
            Pair(w * 0.55f, h * 0.20f),
            Pair(w * 0.20f, h * 0.15f)
        )

        val panel = PinConfig.panelBounds
        val safePoint = candidates.firstOrNull { (cx, cy) ->
            !panel.contains(cx.toInt(), cy.toInt()) && !isInEndLiveDangerZone(cx, cy)
        } ?: Pair(w * 0.50f, h * 0.13f)

        dispatchHumanTap(safePoint.first, safePoint.second)
    }

    /**
     * Bảo vệ tuyệt đối: Nếu hộp thoại "Kết thúc Livestream?" xuất hiện, lập tức bấm "Huỷ".
     */
    private fun dismissEndLiveDialogIfPresent(): Boolean {
        val nodes = collectTargetAppNodes()
        val hasEndLivePrompt = nodes.any { node ->
            val t = nodeText(node)
            t.contains("kết thúc livestream") || t.contains("kết thúc phiên live") || t.contains("end live")
        }
        if (!hasEndLivePrompt) return false

        val cancelBtn = nodes.firstOrNull { node ->
            val t = nodeText(node)
            t == "huỷ" || t == "hủy" || t == "cancel" || t == "không"
        }
        if (cancelBtn != null) {
            val r = Rect().apply { cancelBtn.getBoundsInScreen(this) }
            if (r.width() > 0 && r.height() > 0) {
                dispatchHumanTap(r.centerX().toFloat(), r.centerY().toFloat())
            } else {
                cancelBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
        }
        return true
    }

    /**
     * Vùng nguy hiểm chứa nút X tắt Live ở góc trên bên phải màn hình.
     */
    private fun isInEndLiveDangerZone(x: Float, y: Float): Boolean {
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels.toFloat()
        val h = metrics.heightPixels.toFloat()
        return x > w * 0.72f && y < h * 0.16f
    }

    private fun safeTapNode(node: AccessibilityNodeInfo): Boolean {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) {
            return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        val cx = rect.centerX().toFloat()
        val cy = rect.centerY().toFloat()

        // Chặn tuyệt đối không cho chạm vùng nút X tắt Live
        if (isInEndLiveDangerZone(cx, cy)) return false

        // Nếu nút bị bảng nổi của AutoPin che đúng tâm, dùng ACTION_CLICK trực tiếp vào node thay vì chạm tọa độ
        if (PinConfig.panelBounds.contains(cx.toInt(), cy.toInt())) {
            var cur: AccessibilityNodeInfo? = node
            repeat(4) {
                if (cur != null && cur!!.isClickable) {
                    return cur!!.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
                cur = cur?.parent
            }
            return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }

        val maxJx = (rect.width() / 6).coerceIn(1, 6)
        val maxJy = (rect.height() / 6).coerceIn(1, 6)
        val x = (cx + Random.nextInt(-maxJx, maxJx + 1)).coerceAtLeast(1f)
        val y = (cy + Random.nextInt(-maxJy, maxJy + 1)).coerceAtLeast(1f)
        if (isInEndLiveDangerZone(x, y)) return false

        dispatchHumanTap(x, y)
        return true
    }

    private fun dispatchHumanTap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val duration = Random.nextLong(55, 110)
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, duration))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun swipeCartListHumanLike(scrollDown: Boolean) {
        val metrics = resources.displayMetrics
        val startX = metrics.widthPixels * 0.50f + Random.nextInt(-30, 31)
        val endX = startX + Random.nextInt(-15, 16)
        val startY = if (scrollDown) metrics.heightPixels * 0.80f else metrics.heightPixels * 0.48f
        val endY = if (scrollDown) metrics.heightPixels * 0.48f else metrics.heightPixels * 0.80f

        val path = Path().apply {
            moveTo(startX, startY)
            quadTo(
                (startX + endX) / 2f + Random.nextInt(-10, 11),
                (startY + endY) / 2f,
                endX,
                endY
            )
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, Random.nextLong(290, 420)))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun collectTargetAppNodes(): List<AccessibilityNodeInfo> {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        try {
            val appWindows = windows
                .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                .sortedByDescending { it.layer }
            for (win in appWindows) {
                val root = win.root ?: continue
                val pkg = root.packageName?.toString() ?: ""
                if (pkg == packageName || pkg == "com.android.systemui" || pkg.isEmpty()) continue
                roots.add(root)
            }
        } catch (_: Exception) {
        }

        if (roots.isEmpty()) {
            val active = rootInActiveWindow
            if (active != null && active.packageName?.toString() != packageName) {
                roots.add(active)
            }
        }

        val list = mutableListOf<AccessibilityNodeInfo>()
        fun traverse(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 28) return
            list.add(node)
            for (i in 0 until node.childCount) {
                traverse(node.getChild(i), depth + 1)
            }
        }
        for (r in roots) {
            traverse(r, 0)
        }
        return list
    }

    private fun nodeText(node: AccessibilityNodeInfo): String {
        return node.text?.toString()?.trim()?.lowercase() ?: ""
    }

    private fun nodeDesc(node: AccessibilityNodeInfo): String {
        return node.contentDescription?.toString()?.trim()?.lowercase() ?: ""
    }

    private fun isExactProductIndex(text: String, target: Int): Boolean {
        val clean = text
            .replace("#", "")
            .replace(".", "")
            .replace("sp", "", ignoreCase = true)
            .trim()
        if (clean.isEmpty() || clean.length > 4) return false
        val num = clean.toIntOrNull() ?: return false
        return num == target
    }

    private fun parseProductIndex(text: String): Int? {
        if (text.isBlank() || text.length > 6) return null
        val clean = text
            .replace("#", "")
            .replace(".", "")
            .replace("sp", "", ignoreCase = true)
            .trim()
        return clean.toIntOrNull()?.takeIf { it in 1..500 }
    }

    private fun isPinButton(node: AccessibilityNodeInfo): Boolean {
        val t = nodeText(node)
        if (t.isEmpty() || t.length > 18) return false
        if (hardBlockKeywords.any { bad -> t.contains(bad) }) return false

        val keywords = if (PinConfig.platform == Platform.SHOPEE) pinKeywordsShopee else pinKeywordsTikTok
        return keywords.any { kw -> t == kw || t.startsWith(kw) }
    }

    private fun isAlreadyPinnedBadge(node: AccessibilityNodeInfo): Boolean {
        val t = nodeText(node)
        if (t.isEmpty() || t.length > 20) return false
        return alreadyPinnedKeywords.any { kw -> t == kw || t.contains(kw) }
    }

    private fun findPinButtonNearNode(
        indexNode: AccessibilityNodeInfo,
        allNodes: List<AccessibilityNodeInfo>
    ): AccessibilityNodeInfo? {
        val idxRect = Rect().apply { indexNode.getBoundsInScreen(this) }
        val maxRowDeltaPx = (175f * resources.displayMetrics.density).toInt()
        val h = resources.displayMetrics.heightPixels

        return allNodes
            .filter { node ->
                val r = Rect().apply { node.getBoundsInScreen(this) }
                r.top > h * 0.22 && r.bottom < h * 0.94 && isPinButton(node)
            }
            .minByOrNull { btn ->
                val btnRect = Rect().apply { btn.getBoundsInScreen(this) }
                abs(btnRect.centerY() - idxRect.centerY())
            }
            ?.takeIf { btn ->
                val btnRect = Rect().apply { btn.getBoundsInScreen(this) }
                abs(btnRect.centerY() - idxRect.centerY()) <= maxRowDeltaPx
            }
    }

    private fun findAlreadyPinnedNearNode(
        indexNode: AccessibilityNodeInfo,
        allNodes: List<AccessibilityNodeInfo>
    ): AccessibilityNodeInfo? {
        val idxRect = Rect().apply { indexNode.getBoundsInScreen(this) }
        val maxRowDeltaPx = (175f * resources.displayMetrics.density).toInt()
        val h = resources.displayMetrics.heightPixels

        return allNodes
            .filter { node ->
                val r = Rect().apply { node.getBoundsInScreen(this) }
                r.top > h * 0.22 && r.bottom < h * 0.94 && isAlreadyPinnedBadge(node)
            }
            .minByOrNull { btn ->
                val btnRect = Rect().apply { btn.getBoundsInScreen(this) }
                abs(btnRect.centerY() - idxRect.centerY())
            }
            ?.takeIf { btn ->
                val btnRect = Rect().apply { btn.getBoundsInScreen(this) }
                abs(btnRect.centerY() - idxRect.centerY()) <= maxRowDeltaPx
            }
    }
}
