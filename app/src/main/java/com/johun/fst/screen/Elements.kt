package com.johun.fst.screen

import kotlin.math.hypot

/** 화면 좌표 사각형(픽셀). android.graphics.Rect 대신 써서 JVM 단위 테스트가 가능하게 한다. */
data class Box(val l: Int, val t: Int, val r: Int, val b: Int) {
    val w get() = r - l
    val h get() = b - t
    val cx get() = (l + r) / 2
    val cy get() = (t + b) / 2
    val area get() = w.toLong() * h
    fun contains(x: Int, y: Int) = x in l until r && y in t until b
    fun intersects(o: Box) = l < o.r && o.l < r && t < o.b && o.t < b
    fun covers(o: Box) = l <= o.l && t <= o.t && r >= o.r && b >= o.b
}

/** 접근성 트리에서 고른 조작 대상 하나. mark 는 화면 에이전트에게 보여 주는 번호. */
data class UiElement(
    val mark: Int,
    val box: Box,
    val text: String,
    val desc: String,
    val cls: String,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val password: Boolean = false,
    val checked: Boolean? = null,
    val covered: Boolean = false, // FST PiP 창에 가려짐
) {
    val label get() = text.ifBlank { desc }

    val kind
        get() = when {
            password -> "비밀번호칸"
            editable -> "입력칸"
            checked != null -> "스위치"
            scrollable && !clickable -> "스크롤영역"
            cls.contains("Button") -> "버튼"
            cls.contains("Image") -> "아이콘"
            cls.contains("Tab") -> "탭"
            else -> "요소"
        }
}

object Elements {
    /**
     * 화면 에이전트용 한 줄 목록. 예: `[12] 버튼 "보내기" (0.81,0.93)`.
     * maxItems·maxChars 는 문맥이 작은 엔진(Gemini Nano 약 4천 토큰)에 맞춘 압축용.
     */
    fun format(els: List<UiElement>, screenW: Int, screenH: Int, maxItems: Int = 200, maxChars: Int = 80): String =
        visibleFirst(els).take(maxItems).joinToString("\n") { e ->
            val label = e.label.replace('\n', ' ').trim().let { if (it.length > maxChars) it.take(maxChars) + "…" else it }
            val x = "%.2f".format(e.box.cx.toFloat() / screenW.coerceAtLeast(1))
            val y = "%.2f".format(e.box.cy.toFloat() / screenH.coerceAtLeast(1))
            buildString {
                append("[${e.mark}] ${e.kind}")
                if (label.isNotEmpty()) append(" \"$label\"")
                append(" ($x,$y)")
                if (e.checked == true) append(" 켜짐")
                if (e.scrollable && e.kind != "스크롤영역") append(" 스크롤")
                if (e.covered) append(" 가려짐")
            }
        }

    /** Nano 용 압축: 상위 60개, 글자 40자. */
    fun compact(els: List<UiElement>, screenW: Int, screenH: Int) = format(els, screenW, screenH, 60, 40)

    /** 글자 있는 요소, 입력칸, 가려지지 않은 요소를 앞으로. 위→아래 순서는 유지. */
    private fun visibleFirst(els: List<UiElement>) =
        els.sortedBy { if (it.covered) 2 else if (it.label.isBlank() && !it.editable) 1 else 0 }

    /** 정규화 좌표(0..1)를 픽셀로. */
    fun toPixel(nx: Float, ny: Float, w: Int, h: Int) =
        Pair((nx.coerceIn(0f, 1f) * w).toInt().coerceAtMost(w - 1), (ny.coerceIn(0f, 1f) * h).toInt().coerceAtMost(h - 1))

    /**
     * 좌표 결과를 가장 알맞은 클릭 가능 요소에 맞춘다.
     * 그 점을 포함하는 가장 작은 요소 → 없으면 maxDist 안에서 중심이 가장 가까운 요소 → 없으면 null(그대로 제스처 탭).
     */
    fun snap(els: List<UiElement>, x: Int, y: Int, maxDist: Int = 100): UiElement? {
        val tappable = els.filter { it.clickable || it.editable }
        tappable.filter { it.box.contains(x, y) }.minByOrNull { it.box.area }?.let { return it }
        return tappable.map { it to hypot((it.box.cx - x).toDouble(), (it.box.cy - y).toDouble()) }
            .filter { it.second <= maxDist }.minByOrNull { it.second }?.first
    }

    /** 요소 목록이 화면을 충분히 설명하는지(아니면 이미지가 필요한 화면). */
    fun isRich(els: List<UiElement>) = els.size >= 3 && els.count { it.label.isNotBlank() } * 2 >= els.size

    /** 화면 변화 비교용 서명. */
    fun signature(els: List<UiElement>) = els.joinToString("|") { "${it.kind}:${it.label.take(20)}:${it.box.l / 8},${it.box.t / 8}" }.hashCode()

    /** 확인 카드용: 누를 요소 주변을 pad 만큼 넓혀 화면 안으로 자른 영역. */
    fun cropBox(box: Box, w: Int, h: Int, pad: Int = 48): Box =
        Box((box.l - pad).coerceAtLeast(0), (box.t - pad).coerceAtLeast(0), (box.r + pad).coerceAtMost(w), (box.b + pad).coerceAtMost(h))

    /** 가려진 요소가 보이는 곳: 박스에서 PiP 를 뺀 부분의 중심(가능하면). */
    fun visiblePoint(box: Box, pip: Box?): Pair<Int, Int>? {
        if (pip == null || !box.intersects(pip)) return box.cx to box.cy
        if (pip.covers(box)) return null
        val candidates = listOf(
            Box(box.l, box.t, box.r, pip.t), Box(box.l, pip.b, box.r, box.b),
            Box(box.l, box.t, pip.l, box.b), Box(pip.r, box.t, box.r, box.b),
        ).filter { it.w > 8 && it.h > 8 }
        return candidates.maxByOrNull { it.area }?.let { it.cx to it.cy }
    }
}

/** 스크롤할 영역 고르기(순수 함수, 단위 테스트용). */
object Scroll {
    fun pick(els: List<UiElement>, dir: String, w: Int, h: Int): UiElement? {
        val vertical = dir == "up" || dir == "down"
        return els.filter { it.scrollable && !it.covered && (if (vertical) it.box.h >= h / 4 else it.box.w >= w / 2) }.maxByOrNull { it.box.area }
    }
}
