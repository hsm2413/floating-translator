package com.hsm.floatingtranslator

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.RequiresApi
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognizer
import com.hsm.floatingtranslator.access.ScreenBlock
import com.hsm.floatingtranslator.access.ScreenBlockMerger
import com.hsm.floatingtranslator.access.ScreenTextFilter
import com.hsm.floatingtranslator.access.ScreenTextReader
import com.hsm.floatingtranslator.language.Languages
import com.hsm.floatingtranslator.language.OcrScript
import com.hsm.floatingtranslator.ocr.TextRecognizerFactory
import com.hsm.floatingtranslator.overlay.TranslationOverlayView
import com.hsm.floatingtranslator.translation.TranslationEngine
import com.hsm.floatingtranslator.translation.TranslationEngines
import com.hsm.floatingtranslator.util.AppPrefs
import com.hsm.floatingtranslator.util.TranslatorStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 화면 위에 번역문을 **원래 글자 자리에** 겹쳐 그리는 실시간 번역 서비스.
 *
 * ```
 * 화면 전환·스크롤 (AccessibilityEvent)
 *   → 떠 있던 번역문 즉시 제거 (글자가 엉뚱한 자리에 남지 않게)
 *   → 700ms 디바운스 (움직임이 멈춘 뒤)
 *   → 접근성 트리에서 글자 + 화면 좌표 수집 (부족하면 API 30+ 스크린샷 OCR 보완)
 *   → 같은 줄 병합 · 중복 제거 · 한국어/숫자 블록 제외
 *   → ML Kit 온디바이스 번역 (블록별, 끝나는 대로 하나씩 화면에 표시)
 *   → 전체 화면 투명 오버레이에 원문 Rect 위치 그대로 그림
 * ```
 *
 * 오버레이는 `FLAG_NOT_TOUCHABLE` 이라 번역문이 떠 있어도 뒤의 앱을 그대로 쓸 수 있고,
 * 플로팅 컨트롤(번역 · 실시간 · 지우기 · ×)만 터치를 받습니다.
 */
class TranslatorAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "TranslatorAccessibility"

        /** 화면 움직임이 멈춘 뒤 이만큼 기다렸다가 다시 읽습니다. */
        private const val REALTIME_DEBOUNCE_MS = 700L

        /** 이벤트가 아무리 많아도 자동 읽기는 이 간격에 한 번만. */
        private const val REALTIME_MIN_INTERVAL_MS = 900L

        /** 스크린샷 OCR 보완은 화면을 잠깐 가리므로 이 간격으로 제한합니다. */
        private const val OCR_FALLBACK_MIN_INTERVAL_MS = 4_000L

        private const val HIDE_BEFORE_CAPTURE_MS = 160L
        private const val CAPTURE_TIMEOUT_MS = 1_500L

        /** 노드에서 읽은 글자가 이보다 적으면 "글자가 적은 화면"으로 보고 OCR을 보완합니다. */
        private const val NODE_TEXT_MIN_CHARS = 40

        /** 화면 하나에서 번역할 블록 상한(읽기 순서 기준). */
        private const val MAX_TRANSLATION_BLOCKS = ScreenBlockMerger.MAX_BLOCKS

        /** 이 정도로 비슷한 화면은 "같은 화면"으로 보고 자동으로 다시 그리지 않습니다. */
        private const val SAME_SCREEN_SIMILARITY = 0.7f

        private const val EDGE_MARGIN_DP = 6

        /** 배치 전 예상 컨트롤 폭(첫 위치 계산용). */
        private const val ESTIMATED_CONTROL_WIDTH_DP = 214

        /** 이보다 작은 사각형은 글자가 아니라 장식으로 봅니다. */
        private const val MIN_BLOCK_SIZE_DP = 7

        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"

        /** 블록 하나가 번역될 때마다 그린 결과를 재사용하는 캐시 크기. */
        private const val TRANSLATION_CACHE_SIZE = 400

        @Volatile
        private var instanceRef: TranslatorAccessibilityService? = null

        fun active(): TranslatorAccessibilityService? = instanceRef
    }

    private lateinit var windowManager: WindowManager
    private lateinit var translationEngine: TranslationEngine

    private val mainHandler = Handler(Looper.getMainLooper())
    private var serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val overlayContext: Context by lazy {
        android.view.ContextThemeWrapper(this, R.style.Theme_FloatingTranslator_Overlay)
    }

    private var recognizer: TextRecognizer? = null
    private var recognizerScript: OcrScript? = null

    private var controlView: View? = null
    private var controlParams: WindowManager.LayoutParams? = null

    private var overlayView: TranslationOverlayView? = null
    private var overlayParams: WindowManager.LayoutParams? = null

    private var realtimeJob: Job? = null
    private var translateJob: Job? = null

    /** 한 번에 하나의 읽기·번역만 돌도록 하는 잠금. 새 작업이 이전 작업을 대기시킵니다. */
    private val workMutex = Mutex()

    private var floatingVisible = false
    private var realtimeEnabled = false
    private var shuttingDown = false

    /** 지금 화면의 글자 서명(자동 번역 중복 방지). */
    private var lastScreenSignature: String? = null

    /** 사용자가 '지우기'를 누른 화면. 내용이 크게 바뀔 때만 다시 그립니다. */
    private var suppressedSignature: String? = null

    private var controlDragged = false

    private var lastRealtimeAt = 0L
    private var lastOcrFallbackAt = 0L

    /** 같은 문구를 여러 번 번역하지 않도록(목록·반복 UI에서 즉시 표시). */
    private val translationCache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > TRANSLATION_CACHE_SIZE
    }

    /** 모델 준비 안내를 언어별로 한 번만 띄웁니다. */
    private val modelNoticeShown = HashSet<String>()

    private val defaultImePackage: String? by lazy {
        runCatching {
            Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
                ?.substringBefore('/')
        }.getOrNull()
    }

    // ------------------------------------------------------------------ lifecycle

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = this
        serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        translationEngine = TranslationEngines.create(this)

        realtimeEnabled = AppPrefs.isRealtimeEnabled(this)
        floatingVisible = AppPrefs.isFloatingVisible(this)
        publishStatus()

        if (floatingVisible) {
            if (!ensureControl()) {
                floatingVisible = false
                AppPrefs.setFloatingVisible(this, false)
                publishStatus()
            } else if (realtimeEnabled) {
                scheduleRealtimeRead(immediate = true)
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || shuttingDown) return
        if (!floatingVisible || !realtimeEnabled) return

        val eventType = event.eventType
        if (eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            eventType != AccessibilityEvent.TYPE_VIEW_SCROLLED
        ) {
            return
        }

        val packageName = event.packageName?.toString() ?: return
        if (isIgnoredPackage(packageName)) return

        when (eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                // 스크롤·화면 전환: 지금 떠 있는 번역문은 곧 엉뚱한 자리가 됩니다. 바로 지웁니다.
                clearForScreenChange()
                scheduleRealtimeRead()
            }
            else -> scheduleRealtimeRead()
        }
    }

    override fun onInterrupt() {
        realtimeJob?.cancel()
        translateJob?.cancel()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // 회전하면 좌표계가 바뀌므로 이전 번역문을 모두 버리고 새 화면을 읽습니다.
        clearForScreenChange()
        controlView?.let { view ->
            controlParams?.let { params ->
                clampToScreen(params, view)
                safeUpdateViewLayout(view, params)
            }
        }
        if (floatingVisible && realtimeEnabled) scheduleRealtimeRead()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        shuttingDown = true
        teardown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        shuttingDown = true
        teardown()
        super.onDestroy()
    }

    private fun teardown() {
        realtimeJob?.cancel()
        translateJob?.cancel()
        serviceScope.cancel()
        removeOverlay()
        removeControl()
        recognizer?.close()
        recognizer = null
        recognizerScript = null
        if (::translationEngine.isInitialized) translationEngine.close()
        synchronized(translationCache) { translationCache.clear() }
        if (instanceRef === this) instanceRef = null
        floatingVisible = false
        realtimeEnabled = false
        TranslatorStatus.update(connected = false, floating = false, realtime = false)
    }

    // ------------------------------------------------------------------ public controls

    /** 설정 화면에서 호출. 아무 스레드에서나 안전합니다. */
    fun showFloatingFromApp() {
        mainHandler.post {
            if (shuttingDown) return@post
            showFloatingControl()
        }
    }

    /** 설정 화면에서 호출. 아무 스레드에서나 안전합니다. */
    fun hideFloatingFromApp() {
        mainHandler.post {
            if (shuttingDown) return@post
            hideFloatingControl(showToast = false)
        }
    }

    // ------------------------------------------------------------------ floating control

    private fun showFloatingControl() {
        floatingVisible = true
        AppPrefs.setFloatingVisible(this, true)
        lastScreenSignature = null
        suppressedSignature = null
        if (!ensureControl()) {
            floatingVisible = false
            AppPrefs.setFloatingVisible(this, false)
            publishStatus()
            return
        }
        publishStatus()
        if (realtimeEnabled) scheduleRealtimeRead(immediate = true)
    }

    private fun hideFloatingControl(showToast: Boolean) {
        if (!floatingVisible && controlView == null) return
        floatingVisible = false
        AppPrefs.setFloatingVisible(this, false)
        realtimeJob?.cancel()
        translateJob?.cancel()
        removeControl()
        removeOverlay()
        lastScreenSignature = null
        suppressedSignature = null
        publishStatus()
        if (showToast) toast(getString(R.string.floating_off_toast))
    }

    private fun setRealtime(enabled: Boolean) {
        realtimeEnabled = enabled
        AppPrefs.setRealtimeEnabled(this, enabled)
        updateRealtimeChip()
        publishStatus()
        if (enabled) {
            scheduleRealtimeRead(immediate = true)
            toast(getString(R.string.realtime_on_toast))
        } else {
            realtimeJob?.cancel()
            toast(getString(R.string.realtime_off_toast))
        }
    }

    private fun toggleRealtime() {
        if (!floatingVisible) showFloatingControl()
        setRealtime(!realtimeEnabled)
    }

    @SuppressLint("InflateParams")
    private fun ensureControl(): Boolean {
        controlView?.let { return true }

        val view = LayoutInflater.from(overlayContext)
            .inflate(R.layout.overlay_floating_control, null, false)
        val area = safeArea()
        val margin = dp(EDGE_MARGIN_DP)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (area.right - dp(ESTIMATED_CONTROL_WIDTH_DP) - margin)
                .coerceAtLeast(area.left + margin)
            y = area.top + (area.height() * 0.38f).toInt()
        }

        return try {
            windowManager.addView(view, params)
            controlView = view
            controlParams = params

            view.findViewById<View>(R.id.btnTranslate).apply {
                attachDrag(this, params) { requestManualTranslation() }
            }
            view.findViewById<View>(R.id.btnRealtime).setOnClickListener { toggleRealtime() }
            view.findViewById<View>(R.id.btnClearTranslations).setOnClickListener {
                clearTranslationsByUser()
            }
            view.findViewById<View>(R.id.btnCloseControl).setOnClickListener {
                hideFloatingControl(showToast = true)
            }

            updateRealtimeChip()
            view.post {
                if (controlDragged) return@post
                val width = view.width.takeIf { it > 0 } ?: return@post
                val safe = safeArea()
                val edge = dp(EDGE_MARGIN_DP)
                params.x = (safe.right - width - edge).coerceAtLeast(safe.left + edge)
                clampToScreen(params, view)
                safeUpdateViewLayout(view, params)
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "플로팅 컨트롤을 띄우지 못했습니다(오버레이 권한?)", e)
            toast(getString(R.string.permission_needed_overlay))
            false
        }
    }

    private fun removeControl() {
        val view = controlView ?: return
        controlView = null
        controlParams = null
        controlDragged = false
        runCatching { windowManager.removeView(view) }
    }

    private fun updateRealtimeChip() {
        val chip = controlView?.findViewById<TextView>(R.id.btnRealtime) ?: return
        chip.setText(if (realtimeEnabled) R.string.realtime_on else R.string.realtime_off)
        chip.setBackgroundResource(
            if (realtimeEnabled) R.drawable.bg_chip_on else R.drawable.bg_chip_off_dark
        )
    }

    /** 번역 동그라미를 끌면 컨트롤이 함께 움직이고, 탭하면 바로 번역합니다. */
    private fun attachDrag(view: View, params: WindowManager.LayoutParams, onTap: () -> Unit) {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var startX = 0
        var startY = 0
        var downRawX = 0f
        var downRawY = 0f
        var downTime = 0L
        var dragging = false

        view.setOnClickListener { onTap() }
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    downTime = SystemClock.uptimeMillis()
                    dragging = false
                    v.isPressed = true
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                        controlDragged = true
                        v.isPressed = false
                    }
                    if (dragging) {
                        params.x = (startX + dx).toInt()
                        params.y = (startY + dy).toInt()
                        clampToScreen(params, v)
                        safeUpdateViewLayout(v, params)
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    val moved = abs(dx) > touchSlop || abs(dy) > touchSlop
                    if (dragging || moved) {
                        snapToEdge(params, v)
                    } else if (SystemClock.uptimeMillis() - downTime <
                        ViewConfiguration.getLongPressTimeout()
                    ) {
                        v.performClick()
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    if (dragging) snapToEdge(params, v)
                    true
                }

                else -> false
            }
        }
    }

    /** 상태바·내비게이션바·컷아웃을 피해 컨트롤이 화면 안쪽에 머물도록 보정합니다. */
    private fun clampToScreen(params: WindowManager.LayoutParams, view: View) {
        val area = safeArea()
        val margin = dp(EDGE_MARGIN_DP)
        val width = view.width.takeIf { it > 0 } ?: 0
        val height = view.height.takeIf { it > 0 } ?: 0
        val minX = area.left + margin
        val maxX = (area.right - width - margin).coerceAtLeast(minX)
        val minY = area.top + margin
        val maxY = (area.bottom - height - margin).coerceAtLeast(minY)
        params.x = params.x.coerceIn(minX, maxX)
        params.y = params.y.coerceIn(minY, maxY)
    }

    private fun snapToEdge(params: WindowManager.LayoutParams, view: View) {
        val area = safeArea()
        val margin = dp(EDGE_MARGIN_DP)
        val width = view.width.takeIf { it > 0 } ?: dp(ESTIMATED_CONTROL_WIDTH_DP)
        val height = view.height.takeIf { it > 0 } ?: 0
        val leftTarget = area.left + margin
        val rightTarget = (area.right - width - margin).coerceAtLeast(leftTarget)
        val targetX = if (params.x + width / 2 < area.centerX()) leftTarget else rightTarget
        params.y = params.y.coerceIn(
            area.top + margin,
            (area.bottom - height - margin).coerceAtLeast(area.top + margin)
        )
        ValueAnimator.ofInt(params.x, targetX).apply {
            duration = 180L
            addUpdateListener { animator ->
                params.x = animator.animatedValue as Int
                safeUpdateViewLayout(view, params)
            }
            start()
        }
    }

    // ------------------------------------------------------------------ overlay

    @SuppressLint("InflateParams")
    private fun ensureOverlay(): TranslationOverlayView? {
        overlayView?.let { return it }

        val view = TranslationOverlayView(overlayContext)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            // 접근성 bounds / 스크린샷과 같은 (0,0) 기준 화면 전체를 덮습니다.
            // 상태바 높이만큼 밀리면 번역 박스가 원문과 어긋나므로 컷아웃까지 확장합니다.
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    } else {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // 시스템 바 인셋을 받지 않고 디스플레이 전체(0,0 기준)를 덮습니다.
                setFitInsetsTypes(0)
            }
        }

        return try {
            windowManager.addView(view, params)
            overlayView = view
            overlayParams = params
            view
        } catch (e: Exception) {
            Log.e(TAG, "번역 오버레이를 띄우지 못했습니다", e)
            toast(getString(R.string.permission_needed_overlay))
            null
        }
    }

    private fun removeOverlay() {
        val view = overlayView ?: return
        overlayView = null
        overlayParams = null
        runCatching { windowManager.removeView(view) }
    }

    private fun overlayHasTranslations(): Boolean = overlayView?.hasTranslations() == true

    private fun clearForScreenChange() {
        overlayView?.clear()
        lastScreenSignature = null
        suppressedSignature = null
    }

    /** 사용자가 '지우기'를 누른 경우: 화면의 번역문만 지우고 플로팅 컨트롤은 그대로 둡니다. */
    private fun clearTranslationsByUser() {
        val hadTranslations = overlayHasTranslations()
        realtimeJob?.cancel()
        translateJob?.cancel()
        overlayView?.clear()
        if (hadTranslations) {
            suppressedSignature = lastScreenSignature
            toast(getString(R.string.translations_cleared))
        }
    }

    // ------------------------------------------------------------------ real-time read

    private fun scheduleRealtimeRead(immediate: Boolean = false) {
        if (!floatingVisible || !realtimeEnabled || shuttingDown) return
        realtimeJob?.cancel()
        realtimeJob = serviceScope.launch {
            if (!immediate) delay(REALTIME_DEBOUNCE_MS)
            val sinceLast = SystemClock.elapsedRealtime() - lastRealtimeAt
            if (sinceLast < REALTIME_MIN_INTERVAL_MS) {
                delay(REALTIME_MIN_INTERVAL_MS - sinceLast)
            }
            readAndTranslate(manual = false)
        }
    }

    private fun requestManualTranslation() {
        if (shuttingDown) return
        if (!floatingVisible) {
            showFloatingControl()
            return
        }
        realtimeJob?.cancel()
        translateJob?.cancel()
        translateJob = serviceScope.launch {
            readAndTranslate(manual = true)
        }
    }

    /**
     * 지금 화면을 읽어 번역하고 원문 자리에 그립니다.
     * @param manual 사용자가 동그라미를 눌렀을 때(true) — 항상 스크린샷 OCR까지 확인합니다.
     */
    private suspend fun readAndTranslate(manual: Boolean) {
        workMutex.withLock {
            if (shuttingDown) return
            setControlBusy(true)
            try {
                val screen = screenSize()
                val safe = safeArea()
                val screenRect = Rect(0, 0, screen.x, screen.y)
                val minBlockSize = dp(MIN_BLOCK_SIZE_DP)

                val root = rootInActiveWindow
                var nodeBlocks = if (root == null) {
                    emptyList()
                } else {
                    withContext(Dispatchers.Default) {
                        ScreenTextReader.collectBlocks(
                            root = root,
                            ownPackage = packageName,
                            screen = screenRect,
                            contentTop = safe.top,
                            contentBottom = safe.bottom,
                            minBlockSizePx = minBlockSize
                        )
                    }
                }
                nodeBlocks = ScreenBlockMerger.toLines(nodeBlocks, screen.x)

                val nodeChars = nodeBlocks.sumOf { it.text.length }
                val wantsOcr = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    (manual || nodeBlocks.isEmpty() || nodeChars < NODE_TEXT_MIN_CHARS)

                var blocks = nodeBlocks
                if (wantsOcr) {
                    val now = SystemClock.elapsedRealtime()
                    if (manual || now - lastOcrFallbackAt >= OCR_FALLBACK_MIN_INTERVAL_MS) {
                        lastOcrFallbackAt = now
                        val bitmap = captureScreen()
                        if (bitmap != null) {
                            val ocrBlocks = try {
                                recognizeBlocks(bitmap, screen, safe, minBlockSize)
                            } finally {
                                bitmap.recycle()
                            }
                            blocks = ScreenBlockMerger.mergeWithOcr(nodeBlocks, ocrBlocks)
                        }
                    }
                }

                blocks = blocks.take(MAX_TRANSLATION_BLOCKS)
                if (blocks.isEmpty()) {
                    if (manual) toast(getString(R.string.no_text_found))
                    return
                }

                val signature = ScreenTextReader.normalize(blocks.joinToString("\u0001") { it.text })
                if (!manual) {
                    if (signature == lastScreenSignature && overlayHasTranslations()) return
                    val suppressed = suppressedSignature
                    if (suppressed != null &&
                        ScreenTextFilter.similarity(signature, suppressed) >= SAME_SCREEN_SIMILARITY
                    ) {
                        return
                    }
                }

                lastScreenSignature = signature
                lastRealtimeAt = SystemClock.elapsedRealtime()
                suppressedSignature = null

                showTranslations(blocks, manual)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "화면 읽기/번역 실패", e)
                if (manual) toast(getString(R.string.ocr_failed))
            } finally {
                setControlBusy(false)
            }
        }
    }

    /**
     * 블록을 오버레이에 올리고, 번역이 끝나는 블록부터 하나씩 그립니다.
     * 전체 번역을 기다리지 않아 화면이 빨리 채워집니다.
     */
    private suspend fun showTranslations(blocks: List<ScreenBlock>, manual: Boolean) {
        val view = ensureOverlay()
        if (view == null) {
            if (manual) toast(getString(R.string.permission_needed_overlay))
            return
        }

        val items = blocks.map { TranslationOverlayView.Item(it.text, Rect(it.rect)) }
        val generation = view.setItems(items)
        val source = AppPrefs.getSourceLanguage(this)
        noticeModelIfNeeded(source)

        var drawn = 0
        var failed = 0
        for (index in items.indices) {
            coroutineContext.ensureActive()
            if (!view.isCurrent(generation)) return

            val translated = translateBlock(items[index].original, source)
            if (translated.isNullOrBlank()) {
                failed++
                continue
            }
            if (!view.updateTranslation(generation, index, translated)) return
            drawn++
        }

        if (drawn == 0) {
            if (manual) {
                toast(
                    getString(
                        if (failed > 0) R.string.translate_failed else R.string.no_text_found
                    )
                )
            }
        }
    }

    /** 번역 모델이 아직 없으면 한 번만 안내합니다(첫 번역 때 자동으로 내려받습니다). */
    private suspend fun noticeModelIfNeeded(source: String) {
        if (source in modelNoticeShown) return
        modelNoticeShown.add(source)
        val ready = runCatching {
            translationEngine.isModelDownloaded(source, TranslateLanguage.KOREAN)
        }.getOrDefault(true)
        if (!ready) toast(getString(R.string.model_preparing))
    }

    /** 블록 하나를 번역합니다. 같은 문구는 캐시에서 즉시 돌려줍니다. */
    private suspend fun translateBlock(text: String, source: String): String? {
        val key = "$source|$text"
        synchronized(translationCache) { translationCache[key] }?.let { return it }

        val result = translationEngine.translate(text, source, TranslateLanguage.KOREAN)
        return result.getOrElse { error ->
            Log.e(TAG, "블록 번역 실패: ${text.take(24)}", error)
            null
        }?.also { translated ->
            synchronized(translationCache) { translationCache[key] = translated }
        }
    }

    private suspend fun recognizeBlocks(
        bitmap: Bitmap,
        screen: Point,
        safe: Rect,
        minBlockSize: Int
    ): List<ScreenBlock> {
        val script = Languages.optionForTag(AppPrefs.getSourceLanguage(this)).ocrScript
        val result = recognizerFor(script).process(InputImage.fromBitmap(bitmap, 0)).await()
        val scaleX = scaleFactor(screen.x, bitmap.width)
        val scaleY = scaleFactor(screen.y, bitmap.height)
        return TextRecognizerFactory.extractBlocks(
            result = result,
            scaleX = scaleX,
            scaleY = scaleY,
            screen = Rect(0, 0, screen.x, screen.y),
            contentTop = safe.top,
            contentBottom = safe.bottom,
            minSizePx = minBlockSize
        )
    }

    /**
     * 스크린샷 픽셀 → 화면 좌표 배율. 해상도가 다른 기기에서만 배율을 쓰고,
     * 내비게이션바가 빠진 정도(수 %)는 좌표가 이미 맞으므로 1.0으로 둡니다.
     */
    private fun scaleFactor(screenPx: Int, bitmapPx: Int): Float {
        if (screenPx <= 0 || bitmapPx <= 0) return 1f
        val ratio = screenPx.toFloat() / bitmapPx.toFloat()
        return if (ratio > 1.1f || ratio < 0.9f) ratio else 1f
    }

    private fun recognizerFor(script: OcrScript): TextRecognizer {
        val current = recognizer
        if (current != null && recognizerScript == script) return current
        current?.close()
        val created = TextRecognizerFactory.create(script)
        recognizer = created
        recognizerScript = script
        return created
    }

    /** OCR용 스크린샷. 내 오버레이·컨트롤을 잠깐 숨겨 원래 화면만 찍습니다(API 30+). */
    private suspend fun captureScreen(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null

        val control = controlView
        val overlay = overlayView
        val controlVisibility = control?.visibility
        val overlayVisibility = overlay?.visibility
        control?.visibility = View.INVISIBLE
        overlay?.visibility = View.INVISIBLE
        delay(HIDE_BEFORE_CAPTURE_MS)
        return try {
            withTimeoutOrNull(CAPTURE_TIMEOUT_MS) { takeScreenshotBitmap() }
        } catch (e: Exception) {
            Log.e(TAG, "스크린샷 실패", e)
            null
        } finally {
            if (control != null) control.visibility = controlVisibility ?: View.VISIBLE
            if (overlay != null) overlay.visibility = overlayVisibility ?: View.VISIBLE
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun takeScreenshotBitmap(): Bitmap? = suspendCancellableCoroutine { cont ->
        val callback = object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                val buffer = screenshot.hardwareBuffer
                val bitmap = try {
                    Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                        ?.copy(Bitmap.Config.ARGB_8888, false)
                } catch (e: Exception) {
                    Log.e(TAG, "스크린샷 변환 실패", e)
                    null
                } finally {
                    runCatching { buffer.close() }
                }
                if (cont.isActive) cont.resume(bitmap)
            }

            override fun onFailure(errorCode: Int) {
                Log.w(TAG, "takeScreenshot 실패: $errorCode")
                if (cont.isActive) cont.resume(null)
            }
        }
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, callback)
    }

    private fun setControlBusy(value: Boolean) {
        val root = controlView ?: return
        root.findViewById<ProgressBar>(R.id.progressFloating)?.visibility =
            if (value) View.VISIBLE else View.GONE
        root.findViewById<View>(R.id.ivFloatingIcon)?.alpha = if (value) 0.2f else 1f
    }

    // ------------------------------------------------------------------ helpers

    private fun publishStatus() {
        TranslatorStatus.update(
            connected = instanceRef === this,
            floating = floatingVisible,
            realtime = realtimeEnabled
        )
    }

    private fun isIgnoredPackage(packageName: String): Boolean {
        if (packageName == this.packageName) return true
        if (packageName == SYSTEM_UI_PACKAGE) return true
        return packageName == defaultImePackage
    }

    private fun screenSize(): Point = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            Point(bounds.width(), bounds.height())
        } else {
            val metrics = resources.displayMetrics
            Point(metrics.widthPixels, metrics.heightPixels)
        }
    } catch (e: Exception) {
        // 서비스 컨텍스트에서 창 메트릭을 못 읽는 기기 대비.
        val metrics = resources.displayMetrics
        Point(metrics.widthPixels, metrics.heightPixels)
    }

    /**
     * 상태바·내비게이션바·디스플레이 컷아웃을 제외한, 컨트롤을 놓아도 가려지지 않는 영역.
     * 좌표는 [WindowManager.LayoutParams]와 같이 화면 전체 기준(FLAG_LAYOUT_IN_SCREEN)입니다.
     */
    private fun safeArea(): Rect {
        val screen = screenSize()
        val insets = systemBarInsets()
        val left = insets.left
        val top = insets.top
        val right = screen.x - insets.right
        val bottom = screen.y - insets.bottom
        if (right - left < dp(120) || bottom - top < dp(120)) {
            return Rect(0, 0, screen.x, screen.y)
        }
        return Rect(left, top, right, bottom)
    }

    /** 상태바·내비게이션바·컷아웃 인셋(화면 기준 픽셀). */
    private fun systemBarInsets(): Rect {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val insets = windowManager.currentWindowMetrics.windowInsets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                )
                return Rect(insets.left, insets.top, insets.right, insets.bottom)
            } catch (e: Exception) {
                Log.w(TAG, "인셋을 읽지 못해 기본값을 씁니다", e)
            }
        }
        return Rect(0, statusBarHeight(), 0, navigationBarInset())
    }

    private fun statusBarHeight(): Int {
        val resourceId = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resourceId > 0) resources.getDimensionPixelSize(resourceId) else dp(24)
    }

    private fun navigationBarInset(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                windowManager.currentWindowMetrics.windowInsets
                    .getInsets(WindowInsets.Type.navigationBars())
                    .bottom
            } catch (e: Exception) {
                0
            }
        } else {
            val resourceId = resources.getIdentifier("navigation_bar_height", "dimen", "android")
            if (resourceId > 0) resources.getDimensionPixelSize(resourceId) else 0
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun safeUpdateViewLayout(view: View, params: WindowManager.LayoutParams) {
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun toast(message: String) {
        mainHandler.post {
            Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
        }
    }
}
