package com.johun.ddalkkak

import com.johun.ddalkkak.agent.Action
import com.johun.ddalkkak.agent.Previews
import com.johun.ddalkkak.agent.QuickCommand
import com.johun.ddalkkak.agent.QuickCommand.Cmd
import com.johun.ddalkkak.screen.Box
import com.johun.ddalkkak.screen.Elements
import com.johun.ddalkkak.screen.UiElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 번호 보여주고 말로 누르기 + 확인 카드 미리보기 */
class MarksTest {
    @Test fun showAndTapCommands() {
        assertEquals(Cmd.ShowMarks, QuickCommand.parse("번호 보여줘"))
        assertEquals(Cmd.ShowMarks, QuickCommand.parse("숫자 띄워"))
        assertEquals(Cmd.TapMark(2, false), QuickCommand.parse("2번 눌러"))
        assertEquals(Cmd.TapMark(12, false), QuickCommand.parse("12번"))
        assertEquals(Cmd.TapMark(3, true), QuickCommand.parse("3번 길게 눌러줘"))
        assertEquals(Cmd.TapMark(5, false), QuickCommand.parse("5번을 선택"))
        assertTrue(QuickCommand.parse("2번 버스 노선 알려줘") !is Cmd.TapMark)
    }

    @Test fun cropBoxClampsToScreen() {
        assertEquals(Box(0, 0, 148, 148), Elements.cropBox(Box(10, 20, 100, 100), 1080, 2340))
        assertEquals(Box(952, 2252, 1080, 2340), Elements.cropBox(Box(1000, 2300, 1080, 2340), 1080, 2340))
        assertEquals(Box(52, 52, 248, 248), Elements.cropBox(Box(100, 100, 200, 200), 1080, 2340))
    }

    @Test fun cardTextShowsNameNotLongExplanation() {
        val el = UiElement(7, Box(0, 0, 10, 10), "송금하기", "", "android.widget.Button", true, false, false)
        val t = Previews.cardText(Action("tap", mark = 7), el, "민감한 동작이에요", "")
        assertTrue(t.startsWith("'송금하기' 누르기"))
        assertFalse(t.contains("보낼 내용"))
        assertTrue(Previews.cardText(Action("tap"), el, "x", "곧 도착해").contains("보낼 내용: 곧 도착해"))
    }
}
