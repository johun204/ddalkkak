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
    /** 누를 수 없는 일반 글자(영상 제목·계산 결과·본문). 요소 이름과 겹치는 것은 뺀다 */
    val texts: List<String> = emptyList(),
    /** 화면 위쪽(5분의 1)의 첫 일반 글자 — 창 제목이 없을 때의 제목. 아래쪽 글자(작은 플레이어의 "동영상 플레이어", 영상 길이)를 제목으로 넘겨 AI 가 착각했다(12-23) */
    val heading: String? = null,
) {
    val sig = Elements.signature(elements)
    val shotHash = shot?.let(::aHash) ?: 0L

    fun element(mark: Int?) = mark?.let { m -> elements.firstOrNull { it.mark == m } }

    /** 확인 카드용으로 나중에 찍은 스크린샷을 붙인 사본 */
    fun withShot(b: Bitmap?) = ScreenState(elements, nodes, pkg, w, h, b, captureBlocked || b == null, pip, readMs, title, texts, heading)

    /** 폰 안에서 읽은 글자를 항목으로 더한 사본(앱이 내용을 주지 않는 화면) */
    fun withWords(words: List<Ocr.Word>, shapes: List<Ocr.Word> = emptyList()) = if (words.isEmpty() && shapes.isEmpty()) this else Ocr.add(elements, words, h, shapes).let { (els, plain) -> ScreenState(els, nodes, pkg, w, h, shot, captureBlocked, pip, readMs, title, texts + plain, heading) }

    /** 화면에 보이는 모든 글자(요소 이름 + 일반 글자) */
    val allLabels get() = elements.map { it.label } + texts

    /** AI 에 주는 화면: 요소 목록 + 일반 글자 */
    fun describe() = Elements.compact(elements, w, h) + Elements.textLines(texts) + (pip?.takeIf { it.w > w / 6 }?.let {
        "\n작은 창(다른 앱 영상)이 화면 " + (if (it.cx > w / 2) "오른쪽 " else "왼쪽 ") + (if (it.cy > h / 2) "아래" else "위") + "를 가리고 있음: 그 밑의 버튼은 위 목록에 없다. 필요한 버튼이 안 보이면 movepip"
    } ?: "")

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
    /** 앱이 접근성 글자에 흘린 내부 식별자(카톡 목록의 "a541b310-1b1d-…") — 화면에 보이는 글자가 아니다 */
    private val ID_LIKE = Regex("[0-9a-fA-F-]{20,}")

    fun read(svc: AccessibilityService, ownPkg: String, w: Int, h: Int, shot: Bitmap?, captureBlocked: Boolean, t0: Long): ScreenState {
        val windows = runCatching { svc.windows }.getOrDefault(emptyList())
        var pip: Box? = null
        val roots = mutableListOf<Pair<AccessibilityNodeInfo, Boolean>>() // (창, 일반 글자도 읽을지)
        var pkg: String? = null
        var title = ""
        for (win in windows.sortedByDescending { it.layer }) {
            // 작은 창(유튜브 PiP)은 지금 앱이 아니다: 계산기를 보는데 "YouTube"로 알려 주던 것(12-22). 가리는 자리로만 친다(내용을 못 읽어도)
            if (win.isInPictureInPictureMode) { pip = Rect().also { win.getBoundsInScreen(it) }.toBox().clip(Box(0, 0, w, h)); continue }
            val root = win.root ?: continue
            val p = root.packageName?.toString()
            if (p == ownPkg) continue
            if (win.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD || win.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY ||
                win.type == AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER || win.type == AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY) continue
            if (pkg == null && win.type == AccessibilityWindowInfo.TYPE_APPLICATION) { pkg = p; title = win.title?.toString().orEmpty() }
            // 상태 표시줄 같은 얇은 시스템 창의 글자(시각·배터리)는 화면 내용이 아니다
            roots += root to (win.type == AccessibilityWindowInfo.TYPE_APPLICATION || Rect().also { win.getBoundsInScreen(it) }.height() > h / 4)
        }
        if (pkg == null) pkg = svc.rootInActiveWindow?.packageName?.toString()?.takeIf { it != ownPkg }

        val raw = mutableListOf<Pair<UiElement, AccessibilityNodeInfo>>()
        val screen = Box(0, 0, w, h)
        val plain = LinkedHashSet<String>()
        var heading: String? = null
        fun walk(n: AccessibilityNodeInfo, depth: Int, words: Boolean) {
            if (depth > 60 || !n.isVisibleToUser) return
            val r = Rect().also(n::getBoundsInScreen).toBox().clip(screen)
            val actionable = n.isClickable || n.isLongClickable || n.isEditable || n.isScrollable || n.isCheckable
            if (actionable && r.w > 4 && r.h > 4) {
                var text = n.text?.toString().orEmpty().ifBlank { n.hintText?.toString().orEmpty() }
                val desc = n.contentDescription?.toString().orEmpty()
                if (text.isBlank() && desc.isBlank() && !n.isEditable) text = childText(n, 0).take(80)
                raw += UiElement(0, r, if (n.isPassword) "" else text.trim(), desc.trim(), n.className?.toString().orEmpty(),
                    n.isClickable || n.isLongClickable, n.isEditable, n.isScrollable, n.isPassword,
                    if (n.isCheckable) n.isChecked else radio(n, 0)) to n
            }
            else if (words && !actionable && r.w > 4 && r.h > 4 && !n.isPassword)
                (n.text?.toString().orEmpty().ifBlank { n.contentDescription?.toString().orEmpty() }).replace('\n', ' ').trim().takeIf { it.isNotEmpty() && !ID_LIKE.matches(it) }?.let {
                    plain += it
                    if (heading == null && r.b < h / 5 && it.length in 2..30 && it.any { ch -> ch.isLetter() }) heading = it
                }
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1, words) }
        }
        roots.forEach { (r, words) -> walk(r, 0, words) }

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
            System.currentTimeMillis() - t0, title, els.map { it.label }.let { ls -> plain.filter { p -> ls.none { it.contains(p) } } }, heading)
    }

    /** 맨 위 화면의 창들(작은 창·키보드·상태 표시줄·딸깍 창 빼고). 화면을 덮은 창(알림창)이 있으면 그것까지만 */
    private fun fronts(svc: AccessibilityService, ownPkg: String, w: Int, h: Int): List<AccessibilityNodeInfo> {
        val out = mutableListOf<AccessibilityNodeInfo>()
        for (win in runCatching { svc.windows }.getOrDefault(emptyList()).sortedByDescending { it.layer }) {
            if (win.isInPictureInPictureMode || win.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD || win.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
            val root = win.root ?: continue
            if (root.packageName?.toString() == ownPkg) continue
            val r = Rect().also { win.getBoundsInScreen(it) }
            if (r.height() < h / 4 || r.width() < w / 3) continue // 상태 표시줄, 가장자리의 제스처 띠(이것을 맨 앞 화면으로 알고 알림창을 닫아 버린 일, 12-26)
            out += root
            if (r.height() > h * 8 / 10 && r.width() > w * 8 / 10) break
        }
        return out
    }

    /** 맨 앞 화면의 패키지(알림창이면 시스템 UI) */
    fun frontPkg(svc: AccessibilityService, ownPkg: String, w: Int, h: Int) = fronts(svc, ownPkg, w, h).firstOrNull()?.packageName?.toString()

    /** 맨 앞 화면의 목록 자체를 아래로 내린다: 알림창은 위로 밀면 닫혀 버린다. 더 내릴 수 없으면 false */
    fun scrollFront(svc: AccessibilityService, ownPkg: String, w: Int, h: Int): Boolean {
        fun find(n: AccessibilityNodeInfo, d: Int): AccessibilityNodeInfo? {
            if (d > 40 || !n.isVisibleToUser) return null
            if (n.isScrollable && Rect().also(n::getBoundsInScreen).height() > h / 4) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let { c -> find(c, d + 1)?.let { return it } }
            return null
        }
        return fronts(svc, ownPkg, w, h).firstNotNullOfOrNull { find(it, 0) }?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) == true
    }

    /** 보이는 글을 위에서 아래로, 자르지 않고(답을 쓰려고 읽을 때) */
    fun pageText(svc: AccessibilityService, ownPkg: String, w: Int, h: Int): List<String> {
        val out = mutableListOf<Pair<String, Box>>()
        // said = 바깥 줄이 이미 말해 준 설명("카카오뱅크, 새로운 메시지 1개, …"). 그 안의 조각 글은 되풀이라 뺀다(안 읽은 대화를 잘못 센 일, 12-26)
        fun walk(n: AccessibilityNodeInfo, d: Int, said: String) {
            if (d > 60 || !n.isVisibleToUser || n.isPassword) return
            val t = n.text?.toString().orEmpty().ifBlank { n.contentDescription?.toString().orEmpty() }.replace(Regex("""\s+"""), " ").trim()
            val new = t.isNotEmpty() && !ID_LIKE.matches(t) && !(t.length > 1 && said.contains(t)) && out.lastOrNull()?.first != t
            if (new) out += t.take(600) to Rect().also(n::getBoundsInScreen).toBox()
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, d + 1, if (n.childCount > 1 && t.length > said.length) t else said) }
        }
        fronts(svc, ownPkg, w, h).forEach { walk(it, 0, "") }
        return rows(out)
    }

    /** 같은 높이에 나란한 글은 한 줄로 묶는다: 표에서 "내일 | 0% | -6° | 3°"가 흩어지면 어느 값이 어느 날 것인지 모른다(12-26) */
    fun rows(items: List<Pair<String, Box>>): List<String> {
        val out = mutableListOf<Pair<StringBuilder, Box>>()
        for ((t, b) in items) {
            val p = out.lastOrNull()
            // 바로 앞 글의 오른쪽에 있고 높이가 겹치면 같은 줄. 긴 글(본문)은 묶지 않는다
            if (p != null && t.length <= 30 && p.first.length <= 160 && b.l >= p.second.r - 8 && minOf(b.b, p.second.b) - maxOf(b.t, p.second.t) > minOf(b.h, p.second.h) / 2) {
                p.first.append(" | ").append(t); out[out.lastIndex] = p.first to b
            } else out += StringBuilder(t) to b
        }
        return out.map { it.first.toString() }
    }

    /** 화면의 모든 글자(누를 수 없는 글 포함) — 승인 판단을 흔드는 문구 검사·채점용 */
    fun allText(n: AccessibilityNodeInfo?, depth: Int = 0): List<String> {
        if (n == null || depth > 40) return emptyList()
        val own = listOfNotNull(n.text?.toString(), n.contentDescription?.toString()).filter { it.isNotBlank() }
        return own + (0 until n.childCount).flatMap { allText(n.getChild(it), depth + 1) }
    }

    /** 안에 라디오 버튼이 든 줄(라이트/다크 고르기)이면 그 상태 — 누르면 설정이 바로 바뀌는 것이라 스위치처럼 다룬다(12-23) */
    private fun radio(n: AccessibilityNodeInfo, depth: Int): Boolean? {
        if (depth > 3) return null
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            if (c.className?.contains("RadioButton") == true) return c.isChecked
            if (!c.isClickable || c.isCheckable) radio(c, depth + 1)?.let { return it }
        }
        return null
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
