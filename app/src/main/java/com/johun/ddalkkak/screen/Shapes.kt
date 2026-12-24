package com.johun.ddalkkak.screen

import android.graphics.Bitmap

/**
 * 글자가 없는 누를 것(아이콘·빈 검색창)을 그림에서 찾아 번호를 붙일 수 있게 한다(사용자 12-24). 앱이 내용을 주지 않는 화면에서만 쓴다.
 * 둘레가 뚜렷한 덩어리를 찾는 간단한 방법: 밝기 차이가 큰 점을 이어 붙여 덩어리로 묶고, 크기·모양으로 거른다.
 * ponytail: 사진 속 무늬를 아이콘으로 보는 일이 있다. 모자라면 작은 물체 인식 모델로.
 */
object Shapes {
    private const val S = 4 // 줄여서 본다(가로 1248 → 312)

    fun find(b: Bitmap): List<Ocr.Word> {
        val w = b.width / S; val h = b.height / S
        val px = IntArray(w * h).also { Bitmap.createScaledBitmap(b, w, h, true).getPixels(it, 0, w, 0, 0, w, h) }
        return find(px, w, h).map { (k, x) -> Ocr.Word(k, Box(x.l * S, x.t * S, x.r * S, x.b * S)) }
    }

    /** (종류, 상자). 종류: "빈 칸"(넓고 속이 빈 테두리 — 검색창) · "그림"(아이콘 크기) */
    fun find(px: IntArray, w: Int, h: Int): List<Pair<String, Box>> {
        fun edge(i: Int, j: Int): Boolean {
            val a = px[i]; val c = px[j]
            return maxOf(kotlin.math.abs((a shr 16 and 255) - (c shr 16 and 255)), kotlin.math.abs((a shr 8 and 255) - (c shr 8 and 255)), kotlin.math.abs((a and 255) - (c and 255))) > 24
        }
        val on = BooleanArray(w * h)
        for (y in 0 until h - 1) for (x in 0 until w - 1) { val i = y * w + x; if (edge(i, i + 1) || edge(i, i + w)) on[i] = true }
        // 가까운 점(2칸 안)끼리 한 덩어리
        val seen = BooleanArray(w * h); val stack = IntArray(w * h)
        val boxes = mutableListOf<Pair<Box, Int>>()
        for (s in on.indices) {
            if (!on[s] || seen[s]) continue
            var n = 0; stack[n++] = s; seen[s] = true
            var l = w; var t = h; var r = 0; var bt = 0; var count = 0
            while (n > 0) {
                val i = stack[--n]; val x = i % w; val y = i / w; count++
                l = minOf(l, x); r = maxOf(r, x); t = minOf(t, y); bt = maxOf(bt, y)
                for (dy in -2..2) for (dx in -2..2) {
                    val nx = x + dx; val ny = y + dy
                    if (nx in 0 until w && ny in 0 until h) { val k = ny * w + nx; if (on[k] && !seen[k]) { seen[k] = true; stack[n++] = k } }
                }
            }
            boxes += Box(l, t, r + 1, bt + 1) to count
        }
        val icon = w / 45..w / 6 // 화면 너비 1248 이면 약 28~208px
        val out = boxes.mapNotNull { (x, count) ->
            when {
                x.w in icon && x.h in icon && x.w * 10 in x.h * 5..x.h * 22 -> "그림" to x
                else -> null
            }
        }
        // 사진 같은 큰 덩어리 안에 든 것은 뺀다(테두리만 있는 칸 안의 아이콘은 남긴다)
        val photos = boxes.filter { (x, c) -> x.w > w / 6 && x.h > w / 6 && x.h < h * 6 / 10 && (c * 10 > x.area && main(px, w, x).second * 2 <= x.area || card(px, w, h, x)) }.map { it.first }
        val menus = menus(boxes.map { it.first }, w)
        return (out.filter { (_, x) -> photos.none { it.covers(x) } && menus.none { it.covers(x) } } + fields(on, w, h).filter { f -> photos.none { it.intersects(f) && it.area > f.area } }.map { "빈 칸" to it } + menus.map { "메뉴(줄 세 개)" to it } +
            photos.filter { p -> photos.none { it !== p && it.covers(p) } }.map { "사진" to it }).sortedBy { it.second.t }
    }

    /** 가장 많이 깔린 색과 그 칸 수 */
    private fun main(px: IntArray, w: Int, b: Box): Pair<Int, Int> {
        val n = HashMap<Int, Int>()
        for (y in b.t until b.b) for (x in b.l until b.r) (px[y * w + x] and 0xF0F0F0).let { n[it] = (n[it] ?: 0) + 1 }
        return n.maxBy { it.value }.toPair()
    }

    /** 광고·상품 카드: 화면 반쪽쯤 되는, 바탕색이 둘레와 다르고 속이 여러 색인 것. 글자뿐인 메뉴 창은 속이 거의 한 색이라 묶이지 않는다 */
    private fun card(px: IntArray, w: Int, h: Int, b: Box): Boolean {
        if (b.w > w * 6 / 10 || b.h > h * 45 / 100) return false
        val (inside, n) = main(px, w, b)
        val around = main(px, w, Box((b.l - 4).coerceAtLeast(0), b.t, b.l, b.b).takeIf { it.w > 0 } ?: Box(b.r, b.t, (b.r + 4).coerceAtMost(w), b.b).takeIf { it.w > 0 } ?: return false).first
        return n * 10 <= b.area * 8 && inside != around
    }

    /** 넓은 칸(검색창): 위아래로 긴 가로 테두리가 있고 속이 거의 빈 곳. 테두리에 다른 그림이 붙어 있어도 찾는다(네이버 첫 화면, 12-24) */
    private fun fields(on: BooleanArray, w: Int, h: Int): List<Box> {
        // 줄마다 가장 긴 가로 테두리(끊김 3칸까지)
        val runs = (0 until h).mapNotNull { y ->
            var best = 0 to 0; var s = -1; var last = -9
            for (x in 0 until w) if (on[y * w + x]) { if (x - last > 3) s = x; last = x; if (x - s > best.second - best.first) best = s to x }
            best.takeIf { it.second - it.first > w * 45 / 100 }?.let { Triple(y, it.first, it.second) }
        }
        val out = mutableListOf<Box>()
        for (a in runs) {
            if (out.any { a.first <= it.b }) continue
            val b = runs.firstOrNull { it.first - a.first in w / 14..w / 5 && minOf(a.third, it.third) - maxOf(a.second, it.second) > w * 4 / 10 } ?: continue
            val x = Box(minOf(a.second, b.second), a.first, maxOf(a.third, b.third), b.first)
            if (x.l <= 3 && x.r >= w - 4) continue // 화면 끝에서 끝까지는 칸이 아니라 머리 부분·띠
            var n = 0
            for (yy in x.t + 3 until x.b - 2) for (xx in x.l until x.r) if (on[yy * w + xx]) n++
            if (n * 8 < x.area) out += x
        }
        return out
    }

    /** ☰: 폭이 같은 짧은 가로줄이 위아래로 둘 넘게 쌓인 것 */
    private fun menus(boxes: List<Box>, w: Int): List<Box> {
        val lines = boxes.filter { it.h <= 10 && it.w in w / 45..w / 12 }.sortedBy { it.t } // 두 줄이 이미 한 덩어리로 묶였을 수 있다
        val used = mutableSetOf<Box>(); val out = mutableListOf<Box>()
        for (a in lines) {
            if (a in used) continue
            val g = mutableListOf(a)
            for (b in lines) if (b.t > g.last().t && b.t - g.last().b <= 8 && kotlin.math.abs(b.l - a.l) <= 2 && kotlin.math.abs(b.w - a.w) <= 3) g += b
            val x = Box(g.minOf { it.l }, a.t, g.maxOf { it.r }, g.last().b)
            if (g.size >= 2 && x.h * 3 > x.w && x.h * 5 < x.w * 6) { used += g; out += x }
        }
        return out
    }
}
