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
                x.w > w * 4 / 10 && x.h in w / 14..w / 5 && count < (x.w + x.h) * 5 -> "빈 칸" to x
                x.w in icon && x.h in icon && x.w * 10 in x.h * 5..x.h * 22 -> "그림" to x
                else -> null
            }
        }
        // 사진 같은 큰 덩어리 안에 든 것은 뺀다(테두리만 있는 칸 안의 아이콘은 남긴다)
        val photos = boxes.filter { (x, c) -> x.w > w / 6 && x.h > w / 6 && c * 10 > x.area }.map { it.first }
        return out.filter { (_, x) -> photos.none { it.covers(x) } }.sortedBy { it.second.t }
    }
}
