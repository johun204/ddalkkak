package com.johun.fst

import com.johun.fst.agent.ActionParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionParserTest {
    @Test fun plainJson() {
        val a = ActionParser.parseAction("""{"action":"tap","mark":12,"reason":"보내기"}""")!!
        assertEquals("tap", a.type); assertEquals(12, a.mark)
    }

    @Test fun fencedWithChatter() {
        val a = ActionParser.parseAction("다음 동작입니다.\n```json\n{\"action\":\"type\",\"mark\":3,\"text\":\"안녕 {친구}\"}\n```\n끝")!!
        assertEquals("type", a.type); assertEquals("안녕 {친구}", a.text)
    }

    @Test fun toolCallTagAndThink() {
        val a = ActionParser.parseAction("<think>음… {\"x\":1}</think><tool_call>{\"name\":\"act\",\"arguments\":{\"action\":\"click\",\"mark\":2}}</tool_call>")!!
        assertEquals("tap", a.type); assertEquals(2, a.mark)
    }

    @Test fun qwenCoordinatesNormalized() {
        // Qwen3-VL 은 0..999 상대 좌표
        val a = ActionParser.parseAction("""{"action":"tap","coordinate":[500,999]}""")!!
        assertEquals(500 / 999f, a.x!!, 1e-4f); assertEquals(1f, a.y!!, 1e-4f)
        val b = ActionParser.parseAction("""{"action":"tap","x":0.25,"y":0.5}""")!!
        assertEquals(0.25f, b.x!!, 1e-6f)
    }

    @Test fun synonymsAndInvalid() {
        assertEquals("done", ActionParser.parseAction("""{"action":"finish","status":"완료","result":"ok"}""")!!.type)
        assertEquals("open_app", ActionParser.parseAction("""{"action":"launch","app":"카카오톡"}""")!!.type)
        assertNull(ActionParser.parseAction("""{"action":"fly"}"""))
        assertNull(ActionParser.parseAction("그냥 글"))
    }

    @Test fun toolCallFallback() {
        val t = ActionParser.parseToolCall("""도구를 씁니다 {"name":"operate_screen","arguments":"{\"goal\":\"설정 열기\"}"}""", setOf("operate_screen"))!!
        assertEquals("operate_screen", t.name); assertEquals("설정 열기", t.args.getString("goal"))
        val n = ActionParser.parseToolCall("""{"tool":"remember","args":{"text":"커피는 라떼"}}""", setOf("remember"))
        assertNotNull(n)
        assertNull(ActionParser.parseToolCall("""{"tool":"rm_rf","args":{}}""", setOf("remember")))
    }

    @Test fun signatureStable() {
        val a = ActionParser.parseAction("""{"action":"tap","mark":4}""")!!
        assertTrue(a.signature == ActionParser.parseAction("""{"action":"tap","mark":4,"reason":"다름"}""")!!.signature)
    }
}
