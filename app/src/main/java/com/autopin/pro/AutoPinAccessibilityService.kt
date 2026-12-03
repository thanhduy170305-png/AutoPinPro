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

    @Volatile private var isBusyAction: Boolean = false
    @Volatile private var lastPinTimestampMs: Long = 0L

    // Hàng đợi ưu tiên sản phẩm do khách hỏi trong bình luận
    private val commentRequestQueue = ArrayDeque<Int>()
    private val handledComments = LinkedHashMap<String, Long>()
    private val recentCommentPinTime = HashMap<Int, Long>()

    private val pinKeywordsShopee = listOf("hiển thị", "ghim", "hiện", "show", "pin")
    private val pinKeywordsTikTok = listOf("ghim", "pin", "hiển thị", "show")
    private val alreadyPinnedKeywords = listOf(
        "đang hiển thị", "đang ghim", "đã ghim", "pinned", "bỏ ghim", "hủy ghim", "huỷ ghim"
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
        "xem thêm", "chỉnh sửa", "thêm sản phẩm", "đang hiển thị"
    )

    private val cartTotalRegex = Regex("""sản\s*phẩm\s*\((\d{1,3})\)""", RegexOption.IGNORE_CASE)

    private val keywordProductRegex = Regex(
        """(?:^|[\s,.;:!?()\[\]/-])(?:mã\s*số|ma\s*so|mã\s*sp|ma\s*sp|mã|ma|ms|số|so|sp|sản\s*phẩm|san\s*pham|ghim\s*mã|ghim\s*số|ghim|lên\s*mã|len\s*ma|lên\s*số|len\s*so|lên|len|xem\s*mã|xem\s*số|xem|giỏ|gio|link|m|#)\s*[:#.\-]?\s*(\d{1,3})(?=$|[\s,.;:!?()\[\]/])""",
        RegexOption.IGNORE_CASE
    )
    private val unitAfterNumRegex = Regex(
        """^\d{1,3}\s*(?:k|đ|d|vnđ|vnd|s|giây|phút|p|h|giờ|ml|l|lít|g|gr|kg|cm|mm|%|cái|chai|hũ|hộp|túi|set|combo)(?=$|[\s,.;:!?])""",
        RegexOption.IGNORE_CASE
    )
    private val tailUnitRegex = Regex("""^(?:k|đ|d|vnđ|vnd|s|ml|l|g|gr|kg|cm|mm|%)""", RegexOption.IGNORE_CASE)
    private val priceRegex = Regex("""\d+[.,]\d{3}""")
    private val standaloneNumRegex = Regex("""^#?\s*(\d{1,3})\s*[?!.]*$""")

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
        commentRequestQueue.clear()
        handledComments.clear()
        recentCommentPinTime.clear()
        PinConfig.updateStatus("Đang khởi động...")
        postTask(800L) { runOneCycle() }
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
                    if (commentRequestQueue.isNotEmpty() && now - lastPinTimestampMs >= 3000L) {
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
        PinConfig.updateStatus("Khách hỏi SP #$requestedProduct → Mở giỏ...")

        ensureCartOpenAndPin(requestedProduct) { success, note ->
            lastPinTimestampMs = System.currentTimeMillis()
            if (success) {
                PinConfig.totalPinned++
                recentCommentPinTime[requestedProduct] = lastPinTimestampMs
            }

            val resultLabel = if (success) {
                "Khách #$requestedProduct $note"
            } else {
                "Không thấy #$requestedProduct"
            }

            finishCycleAndMaybeCloseCart(resultLabel)
        }
    }

    private fun runOneCycle() {
        if (!PinConfig.isRunning || isBusyAction) return

        if (dismissEndLiveDialogIfPresent()) {
            postTask(900L) { runOneCycle() }
            return
        }

        if (PinConfig.enableCommentScan && commentRequestQueue.isNotEmpty()) {
            val req = commentRequestQueue.removeFirst()
            runPriorityCommentPin(req)
            return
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
            PinConfig.updateStatus("$resultLabel • Đang đóng giỏ...")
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

    private fun scanLiveCommentsIntoQueue() {
        val nodes = collectTargetAppNodes()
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

        for (node in nodes) {
            val raw = node.text?.toString()?.trim() ?: continue
            if (raw.isEmpty() || raw.length > 160) continue

            val rect = Rect().apply { node.getBoundsInScreen(this) }
            if (rect.top < h * 0.38 || rect.bottom > h * 0.86) continue
            if (rect.left > w * 0.80) continue
            if (PinConfig.panelBounds.contains(rect.centerX(), rect.centerY())) continue

            val normalizedKey = raw.lowercase().replace(Regex("""\s+"""), " ")
            val prevSeen = handledComments[normalizedKey]
            if (prevSeen != null && now - prevSeen < 180_000L) continue

            val productNum = extractRequestedProductNumber(raw, maxProduct) ?: continue
            handledComments[normalizedKey] = now

            val lastPinnedThis = recentCommentPinTime[productNum] ?: 0L
            if (now - lastPinnedThis < 18_000L) continue

            if (!commentRequestQueue.contains(productNum)) {
                commentRequestQueue.addLast(productNum)
            }
        }
    }

    private fun extractRequestedProductNumber(rawText: String, maxProduct: Int): Int? {
        val t = rawText.trim().lowercase()
        if (t.isEmpty() || t.length > 160) return null
        if (blockedCommentSubstrings.any { bad -> t.contains(bad) }) return null

        val msg = if (t.contains(":")) {
            t.substringAfter(":").trim()
        } else {
            t
        }
        if (msg.isEmpty()) return null

        val kwMatch = keywordProductRegex.find(msg)
        if (priceRegex.containsMatchIn(msg) && kwMatch == null) return null
        if (unitAfterNumRegex.containsMatchIn(msg)) return null

        if (kwMatch != null) {
            val numGroup = kwMatch.groups[1] ?: return null
            val num = numGroup.value.toIntOrNull() ?: return null
            val tail = msg.substring(numGroup.range.last + 1)
            if (!tailUnitRegex.containsMatchIn(tail) && num in 1..maxProduct) {
                return num
            }
        }

        val standalone = standaloneNumRegex.matchEntire(msg)
        if (standalone != null) {
            val num = standalone.groupValues[1].toIntOrNull()
            if (num != null && num in 1..maxProduct) {
                return num
            }
        }

        return null
    }

    private fun closeCartSheetSafely(onClosed: () -> Unit) {
        val nodes = collectTargetAppNodes()
        if (!isProductSheetOpen(nodes)) {
            onClosed()
            return
        }

        val sheetTopY = detectSheetTopY(nodes)
        tapSafeDismissScrim(sheetTopY)

        postTask(750L) {
            val afterNodes = collectTargetAppNodes()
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
                (t.startsWith("sản phẩm") || t == "chỉnh sửa" || t.contains("thêm sản phẩm"))
        }
        if (headerNode != null) {
            val r = Rect().apply { headerNode.getBoundsInScreen(this) }
            return r.top.toFloat()
        }
        return h * 0.28f
    }

    private fun tapSafeDismissScrim(sheetTopY: Float) {
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels.toFloat()
        val h = metrics.heightPixels.toFloat()
        val density = metrics.density

        val targetY = (sheetTopY - 38f * density).coerceIn(h * 0.17f, h * 0.24f)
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
            lineTo(startX + Random.nextInt(-12, 13), endY)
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
        val nodes = collectTargetAppNodes()
        if (nodes.isEmpty()) {
            onComplete(false, "Chưa mở Shopee/TikTok")
            return
        }

        updateDetectedCartCount(nodes)

        if (isProductSheetOpen(nodes)) {
            PinConfig.updateStatus("Đang tìm SP #$targetIndex...")
            findAndPinInOpenCart(targetIndex, attemptsLeft = 8, onComplete = onComplete)
            return
        }

        PinConfig.updateStatus("Đang mở Giỏ hàng...")
        val opened = tapOpenCartButton(nodes)
        if (!opened) {
            onComplete(false, "Hãy mở Giỏ hàng Live")
            return
        }

        postTask(1350L) {
            val afterNodes = collectTargetAppNodes()
            updateDetectedCartCount(afterNodes)
            if (isProductSheetOpen(afterNodes)) {
                PinConfig.updateStatus("Đang tìm SP #$targetIndex...")
                findAndPinInOpenCart(targetIndex, attemptsLeft = 8, onComplete = onComplete)
            } else {
                onComplete(false, "Không mở được Giỏ hàng")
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

    private fun isProductSheetOpen(nodes: List<AccessibilityNodeInfo>): Boolean {
        val h = resources.displayMetrics.heightPixels
        val hasCartHeader = nodes.any { node ->
            val t = nodeText(node)
            val r = Rect().apply { node.getBoundsInScreen(this) }
            r.top > h * 0.18 && r.top < h * 0.55 &&
                (cartTotalRegex.containsMatchIn(t) || t == "+ thêm sản phẩm")
        }
        if (hasCartHeader) return true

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
            val changeBtn = nodes.firstOrNull { node ->
                val txt = nodeText(node)
                val r = Rect().apply { node.getBoundsInScreen(this) }
                txt == "thay đổi" && r.centerX() < w * 0.45 && r.centerY() < h * 0.55
            }
            if (changeBtn != null) {
                return safeTapNode(changeBtn)
            }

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
        updateDetectedCartCount(allNodes)
        val h = resources.displayMetrics.heightPixels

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
            val alreadyPinned = findAlreadyPinnedNearNode(indexNode, allNodes)
            if (alreadyPinned != null) {
                onComplete(true, "đang ghim")
                return
            }
        }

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
            attemptsLeft > 4
        }

        swipeCartListHumanLike(scrollDown)
        postTask(900L) {
            findAndPinInOpenCart(targetIndex, attemptsLeft - 1, onComplete)
        }
    }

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

        val entryNow = findVoucherEntryButton(nodes)
        if (entryNow == null && isProductSheetOpen(nodes)) {
            PinConfig.updateStatus("Đóng giỏ để mở Mã GG...")
            closeCartSheetSafely {
                val refreshed = collectTargetAppNodes()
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

            val popupNodes = collectTargetAppNodes()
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
