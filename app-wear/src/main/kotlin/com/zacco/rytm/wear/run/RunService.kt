package com.zacco.rytm.wear.run

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.health.services.client.ExerciseUpdateCallback
import androidx.health.services.client.HealthServices
import androidx.health.services.client.data.Availability
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.DeltaDataType
import androidx.health.services.client.data.ExerciseConfig
import androidx.health.services.client.data.ExerciseLapSummary
import androidx.health.services.client.data.ExerciseType
import androidx.health.services.client.data.ExerciseUpdate
import androidx.health.services.client.data.LocationAvailability
import androidx.health.services.client.data.WarmUpConfig
import androidx.health.services.client.endExercise
import androidx.health.services.client.getCapabilities
import androidx.health.services.client.pauseExercise
import androidx.health.services.client.prepareExercise
import androidx.health.services.client.resumeExercise
import androidx.health.services.client.startExercise
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import com.zacco.rytm.domain.run.RunPlace
import com.zacco.rytm.domain.run.SegmentKind
import com.zacco.rytm.wear.MainActivity
import com.zacco.rytm.wear.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Usługa biegu: sesja Health Services (GPS, tętno, dystans, prędkość, kcal), co sekundę krok trenera,
 * komunikaty głosem i wibracją oraz „trwająca aktywność”, żeby po podniesieniu ręki wrócić do biegu.
 * Tryb przygotowania ([ACTION_PREPARE]) rozgrzewa GPS i tętno na ekranie startu.
 */
class RunService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var exerciseStarted = false
    private var ticker: Job? = null
    private var voice: CoachVoice? = null
    private var foreground = false
    private var stopping = false

    /** Kiedy ostatnio Health Services podało tętno; zapasowy czujnik włącza się, gdy milczy. */
    @Volatile private var lastHsHrMs = 0L
    @Volatile private var lastAnyHrMs = 0L
    private var sensorOn = false
    private var exerciseStartMs = 0L
    private var silenceReported = false

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val v = event.values.firstOrNull()?.roundToInt() ?: return
            if (v !in 35..230) return
            val now = System.currentTimeMillis()
            if (now - lastHsHrMs < HR_STALE_MS) return
            lastAnyHrMs = now
            RunStore.updateLive { it.copy(hr = v, hrFromSensor = true) }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private val callback = object : ExerciseUpdateCallback {
        override fun onExerciseUpdateReceived(update: ExerciseUpdate) {
            val m = update.latestMetrics
            val hr = m.getData(DataType.HEART_RATE_BPM).lastOrNull()?.value?.roundToInt()
            val speed = m.getData(DataType.SPEED).lastOrNull()?.value
            val distance = m.getData(DataType.DISTANCE_TOTAL)?.total
            val kcal = m.getData(DataType.CALORIES_TOTAL)?.total?.roundToInt()
            val cadence = m.getData(DataType.STEPS_PER_MINUTE).lastOrNull()?.value?.toInt()
            val info = update.exerciseStateInfo
            val paused = info.state.isPaused
            val now = System.currentTimeMillis()
            if (hr != null) {
                lastHsHrMs = now
                lastAnyHrMs = now
            }
            if (info.state.isEnded && !stopping && RunStore.current(this@RunService)?.finished == false) {
                val text = "Health Services przerwało trening (powód ${info.endReason}). Możliwe, że przejęła go inna aplikacja, np. Samsung Health. Tętno biorę z czujnika."
                RunStore.report(this@RunService, text)
                RunStore.updateLive { it.copy(hsProblem = "Trening przejęła inna aplikacja") }
                exerciseStarted = false
            }
            RunStore.onHsUpdate { l ->
                l.copy(
                    hr = hr ?: l.hr,
                    hrFromSensor = if (hr != null) false else l.hrFromSensor,
                    speedMps = speed ?: l.speedMps,
                    distanceM = distance ?: l.distanceM,
                    kcal = kcal ?: l.kcal,
                    cadence = cadence ?: l.cadence,
                    hsPaused = paused,
                )
            }
        }

        override fun onLapSummaryReceived(lapSummary: ExerciseLapSummary) = Unit
        override fun onRegistered() = Unit
        override fun onRegistrationFailed(throwable: Throwable) {
            Log.w(TAG, "Health Services: rejestracja nieudana", throwable)
            RunStore.report(this@RunService, "Health Services nie przyjęło połączenia: ${throwable.message}")
        }

        override fun onAvailabilityChanged(dataType: DataType<*, *>, availability: Availability) {
            if (availability is LocationAvailability) {
                val gps = when (availability) {
                    LocationAvailability.ACQUIRED_TETHERED, LocationAvailability.ACQUIRED_UNTETHERED -> GpsStatus.READY
                    LocationAvailability.ACQUIRING -> GpsStatus.SEARCHING
                    LocationAvailability.NO_GNSS, LocationAvailability.UNAVAILABLE -> GpsStatus.LOST
                    else -> GpsStatus.SEARCHING
                }
                RunStore.updateLive { it.copy(gps = gps) }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopRun()
                return START_NOT_STICKY
            }
            ACTION_PREPARE -> {
                scope.launch { prepare(intent.getBooleanExtra(EXTRA_OUTDOOR, true)) }
                return START_NOT_STICKY
            }
        }
        val run = RunStore.current(this)
        if (run == null || run.finished) {
            stopSelf()
            return START_NOT_STICKY
        }
        stopping = false
        // Bez powiadomienia na pierwszym planie system może uśpić usługę przy zgaszonym ekranie,
        // ale trener i tak działa, dopóki może; problem widać na ekranie biegu.
        if (!foreground) goForeground(run.settings.place == RunPlace.OUTDOOR)
        if (voice == null) voice = CoachVoice(this)
        if (!exerciseStarted) {
            exerciseStarted = true
            scope.launch { startOrResumeExercise() }
        }
        if (ticker?.isActive != true) {
            startTicker()
            watchPause()
        }
        return START_STICKY
    }

    private fun hasLocation() = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun goForeground(outdoor: Boolean): Boolean = runCatching {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Bieg", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            this, 1,
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_SCREEN, MainActivity.SCREEN_RUN)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val title = RunStore.current(this)?.plan?.title ?: "Bieg"
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_workout)
            .setContentTitle(title)
            .setContentText("Bieg trwa")
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_WORKOUT)
            .setContentIntent(open)
        OngoingActivity.Builder(applicationContext, NOTIFICATION_ID, builder)
            .setStaticIcon(R.drawable.ic_workout)
            .setTouchIntent(open)
            .setStatus(Status.Builder().addTemplate(title).build())
            .build()
            .apply(applicationContext)
        val location = outdoor && hasLocation()
        val health = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH else 0
        val loc = if (location) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
        // Kolejno: zdrowie + lokalizacja, samo zdrowie, sama lokalizacja. Brak jednej zgody nie może zatrzymać biegu.
        val types = listOf(health or loc, health, loc).filter { it != 0 || Build.VERSION.SDK_INT < 34 }.distinct()
        var error: Throwable? = null
        for (type in types) {
            val ok = runCatching { ServiceCompat.startForeground(this, NOTIFICATION_ID, builder.build(), type) }
                .onFailure { error = it }
                .isSuccess
            if (ok) {
                foreground = true
                if (error != null) RunStore.report(this, "Usługa biegu ruszyła w okrojonym trybie: ${error?.message}")
                return@runCatching true
            }
        }
        RunStore.report(this, "Usługa biegu nie przeszła na pierwszy plan: ${error?.message}. Trzymaj ekran włączony.")
        false
    }.getOrElse {
        RunStore.report(this, "Usługa biegu nie przeszła na pierwszy plan: ${it.message}")
        false
    }

    /** Ekran startu: rozgrzewa GPS i tętno, żeby pierwsze metry miały dobre dane. */
    private suspend fun prepare(outdoor: Boolean) {
        runCatching {
            val client = HealthServices.getClient(this).exerciseClient
            client.setUpdateCallback(callback)
            val type = exerciseType(outdoor)
            val gps = outdoor && hasLocation()
            RunStore.updateLive { it.copy(gps = if (gps) GpsStatus.SEARCHING else GpsStatus.OFF) }
            val data = buildSet<DeltaDataType<*, *>> {
                add(DataType.HEART_RATE_BPM)
                if (gps) add(DataType.LOCATION)
            }
            client.prepareExercise(WarmUpConfig(type, data))
        }.onFailure { RunStore.report(this, "Nie rozgrzano czujników: ${it.message}") }
    }

    private suspend fun exerciseTypeSupported(type: ExerciseType): ExerciseType {
        val caps = HealthServices.getClient(this).exerciseClient.getCapabilities()
        return if (type in caps.supportedExerciseTypes) type else ExerciseType.RUNNING
    }

    private fun exerciseType(outdoor: Boolean) = if (outdoor) ExerciseType.RUNNING else ExerciseType.RUNNING_TREADMILL

    private suspend fun startOrResumeExercise() {
        runCatching {
            val client = HealthServices.getClient(this).exerciseClient
            client.setUpdateCallback(callback)
            val run = RunStore.current(this) ?: return
            // Po restarcie procesu nasz trening w Health Services zwykle nadal trwa: podpinamy się i czekamy na dane.
            // Gdy przez chwilę nic nie przychodzi, trening wystartujemy od nowa (dystans liczy się przyrostami, więc się nie zeruje).
            if (RunStore.hsStartedFor(this) == run.id) {
                val before = RunStore.updates
                delay(RESUME_WAIT_MS)
                if (RunStore.updates != before) {
                    exerciseStartMs = System.currentTimeMillis()
                    return
                }
            }
            val outdoor = run.settings.place == RunPlace.OUTDOOR
            val type = exerciseTypeSupported(exerciseType(outdoor))
            val caps = client.getCapabilities().getExerciseTypeCapabilities(type)
            val wanted = setOf(
                DataType.HEART_RATE_BPM, DataType.CALORIES_TOTAL, DataType.DISTANCE_TOTAL, DataType.SPEED, DataType.STEPS_PER_MINUTE,
            )
            val gps = outdoor && hasLocation()
            client.startExercise(
                ExerciseConfig.builder(type)
                    .setDataTypes(wanted.filter { it in caps.supportedDataTypes }.toSet())
                    .setIsAutoPauseAndResumeEnabled(run.settings.autoPause && caps.supportsAutoPauseAndResume)
                    .setIsGpsEnabled(gps)
                    .build(),
            )
            RunStore.markHsStarted(this, run.id)
            exerciseStartMs = System.currentTimeMillis()
            RunStore.updateLive { it.copy(hsProblem = null) }
            if (!gps) RunStore.updateLive { it.copy(gps = GpsStatus.OFF) }
        }.onFailure {
            exerciseStarted = false
            exerciseStartMs = System.currentTimeMillis()
            RunStore.report(this, "Nie wystartował trening w Health Services: ${it.message}. Tętno biorę z czujnika, dystansu nie będzie.")
            RunStore.updateLive { l -> l.copy(hsProblem = "Health Services nie działa") }
        }
    }

    /** Co sekundę krok trenera i odegranie komunikatów. */
    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                RunStore.tick(this@RunService)
                watchHeartRate()
                val run = RunStore.current(this@RunService)
                RunStore.takeCues().forEach { voice?.play(it, run?.settings?.voice != false) }
                if (run == null) break
                delay(1000)
            }
        }
    }

    /**
     * Pilnuje tętna: gdy Health Services milczy, włącza zapasowy czujnik tętna,
     * a stare tętno (bez nowych danych) gasi, żeby trener nie decydował na jego podstawie.
     */
    private fun watchHeartRate() {
        val now = System.currentTimeMillis()
        val hsSilent = now - lastHsHrMs > HR_STALE_MS && exerciseStartMs > 0 && now - exerciseStartMs > HR_STALE_MS
        if (hsSilent && !sensorOn) startSensor()
        if (!hsSilent && sensorOn) stopSensor()
        if (lastAnyHrMs > 0 && now - lastAnyHrMs > HR_DROP_MS && RunStore.live().value.hr != null) {
            RunStore.updateLive { it.copy(hr = null) }
        }
        if (!silenceReported && exerciseStartMs > 0 && now - exerciseStartMs > 30_000 && RunStore.updates == 0L) {
            silenceReported = true
            RunStore.report(this, "Health Services nie przysyła danych od 30 s (tętno, dystans).")
            RunStore.updateLive { it.copy(hsProblem = it.hsProblem ?: "Brak danych z Health Services") }
        }
    }

    private fun startSensor() {
        if (!RunChecks.hasHeartRate(this)) {
            if (!sensorOn) {
                sensorOn = true // nie próbujemy co sekundę
                RunStore.report(this, "Brak zgody na tętno: nadaj ją w ustawieniach aplikacji Rytm na zegarku.")
            }
            return
        }
        val sm = getSystemService(SensorManager::class.java)
        val sensor = sm?.getDefaultSensor(Sensor.TYPE_HEART_RATE)
        sensorOn = true
        if (sm == null || sensor == null) {
            RunStore.report(this, "Zegarek nie udostępnia czujnika tętna innym aplikacjom.")
            return
        }
        runCatching { sm.registerListener(sensorListener, sensor, SensorManager.SENSOR_DELAY_NORMAL) }
            .onFailure { RunStore.report(this, "Czujnik tętna niedostępny: ${it.message}") }
    }

    private fun stopSensor() {
        sensorOn = false
        runCatching { getSystemService(SensorManager::class.java)?.unregisterListener(sensorListener) }
    }

    /** Pauza z ekranu wstrzymuje też Health Services (czas, dystans, kcal). */
    private fun watchPause() {
        scope.launch {
            RunStore.observe(this@RunService).map { it?.paused }.distinctUntilChanged().collect { paused ->
                if (paused == null) return@collect
                runCatching {
                    val client = HealthServices.getClient(this@RunService).exerciseClient
                    if (paused) client.pauseExercise() else client.resumeExercise()
                }
            }
        }
    }

    private fun stopRun() {
        stopping = true
        stopSensor()
        scope.launch {
            runCatching { HealthServices.getClient(this@RunService).exerciseClient.endExercise() }
                .onFailure { Log.i(TAG, "Health Services: nie zakończono (${it.message})") }
            exerciseStarted = false
            ticker?.cancel()
            voice?.shutdown()
            voice = null
            if (foreground) ServiceCompat.stopForeground(this@RunService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        stopSensor()
        voice?.shutdown()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "RytmRun"
        private const val CHANNEL = "run"
        private const val NOTIFICATION_ID = 43
        const val ACTION_STOP = "com.zacco.rytm.wear.run.STOP"
        const val ACTION_PREPARE = "com.zacco.rytm.wear.run.PREPARE"
        const val EXTRA_OUTDOOR = "outdoor"
        private const val RESUME_WAIT_MS = 8_000L
        private const val HR_STALE_MS = 10_000L
        private const val HR_DROP_MS = 20_000L

        /**
         * Start z ekranu (aplikacja na wierzchu): zwykłe startService, bo przy startForegroundService
         * nieudane przejście na pierwszy plan kończy się zamknięciem aplikacji przez system.
         */
        fun start(context: Context) {
            val intent = Intent(context, RunService::class.java)
            runCatching { context.startService(intent) }
                .recoverCatching { context.startForegroundService(intent) }
                .onFailure { RunStore.report(context, "Nie uruchomiono usługi biegu: ${it.message}") }
        }

        fun prepare(context: Context, outdoor: Boolean) {
            runCatching { context.startService(Intent(context, RunService::class.java).setAction(ACTION_PREPARE).putExtra(EXTRA_OUTDOOR, outdoor)) }
        }

        fun stop(context: Context) {
            runCatching { context.startService(Intent(context, RunService::class.java).setAction(ACTION_STOP)) }
        }

        /** Krótki opis fazy do powiadomienia i kafelka. */
        fun phaseLabel(kind: SegmentKind?): String = when (kind) {
            SegmentKind.WARMUP -> "Rozgrzewka"
            SegmentKind.RUN -> "Bieg"
            SegmentKind.WALK -> "Marsz"
            SegmentKind.COOLDOWN -> "Schłodzenie"
            null -> "Koniec"
        }
    }
}
