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
import com.hsm.floatingtranslator.util.BitmapMemory
import com.hsm.floatingtranslator.util.DragTracker
import com.hsm.floatingtranslator.util.FloatingControlPosition
import com.hsm.floatingtranslator.util.ReadPacer
import com.hsm.floatingtranslator.util.ScreenshotBudget
import com.hsm.floatingtranslator.util.TranslationBudget
import com.hsm.floatingtranslator.util.TranslatorStatus
import com.hsm.floatingtranslator.util.withStageBudget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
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
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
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
 *   → 기기 안 모델이 있으면 ML Kit, 없으면 **기다리지 않고** 인터넷 번역 (블록 여러 개를 묶어 한 번에)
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

        /**
         * 이벤트가 끊이지 않아도 이 시간이 지나면 한 번은 읽습니다.
         * 게임처럼 내용 변경 이벤트가 계속 오는 화면에서 디바운스가 끝없이 미뤄져
         * 실시간 번역이 아예 멈추던 문제를 막습니다.
         */
        private const val REALTIME_MAX_DEFER_MS = 2_000L

        /** 같은 화면을 읽는 사이 번역 실패 안내가 반복되지 않게 하는 최소 간격. */
        private const val UNAVAILABLE_NOTICE_INTERVAL_MS = 20_000L

        private const val HIDE_BEFORE_CAPTURE_MS = 160L
        private const val CAPTURE_TIMEOUT_MS = 1_500L

        /** 스크린샷 요청이 응답 없이 끝났을 때의 표시(원인 코드 아님). */
        private const val SCREENSHOT_TIMEOUT = -1

        /** 자동 읽기의 접근성 노드 순회 상한. 게임처럼 트리가 큰 앱에서 IPC 폭주를 막습니다. */
        private const val AUTO_MAX_NODES = 1_200

        /** 사용자가 직접 눌렀을 때는 더 넓게 읽습니다. */
        private const val MANUAL_MAX_NODES = 2_500

        /** 노드에서 읽은 글자가 이보다 적으면 "글자가 적은 화면"으로 보고 OCR을 보완합니다. */
        private const val NODE_TEXT_MIN_CHARS = 40

        /** 화면 하나에서 번역할 블록 상한(읽기 순서 기준). */
        private const val MAX_TRANSLATION_BLOCKS = ScreenBlockMerger.MAX_BLOCKS

        /** 이 정도로 비슷한 화면은 "같은 화면"으로 보고 자동으로 다시 그리지 않습니다. */
        private const val SAME_SCREEN_SIMILARITY = 0.7f

        private const val EDGE_MARGIN_DP = 6

        /** 배치 전 예상 컨트롤 크기(첫 위치 계산용). 레이아웃의 214dp×56dp 와 같습니다. */
        private const val ESTIMATED_CONTROL_WIDTH_DP = 214
        private const val ESTIMATED_CONTROL_HEIGHT_DP = 56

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

    /**
     * `launch` 안에서 예외가 나면 기본 처리기가 **프로세스를 종료**시킵니다(v3.0.1 까지의
     * "버튼 누르면 앱이 꺼짐" 경로 중 하나). 여기서는 로그만 남기고 서비스를 유지합니다.
     */
    private val coroutineErrors = CoroutineExceptionHandler { _, throwable ->
        Log.e(TAG, "코루틴에서 처리하지 못한 오류(서비스는 유지)", throwable)
    }

    /** 메인 스레드 코루틴. 위 핸들러를 붙여 예외 하나로 접근성 서비스(=앱 프로세스)가 죽지 않게 합니다. */
    private var serviceScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + coroutineErrors
    )

    /** 자리 맞추기(스냅) 애니메이션. 새 드래그나 컨트롤 제거 때 멈춥니다. */
    private var snapAnimator: ValueAnimator? = null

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

    /**
     * 한 번의 읽기·번역에 쓸 수 있는 시간 예산(v3.0.3 — 무한 로딩 방지).
     * 단계별(모델 20초·OCR 8초·블록 5초)과 전체(30초) 상한을 함께 지킵니다.
     */
    private val readBudget = TranslationBudget()

    private var floatingVisible = false
    private var realtimeEnabled = false
    private var shuttingDown = false

    /** 지금 화면의 글자 서명(자동 번역 중복 방지). */
    private var lastScreenSignature: String? = null

    /** 사용자가 '지우기'를 누른 화면. 내용이 크게 바뀔 때만 다시 그립니다. */
    private var suppressedSignature: String? = null

    private var controlDragged = false

    /** 실시간 읽기 간격(무거운 읽기·같은 화면 반복에 적응). */
    private val pacer = ReadPacer()

    /** 스크린샷 OCR 의 최소 간격과 실패 후 물러서기. */
    private val screenshotBudget = ScreenshotBudget()

    /**
     * 스크린샷을 찍는 중인지. 이 동안 들어온 이벤트는 진행 중인 캡처를 취소하지 않고
     * "끝나면 한 번 더 읽기"로만 기록합니다.
     */
    @Volatile
    private var captureInFlight = false
    private var readAfterCapture = false

    /** 같은 문구를 여러 번 번역하지 않도록(목록·반복 UI에서 즉시 표시). */
    private val translationCache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > TRANSLATION_CACHE_SIZE
    }

    /** 번역을 못 했다는 안내를 마지막으로 띄운 시각(같은 화면에서 반복 방지). */
    private var lastUnavailableNoticeAtMs = 0L

    private val defaultImePackage: String? by lazy {
        runCatching {
            Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
                ?.substringBefore('/')
        }.getOrNull()
    }

    // ------------------------------------------------------------------ lifecycle

    override fun onServiceConnected() {
        super.onServiceConnected()
        try {
            instanceRef = this
            // 서비스를 껐다 켠 뒤 다시 연결될 수 있으므로 종료 상태를 되돌립니다.
            shuttingDown = false
            captureInFlight = false
            readAfterCapture = false
            serviceScope = CoroutineScope(
                SupervisorJob() + Dispatchers.Main.immediate + coroutineErrors
            )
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
        } catch (t: Throwable) {
            // 여기서 예외가 빠져나가면 서비스가 연결되지 않고, 삼성 접근성 설정에는
            // "앱이 제대로 작동하고 있지 않습니다"가 남습니다. 앱이 죽는 것보다는
            // 플로팅만 내려놓고 서비스를 유지합니다.
            Log.e(TAG, "서비스 연결 초기화 실패", t)
            floatingVisible = false
            realtimeEnabled = false
            runCatching { publishStatus() }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || shuttingDown) return
        if (!floatingVisible || !realtimeEnabled) return
        try {
            handleAccessibilityEvent(event)
        } catch (t: Throwable) {
            // 이벤트 처리 중 어떤 예외가 나도 서비스 프로세스는 살립니다.
            // (여기서 예외가 빠져나가면 앱이 통째로 종료됩니다.)
            Log.e(TAG, "접근성 이벤트 처리 실패", t)
        }
    }

    private fun handleAccessibilityEvent(event: AccessibilityEvent) {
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
        guard("읽기 중단") {
            realtimeJob?.cancel()
            translateJob?.cancel()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        try {
            // 회전하면 좌표계가 바뀌므로 이전 번역문을 모두 버리고 새 화면을 읽습니다.
            clearForScreenChange()
            controlView?.let { view ->
                controlParams?.let { params ->
                    clampToScreen(params, view)
                    safeUpdateViewLayout(view, params)
                }
            }
            if (floatingVisible && realtimeEnabled) scheduleRealtimeRead()
        } catch (t: Throwable) {
            Log.e(TAG, "화면 회전 처리 실패", t)
        }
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
        // 정리 단계는 하나가 실패해도 나머지를 계속합니다(창이 남는 것이 가장 나쁩니다).
        guard("읽기 취소") {
            realtimeJob?.cancel()
            translateJob?.cancel()
        }
        runCatching { serviceScope.cancel() }
        runCatching { removeOverlay() }
        runCatching { removeControl() }
        runCatching {
            recognizer?.close()
            recognizer = null
            recognizerScript = null
        }
        runCatching { if (::translationEngine.isInitialized) translationEngine.close() }
        synchronized(translationCache) { translationCache.clear() }
        if (instanceRef === this) instanceRef = null
        floatingVisible = false
        realtimeEnabled = false
        runCatching {
            TranslatorStatus.update(connected = false, floating = false, realtime = false)
        }
    }

    // ------------------------------------------------------------------ public controls

    /** 설정 화면에서 호출. 아무 스레드에서나 안전합니다. */
    fun showFloatingFromApp() {
        mainHandler.post {
            guard("플로팅 켜기") {
                if (shuttingDown) return@guard
                showFloatingControl()
            }
        }
    }

    /** 설정 화면에서 호출. 아무 스레드에서나 안전합니다. */
    fun hideFloatingFromApp() {
        mainHandler.post {
            guard("플로팅 끄기") {
                if (shuttingDown) return@guard
                hideFloatingControl(showToast = false)
            }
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

            // 탭하면 번역, 끌면 **컨트롤 바 전체**가 옮겨집니다.
            // 옮길 대상(root)과 경계 계산에 쓰는 뷰가 같은지가 핵심입니다(v3.0.1 버그).
            attachDrag(
                handle = view.findViewById(R.id.btnTranslate),
                root = view,
                params = params
            ) { requestManualTranslation() }

            view.findViewById<View>(R.id.btnRealtime).setOnClickListener {
                guard("실시간 전환") { toggleRealtime() }
            }
            view.findViewById<View>(R.id.btnClearTranslations).setOnClickListener {
                guard("번역문 지우기") { clearTranslationsByUser() }
            }
            view.findViewById<View>(R.id.btnCloseControl).setOnClickListener {
                guard("플로팅 끄기") { hideFloatingControl(showToast = true) }
            }

            updateRealtimeChip()
            view.post {
                guard("첫 위치 정리") {
                    if (controlDragged) return@guard
                    val width = controlWidthPx(view)
                    val safe = safeArea().toBounds()
                    val edge = dp(EDGE_MARGIN_DP)
                    params.x = (safe.right - width - edge).coerceAtLeast(safe.left + edge)
                    clampToScreen(params, view)
                    safeUpdateViewLayout(view, params)
                }
            }
            true
        } catch (t: Throwable) {
            Log.e(TAG, "플로팅 컨트롤을 띄우지 못했습니다(오버레이 권한?)", t)
            toast(getString(R.string.permission_needed_overlay))
            false
        }
    }

    private fun removeControl() {
        snapAnimator?.cancel()
        snapAnimator = null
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

    /**
     * 번역 동그라미를 탭하면 [onTap] 을, 끌면 컨트롤 바를 옮깁니다.
     *
     * v3.0.1 은 옮길 때 `clampToScreen`·`snapToEdge`·`updateViewLayout` 에 컨트롤 바 전체
     * ([root])가 아니라 48dp 짜리 자식 버튼([handle])을 넘겼습니다. 그래서 창은 거의 따라오지
     * 않고 params 만 작은 버튼 크기로 잘려, 화면 밖으로 밀리거나 손을 떼면 엉뚱한 곳에 붙었습니다.
     * 이제 위치 계산·창 갱신은 언제나 [root] 하나를 기준으로 합니다.
     *
     * 터치 처리 안에서 나는 예외가 메인 스레드로 새어 나가면 프로세스가 종료되므로
     * 모든 분기를 try/catch 로 감쌉니다.
     */
    private fun attachDrag(
        handle: View,
        root: View,
        params: WindowManager.LayoutParams,
        onTap: () -> Unit
    ) {
        val tracker = DragTracker(ViewConfiguration.get(this).scaledTouchSlop.toFloat())
        val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
        var startX = 0
        var startY = 0

        handle.setOnClickListener { guard("번역 실행") { onTap() } }
        handle.setOnTouchListener { v, event ->
            try {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        snapAnimator?.cancel()
                        startX = params.x
                        startY = params.y
                        tracker.onDown(event.rawX, event.rawY, SystemClock.uptimeMillis())
                        v.isPressed = true
                    }

                    MotionEvent.ACTION_MOVE -> {
                        if (tracker.onMove(event.rawX, event.rawY)) {
                            if (!controlDragged) {
                                controlDragged = true
                                v.isPressed = false
                            }
                            val moved = FloatingControlPosition.dragTo(
                                start = FloatingControlPosition.Position(startX, startY),
                                dxPx = tracker.dxPx,
                                dyPx = tracker.dyPx,
                                bounds = safeArea().toBounds(),
                                widthPx = controlWidthPx(root),
                                heightPx = controlHeightPx(root),
                                marginPx = dp(EDGE_MARGIN_DP)
                            )
                            params.x = moved.x
                            params.y = moved.y
                            safeUpdateViewLayout(root, params)
                        }
                    }

                    MotionEvent.ACTION_UP -> {
                        v.isPressed = false
                        val gesture = tracker.onUp(
                            event.rawX,
                            event.rawY,
                            SystemClock.uptimeMillis(),
                            longPressTimeout
                        )
                        if (gesture == DragTracker.Gesture.DRAG) {
                            snapToEdge(params, root)
                        } else if (gesture == DragTracker.Gesture.TAP) {
                            v.performClick()
                        }
                    }

                    MotionEvent.ACTION_CANCEL -> {
                        v.isPressed = false
                        if (tracker.isDragging) snapToEdge(params, root)
                        tracker.reset()
                    }
                }
            } catch (t: Throwable) {
                // 끌기 도중 예외가 나도 프로세스를 살리고, 상태만 되돌립니다.
                Log.e(TAG, "플로팅 컨트롤 드래그 실패", t)
                tracker.reset()
                v.isPressed = false
                runCatching { clampToScreen(params, root) }
                runCatching { safeUpdateViewLayout(root, params) }
            }
            true
        }
    }

    /** 컨트롤 바 전체의 폭(px). 배치 전에는 예상값을 씁니다. */
    private fun controlWidthPx(root: View): Int =
        root.width.takeIf { it > 0 }
            ?: root.measuredWidth.takeIf { it > 0 }
            ?: dp(ESTIMATED_CONTROL_WIDTH_DP)

    /** 컨트롤 바 전체의 높이(px). 배치 전에는 예상값을 씁니다. */
    private fun controlHeightPx(root: View): Int =
        root.height.takeIf { it > 0 }
            ?: root.measuredHeight.takeIf { it > 0 }
            ?: dp(ESTIMATED_CONTROL_HEIGHT_DP)

    private fun Rect.toBounds(): FloatingControlPosition.Bounds =
        FloatingControlPosition.Bounds(left, top, right, bottom)

    /** 상태바·내비게이션바·컷아웃을 피해 컨트롤이 화면 안쪽에 머물도록 보정합니다. */
    private fun clampToScreen(params: WindowManager.LayoutParams, view: View) {
        val clamped = FloatingControlPosition.clamp(
            position = FloatingControlPosition.Position(params.x, params.y),
            bounds = safeArea().toBounds(),
            widthPx = controlWidthPx(view),
            heightPx = controlHeightPx(view),
            marginPx = dp(EDGE_MARGIN_DP)
        )
        params.x = clamped.x
        params.y = clamped.y
    }

    /** 손을 떼었을 때 가까운 쪽 가장자리로 부드럽게 붙입니다. */
    private fun snapToEdge(params: WindowManager.LayoutParams, view: View) {
        val bounds = safeArea().toBounds()
        val margin = dp(EDGE_MARGIN_DP)
        val width = controlWidthPx(view)
        val height = controlHeightPx(view)
        params.y = FloatingControlPosition.clampY(params.y, bounds, height, margin)
        val targetX = FloatingControlPosition.snapX(params.x, bounds, width, margin)
        if (targetX == params.x) {
            safeUpdateViewLayout(view, params)
            return
        }
        snapAnimator?.cancel()
        val animator = ValueAnimator.ofInt(params.x, targetX)
        snapAnimator = animator
        animator.duration = 180L
        animator.addUpdateListener { running ->
            // 애니메이터 콜백에서 난 예외도 메인 스레드로 나가면 프로세스가 종료됩니다.
            guard("자리 맞추기") {
                params.x = (running.animatedValue as? Int) ?: params.x
                safeUpdateViewLayout(view, params)
            }
        }
        try {
            animator.start()
        } catch (t: Throwable) {
            Log.e(TAG, "자리 맞추기 애니메이션을 시작하지 못했습니다", t)
            params.x = targetX
            safeUpdateViewLayout(view, params)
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
        } catch (t: Throwable) {
            Log.e(TAG, "번역 오버레이를 띄우지 못했습니다", t)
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

    /**
     * 화면 움직임이 멈춘 뒤(최대 [REALTIME_MAX_DEFER_MS]) 화면을 읽습니다.
     *
     * 이벤트마다 작업을 취소하고 새로 만드는 구조는 게임처럼 이벤트가 잦은 앱에서
     * (1) 디바운스가 끝없이 미뤄져 읽기가 아예 실행되지 않고 (2) 코루틴 객체만 쌓입니다.
     * 그래서 최대 대기 시간을 두고, 읽기 시작 간격은 [pacer] 가 관리합니다.
     */
    private fun scheduleRealtimeRead(immediate: Boolean = false) {
        if (!floatingVisible || !realtimeEnabled || shuttingDown) return
        val now = SystemClock.elapsedRealtime()
        pacer.onEvent(now)

        if (captureInFlight) {
            // 스크린샷을 찍는 중이면 취소하지 않습니다. 캡처가 끝난 뒤 한 번만 다시 읽습니다.
            // (취소하면 숨긴 오버레이가 그대로 남고 비트맵이 새어 나갑니다.)
            readAfterCapture = true
            return
        }

        realtimeJob?.cancel()
        realtimeJob = serviceScope.launch {
            try {
                if (!immediate) {
                    val startedAt = SystemClock.elapsedRealtime()
                    while (true) {
                        val nowMs = SystemClock.elapsedRealtime()
                        val quiet = nowMs - pacer.lastEventAtMs
                        val deferred = nowMs - startedAt
                        if (quiet >= REALTIME_DEBOUNCE_MS || deferred >= REALTIME_MAX_DEFER_MS) break
                        delay((REALTIME_DEBOUNCE_MS - quiet).coerceIn(60L, 200L))
                    }
                }
                val wait = pacer.remainingIntervalMs(SystemClock.elapsedRealtime())
                if (wait > 0) delay(wait)
                if (shuttingDown || !floatingVisible || !realtimeEnabled) return@launch
                readAndTranslate(manual = false)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.e(TAG, "실시간 읽기 실패", t)
            }
        }
    }

    private fun requestManualTranslation() {
        guard("수동 번역 요청") {
            if (shuttingDown) return@guard
            if (!floatingVisible) {
                showFloatingControl()
                return@guard
            }
            // 이미 번역 중이면 탭 연타로 작업이 쌓이지 않게 돌려보냅니다(동그라미가 도는 중).
            if (translateJob?.isActive == true) return@guard
            realtimeJob?.cancel()
            translateJob = serviceScope.launch {
                try {
                    readAndTranslate(manual = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Log.e(TAG, "수동 번역 작업 실패", t)
                }
            }
        }
    }

    /**
     * 지금 화면을 읽어 번역하고 원문 자리에 그립니다.
     *
     * v3.0.3: **어떤 경우에도** 이 함수는 [readBudget] 의 전체 상한(30초) 안에 끝나고,
     * `finally` 에서 진행 표시(로딩 스피너)를 반드시 내립니다. v3.0.2 까지는 ML Kit 호출에
     * 상한이 없어, 모델 다운로드가 멈추면 스피너가 영원히 돌고 잠금이 풀리지 않아 다시 눌러도
     * 같은 자리에서 기다렸습니다.
     * @param manual 사용자가 동그라미를 눌렀을 때(true) — 항상 스크린샷 OCR까지 확인합니다.
     */
    private suspend fun readAndTranslate(manual: Boolean) {
        workMutex.withLock {
            if (shuttingDown) return
            val startedAt = SystemClock.elapsedRealtime()
            pacer.onReadStart(startedAt)
            var usedOcr = false
            try {
                setControlBusy(true)
                // 안전망: 단계 상한의 합이 전체 상한보다 커도, 어떤 단계가 응답하지 않아도
                // 이 시간이면 끝내고 finally 에서 로딩을 내립니다.
                val usedOcrNow = withTimeoutOrNull(readBudget.overall) {
                    readScreen(manual, startedAt)
                }
                if (usedOcrNow == null) {
                    Log.w(TAG, "읽기·번역이 ${readBudget.overall}ms 안에 끝나지 않아 중단했습니다")
                    if (manual) toast(getString(R.string.read_timeout))
                } else {
                    usedOcr = usedOcrNow
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                // Exception 뿐 아니라 OutOfMemoryError 까지 막습니다.
                // 여기서 빠져나가면 접근성 서비스 프로세스가 그대로 종료됩니다.
                Log.e(TAG, "화면 읽기/번역 실패", t)
                if (t is OutOfMemoryError) recoverFromOutOfMemory()
                if (manual) toast(getString(R.string.ocr_failed))
            } finally {
                guard("진행 표시 정리") { setControlBusy(false) }
                pacer.onReadFinished(SystemClock.elapsedRealtime() - startedAt, usedOcr)
                if (readAfterCapture) {
                    readAfterCapture = false
                    mainHandler.post { guard("이어 읽기") { scheduleRealtimeRead() } }
                }
            }
        }
    }

    /**
     * 화면 한 번 읽기: 노드 수집 → 필요한 경우 스크린샷 OCR → 번역문 그리기.
     * 전체 시간 상한·진행 표시·잠금은 [readAndTranslate] 가 맡고, 이 함수는 한 번의 내용만 담당합니다.
     * @return 스크린샷 OCR 을 썼으면 true.
     */
    private suspend fun readScreen(manual: Boolean, startedAt: Long): Boolean {
        var usedOcr = false
        val screen = screenSize()
        val safe = safeArea()
        val screenRect = Rect(0, 0, screen.x, screen.y)
        val minBlockSize = dp(MIN_BLOCK_SIZE_DP)

        val root = runCatching { rootInActiveWindow }.getOrNull()

        // 지금 맨 앞의 창이 내 앱(설정 화면)이면 번역할 것이 없습니다.
        // 그대로 두면 내 앱 화면을 스크린샷으로 찍어 OCR·모델 다운로드를 돌리게 됩니다.
        if (root != null && runCatching { root.packageName?.toString() }.getOrNull() == packageName) {
            if (manual) toast(getString(R.string.manual_on_own_screen))
            return usedOcr
        }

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
                    minBlockSizePx = minBlockSize,
                    maxNodes = if (manual) MANUAL_MAX_NODES else AUTO_MAX_NODES
                )
            }
        }
        nodeBlocks = ScreenBlockMerger.toLines(nodeBlocks, screen.x)

        val nodeChars = nodeBlocks.sumOf { it.text.length }
        val wantsOcr = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            (manual || nodeBlocks.isEmpty() || nodeChars < NODE_TEXT_MIN_CHARS)

        var blocks = nodeBlocks
        if (wantsOcr) {
            // 간격·메모리 여유·실패 물러서기를 확인하고, 비트맵은 항상 회수합니다.
            val ocrResult = ocrBlocks(manual, screen, safe, minBlockSize, startedAt)
            if (ocrResult != null) {
                usedOcr = true
                if (ocrResult.isNotEmpty()) {
                    blocks = ScreenBlockMerger.mergeWithOcr(nodeBlocks, ocrResult)
                }
            }
        }

        blocks = blocks.take(MAX_TRANSLATION_BLOCKS)
        if (blocks.isEmpty()) {
            if (manual) toast(getString(R.string.no_text_found))
            return usedOcr
        }

        val signature = ScreenTextReader.normalize(blocks.joinToString("\u0001") { it.text })
        if (!manual) {
            if (signature == lastScreenSignature && overlayHasTranslations()) {
                // 같은 화면: 다음 읽기 간격을 늘려 물러섭니다.
                pacer.onSameScreen()
                return usedOcr
            }
            val suppressed = suppressedSignature
            if (suppressed != null &&
                ScreenTextFilter.similarity(signature, suppressed) >= SAME_SCREEN_SIMILARITY
            ) {
                pacer.onSameScreen()
                return usedOcr
            }
        }

        lastScreenSignature = signature
        pacer.onNewScreen()
        suppressedSignature = null

        showTranslations(blocks, manual, startedAt)
        return usedOcr
    }

    /**
     * 메모리 부족에서 복구합니다. 화면 전체를 덮는 오버레이 창을 먼저 닫아 큰 버퍼를 돌려주고,
     * 번역 캐시를 비우고, 다음 읽기 간격을 늘립니다.
     */
    private fun recoverFromOutOfMemory() {
        synchronized(translationCache) { translationCache.clear() }
        removeOverlay()
        pacer.onSameScreen()
        pacer.onSameScreen()
        Log.w(TAG, "메모리 부족에서 복구: 오버레이를 닫고 번역 캐시를 비웠습니다")
    }

    /**
     * 화면 블록에 번역문을 입혀 원문 자리에 그립니다.
     *
     * v3.1.0: **모델 다운로드를 기다리지 않습니다.** 기기 안 모델이 있는지만 짧게(최대 2초)
     * 확인하고, 없으면 인터넷 번역으로 곧바로 넘어갑니다. 미번역 블록은 구분자로 묶어 한 요청에
     * 최대 18블록씩 보내므로, 90블록짜리 화면도 왕복 5번(1초 내외)으로 끝납니다.
     */
    private suspend fun showTranslations(
        blocks: List<ScreenBlock>,
        manual: Boolean,
        startedAt: Long
    ) {
        val source = AppPrefs.getSourceLanguage(this)

        val view = ensureOverlay()
        if (view == null) {
            if (manual) toast(getString(R.string.permission_needed_overlay))
            return
        }

        val items = blocks.map { TranslationOverlayView.Item(it.text, Rect(it.rect)) }
        val generation = view.setItems(items)

        // 1) 이미 번역해 둔 문구는 요청 없이 바로 채웁니다(목록·반복 UI에서 즉시 표시).
        var drawn = 0
        val pending = ArrayList<Int>()
        for (index in items.indices) {
            val cached = cachedTranslation(source, items[index].original)
            if (cached == null) {
                pending.add(index)
                continue
            }
            val applied = withContext(Dispatchers.Main.immediate) {
                view.updateTranslation(generation, index, cached)
            }
            if (!applied) return
            drawn++
        }
        if (pending.isEmpty()) return

        // 2) 기기 안 모델 확인은 '짧게'만. 없으면 다운로드를 기다리지 않고 온라인 번역으로 갑니다.
        val offlineReady = quickOfflineCheck(source, startedAt)

        // 3) 남은 블록을 묶어 번역합니다(기본 디스패처 → 메인 스레드는 그리기만).
        //    묶음 하나가 끝날 때마다 그 블록들을 바로 그려서, 90블록짜리 화면도 앞부분부터 보입니다.
        val appliedFlags = BooleanArray(pending.size)
        val applyChunk: suspend (List<Int>, List<Result<String>>) -> Unit =
            applyChunk@{ indices, chunkResults ->
                for ((slot, pendingSlot) in indices.withIndex()) {
                    if (pendingSlot !in pending.indices || appliedFlags[pendingSlot]) continue
                    if (!view.isCurrent(generation)) return@applyChunk
                    val translated = chunkResults.getOrNull(slot)?.getOrNull()
                        ?.takeIf { it.isNotBlank() }
                        ?: continue
                    val blockIndex = pending[pendingSlot]
                    cacheTranslation(source, items[blockIndex].original, translated)
                    val applied = withContext(Dispatchers.Main.immediate) {
                        view.updateTranslation(generation, blockIndex, translated)
                    }
                    if (!applied) return@applyChunk
                    appliedFlags[pendingSlot] = true
                    drawn++
                }
            }

        val results = withContext(Dispatchers.Default) {
            readBudget.withStageBudget(
                TranslationBudget.Stage.BATCH,
                elapsedSince(startedAt)
            ) {
                translationEngine.translateBatch(
                    pending.map { items[it].original },
                    source,
                    TranslateLanguage.KOREAN,
                    applyChunk
                )
            }
        }
        // 콜백을 거치지 않은 결과가 남아 있으면(엔진이 콜백을 부르지 않은 경우) 반영합니다.
        if (results != null) {
            withContext(Dispatchers.Default) {
                applyChunk(pending.indices.toList(), results)
            }
        }

        val failed = appliedFlags.count { !it }
        if (failed > 0) {
            Log.w(TAG, "번역하지 못한 블록 $failed/${pending.size} (기기 안 모델: $offlineReady)")
        }

        if (drawn == 0) {
            // 인터넷도 안 되고 기기 안 모델도 없으면 원인을 한 줄로 알려 줍니다.
            if (!offlineReady || results == null) {
                notifyTranslationUnavailable()
            } else if (manual) {
                toast(getString(R.string.translate_failed))
            }
        }
    }

    /**
     * 기기 안 모델이 있는지만 **짧게** 확인합니다(모델 단계 예산, 기본 2초).
     * 응답이 없거나 모델이 없으면 false — 곧바로 온라인 번역으로 진행하며 다운로드는 시도하지
     * 않습니다(다운로드는 사용자가 설정 화면에서 직접 누를 때만).
     */
    private suspend fun quickOfflineCheck(source: String, startedAt: Long): Boolean {
        val ready = readBudget.withStageBudget(
            TranslationBudget.Stage.MODEL,
            elapsedSince(startedAt)
        ) {
            runCatching {
                translationEngine.isModelDownloaded(source, TranslateLanguage.KOREAN)
            }.getOrDefault(false)
        }
        return ready == true
    }

    /** 인터넷 번역도, 기기 안 모델도 없어 번역문을 하나도 그리지 못했을 때의 안내. */
    private fun notifyTranslationUnavailable() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastUnavailableNoticeAtMs < UNAVAILABLE_NOTICE_INTERVAL_MS) return
        lastUnavailableNoticeAtMs = now
        toast(getString(R.string.online_translate_failed))
    }

    /** 같은 문구를 여러 번 번역하지 않도록 캐시에서 꺼냅니다. */
    private fun cachedTranslation(source: String, text: String): String? =
        synchronized(translationCache) { translationCache[cacheKey(source, text)] }

    private fun cacheTranslation(source: String, text: String, translated: String) {
        synchronized(translationCache) { translationCache[cacheKey(source, text)] = translated }
    }

    private fun cacheKey(source: String, text: String): String = "$source|${text.trim()}"

    private suspend fun recognizeBlocks(
        bitmap: Bitmap,
        screen: Point,
        safe: Rect,
        minBlockSize: Int,
        startedAt: Long
    ): List<ScreenBlock> {
        val script = Languages.optionForTag(AppPrefs.getSourceLanguage(this)).ocrScript
        // 문자 인식도 예산(기본 8초) 안에서만 기다립니다. 응답이 없으면 OCR 없이 진행합니다.
        val result = readBudget.withStageBudget(
            TranslationBudget.Stage.OCR,
            elapsedSince(startedAt)
        ) {
            recognizerFor(script).process(InputImage.fromBitmap(bitmap, 0)).await()
        } ?: run {
            Log.w(TAG, "문자 인식이 예산 안에 끝나지 않아 건너뜁니다")
            return emptyList()
        }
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

    /** 스크린샷 결과. [bitmap] 이 null 이면 실패이고 [errorCode] 가 원인입니다(0 = 알 수 없음). */
    private class CaptureOutcome(val bitmap: Bitmap?, val errorCode: Int)

    /**
     * 노드 글자가 부족한 화면(게임·이미지·웹툰·캔버스)을 스크린샷 OCR 로 보완합니다.
     *
     * @return null 이면 "시도하지 않음"(간격 제한·메모리 부족), 빈 목록이면 "시도했지만 글자 없음".
     */
    private suspend fun ocrBlocks(
        manual: Boolean,
        screen: Point,
        safe: Rect,
        minBlockSize: Int,
        startedAt: Long
    ): List<ScreenBlock>? {
        val now = SystemClock.elapsedRealtime()
        if (!screenshotBudget.shouldCapture(now, manual)) {
            Log.d(TAG, "스크린샷 간격 제한으로 OCR 생략 (manual=$manual)")
            return null
        }
        if (!BitmapMemory.canAllocate(
                availableBytes = BitmapMemory.availableHeapBytes(),
                widthPx = screen.x,
                heightPx = screen.y
            )
        ) {
            // 할당하면 OutOfMemoryError 로 프로세스가 죽을 수 있는 상황: OCR 만 건너뜁니다.
            Log.w(TAG, "힙 여유 부족으로 OCR 생략 (${screen.x}x${screen.y})")
            return null
        }

        screenshotBudget.recordAttempt(now)
        var bitmap: Bitmap? = null
        return try {
            // 캡처는 취소되지 않는 구간에서 합니다. 게임처럼 이벤트가 잦은 앱에서는 캡처 도중
            // 취소가 잦은데, 그때 숨긴 오버레이가 돌아오지 않고 비트맵이 새어 나갔습니다.
            val outcome = withContext(NonCancellable) { captureScreen() }
            val shot = outcome.bitmap
            if (shot == null) {
                screenshotBudget.recordFailure(SystemClock.elapsedRealtime(), outcome.errorCode)
                return emptyList()
            }
            bitmap = shot
            screenshotBudget.recordSuccess()
            coroutineContext.ensureActive()
            // 문자 인식도 메인 스레드가 아니라 기본 디스패처에서(게임과 함께 쓸 때 UI 스레드를 비워 둡니다).
            withContext(Dispatchers.Default) {
                recognizeBlocks(shot, screen, safe, minBlockSize, startedAt)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "스크린샷 OCR 실패", t)
            emptyList()
        } finally {
            bitmap?.let { runCatching { it.recycle() } }
        }
    }

    /**
     * OCR용 스크린샷. 내 오버레이·컨트롤을 잠깐 숨기고 원래 화면만 찍습니다(API 30+).
     *
     * 숨김 → 대기 → 캡처 → 되돌리기를 하나의 finally 로 묶어, 도중에 취소되거나 예외가 나도
     * 숨긴 창이 그대로 남지 않게 합니다(v3.0.0 에서 컨트롤이 사라져 멈춘 것처럼 보이던 버그).
     */
    private suspend fun captureScreen(): CaptureOutcome {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return CaptureOutcome(null, 0)
        // 종료 중이거나 플로팅이 꺼졌으면 화면을 가리지 않습니다.
        if (shuttingDown || !floatingVisible) return CaptureOutcome(null, 0)

        val control = controlView
        val overlay = overlayView
        val controlVisibility = control?.visibility
        val overlayVisibility = overlay?.visibility
        captureInFlight = true
        try {
            control?.visibility = View.INVISIBLE
            overlay?.visibility = View.INVISIBLE
            delay(HIDE_BEFORE_CAPTURE_MS)
            return withTimeoutOrNull(CAPTURE_TIMEOUT_MS) { takeScreenshotBitmap() }
                ?: CaptureOutcome(null, SCREENSHOT_TIMEOUT)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "스크린샷 준비 실패", t)
            return CaptureOutcome(null, 0)
        } finally {
            captureInFlight = false
            runCatching { if (control != null) control.visibility = controlVisibility ?: View.VISIBLE }
            runCatching { if (overlay != null) overlay.visibility = overlayVisibility ?: View.VISIBLE }
        }
    }

    /**
     * 스크린샷을 ARGB_8888 비트맵으로 받아옵니다.
     *
     * 받은 비트맵의 주인을 한 곳에서 정합니다. 소비자에게 전달되면 소비자가 회수하고,
     * 그 전에 요청이 취소·타임아웃되면 여기서 바로 회수합니다. v3.0.0 은 이 경로가 없어
     * 취소된 캡처마다 화면 전체 비트맵(태블릿 약 25.6MB)을 잰 채로 두었습니다.
     */
    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun takeScreenshotBitmap(): CaptureOutcome = suspendCancellableCoroutine { cont ->
        val holder = AtomicReference<Bitmap?>(null)
        cont.invokeOnCancellation { holder.getAndSet(null)?.let { runCatching { it.recycle() } } }

        val callback = object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                val buffer = screenshot.hardwareBuffer
                var bitmap: Bitmap? = null
                try {
                    val wrapped = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                    bitmap = try {
                        wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                    } finally {
                        runCatching { wrapped?.recycle() }
                    }
                } catch (t: Throwable) {
                    // OutOfMemoryError 까지 여기서 막습니다. 콜백에서 빠져나가면 프로세스가 죽습니다.
                    Log.e(TAG, "스크린샷 비트맵 변환 실패", t)
                    bitmap = null
                } finally {
                    runCatching { buffer.close() }
                }

                val shot = bitmap
                if (shot == null) {
                    if (cont.isActive) cont.resume(CaptureOutcome(null, 0))
                    return
                }
                holder.set(shot)
                if (cont.isActive) {
                    cont.resume(CaptureOutcome(shot, 0))
                } else {
                    holder.getAndSet(null)?.let { runCatching { it.recycle() } }
                }
            }

            override fun onFailure(errorCode: Int) {
                Log.w(TAG, "takeScreenshot 실패: $errorCode")
                if (cont.isActive) cont.resume(CaptureOutcome(null, errorCode))
            }
        }

        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, callback)
        } catch (t: Throwable) {
            Log.e(TAG, "takeScreenshot 호출 실패", t)
            if (cont.isActive) cont.resume(CaptureOutcome(null, 0))
        }
    }

    /**
     * 진행 표시(로딩 스피너)를 켜고 끕니다. 어떤 스레드에서 불러도 **항상 메인 스레드에서**
     * 실행되도록 맞춥니다(v3.0.3). 창(view) 조작을 다른 스레드에서 하면 예외로 프로세스가
     * 종료될 수 있고, 그 예외가 finally 를 막으면 스피너가 켜진 채로 남습니다.
     */
    private fun setControlBusy(value: Boolean) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            applyControlBusy(value)
        } else {
            mainHandler.post { guard("진행 표시") { applyControlBusy(value) } }
        }
    }

    private fun applyControlBusy(value: Boolean) {
        val root = controlView ?: return
        root.findViewById<ProgressBar>(R.id.progressFloating)?.visibility =
            if (value) View.VISIBLE else View.GONE
        root.findViewById<View>(R.id.ivFloatingIcon)?.alpha = if (value) 0.2f else 1f
    }

    /** 예산 계산용 경과 시간(ms). */
    private fun elapsedSince(startedAt: Long): Long =
        SystemClock.elapsedRealtime() - startedAt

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
            guard("안내 문구") {
                Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * 화면 조작·콜백에서 예외가 새어 나가 프로세스가 종료되는 것을 막는 공통 감싸개.
     * (이 함수가 아니라면 예외가 메인 스레드로 올라가 앱이 통째로 꺼집니다.)
     */
    private inline fun guard(what: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            Log.e(TAG, "$what 중 오류(서비스는 유지)", t)
        }
    }
}
