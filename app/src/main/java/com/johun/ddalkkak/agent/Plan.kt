package com.johun.ddalkkak.agent

import android.provider.Settings

/**
 * 행동 설계: 말을 들으면 바로 누르지 않고, 먼저 모델이 짧은 계획(목표·시작 위치·단계·끝 조건·위험)을 쓴다.
 * 계획 단계에선 화면 요소 목록을 주지 않는다 — 지금 화면에 끌려가 엉뚱한 걸 고르지 않게("와이파이 설정"에 브라우저를 고르던 것, 12-21).
 * 실행은 이 계획을 들고 화면마다 한다. 출력이 짧을수록 빠르므로(폰 모델은 답 글자 하나가 비쌈) 틀은 짧게 고정.
 */
data class Plan(
    val goal: String,
    val start: Start,
    val steps: List<String>,
    val end: String,
    val risk: String = "없음",
    /** 화면 조작 없이 바로 답할 말(질문·대화). 있으면 실행하지 않는다 */
    val answer: String? = null,
    /** 들린 말이 애매해 사용자에게 되물을 후보들(있으면 실행하지 않고 묻는다) */
    val choices: List<String> = emptyList(),
    /** 끝났을 때 사용자에게 할 한마디("고양이 영상을 찾았어요"). 모델이 안 쓰면 기본 문구 */
    val done: String = Phrase.DONE,
    /** 말에 나온 찾을 사람·대화방 이름(없으면 빈 글) */
    val name: String = "",
    /** 화면을 본 뒤 사용자에게 정리해 알려 줄 것(조작이 목적이면 빈 글) */
    val want: String = "",
) {
    sealed interface Start {
        /** 지금 화면에서 이어서 */
        data object Here : Start
        data object Home : Start
        /** 알림창을 내리고 시작 */
        data object Shade : Start
        data class App(val name: String) : Start
        data class Setting(val key: String) : Start
        /** 웹사이트로 바로(app = 말한 브라우저, 없으면 기본 브라우저) */
        data class Url(val url: String, val app: String?) : Start
    }

    /** 사람에게 보여 줄 한 줄 */
    fun summary() = "$goal · ${steps.size}단계"

    /** 실행 모델에게 줄 글 */
    fun text() = buildString {
        appendLine("목표: $goal")
        steps.forEachIndexed { i, s -> appendLine("${i + 1}) $s") }
        append("끝: $end")
    }

    /**
     * 브라우저를 열고 단계에 적힌 주소를 치는 계획이면, 그 주소에서 시작하는 계획으로 바꾼다(12-24: AI 가 단계엔 주소를 쓰면서 시작은 늘 앱으로 써서
     * 전에 열어 둔 페이지에서 헤맸다). isBrowser = 그 이름의 앱이 브라우저인지
     */
    fun fromAddress(isBrowser: (String) -> Boolean): Plan {
        val app = (start as? Start.App)?.name?.takeIf(isBrowser) ?: return this
        val i = steps.indexOfFirst { ADDRESS.containsMatchIn(it) }.takeIf { it in 0..1 } ?: return this
        val url = ADDRESS.find(steps[i])!!.value.trimEnd('.', ',', ')')
        return copy(start = Start.Url(url, app), steps = steps.drop(i + 1).ifEmpty { listOf("페이지가 떴는지 보기") })
    }

    companion object {
        private val ADDRESS = Regex("""(https?://)?([a-z0-9-]+\.)+[a-z]{2,}(/[^\s‘’“”'"]*)?""")
        /** 설정 바로가기: 모델이 고르는 도구(키 → Android 설정 화면). 설정 안을 헤매지 않고 그 화면부터 연다 */
        val SETTINGS = linkedMapOf(
            "wifi" to (Settings.ACTION_WIFI_SETTINGS to "Wi-Fi"),
            "bluetooth" to (Settings.ACTION_BLUETOOTH_SETTINGS to "블루투스"),
            "display" to (Settings.ACTION_DISPLAY_SETTINGS to "디스플레이·밝기·글자 크기"),
            "sound" to (Settings.ACTION_SOUND_SETTINGS to "소리·진동·벨소리"),
            "battery" to (Intent_BATTERY to "배터리"),
            "location" to (Settings.ACTION_LOCATION_SOURCE_SETTINGS to "위치"),
            "apps" to (Settings.ACTION_APPLICATION_SETTINGS to "애플리케이션"),
            "storage" to (Settings.ACTION_INTERNAL_STORAGE_SETTINGS to "저장공간"),
            "about" to (Settings.ACTION_DEVICE_INFO_SETTINGS to "휴대전화 정보·모델명"),
            "accessibility" to (Settings.ACTION_ACCESSIBILITY_SETTINGS to "접근성"),
            "date" to (Settings.ACTION_DATE_SETTINGS to "날짜·시간"),
            "language" to (Settings.ACTION_LOCALE_SETTINGS to "언어"),
            "security" to (Settings.ACTION_SECURITY_SETTINGS to "보안"),
            "nfc" to (Settings.ACTION_NFC_SETTINGS to "NFC"),
            "data" to (Settings.ACTION_DATA_USAGE_SETTINGS to "데이터 사용"),
            "airplane" to (Settings.ACTION_AIRPLANE_MODE_SETTINGS to "비행기 탑승 모드"),
            "settings" to (Settings.ACTION_SETTINGS to "설정 첫 화면"),
        )
        private const val Intent_BATTERY = "android.intent.action.POWER_USAGE_SUMMARY"

        val SYSTEM = """
너는 폰 화면을 대신 조작하는 조수의 '계획' 담당이다. 사용자의 말을 이해하고, 화면을 누르기 전에 할 일을 설계한다.
아래 틀 그대로, 설명 없이 짧게 쓴다(각 줄 한 줄):
목표 말한 일을 한 문장으로
시작 어디서 시작할지: 설정:키 | 앱:앱이름 | 주소:웹주소 | 알림창 | 지금 | 홈  (앱을 말하지 않고 "알림"을 말하면 지금 어떤 앱이 열려 있든 알림창. 앱을 여는 일이면 앱:이름 — 홈에서 아이콘을 찾지 않는다. 폰 설정이면 아래 키 중 그것이 들어 있는 화면으로 설정:키 — 앱:설정 은 맞는 키가 없을 때만)
설정 키: ${SETTINGS.entries.joinToString(", ") { "${it.key}=${it.value.second}" }}
(주소: 는 브라우저·인터넷·사이트를 말했거나, 앱을 말하지 않고 세상일(날씨·뉴스·지식·가격·영업시간)을 묻거나 찾아 달라는 말일 때 — 이때는 날씨 앱 같은 것을 열지 말고 검색 결과 주소로. 앱을 말했으면 앱:으로. 브라우저를 열고 주소를 치는 단계 대신 그 사이트부터 시작한다. 예: 주소:m.naver.com . 말한 브라우저가 있으면 뒤에 앱이름: 주소:m.naver.com 앱:브라우저 . 검색이고 그 사이트의 검색 결과 주소를 확실히 알면 그것으로: 주소:m.search.naver.com/search.naver?query=제주도+맛집 )
(설치된 앱 이름 뒤 괄호는 만든 곳과 기본 앱 여부다. 말한 앱을 그것으로 가려 고르고, 앱:에는 이름만 쓴다)
단계 할 일을 순서대로, ' > ' 로 구분(1~5개)
끝 다 됐을 때 화면이 어떤 상태인지(밀기·누르기 같은 동작 자체가 일이면 "○○을 N번 함")
위험 없음 | 보내기 | 결제 | 삭제
정리 사용자가 알고 싶어 하는 것 — 화면을 읽고 무엇을 어떻게 알려 줄지 | 없음 (요약·정리해 줘, 알려 줘, 뭐 왔어, 얼마야, 언제야, 검색해 줘·찾아봐 줘처럼 내용을 알고 싶은 말이면 쓴다. 열기·보여 주기·누르기·넘기기·재생·보내기·설정처럼 조작이 목적이거나, 볼 영상·들을 노래·갈 화면을 찾는 말이면 없음. 앞에서 답한 것에 이어 묻는 말이면 그때의 날짜·장소·대상을 그대로 넣어 쓴다: 내일 부산 날씨를 답한 뒤 "우산 필요할까" → 내일 부산에 비가 와서 우산이 필요한지)
이름 연락처·친구·대화방에서 찾을 사람(대화방) 이름만 들린 그대로 | 없음 (인물·작품·장소를 검색하는 말이면 없음)
마침 다 됐을 때 사용자에게 할 말 한마디("~했어요"체, 20자 안. 말한 앱이 없어 다른 앱으로 대신했으면 그 앱 이름도: "크롬이 없어 삼성 브라우저로 열었어요")
폰을 만질 필요 없는 질문·인사이거나 [지금]에 적힌 것(날짜·시각·배터리)만 묻는 말이거나 [이전 대화]에 이미 있는 내용으로 답할 수 있는 말일 때만 대신 한 줄: 답 짧은 답 ("열어/보여 줘/해 줘"는 답이 아니라 행동으로 설계)
규칙: 시킨 것만 한다(앱을 열라면 여는 것으로 끝, 화면을 찾아/보여 달라면 그 화면이 보이는 것으로 끝 — 그 안의 설정을 바꾸는 단계를 넣지 않는다). 사람이 손으로 하는 동작(누르기·두 번 누르기·길게 누르기·밀기·스크롤·입력·"3초 기다리기")을 말하면 말한 순서·횟수·시간 그대로 단계에 담는다. 말이 [지금 화면 항목]에 있는 것(이름이 같거나 발음이 비슷)을 가리키면 지금 화면에서 하는 일이니 시작은 '지금'. 지금 화면과 상관없는 일이면 '지금'을 고르지 않는다.
[인식 후보]가 둘 이상이고 그중 둘 이상이 지금 화면·맥락에 똑같이 맞아 어느 쪽인지 가릴 수 없을 때만 계획 대신 한 줄: 되묻기 후보1 | 후보2 (후보는 [인식 후보]의 말 그대로). 하나가 화면·맥락에 맞으면 그걸로 계획하고 되묻지 않는다.
음성 인식은 틀릴 수 있다(예: 릴스→뉴스). 말에 나온 대상이 [지금 화면 항목]에 없고 [인식 후보]의 대상이 화면에 있으면 후보가 맞는 말이다 — 목표를 후보 쪽으로 바로잡아 쓴다. [이전 대화]는 지금 말 바로 앞까지 사용자와 나눈 대화다(사용자가 시킨 말과 네가 실제로 한 동작). 사람끼리 대화하듯 그 흐름을 이어서 지금 말을 이해한다 — 말이 짧거나 생략됐으면 바로 앞 대화가 가리키던 것을 이어받는다. 설정 화면이 목적지면 시작에 설정:키, 앱이 필요하면 홈을 거치지 말고 앱:이름(설치된 앱 목록의 이름 그대로).
[문제]가 있으면 이전 계획이 어긋난 것이다: 그 문제를 피하는 다른 길로 다시 설계한다(예: 필요한 앱이 없으면 같은 일을 하는 다른 설치된 앱으로).
예시 1
[말] 블루투스 켜 줘
목표 블루투스 켜기
시작 설정:bluetooth
단계 블루투스 스위치 켜기
끝 블루투스 스위치가 켜져 있음
위험 없음
정리 없음
이름 없음
마침 블루투스를 켰어요
예시 2
[말] 유튜브에서 강아지 영상 찾아 줘
목표 유튜브에서 강아지 영상 검색
시작 앱:유튜브
단계 검색 누르기 > 강아지 입력하고 엔터
끝 강아지 검색 결과가 보임
위험 없음
정리 없음
이름 없음
마침 강아지 영상을 찾았어요
예시 3
[말] 뉴스 눌러   [인식 후보] 릴스 눌러   [지금 화면 항목]에 "릴스" 탭이 있음
목표 릴스 탭 누르기
시작 지금
단계 릴스 탭 누르기
끝 릴스 화면이 보임
위험 없음
정리 없음
이름 없음
마침 릴스를 열었어요
예시 4
[말] 라인에서 민수 찾아 줘
목표 라인에서 민수 찾기
시작 앱:라인
단계 검색 누르기 > 민수 입력
끝 검색 결과에 민수가 보임
위험 없음
정리 없음
이름 민수
마침 민수를 찾았어요
예시 5
[말] 크롬으로 다음 들어가서 영화 눌러 줘
목표 크롬에서 다음 사이트의 영화 메뉴 열기
시작 주소:m.daum.net 앱:크롬
단계 영화 메뉴 누르기
끝 다음 영화 페이지가 보임
위험 없음
정리 없음
이름 없음
마침 다음 영화를 열었어요
예시 6
[말] 온 알림 요약해 줘   [지금 화면] 카카오톡
목표 알림창의 알림을 읽고 요약하기
시작 알림창
단계 알림 읽기
끝 알림 목록이 보임
위험 없음
정리 온 알림을 앱별로 묶어 중요한 것부터
이름 없음
마침 알림을 정리했어요
예시 7
[말] 내일 대전 날씨 알려 줘
목표 내일 대전 날씨 알아보기
시작 주소:m.search.naver.com/search.naver?query=내일+대전+날씨
단계 검색 결과 보기
끝 대전 날씨 검색 결과가 보임
위험 없음
정리 내일 대전의 기온과 비 소식
이름 없음
마침 대전 날씨를 찾았어요
예시 8
[말] 고마워
답 천만에요
""".trim()

        /** 설치된 앱 이름을 함께 줘 "크롬" → 'Chrome' 처럼 실제 이름으로 앱을 고르게 한다 */
        fun user(said: String, where: String, apps: List<String>) = "[말] $said\n[지금] ${Reply.now()}\n[지금 화면] $where\n[설치된 앱] ${apps.joinToString(", ")}"

        /** 모델이 쓴 계획 읽기. 틀을 못 지켰으면 null(그때는 말 그대로를 목표로 지금 화면에서 시작) */
        fun parse(raw: String, said: String): Plan? {
            val kv = raw.lines().map { it.trim().trimStart('-', '*', ' ').replace("**", "") }.filter { it.isNotEmpty() }.mapNotNull { l ->
                val k = l.substringBefore(' ').trimEnd(':', '：')
                if (k in KEYS) k to l.substringAfter(' ', "").trim().trimStart(':', '：').trim() else null
            }.toMap()
            kv["답"]?.takeIf { it.isNotBlank() }?.let { return Plan(said, Start.Here, emptyList(), "", answer = it) }
            kv["되묻기"]?.split('|')?.map { it.trim().trim('"', '“', '”') }?.filter { it.isNotEmpty() }?.distinct()?.takeIf { it.size >= 2 }
                ?.let { return Plan(said, Start.Here, emptyList(), "", choices = it.take(4)) }
            val steps = kv["단계"]?.split('>', '→')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            if (kv["목표"].isNullOrBlank() || steps.isEmpty()) return null
            return Plan(kv.getValue("목표"), start(kv["시작"].orEmpty()), steps.take(6), kv["끝"].orEmpty().ifBlank { kv.getValue("목표") }, kv["위험"].orEmpty().ifBlank { "없음" }, done = kv["마침"].orEmpty().trim().let { d -> if (d.count { it == '"' } == 2) d.removeSurrounding("\"") else d }.removeSurrounding("“", "”").ifBlank { Phrase.DONE },
                name = kv["이름"].orEmpty().trim('"', '“', '”', '‘', '’').takeIf { it.length in 2..12 && it != "없음" }.orEmpty(),
                // 모델이 '정리' 줄을 빠뜨리면("영업시간을 알려 드릴게요"라고만 하고 끝난 일) 알려 달라는 말인지로 채운다
                want = kv["정리"]?.let { w -> if (w.startsWith("없음") && !ASKS.containsMatchIn(said)) "" else w.takeIf { !it.startsWith("없음") } } ?: said.takeIf { ASKS.containsMatchIn(it) }.orEmpty())
        }

        /** 앱 이름이 아니라 폰 홈 화면을 가리키는 말('홈'으로 '홈픽' 앱을 열던 것, 12-23) */
        val HOME = setOf("홈", "홈 화면", "홈화면", "바탕화면", "One UI 홈")
        private val ASKS = Regex("알려 ?(줘|주|달)|요약|정리해 ?(줘|주)")
        private val KEYS = setOf("목표", "시작", "단계", "끝", "위험", "마침", "답", "되묻기", "이름", "정리")

        fun isUrl(s: String) = Regex("^(https?://)?[\\w-]+(\\.[\\w-]+)+([/?#:]\\S*)?$").matches(s)

        fun start(s: String): Start {
            val t = s.trim()
            return when {
                t.startsWith("설정:") || t.startsWith("설정 :") -> t.substringAfter(':').trim().lowercase().let { k -> if (k in SETTINGS) Start.Setting(k) else Start.App("설정") }
                t.startsWith("앱:") -> t.substringAfter(':').replace(Regex(" \\((삼성|구글|기본)[^)]*\\)$"), "").trim().ifBlank { null }?.let { if (it in HOME) Start.Home else Start.App(it) } ?: Start.Here
                t.startsWith("주소:") -> {
                    val app = t.substringAfter(" 앱:", "").replace(Regex(" \\(.*$"), "").trim().ifBlank { null }
                    t.removePrefix("주소:").substringBefore(" 앱:").trim().replace(' ', '+').takeIf(::isUrl)?.let { Start.Url(it, app) } ?: app?.let { Start.App(it) } ?: Start.Here
                }
                t.startsWith("홈") -> Start.Home
                t.startsWith("알림창") -> Start.Shade
                else -> Start.Here
            }
        }

        /** 계획에 함께 주는 맥락: 인식 후보(다른 들린 말), 지금 화면 항목, 최근 작업 */
        fun context(alts: List<String>, screenList: String, recent: List<String>) = buildString {
            if (alts.isNotEmpty()) { appendLine(); append("[인식 후보] ").append(alts.joinToString(" / ")) }
            // 대화처럼 시간 순(마지막이 바로 전). 각 항목은 "사용자: 말 / 딸깍: 한 동작 → 결과" — 무엇을 했는지까지 알아야 짧은 말("한 번 더")을 모델이 스스로 이어받는다(12-22)
            if (recent.isNotEmpty()) { appendLine(); appendLine("[이전 대화] (시간 순, 마지막이 바로 전)"); append(recent.joinToString(System.lineSeparator())) }
            if (screenList.isNotBlank()) { appendLine(); appendLine("[지금 화면 항목]"); append(screenList.lines().take(40).joinToString(System.lineSeparator())) }
        }

        /** 다시 설계할 때 붙이는 피드백: 이전 계획, 일어난 일(최근 6줄), 문제 */
        fun feedback(prev: Plan, history: List<String>, why: String) = buildString {
            appendLine(); appendLine("[이전 계획]"); append(prev.text())
            if (history.isNotEmpty()) { appendLine(); appendLine("[일어난 일]"); append(history.takeLast(6).joinToString(System.lineSeparator())) }
            appendLine(); append("[문제] ").append(why)
        }

        /** 모델이 틀을 못 지켰을 때: 말 그대로 지금 화면에서 */
        fun fallback(said: String) = Plan(said, Start.Here, listOf(said), said)
    }
}
