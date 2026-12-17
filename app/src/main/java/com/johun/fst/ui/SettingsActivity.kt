package com.johun.fst.ui

import android.Manifest
import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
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
import androidx.work.WorkInfo
import com.johun.fst.App
import com.johun.fst.Header
import com.johun.fst.Profile
import com.johun.fst.engine.Bench
import com.johun.fst.engine.EngineChoice
import com.johun.fst.engine.EngineRouter
import com.johun.fst.engine.ModelCatalog
import com.johun.fst.engine.ModelEntry
import com.johun.fst.engine.NanoGate
import com.johun.fst.engine.RemoteApiEngine
import com.johun.fst.engine.Role
import com.johun.fst.service.AppResolver
import com.johun.fst.service.FstAccessibilityService
import com.johun.fst.service.NotifListener
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference

class SettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NanoGate.activity = WeakReference(this)
        setContent { MaterialTheme(colorScheme = fstColors()) { Surface(Modifier.fillMaxSize()) { SettingsRoot(App.get(this)) { finish() } } } }
    }

    override fun onResume() {
        super.onResume()
        if (NanoGate.wantPip) {
            NanoGate.wantPip = false
            runCatching { enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(4, 3)).build()) }
        }
    }
}

private enum class Page(val title: String) {
    HOME("설정"), PROFILES("AI 제공자 프로필"), ENGINES("화면 인식 엔진"), BENCH("엔진 시험"), GATE("Gemini Nano 관문 시험"),
    APPS("앱 목록"), KEYWORDS("민감 키워드"), GENERAL("동작·기록"), MEMORY("기억 관리"), PERMS("권한 점검표")
}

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
                Page.HOME -> LazyColumn { items(Page.entries.drop(1)) { p -> ListItem(headlineContent = { Text(p.title) }, modifier = Modifier.clickable { page = p }); HorizontalDivider() } }
                Page.PROFILES -> Profiles(app)
                Page.ENGINES -> Engines(app)
                Page.BENCH -> BenchPage(app)
                Page.GATE -> Gate(app)
                Page.APPS -> Apps(app)
                Page.KEYWORDS -> Keywords(app)
                Page.GENERAL -> General(app)
                Page.MEMORY -> MemoryPage(app)
                Page.PERMS -> Perms(app)
            }
        }
    }
}

@Composable
private fun Profiles(app: App) {
    var list by remember { mutableStateOf(app.prefs.profiles) }
    var mainId by remember { mutableStateOf(app.prefs.mainProfile()?.id) }
    var screenId by remember { mutableStateOf(app.prefs.screenProfile()?.id) }
    var edit by remember { mutableStateOf<Profile?>(null) }
    var test by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    LazyColumn {
        item { Text("OpenAI 호환 주소(예: http://맥미니:8000/v1). 메인용·화면용 모델을 따로 고를 수 있어요.", fontSize = 13.sp) }
        items(list, key = { it.id }) { p ->
            Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text("${p.name} · ${p.model}${if (p.vision) " · 이미지" else ""}", fontWeight = FontWeight.Bold)
                    Text(p.baseUrl, fontSize = 12.sp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(mainId == p.id, { mainId = p.id; app.prefs.mainProfileId = p.id }); Text("메인", fontSize = 13.sp)
                        RadioButton(screenId == p.id, { screenId = p.id; app.prefs.screenProfileId = p.id }); Text("화면", fontSize = 13.sp)
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { edit = p }) { Text("편집") }
                        TextButton(onClick = { test = "${p.name} 테스트 중…"; scope.launch { test = "${p.name}\n" + RemoteApiEngine.test(p) } }) { Text("연결 테스트") }
                        IconButton(onClick = { list = list - p; app.prefs.profiles = list }) { Icon(Icons.Default.Delete, "삭제") }
                    }
                }
            }
        }
        item {
            Button(onClick = { edit = Profile() }) { Text("프로필 추가") }
            if (test.isNotBlank()) Text(test, Modifier.padding(top = 12.dp), fontFamily = FontFamily.Monospace, fontSize = 13.sp)
        }
    }
    edit?.let { p0 ->
        var p by remember(p0.id) { mutableStateOf(p0) }
        var models by remember(p0.id) { mutableStateOf<List<String>>(emptyList()) }
        var modelNote by remember(p0.id) { mutableStateOf("") }
        var pick by remember { mutableStateOf(false) }
        var dialogTest by remember(p0.id) { mutableStateOf("") }
        val fetch = {
            modelNote = "모델 목록 받는 중…"
            scope.launch {
                runCatching { RemoteApiEngine.listModels(p) }
                    .onSuccess { models = it; modelNote = if (it.isEmpty()) "모델이 없어요" else "${it.size}개"; if (p.model.isBlank() && it.isNotEmpty()) p = p.copy(model = it.first()) }
                    .onFailure { models = emptyList(); modelNote = "받지 못함: ${it.message?.take(80)}" }
            }
        }
        LaunchedEffect(p0.id) { if (p.baseUrl.isNotBlank()) fetch() }
        AlertDialog(onDismissRequest = { edit = null }, confirmButton = {
            TextButton(onClick = { list = list.filter { it.id != p.id } + p; app.prefs.profiles = list; edit = null }) { Text("저장") }
        }, dismissButton = { TextButton(onClick = { edit = null }) { Text("취소") } }, title = { Text("프로필") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(p.name, { p = p.copy(name = it) }, label = { Text("이름") })
                OutlinedTextField(p.baseUrl, { p = p.copy(baseUrl = it.trim()) }, label = { Text("주소 (…/v1)") })
                OutlinedTextField(p.apiKey, { p = p.copy(apiKey = it.trim()) }, label = { Text("API 키") }, visualTransformation = PasswordVisualTransformation())
                Text("커스텀 헤더", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
                p.headers.forEachIndexed { i, h ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(h.name, { v -> p = p.copy(headers = p.headers.toMutableList().also { it[i] = h.copy(name = v) }) }, Modifier.weight(1f), label = { Text("이름") }, singleLine = true)
                        OutlinedTextField(h.value, { v -> p = p.copy(headers = p.headers.toMutableList().also { it[i] = h.copy(value = v) }) }, Modifier.weight(1f).padding(start = 4.dp),
                            label = { Text("값") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                        IconButton(onClick = { p = p.copy(headers = p.headers.filterIndexed { k, _ -> k != i }) }) { Icon(Icons.Default.Delete, "헤더 삭제") }
                    }
                }
                TextButton(onClick = { p = p.copy(headers = p.headers + Header("", "")) }) { Text("+ 헤더 추가") }
                Text("모델", fontWeight = FontWeight.Bold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        OutlinedButton(onClick = { pick = true }, enabled = models.isNotEmpty(), modifier = Modifier.fillMaxWidth()) { Text(p.model.ifBlank { "모델 고르기" }, maxLines = 1) }
                        DropdownMenu(pick, { pick = false }) {
                            models.forEach { m -> DropdownMenuItem(text = { Text(m) }, onClick = { p = p.copy(model = m); pick = false }) }
                        }
                    }
                    TextButton(onClick = { fetch() }) { Text("목록 받기") }
                }
                if (modelNote.isNotBlank()) Text(modelNote, fontSize = 12.sp)
                Row(verticalAlignment = Alignment.CenterVertically) { Switch(p.vision, { p = p.copy(vision = it) }); Text(" 이미지 지원") }
                TextButton(onClick = { dialogTest = "테스트 중…"; scope.launch { dialogTest = RemoteApiEngine.test(p) } }) { Text("연결 테스트") }
                if (dialogTest.isNotBlank()) Text(dialogTest, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            }
        })
    }
}

@Composable
private fun Engines(app: App) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var nano by remember { mutableStateOf("확인 중…") }
    var nanoImage by remember { mutableStateOf(ctx.getSharedPreferences("fst", 0).getBoolean("nanoImage", false)) }
    var wifi by remember { mutableStateOf(app.prefs.wifiOnlyDownloads) }
    LaunchedEffect(Unit) { nano = EngineRouter.statusText(app.nano.status()) }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Text("역할별 엔진", fontWeight = FontWeight.Bold)
        Role.entries.forEach { role ->
            var choice by remember { mutableStateOf(app.prefs.engineChoice(role)) }
            var open by remember { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(role.label, Modifier.weight(1f))
                Box {
                    OutlinedButton(onClick = { open = true }) { Text(choice.label) }
                    DropdownMenu(open, { open = false }) {
                        EngineChoice.entries.forEach { c -> DropdownMenuItem(text = { Text(c.label) }, onClick = { choice = c; app.prefs.setEngineChoice(role, c); open = false }) }
                    }
                }
            }
        }
        Text("자동: 원격 → 요소 목록이 충분하면 Gemini Nano(글, FST 창이 보일 때만). 폰 안 모델은 느려서(폴드8 실측 단계당 15~22초) 자동에서 빠지고 직접 고를 때만 써요. 발열이 심하면 폰 안 엔진을 끄고, 배터리 15% 미만이면 폰 안 모델을 건너뛰어요. 한 단계 15초 제한, 실패한 엔진은 30초 쉬어요.", fontSize = 12.sp)
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        Text("Gemini Nano (AICore 관리)", fontWeight = FontWeight.Bold)
        Text(nano)
        Row {
            TextButton(onClick = { scope.launch { nano = runCatching { app.nano.prepare { nano = "내려받는 중 ${(it * 100).toInt()}%" }; "준비됨" }.getOrElse { "실패: ${it.message}" } } }) { Text("내려받기·준비") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(nanoImage, { nanoImage = it; ctx.getSharedPreferences("fst", 0).edit().putBoolean("nanoImage", it).apply() })
            Text(" Nano 이미지 입력(실험)")
        }
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        Text("폰 안 모델", fontWeight = FontWeight.Bold)
        Row(verticalAlignment = Alignment.CenterVertically) { Switch(wifi, { wifi = it; app.prefs.wifiOnlyDownloads = it }); Text(" 와이파이에서만 내려받기") }
        ModelCatalog.all.forEach { ModelRow(app, it, wifi) }
    }
}

@Composable
private fun ModelRow(app: App, m: ModelEntry, wifi: Boolean) {
    val ctx = LocalContext.current
    val infos by ModelCatalog.workInfo(ctx, m).collectAsState(initial = emptyList())
    val w = infos.firstOrNull()
    var tick by remember { mutableIntStateOf(0) }
    val installed = remember(tick, w?.state) { ModelCatalog.installed(ctx, m) }
    Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text(m.name, fontWeight = FontWeight.Bold)
            Text("용도: ${m.use}", fontSize = 12.sp)
            Text("라이선스: ${m.license}${if (m.nonCommercial) " (비상업 전용)" else ""} · 용량 ${"%.2f".format(m.totalBytes / 1e9)}GB · SHA-256 확인", fontSize = 12.sp)
            Text("좌표 형식: 0~${m.coordScale} 상대 좌표(모델 카드 cookbook 기준)", fontSize = 12.sp)
            val state = when {
                installed -> "설치됨"
                w?.state == WorkInfo.State.RUNNING -> "내려받는 중 ${((w.progress.getFloat("p", 0f)) * 100).toInt()}%" + if (w.progress.getBoolean("verify", false)) " · 확인 중" else ""
                w?.state == WorkInfo.State.ENQUEUED -> "대기 중(${if (wifi) "와이파이 연결" else "네트워크"} 기다림, 30초마다 다시 시도)"
                w?.state == WorkInfo.State.FAILED -> "실패: ${w.outputData.getString("error") ?: ""}"
                ModelCatalog.partialBytes(ctx, m) > 0 -> "일부 받음 ${"%.0f".format(ModelCatalog.partialBytes(ctx, m) / 1e6)}MB (이어받기 가능)"
                else -> "설치 안 됨"
            }
            Text(state, fontSize = 13.sp)
            Row {
                if (!installed && w?.state != WorkInfo.State.RUNNING && w?.state != WorkInfo.State.ENQUEUED)
                    TextButton(onClick = { ModelCatalog.download(ctx, m, wifi) }) { Text("내려받기") }
                if (w?.state == WorkInfo.State.RUNNING || w?.state == WorkInfo.State.ENQUEUED) TextButton(onClick = { ModelCatalog.cancel(ctx, m) }) { Text("멈추기") }
                TextButton(onClick = { app.localVlm.release(); ModelCatalog.cancel(ctx, m); ModelCatalog.delete(ctx, m); tick++ }) { Text("삭제") }
            }
        }
    }
}

@Composable
private fun BenchPage(app: App) {
    val scope = rememberCoroutineScope()
    var progress by remember { mutableStateOf("") }
    var result by remember { mutableStateOf(app.prefs.benchResult) }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Text("앱에 넣은 화면 5장(설정, 카카오톡 대화, 웹 검색 결과, 목록 스크롤, 접근성 트리 빈약 화면)으로 엔진마다 정답률과 걸린 시간을 잽니다. 이 결과를 보고 '자동' 대신 역할별 엔진을 정하세요.", fontSize = 13.sp)
        Bench.SCREENS.forEach { Text("· ${it.name}: ${it.goal}", fontSize = 12.sp) }
        Button(onClick = {
            scope.launch {
                val rows = Bench.run(app) { progress = it }
                result = rows.joinToString("\n") { r -> if (r.total == 0) "${r.engine}: ${r.note}" else "${r.engine}: ${r.correct}/${r.total} 정답 · 평균 ${r.avgMs}ms${if (r.note.isNotBlank()) " · ${r.note}" else ""}" }
                app.prefs.benchResult = result
                progress = ""
            }
        }, Modifier.padding(vertical = 8.dp)) { Text("엔진 시험 시작") }
        if (progress.isNotBlank()) Text("진행: $progress")
        Text(result, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
    }
}

@Composable
private fun Gate(app: App) {
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf("") }
    var log by remember { mutableStateOf("") }
    var result by remember { mutableStateOf(app.prefs.nanoGate) }
    LaunchedEffect(Unit) { info = NanoGate.info(app) }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Text(info, fontFamily = FontFamily.Monospace)
        Text("다른 앱이 앞에 있을 때 세 상태(① 포그라운드 서비스+오버레이만 ② PiP 창 ③ 접근성 서비스만)에서 Nano 를 불러 BACKGROUND_USE_BLOCKED 가 나는지 기록합니다. 시험 중 화면이 홈으로 바뀌었다가 돌아와요.", fontSize = 13.sp)
        Row {
            Button(onClick = { scope.launch {
                val r = NanoGate.background(app) { log = it }
                result = (result.lines().filterNot { it.startsWith("①") || it.startsWith("②") || it.startsWith("③") } + r.lines()).filter { it.isNotBlank() }.joinToString("\n")
                app.prefs.nanoGate = result; log = ""
            } }) { Text("백그라운드 시험") }
            Spacer(Modifier.width(8.dp))
            Button(onClick = { scope.launch {
                val r = NanoGate.koreanPick(app) { log = it }
                result = (result.lines().filterNot { it.startsWith("한국어") } + r).filter { it.isNotBlank() }.joinToString("\n")
                app.prefs.nanoGate = result; log = ""
            } }) { Text("한국어 10회") }
        }
        if (log.isNotBlank()) Text("진행: $log")
        Text(result, fontFamily = FontFamily.Monospace, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun Apps(app: App) {
    val ctx = LocalContext.current
    val all = remember { AppResolver.installed(ctx) }
    var tab by remember { mutableIntStateOf(0) }
    var q by remember { mutableStateOf("") }
    var blocked by remember { mutableStateOf(app.prefs.blockedApps) }
    var confirm by remember { mutableStateOf(app.prefs.confirmApps) }
    var notif by remember { mutableStateOf(app.prefs.notifExcludedApps) }
    val titles = listOf("손대지 않을 앱", "확인할 앱", "알림 제외 앱")
    Column {
        TabRow(tab) { titles.forEachIndexed { i, t -> Tab(tab == i, { tab = i }, text = { Text(t, fontSize = 13.sp) }) } }
        Text(listOf("AI 가 열거나 조작하지 못하게 막아요(은행 앱 등).", "이 앱에서 누르기·입력할 때마다 확인을 받아요.", "알림 읽기에서 빼요.")[tab], fontSize = 12.sp)
        OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), placeholder = { Text("앱 검색") })
        LazyColumn {
            items(all.filter { q.isBlank() || it.label.contains(q, true) }, key = { it.pkg }) { a ->
                val set = listOf(blocked, confirm, notif)[tab]
                Row(Modifier.fillMaxWidth().clickable {
                    val n = if (a.pkg in set) set - a.pkg else set + a.pkg
                    when (tab) { 0 -> { blocked = n; app.prefs.blockedApps = n }; 1 -> { confirm = n; app.prefs.confirmApps = n }; else -> { notif = n; app.prefs.notifExcludedApps = n } }
                }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(a.pkg in set, null)
                    Column { Text(a.label); Text(a.pkg, fontSize = 11.sp) }
                }
            }
        }
    }
}

@Composable
private fun Keywords(app: App) {
    var text by remember { mutableStateOf(app.prefs.keywords.joinToString("\n")) }
    Column {
        Text("버튼 글자에 이 낱말이 있으면 누르기 전에 확인을 받아요(한 줄에 하나).", fontSize = 13.sp)
        OutlinedTextField(text, { text = it; app.prefs.keywords = it.lines() }, Modifier.fillMaxWidth().height(400.dp))
        TextButton(onClick = { app.prefs.keywords = com.johun.fst.agent.Guardrails.DEFAULT_KEYWORDS; text = app.prefs.keywords.joinToString("\n") }) { Text("기본값으로") }
    }
}

@Composable
private fun General(app: App) {
    var delay by remember { mutableFloatStateOf(app.prefs.pointDelayMs.toFloat()) }
    var auto by remember { mutableStateOf(app.prefs.autoDelete) }
    var days by remember { mutableStateOf(app.prefs.autoDeleteDays.toString()) }
    Column {
        Text("누르기 전 가리키기: ${if (delay < 50) "끔" else "${delay.toInt()}ms"}", fontWeight = FontWeight.Bold)
        Text("누를 위치를 표시하고 이 시간 뒤 터치해요. 그 사이 화면을 만지거나 '멈춰'라고 하면 멈춰요.", fontSize = 12.sp)
        Slider(delay, { delay = (it / 100).toInt() * 100f; app.prefs.pointDelayMs = delay.toInt() }, valueRange = 0f..2000f)
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) { Switch(auto, { auto = it; app.prefs.autoDelete = it }); Text(" 세션 자동 삭제(조작 기록·스크린샷 포함)") }
        OutlinedTextField(days, { days = it.filter(Char::isDigit); days.toIntOrNull()?.let { d -> app.prefs.autoDeleteDays = d.coerceAtLeast(1) } }, label = { Text("보관 일수") }, enabled = auto)
    }
}

@Composable
private fun MemoryPage(app: App) {
    var items by remember { mutableStateOf(app.memory.all()) }
    LazyColumn {
        item { Text("장기 기억은 '기억해'라고 할 때만, 경로 기억은 성공한 조작에서 앱이 자동으로 저장해요. 합쳐서 약 2천 토큰까지. 비밀번호는 저장하지 않아요.", fontSize = 13.sp) }
        items(items, key = { it.id }) { m ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (m.kind == "fact") "기억 #${m.id}" else "경로 #${m.id} · ${m.app}", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text(m.text, fontSize = 14.sp)
                }
                IconButton(onClick = { app.memory.forget(m.id.toString()); items = app.memory.all() }) { Icon(Icons.Default.Delete, "삭제") }
            }
        }
        item { TextButton(onClick = { app.memory.clear(); items = emptyList() }) { Text("모두 지우기") } }
    }
}

@Composable
private fun Perms(app: App) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val a11y by FstAccessibilityService.connected.collectAsState()
    val notifOk = remember(tick) {
        Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners")?.contains(ComponentName(ctx, NotifListener::class.java).flattenToString()) == true
    }
    val mic = remember(tick) { ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
    val battery = remember(tick) { ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(1500); tick++ } }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        PermRow("접근성 서비스", a11y, "화면 읽기·제스처·스크린샷·오버레이") { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        if (!a11y && app.prefs.a11yWasOn) Text("⚠ 전에 켜져 있던 접근성이 꺼졌어요. 삼성은 앱 업데이트 뒤 접근성을 끄는 경우가 있어요.", color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
        PermRow("알림 접근", notifOk, "알림 읽기·답장") { ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        PermRow("마이크", mic, "음성 명령") { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))) }
        PermRow("배터리 최적화 예외", battery, "백그라운드에서 꺼지지 않게") {
            ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
        }
        PermRow("삼성 백그라운드 종료 방지", battery, "배터리 > 백그라운드 사용 제한 > '절전 예외 앱'에 FST 추가, '사용하지 않는 앱 절전' 끄기") {
            ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")))
        }
        Text("빠른 설정 타일: 알림창을 내려 연필(편집) 버튼에서 'FST' 타일을 추가하세요.", fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp))
    }
}

@Composable
private fun PermRow(title: String, ok: Boolean, desc: String, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (ok) "✅" else "⬜", fontSize = 20.sp)
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) { Text(title, fontWeight = FontWeight.Bold); Text(desc, fontSize = 12.sp) }
        if (!ok) TextButton(onClick = open) { Text("열기") }
    }
}
