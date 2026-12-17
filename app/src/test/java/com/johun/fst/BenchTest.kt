package com.johun.fst

import com.johun.fst.engine.Bench
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchTest {
    @Test fun fiveScreens() = assertEquals(5, Bench.SCREENS.size)

    @Test fun scoring() {
        val settings = Bench.SCREENS[0]
        assertTrue(Bench.correct(settings, """{"action":"tap","mark":3}"""))
        assertFalse(Bench.correct(settings, """{"action":"tap","mark":4}"""))
        val sparse = Bench.SCREENS[4]
        // '시작' 영역(340..740, 1500..1700) 안의 좌표면 정답
        assertTrue(Bench.correct(sparse, """{"action":"tap","x":${540.0 / Bench.W},"y":${1600.0 / Bench.H}}"""))
        assertTrue(Bench.correct(sparse, """{"action":"tap","coordinate":[500,684]}""")) // Qwen 0..999
        assertFalse(Bench.correct(sparse, """{"action":"tap","x":0.5,"y":0.1}"""))
        assertTrue(Bench.correct(Bench.SCREENS[3], """{"action":"scroll","direction":"down"}"""))
    }
}
