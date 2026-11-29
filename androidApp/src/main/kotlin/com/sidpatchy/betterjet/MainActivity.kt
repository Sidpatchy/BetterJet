// SPDX-License-Identifier: GPL-3.0-only
package com.sidpatchy.betterjet

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import betterjet.core.BedJetStatus
import betterjet.core.Temperature
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class JetViewModel(application: Application) : AndroidViewModel(application) {
    val client = BedJetAndroidClient(application)
    override fun onCleared() = client.close()
}

class MainActivity : ComponentActivity() {
    private val model by viewModels<JetViewModel>()
    private var permitted by mutableStateOf(false)
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permitted = model.client.hasPermissions()
        if (permitted) model.client.start()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        permitted = model.client.hasPermissions()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFF8ADDE8),
                onPrimary = Color(0xFF092C33),
                primaryContainer = Color(0xFF234650),
                onPrimaryContainer = Color(0xFFC1F2F8),
                secondary = Color(0xFFB5C7CC),
                onSecondary = Color(0xFF27343A),
                secondaryContainer = Color(0xFF343E46),
                onSecondaryContainer = Color(0xFFE1E8EC),
                tertiary = Color(0xFFB9C9D4),
                tertiaryContainer = Color(0xFF35434C),
                onTertiaryContainer = Color(0xFFDCE7EE),
                background = Color(0xFF090C10),
                surface = Color(0xFF181C22),
                surfaceTint = Color(0xFF8ADDE8),
                surfaceVariant = Color(0xFF252B33),
                onSurface = Color(0xFFF2F4F5),
                onSurfaceVariant = Color(0xFFABB4BF),
                outline = Color(0xFF3F4851),
                outlineVariant = Color(0xFF303840),
                error = Color(0xFFFFB4AB),
            )) {
                BetterJetScreen(model.client, permitted) {
                    permissions.launch(arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT))
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        permitted = model.client.hasPermissions()
        if (permitted) model.client.start()
    }
}

private data class ModeItem(val code: Int, val name: String, val icon: Int, val tint: Color)
private val modes = listOf(
    ModeItem(0, "Off", R.drawable.ic_power, Color(0xFFB8C4CC)),
    ModeItem(4, "Cool", R.drawable.ic_cool, Color(0xFF83DFDE)),
    ModeItem(1, "Heat", R.drawable.ic_heat, Color(0xFFFFB46A)),
    ModeItem(3, "Extended", R.drawable.ic_bedtime, Color(0xFFFFB46A)),
    ModeItem(5, "Dry", R.drawable.ic_dry, Color(0xFF83DFDE)),
    ModeItem(2, "Turbo", R.drawable.ic_turbo, Color(0xFFFF716D)),
)

private fun modeName(code: Int?) = modes.firstOrNull { it.code == code }?.name
    ?: if (code == 6) "Waiting" else "Awaiting status"

private fun temperature(step: Int?, celsius: Boolean, truncate: Boolean): String = when {
    step == null -> "—"
    celsius -> String.format(Locale.getDefault(), if (step % 2 == 0) "%.0f°" else "%.1f°", Temperature.celsius(step))
    else -> "${Temperature.displayFahrenheit(step, truncate)}°"
}

/** Collect only fields used by a section; status packets don't invalidate the whole dashboard. */
@SuppressLint("StateFlowValueCalledInComposition") // Seed only; the lifecycle-aware flow observes subsequent updates.
@Composable
private fun <T> BedJetAndroidClient.observe(select: (JetState) -> T): T {
    val flow = remember(this, select) { state.map(select).distinctUntilChanged() }
    val initial = remember(this, select) { select(state.value) }
    return flow.collectAsStateWithLifecycle(initialValue = initial).value
}

private data class NavigationUi(
    val ready: Boolean, val name: String, val connection: String, val activeAddress: String?,
    val hasSaved: Boolean, val error: String?, val mode: Int?, val demo: Boolean,
)

private data class TemperatureUi(
    val mode: Int?, val target: Int?, val pending: Int?, val min: Int, val max: Int,
    val ambient: Int?, val outlet: Int?, val busy: Boolean, val demo: Boolean,
    val celsius: Boolean, val truncate: Boolean, val casino: Boolean, val confirmations: Long,
) {
    fun adjacent(direction: Int): Int? {
        if (busy || mode !in listOf(1, 3, 4, 5)) return null
        return Temperature.adjacentStep(pending ?: target ?: return null, direction, min, max, celsius, truncate)
    }
}

private data class ModeUi(val mode: Int?, val busy: Boolean)
private data class FanUi(val mode: Int?, val percent: Int, val busy: Boolean)
private data class TimerUi(val mode: Int?, val seconds: Int, val maxMinutes: Int, val lastStatus: Long,
                           val busy: Boolean, val demo: Boolean)
private data class MemoryUi(val selected: Int?, val names: List<String?>, val busy: Boolean)
private data class DeviceUi(val ready: Boolean, val activeAddress: String?, val connection: String,
                            val busy: Boolean, val scanning: Boolean, val remembered: List<JetDevice>,
                            val nearby: List<JetDevice>, val error: String?)
private data class ProgramUi(val ready: Boolean, val busy: Boolean, val memoryNames: List<String?>,
                             val biorhythmNames: List<String?>, val selectedMemory: Int?, val selectedBiorhythm: Int?)
private data class SettingsUi(
    val error: String?, val celsius: Boolean, val truncate: Boolean, val casinoUnlocked: Boolean,
    val casinoMode: Boolean, val autoClock: Boolean, val ready: Boolean, val busy: Boolean,
    val clockMessage: String?, val lastClockSyncMillis: Long, val led: Boolean?, val muted: Boolean?,
    val firmware: String?, val rawTarget: Int?, val minTarget: Int?, val maxTarget: Int?, val hasDiagnostics: Boolean,
    val metadataLoading: Boolean, val metadataMessage: String?,
)

private fun duration(minutes: Int): String {
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h == 0 -> "$m min"
        m == 0 -> "$h ${if (h == 1) "hour" else "hours"}"
        else -> "$h h $m min"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BetterJetScreen(client: BedJetAndroidClient, permitted: Boolean, requestPermission: () -> Unit) {
    val state = client.observe {
        NavigationUi(it.ready, it.name, it.connection, it.activeAddress, it.remembered.isNotEmpty(),
            it.error, it.status?.modeCode, it.demo)
    }
    var devices by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    var programs by remember { mutableStateOf(false) }
    var timer by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    TextButton(onClick = {
                        if (!permitted) requestPermission() else devices = true
                    }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(if (state.ready) state.name else "BetterJet",
                                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Icon(painterResource(R.drawable.ic_expand_more), null, Modifier.size(20.dp))
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                Box(Modifier.size(6.dp).background(
                                    if (state.demo) MaterialTheme.colorScheme.primary else if (state.ready)
                                        Color(0xFF7DD9A7) else Color(0xFFFFB46A), RoundedCornerShape(3.dp)))
                                Text(state.connection, style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            }
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { settings = true }) {
                        Icon(painterResource(R.drawable.ic_settings), "Settings")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background),
            )
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                state.error?.let { error ->
                    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.errorContainer) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(error, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = client::clearError) { Text("Dismiss") }
                        }
                    }
                }
                if (!state.ready) {
                    JetPanel {
                        IconlessWelcome(state, permitted,
                            onAdd = { if (permitted) devices = true else requestPermission() },
                            onDemo = client::demo)
                    }
                } else {
                    TemperaturePanel(client)
                    ModePanel(client)
                    if (state.mode != null) {
                        JetPanel {
                            FanControl(client)
                            HorizontalDivider(Modifier.padding(vertical = 8.dp))
                            TimerControl(client, onChange = { timer = true })
                        }
                    }
                    MemoryPanel(client, onPrograms = { programs = true })
                }
            }
        }
    }
    if (devices) DeviceSheet(client, onDismiss = { devices = false })
    if (settings) SettingsSheet(client, onDismiss = { settings = false }, onDevices = {
        settings = false
        if (permitted) devices = true else requestPermission()
    })
    if (programs) ProgramSheet(client, onDismiss = { programs = false })
    if (timer) TimerSheet(client, onDismiss = { timer = false })
    LaunchedEffect(state.mode, state.ready) {
        if (!state.ready || (state.mode ?: 0) !in 1..5) timer = false
    }
}

@Composable
private fun JetPanel(accent: Color = Color.Transparent, jackpot: Boolean = false,
                     content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(if (jackpot) 1.5.dp else 1.dp,
            if (jackpot) Color(0xFFEFC65B) else Color.White.copy(alpha = 0.045f)),
    ) {
        Column(
            (if (accent.alpha > 0f) Modifier.background(Brush.verticalGradient(
                0f to accent.copy(alpha = accent.alpha * 0.15f),
                0.7f to Color.Transparent,
            )) else Modifier).padding(16.dp),
            content = content,
        )
    }
}

@Composable
private fun IconlessWelcome(state: NavigationUi, permitted: Boolean, onAdd: () -> Unit, onDemo: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 18.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(painterResource(R.drawable.ic_bedtime), null, Modifier.size(54.dp),
            tint = MaterialTheme.colorScheme.primary)
        Text("Your bed, your comfort.", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Text("Connect to your BedJet 3 over Bluetooth.", textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (state.activeAddress != null) {
            CircularProgressIndicator(Modifier.size(24.dp))
            Text(state.connection, style = MaterialTheme.typography.labelMedium)
        }
        Button(onClick = onAdd, modifier = Modifier.fillMaxWidth()) {
            Text(if (!permitted) "Allow Nearby devices" else if (!state.hasSaved) "Add a BedJet" else "Choose a BedJet")
        }
        OutlinedButton(onClick = onDemo) { Text("Explore demo mode") }
    }
}

@Composable
private fun TemperaturePanel(client: BedJetAndroidClient) {
    val state = client.observe {
        val r = it.status
        TemperatureUi(r?.modeCode, r?.targetStep, it.pendingTarget, r?.minTargetStep ?: 0,
            r?.maxTargetStep ?: 0, r?.ambientStep, r?.outletStep, it.busy, it.demo,
            it.celsius, it.truncate, it.casinoUnlocked && it.casinoMode, it.targetConfirmationCount)
    }
    val mode = modes.firstOrNull { it.code == state.mode }
    val active = state.mode in 1..5
    val step = if (active) state.pending ?: state.target else null
    val shown = step?.let { temperature(it, state.celsius, state.truncate) } ?: "--°"
    val casino = state.casino && active
    val accent by animateColorAsState(
        if (casino) Color(0xFFEFC65B) else if (active) mode?.tint ?: Color.Transparent else Color.Transparent,
        label = "Mode accent")
    val color = if (casino) Color(0xFFFFD86B) else if (active) MaterialTheme.colorScheme.onSurface
        else MaterialTheme.colorScheme.onSurfaceVariant
    val haptics = LocalHapticFeedback.current
    var lastConfirmation by remember { mutableLongStateOf(state.confirmations) }
    var jackpot by remember { mutableStateOf(false) }
    LaunchedEffect(state.confirmations, casino, state.mode) {
        val confirmed = state.confirmations != lastConfirmation
        lastConfirmation = state.confirmations
        jackpot = confirmed && casino
        if (jackpot) {
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            delay(1500)
            jackpot = false
        }
    }
    JetPanel(accent = accent, jackpot = casino && jackpot) {
        Row(Modifier.fillMaxWidth().heightIn(min = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            mode?.let {
                Icon(painterResource(it.icon), null, Modifier.size(19.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(6.dp))
            }
            Text(modeName(state.mode), color = if (active) mode?.tint ?: color else color,
                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            if (state.pending != null || state.busy) {
                // Static status mark rather than an indefinite animation competing
                // with the digit roll for frames.
                Box(Modifier.size(6.dp).background(MaterialTheme.colorScheme.primary, RoundedCornerShape(3.dp)))
                Spacer(Modifier.width(5.dp))
                Text(
                    if (state.pending != null && state.pending != state.target)
                        "Applying · ${temperature(state.target, state.celsius, state.truncate)}"
                    else if (state.pending != null) "Applying" else "Working",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            } else if (casino) {
                Text(if (jackpot) "JACKPOT!" else "✦  ✦  ✦", color = Color(0xFFFFD86B),
                    style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Black,
                    modifier = Modifier.semantics { contentDescription = if (jackpot) "Target temperature confirmed" else "Casino mode" })
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            FilledTonalIconButton(onClick = {
                if (client.adjust(-1)) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            },
                enabled = state.adjacent(-1) != null,
                modifier = Modifier.size(56.dp),
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.09f),
                    contentColor = if (active) mode?.tint ?: color else color)) {
                Icon(painterResource(R.drawable.ic_remove), "Decrease target temperature", Modifier.size(28.dp))
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                RollingTemperature(shown, step, state.celsius, color, casino)
                Text("TARGET · °${if (state.celsius) "C" else "F"}", style = MaterialTheme.typography.labelSmall,
                    letterSpacing = 1.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            FilledTonalIconButton(onClick = {
                if (client.adjust(1)) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            },
                enabled = state.adjacent(1) != null,
                modifier = Modifier.size(56.dp),
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.09f),
                    contentColor = if (active) mode?.tint ?: color else color)) {
                Icon(painterResource(R.drawable.ic_add), "Increase target temperature", Modifier.size(28.dp))
            }
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Telemetry("Room", temperature(state.ambient, state.celsius, state.truncate), R.drawable.ic_thermostat,
                Modifier.weight(1f))
            Box(Modifier.height(32.dp).width(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
            Telemetry("Outlet", temperature(state.outlet, state.celsius, state.truncate), R.drawable.ic_dry,
                Modifier.weight(1f).padding(start = 16.dp))
        }
        if (!state.demo) StaleTelemetry(client)
    }
}

@Composable
private fun StaleTelemetry(client: BedJetAndroidClient) {
    var stale by remember { mutableStateOf(false) }
    LaunchedEffect(client) {
        while (true) {
            val last = client.state.value.lastStatusMillis
            stale = last > 0 && System.currentTimeMillis() - last >= 15_000
            delay(1000)
        }
    }
    if (stale) Text("Last known readings", color = Color(0xFFFFB46A), style = MaterialTheme.typography.labelSmall,
        modifier = Modifier.padding(top = 6.dp))
}

@Composable
private fun Telemetry(label: String, value: String, icon: Int, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Icon(painterResource(icon), null, Modifier.size(23.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column {
            Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
            Text(value, style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"))
        }
    }
}

@Composable
private fun ModePanel(client: BedJetAndroidClient) {
    val state = client.observe { ModeUi(it.status?.modeCode, it.busy) }
    JetPanel {
        Text("Mode", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        modes.chunked(3).forEachIndexed { index, row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                row.forEach { mode ->
                    val selected = state.mode == mode.code
                    FilledTonalButton(onClick = { client.mode(mode.code) }, enabled = !state.busy,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { this.selected = selected },
                        contentPadding = PaddingValues(horizontal = 4.dp),
                        shape = RoundedCornerShape(13.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = if (selected) Color(0xFF414B54) else MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        )) {
                        Icon(painterResource(mode.icon), null, Modifier.size(20.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(mode.name, maxLines = 1, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            if (index == 0) Spacer(Modifier.height(7.dp))
        }
    }
}

@Composable
private fun FanControl(client: BedJetAndroidClient) {
    val state = client.observe { FanUi(it.status?.modeCode, it.status?.fanPercent ?: 5, it.busy) }
    var draft by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(state.busy, state.mode) { if (!state.busy) draft = null }
    val displayed = ((draft ?: state.percent.toFloat()) / 5).roundToInt() * 5
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.ic_fan), null, Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(8.dp))
        Text("Fan speed", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.weight(1f))
        Text(if (state.mode !in 1..5) "—" else "$displayed%",
            style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"))
    }
    Slider(value = draft ?: state.percent.toFloat(), onValueChange = { draft = it },
        onValueChangeFinished = { draft?.let { client.fan((it / 5).roundToInt().coerceIn(1, 20) * 5) } },
        valueRange = 5f..100f,
        enabled = !state.busy && state.mode in listOf(1, 3, 4, 5),
        modifier = Modifier.semantics { contentDescription = "Fan speed" })
}

@Composable
private fun TimerControl(client: BedJetAndroidClient, onChange: () -> Unit) {
    val state = client.observe { TimerUi(it.status?.modeCode, it.status?.remainingSeconds ?: 0,
        it.status?.maxRuntimeMinutes ?: 0, if (it.status?.modeCode in 1..5) it.lastStatusMillis else 0,
        it.busy, it.demo) }
    val active = state.mode in 1..5
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(active, state.demo) {
        if (active && !state.demo) while (true) { now = System.currentTimeMillis(); delay(1000) }
    }
    val elapsed = if (state.demo) 0 else ((now - state.lastStatus) / 1000).coerceAtLeast(0)
    val remaining = (state.seconds - elapsed).coerceAtLeast(0)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_timer), null, Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(8.dp))
                Text("Timer", style = MaterialTheme.typography.titleSmall)
            }
            if (active && remaining > 0) {
                val clock = remember(remaining) { "%d:%02d:%02d".format(remaining / 3600, remaining / 60 % 60, remaining % 60) }
                Text(clock, style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"))
                val endMinute = (state.lastStatus + state.seconds * 1000L) / 60_000
                val end = remember(endMinute) { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(endMinute * 60_000)) }
                Text("${if (elapsed >= 15) "Estimated end" else "Ends at"} $end",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else Text("Not running", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        OutlinedButton(onClick = onChange,
            enabled = !state.busy && state.maxMinutes > 0 && active) {
            Text("Change")
        }
    }
}

@Composable
private fun MemoryPanel(client: BedJetAndroidClient, onPrograms: () -> Unit) {
    val state = client.observe { MemoryUi(it.selectedMemory, it.memoryNames, it.busy) }
    JetPanel {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Memories", style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onPrograms) { Text("Programs") }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (1..3).forEach { slot ->
                FilledTonalButton(onClick = { client.preset(slot) }, enabled = !state.busy,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                        .semantics { selected = state.selected == slot }, contentPadding = PaddingValues(6.dp),
                    shape = RoundedCornerShape(13.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = if (state.selected == slot) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceVariant,
                    )) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("M$slot", fontWeight = FontWeight.SemiBold)
                        state.names[slot - 1]?.let { Text(it, maxLines = 1, style = MaterialTheme.typography.labelSmall) }
                    }
                }
            }
        }
    }
}

@Composable
private fun TimerSheet(client: BedJetAndroidClient, onDismiss: () -> Unit) {
    val status = client.observe { it.status }
    if (status != null && status.maxRuntimeMinutes > 0 && status.modeCode in 1..5) {
        TimerDialog(status, onDismiss = onDismiss, onSet = { client.timer(it); onDismiss() })
    }
}

@Composable
private fun TimerDialog(r: BedJetStatus, onDismiss: () -> Unit, onSet: (Int) -> Unit) {
    var minutes by remember(r.modeCode, r.maxRuntimeMinutes) {
        mutableIntStateOf(((r.remainingSeconds + 59) / 60).coerceIn(1, r.maxRuntimeMinutes))
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Set timer") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text(duration(minutes), style = MaterialTheme.typography.headlineMedium)
            Text("Up to ${duration(r.maxRuntimeMinutes)} in this mode", style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                OutlinedButton(onClick = { minutes = (minutes - 60).coerceAtLeast(1) }, enabled = minutes > 1) { Text("−1 h") }
                OutlinedButton(onClick = { minutes = (minutes + 60).coerceAtMost(r.maxRuntimeMinutes) },
                    enabled = minutes < r.maxRuntimeMinutes) { Text("+1 h") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                OutlinedButton(onClick = { minutes = (minutes - 1).coerceAtLeast(1) }, enabled = minutes > 1) { Text("−1 min") }
                OutlinedButton(onClick = { minutes = (minutes + 1).coerceAtMost(r.maxRuntimeMinutes) },
                    enabled = minutes < r.maxRuntimeMinutes) { Text("+1 min") }
            }
            listOf(15, 30, 60, 120, 240, 480).filter { it <= r.maxRuntimeMinutes }.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { value ->
                        OutlinedButton(onClick = { minutes = value }, modifier = Modifier.weight(1f)) { Text(duration(value)) }
                    }
                }
            }
        }
    }, confirmButton = { Button(onClick = { onSet(minutes.coerceIn(1, r.maxRuntimeMinutes)) }) { Text("Set") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DeviceSheet(client: BedJetAndroidClient, onDismiss: () -> Unit) {
    val state = client.observe { DeviceUi(it.ready, it.activeAddress, it.connection, it.busy,
        it.scanning, it.remembered, it.nearby, it.error) }
    var selected by remember { mutableStateOf<String?>(null) }
    var rename by remember { mutableStateOf<JetDevice?>(null) }
    LaunchedEffect(Unit) { client.scan() }
    DisposableEffect(Unit) { onDispose { client.stopScan() } }
    LaunchedEffect(state.ready, state.activeAddress) {
        if (state.ready && selected != null && selected == state.activeAddress) onDismiss()
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("BedJets", style = MaterialTheme.typography.headlineSmall)
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (state.remembered.isNotEmpty()) {
                Text("My BedJets", style = MaterialTheme.typography.labelLarge)
                state.remembered.forEach { device ->
                    DeviceRow(device, state, saved = true, onSelect = {
                        selected = device.address; client.connect(device)
                        if (state.ready && state.activeAddress == device.address) onDismiss()
                    }, onRename = { rename = device }, onForget = { client.forget(device.address) })
                }
            }
            Text("Nearby", style = MaterialTheme.typography.labelLarge)
            val nearby = state.nearby.filter { device -> state.remembered.none { it.address == device.address } }
            nearby.forEach { device ->
                DeviceRow(device, state, saved = false, onSelect = { selected = device.address; client.connect(device) })
            }
            if (nearby.isEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (state.scanning) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(if (state.scanning) " Looking for nearby BedJets…" else "No new devices found")
                }
            }
            if (selected != null && state.activeAddress == null && !state.ready) Text(state.connection, color = MaterialTheme.colorScheme.error)
            Text("Keep your BedJet powered on and nearby. Close the official app if it is connected.", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = client::scan) { Text("Scan again") }
            if (state.ready) TextButton(onClick = client::disconnect) { Text("Disconnect") }
            TextButton(onClick = { client.demo(); onDismiss() }) { Text("Explore demo mode") }
            Spacer(Modifier.height(20.dp))
        }
    }
    rename?.let { device ->
        var text by remember(device) { mutableStateOf(device.name) }
        AlertDialog(onDismissRequest = { rename = null }, title = { Text("Rename BedJet") },
            text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { client.rename(device.address, text); rename = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { rename = null }) { Text("Cancel") } })
    }
}

@Composable
private fun DeviceRow(device: JetDevice, state: DeviceUi, saved: Boolean, onSelect: () -> Unit,
                      onRename: () -> Unit = {}, onForget: () -> Unit = {}) {
    val active = state.activeAddress == device.address
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.fillMaxWidth().padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(device.name, fontWeight = FontWeight.Medium)
                    Text(if (active) state.connection else if (saved) "Saved device" else "Nearby BedJet",
                        style = MaterialTheme.typography.labelSmall)
                }
                if (active && !state.ready) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                else Button(onClick = onSelect, enabled = !state.busy) { Text(if (active && state.ready) "Selected" else "Connect") }
            }
            if (saved) Row {
                TextButton(onClick = onRename) { Text("Rename") }
                TextButton(onClick = onForget) { Text("Forget") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProgramSheet(client: BedJetAndroidClient, onDismiss: () -> Unit) {
    val state = client.observe { ProgramUi(it.ready, it.busy, it.memoryNames, it.biorhythmNames,
        it.selectedMemory, it.selectedBiorhythm) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp)) {
            Text("Programs", style = MaterialTheme.typography.headlineSmall)
            Text("Device memories", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 16.dp))
            (1..3).forEach { slot ->
                TextButton(onClick = { client.preset(slot); onDismiss() }, enabled = state.ready && !state.busy) {
                    Text("M$slot ${state.memoryNames[slot - 1].orEmpty()} ${if (state.selectedMemory == slot) "✓" else ""}")
                }
            }
            HorizontalDivider()
            Text("Device Biorhythms", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 16.dp))
            (1..3).forEach { slot ->
                TextButton(onClick = { client.preset(slot, bio = true); onDismiss() }, enabled = state.ready && !state.busy) {
                    Text("${state.biorhythmNames[slot - 1] ?: "Program $slot"} ${if (state.selectedBiorhythm == slot) "✓" else ""}")
                }
            }
            Text("Programs run on your BedJet. On-device editing is not yet supported.", style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(20.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsSheet(client: BedJetAndroidClient, onDismiss: () -> Unit, onDevices: () -> Unit) {
    val state = client.observe {
        val r = it.status
        SettingsUi(it.error, it.celsius, it.truncate, it.casinoUnlocked, it.casinoMode, it.autoClock,
            it.ready, it.busy, it.clockMessage, it.lastClockSyncMillis, r?.ledEnabled, r?.beepsMuted,
            it.firmware, r?.targetStep, r?.minTargetStep, r?.maxTargetStep,
            it.diagnostics.isNotEmpty() || it.packetHex.isNotEmpty(), it.metadataLoading, it.metadataMessage)
    }
    val context = LocalContext.current
    var versionTaps by remember { mutableIntStateOf(0) }
    val version = remember(context) {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        "${info.versionName ?: "?"} (${info.longVersionCode})"
    }
    ModalBottomSheet(onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Settings", style = MaterialTheme.typography.headlineSmall)
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            SettingToggle("Use Celsius", state.celsius, client::setCelsius)
            SettingToggle("Match remote Fahrenheit rounding", state.truncate, client::setTruncate, !state.celsius)
            if (state.casinoUnlocked) {
                HorizontalDivider()
                Text("Extremely unnecessary features", style = MaterialTheme.typography.titleMedium)
                SettingToggle("Casino Mode", state.casinoMode, client::setCasinoMode)
                Text("The house always heats. Cosmetic only — no changes to how your BedJet is controlled.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            HorizontalDivider()
            Text("Device clock", style = MaterialTheme.typography.titleMedium)
            SettingToggle("Sync automatically", state.autoClock, client::setAutoClock)
            OutlinedButton(onClick = client::syncClock, enabled = state.ready && !state.busy) { Text("Sync clock now") }
            state.clockMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (state.lastClockSyncMillis > 0) Text("Last update sent: ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(state.lastClockSyncMillis))}")
            HorizontalDivider()
            Text("Device", style = MaterialTheme.typography.titleMedium)
            state.led?.let { SettingToggle("Device LEDs", it, client::led, !state.busy) }
            state.muted?.let { SettingToggle("Mute beeps", it, client::mute, !state.busy) }
            Text("Firmware: ${state.firmware ?: "Unavailable"}")
            OutlinedButton(onClick = client::refreshMetadata,
                enabled = state.ready && !state.busy && !state.metadataLoading) {
                Text(if (state.metadataLoading) "Reading device information…" else "Refresh device information")
            }
            state.metadataMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant) }
            TextButton(onClick = onDevices) { Text("Manage BedJets") }
            TextButton(onClick = { client.demo(); onDismiss() }) { Text("Demo mode") }
            HorizontalDivider()
            Text("Diagnostics", style = MaterialTheme.typography.titleMedium)
            state.rawTarget?.let { Text("Raw target step: $it · limits ${state.minTarget}–${state.maxTarget}") }
            if (state.hasDiagnostics) {
                OutlinedButton(onClick = {
                    val latest = client.state.value
                    val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, "${latest.diagnostics}\n${latest.packetHex}")
                    context.startActivity(Intent.createChooser(intent, "Share Bluetooth diagnostics"))
                }) { Text("Share Bluetooth diagnostics") }
            }
            HorizontalDivider()
            Text("About", style = MaterialTheme.typography.titleMedium)
            Row(
                Modifier.fillMaxWidth()
                    .clickable(enabled = !state.casinoUnlocked) {
                        versionTaps++
                        if (versionTaps == 7) {
                            client.unlockCasino()
                            versionTaps = 0
                        }
                    }.heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Version", Modifier.weight(1f))
                Text(version, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("BetterJet is an independent, unofficial app designed for compatibility with BedJet 3. We are not BedJet. Not affiliated with, endorsed by, or supported by BedJet.",
                style = MaterialTheme.typography.bodySmall)
            Text("GPL-3.0-only · Provided without warranty · Fully vibe-coded.")
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SettingToggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
        .padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = if (enabled) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}
