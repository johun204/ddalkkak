package com.johun.ddalkkak.voice

/**
 * 읽어 주는 동안 들린 말에서 사용자가 한 말만 남긴다(사용자 12-25: 읽는 중에 끊고 대답). 마이크에 새어 든 읽기 소리를 답으로 받으면 안 된다.
 * 헷갈리면 읽기 소리로 본다: 놓치면 다시 말하면 되지만, 잘못 받으면 엉뚱한 것을 누른다.
 */
object Echo {
    /** 이보다 짧게 겹치면 떼지 않는다: "스톱워치 눌러"에서 '스톱워치'를 떼면 안 된다 */
    private const val CUT = 6
    private val COUNT = listOf("한", "두", "세", "네", "다섯", "여섯", "일곱", "여덟", "아홉", "열")

    private fun norm(s: String) = s.filter(Char::isLetterOrDigit).lowercase()
    private fun join(t: List<String>) = t.joinToString("") { norm(it) }

    /** 글의 "2개"는 "두 개"로 읽히고 그렇게 받아 적힌다 */
    private fun asRead(s: String) = Regex("""(?<!\d)(10|[1-9])(?=(개|번|시|명|장|통))""").replace(s) { COUNT[it.value.toInt() - 1] + " " }

    /** 사용자 말(없으면 빈 글). spoken = 지금 읽고 있는 글 */
    fun mine(heard: String, spoken: String): String {
        val texts = listOf(spoken, asRead(spoken))
        val sps = texts.map(::norm).distinct()
        val words = texts.flatMap { it.split(Regex("""[^\p{L}\p{N}]+""")) }.map(::norm).toSet()
        var toks = heard.trim().split(Regex("""\s+""")).filter { norm(it).isNotEmpty() }
        // 앞뒤에 붙은, 읽은 글과 같은 부분을 뗀다("어느 걸 누를까요 두 번째" → "두 번째")
        var next: Char? = null // 뗀 앞부분 바로 다음에 읽을 글자
        for (k in toks.size downTo 1) {
            val p = join(toks.take(k))
            val sp = sps.firstOrNull { p.length >= CUT && p in it } ?: continue
            next = sp.getOrNull(sp.indexOf(p) + p.length); toks = toks.drop(k); break
        }
        for (k in toks.size downTo 1) {
            val p = join(toks.takeLast(k))
            if (p.length >= CUT && sps.any { p in it }) { toks = toks.dropLast(k); break }
        }
        val r = join(toks)
        return when {
            r.isEmpty() -> ""
            r.length <= 3 && r in words -> ""
            r.length <= 4 && r[0] == next -> "" // 읽는 중인 다음 낱말이 덜 들린 것
            r.length >= 4 && r.windowed(2).let { b -> b.count { g -> sps.any { g in it } } * 100 >= b.size * (if (next != null) 50 else 65) } -> "" // 조금 틀리게 받아 적은 읽기 소리(읽기 소리에 이어졌으면 더 엄격하게)
            else -> toks.joinToString(" ")
        }
    }
}
