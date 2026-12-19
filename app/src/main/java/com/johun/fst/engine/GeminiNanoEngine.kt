package com.johun.fst.engine

import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.ImagePart
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import kotlinx.coroutines.delay

/**
 * 기기 내장 Gemini Nano(AICore). live-subs NanoTranslator 방식.
 * 글(요소 목록)만 보내는 "폰 안 텍스트" 경로가 기본, 이미지는 실험 옵션.
 */
/**
 * @param fstVisible FST 창(대화 화면 또는 PiP)이 보이는지. 폴드8 실측: PiP 일 때만 통과, 포그라운드 서비스+오버레이나
 * 접근성 서비스만으로는 BACKGROUND_USE_BLOCKED → 안 보이면 부르지 않고 바로 다음 엔진으로.
 */
class GeminiNanoEngine(private val imageEnabled: () -> Boolean = { false }, private val fstVisible: () -> Boolean = { true }) : ReasoningEngine {
    override val id = EngineId.GEMINI_NANO
    override val caps get() = EngineCaps(true, imageEnabled(), false, tokenLimit, true, true)

    private val model by lazy { Generation.getClient() }
    private var tokenLimit = 4000
    private var ready = false

    override suspend fun status(): EngineStatus = when (runCatching { model.checkStatus() }.getOrDefault(FeatureStatus.UNAVAILABLE)) {
        FeatureStatus.AVAILABLE -> if (!fstVisible()) EngineStatus.Blocked(BlockReason.BACKGROUND, 5_000) else {
            if (!ready) { tokenLimit = runCatching { model.getTokenLimit() }.getOrDefault(4000); ready = true }
            EngineStatus.Ready
        }
        FeatureStatus.DOWNLOADABLE -> EngineStatus.NeedsDownload(0)
        FeatureStatus.DOWNLOADING -> EngineStatus.Downloading(0f)
        else -> EngineStatus.Unsupported("이 기기는 Gemini Nano 를 지원하지 않아요")
    }

    override suspend fun prepare(onProgress: (Float) -> Unit) {
        var total = 0L
        model.download().collect {
            when (it) {
                is DownloadStatus.DownloadStarted -> total = it.bytesToDownload
                is DownloadStatus.DownloadProgress -> if (total > 0) onProgress(it.totalBytesDownloaded.toFloat() / total)
                is DownloadStatus.DownloadCompleted -> onProgress(1f)
                is DownloadStatus.DownloadFailed -> throw it.e
            }
        }
        runCatching { model.warmup() }
    }

    suspend fun info(): Triple<Int, String, Int> {
        val st = runCatching { model.checkStatus() }.getOrDefault(FeatureStatus.UNAVAILABLE)
        val name = runCatching { model.getBaseModelName() }.getOrElse { "(${it.message})" }
        val limit = runCatching { model.getTokenLimit() }.getOrDefault(-1)
        return Triple(st, name, limit)
    }

    /** 문맥 4천 토큰 안에 들도록 오래된 대화부터 뺀다(글자수 근사: 한글 1자 ≈ 1토큰). */
    fun flatten(req: EngineRequest): String {
        val tools = if (req.tools.isEmpty()) "" else "\n\n도구를 쓰려면 다른 말 없이 JSON 한 줄만: {\"tool\":이름,\"args\":{...}}\n" +
            req.tools.joinToString("\n") { "- ${it.name}: ${it.description} 인자 ${it.params}" }
        val head = req.system + tools + "\n\n"
        val budget = (tokenLimit - req.maxOutputTokens - head.length).coerceAtLeast(500)
        val msgs = ArrayDeque(req.messages)
        while (msgs.size > 1 && msgs.sumOf { it.text.length + 8 } > budget) msgs.removeFirst()
        return head + msgs.joinToString("\n") { (if (it.role == "user") "사용자: " else "AI: ") + it.text.take(budget) } + "\nAI:"
    }

    override suspend fun generate(req: EngineRequest): String {
        val prompt = flatten(req)
        repeat(3) { attempt ->
            try {
                val r = if (req.images.isNotEmpty() && imageEnabled()) generateContentRequest(ImagePart(req.images.first()), TextPart(prompt)) {
                    temperature = req.temperature; maxOutputTokens = req.maxOutputTokens
                } else generateContentRequest(TextPart(prompt)) {
                    temperature = req.temperature; maxOutputTokens = req.maxOutputTokens
                }
                return model.generateContent(r).candidates.firstOrNull()?.text?.trim().orEmpty()
            } catch (e: GenAiException) {
                when (e.errorCode) {
                    GenAiException.ErrorCode.BUSY -> if (attempt < 2) delay(300L * (attempt + 1)) else throw EngineException(BlockReason.BUSY, "Nano 바쁨")
                    GenAiException.ErrorCode.PER_APP_BATTERY_USE_QUOTA_EXCEEDED ->
                        throw EngineException(BlockReason.QUOTA, "Nano 할당량 초과", e.retryDelay?.toMillis() ?: 0)
                    GenAiException.ErrorCode.BACKGROUND_USE_BLOCKED -> throw EngineException(BlockReason.BACKGROUND, "Nano 백그라운드 차단")
                    else -> throw EngineException(BlockReason.ERROR, "Nano 오류 ${e.errorCode}: ${e.message}")
                }
            }
        }
        throw EngineException(BlockReason.BUSY, "Nano 바쁨")
    }

    /** 글이 나오는 대로(라이브 모드 줄 명령을 첫 줄부터 실행). 조각이 누적이면 새로 붙은 부분만 넘긴다 */
    override suspend fun generateStream(req: EngineRequest, onDelta: (String) -> Unit): String {
        if (req.images.isNotEmpty() && imageEnabled()) return generate(req).also(onDelta)
        val r = generateContentRequest(TextPart(flatten(req))) { temperature = req.temperature; maxOutputTokens = req.maxOutputTokens }
        val sb = StringBuilder()
        try {
            model.generateContentStream(r).collect { resp ->
                val t = resp.candidates.firstOrNull()?.text.orEmpty()
                // 누적형(지금까지 전부)이면 새로 붙은 끝부분만, 조각형이면 그대로
                val cumulative = t.startsWith(sb)
                val d = if (cumulative) t.substring(sb.length) else t
                if (d.isNotEmpty()) { sb.append(d); onDelta(d) }
            }
        } catch (e: GenAiException) {
            throw when (e.errorCode) {
                GenAiException.ErrorCode.BACKGROUND_USE_BLOCKED -> EngineException(BlockReason.BACKGROUND, "Nano 백그라운드 차단")
                GenAiException.ErrorCode.BUSY -> EngineException(BlockReason.BUSY, "Nano 바쁨")
                else -> EngineException(BlockReason.ERROR, "Nano 오류 ${e.errorCode}: ${e.message}")
            }
        }
        return sb.toString().trim()
    }

    /** 라이브 모드 시작 때 미리 깨워 첫 호출을 빠르게 */
    suspend fun warm() { runCatching { model.warmup() } }

    override fun release() {}

    companion object {
        fun statusName(s: Int) = when (s) {
            FeatureStatus.AVAILABLE -> "AVAILABLE"
            FeatureStatus.DOWNLOADABLE -> "DOWNLOADABLE"
            FeatureStatus.DOWNLOADING -> "DOWNLOADING"
            else -> "UNAVAILABLE"
        }
    }
}
