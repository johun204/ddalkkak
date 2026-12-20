package com.johun.ddalkkak.engine

import android.graphics.Bitmap
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

/** 모델 한 번 부르기: 지시(system) + 이번 화면·말(user), 화면 이미지는 글자 정보가 빈약할 때만. */
data class EngineRequest(
    val system: String,
    val user: String,
    val image: Bitmap? = null,
    val maxOutputTokens: Int = 300,
    val timeoutMs: Long = 9_000,
)

/** background = Gemini Nano 가 FST 창이 안 보여 거부함(작은 창을 띄우고 다시) */
class EngineException(msg: String, val background: Boolean = false, val retry: Boolean = true) : Exception(msg)

/** 폰 기본 Gemini(Nano) 또는 내 AI 서버. 글이 나오는 대로 조각을 넘긴다(줄이 끝나는 대로 실행하려고). */
interface Engine {
    val label: String
    val vision: Boolean
    suspend fun stream(req: EngineRequest, onDelta: (String) -> Unit): String
}

/** 한 번 실패(일시 오류·시간 초과)면 바로 한 번 더. 이미 조각을 넘긴 뒤면 줄이 겹치지 않게 다시 하지 않는다. */
suspend fun Engine.call(req: EngineRequest, onDelta: (String) -> Unit = {}): String {
    var delivered = false
    var last: Exception? = null
    repeat(2) {
        try {
            return withTimeout(req.timeoutMs) { stream(req) { d -> delivered = true; onDelta(d) } }.also {
                if (it.isBlank()) throw EngineException("빈 응답")
            }
        } catch (e: TimeoutCancellationException) {
            last = EngineException("응답 시간 초과")
        } catch (e: EngineException) {
            if (!e.retry) throw e
            last = e
        }
        if (delivered) throw last!!
    }
    throw last!!
}
