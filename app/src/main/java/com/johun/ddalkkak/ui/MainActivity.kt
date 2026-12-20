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
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.res.painterResource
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
    // 배경화면 색(보라 등)을 따르지 않는 고정 색: 하늘·파랑 + 잉크
    return if (dark) darkColorScheme(primary = Azure, onPrimary = Ink, primaryContainer = Color(0xFF0C3A55), onPrimaryContainer = Color(0xFFBAE6FD),
        secondary = Sky, onSecondary = Ink, tertiary = Color(0xFFFBBF24),
        background = Ink, surface = Ink, onSurface = Color(0xFFE8EEF4), onSurfaceVariant = Color(0xFF9AA8B6), outline = Color(0xFF6B7886),
        surfaceVariant = Color(0xFF18212B), surfaceContainerLowest = Color(0xFF060A0F), surfaceContainerLow = Color(0xFF10171F),
        surfaceContainer = Color(0xFF141C25), surfaceContainerHigh = Color(0xFF1A232D), surfaceContainerHighest = Color(0xFF212B36))
    else lightColorScheme(primary = Color(0xFF0284C7), onPrimary = Color.White, primaryContainer = Color(0xFFE0F2FE), onPrimaryContainer = Color(0xFF0C4A6E),
        secondary = Color(0xFF2563EB), tertiary = Color(0xFFB45309),
        background = Color(0xFFF6F9FB), surface = Color(0xFFF6F9FB), onSurface = Color(0xFF0F1720), onSurfaceVariant = Color(0xFF52606E), outline = Color(0xFF8893A0),
        surfaceVariant = Color(0xFFEAF0F5), surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF0F4F8),
        surfaceContainer = Color(0xFFE8EEF4), surfaceContainerHigh = Color(0xFFE4EBF2), surfaceContainerHighest = Color(0xFFDDE5EE))
}

private val Azure = Color(0xFF38BDF8)
private val Sky = Color(0xFF7DD3FC)
private val Ink = Color(0xFF0A1018)
private val Glow = listOf(Azure, Sky, Azure, Color(0xFF60A5FA))

/** 작은 창: 잉크 바탕 + 하늘색. 듣는 중이면 테두리 빛이 돈다. */
@Composable
fun PipView(c: Controller) {
    val t by c.task.collectAsState()
    val hearing by c.listening.collectAsState()
    val turn by rememberInfiniteTransition(label = "glow").animateFloat(0f, 1f, infiniteRepeatable(tween(2400, easing = LinearEasing)), label = "turn")
    val shape = RoundedCornerShape(16.dp)
    Box(Modifier.fillMaxSize().background(Ink).padding(2.dp)
        .border(if (hearing) 3.dp else 1.5.dp, if (hearing) rotatingSweep(turn) else Brush.linearGradient(listOf(Azure.copy(alpha = .6f), Sky.copy(alpha = .6f))), shape)
        .clip(shape).background(Color(0xFF10171F)).padding(horizontal = 12.dp, vertical = 9.dp)) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(if (t != null) Azure else if (hearing) Sky else Color(0xFF6B7886)))
                Text("  딸깍", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                Spacer(Modifier.weight(1f))
                t?.let { Text("${it.step}단계", color = Azure, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
            }
            when {
                t != null -> {
                    Text(t!!.goal, color = Color.White, fontSize = 12.sp, maxLines = 2, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(t!!.last.ifBlank { "화면 보는 중…" }, color = Color(0xFF9AA8B6), fontSize = 10.sp, maxLines = 1)
                }
                hearing -> Text("듣고 있어요…", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                else -> Text("대기 중", color = Color(0xFF9AA8B6), fontSize = 12.sp)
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

/** 첫 화면: 큰 제목·상태 · 접근성 경고(필요할 때만) · 최근 기록 · 둥근 말하기 버튼 */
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
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 20.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("딸깍", fontSize = 34.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-1).sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(if (a11y) cs.primary else cs.error))
                    Text("  " + (if (app.prefs.aiMode == Prefs.MODE_GEMINI) "폰 Gemini" else "내 서버") + (if (a11y) " · 준비됨" else " · 권한 필요"),
                        fontSize = 13.sp, color = cs.onSurfaceVariant)
                }
            }
            IconButton(onClick = { ctx.startActivity(Intent(ctx, SettingsActivity::class.java)) }) { Icon(Icons.Default.Settings, "설정", tint = cs.onSurfaceVariant) }
        }
        if (!a11y) Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(cs.errorContainer)) {
            Column(Modifier.padding(18.dp)) {
                Text(if (app.prefs.a11yWasOn) "화면 조작 권한이 꺼졌어요" else "화면 조작 권한을 켜 주세요", fontWeight = FontWeight.Bold)
                Text("설정 > 접근성 > 설치된 앱 > 딸깍", fontSize = 13.sp)
                TextButton(onClick = { ctx.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }, contentPadding = PaddingValues(0.dp)) { Text("접근성 설정 열기") }
            }
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (log.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(top = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("화면을 보면서 말하면, 딸깍.", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(14.dp))
                    listOf("유튜브 열어", "로그인 눌러", "뒤로", "위로 스와이프").forEach {
                        Text("“$it”", fontSize = 14.sp, color = cs.onSurfaceVariant, modifier = Modifier.padding(vertical = 3.dp)
                            .clip(RoundedCornerShape(999.dp)).background(cs.surfaceContainerHigh).padding(horizontal = 14.dp, vertical = 6.dp))
                    }
                }
            } else item { Text("최근", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurfaceVariant, modifier = Modifier.padding(start = 6.dp, bottom = 2.dp)) }
            items(log, key = { it.time }) { e -> LogRow(e, fmt, open == e.time) { open = if (open == e.time) null else e.time } }
        }
        TalkButton(liveOn, hearing) { AgentService.start(ctx, mic = true); c.startLive() }
    }
}

/** 둥근 말하기 버튼. 듣는 중이면 바깥 고리가 퍼진다. */
@Composable
private fun TalkButton(liveOn: Boolean, hearing: Boolean, onClick: () -> Unit) {
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(0f, 1f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "p")
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(132.dp), contentAlignment = Alignment.Center) {
            if (hearing) Box(Modifier.size(88.dp + 44.dp * pulse).clip(CircleShape).background(Azure.copy(alpha = .28f * (1 - pulse))))
            Box(Modifier.size(88.dp).clip(CircleShape)
                .background(if (liveOn) Brush.linearGradient(listOf(Color(0xFFF97316), Color(0xFFEF4444))) else Brush.linearGradient(listOf(Sky, Azure)))
                .clickable(onClick = onClick), contentAlignment = Alignment.Center) {
                if (liveOn) Box(Modifier.size(26.dp).clip(RoundedCornerShape(6.dp)).background(Color.White))
                else Icon(painterResource(R.drawable.ic_mic), "말하기", tint = Ink, modifier = Modifier.size(38.dp))
            }
        }
        Text(if (liveOn) (if (hearing) "듣는 중 · 눌러서 끝내기" else "눌러서 끝내기") else "눌러서 말하기", fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun LogRow(e: Entry, fmt: SimpleDateFormat, expanded: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val failed = e.result.contains("실패") || e.result.contains("못")
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).clickable(onClick = onClick)
        .background(cs.surfaceContainerLowest).border(1.dp, cs.surfaceContainerHighest, RoundedCornerShape(18.dp)).padding(16.dp)) {
        Box(Modifier.padding(top = 6.dp).size(8.dp).clip(CircleShape).background(if (failed) cs.error else cs.primary))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(e.said, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, modifier = Modifier.weight(1f), maxLines = 2)
                Text(fmt.format(Date(e.time)), fontSize = 11.sp, color = cs.outline)
            }
            Text(e.result + (if (e.ms >= 0) "  ·  ${e.ms}ms" else ""), fontSize = 13.sp, color = cs.onSurfaceVariant, maxLines = if (expanded) 6 else 1)
            if (expanded) e.steps.forEachIndexed { i, s -> Text("${i + 1}. $s", fontSize = 12.sp, color = cs.outline) }
        }
    }
}
