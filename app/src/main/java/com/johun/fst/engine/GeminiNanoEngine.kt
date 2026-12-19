package com.johun.fst.engine

import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest

/**
 * 폰 기본 Gemini(Nano, AICore). 글(화면 요소 목록)만 보낸다.
 * 폴드8 실측: FST 창(대화 화면·작은 창)이 보일 때만 동작하고, 아니면 BACKGROUND_USE_BLOCKED.
 * 줄 명령 지시서로 말 하나에 0.39~0.44초(실기기 12-19).
 */
class GeminiNanoEngine(private val fstVisible: () -> Boolean) : Engine {
    override val label = "Gemini"
    override val vision = false

    private val model by lazy { Generation.getClient() }

    suspend fun status(): Int = runCatching { model.checkStatus() }.getOrDefault(FeatureStatus.UNAVAILABLE)

    suspend fun download(onProgress: (Float) -> Unit) {
        var total = 0L
        model.download().collect {
            when (it) {
                is DownloadStatus.DownloadStarted -> total = it.bytesToDownload
                is DownloadStatus.DownloadProgress -> if (total > 0) onProgress(it.totalBytesDownloaded.toFloat() / total)
                is DownloadStatus.DownloadCompleted -> onProgress(1f)
                is DownloadStatus.DownloadFailed -> throw it.e
            }
        }
        warm()
    }

    /** 라이브 모드 시작 때 미리 깨워 첫 호출을 빠르게 */
    suspend fun warm() { runCatching { model.warmup() } }

    override suspend fun stream(req: EngineRequest, onDelta: (String) -> Unit): String {
        if (!fstVisible()) throw EngineException("Gemini 는 Full Self Touch 창이 보일 때만 동작해요", background = true)
        val r = generateContentRequest(TextPart(req.system + "\n\n" + req.user)) { temperature = 0.2f; maxOutputTokens = req.maxOutputTokens }
        val sb = StringBuilder()
        try {
            model.generateContentStream(r).collect { resp ->
                val t = resp.candidates.firstOrNull()?.text.orEmpty()
                // 누적형(지금까지 전부)이면 새로 붙은 끝부분만, 조각형이면 그대로
                val d = if (t.startsWith(sb)) t.substring(sb.length) else t
                if (d.isNotEmpty()) { sb.append(d); onDelta(d) }
            }
        } catch (e: GenAiException) {
            throw when (e.errorCode) {
                GenAiException.ErrorCode.BACKGROUND_USE_BLOCKED -> EngineException("Gemini 는 Full Self Touch 창이 보일 때만 동작해요", background = true)
                GenAiException.ErrorCode.PER_APP_BATTERY_USE_QUOTA_EXCEEDED -> EngineException("Gemini 사용 한도를 넘었어요", retry = false)
                else -> EngineException("Gemini 오류 ${e.errorCode}: ${e.message}")
            }
        }
        return sb.toString().trim()
    }
}
