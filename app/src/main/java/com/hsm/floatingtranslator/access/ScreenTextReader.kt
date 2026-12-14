package com.hsm.floatingtranslator.access

import android.graphics.Rect
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 현재 화면의 접근성 트리에서 **글자 블록과 그 화면 좌표**를 수집합니다.
 *
 * 제자리(in-place) 번역의 첫 번째 출처입니다. 스크린샷 없이 즉시 읽을 수 있어 실시간 모드의
 * 기본 경로로 쓰고, 이미지·웹툰·캔버스처럼 노드가 부족한 화면만 OCR([com.hsm.floatingtranslator.ocr])
 * 로 보완합니다.
 *
 * 수집 규칙:
 * - 내 앱(플로팅 컨트롤·오버레이) 노드는 제외합니다.
 * - 비밀번호 입력란은 읽지 않습니다.
 * - 브라우저 주소창(`url_bar`·`omnibox` 등)과 URL 문자열은 제외합니다.
 * - 상태바·내비게이션바 영역에 완전히 들어간 블록은 제외합니다.
 * - 자식이 글자를 가진 부모 노드는 건너뛰어(리프 노드만) 같은 글자를 두 번 그리지 않습니다.
 * - 이미 한국어이거나 숫자·기호뿐인 블록은 번역 대상에서 뺍니다.
 */
object ScreenTextReader {

    private const val TAG = "ScreenTextReader"

    /** 너무 깊거나 큰 트리에서 멈추기 위한 안전장치(기본값). */
    const val DEFAULT_MAX_NODES = 2_500

    /** 한 번에 모으는 블록 상한(병합 전). */
    private const val MAX_BLOCKS = 160

    /** 블록 하나의 글자 상한. 아주 긴 웹뷰 문단이 통째로 한 블록이 되는 것을 막습니다. */
    private const val MAX_BLOCK_CHARS = 240

    /** 화면의 이 비율보다 넓은 노드는 컨테이너로 보고 건너뜁니다. */
    private const val MAX_COVERAGE_RATIO = 0.85f

    /**
     * @param screen          화면 전체 영역(0,0 기준).
     * @param contentTop      상태바 아래 = 번역을 그릴 수 있는 위쪽 경계.
     * @param contentBottom   내비게이션바 위 = 번역을 그릴 수 있는 아래쪽 경계.
     * @param minBlockSizePx  이보다 작은 사각형은 글자로 보지 않습니다.
     * @param maxNodes        순회할 노드 상한. 게임처럼 트리가 큰 앱에서 IPC 가 몰리지 않게 합니다.
     */
    fun collectBlocks(
        root: AccessibilityNodeInfo?,
        ownPackage: String,
        screen: Rect,
        contentTop: Int,
        contentBottom: Int,
        minBlockSizePx: Int,
        maxNodes: Int = DEFAULT_MAX_NODES
    ): List<ScreenBlock> {
        if (root == null) return emptyList()

        val out = ArrayList<ScreenBlock>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        val screenArea = screen.width().toLong() * screen.height().coerceAtLeast(1)

        while (queue.isNotEmpty() && visited < maxNodes && out.size < MAX_BLOCKS) {
            val node = queue.removeFirst()
            visited++

            val packageName = runCatching { node.packageName?.toString() }.getOrNull()
            if (packageName == ownPackage) continue
            if (!runCatching { node.isVisibleToUser }.getOrDefault(false)) continue

            val urlBar = ScreenTextFilter.isUrlBarId(
                runCatching { node.viewIdResourceName }.getOrNull()
            )
            val password = isPasswordField(node)

            if (!urlBar && !password && !hasTextChild(node)) {
                val raw = nodeText(node)?.trim().orEmpty()
                if (raw.isNotEmpty()) {
                    val rect = Rect()
                    val hasBounds = try {
                        node.getBoundsInScreen(rect)
                        true
                    } catch (e: Exception) {
                        false
                    }
                    if (hasBounds &&
                        rect.width() >= minBlockSizePx &&
                        rect.height() >= minBlockSizePx &&
                        rect.bottom > contentTop &&
                        rect.top < contentBottom &&
                        Rect.intersects(rect, screen)
                    ) {
                        val area = rect.width().toLong() * rect.height()
                        val coverage = area.toFloat() / screenArea.toFloat()
                        if (coverage <= MAX_COVERAGE_RATIO) {
                            val line = ScreenTextFilter.cleanLine(raw.take(MAX_BLOCK_CHARS))
                            if (line.length >= ScreenTextFilter.MIN_LINE_LENGTH &&
                                !ScreenTextFilter.looksLikeUrl(line) &&
                                ScreenTextFilter.isTranslatable(line)
                            ) {
                                if (rect.intersect(screen)) {
                                    out.add(ScreenBlock(line, rect))
                                }
                            }
                        }
                    }
                }
            }

            val childCount = runCatching { node.childCount }.getOrDefault(0)
            for (index in 0 until childCount) {
                runCatching { node.getChild(index) }.getOrNull()?.let { queue.add(it) }
            }
        }

        return ScreenBlockMerger.dedupe(out)
    }

    private fun nodeText(node: AccessibilityNodeInfo): String? {
        val text = runCatching { node.text?.toString() }.getOrNull()
        if (!text.isNullOrBlank()) return text
        return runCatching { node.contentDescription?.toString() }.getOrNull()
    }

    /** 보이는 자식이 이미 글자를 갖고 있으면 이 노드는 컨테이너로 보고 건너뜁니다. */
    private fun hasTextChild(node: AccessibilityNodeInfo): Boolean {
        val childCount = runCatching { node.childCount }.getOrDefault(0)
        for (index in 0 until childCount) {
            val child = runCatching { node.getChild(index) }.getOrNull() ?: continue
            val visible = runCatching { child.isVisibleToUser }.getOrDefault(false)
            if (visible && !nodeText(child).isNullOrBlank()) return true
        }
        return false
    }

    private fun isPasswordField(node: AccessibilityNodeInfo): Boolean = try {
        node.isPassword
    } catch (e: Exception) {
        Log.w(TAG, "Unable to inspect node", e)
        false
    }

    /** Collapses whitespace so two reads of the same screen compare equal. */
    fun normalize(text: String): String = text.replace(Regex("\\s+"), " ").trim()
}
