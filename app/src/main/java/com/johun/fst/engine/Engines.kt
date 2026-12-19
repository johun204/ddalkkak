package com.johun.fst.engine

import android.graphics.Bitmap
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

enum class EngineId(val label: String) {
    REMOTE_API("원격"), GEMINI_NANO("Gemini Nano"), LOCAL_VLM("폰 안 모델"), LOCAL_LLM("폰 안 텍스트 모델")
}

enum class Role(val label: String) {
    MAIN_AGENT("메인 에이전트"), SCREEN_STEP("화면 에이전트 다음 행동"), GROUNDING("요소 위치 찾기"), SCREEN_DESCRIBE("화면 설명")
}

/** 설정 > 화면 인식 엔진에서 역할별로 고르는 값. */
enum class EngineChoice(val label: String) { AUTO("자동"), REMOTE("원격"), NANO("Gemini Nano"), LOCAL("폰 안 모델(실험)"), HYBRID("하이브리드(실험)"),
    /** 'AI 연결 방식: 폰 기본 Gemini' — 서버 없이 Gemini Nano 만(서버로 넘어가지 않음) */
    NANO_ONLY("폰 기본 Gemini만") }

data class EngineCaps(
    val text: Boolean, val image: Boolean, val grounding: Boolean,
    val maxContextTokens: Int, val onDevice: Boolean,
    val needsForegroundUi: Boolean,
)

enum class BlockReason { QUOTA, BACKGROUND, THERMAL, BATTERY, BUSY, TIMEOUT, ERROR }

sealed interface EngineStatus {
    data object Ready : EngineStatus
    data class NeedsDownload(val bytes: Long) : EngineStatus
    data class Downloading(val progress: Float) : EngineStatus
    data class Blocked(val reason: BlockReason, val retryAfterMs: Long) : EngineStatus
    data class Unsupported(val why: String) : EngineStatus
}

data class ChatMsg(val role: String, val text: String) // system/user/assistant

/** 도구(함수) 정의. params 는 JSON 스키마 문자열. */
data class ToolSpec(val name: String, val description: String, val params: String)

data class EngineRequest(
    val system: String,
    val messages: List<ChatMsg>,
    val images: List<Bitmap> = emptyList(),
    val tools: List<ToolSpec> = emptyList(),
    val maxOutputTokens: Int = 384,
    val temperature: Float = 0.2f,
    val jsonOnly: Boolean = true,
    /** 추론(생각) 없이 바로 답하게(라이브 모드 — 반응 속도) */
    val noThink: Boolean = false,
    val timeoutMs: Long = 15_000,
)

/** 엔진이 막혔을 때 던진다. 라우터가 다음 엔진으로 넘긴다. */
class EngineException(val reason: BlockReason, msg: String, val retryAfterMs: Long = 0) : Exception(msg)

interface ReasoningEngine {
    val id: EngineId
    val caps: EngineCaps
    suspend fun status(): EngineStatus
    suspend fun prepare(onProgress: (Float) -> Unit = {}) {}
    /** 도구 호출은 `{"tool":이름,"args":{...}}` JSON 문자열로 돌려준다. */
    suspend fun generate(req: EngineRequest): String
    /** 글이 나오는 대로 조각을 넘긴다(Freefall 처럼 한 줄씩 바로 실행하려고). 못 하는 엔진은 다 받은 뒤 한 번에. */
    suspend fun generateStream(req: EngineRequest, onDelta: (String) -> Unit): String = generate(req).also(onDelta)
    fun release() {}
}

interface ScreenGrounder {
    /** 좌표는 화면 기준 0..1 정규화 */
    suspend fun locate(screen: Bitmap, target: String): Pair<Float, Float>
    suspend fun describe(screen: Bitmap): String
}

/** 발열·배터리 상태. 테스트에서 바꿔 끼운다. */
interface DeviceGuard {
    fun thermalSevere(): Boolean
    fun lowBattery(): Boolean // 15% 미만이고 충전 중 아님
}

data class RoutedResult(val text: String, val engine: EngineId, val ms: Long, val tried: List<String>)

/** 역할별 1·2·3순위. */
object EngineOrder {
    fun of(role: Role, choice: EngineChoice, richTree: Boolean): List<EngineId> = when (choice) {
        EngineChoice.REMOTE -> listOf(EngineId.REMOTE_API)
        EngineChoice.NANO_ONLY -> listOf(EngineId.GEMINI_NANO)
        EngineChoice.NANO -> listOf(EngineId.GEMINI_NANO, EngineId.LOCAL_VLM, EngineId.REMOTE_API)
        EngineChoice.LOCAL -> listOf(EngineId.LOCAL_VLM, EngineId.REMOTE_API)
        EngineChoice.HYBRID -> when (role) {
            Role.SCREEN_DESCRIBE, Role.GROUNDING -> listOf(EngineId.LOCAL_VLM, EngineId.REMOTE_API)
            else -> listOf(EngineId.GEMINI_NANO, EngineId.LOCAL_VLM, EngineId.REMOTE_API)
        }
        // 자동: 원격 → (목록이 충분하면) Nano 글.
        // 폰 안 모델은 폴드8 실측에서 단계당 15~22초(15초 제한 초과)·간헐적 네이티브 충돌 → 자동에서는 빼고, 직접 고를 때만(실험)
        EngineChoice.AUTO -> when (role) {
            Role.MAIN_AGENT -> listOf(EngineId.REMOTE_API, EngineId.GEMINI_NANO)
            Role.SCREEN_STEP -> if (richTree) listOf(EngineId.REMOTE_API, EngineId.GEMINI_NANO) else listOf(EngineId.REMOTE_API)
            Role.GROUNDING, Role.SCREEN_DESCRIBE -> listOf(EngineId.REMOTE_API)
        }
    }
}

/**
 * 역할에 맞는 엔진을 순서대로 시도한다.
 * - 한 단계 시간 제한(요청의 timeoutMs, 화면 단계 15초)
 * - 실패한 엔진은 30초 쉼, 할당량 초과는 retryDelay(0이면 1시간)
 * - 발열 SEVERE 면 폰 안 엔진 끔, 배터리 15% 미만이면 로컬 VLM 건너뜀
 */
class EngineRouter(
    private val choiceOf: (Role) -> EngineChoice,
    private val engineOf: (EngineId, Role) -> ReasoningEngine?,
    private val guard: DeviceGuard,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val restUntil = HashMap<String, Long>()

    fun rest(id: EngineId, role: Role, ms: Long) = synchronized(restUntil) { restUntil["$id/$role"] = now() + ms }

    fun resting(id: EngineId, role: Role) = synchronized(restUntil) { (restUntil["$id/$role"] ?: 0) > now() }

    suspend fun run(role: Role, richTree: Boolean = true, build: (EngineCaps) -> EngineRequest?): RoutedResult = runStream(role, richTree, null, build)

    /** onDelta 가 있으면 글을 흘려 받는다. 이미 조각을 넘긴 뒤 실패하면 줄이 겹치지 않게 다시 하지 않는다. */
    suspend fun runStream(role: Role, richTree: Boolean, onDelta: ((String) -> Unit)?, build: (EngineCaps) -> EngineRequest?): RoutedResult {
        val tried = mutableListOf<String>()
        for (id in EngineOrder.of(role, choiceOf(role), richTree)) {
            val e = engineOf(id, role) ?: continue
            when {
                e.caps.onDevice && guard.thermalSevere() -> { tried += "${id.label}: 발열로 끔"; continue }
                id == EngineId.LOCAL_VLM && guard.lowBattery() -> { tried += "${id.label}: 배터리 부족"; continue }
                resting(id, role) -> { tried += "${id.label}: 쉬는 중"; continue }
            }
            val st = runCatching { e.status() }.getOrElse { EngineStatus.Unsupported(it.message ?: "오류") }
            if (st !is EngineStatus.Ready) {
                tried += "${id.label}: ${statusText(st)}"
                if (st is EngineStatus.Blocked) rest(id, role, st.retryAfterMs.coerceAtLeast(30_000))
                continue
            }
            val req = build(e.caps) ?: run { tried += "${id.label}: 이 화면엔 맞지 않음"; null } ?: continue
            // 시간 초과·일시 오류는 한 번 더 해 보고 그래도 안 되면 30초 쉬게 한다(한 번의 지연으로 다음 작업까지 줄줄이 막히던 것, 실기기 채점에서 확인)
            var delivered = false
            for (attempt in 1..2) {
                val t0 = now()
                val retry = try {
                    val text = withTimeout(req.timeoutMs) {
                        if (onDelta == null) e.generate(req) else e.generateStream(req) { d -> delivered = true; onDelta(d) }
                    }
                    if (text.isBlank()) throw EngineException(BlockReason.ERROR, "빈 응답")
                    return RoutedResult(text, id, now() - t0, tried)
                } catch (ex: TimeoutCancellationException) {
                    tried += "${id.label}: 시간 초과"
                    true
                } catch (ex: EngineException) {
                    tried += "${id.label}: ${ex.message}"
                    if (ex.reason == BlockReason.QUOTA) { rest(id, role, if (ex.retryAfterMs > 0) ex.retryAfterMs else 3_600_000); false } else true
                } catch (ex: kotlinx.coroutines.CancellationException) {
                    throw ex
                } catch (ex: Exception) {
                    tried += "${id.label}: ${ex.message ?: ex.javaClass.simpleName}"
                    true
                }
                if (!retry || delivered) { if (delivered) rest(id, role, 30_000); break }
                if (attempt == 2) rest(id, role, 30_000)
            }
        }
        throw EngineException(BlockReason.ERROR, "쓸 수 있는 엔진이 없어요 (" + tried.joinToString(", ") + ")")
    }

    companion object {
        fun statusText(s: EngineStatus) = when (s) {
            EngineStatus.Ready -> "준비됨"
            is EngineStatus.NeedsDownload -> "모델 내려받기 필요"
            is EngineStatus.Downloading -> "내려받는 중 ${(s.progress * 100).toInt()}%"
            is EngineStatus.Blocked -> "막힘(${s.reason})"
            is EngineStatus.Unsupported -> s.why
        }
    }
}
