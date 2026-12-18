package com.johun.fst.engine

import android.content.Context
import android.graphics.Bitmap
import com.johun.fst.agent.ActionParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import kotlin.coroutines.coroutineContext

/** llama.cpp(mtmd) JNI. arm64-v8a 전용. */
object LlamaNative {
    val loaded: Boolean by lazy { runCatching { System.loadLibrary("fstllm") }.isSuccess }
    external fun load(model: String, mmproj: String, threads: Int, nCtx: Int): Long
    external fun marker(): String
    external fun cancel(handle: Long)
    external fun generate(handle: Long, rgba: ByteArray?, w: Int, h: Int, prompt: String, maxTokens: Int, temp: Float): String?
    external fun free(handle: Long)
}

/** 폰 안 VLM(Qwen3-VL-2B Q4_K_M + mmproj). 작업 때 올리고 60초 안 쓰면 내린다. */
class LocalVlmEngine(private val ctx: Context) : ReasoningEngine, ScreenGrounder {
    /** 설정에서 고른 모델(바뀌면 다음에 올릴 때 새 모델로) */
    private val entry: ModelEntry get() = ModelCatalog.active(ctx)
    private var loadedId: String? = null
    override val id = EngineId.LOCAL_VLM
    override val caps = EngineCaps(true, true, true, 4096, true, false)

    private val mutex = Mutex()
    private var handle = 0L
    private var idleJob: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override suspend fun status(): EngineStatus = when {
        !LlamaNative.loaded -> EngineStatus.Unsupported("네이티브 라이브러리를 불러오지 못했어요")
        !ModelCatalog.installed(ctx, entry) -> EngineStatus.NeedsDownload(entry.totalBytes - ModelCatalog.partialBytes(ctx, entry))
        else -> EngineStatus.Ready
    }

    override suspend fun prepare(onProgress: (Float) -> Unit) { mutex.withLock { ensureLoaded() } }

    private suspend fun ensureLoaded() = withContext(Dispatchers.Default) {
        if (handle != 0L && loadedId == entry.id) return@withContext
        if (handle != 0L) { LlamaNative.free(handle); handle = 0L }
        if (!LlamaNative.loaded) throw EngineException(BlockReason.ERROR, "네이티브 라이브러리를 불러오지 못했어요")
        val (m, p) = entry.files.map { ModelCatalog.file(ctx, it).path }
        handle = LlamaNative.load(m, p, 6, 4096)
        loadedId = entry.id
        if (handle == 0L) throw EngineException(BlockReason.ERROR, "모델을 올리지 못했어요(메모리 부족?)")
    }

    override suspend fun generate(req: EngineRequest): String = mutex.withLock {
        idleJob?.cancel()
        ensureLoaded()
        val img = req.images.firstOrNull()?.let { scaleLong(it, 1024) }
        val prompt = chatMl(req.system, req.messages, if (img != null) LlamaNative.marker() else null)
        val rgba = img?.let { b -> ByteBuffer.allocate(b.byteCount).also { b.copyPixelsToBuffer(it) }.array() }
        val h = handle
        val out = withContext(Dispatchers.Default) {
            coroutineContext.job.invokeOnCompletion { if (it != null) LlamaNative.cancel(h) }
            LlamaNative.generate(h, rgba, img?.width ?: 0, img?.height ?: 0, prompt, req.maxOutputTokens, req.temperature)
        }
        idleJob = scope.launch { delay(60_000); mutex.withLock { freeNow() } }
        out ?: throw EngineException(BlockReason.ERROR, "로컬 모델 추론 실패")
    }

    override suspend fun locate(screen: Bitmap, target: String): Pair<Float, Float> {
        val r = generate(EngineRequest(
            "화면에서 요청한 대상의 위치를 찾습니다. JSON 한 줄만: {\"x\":정수,\"y\":정수}. 좌표는 0~999 상대 좌표.",
            listOf(ChatMsg("user", "찾을 대상: $target")), listOf(screen), maxOutputTokens = 48, temperature = 0f,
        ))
        val j = ActionParser.extractJson(r) ?: throw EngineException(BlockReason.ERROR, "좌표를 읽지 못했어요: ${r.take(40)}")
        val arr = j.optJSONArray("point") ?: j.optJSONArray("coordinate")
        val x = arr?.optDouble(0) ?: j.optDouble("x")
        val y = arr?.optDouble(1) ?: j.optDouble("y")
        if (x.isNaN() || y.isNaN()) throw EngineException(BlockReason.ERROR, "좌표 없음")
        return (x / entry.coordScale).toFloat().coerceIn(0f, 1f) to (y / entry.coordScale).toFloat().coerceIn(0f, 1f)
    }

    override suspend fun describe(screen: Bitmap): String = generate(EngineRequest(
        "안드로이드 화면을 한국어로 짧게 설명합니다. 눈에 띄는 버튼·입력칸·목록을 위에서 아래 순서로 나열하고 대략 위치(위/가운데/아래, 왼/오)를 붙이세요.",
        listOf(ChatMsg("user", "이 화면을 설명해 줘.")), listOf(screen), maxOutputTokens = 256, jsonOnly = false,
    ))

    /**
     * 모델 내리기. 반드시 잠금 안에서 — 추론 중에 풀면 네이티브 충돌(폴드8 실측: 발열 SEVERE 리스너가 추론 중 해제 → SIGSEGV).
     * 바깥(발열·삭제 버튼)에서는 이것을 부르면 진행 중인 추론이 끝난 뒤 내려간다.
     */
    override fun release() {
        scope.launch { mutex.withLock { freeNow() } }
    }

    private fun freeNow() {
        if (handle != 0L) { LlamaNative.free(handle); handle = 0L }
    }

    companion object {
        /** Qwen 계열 ChatML. 이미지 자리는 marker(mtmd 가 비전 토큰으로 바꾼다). */
        fun chatMl(system: String, msgs: List<ChatMsg>, marker: String?): String = buildString {
            append("<|im_start|>system\n").append(system).append("<|im_end|>\n")
            msgs.forEachIndexed { i, m ->
                val role = if (m.role == "assistant") "assistant" else "user"
                append("<|im_start|>").append(role).append('\n')
                if (marker != null && i == msgs.lastIndex && role == "user") append(marker).append('\n')
                append(m.text).append("<|im_end|>\n")
            }
            append("<|im_start|>assistant\n")
        }

        fun scaleLong(b: Bitmap, max: Int): Bitmap {
            val s = max.toFloat() / maxOf(b.width, b.height)
            val out = if (s >= 1f) b else Bitmap.createScaledBitmap(b, (b.width * s).toInt(), (b.height * s).toInt(), true)
            return if (out.config == Bitmap.Config.ARGB_8888) out else out.copy(Bitmap.Config.ARGB_8888, false)
        }
    }
}
