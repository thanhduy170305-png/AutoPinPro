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

    private data class CartContext(
        val sheetRoot: AccessibilityNodeInfo,
        val listBounds: Rect,
        val sheetTopY: Float,
        val listNodes: List<AccessibilityNodeInfo>
    )

    private data class ProductRowInfo(
        val index: Int,
        val indexRect: Rect,
        val pinButton: AccessibilityNodeInfo?,
        val alreadyPinned: Boolean
    )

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
        "theo dõi", "chia sẻ", "đã đặt", "vừa đặt", "đã thêm vào giỏ",
        "chào mừng", "đến với livestream", "cảm ơn bạn"
    )

    private val cartTotalRegex = Regex("""sản\s*phẩm\s*\((\d{1,3})\)""", RegexOption.IGNORE_CASE)

    // Bộ lọc thông minh cho chế độ tự động bắt đúng số trong bình luận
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
        // Quét theo chu kỳ ổn định trong bộ đếm để tiết kiệm pin và giữ livestream mượt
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
        postTask(600L) {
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
                    // Nếu có khách hỏi mã mới và đã giữ SP trước ít nhất 4 giây -> ưu tiên ghim ngay
                    if (commentRequestQueue.isNotEmpty() && now - lastPinTimestampMs >= 4000L) {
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

                val queueHint = if (commentRequestQueue.isNotEmpty()) {
                    "Chờ #${commentRequestQueue.first()}"
                } else if (PinConfig.enableCommentScan && remain <= seconds - 2) {
                    "Xem BL"
                } else {
                    prefix
                }
                PinConfig.updateStatus("$queueHint • ${remain}s (Tổng: ${PinConfig.totalPinned})")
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
        PinConfig.updateStatus("BL bắt #$requestedProduct → Mở giỏ...")

        ensureCartOpenAndPin(requestedProduct) { success, note ->
            lastPinTimestampMs = System.currentTimeMillis()
            if (success) {
                PinConfig.totalPinned++
                recentCommentPinTime[requestedProduct] = lastPinTimestampMs
            }
            val resultLabel = if (success) "Khách #$requestedProduct $note" else note
            // Nếu vẫn còn khách khác chờ trong hàng đợi thì giữ SP này 6s rồi ghim tiếp mã sau
            val nextHoldSec = if (commentRequestQueue.isNotEmpty()) {
                minOf(PinConfig.intervalSec, 7).coerceAtLeast(5)
            } else {
                PinConfig.nextDelaySeconds()
            }
            finishCycleAndMaybeCloseCart(resultLabel, nextHoldSec)
        }
    }

    private fun runOneCycle() {
        if (!PinConfig.isRunning || isBusyAction) return

        if (dismissEndLiveDialogIfPresent()) {
            postTask(PinConfig.seededStepDelayMs(0.8f)) { runOneCycle() }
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
        PinConfig.updateStatus("Ghim SP #$targetIndex...")
        ensureCartOpenAndPin(targetIndex) { success, note ->
            lastPinTimestampMs = System.currentTimeMillis()
            if (success) {
                PinConfig.totalPinned++
                PinConfig.pinnedSinceVoucher++
            }
            val resultLabel = if (success) "SP #$targetIndex $note" else note
            finishCycleAndMaybeCloseCart(resultLabel, PinConfig.nextDelaySeconds())
        }
    }

    private fun finishCycleAndMaybeCloseCart(resultLabel: String, waitSec: Int) {
        if (PinConfig.autoCloseCart || PinConfig.enableCommentScan) {
            PinConfig.updateStatus("$resultLabel • Đóng giỏ...")
            postTask(PinConfig.seededStepDelayMs(0.65f)) {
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
     * Quét bình luận đang hiển thị trên màn hình Live (chỉ khi giỏ hàng đã đóng).
     */
    private fun scanLiveCommentsIntoQueue() {
        if (findOpenCartContext() != null) return
        val topNodes = collectTopmostWindowNodes()
        if (topNodes.isEmpty()) return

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
        val commentCandidates = topNodes
            .mapNotNull { node ->
                val raw = node.text?.toString()?.trim()
                if (raw.isNullOrEmpty() || raw.length > 160) return@mapNotNull null
                val rect = Rect().apply { node.getBoundsInScreen(this) }
                // Chỉ lấy dòng bình luận phía trên thanh công cụ dưới (84%) và dưới thẻ SP ghim (42%)
                if (rect.top < h * 0.42 || rect.bottom > h * 0.84) return@mapNotNull null
                if (rect.left > w * 0.78) return@mapNotNull null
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

    /**
     * TÁCH RIÊNG CỬA SỔ GIỎ HÀNG:
     * Chỉ lấy đúng cửa sổ (Window) chứa bảng Giỏ hàng đang mở và khoanh đúng vùng danh sách SP
     * bên dưới thanh tiêu đề "Sản Phẩm (N)", KHÔNG BAO GIỜ lẫn túi cam "10" hay bình luận phía sau.
     */
    private fun findOpenCartContext(): CartContext? {
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels
        val h = metrics.heightPixels
        val density = metrics.density

        val roots = getTargetAppWindowRootsTopFirst()
        for (root in roots) {
            val allInWin = collectVisibleSubtree(root)
            if (allInWin.isEmpty()) continue

            // 1. Tìm thanh tiêu đề giỏ hàng (Sản Phẩm (10), Chỉnh sửa, + Thêm Sản Phẩm)
            val headerNode = allInWin.firstOrNull { node ->
                val t = nodeText(node)
                val r = Rect().apply { node.getBoundsInScreen(this) }
                r.top > h * 0.16 && r.top < h * 0.56 &&
                    (cartTotalRegex.containsMatchIn(t) || t == "+ thêm sản phẩm" || t == "chỉnh sửa")
            }

            // 2. Hoặc đếm số nút Hiển thị / Dừng nằm gọn ở cột bên phải
            val rightButtons = allInWin.filter { node ->
                val r = Rect().apply { node.getBoundsInScreen(this) }
                r.centerX() > w * 0.58 &&
                    r.top > h * 0.24 &&
                    r.bottom < h * 0.94 &&
                    (isPinButton(node) || isStopOrUnpinButton(node))
            }

            if (headerNode == null && rightButtons.size < 2) {
                continue
            }

            // Cập nhật tổng số SP từ "Sản Phẩm (10)"
            updateDetectedCartCount(allInWin)

            val headerRect = headerNode?.let { Rect().apply { it.getBoundsInScreen(this) } }
            val sheetTopY = headerRect?.top?.toFloat() ?: (h * 0.27f)
            val minListTop = headerRect?.bottom ?: (h * 0.30f).toInt()

            // Tìm đúng RecyclerView / ScrollView của danh sách sản phẩm nằm dưới thanh tiêu đề
            val scrollableList = allInWin
                .filter { node ->
                    if (!node.isScrollable) return@filter false
                    val r = Rect().apply { node.getBoundsInScreen(this) }
                    r.width() >= (w * 0.80f).toInt() &&
                        r.height() >= (h * 0.30f).toInt() &&
                        r.top >= minListTop - (24f * density).toInt()
                }
                .maxByOrNull { node ->
                    val r = Rect().apply { node.getBoundsInScreen(this) }
                    r.width().toLong() * r.height().toLong()
                }

            val listBounds = if (scrollableList != null) {
                Rect().apply { scrollableList.getBoundsInScreen(this) }
            } else {
                Rect(0, minListTop, w, (h * 0.93f).toInt())
            }

            // Chỉ thu thập các node nằm BÊN TRONG đúng vùng danh sách SP
            val listNodes = if (scrollableList != null) {
                collectVisibleSubtree(scrollableList)
            } else {
                allInWin.filter { node ->
                    val r = Rect().apply { node.getBoundsInScreen(this) }
                    r.top >= listBounds.top - (8f * density).toInt() &&
                        r.bottom <= listBounds.bottom + (8f * density).toInt()
                }
            }

            return CartContext(
                sheetRoot = root,
                listBounds = listBounds,
                sheetTopY = sheetTopY,
                listNodes = listNodes
            )
        }
        return null
    }

    /**
     * Đọc danh sách các dòng sản phẩm đang hiển thị thật trong giỏ hàng.
     * Chỉ nhận thẻ số thứ tự nằm ở cột ảnh bên trái (width nhỏ, left < 26% màn hình).
     */
    private fun extractVisibleProductRows(cart: CartContext): List<ProductRowInfo> {
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels
        val density = metrics.density

        val maxBadgeW = (w * 0.16f).toInt()
        val maxBadgeH = (44f * density).toInt()

        val indexNodes = cart.listNodes.mapNotNull { node ->
            val r = Rect().apply { node.getBoundsInScreen(this) }
            if (r.left > w * 0.24 || r.centerX() > w * 0.28) return@mapNotNull null
            if (r.width() > maxBadgeW || r.height() > maxBadgeH) return@mapNotNull null
            if (r.top < cart.listBounds.top - (12f * density).toInt()) return@mapNotNull null
            if (r.bottom > cart.listBounds.bottom + (12f * density).toInt()) return@mapNotNull null

            val num = parseProductIndex(nodeText(node)) ?: return@mapNotNull null
            Pair(num, node)
        }

        // Loại trùng số thứ tự, giữ thứ tự từ trên xuống dưới
        val sortedUnique = indexNodes
            .sortedBy {
                val r = Rect()
                it.second.getBoundsInScreen(r)
                r.top
            }
            .distinctBy { it.first }

        val rows = mutableListOf<ProductRowInfo>()
        for (i in sortedUnique.indices) {
            val (num, idxNode) = sortedUnique[i]
            val idxRect = Rect().apply { idxNode.getBoundsInScreen(this) }
            val nextIdxTop = if (i + 1 < sortedUnique.size) {
                val nr = Rect()
                sortedUnique[i + 1].second.getBoundsInScreen(nr)
                nr.top
            } else {
                cart.listBounds.bottom + (40f * density).toInt()
            }

            val rowContainer = findProductRowContainer(idxNode)
            val candidateNodes = if (rowContainer != null) {
                collectVisibleSubtree(rowContainer)
            } else {
                cart.listNodes
            }

            val minY = idxRect.top - (8f * density).toInt()
            val maxY = minOf(nextIdxTop - (4f * density).toInt(), idxRect.top + (185f * density).toInt())

            val pinBtn = candidateNodes
                .filter { node ->
                    val r = Rect().apply { node.getBoundsInScreen(this) }
                    r.centerX() > w * 0.52 &&
                        r.top >= cart.listBounds.top &&
                        r.bottom <= cart.listBounds.bottom + (12f * density).toInt() &&
                        r.centerY() in minY..maxY &&
                        isPinButton(node)
                }
                .minByOrNull { btn ->
                    val r = Rect().apply { btn.getBoundsInScreen(this) }
                    r.centerY() - idxRect.top
                }

            val alreadyPinned = candidateNodes.any { node ->
                val r = Rect().apply { node.getBoundsInScreen(this) }
                r.centerY() in minY..maxY && isAlreadyPinnedBadge(node)
            }

            rows.add(
                ProductRowInfo(
                    index = num,
                    indexRect = idxRect,
                    pinButton = pinBtn,
                    alreadyPinned = alreadyPinned
                )
            )
        }
        return rows
    }

    private fun ensureCartOpenAndPin(
        targetIndex: Int,
        openRetryLeft: Int = 1,
        onComplete: (Boolean, String) -> Unit
    ) {
        if (!PinConfig.isRunning) return

        val openCart = findOpenCartContext()
        if (openCart != null) {
            findAndPinInOpenCart(
                targetIndex = targetIndex,
                attemptsLeft = 10,
                lastSignature = "",
                stuckCount = 0,
                onComplete = onComplete
            )
            return
        }

        val topNodes = collectTopmostWindowNodes()
        if (topNodes.isEmpty()) {
            onComplete(false, "Chưa mở Shopee/TikTok")
            return
        }

        PinConfig.updateStatus("Đang mở Giỏ hàng...")
        val opened = tapOpenCartButton(topNodes)
        if (!opened) {
            onComplete(false, "Chưa thấy nút Giỏ hàng")
            return
        }

        postTask(PinConfig.seededStepDelayMs(1.15f)) {
            if (findOpenCartContext() != null) {
                findAndPinInOpenCart(
                    targetIndex = targetIndex,
                    attemptsLeft = 10,
                    lastSignature = "",
                    stuckCount = 0,
                    onComplete = onComplete
                )
            } else if (openRetryLeft > 0) {
                ensureCartOpenAndPin(targetIndex, openRetryLeft - 1, onComplete)
            } else {
                onComplete(false, "Không mở được Giỏ hàng")
            }
        }
    }

    /**
     * Tìm kiếm có định hướng rõ ràng:
     * Đọc chính xác các số SP đang thấy (VD: 1-5), so sánh với số cần tìm để vuốt LÊN hoặc XUỐNG,
     * tuyệt đối không vuốt linh tinh.
     */
    private fun findAndPinInOpenCart(
        targetIndex: Int,
        attemptsLeft: Int,
        lastSignature: String,
        stuckCount: Int,
        onComplete: (Boolean, String) -> Unit
    ) {
        if (!PinConfig.isRunning) return
        if (dismissEndLiveDialogIfPresent()) {
            onComplete(false, "Đã huỷ popup thoát")
            return
        }

        val cart = findOpenCartContext()
        if (cart == null) {
            onComplete(false, "Giỏ hàng đã đóng")
            return
        }

        val rows = extractVisibleProductRows(cart)
        val visibleNums = rows.map { it.index }
        val rangeLabel = if (visibleNums.isNotEmpty()) {
            "${visibleNums.first()}-${visibleNums.last()}"
        } else {
            "?"
        }

        // 1. Đã thấy đúng sản phẩm cần tìm trên màn hình!
        val matchedRow = rows.firstOrNull { it.index == targetIndex }
        if (matchedRow != null) {
            if (matchedRow.pinButton != null) {
                PinConfig.updateStatus("Thấy #$targetIndex → Bấm ghim")
                if (safeTapNode(matchedRow.pinButton)) {
                    onComplete(true, "OK ✓")
                    return
                }
            }
            if (matchedRow.alreadyPinned) {
                onComplete(true, "đang ghim")
                return
            }

            // Số SP đã lộ ra nhưng nút Hiển thị bị khuất ở mép dưới hoặc mép trên -> nhích nhẹ 1 bước nhỏ
            if (attemptsLeft > 1) {
                val nearBottom = matchedRow.indexRect.top > (cart.listBounds.top + cart.listBounds.height() * 0.55f)
                val arrow = if (nearBottom) "↓" else "↑"
                PinConfig.updateStatus("Nhích $arrow để lộ nút #$targetIndex")
                swipeCartSmoothNoFling(cart.listBounds, scrollDown = nearBottom, smallStep = true) {
                    postTask(PinConfig.seededStepDelayMs(0.85f)) {
                        findAndPinInOpenCart(targetIndex, attemptsLeft - 1, "", 0, onComplete)
                    }
                }
                return
            }
        }

        // 2. Kiểm tra đã chạm đỉnh/đáy hoặc hết lượt vuốt chưa
        val currentSignature = visibleNums.joinToString(",")
        val nextStuck = if (lastSignature.isNotEmpty() && currentSignature == lastSignature) {
            stuckCount + 1
        } else {
            0
        }

        if (attemptsLeft <= 1 || nextStuck >= 2) {
            // Fallback duy nhất khi nền tảng (như 1 số bản TikTok) hoàn toàn ẩn số thứ tự trên thẻ SP
            if (visibleNums.isEmpty()) {
                val w = resources.displayMetrics.widthPixels
                val fallbackPins = cart.listNodes
                    .filter { node ->
                        val r = Rect().apply { node.getBoundsInScreen(this) }
                        r.centerX() > w * 0.52 && isPinButton(node)
                    }
                    .sortedBy {
                        val r = Rect()
                        it.getBoundsInScreen(r)
                        r.top
                    }
                if (fallbackPins.isNotEmpty()) {
                    val pick = (targetIndex - 1) % fallbackPins.size
                    if (safeTapNode(fallbackPins[pick])) {
                        onComplete(true, "OK ✓")
                        return
                    }
                }
            }
            onComplete(false, "Không thấy SP #$targetIndex")
            return
        }

        // 3. Xác định hướng vuốt RÕ RÀNG dựa trên khoảng số đang nhìn thấy
        val scrollDown: Boolean
        val smallStep: Boolean
        if (visibleNums.isNotEmpty()) {
            val minVis = visibleNums.first()
            val maxVis = visibleNums.last()
            when {
                targetIndex > maxVis -> {
                    scrollDown = true
                    smallStep = (targetIndex - maxVis) <= 1
                }
                targetIndex < minVis -> {
                    scrollDown = false
                    smallStep = (minVis - targetIndex) <= 1
                }
                else -> {
                    // Trường hợp hiếm có số nằm lọt giữa nhưng bị khuất
                    scrollDown = true
                    smallStep = true
                }
            }
        } else {
            scrollDown = true
            smallStep = false
        }

        val dirText = if (scrollDown) "↓ Xuống" else "↑ Lên"
        PinConfig.updateStatus("Tìm #$targetIndex ($rangeLabel) $dirText")

        swipeCartSmoothNoFling(cart.listBounds, scrollDown = scrollDown, smallStep = smallStep) {
            postTask(PinConfig.seededStepDelayMs(1.0f)) {
                findAndPinInOpenCart(
                    targetIndex = targetIndex,
                    attemptsLeft = attemptsLeft - 1,
                    lastSignature = currentSignature,
                    stuckCount = nextStuck,
                    onComplete = onComplete
                )
            }
        }
    }

    /**
     * Vuốt mượt bên trong đúng vùng danh sách SP + giữ nhẹ 90ms ở điểm cuối nét vuốt (API 26+ continueStroke)
     * để danh sách dừng ngay lập tức không bị quán tính văng trôi qua sản phẩm.
     */
    private fun swipeCartSmoothNoFling(
        listBounds: Rect,
        scrollDown: Boolean,
        smallStep: Boolean,
        onDone: () -> Unit
    ) {
        val metrics = resources.displayMetrics
        val listH = listBounds.height().coerceAtLeast((metrics.heightPixels * 0.35f).toInt()).toFloat()

        // Chọn cột X ở giữa danh sách, tránh bảng nổi AutoPin nếu đang nằm đè
        val candidateXs = listOf(
            metrics.widthPixels * 0.50f,
            metrics.widthPixels * 0.36f,
            metrics.widthPixels * 0.64f
        )
        val midY = (listBounds.top + listH * 0.5f).toInt()
        val baseX = candidateXs.firstOrNull { cx ->
            !PinConfig.panelBounds.contains(cx.toInt(), midY)
        } ?: (metrics.widthPixels * 0.50f)

        val startX = (baseX + Random.nextInt(-18, 19)).coerceIn(40f, metrics.widthPixels - 40f)
        val endX = (startX + Random.nextInt(-10, 11)).coerceIn(40f, metrics.widthPixels - 40f)

        val topAnchor = listBounds.top + listH * (if (smallStep) 0.42f else 0.28f)
        val bottomAnchor = listBounds.top + listH * (if (smallStep) 0.68f else 0.78f)

        val startY = if (scrollDown) bottomAnchor else topAnchor
        val endY = if (scrollDown) topAnchor else bottomAnchor

        val dragPath = Path().apply {
            moveTo(startX, startY)
            quadTo(
                (startX + endX) / 2f + Random.nextInt(-6, 7),
                (startY + endY) / 2f,
                endX,
                endY
            )
        }

        val durationMs = PinConfig.seededSwipeDurationMs(smallStep)
        val dragStroke = GestureDescription.StrokeDescription(dragPath, 0L, durationMs, true)
        val dragGesture = GestureDescription.Builder().addStroke(dragStroke).build()

        val dispatched = dispatchGesture(dragGesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                // Giữ nhẹ 90ms tại điểm kết thúc để triệt tiêu quán tính fling
                val holdPath = Path().apply {
                    moveTo(endX, endY)
                    lineTo(endX, endY)
                }
                val holdStroke = dragStroke.continueStroke(holdPath, 0L, 90L, false)
                val holdGesture = GestureDescription.Builder().addStroke(holdStroke).build()
                val holdOk = dispatchGesture(holdGesture, object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        onDone()
                    }
                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        onDone()
                    }
                }, null)
                if (!holdOk) onDone()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                onDone()
            }
        }, null)

        if (!dispatched) {
            onDone()
        }
    }

    private fun closeCartSheetSafely(onClosed: () -> Unit) {
        val cart = findOpenCartContext()
        if (cart == null) {
            onClosed()
            return
        }

        tapSafeDismissScrim(cart.sheetTopY)

        postTask(PinConfig.seededStepDelayMs(0.75f)) {
            val cartAfter = findOpenCartContext()
            if (cartAfter == null) {
                onClosed()
                return@postTask
            }

            swipeDownToDismissSheet(cartAfter.sheetTopY)
            postTask(PinConfig.seededStepDelayMs(0.75f)) {
                dismissEndLiveDialogIfPresent()
                onClosed()
            }
        }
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
            .addStroke(GestureDescription.StrokeDescription(path, 0, PinConfig.seededSwipeDurationMs(true)))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun tapOpenCartButton(nodes: List<AccessibilityNodeInfo>): Boolean {
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels
        val h = metrics.heightPixels

        if (PinConfig.platform == Platform.SHOPEE) {
            val changeBtn = nodes.firstOrNull { node ->
                val txt = nodeText(node)
                val r = Rect().apply { node.getBoundsInScreen(this) }
                txt == "thay đổi" && r.centerX() < w * 0.45 && r.top > h * 0.14 && r.bottom < h * 0.55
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

    private fun executeVoucherPin(onDone: (Boolean, String) -> Unit) {
        if (dismissEndLiveDialogIfPresent()) {
            onDone(false, "Đã huỷ popup thoát")
            return
        }

        if (findOpenCartContext() != null) {
            PinConfig.updateStatus("Đóng giỏ để mở Mã GG...")
            closeCartSheetSafely {
                val refreshed = collectTopmostWindowNodes()
                val entryAfter = findVoucherEntryButton(refreshed)
                if (entryAfter != null) {
                    openVoucherAndTapAction(entryAfter, onDone)
                } else {
                    onDone(false, "Không thấy 30s Voucher")
                }
            }
            return
        }

        val nodes = collectTopmostWindowNodes()
        val entryNow = findVoucherEntryButton(nodes)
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

            val popupNodes = collectTopmostWindowNodes()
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
            }, PinConfig.seededStepDelayMs(0.7f))
        }, PinConfig.seededStepDelayMs(1.25f))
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
        val nodes = collectTopmostWindowNodes()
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
        val duration = PinConfig.seededTapDurationMs()
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, duration))
            .build()
        dispatchGesture(gesture, null, null)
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

    private fun findProductRowContainer(indexNode: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val w = resources.displayMetrics.widthPixels
        val density = resources.displayMetrics.density
        val minRowH = (58f * density).toInt()
        val maxRowH = (225f * density).toInt()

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

    private fun getTargetAppWindowRootsTopFirst(): List<AccessibilityNodeInfo> {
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
        return roots
    }

    private fun collectTopmostWindowNodes(): List<AccessibilityNodeInfo> {
        val topRoot = getTargetAppWindowRootsTopFirst().firstOrNull() ?: return emptyList()
        return collectVisibleSubtree(topRoot)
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

    private fun collectVisibleSubtree(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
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
        traverse(root, 0)
        return list
    }

    private fun nodeText(node: AccessibilityNodeInfo): String {
        return node.text?.toString()?.trim()?.lowercase() ?: ""
    }

    private fun nodeDesc(node: AccessibilityNodeInfo): String {
        return node.contentDescription?.toString()?.trim()?.lowercase() ?: ""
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
