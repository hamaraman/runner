package com.runner.app.tracking

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.runner.app.BuildConfig
import com.runner.app.R
import com.runner.app.RunnerApp
import com.runner.app.ui.MainActivity
import com.runner.core.AutoPauseDetector
import com.runner.core.CoachSettings
import com.runner.core.Geo
import com.runner.core.GuideSteps
import com.runner.core.GuideTracker
import com.runner.core.IntRange2
import com.runner.core.IntervalPrograms
import com.runner.core.IntervalStep
import com.runner.core.KmSplitTracker
import com.runner.core.PaceAlertPolicy
import com.runner.core.TargetPace
import com.runner.core.VoiceText
import com.runner.core.Pace
import com.runner.core.RunRecord
import com.runner.core.StepPace
import com.runner.core.TrackPoint
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 화면이 꺼져도 GPS 기록을 계속하는 포그라운드 서비스.
 * UI는 [TrackingState]를 구독하고, 이 서비스에 ACTION_* 인텐트로 명령한다.
 */
class RunTrackingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var locationClient: FusedLocationProviderClient
    private lateinit var voice: VoiceCoach
    private var timerJob: Job? = null

    /** 일시정지 전까지 누적된 움직인 시간 */
    private var accumulatedMs = 0L
    private var segmentStartedAt = 0L
    private var segment = 0
    private var lastAccepted: TrackPoint? = null
    private var runId = ""

    // 코칭
    private var settings = CoachSettings()
    private var splitTracker = KmSplitTracker()
    private var paceAlert: PaceAlertPolicy? = null
    private val autoPause = AutoPauseDetector()
    private var intervalSteps: List<IntervalStep>? = null
    private var intervalIndex = -1
    private var guide: GuideTracker? = null
    private var guideDay = 0L

    // 지도 없는 앱(nomap) 또는 군인 모드: GPS 대신 걸음 센서로 거리를 잰다. 거리 = 걸음 × 보폭
    private var useMap = BuildConfig.HAS_MAP
    private lateinit var sensorManager: SensorManager
    private var stepSensor: Sensor? = null
    private var lastStepCount: Float? = null
    private var lastStepAt = 0L
    private var stride = 1.0
    private val stepPace = StepPace()

    private val stepListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) = onSteps(event)
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.locations.forEach(::onLocation)
        }
    }

    private val container get() = (application as RunnerApp).container

    override fun onCreate() {
        super.onCreate()
        locationClient = LocationServices.getFusedLocationProviderClient(this)
        sensorManager = getSystemService(SensorManager::class.java)
        // 누적 걸음 센서가 더 정확하다. 없으면 걸음마다 오는 감지 센서
        stepSensor = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: sensorManager.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
        voice = VoiceCoach(this)
        createChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start(intent.getLongExtra(EXTRA_GUIDED_DAY, NO_DAY).takeIf { it != NO_DAY })
            ACTION_PAUSE -> pause()
            ACTION_RESUME -> resume()
            ACTION_STOP -> finish(save = true)
            ACTION_DISCARD -> finish(save = false)
        }
        return START_NOT_STICKY
    }

    private fun start(guidedDay: Long?) {
        // startForegroundService 후 5초 안에 반드시 호출해야 한다
        goForeground()
        if (TrackingState.state.value.status != TrackingStatus.IDLE) return
        accumulatedMs = 0L
        runId = UUID.randomUUID().toString()
        segment = 0
        lastAccepted = null
        segmentStartedAt = SystemClock.elapsedRealtime()

        useMap = !container.isMilitary
        settings = container.coach.value
        stride = settings.strideM
        stepPace.reset()
        splitTracker = KmSplitTracker()
        autoPause.reset()
        guide = guidedDay?.let(::guideFor)
        guideDay = guidedDay ?: 0L
        // 훈련 모드가 초보 인터벌보다 우선
        intervalSteps = if (guide != null) null else settings.intervalSession?.let { IntervalPrograms.beginner.getOrNull(it)?.steps }
        intervalIndex = -1
        // 인터벌은 구간마다 페이스가 달라 페이스 알림을 하지 않는다. 훈련 모드는 구간마다 목표를 바꾼다(updateGuide)
        val target = if (intervalSteps != null || guide != null) null else chooseTarget()
        paceAlert = target?.takeIf { settings.paceAlert }?.let { PaceAlertPolicy(it) }

        TrackingState.mutable.value = TrackingSnapshot(
            status = TrackingStatus.RUNNING,
            startedAtMs = System.currentTimeMillis(),
            waitingForGps = useMap,
            targetPace = target,
        )
        say(if (guide != null) "훈련을 시작합니다." else VoiceText.start(target))
        requestUpdates()
        startTimer()
    }

    /** 그날 훈련표 운동의 구간 트래커. 운동이 없거나 휴식일이면 null(일반 러닝). */
    private fun guideFor(day: Long): GuideTracker? {
        val plan = container.plan.value ?: return null
        val workout = plan.weeks.asSequence().flatMap { it.workouts }.firstOrNull { it.dateEpochDay == day } ?: return null
        return GuideSteps.forWorkout(plan, workout).takeIf { it.isNotEmpty() }?.let(::GuideTracker)
    }

    /** 오늘 훈련표의 운동에 맞는 목표 페이스, 없으면 수동 설정값. */
    private fun chooseTarget(): IntRange2? {
        val plan = container.plan.value
        val today = container.todayWorkout(plan)
        return TargetPace.forWorkout(today?.type, plan?.zones) ?: TargetPace.manual(settings.manualTargetPaceSec)
    }

    private fun pause() {
        val snap = TrackingState.state.value
        if (snap.status != TrackingStatus.RUNNING) return
        if (!snap.autoPaused) accumulatedMs += SystemClock.elapsedRealtime() - segmentStartedAt
        autoPause.reset()
        stopUpdates()
        timerJob?.cancel()
        TrackingState.mutable.update {
            it.copy(status = TrackingStatus.PAUSED, autoPaused = false, elapsedSec = accumulatedMs / 1000)
        }
        say("일시정지.")
        updateNotification()
        saveDraft()
    }

    private fun resume() {
        if (TrackingState.state.value.status != TrackingStatus.PAUSED) return
        startNewSegment()
        TrackingState.mutable.update { it.copy(status = TrackingStatus.RUNNING) }
        say("다시 시작합니다.")
        requestUpdates()
        startTimer()
    }

    private fun startNewSegment() {
        segment++
        lastAccepted = null
        stepPace.reset()
        segmentStartedAt = SystemClock.elapsedRealtime()
    }

    private fun finish(save: Boolean) {
        val snap = TrackingState.state.value
        if (snap.status == TrackingStatus.RUNNING && !snap.autoPaused) {
            accumulatedMs += SystemClock.elapsedRealtime() - segmentStartedAt
        }
        stopUpdates()
        timerJob?.cancel()
        container.draft.update { null }

        val durationSec = accumulatedMs / 1000
        // 너무 짧은 기록(1분 미만·50m 미만)은 저장하지 않음
        if (save && intervalSteps != null && intervalIndex == intervalSteps!!.size) advanceIntervalSession()
        intervalSteps = null
        val guideFinished = guide?.finished == true
        guide = null
        if (save && snap.status != TrackingStatus.IDLE && (durationSec >= 60 || snap.distanceM >= 50)) {
            if (guideFinished) container.setWorkoutDone(guideDay, true)
            val newBests = container.saveRun(
                RunRecord(
                    id = runId,
                    startedAtMs = snap.startedAtMs,
                    durationSec = durationSec,
                    distanceM = snap.distanceM,
                    points = snap.points,
                    steps = snap.steps,
                ),
            )
            say(VoiceText.finish(snap.distanceM, durationSec, Pace.secPerKm(snap.distanceM, durationSec)))
            if (newBests.isNotEmpty()) say("축하해요! ${newBests.joinToString(", ")} 개인 최고 기록을 세웠어요.")
        }
        TrackingState.mutable.value = TrackingSnapshot()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        // 종료 요약 음성이 끊기지 않도록 잠시 뒤에 서비스를 끝낸다(그 사이 새 러닝을 시작했으면 유지)
        scope.launch {
            delay(if (settings.voiceEnabled && save) 12_000L else 0L)
            if (TrackingState.state.value.status == TrackingStatus.IDLE) stopSelf()
        }
    }

    private fun stopUpdates() {
        locationClient.removeLocationUpdates(callback)
        sensorManager.unregisterListener(stepListener)
    }

    @SuppressLint("MissingPermission") // 권한은 UI에서 시작 전에 확인한다
    private fun requestUpdates() {
        if (!useMap) {
            lastStepCount = null // 일시정지 동안 걸은 걸음은 세지 않는다
            lastStepAt = SystemClock.elapsedRealtime()
            // 걸음 센서가 없는 폰이면 시간만 기록되고, 거리는 기록 상세에서 직접 입력한다
            stepSensor?.let { sensorManager.registerListener(stepListener, it, SensorManager.SENSOR_DELAY_FASTEST, 0) }
            return
        }
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 2_000L)
            .setMinUpdateIntervalMillis(1_000L)
            .build()
        try {
            locationClient.requestLocationUpdates(request, callback, Looper.getMainLooper())
        } catch (e: SecurityException) {
            Log.e(TAG, "Location permission missing", e)
            // 재개 중 권한이 꺼졌어도 지금까지 뛴 기록은 저장한다
            finish(save = true)
        }
    }

    private fun onLocation(location: Location) {
        if (TrackingState.state.value.status != TrackingStatus.RUNNING) return
        if (settings.autoPause && location.accuracy <= 25f && handleAutoPause(location)) return

        val point = TrackPoint(
            lat = location.latitude,
            lng = location.longitude,
            timeMs = location.time,
            accuracyM = location.accuracy,
            segment = segment,
            altM = if (location.hasAltitude()) location.altitude else null,
        )
        if (!Geo.isPlausible(lastAccepted, point)) return
        val added = lastAccepted?.let { Geo.distanceM(it, point) } ?: 0.0
        lastAccepted = point
        TrackingState.mutable.update {
            it.copy(points = it.points + point, distanceM = it.distanceM + added, waitingForGps = false)
        }
        announceSplits()
    }

    private fun onSteps(event: SensorEvent) {
        val added = if (event.sensor.type == Sensor.TYPE_STEP_COUNTER) {
            val total = event.values[0]
            val prev = lastStepCount.also { lastStepCount = total } ?: return // 첫 값은 기준점
            (total - prev).toInt()
        } else {
            1
        }
        if (added <= 0 || TrackingState.state.value.status != TrackingStatus.RUNNING) return
        lastStepAt = SystemClock.elapsedRealtime()
        if (TrackingState.state.value.autoPaused) {
            startNewSegment()
            TrackingState.mutable.update { it.copy(autoPaused = false) }
            say("다시 출발합니다.")
            updateNotification()
        }
        TrackingState.mutable.update { it.copy(steps = it.steps + added, distanceM = it.distanceM + added * stride) }
        stepPace.add(lastStepAt, TrackingState.state.value.distanceM)
        announceSplits()
    }

    /** 걸음이 10초 넘게 없으면 자동 일시정지 (지도 없는 앱). 다음 걸음에서 다시 출발한다(onSteps). */
    private fun checkStepAutoPause() {
        if (useMap || !settings.autoPause || stepSensor == null) return
        val snap = TrackingState.state.value
        if (snap.autoPaused || SystemClock.elapsedRealtime() - lastStepAt < 10_000) return
        accumulatedMs += (lastStepAt - segmentStartedAt).coerceAtLeast(0)
        TrackingState.mutable.update { it.copy(autoPaused = true, elapsedSec = accumulatedMs / 1000) }
        say("자동 일시정지.")
        updateNotification()
    }

    /** 자동 일시정지 처리. 멈춤 상태라 이 위치를 기록하지 말아야 하면 true. */
    private fun handleAutoPause(location: Location): Boolean {
        val nowElapsed = location.elapsedRealtimeNanos / 1_000_000
        val change = autoPause.feed(location.latitude, location.longitude, nowElapsed)
        when (change?.event) {
            AutoPauseDetector.Event.PAUSED -> {
                // 멈춘 것으로 판단되는 시점까지만 운동 시간으로 친다
                accumulatedMs += (change.atMs - segmentStartedAt).coerceAtLeast(0)
                TrackingState.mutable.update { it.copy(autoPaused = true, elapsedSec = accumulatedMs / 1000) }
                say("자동 일시정지.")
                updateNotification()
            }
            AutoPauseDetector.Event.RESUMED -> {
                startNewSegment()
                TrackingState.mutable.update { it.copy(autoPaused = false) }
                say("다시 출발합니다.")
                updateNotification()
            }
            null -> Unit
        }
        return autoPause.paused
    }

    private fun announceSplits() {
        if (!settings.kmAnnounce) return
        val s = TrackingState.state.value
        val elapsed = currentElapsedMs() / 1000
        splitTracker.update(s.distanceM, elapsed).forEach { split ->
            say(VoiceText.km(split, Pace.secPerKm(s.distanceM, elapsed)))
        }
    }

    private fun currentElapsedMs(): Long =
        if (TrackingState.state.value.autoPaused) accumulatedMs
        else accumulatedMs + SystemClock.elapsedRealtime() - segmentStartedAt

    private fun startTimer() {
        timerJob?.cancel()
        timerJob = scope.launch {
            var tick = 0
            while (isActive) {
                checkStepAutoPause()
                val elapsedMs = currentElapsedMs()
                val snap = TrackingState.state.value
                val current = when {
                    snap.autoPaused -> null
                    useMap -> Geo.recentPaceSec(snap.points)
                    else -> stepPace.recentPaceSec()
                }
                TrackingState.mutable.update { it.copy(elapsedSec = elapsedMs / 1000, currentPaceSec = current) }
                updateInterval(elapsedMs / 1000)
                updateGuide(elapsedMs / 1000)
                if (tick % 10 == 0 && !snap.autoPaused) checkPace(current, elapsedMs)
                if (tick % 5 == 0) updateNotification()
                if (tick % 10 == 9) saveDraft()
                tick++
                delay(1_000L)
            }
        }
    }

    /** 인터벌 구간이 바뀌면 음성·진동으로 알리고 화면 표시를 갱신한다. 끝나면 intervalIndex = steps.size. */
    private fun updateInterval(elapsedSec: Long) {
        val steps = intervalSteps ?: return
        if (intervalIndex == steps.size) return
        val pos = IntervalPrograms.at(steps, elapsedSec)
        val index = pos?.index ?: steps.size
        if (index != intervalIndex) {
            intervalIndex = index
            vibrate()
            say(if (pos == null) "인터벌 프로그램 완료! 수고했어요." else "${steps[index].label} ${VoiceText.duration(steps[index].sec.toLong())}.")
        }
        val text = pos?.let { "${steps[it.index].label} ${it.index + 1}/${steps.size} · ${Pace.formatDuration(it.remainingSec.toLong())} 남음" }
            ?: "인터벌 완료"
        TrackingState.mutable.update { it.copy(intervalText = text) }
    }

    /** 훈련 구간이 바뀌면 음성·진동으로 알리고, 페이스 알림 목표를 그 구간 것으로 바꾼다. */
    private fun updateGuide(elapsedSec: Long) {
        val g = guide ?: return
        val distanceM = TrackingState.state.value.distanceM
        val started = g.update(distanceM, elapsedSec)
        if (started.isNotEmpty()) {
            vibrate()
            started.forEach { i -> say(g.steps.getOrNull(i)?.let(VoiceText::guideStep) ?: VoiceText.GUIDE_DONE) }
            val pace = g.steps.getOrNull(g.index)?.pace
            paceAlert = pace?.takeIf { settings.paceAlert }?.let { PaceAlertPolicy(it) }
            TrackingState.mutable.update { it.copy(targetPace = pace) }
        }
        TrackingState.mutable.update { it.copy(intervalText = g.progressText(distanceM, elapsedSec)) }
    }

    /** 끝까지 마친 회차면 다음 회차로 넘긴다. 마지막 회차를 마치면 프로그램을 끈다. */
    private fun advanceIntervalSession() {
        container.coach.update { s ->
            val next = (s.intervalSession ?: return@update s) + 1
            s.copy(intervalSession = next.takeIf { it < IntervalPrograms.beginner.size })
        }
    }

    private fun vibrate() {
        @Suppress("DEPRECATION")
        getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(500, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    /** 지금까지의 기록을 임시 저장한다. 강제 종료 시 최대 10초 분량만 잃는다. */
    private fun saveDraft() {
        val s = TrackingState.state.value
        val ms = if (s.status == TrackingStatus.RUNNING) currentElapsedMs() else accumulatedMs
        container.draft.update { RunRecord(runId, s.startedAtMs, ms / 1000, s.distanceM, s.points, steps = s.steps) }
    }

    private fun checkPace(current: Double?, elapsedMs: Long) {
        val policy = paceAlert ?: return
        val target = TrackingState.state.value.targetPace ?: return
        policy.check(current, elapsedMs)?.let { say(VoiceText.paceAlert(it, target)) }
    }

    private fun say(text: String) {
        if (settings.voiceEnabled) voice.speak(text)
    }

    private fun goForeground() {
        val type = when {
            useMap && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            // 군인 모드 / 지도 없는 앱은 위치 권한을 쓰지 않고 걸음 센서(health) 타입으로 동작한다
            !useMap && Build.VERSION.SDK_INT >= 34 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
            else -> 0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type)
    }

    private fun updateNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification() = run {
        val s = TrackingState.state.value
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val title = when {
            s.status == TrackingStatus.PAUSED -> "일시정지됨"
            s.autoPaused -> "자동 일시정지"
            else -> "러닝 중"
        }
        val text = "%.2f km · %s · %s/km".format(
            s.distanceM / 1000, Pace.formatDuration(s.elapsedSec), Pace.format(Pace.secPerKm(s.distanceM, s.elapsedSec)),
        )
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_run)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
    }

    private fun createChannel() {
        val channel = NotificationChannel(CHANNEL_ID, "러닝 기록", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    override fun onDestroy() {
        stopUpdates()
        voice.shutdown()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "RunTrackingService"
        private const val CHANNEL_ID = "run_tracking"
        private const val NOTIFICATION_ID = 1

        const val ACTION_START = "com.runner.app.START"
        const val ACTION_PAUSE = "com.runner.app.PAUSE"
        const val ACTION_RESUME = "com.runner.app.RESUME"
        const val ACTION_STOP = "com.runner.app.STOP"
        const val ACTION_DISCARD = "com.runner.app.DISCARD"

        const val EXTRA_GUIDED_DAY = "com.runner.app.GUIDED_DAY"
        private const val NO_DAY = Long.MIN_VALUE

        /** guidedDay: 훈련 시작으로 안내할 훈련표 운동의 날짜(epochDay). null이면 일반 러닝. */
        fun send(context: Context, action: String, guidedDay: Long? = null) {
            val intent = Intent(context, RunTrackingService::class.java).setAction(action)
            guidedDay?.let { intent.putExtra(EXTRA_GUIDED_DAY, it) }
            if (action == ACTION_START) {
                ContextCompat.startForegroundService(context, intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
