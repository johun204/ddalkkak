package com.johun.ddalkkak.service

import android.content.Context
import android.content.Intent

/** 앱 이름(말한 그대로) → 패키지. */
object AppResolver {
    /**
     * 줄임말·영어 별칭 → 후보(패키지 이름 먼저, 그다음 앱 이름). 앞 후보부터 설치된 앱과 맞춰 본다.
     * 키는 [norm] 으로 맞춘다(띄어쓰기·대소문자·'앱' 무시).
     */
    private val ALIAS: Map<String, List<String>> = listOf(
        listOf("카톡", "카카오톡", "kakao", "kakaotalk", "kakao talk") to listOf("com.kakao.talk", "카카오톡"),
        listOf("유튭", "유튜브", "youtube", "yt") to listOf("com.google.android.youtube", "youtube"),
        listOf("유튜브뮤직", "유튭뮤직", "youtube music", "yt music") to listOf("com.google.android.apps.youtube.music", "youtube music"),
        listOf("인스타", "인스타그램", "instagram", "insta") to listOf("com.instagram.android", "instagram"),
        listOf("페북", "페이스북", "facebook") to listOf("com.facebook.katana", "facebook"),
        listOf("트위터", "엑스", "twitter") to listOf("com.twitter.android", "twitter"),
        listOf("스레드", "threads") to listOf("com.instagram.barcelona", "threads"),
        listOf("틱톡", "tiktok") to listOf("com.zhiliaoapp.musically", "tiktok"),
        listOf("네이버", "naver") to listOf("com.nhn.android.search", "네이버"),
        listOf("네페", "네이버페이", "naver pay") to listOf("com.naverfin.payapp", "네이버페이"),
        listOf("네지", "네이버지도", "네이버 지도", "naver map") to listOf("com.nhn.android.nmap", "네이버 지도"),
        listOf("웹툰", "네이버웹툰", "webtoon") to listOf("com.nhn.android.webtoon", "웹툰"),
        listOf("파파고", "papago", "번역") to listOf("com.naver.labs.translator", "파파고"),
        listOf("카맵", "카카오맵", "kakao map") to listOf("net.daum.android.map", "카카오맵"),
        listOf("카택", "카카오t", "카카오택시", "kakao t") to listOf("com.kakao.taxi", "카카오 t"),
        listOf("카뱅", "카카오뱅크") to listOf("com.kakaobank.channel", "카카오뱅크"),
        listOf("카카오페이", "kakao pay") to listOf("com.kakaopay.app", "카카오페이"),
        listOf("카카오페이지") to listOf("com.kakao.page", "카카오페이지"),
        listOf("배민", "배달의민족", "baemin") to listOf("com.sampleapp", "배달의민족"),
        listOf("요기요", "yogiyo") to listOf("com.fineapp.yogiyo", "요기요"),
        listOf("쿠팡", "coupang") to listOf("com.coupang.mobile", "쿠팡"),
        listOf("쿠팡이츠", "coupang eats") to listOf("com.coupang.mobile.eats", "쿠팡이츠"),
        listOf("당근", "당근마켓", "karrot") to listOf("com.towneers.www", "당근"),
        listOf("무신사", "musinsa") to listOf("com.musinsa.store", "무신사"),
        listOf("11번가") to listOf("com.elevenst", "11번가"),
        listOf("지마켓", "g마켓", "gmarket") to listOf("com.ebay.global.gmarket", "g마켓"),
        listOf("티맵", "tmap") to listOf("com.skt.tmap.ku", "tmap"),
        listOf("코레일", "코레일톡", "korail") to listOf("com.korail.talk", "코레일톡"),
        listOf("멜론", "melon") to listOf("com.iloen.melon", "멜론"),
        listOf("지니", "지니뮤직", "genie") to listOf("com.ktmusic.geniemusic", "지니"),
        listOf("스포티파이", "spotify") to listOf("com.spotify.music", "spotify"),
        listOf("넷플", "넷플릭스", "netflix") to listOf("com.netflix.mediaclient", "netflix"),
        listOf("토스", "toss") to listOf("viva.republica.toss", "토스"),
        listOf("삼페", "삼성페이", "삼성월렛", "월렛", "samsung pay", "samsung wallet", "wallet") to listOf("com.samsung.android.spay", "wallet"),
        listOf("크롬", "chrome") to listOf("com.android.chrome", "chrome"),
        listOf("브라우저", "인터넷", "삼성인터넷", "사파리", "browser", "internet", "safari") to listOf("com.sec.android.app.sbrowser", "인터넷", "com.android.chrome"),
        listOf("구글", "google") to listOf("com.google.android.googlequicksearchbox", "google"),
        listOf("지메일", "gmail", "메일", "mail", "email") to listOf("com.google.android.gm", "gmail", "com.samsung.android.email.provider"),
        listOf("구글맵", "구글지도", "구글 지도", "google maps", "maps", "map") to listOf("com.google.android.apps.maps", "지도"),
        listOf("지도") to listOf("지도", "com.google.android.apps.maps"),
        listOf("구글포토", "구글 포토", "google photos", "photos") to listOf("com.google.android.apps.photos", "포토"),
        listOf("구글번역", "구글 번역", "google translate", "translate") to listOf("com.google.android.apps.translate", "번역"),
        listOf("제미나이", "gemini") to listOf("com.google.android.apps.bard", "gemini"),
        listOf("챗gpt", "챗지피티", "chatgpt") to listOf("com.openai.chatgpt", "chatgpt"),
        listOf("디코", "디스코드", "discord") to listOf("com.discord", "discord"),
        listOf("텔레그램", "텔레", "telegram") to listOf("org.telegram.messenger", "telegram"),
        listOf("라인", "line") to listOf("jp.naver.line.android", "line"),
        listOf("슬랙", "slack") to listOf("com.slack", "slack"),
        listOf("줌", "zoom") to listOf("us.zoom.videomeetings", "zoom"),
        listOf("플스", "플레이스토어", "플레이 스토어", "play store", "playstore", "google play") to listOf("com.android.vending", "play 스토어"),
        listOf("갤스", "갤럭시스토어", "갤럭시 스토어", "galaxy store") to listOf("com.sec.android.app.samsungapps", "galaxy store"),
        listOf("캘린더", "달력", "calendar") to listOf("com.samsung.android.calendar", "캘린더", "com.google.android.calendar"),
        listOf("계산기", "calculator") to listOf("com.sec.android.app.popupcalculator", "계산기", "calculator"),
        listOf("카메라", "camera") to listOf("com.sec.android.app.camera", "카메라", "camera"),
        listOf("갤러리", "사진", "gallery") to listOf("com.sec.android.gallery3d", "갤러리", "com.google.android.apps.photos"),
        listOf("문자", "메시지", "메세지", "sms", "messages", "message") to listOf("com.samsung.android.messaging", "메시지", "com.google.android.apps.messaging"),
        listOf("전화", "통화", "phone", "dialer") to listOf("com.samsung.android.dialer", "전화", "com.google.android.dialer"),
        listOf("연락처", "contacts") to listOf("com.samsung.android.app.contacts", "연락처", "com.google.android.contacts"),
        listOf("설정", "환경설정", "settings") to listOf("com.android.settings", "설정"),
        listOf("시계", "알람", "타이머", "clock", "alarm", "timer") to listOf("com.sec.android.app.clockpackage", "시계", "com.google.android.deskclock"),
        listOf("메모", "노트", "삼성노트", "samsung notes", "notes", "memo") to listOf("com.samsung.android.app.notes", "samsung notes"),
        listOf("내파일", "내 파일", "파일", "files", "my files") to listOf("com.sec.android.app.myfiles", "내 파일"),
        listOf("날씨", "weather") to listOf("com.sec.android.daemonapp", "날씨"),
        listOf("삼성헬스", "헬스", "samsung health") to listOf("com.sec.android.app.shealth", "samsung health"),
        listOf("녹음", "음성녹음", "녹음기", "voice recorder") to listOf("com.sec.android.app.voicenote", "음성 녹음"),
        listOf("스마트싱스", "smartthings") to listOf("com.samsung.android.oneconnect", "smartthings"),
    ).flatMap { (keys, cands) -> keys.map { norm(it) to cands } }.toMap()

    data class AppInfo(val pkg: String, val label: String)

    fun installed(ctx: Context): List<AppInfo> {
        val pm = ctx.packageManager
        return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { AppInfo(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
            .distinctBy { it.pkg }.sortedBy { it.label }
    }

    /**
     * AI 에게 줄 앱 목록: 이름 + 폰이 아는 정보(만든 곳, 기본 앱인지). 이름만 주니 "삼성 인터넷"에 AABrowser 를 골랐다(12-24).
     */
    fun described(ctx: Context): List<Pair<String, String>> {
        val pm = ctx.packageManager
        fun handler(uri: String, action: String = Intent.ACTION_VIEW) = runCatching { pm.resolveActivity(Intent(action, android.net.Uri.parse(uri)), 0)?.activityInfo?.packageName }.getOrNull()
        val roles = mapOf(handler("https://example.com") to "웹 브라우저·인터넷", handler("tel:1", Intent.ACTION_DIAL) to "전화", runCatching { android.provider.Telephony.Sms.getDefaultSmsPackage(ctx) }.getOrNull() to "문자")
        return installed(ctx).map { a -> a.pkg to a.label + note(a.pkg, roles[a.pkg]) }
    }

    /** " (삼성, 기본 웹 브라우저·인터넷)" 같은 덧붙임. 알 것이 없으면 빈 글 */
    fun note(pkg: String, role: String?): String {
        val maker = when { pkg.startsWith("com.sec.") || pkg.startsWith("com.samsung.") -> "삼성"; pkg.startsWith("com.google.") -> "구글"; else -> null }
        return listOfNotNull(maker, role?.let { "기본 $it" }).takeIf { it.isNotEmpty() }?.joinToString(", ", " (", ")").orEmpty()
    }

    /** 말에 앱 이름(별칭 포함)이 들어 있는지 */
    fun mentioned(ctx: Context, said: String): Boolean = norm(said).let { t -> ALIAS.keys.any { it.length >= 2 && it in t } || installed(ctx).any { a -> norm(a.label).let { it.length >= 2 && it in t } } }

    fun norm(s: String) = s.lowercase().replace(" ", "").replace("앱", "")

    fun resolve(ctx: Context, name: String): Pair<String, String>? = pick(installed(ctx), name)?.let { it.pkg to it.label }


    /** 별칭 후보 → 말한 그대로 순으로, 패키지 일치 → 이름 일치 → 이름 앞부분 → 이름 포함 → 패키지 포함. */
    fun pick(apps: List<AppInfo>, name: String): AppInfo? {
        val q = norm(name)
        if (q.isEmpty()) return null
        // 정확한 패키지·이름·앞부분, 이름 안에 든 것은 하나뿐일 때만. 패키지 이름에 글자가 '들어 있기만' 한 앱은 고르지 않는다
        // ('chrome' 이 비활성인 폰에서 com.google.android.apps.chromecast.app = Google Home 을 열던 것, 12-21). 없으면 null → 다시 설계
        for (c in (ALIAS[q].orEmpty() + q).map(::norm).distinct()) {
            (apps.firstOrNull { it.pkg.lowercase() == c }
                ?: apps.firstOrNull { norm(it.label) == c }
                ?: apps.firstOrNull { norm(it.label).startsWith(c) }
                ?: apps.filter { c.length >= 2 && norm(it.label).contains(c) }.singleOrNull())?.let { return it }
        }
        return null
    }
}
