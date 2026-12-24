package com.johun.ddalkkak.agent

/**
 * 소리가 비슷한 이름 찾기("박민우"↔"박민호", "지원"↔"지은"). 이름 목록은 두지 않고, 그때 화면·바로 앞 대화·인식 후보에 있는 글자와만 견준다.
 * 고르는 것은 여기서 하지 않는다 — 비슷한 이름이 있으면 사용자에게 묻는다(사용자 12-23).
 */
object Names {
    private fun hangul(s: String) = s.isNotEmpty() && s.all { it in '가'..'힣' }
    /** "지원이" → "지원" */
    private fun base(n: String) = if (n.length == 3 && n.endsWith("이")) n.dropLast(1) else n
    private fun jamo(c: Char) = (c - '가').let { Triple(it / 588, it % 588 / 28, it % 28) }

    /** 글자 수가 같고 자음·모음이 한두 개만 다름(두 글자 이름은 하나까지) */
    fun alike(a0: String, b0: String): Boolean {
        val a = base(a0); val b = base(b0)
        if (a == b || a.length != b.length || a.length !in 2..5 || !hangul(a) || !hangul(b)) return false
        val diff = a.indices.sumOf { i -> val x = jamo(a[i]); val y = jamo(b[i]); listOf(x.first != y.first, x.second != y.second, x.third != y.third).count { it } }
        return diff <= if (a.length == 2) 1 else 2
    }

    /** 글들 속에서 그 이름과 소리가 비슷한 이름(낱말 앞부분). 가까이 나온 것부터 최대 3개 */
    fun near(name: String, texts: List<String>): List<String> {
        val n = base(name.replace(" ", ""))
        if (!hangul(n)) return emptyList()
        return texts.asSequence().flatMap { it.split(Regex("[^가-힣]+")).asSequence() }.filter { it.length >= n.length }.map { it.take(n.length) }
            .filter { alike(n, it) }.distinct().take(3).toList()
    }

    fun seen(name: String, texts: List<String>) = Judge.norm(base(name)).let { n -> n.isNotEmpty() && texts.any { Judge.norm(it).contains(n) } }
}
