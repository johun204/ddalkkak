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
    data class Word(val text: String, val box: Box)

    private val reader by lazy { TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build()) }

    suspend fun words(b: Bitmap): List<Word> = withTimeoutOrNull(4000) {
        suspendCancellableCoroutine { cont ->
            reader.process(InputImage.fromBitmap(b, 0)).addOnSuccessListener { t ->
                val out = t.textBlocks.flatMap { it.lines }.flatMap { l ->
                    chunks(l.elements.flatMap { e ->
                        // 한 낱말로 읽혔어도 글자 사이가 넓으면 나눈다("추천 뉴스" 탭 둘)
                        val s = e.symbols.mapNotNull { y -> y.boundingBox?.let { r -> Word(y.text, Box(r.left, r.top, r.right, r.bottom)) } }
                        if (s.isEmpty()) listOfNotNull(e.boundingBox?.let { r -> Word(e.text, Box(r.left, r.top, r.right, r.bottom)) }) else chunks(s, "")
                    })
                }
                if (cont.isActive) cont.resume(out)
            }.addOnFailureListener { Log.w("FST_LIVE", "글자 읽기 실패: ${it.message}"); if (cont.isActive) cont.resume(emptyList()) }
        }
    } ?: emptyList()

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

    /** 이미 아는 버튼(주소창·아래 막대) 위의 글자는 빼고, 나머지를 다음 번호부터 붙인다. shapes = 글자 없는 아이콘·빈 칸(글자와 겹치면 뺀다) */
    fun add(els: List<UiElement>, words: List<Word>, h: Int, shapes: List<Word> = emptyList()): List<UiElement> {
        val known = els.filter { !it.scrollable && it.box.h < h / 4 }
        var m = els.maxOfOrNull { it.mark } ?: 0
        return els + words.filter { w -> w.text.any(Char::isLetterOrDigit) && w.box.cy > h / 25 && known.none { it.box.contains(w.box.cx, w.box.cy) } }
            .sortedWith(compareBy({ it.box.t / 16 }, { it.box.l })).take(80)
            .map { UiElement(++m, it.box, it.text, "", "Ocr", clickable = true, editable = false, scrollable = false) } +
            shapes.filter { x -> x.box.cy > h / 25 && known.none { it.box.contains(x.box.cx, x.box.cy) } && words.none { w -> if (x.text == "빈 칸") x.box.covers(w.box) && w.box.w * 2 > x.box.w else x.box.intersects(w.box) } }.take(40)
                .map { UiElement(++m, it.box, "", it.text, "Shape", clickable = true, editable = false, scrollable = false) }
    }
}
