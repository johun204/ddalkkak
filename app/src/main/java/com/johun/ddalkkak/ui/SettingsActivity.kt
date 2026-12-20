package com.johun.ddalkkak.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import com.johun.ddalkkak.service.Pattern
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.mlkit.genai.common.FeatureStatus
import com.johun.ddalkkak.App
import com.johun.ddalkkak.Header
import com.johun.ddalkkak.Prefs
import com.johun.ddalkkak.Profile
import com.johun.ddalkkak.Updater
import com.johun.ddalkkak.engine.RemoteApiEngine
import com.johun.ddalkkak.service.AppResolver
import com.johun.ddalkkak.service.FstAccessibilityService
import kotlinx.coroutines.launch

class SettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme(colorScheme = fstColors()) { Surface(Modifier.fillMaxSize()) { SettingsRoot(App.get(this)) { finish() } } } }
    }
}

private enum class Page(val title: String) { HOME("설정"), SERVER("내 AI 서버"), BLOCKED("손대지 않을 앱"), CONFIRM("확인받을 앱"), KEYWORDS("항상 확인할 낱말") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsRoot(app: App, close: () -> Unit) {
    var page by remember { mutableStateOf(Page.HOME) }
    BackHandler(page != Page.HOME) { page = Page.HOME }
    Scaffold(topBar = {
        TopAppBar(title = { Text(page.title) }, navigationIcon = {
            IconButton(onClick = { if (page == Page.HOME) close() else page = Page.HOME }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "뒤로") }
        })
    }) { pad ->
        Box(Modifier.padding(pad).fillMaxSize().padding(horizontal = 16.dp)) {
            when (page) {
                Page.HOME -> Home(app) { page = it }
                Page.SERVER -> Server(app) { page = Page.HOME }
                Page.BLOCKED -> Apps(app, blocked = true)
                Page.CONFIRM -> Apps(app, blocked = false)
                Page.KEYWORDS -> Keywords(app)
            }
        }
    }
}

/** 한 화면: 준비(권한·AI) → AI 고르기 → 동작 → 안전. 지금 값이 바로 보이게. */
@Composable
private fun Home(app: App, open: (Page) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(1500); tick++ } }
    val a11y by FstAccessibilityService.connected.collectAsState()
    val mic = remember(tick) { ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
    val battery = remember(tick) { ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName) }
    var mode by remember { mutableStateOf(app.prefs.aiMode) }
    var nano by remember { mutableStateOf<Int?>(null) }
    var progress by remember { mutableStateOf("") }
    LaunchedEffect(mode, tick / 4) { nano = app.nano.status() }
    val server = remember(mode, tick / 4) { app.prefs.server() }
    var speed by remember { mutableIntStateOf(app.prefs.actionSpeed) }
    var unlock by remember { mutableStateOf(app.prefs.unlockEnabled) }

    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Section("준비")
        Check("화면 조작 허용(접근성)", a11y, "켜기") { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        if (!a11y) Text("스위치가 회색이면: 앱 정보 → 오른쪽 위 ⋮ → '제한된 설정 허용' 뒤 다시 켜기", fontSize = 12.sp,
            modifier = Modifier.clickable { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))) }.padding(start = 30.dp))
        Check("마이크", mic, "허용") { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))) }
        Check("배터리 절전 예외(꺼지지 않게)", battery, "열기") { ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))) }

        Section("AI")
        Choice(mode == Prefs.MODE_GEMINI, "폰 기본 Gemini", "설정할 것 없음 · 무료 · 말 하나에 0.4초 안팎") { mode = Prefs.MODE_GEMINI; app.prefs.aiMode = mode }
        if (mode == Prefs.MODE_GEMINI) when (nano) {
            null -> {}
            FeatureStatus.AVAILABLE -> Text("✅ 이 폰에서 쓸 수 있어요", fontSize = 13.sp, modifier = Modifier.padding(start = 12.dp))
            FeatureStatus.DOWNLOADABLE, FeatureStatus.DOWNLOADING -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp)) {
                Button(onClick = { scope.launch {
                    progress = "내려받는 중…"
                    progress = runCatching { app.nano.download { progress = "내려받는 중 ${(it * 100).toInt()}%" }; "준비됨" }.getOrElse { "실패: ${it.message}" }
                    nano = app.nano.status()
                } }) { Text("Gemini 내려받기") }
                Text("  $progress", fontSize = 12.sp)
            }
            else -> Text("⚠ 이 폰은 Gemini Nano 를 지원하지 않아요", color = MaterialTheme.colorScheme.error, fontSize = 13.sp, modifier = Modifier.padding(start = 12.dp))
        }
        Choice(mode == Prefs.MODE_SERVER, "내 AI 서버", server?.let { "${Uri.parse(it.baseUrl).host ?: it.baseUrl} · ${it.model.ifBlank { "모델 고르기 필요" }}" } ?: "OpenAI 호환 서버 주소 필요") {
            mode = Prefs.MODE_SERVER; app.prefs.aiMode = mode
        }
        if (mode == Prefs.MODE_SERVER) TextButton(onClick = { open(Page.SERVER) }, Modifier.padding(start = 4.dp)) { Text(if (server == null) "서버 넣기 ›" else "서버 바꾸기·연결 확인 ›") }

        Section("동작")
        Text("동작 속도", fontWeight = FontWeight.Bold)
        Row { listOf("신중", "보통", "빠름").forEachIndexed { i, label -> FilterChip(speed == i, { speed = i; app.prefs.actionSpeed = i }, { Text(label) }, Modifier.padding(end = 8.dp)) } }
        Text("누를 곳을 ${listOf("0.6초", "0.3초", "바로")[speed]} 보여 준 뒤 눌러요. 그 사이 화면을 만지면 멈춰요.", fontSize = 12.sp)
        Row(verticalAlignment = Alignment.CenterVertically) { Switch(unlock, { unlock = it; app.prefs.unlockEnabled = it }); Text(" 잠겨 있어도 작업(잠금 풀기)", fontWeight = FontWeight.Bold) }
        if (unlock) UnlockCode(app)
        Nav("측면 버튼으로 부르기", "디지털 어시스턴트 앱을 딸깍으로 고르면 측면 버튼 길게로 바로 들어요") {
            runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }
        }

        Section("안전")
        Text("보내기·결제·삭제처럼 되돌리기 어려운 건 누르기 전에 물어봐요.", fontSize = 12.sp)
        Nav("손대지 않을 앱", "${app.prefs.blockedApps.size}개 · 열거나 누르지 않아요") { open(Page.BLOCKED) }
        Nav("확인받을 앱", "${app.prefs.confirmApps.size}개 · 누를 때마다 물어봐요") { open(Page.CONFIRM) }
        Nav("항상 확인할 낱말", "${app.prefs.keywords.size}개 · 이 글자의 버튼은 늘 물어봐요") { open(Page.KEYWORDS) }
        TextButton(onClick = { app.store.clear() }, Modifier.padding(top = 8.dp)) { Text("기록 모두 지우기") }

        Section("정보")
        VersionRow()
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun Section(t: String) = Text(t, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(top = 16.dp))

@Composable
private fun Check(title: String, ok: Boolean, action: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(if (ok) "✅" else "⬜", fontSize = 18.sp)
        Text(title, Modifier.weight(1f).padding(horizontal = 10.dp))
        if (!ok) FilledTonalButton(onClick = onClick) { Text(action) }
    }
}

@Composable
private fun Choice(selected: Boolean, title: String, sub: String, onClick: () -> Unit) {
    OutlinedCard(onClick = onClick, Modifier.fillMaxWidth(),
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected, onClick)
            Column { Text(title, fontWeight = FontWeight.Bold); Text(sub, fontSize = 12.sp) }
        }
    }
}

@Composable
private fun Nav(title: String, sub: String, onClick: () -> Unit) {
    ListItem(headlineContent = { Text(title) }, supportingContent = { Text(sub, fontSize = 12.sp, maxLines = 2) },
        trailingContent = { Text("›", fontSize = 20.sp) }, modifier = Modifier.clickable(onClick = onClick))
}

/** 서버: ① 주소 ② 키 ③ 모델(불러오기) · 연결 확인. 헤더·이미지는 고급에. */
@Composable
private fun Server(app: App, done: () -> Unit) {
    val scope = rememberCoroutineScope()
    var p by remember { mutableStateOf(app.prefs.server() ?: Profile()) }
    var models by remember { mutableStateOf<List<String>>(emptyList()) }
    var note by remember { mutableStateOf("") }
    var test by remember { mutableStateOf("") }
    var pick by remember { mutableStateOf(false) }
    var adv by remember { mutableStateOf(p.headers.isNotEmpty()) }
    val fetch = {
        note = "모델 목록 받는 중…"
        scope.launch {
            runCatching { RemoteApiEngine.listModels(p) }
                .onSuccess { models = it; note = if (it.isEmpty()) "모델이 없어요" else "${it.size}개"; if (p.model.isBlank() && it.isNotEmpty()) p = p.copy(model = it.first()) }
                .onFailure { models = emptyList(); note = "받지 못함: ${it.message?.take(80)}" }
        }
    }
    LaunchedEffect(Unit) { if (p.baseUrl.isNotBlank()) fetch() }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("① 서버 주소", fontWeight = FontWeight.Bold)
        OutlinedTextField(p.baseUrl, { p = p.copy(baseUrl = it.trim()) }, Modifier.fillMaxWidth(), placeholder = { Text("https://내서버/v1") }, singleLine = true)
        if (RemoteApiEngine.insecureHttp(p.baseUrl)) Text("⚠ 공개 주소에 암호화 없는 http 예요. 키가 있으면 보내지 않으니 https 로 바꿔 주세요(집·사설·Tailscale 주소는 http 그대로 돼요).",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
        Text("② API 키 (없으면 비워 두세요)", fontWeight = FontWeight.Bold)
        OutlinedTextField(p.apiKey, { p = p.copy(apiKey = it.trim()) }, Modifier.fillMaxWidth(), singleLine = true, visualTransformation = PasswordVisualTransformation())
        Text("③ 모델", fontWeight = FontWeight.Bold)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                OutlinedButton(onClick = { pick = true }, enabled = models.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                    Text(p.model.ifBlank { if (models.isEmpty()) "주소를 넣고 '불러오기'" else "모델 고르기" }, maxLines = 1)
                }
                DropdownMenu(pick, { pick = false }) { models.forEach { m -> DropdownMenuItem(text = { Text(m) }, onClick = { p = p.copy(model = m); pick = false }) } }
            }
            TextButton(onClick = { fetch() }, enabled = p.baseUrl.isNotBlank()) { Text("불러오기") }
        }
        if (note.isNotBlank()) Text(note, fontSize = 12.sp)
        TextButton(onClick = { adv = !adv }) { Text(if (adv) "고급 접기 ▴" else "고급(헤더·이미지) ▾") }
        if (adv) {
            p.headers.forEachIndexed { i, h ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(h.name, { v -> p = p.copy(headers = p.headers.toMutableList().also { it[i] = h.copy(name = v) }) }, Modifier.weight(1f), label = { Text("헤더 이름") }, singleLine = true)
                    OutlinedTextField(h.value, { v -> p = p.copy(headers = p.headers.toMutableList().also { it[i] = h.copy(value = v) }) }, Modifier.weight(1f).padding(start = 4.dp),
                        label = { Text("값") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                    IconButton(onClick = { p = p.copy(headers = p.headers.filterIndexed { k, _ -> k != i }) }) { Icon(Icons.Default.Delete, "헤더 삭제") }
                }
            }
            TextButton(onClick = { p = p.copy(headers = p.headers + Header("", "")) }) { Text("+ 헤더 추가") }
            Row(verticalAlignment = Alignment.CenterVertically) { Switch(p.vision, { p = p.copy(vision = it) }); Text(" 글자가 적은 화면은 이미지도 보내기", fontSize = 13.sp) }
        }
        Row {
            FilledTonalButton(onClick = { test = "연결 확인 중…"; scope.launch { test = RemoteApiEngine.test(p) } }, enabled = p.baseUrl.isNotBlank()) { Text("연결 확인") }
            Spacer(Modifier.width(8.dp))
            Button(onClick = { app.prefs.setServer(p); app.prefs.aiMode = Prefs.MODE_SERVER; done() }, enabled = p.baseUrl.isNotBlank() && p.model.isNotBlank()) { Text("저장") }
        }
        if (test.isNotBlank()) Text(test, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
    }
}

@Composable
private fun Apps(app: App, blocked: Boolean) {
    val ctx = LocalContext.current
    val all = remember { AppResolver.installed(ctx) }
    var q by remember { mutableStateOf("") }
    var set by remember { mutableStateOf(if (blocked) app.prefs.blockedApps else app.prefs.confirmApps) }
    Column {
        Text(if (blocked) "AI 가 열거나 조작하지 못하게 막아요(은행 앱 등)." else "이 앱에서 누르기·입력할 때마다 확인을 받아요.", fontSize = 12.sp)
        OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), placeholder = { Text("앱 검색") })
        LazyColumn {
            items(all.filter { q.isBlank() || it.label.contains(q, true) }, key = { it.pkg }) { a ->
                Row(Modifier.fillMaxWidth().clickable {
                    set = if (a.pkg in set) set - a.pkg else set + a.pkg
                    if (blocked) app.prefs.blockedApps = set else app.prefs.confirmApps = set
                }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(a.pkg in set, null)
                    Text(a.label)
                }
            }
        }
    }
}

@Composable
private fun Keywords(app: App) {
    var text by remember { mutableStateOf(app.prefs.keywords.joinToString("\n")) }
    Column {
        Text("승인받을 동작인지는 AI 가 판단해요. 그와 상관없이 늘 물어볼 버튼 글자를 한 줄에 하나씩 적으세요.", fontSize = 13.sp)
        OutlinedTextField(text, { text = it; app.prefs.keywords = it.lines() }, Modifier.fillMaxWidth().height(320.dp))
    }
}

/** 잠금 풀기 코드: PIN·비밀번호 또는 패턴(두 번 그려 맞으면 저장). 이 폰 안에만 암호화해 둔다. */
@Composable
private fun UnlockCode(app: App) {
    val saved = remember { app.prefs.unlockCode }
    var pattern by remember { mutableStateOf(saved.startsWith("P:")) }
    var code by remember { mutableStateOf("") }
    var first by remember { mutableStateOf<List<Int>?>(null) }
    var msg by remember { mutableStateOf(if (saved.isEmpty()) "" else if (saved.startsWith("P:")) "패턴 저장돼 있음" else "PIN·비밀번호 저장돼 있음") }
    Text("화면이 잠기면 켜고 이걸로 풀어요. 이 폰 안에만 암호화해 두고 AI·서버·기록에는 보내지 않아요.", fontSize = 12.sp)
    // Android 14+: 화면을 켜려면 '화면 켜기' 특별 접근을 사용자가 허용해야 한다(안 하면 꺼진 잠금 화면을 깨우지 못함, 폴드8 실측)
    val ctx = LocalContext.current
    val screenOn = remember { runCatching {
        ctx.getSystemService(android.app.AppOpsManager::class.java).unsafeCheckOpNoThrow("android:turn_screen_on", android.os.Process.myUid(), ctx.packageName) == android.app.AppOpsManager.MODE_ALLOWED
    }.getOrDefault(true) }
    if (!screenOn) {
        Text("⚠ '화면 켜기'를 허용해야 꺼진 잠금 화면을 켜서 풀 수 있어요", fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
        TextButton(onClick = {
            runCatching { ctx.startActivity(Intent("android.settings.TURN_SCREEN_ON_SETTINGS", Uri.parse("package:${ctx.packageName}"))) }
                .recoverCatching { ctx.startActivity(Intent("android.settings.TURN_SCREEN_ON_SETTINGS")) }
        }, contentPadding = PaddingValues(0.dp)) { Text("화면 켜기 허용하기 ›") }
    }
    Row { listOf("PIN·비밀번호", "패턴").forEachIndexed { i, l -> FilterChip(pattern == (i == 1), { pattern = i == 1; first = null }, { Text(l) }, Modifier.padding(end = 8.dp)) } }
    if (msg.isNotEmpty()) Text(msg, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
    if (!pattern) OutlinedTextField(code, { code = it; if (it.isNotEmpty()) { app.prefs.unlockCode = it; msg = "PIN·비밀번호 저장됨" } },
        label = { Text("잠금 PIN 또는 비밀번호") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
    else {
        Text(if (first == null) "잠금 패턴을 그려 주세요(점 4개 이상)" else "확인을 위해 한 번 더 그려 주세요", fontSize = 13.sp, fontWeight = FontWeight.Bold)
        PatternPad { cells ->
            when {
                cells.size < 4 -> msg = "점을 4개 이상 이어 주세요"
                first == null -> { first = cells; msg = "" }
                first == cells -> { app.prefs.unlockCode = Pattern.encode(cells); first = null; msg = "패턴 저장됨" }
                else -> { first = null; msg = "두 패턴이 달라요. 처음부터 다시 그려 주세요" }
            }
        }
    }
}

/** 3×3 패턴 칸. 그리는 동안 선을 보여 주고, 손을 떼면 점 순서를 넘긴다(그린 모양은 바로 지운다). */
@Composable
private fun PatternPad(onDone: (List<Int>) -> Unit) {
    var cells by remember { mutableStateOf(listOf<Int>()) }
    var finger by remember { mutableStateOf<Offset?>(null) }
    val color = MaterialTheme.colorScheme.primary
    val dot = MaterialTheme.colorScheme.outline
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(240.dp).pointerInput(Unit) {
            fun cellAt(o: Offset): Int? {
                val step = size.width / 3f
                val c = (o.x / step).toInt(); val r = (o.y / step).toInt()
                if (c !in 0..2 || r !in 0..2) return null
                val cx = step * (c + .5f); val cy = step * (r + .5f)
                return if ((o - Offset(cx, cy)).getDistance() < step * .38f) r * 3 + c + 1 else null
            }
            detectDragGestures(
                onDragStart = { o -> finger = o; cells = cellAt(o)?.let { listOf(it) } ?: emptyList() },
                onDrag = { ch, _ -> finger = ch.position; cellAt(ch.position)?.let { cells = Pattern.add(cells, it) } },
                onDragEnd = { onDone(cells); cells = emptyList(); finger = null },
                onDragCancel = { cells = emptyList(); finger = null })
        }) {
            val step = size.width / 3f
            fun center(c: Int) = Offset(step * ((c - 1) % 3 + .5f), step * ((c - 1) / 3 + .5f))
            cells.zipWithNext().forEach { (a, b) -> drawLine(color, center(a), center(b), strokeWidth = 10f, cap = StrokeCap.Round) }
            if (cells.isNotEmpty()) finger?.let { drawLine(color.copy(alpha = .5f), center(cells.last()), it, strokeWidth = 10f, cap = StrokeCap.Round) }
            for (c in 1..9) drawCircle(if (c in cells) color else dot, radius = if (c in cells) 22f else 12f, center = center(c))
        }
    }
}

/** 버전과 업데이트: 최신 릴리스가 더 새 버전이면 '업데이트'로 받아 바로 설치 */
@Composable
private fun VersionRow() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val mine = remember { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName.orEmpty() }
    var latest by remember { mutableStateOf<Updater.Release?>(null) }
    var state by remember { mutableStateOf("최신 버전 확인 중…") }
    LaunchedEffect(Unit) {
        latest = Updater.latest()
        state = when {
            latest == null -> "최신 버전을 확인하지 못했어요"
            Updater.newer(latest!!.version, mine) -> "새 버전 ${latest!!.version} 이 있어요"
            else -> "최신 버전이에요"
        }
    }
    Text("버전 $mine", fontWeight = FontWeight.Bold)
    val installed by Updater.installState.collectAsState()
    Text(installed ?: state, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val l = latest
    if (l != null && Updater.newer(l.version, mine)) Button(onClick = {
        // 이 앱이 설치를 할 수 있게 허용돼 있어야 한다(처음 한 번)
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")))
            state = "'이 출처 허용'을 켜고 돌아와 다시 눌러 주세요"; return@Button
        }
        scope.launch {
            state = "내려받는 중…"
            Updater.installState.value = null
            runCatching { Updater.download(ctx, l) { p -> state = "내려받는 중 $p%" } }
                .onSuccess { state = "설치 창을 띄워요"; runCatching { Updater.install(ctx, it) }.onFailure { e -> state = "설치하지 못했어요: ${e.message}" } }
                .onFailure { state = "내려받지 못했어요: ${it.message}" }
        }
    }, modifier = Modifier.padding(top = 6.dp)) { Text("업데이트 (${l.version})") }
}
