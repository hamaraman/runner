package com.runner.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import com.runner.core.CoachSettings
import com.runner.core.Crew
import com.runner.core.CrewEvent
import com.runner.core.Race
import com.runner.core.Records
import com.runner.core.RunRecord
import com.runner.core.Shoe
import com.runner.core.TrainingPlan
import com.runner.core.TrainingPlanGenerator
import com.runner.core.Workout
import com.runner.core.WorkoutType
import com.runner.core.markRun
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.builtins.nullable

/** 앱 전역 의존성 모음(수동 DI). */
class AppContainer(context: Context) {
    private val scope = CoroutineScope(SupervisorJob())
    private val dir = File(context.filesDir, "data").apply { mkdirs() }
    private val photoDir = File(context.filesDir, "shoe_photos").apply { mkdirs() }
    private val resolver = context.contentResolver
    private val appContext = context.applicationContext

    val runs = JsonStore(File(dir, "runs.json"), ListSerializer(RunRecord.serializer()), emptyList(), scope)
    val plan = JsonStore(File(dir, "plan.json"), TrainingPlan.serializer().nullable, null, scope)
    val races = JsonStore(File(dir, "races.json"), ListSerializer(Race.serializer()), emptyList(), scope)
    val crews = JsonStore(File(dir, "crews.json"), ListSerializer(Crew.serializer()), emptyList(), scope)
    val events = JsonStore(File(dir, "events.json"), ListSerializer(CrewEvent.serializer()), emptyList(), scope)
    val coach = JsonStore(File(dir, "coach.json"), CoachSettings.serializer(), CoachSettings(), scope)
    val shoes = JsonStore(File(dir, "shoes.json"), ListSerializer(Shoe.serializer()), emptyList(), scope)
    /** 주간 목표 거리(km). 0이면 목표 없음. */
    val weeklyGoalKm = JsonStore(File(dir, "goal.json"), Double.serializer(), 0.0, scope)
    /** 앱 테마(SYSTEM / LIGHT / DARK). */
    val themeMode = JsonStore(File(dir, "theme.json"), String.serializer(), "SYSTEM", scope)
    /** 군인 모드(GPS·지도 없이 걸음 센서로 기록, 체력검정 3km 훈련). */
    val militaryMode = JsonStore(File(dir, "military.json"), Boolean.serializer(), !com.runner.app.BuildConfig.HAS_MAP, scope)
    val isMilitary: Boolean get() = !com.runner.app.BuildConfig.HAS_MAP || militaryMode.value
    /** 방금 저장한 러닝 id. 러닝 화면이 신은 러닝화를 확인받고 비운다. 저장하지 않는다. */
    val justSaved = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    /** 진행 중인 러닝의 임시 저장본. 앱이 강제 종료돼도 다음 실행 때 살릴 수 있게 한다. */
    val draft = JsonStore(File(dir, "draft.json"), RunRecord.serializer().nullable, null, scope)

    /** 백업에 넣는 저장소. 진행 중 러닝(draft)은 뺀다. */
    private val backupStores = mapOf(
        "runs.json" to runs, "plan.json" to plan, "races.json" to races, "crews.json" to crews,
        "events.json" to events, "coach.json" to coach, "shoes.json" to shoes, "goal.json" to weeklyGoalKm,
    )

    /** 모든 기록과 신발 사진을 zip 하나로 쓴다. IO 스레드에서 부를 것. */
    fun exportBackup(out: OutputStream) = ZipOutputStream(out).use { zip ->
        backupStores.forEach { (name, store) ->
            zip.putNextEntry(ZipEntry(name))
            zip.write(store.toJson().toByteArray())
            zip.closeEntry()
        }
        photoDir.listFiles()?.forEach { f ->
            zip.putNextEntry(ZipEntry("shoe_photos/${f.name}"))
            f.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
    }

    /** 백업 zip으로 지금 데이터를 통째로 바꾼다. 파일이 하나라도 깨졌으면 아무것도 안 바꾸고 예외. IO 스레드에서 부를 것. */
    fun importBackup(input: InputStream) {
        val texts = mutableMapOf<String, String>()
        val photos = mutableMapOf<String, ByteArray>()
        ZipInputStream(input).use { zip ->
            generateSequence { zip.nextEntry }.forEach { e ->
                val photo = e.name.removePrefix("shoe_photos/")
                when {
                    e.name in backupStores -> texts[e.name] = zip.readBytes().decodeToString()
                    // 경로 조작(../) 막기: 사진은 우리가 만든 이름 형식만 받는다
                    e.name.startsWith("shoe_photos/") && PHOTO_NAME.matches(photo) -> photos[photo] = zip.readBytes()
                }
            }
        }
        require("runs.json" in texts) { "러너 백업 파일이 아니에요" }
        val apply = texts.map { (name, text) -> backupStores.getValue(name).prepare(text) }
        photoDir.listFiles()?.forEach { it.delete() }
        photos.forEach { (name, bytes) -> File(photoDir, name).writeBytes(bytes) }
        apply.forEach { it() }
    }

    /** 러닝을 저장하고 훈련표에 반영한다(같은 날 없으면 같은 주 미완료 운동). 새로 깬 개인 기록 이름을 돌려준다. */
    fun saveRun(run: RunRecord): List<String> {
        val newBests = Records.newBests(run, runs.value)
        val shoeId = run.shoeId ?: shoes.value.firstOrNull { !it.retired }?.id
        runs.update { listOf(run.copy(shoeId = shoeId)) + it }
        if (shoes.value.any { !it.retired }) justSaved.value = run.id
        scope.launch { HealthSync.write(appContext, listOf(run)) }
        scope.launch { SamsungHealthSync.write(appContext, listOf(run), coach.value.weightKg) }
        val day = Instant.ofEpochMilli(run.startedAtMs).atZone(ZoneId.systemDefault()).toLocalDate()
        plan.update { it?.markRun(day.toEpochDay()) }
        return newBests
    }

    /**
     * 대회를 추가하고, 가장 먼저 열리는 대회에 맞춰 훈련표를 자동으로 만든다.
     * 주간 거리는 최근 4주 기록 평균(없으면 15km), 주 4회 기준. 새로 만들었으면 그 대회를 돌려준다.
     */
    fun addRace(race: Race, today: LocalDate = LocalDate.now()): Race? {
        races.update { it + race }
        return autoPlan(today)
    }

    /** 대회를 지우고, 그 대회의 훈련표도 지운다. 남은 대회가 있으면 다음 대회로 다시 만들어 그 대회를 돌려준다. */
    fun deleteRace(race: Race, today: LocalDate = LocalDate.now()): Race? {
        races.update { list -> list.filterNot { it.id == race.id } }
        val p = plan.value
        if (p != null && p.raceDateEpochDay == race.dateEpochDay && p.raceName == race.name) plan.update { null }
        return autoPlan(today)
    }

    /** 대회일이 지난 훈련표를 지운다. 다음 대회가 있으면 그 대회로 새로 만든다. */
    fun expirePlan(today: LocalDate = LocalDate.now()) {
        val p = plan.value ?: return
        if (p.raceDateEpochDay >= today.toEpochDay()) return
        plan.update { null }
        autoPlan(today)
    }

    private fun autoPlan(today: LocalDate): Race? {
        val target = TrainingPlanGenerator.autoTarget(races.value, plan.value, today) ?: return null
        val since = today.minusDays(28).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val weeklyKm = runs.value.filter { it.startedAtMs >= since }.sumOf { it.distanceM } / 1000 / 4
        return runCatching {
            setPlan(
                TrainingPlanGenerator.generate(
                    TrainingPlanGenerator.Input(
                        goal = target.distance,
                        raceDate = LocalDate.ofEpochDay(target.dateEpochDay),
                        today = today,
                        currentWeeklyKm = weeklyKm.takeIf { it > 0 } ?: 15.0,
                        runsPerWeek = 4,
                        raceName = target.name,
                    ),
                ),
            )
            target
        }.getOrNull()
    }

    /** 새 훈련 계획을 저장하면서, 지금까지의 러닝 기록을 반영한다. */
    fun setPlan(p: TrainingPlan) {
        val zone = ZoneId.systemDefault()
        val runDays = runs.value.map { Instant.ofEpochMilli(it.startedAtMs).atZone(zone).toLocalDate().toEpochDay() }
        plan.update { runDays.sorted().fold(p) { acc, day -> acc.markRun(day) } }
    }

    /** 기록의 거리를 고친다(걸음 수로 잰 기록 보정). 걸음 수가 있으면 보폭도 다시 맞춰 다음 러닝부터 정확해진다. */
    fun correctRunDistance(runId: String, actualM: Double) {
        val run = runs.value.firstOrNull { it.id == runId } ?: return
        runs.update { list -> list.map { if (it.id == runId) it.copy(distanceM = actualM) else it } }
        com.runner.core.Stride.calibrate(actualM, run.steps)?.let { s -> coach.update { it.copy(strideM = s) } }
    }

    fun setRunShoe(runId: String, shoeId: String?) =
        runs.update { list -> list.map { if (it.id == runId) it.copy(shoeId = shoeId) else it } }

    /** 이 신발을 맨 앞(=기본 신발)으로 옮긴다. */
    fun selectShoe(id: String) = shoes.update { list -> list.sortedBy { it.id != id } }

    fun photoFile(name: String) = File(photoDir, name)
    fun shoePhoto(shoe: Shoe): File? = shoe.photo?.let(::photoFile)?.takeIf { it.exists() }

    /** 고른 사진을 긴 변 1024px JPEG로 줄여 앱 안에 복사한다(사진 선택기 URI는 나중에 못 읽는다). 실패하면 null. IO 스레드에서 부를 것. */
    fun importShoePhoto(uri: Uri): String? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1024) sample *= 2
        var bmp = resolver.openInputStream(uri)!!.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        }!!
        val degrees = when (resolver.openInputStream(uri)!!.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) }) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
        if (degrees != 0) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(degrees.toFloat()) }, true)
        val name = "${UUID.randomUUID()}.jpg"
        File(photoDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        name
    }.getOrNull()

    fun setShoePhoto(id: String, photo: String) {
        shoes.value.firstOrNull { it.id == id }?.let { shoePhoto(it)?.delete() }
        shoes.update { list -> list.map { if (it.id == id) it.copy(photo = photo) else it } }
    }

    /** 저장되지 않은 사진 파일(새 신발 등록을 취소한 경우 등)을 지운다. */
    fun discardShoePhoto(photo: String) = photoFile(photo).delete()

    fun deleteShoe(id: String) {
        shoes.value.firstOrNull { it.id == id }?.let { shoePhoto(it)?.delete() }
        shoes.update { list -> list.filterNot { it.id == id } }
        runs.update { list -> list.map { if (it.shoeId == id) it.copy(shoeId = null) else it } }
    }

    fun deleteRun(id: String) {
        runs.update { list -> list.filterNot { it.id == id } }
        scope.launch { HealthSync.delete(appContext, id) }
        scope.launch { SamsungHealthSync.delete(appContext, id) }
    }

    fun setWorkoutDone(epochDay: Long, done: Boolean) {
        plan.update { p ->
            p?.copy(weeks = p.weeks.map { w ->
                w.copy(workouts = w.workouts.map { wo ->
                    if (wo.dateEpochDay == epochDay && wo.type != WorkoutType.REST) {
                        wo.copy(done = done)
                    } else {
                        wo
                    }
                })
            })
        }
    }

    fun todayWorkout(p: TrainingPlan?, today: LocalDate = LocalDate.now()): Workout? =
        p?.weeks?.asSequence()?.flatMap { it.workouts }?.firstOrNull { it.dateEpochDay == today.toEpochDay() }

    fun deleteCrew(id: String) {
        crews.update { list -> list.filterNot { it.id == id } }
        events.update { list -> list.filterNot { it.crewId == id } }
    }

    private companion object {
        val PHOTO_NAME = Regex("""[A-Za-z0-9-]+\.jpg""")
    }
}
