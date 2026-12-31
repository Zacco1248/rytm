package com.zacco.rytm.wear.run

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.zacco.rytm.domain.model.BodyArea
import com.zacco.rytm.domain.run.RunCoach
import com.zacco.rytm.domain.run.RunLog
import com.zacco.rytm.domain.run.RunMode
import com.zacco.rytm.domain.run.RunPlace
import com.zacco.rytm.domain.run.RunScoring
import com.zacco.rytm.domain.run.RunSettings
import com.zacco.rytm.domain.run.RunState
import com.zacco.rytm.domain.run.RunWatchPlan
import com.zacco.rytm.domain.run.SegmentKind
import com.zacco.rytm.wear.ui.Body
import com.zacco.rytm.wear.ui.Label
import com.zacco.rytm.wear.ui.Labels
import com.zacco.rytm.wear.ui.ScreenColumn
import com.zacco.rytm.wear.ui.Stepper
import com.zacco.rytm.wear.ui.Title
import com.zacco.rytm.wear.ui.ToggleChip
import com.zacco.rytm.wear.ui.ToggleGrid
import com.zacco.rytm.wear.ui.WideButton
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun openAppSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

private fun openVoiceInstall(context: Context) {
    runCatching {
        context.startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.recoverCatching {
        context.startActivity(Intent("com.android.settings.TTS_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

private fun hourMinute(ms: Long): String = SimpleDateFormat("d.MM HH:mm", Locale.ROOT).format(Date(ms))

/** Bóle do zaznaczenia po biegu: te, przy których program cofa krok, i uda. */
private val PAIN_AREAS = listOf(BodyArea.LOWER_BACK, BodyArea.KNEES, BodyArea.CALVES, BodyArea.ANKLES, BodyArea.THIGHS)

/** Bieg z trenerem: start (tryb, miejsce, z kimś), prowadzenie na żywo i ocena po biegu. */
@Composable
fun RunFlow(rawPlan: String?, onExit: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val run by RunStore.observe(context).collectAsStateWithLifecycle()
    val live by RunStore.live().collectAsStateWithLifecycle()
    var finishing by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val plan = remember(rawPlan) { RunStore.planOrDefault(rawPlan) }

    val r = run
    when {
        r == null -> SetupScreen(plan, live, onStart = { settings ->
            RunStore.start(context, plan, settings)
            finishing = false
            RunService.start(context)
        }, onBack = {
            RunService.stop(context)
            onExit()
        })
        finishing || r.finished -> FinishScreen(
            r, live,
            onSave = { rpe, pain ->
                scope.launch {
                    RunStore.finish(context, rpe, pain)
                    RunService.stop(context)
                    finishing = false
                    onExit()
                }
            },
            onBack = if (r.finished) null else ({ finishing = false }),
            onDiscard = {
                RunStore.clear(context)
                RunService.stop(context)
                finishing = false
                onExit()
            },
        )
        else -> LiveScreen(r, live, onFinish = { finishing = true })
    }
}

@Composable
private fun SetupScreen(plan: RunWatchPlan, live: LiveRun, onStart: (RunSettings) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var settings by remember { mutableStateOf(RunStore.lastSettings(context, plan)) }
    val outdoor = settings.place == RunPlace.OUTDOOR
    val session = plan.plan(settings.mode)
    var asked by rememberSaveable { mutableIntStateOf(0) }
    var missing by remember(outdoor) { mutableStateOf(RunChecks.missing(context, outdoor)) }
    var issues by remember { mutableStateOf(RunStore.issues(context)) }
    val openedAt = remember { System.currentTimeMillis() }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val voice = remember { CoachVoice(context) }
    DisposableEffect(Unit) { onDispose { voice.shutdown() } }
    LaunchedEffect(Unit) {
        while (true) {
            delay(2000)
            now = System.currentTimeMillis()
            issues = RunStore.issues(context)
        }
    }

    // Zgody najpierw, potem rozgrzanie GPS i tętna, zanim ruszysz.
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        missing = RunChecks.missing(context, outdoor)
        if (missing.isNotEmpty()) RunStore.report(context, "Brak zgody: ${missing.joinToString()}")
        RunService.prepare(context, outdoor)
    }
    LaunchedEffect(outdoor) {
        if (asked == 0 || missing.isNotEmpty()) {
            asked++
            permissions.launch(RunChecks.permissions(outdoor))
        } else {
            RunService.prepare(context, outdoor)
        }
    }

    ScreenColumn {
        if (missing.isNotEmpty()) {
            Text("⚠ Brak zgody: ${missing.joinToString()}", color = WARN_RED, textAlign = TextAlign.Center)
            Label("Bez tego trener nie widzi tętna ani trasy.")
            // Po dwóch odmowach system już nie pyta, więc zostają ustawienia aplikacji.
            if (asked < 2) {
                WideButton("Nadaj zgody", { asked++; permissions.launch(RunChecks.permissions(outdoor)) })
            } else {
                WideButton("Otwórz ustawienia", { openAppSettings(context) }, secondary = "Uprawnienia → zezwól na wszystkie")
            }
        }
        Label("Krok ${plan.step}/${plan.totalSteps} · do 5 km")
        Title(session.title)
        Body("${session.totalMin} min z rozgrzewką i schłodzeniem")
        plan.why?.let { Label(it) }
        if (plan.ranYesterday) Label("Wczoraj był bieg: dziś lepiej przerwa.")
        Label("Tryb")
        ChipRow(
            { m -> ToggleChip("Ciągiem", settings.mode == RunMode.CONTINUOUS, m) { settings = settings.copy(mode = RunMode.CONTINUOUS) } },
            { m -> ToggleChip("Odcinki", settings.mode == RunMode.INTERVALS, m) { settings = settings.copy(mode = RunMode.INTERVALS) } },
        )
        Label("Gdzie")
        ChipRow(
            { m -> ToggleChip("Dwór", outdoor, m) { settings = settings.copy(place = RunPlace.OUTDOOR) } },
            { m -> ToggleChip("Bieżnia", !outdoor, m) { settings = settings.copy(place = RunPlace.TREADMILL, autoPause = false) } },
        )
        Label("Z kim")
        ChipRow(
            { m -> ToggleChip("Sam", !settings.withPartner, m) { settings = settings.copy(withPartner = false) } },
            { m -> ToggleChip("Z kimś", settings.withPartner, m) { settings = settings.copy(withPartner = true) } },
        )
        if (settings.withPartner) Label("Głos tylko przy zmianach, reszta wibracją. Tętno pilnuje jak zwykle.")
        ChipRow(
            { m -> ToggleChip(if (settings.voice) "Głos ✓" else "Głos ✗", settings.voice, m) { settings = settings.copy(voice = !settings.voice) } },
            { m -> ToggleChip(if (settings.autoPause) "Autopauza ✓" else "Autopauza ✗", settings.autoPause, m) { settings = settings.copy(autoPause = !settings.autoPause) } },
        )
        if (settings.voice && live.voiceReady == false) {
            Text("⚠ Brak polskiego głosu na zegarku", color = WARN_RED, textAlign = TextAlign.Center)
            Label("Zostaną wibracje i napisy. Silnik: ${voice.engine() ?: "brak"}")
            WideButton("Zainstaluj głos", { openVoiceInstall(context) }, tonal = true)
        }
        WideButton("Test głosu i wibracji", { voice.test() }, tonal = true)
        if (missing.isEmpty() && live.hr == null && now - openedAt > 20_000) {
            Label("Nadal brak tętna: załóż zegarek ciaśniej, nad kością nadgarstka. Nie włączaj teraz biegu w Samsung Health.")
        }
        Label("Granica spokojnego tętna: ${plan.zones.easyTop}, marsz od ${plan.zones.walkAt}")
        val gps = when {
            !outdoor -> null
            live.gps == GpsStatus.READY -> "GPS gotowy"
            live.gps == GpsStatus.LOST -> "Brak GPS: dystans z kroków"
            else -> "Szukam GPS…"
        }
        WideButton("Start", { onStart(settings) }, secondary = listOfNotNull(gps, live.hr?.let { "♥ $it" }).joinToString(" · ").ifBlank { null })
        WideButton("Wróć", onBack, tonal = true)
        if (issues.isNotEmpty()) {
            Label("Ostatnie problemy (zrób zdjęcie i wyślij):")
            issues.take(5).forEach { (at, text) -> Label("${hourMinute(at)} $text") }
            WideButton("Wyczyść listę", { RunStore.clearIssues(context); issues = emptyList() }, tonal = true)
        }
    }
}

@Composable
private fun ChipRow(left: @Composable (Modifier) -> Unit, right: @Composable (Modifier) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
        left(Modifier.weight(1f))
        right(Modifier.weight(1f))
    }
}

private val RUN_GREEN = Color(0xFF4CD964)
private val WALK_BLUE = Color(0xFF5AC8FA)
private val EASY_AMBER = Color(0xFFFFCC00)
private val WARN_RED = Color(0xFFFF6B5E)
private val ZONE_COLORS = listOf(Color(0xFF9E9E9E), Color(0xFF5AC8FA), Color(0xFF4CD964), Color(0xFFFF9500), Color(0xFFFF3B30))

@Composable
private fun LiveScreen(r: RunState, live: LiveRun, onFinish: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    // Zapas na wypadek, gdy usługa biegu nie działa: ekran sam liczy trenera, wibruje i mówi,
    // co 10 s próbuje też podnieść usługę. Gdy usługa żyje, ekran tylko rysuje.
    val backupVoice = remember { lazy { CoachVoice(context) } }
    DisposableEffect(Unit) { onDispose { if (backupVoice.isInitialized()) backupVoice.value.shutdown() } }
    LaunchedEffect(Unit) {
        var lastRestart = System.currentTimeMillis()
        var reported = false
        while (true) {
            now = System.currentTimeMillis()
            if (now - RunStore.lastTickMs > SERVICE_STALE_MS) {
                RunStore.tick(context, now, fromService = false)
                val voiceOn = RunStore.current(context)?.settings?.voice != false
                RunStore.takeCues().forEach { backupVoice.value.play(it, voiceOn) }
                if (now - lastRestart > 10_000) {
                    lastRestart = now
                    if (!reported) {
                        reported = true
                        RunStore.report(context, "Usługa biegu nie liczy sekund: trenera prowadzi ekran, trzymaj go włączony.")
                    }
                    RunService.start(context)
                }
            }
            delay(1000)
        }
    }
    val serviceAlive = now - RunStore.serviceTickMs < SERVICE_STALE_MS
    val phase = r.phase
    val color = when (phase) {
        SegmentKind.RUN -> RUN_GREEN
        SegmentKind.WALK -> WALK_BLUE
        else -> EASY_AMBER
    }
    ScreenColumn {
        val head = when {
            r.paused -> "PAUZA"
            r.autoPaused -> "STOP · czas stoi"
            phase == SegmentKind.RUN -> "BIEG"
            phase == SegmentKind.WALK && r.segment?.kind == SegmentKind.RUN -> "MARSZ · przerwa"
            phase == SegmentKind.WALK -> "MARSZ"
            phase == SegmentKind.WARMUP -> "ROZGRZEWKA"
            else -> "SCHŁODZENIE"
        }
        Text(head, style = MaterialTheme.typography.titleMedium, color = color, textAlign = TextAlign.Center)
        val left = r.distanceLeftM()?.let { "%.2f km".format(Locale.ROOT, it / 1000.0).replace('.', ',') } ?: r.segmentLeftSec()?.let(::clock) ?: ""
        Text(left, style = MaterialTheme.typography.displayMedium, textAlign = TextAlign.Center)
        if (r.runSegmentsTotal > 1 && r.segment?.kind != SegmentKind.WARMUP) Label("Bieg ${r.runSegmentNo}/${r.runSegmentsTotal}")
        val hr = live.hr
        if (hr != null) {
            val z = r.zones.zone(hr)
            Text("♥ $hr · strefa $z", style = MaterialTheme.typography.titleLarge, color = ZONE_COLORS[z - 1], textAlign = TextAlign.Center)
            if (live.hrFromSensor) Label("tętno z zapasowego czujnika")
        } else {
            Label("♥ czekam na tętno")
        }
        if (!serviceAlive) Text("⚠ Usługa biegu nie działa: trzymaj ekran włączony", color = WARN_RED, textAlign = TextAlign.Center)
        live.hsProblem?.let { Text("⚠ $it", color = WARN_RED, textAlign = TextAlign.Center) }
        val pace = live.paceSecPerKm?.takeIf { r.settings.place == RunPlace.OUTDOOR && phase == SegmentKind.RUN }?.let { RunCoach.paceText(it.toInt()) + " /km" }
        Body(listOfNotNull(pace, "%.2f km".format(Locale.ROOT, r.distanceM / 1000).replace('.', ','), clock(((now - r.startedAtMs) / 1000).toInt())).joinToString(" · "))
        r.lastCue?.takeIf { c -> r.lastCueMs?.let { now - it < 12_000 } == true && c.text.isNotBlank() }?.let { Label(it.text) }

        if (r.segment?.kind == SegmentKind.RUN) {
            if (r.walkBreak) {
                WideButton("Biegnę", { RunStore.update(context) { RunCoach.runNow(it) } })
            } else {
                WideButton("Marsz teraz", { RunStore.update(context) { RunCoach.walkNow(it, System.currentTimeMillis()) } }, secondary = "np. pod górę, kolka", tonal = true)
            }
        }
        WideButton(if (r.paused) "Wznów" else "Pauza", { RunStore.update(context) { RunCoach.pause(it, !it.paused) } }, tonal = !r.paused)
        WideButton("Pomiń odcinek", { RunStore.skip(context) }, tonal = true)
        WideButton("Zakończ", onFinish, tonal = true)
    }
}

@Composable
private fun FinishScreen(
    r: RunState,
    live: LiveRun,
    onSave: (Int, Set<BodyArea>) -> Unit,
    onBack: (() -> Unit)?,
    onDiscard: () -> Unit,
) {
    var rpe by rememberSaveable(r.id) { mutableIntStateOf(5) }
    var pain by remember(r.id) { mutableStateOf(emptySet<BodyArea>()) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    val preview = remember(r, rpe, pain) { RunLog.of(RunCoach.end(r, System.currentTimeMillis()), rpe, pain, live.kcal) }
    val score = remember(preview) { RunScoring.score(preview) }
    ScreenColumn {
        Title(if (r.finished) "Koniec biegu" else "Zakończyć bieg?")
        Body(
            listOfNotNull(
                Labels.minutes((preview.durationMin)),
                preview.distanceM?.let { "%.2f km".format(Locale.ROOT, it / 1000).replace('.', ',') },
                preview.avgHr?.let { "śr. ♥ $it" },
                live.kcal?.let { "$it kcal" },
            ).joinToString(" · "),
        )
        Body("Bieg ${clock(preview.runSec)}" + if (preview.walkBreaks > 0) " · marsz ${preview.walkBreaks}× ${clock(preview.walkBreakSec)}" else "")
        Label("Ocena wykonania ${score.execution}/100" + (score.hrControl?.let { " · tętno w normie $it%" } ?: ""))
        Label("Jak ciężko było?")
        Stepper(rpe, 1..10, { rpe = it })
        Body(Labels.rpe(rpe))
        Label("Coś boli? (zaznacz)")
        ToggleGrid(PAIN_AREAS, pain, ::painLabel) { a -> pain = if (a in pain) pain - a else pain + a }
        WideButton("Zapisz", { onSave(rpe, pain) }, secondary = if (pain.isEmpty()) "nic nie boli" else null)
        onBack?.let { WideButton("Wróć do biegu", it, tonal = true) }
        if (confirmDiscard) {
            WideButton("Na pewno wyrzucić?", onDiscard, secondary = "bieg nie zostanie zapisany", tonal = true)
        } else {
            WideButton("Wyrzuć bieg", { confirmDiscard = true }, tonal = true)
        }
    }
}

private const val SERVICE_STALE_MS = 3_500L

private fun painLabel(a: BodyArea): String = when (a) {
    BodyArea.LOWER_BACK -> "Lędźwie"
    BodyArea.KNEES -> "Kolana"
    BodyArea.CALVES -> "Łydki"
    BodyArea.ANKLES -> "Kostki/stopy"
    BodyArea.THIGHS -> "Uda"
    else -> a.name
}

private fun clock(sec: Int): String {
    val h = sec / 3600
    val m = (sec % 3600) / 60
    val s = sec % 60
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%d:%02d", m, s)
}
