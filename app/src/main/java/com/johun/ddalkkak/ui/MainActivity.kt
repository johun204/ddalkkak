package com.johun.ddalkkak.ui

import android.Manifest
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.johun.ddalkkak.App
import com.johun.ddalkkak.Entry
import com.johun.ddalkkak.Prefs
import com.johun.ddalkkak.R
import com.johun.ddalkkak.agent.Controller
import com.johun.ddalkkak.service.AgentService
import com.johun.ddalkkak.service.FstAccessibilityService
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 최근 기록과 큰 '말하기' 버튼. Gemini 방식이면 작업 중 작은 창(Gemini 는 FST 창이 보일 때만 동작). */
class MainActivity : ComponentActivity() {
    private val app get() = App.get(this)
    private var inPip by mutableStateOf(false)
    private val gemini get() = app.prefs.aiMode == Prefs.MODE_GEMINI

    private val pipActions = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                ACT_STOP -> app.controller.stopNow()
                ACT_OPEN -> startActivity(Intent(this@MainActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val need = listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
        registerReceiver(pipActions, IntentFilter().apply { addAction(ACT_STOP); addAction(ACT_OPEN) }, RECEIVER_NOT_EXPORTED)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { app.controller.pipRequest.collect { if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) stepAside() } }
                launch { app.controller.task.collect { setPictureInPictureParams(pipParams(it != null && gemini)) } }
            }
        }
        setContent {
            MaterialTheme(colorScheme = fstColors()) {
                Surface(Modifier.fillMaxSize()) { if (inPip) PipView(app.controller) else Home(app) }
            }
        }
    }

    private fun pipParams(auto: Boolean): PictureInPictureParams {
        val flags = PendingIntent.FLAG_IMMUTABLE
        val open = RemoteAction(Icon.createWithResource(this, R.drawable.ic_fst), "열기", "전체 화면",
            PendingIntent.getBroadcast(this, 10, Intent(ACT_OPEN).setPackage(packageName), flags))
        val stop = RemoteAction(Icon.createWithResource(this, R.drawable.ic_stop), "멈춤", "작업 멈춤",
            PendingIntent.getBroadcast(this, 11, Intent(ACT_STOP).setPackage(packageName), flags))
        return PictureInPictureParams.Builder().setAspectRatio(Rational(4, 3)).setActions(listOf(open, stop)).setAutoEnterEnabled(auto).build()
    }

    /** 조작할 화면이 보이게 비켜 준다: Gemini 면 작은 창(보여야 동작), 아니면 뒤로 숨는다. */
    private fun stepAside(pip: Boolean = gemini) {
        if (!pip || !runCatching { enterPictureInPictureMode(pipParams(true)) }.getOrDefault(false)) moveTaskToBack(true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        if (intent?.getBooleanExtra(EXTRA_PIP, false) == true && !isInPictureInPictureMode) {
            intent.removeExtra(EXTRA_PIP)
            stepAside(pip = true) // Gemini 가 동작하도록 띄운 창
            return
        }
        // 작업 중 FST 자신의 동작('뒤로' 등) 때문에 이 화면이 앞으로 나왔으면 바로 비켜 준다
        if (!isInPictureInPictureMode && (app.controller.task.value != null || app.controller.liveOn.value) && FstAccessibilityService.instance?.overlay?.ownActionRecent() == true) {
            stepAside()
            return
        }
        app.controller.uiForeground = !isInPictureInPictureMode
    }

    override fun onPause() {
        super.onPause()
        app.controller.uiForeground = false
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        app.controller.uiForeground = !isInPictureInPictureMode && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    }

    override fun onDestroy() {
        unregisterReceiver(pipActions)
        super.onDestroy()
    }

    companion object {
        const val ACT_STOP = "com.johun.ddalkkak.PIP_STOP"
        const val ACT_OPEN = "com.johun.ddalkkak.PIP_OPEN"
        /** 띄우자마자 작은 창으로(Gemini 가 동작하도록 FST 창을 보이게 할 때) */
        const val EXTRA_PIP = "pip"
    }
}

@Composable
fun fstColors(): ColorScheme {
    val ctx = LocalContext.current
    val dark = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    // 배경화면 색(보라 등)을 따르지 않고 고정 초록
    return if (dark) darkColorScheme(primary = Color(0xFF81C784), secondary = Color(0xFFAED581), tertiary = Color(0xFFFFB74D),
        background = Color(0xFF121412), surface = Color(0xFF121412), surfaceVariant = Color(0xFF2A2E2A), surfaceContainerLowest = Color(0xFF0D0F0D),
        surfaceContainerLow = Color(0xFF1A1C1A), surfaceContainer = Color(0xFF1E211E), surfaceContainerHigh = Color(0xFF252825), surfaceContainerHighest = Color(0xFF2E322E))
    else lightColorScheme(primary = Color(0xFF2E7D32), secondary = Color(0xFF558B2F), tertiary = Color(0xFFE65100),
        background = Color(0xFFF8F9F7), surface = Color(0xFFF8F9F7), surfaceVariant = Color(0xFFE4E8E3), surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFF2F4F1), surfaceContainer = Color(0xFFECEFEB), surfaceContainerHigh = Color(0xFFE6EAE5), surfaceContainerHighest = Color(0xFFE0E4DF))
}

private val Green = Color(0xFF2E7D32)
private val Glow = listOf(Color(0xFF43A047), Color(0xFF9CCC65), Color(0xFFFFD54F), Color(0xFF66BB6A))

/** 작은 창: 화면 조작 표시와 같은 초록색. 듣는 중이면 테두리 빛이 돈다. */
@Composable
fun PipView(c: Controller) {
    val t by c.task.collectAsState()
    val hearing by c.listening.collectAsState()
    val turn by rememberInfiniteTransition(label = "glow").animateFloat(0f, 1f, infiniteRepeatable(tween(2400, easing = LinearEasing)), label = "turn")
    val shape = RoundedCornerShape(14.dp)
    Box(Modifier.fillMaxSize().background(Color(0xFF0F1F14)).padding(3.dp)
        .border(if (hearing) 3.dp else 2.dp, if (hearing) rotatingSweep(turn) else Brush.linearGradient(listOf(Green, Green)), shape)
        .clip(shape).background(Color(0xE61B3A24)).padding(horizontal = 10.dp, vertical = 8.dp)) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(if (t != null) Color(0xFF9CCC65) else if (hearing) Color(0xFFE65100) else Color(0xFF9E9E9E)))
                Text("  딸깍", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                Spacer(Modifier.weight(1f))
                t?.let { Text("${it.step}단계", color = Color(0xFFC8E6C9), fontSize = 11.sp, fontWeight = FontWeight.Bold) }
            }
            when {
                t != null -> {
                    Text(t!!.goal, color = Color.White, fontSize = 12.sp, maxLines = 2, lineHeight = 15.sp)
                    Text(t!!.last.ifBlank { "화면 보는 중…" }, color = Color(0xFFA5D6A7), fontSize = 10.sp, maxLines = 1)
                }
                hearing -> Text("듣고 있어요…", color = Color.White, fontSize = 13.sp)
                else -> Text("대기 중", color = Color(0xFFA5D6A7), fontSize = 12.sp)
            }
        }
    }
}

/** 색 위치를 phase 만큼 돌린 원형 그라데이션(테두리 빛이 도는 효과) */
private fun rotatingSweep(phase: Float): Brush {
    val stops = Glow.mapIndexed { i, col -> ((i.toFloat() / Glow.size + phase) % 1f) to col }.sortedBy { it.first }
    val edge = stops.last().second
    return Brush.sweepGradient(*(listOf(0f to edge) + stops + listOf(1f to edge)).toTypedArray())
}

/** 첫 화면: 접근성 경고(필요할 때만) · 최근 기록 · 큰 말하기 버튼 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Home(app: App) {
    val c = app.controller
    val ctx = LocalContext.current
    val log by app.store.log.collectAsState()
    val liveOn by c.liveOn.collectAsState()
    val hearing by c.listening.collectAsState()
    val a11y by FstAccessibilityService.connected.collectAsState()
    var open by remember { mutableStateOf<Long?>(null) }
    val fmt = remember { SimpleDateFormat("M/d HH:mm", Locale.KOREA) }
    Scaffold(topBar = {
        TopAppBar(title = { Text("딸깍") }, actions = {
            IconButton(onClick = { ctx.startActivity(Intent(ctx, SettingsActivity::class.java)) }) { Icon(Icons.Default.Settings, "설정") }
        })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (!a11y) Card(Modifier.fillMaxWidth().padding(12.dp), colors = CardDefaults.cardColors(MaterialTheme.colorScheme.errorContainer)) {
                Column(Modifier.padding(14.dp)) {
                    Text(if (app.prefs.a11yWasOn) "화면 조작 권한이 꺼졌어요" else "화면 조작 권한을 켜 주세요", fontWeight = FontWeight.Bold)
                    Text("설정 > 접근성 > 설치된 앱 > FST", fontSize = 13.sp)
                    TextButton(onClick = { ctx.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text("접근성 설정 열기") }
                }
            }
            LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                if (log.isEmpty()) item {
                    Text("화면을 보면서 말하면 바로 해요.\n예: \"유튜브 열어\", \"로그인 눌러\", \"뒤로\", \"위로 스와이프\"",
                        color = MaterialTheme.colorScheme.outline, fontSize = 14.sp, lineHeight = 22.sp, modifier = Modifier.padding(top = 24.dp))
                }
                items(log, key = { it.time }) { e -> LogRow(e, fmt, open == e.time) { open = if (open == e.time) null else e.time } }
            }
            Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Button(onClick = { AgentService.start(ctx, mic = true); c.startLive() }, shape = RoundedCornerShape(36.dp),
                    colors = ButtonDefaults.buttonColors(if (liveOn) Color(0xFFE65100) else Green),
                    modifier = Modifier.height(72.dp).widthIn(min = 220.dp)) {
                    Text(if (liveOn) (if (hearing) "듣는 중 · 끝내기" else "■  끝내기") else "🎙  말하기", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }
            }
        }
    }
}

@Composable
private fun LogRow(e: Entry, fmt: SimpleDateFormat, expanded: Boolean, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)
        .background(MaterialTheme.colorScheme.surfaceVariant).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("“${e.said}”", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 2)
            Text(fmt.format(Date(e.time)), fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
        }
        Text(e.result + (if (e.ms >= 0) " · ${e.ms}ms" else ""), fontSize = 13.sp, maxLines = if (expanded) 6 else 1)
        if (expanded) e.steps.forEachIndexed { i, s -> Text("${i + 1}. $s", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline) }
    }
}
