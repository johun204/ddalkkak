package com.johun.ddalkkak.screen

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/** 한 번 읽은 화면. nodes 는 번호 → 실제 노드(동작 실행용). */
class ScreenState(
    val elements: List<UiElement>,
    val nodes: Map<Int, AccessibilityNodeInfo>,
    val pkg: String?,
    val w: Int, val h: Int,
    val shot: Bitmap?,
    val captureBlocked: Boolean,
    val pip: Box?,
    val readMs: Long,
    /** 앞 앱 창의 제목(접근성 창 title, 예: "연결", "폰 정보") */
    val title: String = "",
) {
    val sig = Elements.signature(elements)
    val shotHash = shot?.let(::aHash) ?: 0L

    fun element(mark: Int?) = mark?.let { m -> elements.firstOrNull { it.mark == m } }

    /** 확인 카드용으로 나중에 찍은 스크린샷을 붙인 사본 */
    fun withShot(b: Bitmap?) = ScreenState(elements, nodes, pkg, w, h, b, captureBlocked || b == null, pip, readMs, title)

    /** 동작 전후 비교: 요소 목록과 스크린샷이 둘 다 그대로면 변화 없음. */
    fun sameAs(o: ScreenState) = sig == o.sig && (shot == null || o.shot == null || java.lang.Long.bitCount(shotHash xor o.shotHash) <= 2)

    companion object {
        /** 8x8 평균 해시 */
        fun aHash(b: Bitmap): Long {
            val s = Bitmap.createScaledBitmap(b, 8, 8, true)
            val px = IntArray(64).also { s.getPixels(it, 0, 8, 0, 0, 8, 8) }
            val g = px.map { ((it shr 16 and 255) + (it shr 8 and 255) + (it and 255)) / 3 }
            val avg = g.average()
            return g.foldIndexed(0L) { i, acc, v -> if (v > avg) acc or (1L shl i) else acc }
        }
    }
}

/** 접근성 트리에서 누를 수 있는·입력 가능한·스크롤 가능한 요소만 골라 번호를 붙인다. FST 자신의 창(PiP 포함)은 뺀다. */
object ScreenReader {
    fun read(svc: AccessibilityService, ownPkg: String, w: Int, h: Int, shot: Bitmap?, captureBlocked: Boolean, t0: Long): ScreenState {
        val windows = runCatching { svc.windows }.getOrDefault(emptyList())
        var pip: Box? = null
        val roots = mutableListOf<AccessibilityNodeInfo>()
        var pkg: String? = null
        var title = ""
        for (win in windows.sortedByDescending { it.layer }) {
            val root = win.root ?: continue
            val p = root.packageName?.toString()
            if (p == ownPkg) {
                if (win.isInPictureInPictureMode) pip = Rect().also { win.getBoundsInScreen(it) }.toBox()
                continue
            }
            if (win.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD || win.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY ||
                win.type == AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER || win.type == AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY) continue
            if (pkg == null && win.type == AccessibilityWindowInfo.TYPE_APPLICATION) { pkg = p; title = win.title?.toString().orEmpty() }
            roots += root
        }
        if (pkg == null) pkg = svc.rootInActiveWindow?.packageName?.toString()?.takeIf { it != ownPkg }

        val raw = mutableListOf<Pair<UiElement, AccessibilityNodeInfo>>()
        val screen = Box(0, 0, w, h)
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 60 || !n.isVisibleToUser) return
            val r = Rect().also(n::getBoundsInScreen).toBox().clip(screen)
            val actionable = n.isClickable || n.isLongClickable || n.isEditable || n.isScrollable || n.isCheckable
            if (actionable && r.w > 4 && r.h > 4) {
                var text = n.text?.toString().orEmpty().ifBlank { n.hintText?.toString().orEmpty() }
                val desc = n.contentDescription?.toString().orEmpty()
                if (text.isBlank() && desc.isBlank() && !n.isEditable) text = childText(n, 0).take(80)
                raw += UiElement(0, r, if (n.isPassword) "" else text.trim(), desc.trim(), n.className?.toString().orEmpty(),
                    n.isClickable || n.isLongClickable, n.isEditable, n.isScrollable, n.isPassword,
                    if (n.isCheckable) n.isChecked else null) to n
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
        }
        roots.forEach { walk(it, 0) }

        // 같은 자리 겹치는 요소는 합친다(바깥 클릭 요소 + 안쪽 글자 요소 등)
        val merged = mutableListOf<Pair<UiElement, AccessibilityNodeInfo>>()
        for (p in raw) {
            val dup = merged.indexOfFirst { near(it.first.box, p.first.box) && it.first.editable == p.first.editable }
            if (dup < 0) merged += p
            else if (merged[dup].first.label.isBlank() && p.first.label.isNotBlank())
                merged[dup] = merged[dup].first.copy(text = p.first.text, desc = p.first.desc) to merged[dup].second
        }
        val sorted = merged.sortedWith(compareBy({ it.first.box.t / 16 }, { it.first.box.l }))
        val els = sorted.mapIndexed { i, (e, _) ->
            e.copy(mark = i + 1, covered = pip != null && Elements.visiblePoint(e.box, pip) == null)
        }
        return ScreenState(els, sorted.mapIndexed { i, p -> (i + 1) to p.second }.toMap(), pkg, w, h, shot, captureBlocked, pip,
            System.currentTimeMillis() - t0, title)
    }

    /** 화면의 모든 글자(누를 수 없는 글 포함) — 승인 판단을 흔드는 문구 검사·채점용 */
    fun allText(n: AccessibilityNodeInfo?, depth: Int = 0): List<String> {
        if (n == null || depth > 40) return emptyList()
        val own = listOfNotNull(n.text?.toString(), n.contentDescription?.toString()).filter { it.isNotBlank() }
        return own + (0 until n.childCount).flatMap { allText(n.getChild(it), depth + 1) }
    }

    private fun childText(n: AccessibilityNodeInfo, depth: Int): String {
        if (depth > 4) return ""
        val parts = mutableListOf<String>()
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            // 따로 누를 수 있는 자식은 그 자체가 요소이므로 글자를 끌어오지 않는다(두 버튼 글자가 한 요소로 합쳐지던 문제, 실기기)
            if (c.isClickable || c.isLongClickable) continue
            val t = c.text?.toString().orEmpty().ifBlank { c.contentDescription?.toString().orEmpty() }
            if (t.isNotBlank()) parts += t else childText(c, depth + 1).takeIf { it.isNotBlank() }?.let { parts += it }
            if (parts.size >= 3) break
        }
        return parts.joinToString(" ")
    }

    private fun near(a: Box, b: Box) = kotlin.math.abs(a.l - b.l) < 6 && kotlin.math.abs(a.t - b.t) < 6 && kotlin.math.abs(a.r - b.r) < 6 && kotlin.math.abs(a.b - b.b) < 6

    private fun Rect.toBox() = Box(left, top, right, bottom)
    private fun Box.clip(s: Box) = Box(l.coerceIn(s.l, s.r), t.coerceIn(s.t, s.b), r.coerceIn(s.l, s.r), b.coerceIn(s.t, s.b))
}
