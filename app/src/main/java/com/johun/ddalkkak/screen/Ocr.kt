package com.johun.ddalkkak.screen

import android.graphics.Bitmap
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * 내용을 접근성으로 주지 않는 화면(삼성 브라우저의 웹페이지)의 글자를 폰 안에서 읽어 누를 수 있는 항목으로 만든다(12-24).
 * 그림은 폰 밖으로 나가지 않는다. 글자 모델은 Play 서비스가 처음 한 번 내려받는다(그 전엔 빈 결과).
 */
object Ocr {
    /** tap = 누를 만한 글자(제목·메뉴). 본문·시각·사진 속 글자는 false: 번호 없이 내용으로만 준다 */
    data class Word(val text: String, val box: Box, val tap: Boolean = true)

    private val reader by lazy { TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build()) }

    suspend fun words(b: Bitmap): List<Word> = withTimeoutOrNull(4000) {
        suspendCancellableCoroutine { cont ->
            reader.process(InputImage.fromBitmap(b, 0)).addOnSuccessListener { t ->
                val out = t.textBlocks.flatMap { block ->
                    block(block.lines.map { l ->
                        chunks(l.elements.flatMap { e ->
                            // 한 낱말로 읽혔어도 글자 사이가 넓으면 나눈다("추천 뉴스" 탭 둘)
                            val s = e.symbols.filter { it.text.isNotBlank() }.mapNotNull { y -> y.boundingBox?.let { r -> Word(y.text, Box(r.left, r.top, r.right, r.bottom)) } }
                            if (s.isEmpty()) listOfNotNull(e.boundingBox?.let { r -> Word(e.text, Box(r.left, r.top, r.right, r.bottom)) }) else chunks(s, "")
                        })
                    }.filter { it.isNotEmpty() }, b.width)
                }
                if (cont.isActive) cont.resume(out)
            }.addOnFailureListener { Log.w("FST_LIVE", "글자 읽기 실패: ${it.message}"); if (cont.isActive) cont.resume(emptyList()) }
        }
    } ?: emptyList()

    /** 붙어 있는 줄들: 넓은 줄이 넷 이상이면 본문(누를 것 아님), 두세 줄로 접힌 한 글(기사 제목)이면 박스 하나로 */
    fun block(lines: List<List<Word>>, width: Int): List<Word> {
        if (lines.size >= 4 && lines.count { l -> l.size == 1 && l[0].box.w > width / 2 } * 2 > lines.size) return lines.flatten().map { it.copy(tap = false) }
        val one = lines.mapNotNull { it.singleOrNull() }
        if (lines.size in 2..3 && one.size == lines.size && one.all { kotlin.math.abs(it.box.l - one[0].box.l) < one[0].box.h } && one.zipWithNext().all { (a, b) -> b.box.t - a.box.b < a.box.h })
            return listOf(Word(one.joinToString(" ") { it.text }, Box(one.minOf { it.box.l }, one.first().box.t, one.maxOf { it.box.r }, one.last().box.b)))
        return lines.flatten()
    }

    /** 한 줄로 읽힌 낱말들을 사이가 넓은 곳에서 나눈다("뉴스   엔터   쇼핑"은 버튼 셋) */
    fun chunks(line: List<Word>, join: String = " "): List<Word> {
        val out = mutableListOf<Word>()
        for (w in line.sortedBy { it.box.l }) {
            val p = out.lastOrNull()
            if (p != null && w.box.l - p.box.r < maxOf(p.box.h, w.box.h) / 2)
                out[out.lastIndex] = Word(p.text + join + w.text, Box(p.box.l, minOf(p.box.t, w.box.t), w.box.r, maxOf(p.box.b, w.box.b)))
            else out += w
        }
        return out
    }

    /** 시각·날짜·숫자뿐인 글("02:16", "0.48%") — 쪽 번호 같은 한두 자리 숫자는 누를 수 있다 */
    private val FIGURE = Regex("^[^가-힣A-Za-z]{3,}$|^\\d+월 ?\\d+일.*|^\\d+(분|시간|일) 전$")

    /**
     * 누를 만한 것만 다음 번호부터 붙이고, 나머지 글은 번호 없이 돌려준다. 이미 아는 버튼(주소창·아래 막대) 위의 글자는 뺀다.
     * shapes = 글자 없는 아이콘·빈 칸·사진. 사진 속 글자는 따로 번호를 붙이지 않고 그 사진의 이름으로 쓴다.
     */
    fun add(els: List<UiElement>, words: List<Word>, h: Int, shapes: List<Word> = emptyList()): Pair<List<UiElement>, List<String>> {
        val known = els.filter { !it.scrollable && it.box.h < h / 4 }
        fun free(b: Box) = b.cy > h / 25 && known.none { it.box.contains(b.cx, b.cy) }
        val seen = words.filter { w -> w.text.any(Char::isLetterOrDigit) && free(w.box) }
        val photos = shapes.filter { it.text == PHOTO && free(it.box) }
        val (inPhoto, rest) = seen.partition { w -> photos.any { it.box.contains(w.box.cx, w.box.cy) } }
        val (tap, plain) = rest.partition { it.tap && !FIGURE.matches(it.text) }
        val icons = shapes.filter { x -> x.text != PHOTO && free(x.box) && if (x.text == FIELD) words.count { w -> x.box.contains(w.box.cx, w.box.cy) } < 4 else words.none { w -> x.box.intersects(w.box) } }
        var m = els.maxOfOrNull { it.mark } ?: 0
        val out = tap.sortedWith(compareBy({ it.box.t / 16 }, { it.box.l })).take(60).map { Triple(it.box, it.text, "Ocr") } +
            icons.take(30).map { Triple(it.box, it.text, "Shape") } +
            photos.take(12).map { p -> Triple(p.box, (PHOTO + " " + inPhoto.filter { p.box.contains(it.box.cx, it.box.cy) }.joinToString(" ") { it.text }).trim().take(40), "Shape") }
        return els + out.map { (box, label, cls) -> UiElement(++m, box, label, "", cls, clickable = true, editable = false, scrollable = false) } to plain.map { it.text }
    }

    const val PHOTO = "사진"
    const val FIELD = "빈 칸"
}
