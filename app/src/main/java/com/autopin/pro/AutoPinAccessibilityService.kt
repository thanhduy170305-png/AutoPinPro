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
import kotlin.random.Random

class AutoPinAccessibilityService : AccessibilityService() {

    companion object {
        var instance: AutoPinAccessibilityService? = null
    }

    private val handler = Handler(Looper.getMainLooper())
    private var activeTask: Runnable? = null
    private var countdownTask: Runnable? = null

    @Volatile private var isBusyAction: Boolean = false
    @Volatile private var lastPinTimestampMs: Long = 0L

    private val commentRequestQueue = ArrayDeque<Int>()
    private val handledComments = LinkedHashMap<String, Long>()
    private val recentCommentPinTime = HashMap<Int, Long>()

    private val pinKeywordsShopee = listOf("hiển thị", "ghim", "hiện", "show", "pin")
    private val pinKeywordsTikTok = listOf("ghim", "pin", "hiển thị", "show")
    private val alreadyPinnedKeywords = listOf(
        "đang hiển thị", "đang ghim", "đã ghim", "pinned", "bỏ ghim", "hủy ghim", "huỷ ghim", "dừng"
    )

    private val hardBlockKeywords = listOf(
        "kết thúc", "xác nhận", "thoát", "dịch vụ hiển thị", "đang chạy dịch vụ",
        "bỏ ghim", "hủy ghim", "huỷ ghim", "đang ghim", "đang hiển thị",
        "đã ghim", "ẩn", "dừng", "unpin", "pinned", "hide", "remove", "xóa", "xoá", "đấu giá"
    )

    private val voucherEntryKeywords = listOf(
        "30s voucher", "voucher", "mã giảm giá", "phiếu giảm giá", "coupon", "ưu đãi"
    )
    private val voucherActionKeywords = listOf(
        "hiển thị", "hiển thị 30s", "phát", "tung", "bắt đầu", "ghim", "pin", "show"
    )

    private val blockedCommentSubstrings = listOf(
        "miễn phí vận chuyển", "mien phi van chuyen", "cho đơn từ", "cho don tu",
        "khám phá shopee", "kham pha shopee", "30s voucher", "dịch vụ hiển thị",
        "top nhà sáng tạo", "đã vào phòng", "vừa vào", "đã thích", "đã chia sẻ",
        "đã theo dõi", "vừa mua", "đang mua", "kết thúc livestream", "free ship",
        "freeship", "ổn định", "dữ liệu", "thay đổi", "bình luận", "đấu giá",
        "xem thêm", "chỉnh sửa", "thêm sản phẩm", "đang hiển thị", "sản phẩm (",
        "theo dõi", "chia sẻ", "đã đặt", "vừa đặt", "đã thêm vào giỏ"
    )

    private val cartTotalRegex = Regex("""sản\s*phẩm\s*\((\d{1,3})\)""", RegexOption.IGNORE_CASE)

    // Bộ lọc thông minh cho chế độ tự động bắt mọi số trong bình luận
    private val timestampRegex = Regex("""\b\d{1,2}:\d{2}(?::\d{2})?\b""")
    private val priceRegex = Regex("""\b\d{1,3}(?:[.,]\d{3})+\s*(?:đ|d|vnđ|vnd)?\b""", RegexOption.IGNORE_CASE)
    private val numWithUnitRegex = Regex(
        """(?<![\p{L}\p{N}_])\d+(?:[.,]\d+)?\s*(?:k|đ|d|vnđ|vnd|nghìn|nghin|ngàn|ngan|tr|triệu|trieu|s|giây|giay|phút|phut|p|h|giờ|gio|ml|l|lít|lit|g|gr|gam|kg|ký|ky|cân|can|lạng|lang|cm|mm|m2|%|chai|hũ|hu|lọ|lo|hộp|hop|túi|tui|gói|goi|bịch|bich|thùng|thung|lon|cái|cai|chiếc|chiec|bộ|bo|tuổi|tuoi|tháng|thang|ngày|ngay|năm|nam|hôm|hom|đơn|don|người|nguoi|lần|lan)(?=$|[\s,.;:!?()\[\]/])""",
        RegexOption.IGNORE_CASE
    )
    private val anyValidProductNumRegex = Regex(
        """(?:^|[\s,.;:!?()\[\]/\-+])(?:(?:mã\s*số|ma\s*so|mã\s*sp|ma\s*sp|mã|ma|ms|số|so|sp|m|#)\s*[:#.\-]?\s*)?(\d{1,3})(?=$|[\s,.;:!?()\[\]/\-+])""",
        RegexOption.IGNORE_CASE
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Quét theo chu kỳ trong bộ đếm để tiết kiệm pin và giữ livestream mượt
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
        isBusyAction = false
        lastPinTimestampMs = 0L
        commentRequestQueue.clear()
        handledComments.clear()
        recentCommentPinTime.clear()
        PinConfig.updateStatus("Đang khởi động...")
        postTask(700L) {
            // Quét ngay bình luận đang có sẵn trên màn hình Live trước khi chạy vòng tự động
            if (PinConfig.enableCommentScan) {
                scanLiveCommentsIntoQueue()
            }
            runOneCycle()
        }
    }

    fun stopLoop() {
        activeTask?.let { handler.removeCallbacks(it) }
        countdownTask?.let { handler.removeCallbacks(it) }
        activeTask = null
        countdownTask = null
        isBusyAction = false
    }

    fun triggerVoucherPinNow() {
        if (isBusyAction) return
        isBusyAction = true
        PinConfig.updateStatus("Đang mở 30s Voucher...")
        handler.post {
            executeVoucherPin { success, reason ->
                isBusyAction = false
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

    private fun startCountdownAndWatchComments(prefix: String, seconds: Int) {
        countdownTask?.let { handler.removeCallbacks(it) }
        var remain = seconds
        val tick = object : Runnable {
            override fun run() {
                if (!PinConfig.isRunning || isBusyAction) return

                dismissEndLiveDialogIfPresent()

                if (PinConfig.enableCommentScan) {
                    scanLiveCommentsIntoQueue()
                    val now = System.currentTimeMillis()
                    if (commentRequestQueue.isNotEmpty() && now - lastPinTimestampMs >= 2500L) {
                        val reqProduct = commentRequestQueue.removeFirst()
                        countdownTask = null
                        runPriorityCommentPin(reqProduct)
                        return
                    }
                }

                if (remain <= 0) {
                    countdownTask = null
                    runOneCycle()
                    return
                }

                val statusPrefix = if (PinConfig.enableCommentScan && remain <= seconds - 2) {
                    "Xem BL"
                } else {
                    prefix
                }
                PinConfig.updateStatus("$statusPrefix • ${remain}s (Tổng: ${PinConfig.totalPinned})")
                remain--
                handler.postDelayed(this, 1000L)
            }
        }
        countdownTask = tick
        handler.post(tick)
    }

    private fun runPriorityCommentPin(requestedProduct: Int) {
        if (!PinConfig.isRunning || isBusyAction) return
        isBusyAction = true
        PinConfig.updateStatus("Khách hỏi #$requestedProduct → Mở giỏ...")

        ensureCartOpenAndPin(requestedProduct) { success, note ->
            lastPinTimestampMs = System.currentTimeMillis()
            if (success) {
                PinConfig.totalPinned++
                recentCommentPinTime[requestedProduct] = lastPinTimestampMs
            }
            val resultLabel = if (success) "Khách #$requestedProduct $note" else note
            finishCycleAndMaybeCloseCart(resultLabel)
        }
    }

    private fun runOneCycle() {
        if (!PinConfig.isRunning || isBusyAction) return

        if (dismissEndLiveDialogIfPresent()) {
            postTask(900L) { runOneCycle() }
            return
        }

        if (PinConfig.enableCommentScan) {
            scanLiveCommentsIntoQueue()
            if (commentRequestQueue.isNotEmpty()) {
                val req = commentRequestQueue.removeFirst()
                runPriorityCommentPin(req)
                return
            }
        }

        if (PinConfig.enableVoucher && PinConfig.pinnedSinceVoucher >= PinConfig.voucherEveryN) {
            PinConfig.pinnedSinceVoucher = 0
            isBusyAction = true
            PinConfig.updateStatus("Đến lượt tung Mã giảm giá...")
            executeVoucherPin { success, reason ->
                isBusyAction = false
                lastPinTimestampMs = System.currentTimeMillis()
                val waitSec = PinConfig.nextDelaySeconds()
                val label = if (success) "Mã GG ✓" else reason
                startCountdownAndWatchComments(label, waitSec)
            }
            return
        }

        val targetIndex = PinConfig.nextTargetProduct()
        isBusyAction = true
        PinConfig.updateStatus("Đang ghim SP #$targetIndex...")
        ensureCartOpenAndPin(targetIndex) { success, note ->
            lastPinTimestampMs = System.currentTimeMillis()
            if (success) {
                PinConfig.totalPinned++
                PinConfig.pinnedSinceVoucher++
            }
            val resultLabel = if (success) "SP #$targetIndex $note" else note
            finishCycleAndMaybeCloseCart(resultLabel)
        }
    }

    private fun finishCycleAndMaybeCloseCart(resultLabel: String) {
        val waitSec = PinConfig.nextDelaySeconds()
        if (PinConfig.autoCloseCart || PinConfig.enableCommentScan) {
            PinConfig.updateStatus("$resultLabel • Đóng giỏ...")
            postTask(650L) {
                closeCartSheetSafely {
                    isBusyAction = false
                    startCountdownAndWatchComments(resultLabel, waitSec)
                }
            }
        } else {
            isBusyAction = false
            startCountdownAndWatchComments(resultLabel, waitSec)
        }
    }

    /**
     * Quét bình luận đang hiển thị trên màn hình Live (từ mới nhất ở dưới lên trên)
     * và tự động bắt mọi con số mã SP khách hỏi.
     */
    private fun scanLiveCommentsIntoQueue() {
        val nodes = collectVisibleTargetNodes()
        if (nodes.isEmpty() || isProductSheetOpen(nodes)) return

        val metrics = resources.displayMetrics
        val w = metrics.widthPixels
        val h = metrics.heightPixels
        val now = System.currentTimeMillis()
        val maxProduct = PinConfig.maxAllowedCommentProduct()

        if (handledComments.size > 150) {
            val iter = handledComments.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                if (now - entry.value > 180_000L) iter.remove()
            }
        }

        // Sắp xếp từ bình luận dưới cùng (mới nhất) lên trên
        val commentCandidates = nodes
            .mapNotNull { node ->
                val raw = node.text?.toString()?.trim()
                if (raw.isNullOrEmpty() || raw.length > 160) return@mapNotNull null
                val rect = Rect().apply { node.getBoundsInScreen(this) }
                // Vùng bình luận nằm giữa thẻ SP ghim (40%) và thanh công cụ dưới (84%)
                if (rect.top < h * 0.40 || rect.bottom > h * 0.84) return@mapNotNull null
                if (rect.left > w * 0.80) return@mapNotNull null
                if (PinConfig.panelBounds.contains(rect.centerX(), rect.centerY())) return@mapNotNull null
                Pair(rect.bottom, raw)
            }
            .sortedByDescending { it.first }

        for ((_, raw) in commentCandidates) {
            val normalizedKey = raw.lowercase().replace(Regex("""\s+"""), " ")
            val prevSeen = handledComments[normalizedKey]
            if (prevSeen != null && now - prevSeen < 180_000L) continue

            val numbers = extractNumbersFromComment(raw, maxProduct)
            if (numbers.isEmpty()) continue

            handledComments[normalizedKey] = now

            for (productNum in numbers) {
                val lastPinnedThis = recentCommentPinTime[productNum] ?: 0L
                if (now - lastPinnedThis < 16_000L) continue
                if (!commentRequestQueue.contains(productNum)) {
                    commentRequestQueue.addLast(productNum)
                }
            }
        }
    }

    /**
     * Tự động bắt mọi số hợp lệ trong câu bình luận (bất kể khách dùng từ ngữ gì),
     * đồng thời loại bỏ tên tài khoản, giá tiền, dung tích, thời gian và đơn vị số lượng.
     */
    private fun extractNumbersFromComment(rawText: String, maxProduct: Int): List<Int> {
        val t = rawText.trim().lowercase()
        if (t.isEmpty() || t.length > 160) return emptyList()
        if (blockedCommentSubstrings.any { bad -> t.contains(bad) }) return emptyList()

        val msg = if (t.contains(":")) {
            if (timestampRegex.matches(t)) return emptyList()
            t.substringAfter(":").trim()
        } else {
            t
        }
        if (msg.isEmpty()) return emptyList()

        val cleaned = numWithUnitRegex.replace(
            priceRegex.replace(
                timestampRegex.replace(msg, " "),
                " "
            ),
            " "
        )

        val results = mutableListOf<Int>()
        for (m in anyValidProductNumRegex.findAll(cleaned)) {
            val num = m.groupValues[1].toIntOrNull() ?: continue
            if (num in 1..maxProduct && !results.contains(num)) {
                results.add(num)
                if (results.size >= 2) break
            }
        }
        return results
    }

    private fun closeCartSheetSafely(onClosed: () -> Unit) {
        val nodes = collectVisibleTargetNodes()
        if (!isProductSheetOpen(nodes)) {
            onClosed()
            return
        }

        val sheetTopY = detectSheetTopY(nodes)
        tapSafeDismissScrim(sheetTopY)

        postTask(750L) {
            val afterNodes = collectVisibleTargetNodes()
            if (!isProductSheetOpen(afterNodes)) {
                onClosed()
                return@postTask
            }

            swipeDownToDismissSheet(detectSheetTopY(afterNodes))
            postTask(750L) {
                dismissEndLiveDialogIfPresent()
                onClosed()
            }
        }
    }

    private fun detectSheetTopY(nodes: List<AccessibilityNodeInfo>): Float {
        val h = resources.displayMetrics.heightPixels.toFloat()
        val headerNode = nodes.firstOrNull { node ->
            val t = nodeText(node)
            val r = Rect().apply { node.getBoundsInScreen(this) }
            r.top > h * 0.18f && r.top < h * 0.55f &&
                (cartTotalRegex.containsMatchIn(t) || t == "chỉnh sửa" || t.contains("thêm sản phẩm"))
        }
        if (headerNode != null) {
            val r = Rect().apply { headerNode.getBoundsInScreen(this) }
            return r.top.toFloat()
        }
        return h * 0.27f
    }

    private fun tapSafeDismissScrim(sheetTopY: Float) {
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels.toFloat()
        val h = metrics.heightPixels.toFloat()
        val density = metrics.density

        val targetY = (sheetTopY - 34f * density).coerceIn(h * 0.17f, h * 0.24f)
        val candidateXs = listOf(w * 0.86f, w * 0.12f, w * 0.50f, w * 0.72f, w * 0.28f)
        val panel = PinConfig.panelBounds

        val chosenX = candidateXs.firstOrNull { cx ->
            !panel.contains(cx.toInt(), targetY.toInt()) && !isInEndLiveDangerZone(cx, targetY)
        } ?: (w * 0.12f)

        dispatchHumanTap(chosenX, targetY)
    }

    private fun swipeDownToDismissSheet(sheetTopY: Float) {
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels.toFloat()
        val h = metrics.heightPixels.toFloat()

        val startY = (sheetTopY + 18f * metrics.density).coerceIn(h * 0.25f, h * 0.45f)
        val endY = h * 0.86f
        val panel = PinConfig.panelBounds
        val candidateXs = listOf(w * 0.50f, w * 0.25f, w * 0.75f)
        val startX = candidateXs.firstOrNull { cx ->
            !panel.contains(cx.toInt(), startY.toInt())
        } ?: (w * 0.50f)

        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(startX + Random.nextInt(-10, 11), endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, Random.nextLong(260, 360)))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun ensureCartOpenAndPin(
        targetIndex: Int,
        onComplete: (Boolean, String) -> Unit
    ) {
        if (!PinConfig.isRunning) return
        val nodes = collectVisibleTargetNodes()
        if (nodes.isEmpty()) {
            onComplete(false, "Chưa mở Shopee/TikTok")
            return
        }

        updateDetectedCartCount(nodes)

        if (isProductSheetOpen(nodes)) {
            PinConfig.updateStatus("Đang tìm SP #$targetIndex...")
            findAndPinInOpenCart(
                targetIndex = targetIndex,
                attemptsLeft = 8,
                lastVisibleSignature = "",
                onComplete = onComplete
            )
            return
        }

        PinConfig.updateStatus("Đang mở Giỏ hàng...")
        val opened = tapOpenCartButton(nodes)
        if (!opened) {
            onComplete(false, "Chưa thấy nút Giỏ hàng")
            return
        }

        postTask(1400L) {
            val afterNodes = collectVisibleTargetNodes()
            updateDetectedCartCount(afterNodes)
            if (isProductSheetOpen(afterNodes)) {
                PinConfig.updateStatus("Đang tìm SP #$targetIndex...")
                findAndPinInOpenCart(
                    targetIndex = targetIndex,
                    attemptsLeft = 8,
                    lastVisibleSignature = "",
                    onComplete = onComplete
                )
            } else {
                onComplete(false, "Chưa mở được Giỏ hàng")
            }
        }
    }

    private fun updateDetectedCartCount(nodes: List<AccessibilityNodeInfo>) {
        for (node in nodes) {
            val t = nodeText(node)
            val m = cartTotalRegex.find(t)
            if (m != null) {
                val count = m.groupValues[1].toIntOrNull()
                if (count != null && count in 1..500) {
                    PinConfig.detectedCartCount = count
                    return
                }
            }
        }
    }

    /**
     * Chỉ nhận biết giỏ hàng đang mở dựa trên các thành phần ĐANG HIỂN THỊ THẬT trên màn hình.
     */
    private fun isProductSheetOpen(nodes: List<AccessibilityNodeInfo>): Boolean {
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels
        val h = metrics.heightPixels

        val hasCartHeader = nodes.any { node ->
            val t = nodeText(node)
            val r = Rect().apply { node.getBoundsInScreen(this) }
            r.top > h * 0.18 && r.top < h * 0.55 &&
                (cartTotalRegex.containsMatchIn(t) || t == "+ thêm sản phẩm" || t == "chỉnh sửa")
        }
        if (hasCartHeader) return true

        val visibleRightSideAction = nodes.count { node ->
            val r = Rect().apply { node.getBoundsInScreen(this) }
            if (r.top < h * 0.24 || r.bottom > h * 0.93) return@count false
            if (r.centerX() < w * 0.55) return@count false
            isPinButton(node) || isStopOrUnpinButton(node)
        }
        return visibleRightSideAction >= 1
    }

    private fun tapOpenCartButton(nodes: List<AccessibilityNodeInfo>): Boolean {
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels
        val h = metrics.heightPixels

        if (PinConfig.platform == Platform.SHOPEE) {
            // Ưu tiên 1: Nút "Thay đổi" ngay dưới thẻ SP ghim góc trái trên
            val changeBtn = nodes.firstOrNull { node ->
                val txt = nodeText(node)
                val r = Rect().apply { node.getBoundsInScreen(this) }
                txt == "thay đổi" && r.centerX() < w * 0.45 && r.top > h * 0.14 && r.bottom < h * 0.55
            }
            if (changeBtn != null) {
                return safeTapNode(changeBtn)
            }

            // Ưu tiên 2: Biểu tượng túi giỏ hàng cam góc dưới bên trái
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

            // Ưu tiên 3: Nếu đang đứng đúng màn hình Shopee Live (thấy Bình luận / 30s Voucher ở thanh dưới),
            // chạm trực tiếp vào vị trí túi cam góc dưới trái
            val onShopeeLiveScreen = nodes.any { node ->
                val r = Rect().apply { node.getBoundsInScreen(this) }
                val t = nodeText(node)
                r.centerY() > h * 0.80 && (t == "bình luận" || t.contains("voucher") || t == "xem thêm")
            }
            if (onShopeeLiveScreen) {
                dispatchHumanTap(w * 0.105f, h * 0.875f)
                return true
            }
        } else {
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
        lastVisibleSignature: String,
        onComplete: (Boolean, String) -> Unit
    ) {
        if (!PinConfig.isRunning) return
        if (dismissEndLiveDialogIfPresent()) {
            onComplete(false, "Đã huỷ popup thoát")
            return
        }

        val allNodes = collectVisibleTargetNodes()
        // Chặn tuyệt đối không vuốt linh tinh nếu giỏ hàng đã bị đóng
        if (!isProductSheetOpen(allNodes)) {
            onComplete(false, "Giỏ hàng đã đóng")
            return
        }

        updateDetectedCartCount(allNodes)
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels
        val h = metrics.heightPixels

        // 1. Tìm đúng thẻ số thứ tự nằm ở cột ảnh sản phẩm bên trái
        val indexNode = allNodes.firstOrNull { node ->
            val r = Rect().apply { node.getBoundsInScreen(this) }
            r.centerX() < w * 0.38 &&
                r.top > h * 0.25 &&
                r.bottom < h * 0.93 &&
                isExactProductIndex(nodeText(node), targetIndex)
        }

        if (indexNode != null) {
            val pinBtn = findPinButtonForCard(indexNode, allNodes)
            if (pinBtn != null) {
                if (safeTapNode(pinBtn)) {
                    onComplete(true, "OK ✓")
                    return
                }
            }

            val alreadyPinned = findAlreadyPinnedForCard(indexNode, allNodes)
            if (alreadyPinned != null) {
                onComplete(true, "đang ghim")
                return
            }

            // Nếu số SP đã hiện ở sát mép dưới màn hình nhưng nút "Hiển thị" bị khuất phía dưới -> nhích nhẹ lên 1 chút
            val idxRect = Rect().apply { indexNode.getBoundsInScreen(this) }
            if (idxRect.top > h * 0.72 && attemptsLeft > 1) {
                swipeCartListGentle(scrollDown = true, smallStep = true)
                postTask(850L) {
                    findAndPinInOpenCart(targetIndex, attemptsLeft - 1, "", onComplete)
                }
                return
            }
        }

        // 2. Lấy danh sách số SP đang hiển thị ở cột trái để cuộn đúng hướng
        val visibleIndices = allNodes.mapNotNull { node ->
            val r = Rect().apply { node.getBoundsInScreen(this) }
            if (r.centerX() < w * 0.38 && r.top > h * 0.25 && r.bottom < h * 0.93) {
                parseProductIndex(nodeText(node))
            } else {
                null
            }
        }.distinct().sorted()

        val currentSignature = visibleIndices.joinToString(",")

        // Nếu đã cuộn chạm đỉnh/đáy (danh sách không đổi sau lần vuốt) hoặc hết lượt -> dừng ngay, không vuốt linh tinh
        if (attemptsLeft <= 1 || (lastVisibleSignature.isNotEmpty() && currentSignature == lastVisibleSignature)) {
            if (visibleIndices.isEmpty()) {
                val visiblePins = allNodes
                    .filter { node ->
                        val r = Rect().apply { node.getBoundsInScreen(this) }
                        r.centerX() > w * 0.55 && r.top > h * 0.25 && r.bottom < h * 0.92 && isPinButton(node)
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
            }
            onComplete(false, "Không thấy SP #$targetIndex")
            return
        }

        val scrollDown = if (visibleIndices.isNotEmpty()) {
            val maxVisible = visibleIndices.last()
            val minVisible = visibleIndices.first()
            when {
                targetIndex > maxVisible -> true
                targetIndex < minVisible -> false
                else -> true
            }
        } else {
            true
        }

        swipeCartListGentle(scrollDown = scrollDown, smallStep = false)
        postTask(900L) {
            findAndPinInOpenCart(targetIndex, attemptsLeft - 1, currentSignature, onComplete)
        }
    }

    /**
     * Tìm chính xác nút "Hiển thị"/"Ghim" thuộc ĐÚNG dòng sản phẩm của indexNode
     * (không bao giờ bấm nhầm nút của sản phẩm phía trên).
     */
    private fun findPinButtonForCard(
        indexNode: AccessibilityNodeInfo,
        allNodes: List<AccessibilityNodeInfo>
    ): AccessibilityNodeInfo? {
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels
        val h = metrics.heightPixels
        val density = metrics.density

        // Cách 1: Tìm trong đúng khung dòng (row container) chứa indexNode
        val rowContainer = findProductRowContainer(indexNode)
        if (rowContainer != null) {
            val rowNodes = collectSubtreeVisibleNodes(rowContainer)
            val rowPin = rowNodes.firstOrNull { node ->
                val r = Rect().apply { node.getBoundsInScreen(this) }
                r.centerX() > w * 0.50 && r.bottom < h * 0.94 && isPinButton(node)
            }
            if (rowPin != null) return rowPin
        }

        // Cách 2: Đối chiếu tọa độ có hướng (nút Hiển thị luôn nằm ngang hoặc thấp hơn số SP của chính thẻ đó)
        val idxRect = Rect().apply { indexNode.getBoundsInScreen(this) }
        val minY = idxRect.top - (10f * density).toInt()
        val maxY = idxRect.top + (165f * density).toInt()

        return allNodes
            .filter { node ->
                val r = Rect().apply { node.getBoundsInScreen(this) }
                r.centerX() > w * 0.52 &&
                    r.top > h * 0.24 &&
                    r.bottom < h * 0.94 &&
                    r.centerY() in minY..maxY &&
                    isPinButton(node)
            }
            .minByOrNull { btn ->
                val r = Rect().apply { btn.getBoundsInScreen(this) }
                r.centerY() - idxRect.top
            }
    }

    private fun findAlreadyPinnedForCard(
        indexNode: AccessibilityNodeInfo,
        allNodes: List<AccessibilityNodeInfo>
    ): AccessibilityNodeInfo? {
        val metrics = resources.displayMetrics
        val h = metrics.heightPixels
        val density = metrics.density

        val rowContainer = findProductRowContainer(indexNode)
        if (rowContainer != null) {
            val rowNodes = collectSubtreeVisibleNodes(rowContainer)
            val badge = rowNodes.firstOrNull { isAlreadyPinnedBadge(it) }
            if (badge != null) return badge
        }

        val idxRect = Rect().apply { indexNode.getBoundsInScreen(this) }
        val minY = idxRect.top - (10f * density).toInt()
        val maxY = idxRect.top + (165f * density).toInt()

        return allNodes
            .filter { node ->
                val r = Rect().apply { node.getBoundsInScreen(this) }
                r.top > h * 0.24 &&
                    r.bottom < h * 0.94 &&
                    r.centerY() in minY..maxY &&
                    isAlreadyPinnedBadge(node)
            }
            .minByOrNull { btn ->
                val r = Rect().apply { btn.getBoundsInScreen(this) }
                r.centerY() - idxRect.top
            }
    }

    private fun findProductRowContainer(indexNode: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val w = resources.displayMetrics.widthPixels
        val density = resources.displayMetrics.density
        val minRowH = (55f * density).toInt()
        val maxRowH = (220f * density).toInt()

        var cur = indexNode.parent
        var depth = 0
        while (cur != null && depth < 6) {
            val r = Rect().apply { cur.getBoundsInScreen(this) }
            if (r.width() >= (w * 0.72f).toInt() && r.height() in minRowH..maxRowH) {
                return cur
            }
            cur = cur.parent
            depth++
        }
        return null
    }

    private fun collectSubtreeVisibleNodes(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val list = mutableListOf<AccessibilityNodeInfo>()
        fun traverse(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 14) return
            if (isVisibleOnScreen(node)) {
                list.add(node)
            }
            for (i in 0 until node.childCount) {
                traverse(node.getChild(i), depth + 1)
            }
        }
        traverse(root, 0)
        return list
    }

    private fun executeVoucherPin(onDone: (Boolean, String) -> Unit) {
        if (dismissEndLiveDialogIfPresent()) {
            onDone(false, "Đã huỷ popup thoát")
            return
        }

        val nodes = collectVisibleTargetNodes()
        if (nodes.isEmpty()) {
            onDone(false, "Chưa mở app Live")
            return
        }

        val entryNow = findVoucherEntryButton(nodes)
        if (entryNow == null && isProductSheetOpen(nodes)) {
            PinConfig.updateStatus("Đóng giỏ để mở Mã GG...")
            closeCartSheetSafely {
                val refreshed = collectVisibleTargetNodes()
                val entryAfter = findVoucherEntryButton(refreshed)
                if (entryAfter != null) {
                    openVoucherAndTapAction(entryAfter, onDone)
                } else {
                    onDone(false, "Không thấy 30s Voucher")
                }
            }
            return
        }

        if (entryNow != null) {
            openVoucherAndTapAction(entryNow, onDone)
        } else {
            onDone(false, "Không thấy 30s Voucher")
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

            val popupNodes = collectVisibleTargetNodes()
            val h = resources.displayMetrics.heightPixels

            val actionBtn = popupNodes.firstOrNull { node ->
                val r = Rect().apply { node.getBoundsInScreen(this) }
                if (r.top < h * 0.28 || r.bottom > h * 0.90) return@firstOrNull false
                val t = nodeText(node)
                if (t.isEmpty() || t.length > 20) return@firstOrNull false
                if (hardBlockKeywords.any { bad -> t.contains(bad) }) return@firstOrNull false
                voucherActionKeywords.any { kw -> t == kw || t.startsWith(kw) }
            }

            val pinned = actionBtn != null && safeTapNode(actionBtn)
            handler.postDelayed({
                tapSafeDismissScrim(h * 0.30f)
                handler.postDelayed({
                    dismissEndLiveDialogIfPresent()
                    if (pinned) onDone(true, "Mã GG ✓") else onDone(false, "Mã đang chạy / hết mã")
                }, 600L)
            }, 700L)
        }, 1400L)
    }

    private fun findVoucherEntryButton(nodes: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        val h = resources.displayMetrics.heightPixels
        return nodes.firstOrNull { node ->
            val r = Rect().apply { node.getBoundsInScreen(this) }
            if (r.top < h * 0.25 || r.bottom > h * 0.97) return@firstOrNull false
            val combined = "${nodeText(node)} ${nodeDesc(node)}".trim()
            if (combined.isEmpty() || combined.length > 30) return@firstOrNull false
            if (hardBlockKeywords.any { bad -> combined.contains(bad) }) return@firstOrNull false
            voucherEntryKeywords.any { kw -> combined.contains(kw) }
        }
    }

    private fun dismissEndLiveDialogIfPresent(): Boolean {
        val nodes = collectVisibleTargetNodes()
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

        if (isInEndLiveDangerZone(cx, cy)) return false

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

    private fun swipeCartListGentle(scrollDown: Boolean, smallStep: Boolean) {
        val metrics = resources.displayMetrics
        val startX = metrics.widthPixels * 0.50f + Random.nextInt(-25, 26)
        val endX = startX + Random.nextInt(-12, 13)
        val startY: Float
        val endY: Float
        if (smallStep) {
            startY = metrics.heightPixels * 0.72f
            endY = metrics.heightPixels * 0.56f
        } else if (scrollDown) {
            startY = metrics.heightPixels * 0.75f
            endY = metrics.heightPixels * 0.52f
        } else {
            startY = metrics.heightPixels * 0.48f
            endY = metrics.heightPixels * 0.72f
        }

        val path = Path().apply {
            moveTo(startX, startY)
            quadTo(
                (startX + endX) / 2f + Random.nextInt(-8, 9),
                (startY + endY) / 2f,
                endX,
                endY
            )
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, Random.nextLong(300, 420)))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun isVisibleOnScreen(node: AccessibilityNodeInfo): Boolean {
        if (!node.isVisibleToUser) return false
        val r = Rect()
        node.getBoundsInScreen(r)
        val metrics = resources.displayMetrics
        return r.width() > 2 && r.height() > 2 &&
            r.right > 0 && r.left < metrics.widthPixels &&
            r.bottom > 0 && r.top < metrics.heightPixels
    }

    private fun collectVisibleTargetNodes(): List<AccessibilityNodeInfo> {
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
            if (isVisibleOnScreen(node)) {
                list.add(node)
            }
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

    private fun isStopOrUnpinButton(node: AccessibilityNodeInfo): Boolean {
        val t = nodeText(node)
        return t == "dừng" || t == "bỏ ghim" || t == "unpin" || t == "hủy ghim" || t == "huỷ ghim"
    }

    private fun isAlreadyPinnedBadge(node: AccessibilityNodeInfo): Boolean {
        val t = nodeText(node)
        if (t.isEmpty() || t.length > 20) return false
        return alreadyPinnedKeywords.any { kw -> t == kw || t.contains(kw) }
    }
}
