package com.runner.core

import kotlinx.serialization.Serializable

/** GPS로 받은 한 지점. */
@Serializable
data class TrackPoint(
    val lat: Double,
    val lng: Double,
    val timeMs: Long,
    val accuracyM: Float = 0f,
    /** 일시정지 후 재개하면 증가. 다른 구간끼리는 거리를 잇지 않는다. */
    val segment: Int = 0,
    /** GPS 고도(m). 기기가 주지 않으면 null. */
    val altM: Double? = null,
)

/** 완료된 러닝 1회 기록. */
@Serializable
data class RunRecord(
    val id: String,
    val startedAtMs: Long,
    val durationSec: Long,
    val distanceM: Double,
    val points: List<TrackPoint> = emptyList(),
    val memo: String = "",
    val shoeId: String? = null,
    /** 걸음 수로 거리를 잰 기록(지도 없는 앱)의 걸음 수. GPS 기록은 0. */
    val steps: Int = 0,
) {
    /** km당 초. 거리가 너무 짧으면 null. */
    val paceSecPerKm: Double? get() = Pace.secPerKm(distanceM, durationSec)
}

/** 러닝화. 목록 맨 앞의 현역 신발이 새 러닝에 자동으로 붙는다. */
@Serializable
data class Shoe(
    val id: String,
    val name: String,
    /** 앱 사용 전에 이미 달린 거리. */
    val baseKm: Double = 0.0,
    val retired: Boolean = false,
    /** 앱 내부에 복사해 둔 사진 파일 이름. */
    val photo: String? = null,
    /** 이 거리에 다다르면 교체를 권한다. 보통 600~800km. */
    val limitKm: Double = 700.0,
    /** 처음 신기 시작한 날. */
    val firstEpochDay: Long? = null,
)

/** 신발의 누적 마일리지(km). */
fun Shoe.totalKm(runs: List<RunRecord>): Double = baseKm + runs.filter { it.shoeId == id }.sumOf { it.distanceM } / 1000

enum class RaceDistance(val label: String, val km: Double) {
    /** 군 체력검정 3km 달리기 (지도 없는 앱에서만 고를 수 있다) */
    THREE_K("3km", 3.0),
    FIVE_K("5K", 5.0),
    TEN_K("10K", 10.0),
    HALF("하프", 21.0975),
    FULL("풀", 42.195),
}

/** 사용자가 등록한 대회. 날짜는 epochDay(LocalDate.toEpochDay) */
@Serializable
data class Race(
    val id: String,
    val name: String,
    val dateEpochDay: Long,
    val distance: RaceDistance,
    val location: String = "",
    val url: String = "",
    val registered: Boolean = false,
    val goalTimeSec: Long? = null,
    /** 대회가 끝난 뒤 적는 완주 기록. */
    val finishTimeSec: Long? = null,
    val memo: String = "",
)

@Serializable
data class Crew(
    val id: String,
    val name: String,
    val area: String,
    val description: String = "",
    val joined: Boolean = true,
)

/** 크루 번개/정기런 모임. */
@Serializable
data class CrewEvent(
    val id: String,
    val crewId: String,
    val title: String,
    val dateTimeMs: Long,
    val place: String,
    val distanceKm: Double,
    val paceSecPerKm: Int? = null,
    val attending: Boolean = false,
)

enum class WorkoutType(val label: String) {
    REST("휴식"),
    EASY("이지런"),
    LONG("장거리"),
    TEMPO("템포런"),
    INTERVAL("인터벌"),
    RACE("대회"),
}

@Serializable
data class Workout(
    val dateEpochDay: Long,
    val type: WorkoutType,
    val distanceKm: Double,
    val description: String,
    val done: Boolean = false,
)

@Serializable
data class TrainingWeek(
    val index: Int,
    val phase: String,
    val totalKm: Double,
    val workouts: List<Workout>,
)

@Serializable
data class TrainingPlan(
    val goal: RaceDistance,
    val raceDateEpochDay: Long,
    val raceName: String,
    val zones: PaceZones?,
    val weeks: List<TrainingWeek>,
)

/** 훈련 강도별 목표 페이스(초/km). */
@Serializable
data class PaceZones(
    val easy: IntRange2,
    val tempo: IntRange2,
    val interval: IntRange2,
    val race: Int,
)

/** 직렬화 가능한 정수 범위(느린 쪽이 max). */
@Serializable
data class IntRange2(val min: Int, val max: Int)

/**
 * 러닝 기록 하나를 훈련표에 반영한다.
 * 같은 날 운동이 남아 있으면 그걸, 없으면 같은 주의 가장 이른 미완료 운동(대회 제외)을 완료 처리한다.
 */
fun TrainingPlan.markRun(runDay: Long): TrainingPlan {
    fun open(w: Workout) = w.type != WorkoutType.REST && !w.done
    val week = weeks.firstOrNull { w -> w.workouts.isNotEmpty() && runDay in w.workouts.minOf { it.dateEpochDay }..w.workouts.maxOf { it.dateEpochDay } } ?: return this
    val target = week.workouts.firstOrNull { open(it) && it.dateEpochDay == runDay }
        ?: week.workouts.filter { open(it) && it.type != WorkoutType.RACE }.minByOrNull { it.dateEpochDay }
        ?: return this
    return copy(weeks = weeks.map { w ->
        if (w !== week) w else w.copy(workouts = w.workouts.map { if (it === target) it.copy(done = true) else it })
    })
}
