package com.johun.fst

import com.johun.fst.engine.BlockReason
import com.johun.fst.engine.DeviceGuard
import com.johun.fst.engine.EngineCaps
import com.johun.fst.engine.EngineChoice
import com.johun.fst.engine.EngineException
import com.johun.fst.engine.EngineId
import com.johun.fst.engine.EngineRequest
import com.johun.fst.engine.EngineRouter
import com.johun.fst.engine.EngineStatus
import com.johun.fst.engine.ReasoningEngine
import com.johun.fst.engine.Role
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RouterTest {
    private class Fake(override val id: EngineId, var fail: Exception? = null, val onDevice: Boolean = false, val slowMs: Long = 0) : ReasoningEngine {
        var calls = 0
        override val caps = EngineCaps(true, false, false, 4000, onDevice, false)
        override suspend fun status() = EngineStatus.Ready
        override suspend fun generate(req: EngineRequest): String {
            calls++
            if (slowMs > 0) delay(slowMs)
            fail?.let { throw it }
            return "ok-$id"
        }
    }

    private class Guard(var hot: Boolean = false, var low: Boolean = false) : DeviceGuard {
        override fun thermalSevere() = hot
        override fun lowBattery() = low
    }

    private var clock = 0L
    private val remote = Fake(EngineId.REMOTE_API)
    private val nano = Fake(EngineId.GEMINI_NANO, onDevice = true)
    private val local = Fake(EngineId.LOCAL_VLM, onDevice = true)
    private val guard = Guard()
    private fun router(choice: EngineChoice = EngineChoice.AUTO) =
        EngineRouter({ choice }, { id, _ -> listOf(remote, nano, local).first { it.id == id } }, guard) { clock }

    private val req = { _: EngineCaps -> EngineRequest("s", emptyList(), timeoutMs = 15_000) }

    @Test fun autoPrefersRemote() = runTest {
        assertEquals(EngineId.REMOTE_API, router().run(Role.SCREEN_STEP, true, req).engine)
    }

    @Test fun fallbackAndRest30s() = runTest {
        remote.fail = EngineException(BlockReason.ERROR, "down")
        val r = router()
        assertEquals(EngineId.GEMINI_NANO, r.run(Role.SCREEN_STEP, true, req).engine)
        remote.fail = null
        clock += 10_000
        assertEquals(EngineId.GEMINI_NANO, r.run(Role.SCREEN_STEP, true, req).engine) // 아직 쉬는 중
        clock += 21_000
        assertEquals(EngineId.REMOTE_API, r.run(Role.SCREEN_STEP, true, req).engine)
    }

    @Test fun backgroundBlockedGoesToNext() = runTest {
        nano.fail = EngineException(BlockReason.BACKGROUND, "Nano 백그라운드 차단")
        val r = router(EngineChoice.NANO)
        val res = r.run(Role.SCREEN_STEP, true, req)
        assertEquals(EngineId.LOCAL_VLM, res.engine)
        assertTrue(res.tried.first().contains("백그라운드"))
    }

    @Test fun quotaRestsOneHourWhenNoDelay() = runTest {
        nano.fail = EngineException(BlockReason.QUOTA, "quota", 0)
        val r = router(EngineChoice.NANO)
        r.run(Role.SCREEN_STEP, true, req)
        nano.fail = null
        clock += 59 * 60_000
        assertTrue(r.resting(EngineId.GEMINI_NANO, Role.SCREEN_STEP))
        clock += 2 * 60_000
        assertEquals(EngineId.GEMINI_NANO, r.run(Role.SCREEN_STEP, true, req).engine)
    }

    @Test fun autoSkipsNanoWhenTreeIsPoorAndNeverUsesLocal() = runTest {
        remote.fail = EngineException(BlockReason.ERROR, "down")
        // 자동: 목록이 빈약하면 Nano 안 씀, 폰 안 모델은 자동에서 빠짐(실측 15~22초·충돌) → 쓸 엔진 없음
        assertTrue(runCatching { router().run(Role.SCREEN_STEP, false, req) }.exceptionOrNull() is EngineException)
        assertEquals(0, nano.calls); assertEquals(0, local.calls)
        // 직접 고르면 쓴다
        assertEquals(EngineId.LOCAL_VLM, router(EngineChoice.LOCAL).run(Role.SCREEN_STEP, false, req).engine)
    }

    @Test fun thermalAndBattery() = runTest {
        guard.hot = true
        assertEquals(EngineId.REMOTE_API, router(EngineChoice.NANO).run(Role.SCREEN_STEP, true, req).engine)
        guard.hot = false; guard.low = true
        assertEquals(EngineId.REMOTE_API, router(EngineChoice.LOCAL).run(Role.SCREEN_STEP, true, req).engine)
        assertEquals(0, local.calls)
    }

    @Test fun stepTimeout15s() = runTest {
        val slow = Fake(EngineId.REMOTE_API, slowMs = 20_000)
        val r = EngineRouter({ EngineChoice.AUTO }, { id, _ -> if (id == EngineId.REMOTE_API) slow else nano }, guard) { clock }
        val res = r.run(Role.SCREEN_STEP, true, req)
        assertEquals(EngineId.GEMINI_NANO, res.engine)
        assertTrue(res.tried.first().contains("시간 초과"))
    }

    @Test fun retriesOnceBeforeResting() = runTest {
        // 한 번 실패(일시 오류)는 바로 다시 해서 성공하면 쉬지 않는다
        val flaky = object : ReasoningEngine {
            var calls = 0
            override val id = EngineId.REMOTE_API
            override val caps = EngineCaps(true, false, false, 4000, false, false)
            override suspend fun status() = EngineStatus.Ready
            override suspend fun generate(req: EngineRequest): String { calls++; if (calls == 1) throw RuntimeException("잠깐 끊김"); return "ok" }
        }
        val r = EngineRouter({ EngineChoice.REMOTE }, { id, _ -> if (id == EngineId.REMOTE_API) flaky else null }, guard) { clock }
        assertEquals("ok", r.run(Role.SCREEN_STEP, true, req).text)
        assertEquals(false, r.resting(EngineId.REMOTE_API, Role.SCREEN_STEP))
        // 두 번 연속 실패하면 그때 쉰다
        remote.fail = RuntimeException("x")
        val r2 = EngineRouter({ EngineChoice.REMOTE }, { id, _ -> if (id == EngineId.REMOTE_API) remote else null }, guard) { clock }
        assertTrue(runCatching { r2.run(Role.SCREEN_STEP, true, req) }.isFailure)
        assertEquals(2, remote.calls); assertTrue(r2.resting(EngineId.REMOTE_API, Role.SCREEN_STEP))
    }

    @Test(expected = EngineException::class)
    fun allFail() = runTest {
        remote.fail = RuntimeException("x"); nano.fail = RuntimeException("y"); local.fail = RuntimeException("z")
        router().run(Role.SCREEN_STEP, true, req)
    }

    @Test fun geminiOnlyModeNeverCallsServer() = runTest {
        // 'AI 연결: 폰 기본 Gemini' — 서버가 있어도 부르지 않고, Nano 가 막히면 서버로 넘어가지 않고 실패
        assertEquals(EngineId.GEMINI_NANO, router(EngineChoice.NANO_ONLY).run(Role.MAIN_AGENT, true, req).engine)
        assertEquals(EngineId.GEMINI_NANO, router(EngineChoice.NANO_ONLY).run(Role.SCREEN_STEP, false, req).engine)
        nano.fail = EngineException(BlockReason.BACKGROUND, "Nano 백그라운드 차단")
        assertTrue(runCatching { router(EngineChoice.NANO_ONLY).run(Role.SCREEN_STEP, true, req) }.exceptionOrNull() is EngineException)
        assertEquals(0, remote.calls); assertEquals(0, local.calls)
    }
}
