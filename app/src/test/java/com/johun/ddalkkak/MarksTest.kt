package com.johun.ddalkkak

import com.johun.ddalkkak.agent.Action
import com.johun.ddalkkak.agent.Previews
import com.johun.ddalkkak.screen.Box
import com.johun.ddalkkak.screen.Elements
import com.johun.ddalkkak.screen.UiElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 확인 카드 미리보기 */
class MarksTest {
    @Test fun cropBoxClampsToScreen() {
        assertEquals(Box(0, 0, 148, 148), Elements.cropBox(Box(10, 20, 100, 100), 1080, 2340))
        assertEquals(Box(952, 2252, 1080, 2340), Elements.cropBox(Box(1000, 2300, 1080, 2340), 1080, 2340))
        assertEquals(Box(52, 52, 248, 248), Elements.cropBox(Box(100, 100, 200, 200), 1080, 2340))
    }

}
