package com.johun.fst

import com.johun.fst.screen.Box
import com.johun.fst.screen.Elements
import com.johun.fst.screen.UiElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ElementsTest {
    private fun el(m: Int, b: Box, text: String = "", click: Boolean = true, cls: String = "android.widget.Button") =
        UiElement(m, b, text, "", cls, click, false, false)

    @Test fun formatLine() {
        val s = Elements.format(listOf(el(12, Box(800, 2100, 950, 2250), "보내기")), 1080, 2340)
        assertEquals("[12] 버튼 \"보내기\" (0.81,0.93)", s)
    }

    @Test fun compactLimits() {
        val many = (1..100).map { el(it, Box(0, it * 10, 100, it * 10 + 9), "가".repeat(60)) }
        val lines = Elements.compact(many, 1080, 2340).lines()
        assertEquals(60, lines.size)
        assertTrue(lines.first().contains("가".repeat(40) + "…"))
        assertFalse(lines.first().contains("가".repeat(41)))
    }

    @Test fun snapSmallestContaining() {
        val big = el(1, Box(0, 0, 1000, 1000)); val small = el(2, Box(100, 100, 300, 300))
        assertEquals(2, Elements.snap(listOf(big, small), 150, 150)!!.mark)
    }

    @Test fun snapNearestWithinRange() {
        val a = el(1, Box(100, 100, 200, 200))
        assertEquals(1, Elements.snap(listOf(a), 230, 150)!!.mark)
        assertNull(Elements.snap(listOf(a), 600, 600))
        assertNull(Elements.snap(listOf(el(3, Box(0, 0, 10, 10), click = false)), 5, 5))
    }

    @Test fun visiblePointAvoidsPip() {
        val box = Box(0, 1000, 1080, 1400)
        val pip = Box(600, 900, 1080, 1500)
        val (x, _) = Elements.visiblePoint(box, pip)!!
        assertTrue(x < 600)
        assertNull(Elements.visiblePoint(Box(700, 1000, 900, 1200), pip))
        assertEquals(box.cx to box.cy, Elements.visiblePoint(box, null))
    }

    @Test fun richness() {
        assertTrue(Elements.isRich((1..4).map { el(it, Box(0, 0, 10, 10), "글$it") }))
        assertFalse(Elements.isRich(listOf(el(1, Box(0, 0, 10, 10)))))
    }

    @Test fun coveredMarkedAndLast() {
        val els = listOf(el(1, Box(0, 0, 10, 10), "가려진").copy(covered = true), el(2, Box(0, 20, 10, 30), "보임"))
        val lines = Elements.format(els, 100, 100).lines()
        assertTrue(lines[0].startsWith("[2]")); assertTrue(lines[1].endsWith("가려짐"))
    }

    @Test fun scrollAreaIgnoresThinStrips() {
        fun sc(m: Int, b: Box) = UiElement(m, b, "", "", "androidx.recyclerview.widget.RecyclerView", false, false, true)
        val chips = sc(1, Box(0, 100, 1248, 220))      // 위쪽 칩 줄(가로 스크롤)
        val list = sc(2, Box(0, 300, 1248, 1900))      // 세로 목록
        assertEquals(2, com.johun.fst.screen.Scroll.pick(listOf(chips, list), "down", 1248, 1972)!!.mark)
        assertNull(com.johun.fst.screen.Scroll.pick(listOf(chips), "down", 1248, 1972)) // 없으면 화면 가운데 스와이프
        assertEquals(1, com.johun.fst.screen.Scroll.pick(listOf(chips), "left", 1248, 1972)!!.mark)
    }
}
