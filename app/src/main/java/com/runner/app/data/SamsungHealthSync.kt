package com.runner.app.data

import android.app.Activity
import android.content.Context
import android.os.Build
import android.util.Log
import com.runner.core.RunRecord
import com.runner.core.kcal
import com.samsung.android.sdk.health.data.HealthDataService
import com.samsung.android.sdk.health.data.data.HealthDataPoint
import com.samsung.android.sdk.health.data.data.entries.ExerciseLocation
import com.samsung.android.sdk.health.data.data.entries.ExerciseSession
import com.samsung.android.sdk.health.data.permission.AccessType
import com.samsung.android.sdk.health.data.permission.Permission
import com.samsung.android.sdk.health.data.request.DataType
import com.samsung.android.sdk.health.data.request.DataTypes
import com.samsung.android.sdk.health.data.request.IdFilter
import java.time.Duration
import java.time.Instant

/**
 * 러닝 기록을 삼성 헬스에 직접 쓴다. 삼성 헬스는 Health Connect의 다른 앱 운동 기록을 안 가져가서 따로 필요하다.
 * 배포 빌드는 삼성 파트너 승인(패키지+서명 등록) 후에만 동작하고, 그 전엔 삼성 헬스 개발자 모드에서만 된다.
 */
object SamsungHealthSync {
    private const val SHEALTH = "com.sec.android.app.shealth"
    private val permissions = setOf(Permission.of(DataTypes.EXERCISE, AccessType.WRITE))
    private val locationPermission = Permission.of(DataTypes.EXERCISE_LOCATION, AccessType.WRITE)
    private val stepsPermission = Permission.of(DataTypes.STEPS, AccessType.READ)

    /** 삼성 헬스 client_data_id 길이 제한(36자 이하)에 맞게 하이픈을 빼서 32자 이하로 만든다. */
    private fun clientId(runId: String) = runId.replace("-", "").take(32)

    /** 삼성 헬스의 오늘 걸음 수 (폰·워치 합계). 권한이 없거나 실패하면 null. */
    suspend fun todaySteps(context: Context): Long? = if (!available(context)) null else runCatching {
        val store = HealthDataService.getStore(context)
        if (stepsPermission !in store.getGrantedPermissions(setOf(stepsPermission))) return null
        val start = java.time.LocalDate.now().atStartOfDay()
        val request = DataType.StepsType.TOTAL.requestBuilder
            .setLocalTimeFilter(com.samsung.android.sdk.health.data.request.LocalTimeFilter.of(start, start.plusDays(1)))
            .build()
        store.aggregateData(request).dataList.firstOrNull()?.value ?: 0L
    }.onFailure { Log.w("SamsungHealth", "steps read failed", it) }.getOrNull()

    private val summaryPermission = Permission.of(DataTypes.ACTIVITY_SUMMARY, AccessType.READ)

    /** 삼성 헬스의 오늘 활동 칼로리(kcal). 권한이 없거나 실패하면 null. */
    suspend fun todayActiveKcal(context: Context): Float? = if (!available(context)) null else runCatching {
        val store = HealthDataService.getStore(context)
        if (summaryPermission !in store.getGrantedPermissions(setOf(summaryPermission))) return null
        val start = java.time.LocalDate.now().atStartOfDay()
        val request = DataType.ActivitySummaryType.TOTAL_ACTIVE_CALORIES_BURNED.requestBuilder
            .setLocalTimeFilter(com.samsung.android.sdk.health.data.request.LocalTimeFilter.of(start, start.plusDays(1)))
            .build()
        store.aggregateData(request).dataList.firstOrNull()?.value ?: 0f
    }.onFailure { Log.w("SamsungHealth", "calories read failed", it) }.getOrNull()

    /** SDK가 Android 10+만 지원하고, 삼성 헬스가 깔려 있어야 한다. */
    fun available(context: Context) = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
        runCatching { context.packageManager.getPackageInfo(SHEALTH, 0) }.isSuccess

    suspend fun granted(context: Context): Boolean = available(context) && runCatching {
        HealthDataService.getStore(context).getGrantedPermissions(permissions).containsAll(permissions)
    }.getOrDefault(false)

    /** 삼성 헬스 권한 창을 띄운다. 이미 있으면 바로 true. */
    suspend fun request(activity: Activity): Boolean = runCatching {
        val store = HealthDataService.getStore(activity)
        // 아직 승인되지 않은 선택 권한 때문에 전체 요청이 거절(2003)되지 않도록 단계적으로 요청한다
        val candidates = listOf(
            permissions + locationPermission + stepsPermission + summaryPermission,
            permissions + stepsPermission + summaryPermission,
            permissions + stepsPermission,
            permissions,
        )
        for (set in candidates) {
            val result = runCatching {
                store.getGrantedPermissions(set).containsAll(set) ||
                    store.requestPermissions(set, activity).containsAll(permissions)
            }
            if (result.isSuccess) return@runCatching result.getOrDefault(false)
            Log.w("SamsungHealth", "permission request failed for $set", result.exceptionOrNull())
        }
        false
    }.onFailure { Log.w("SamsungHealth", "permission failed", it) }.getOrDefault(false)

    /** 권한이 있으면 보내고 실패한 건수를 돌려준다. 같은 run.id는 지우고 다시 써서 중복되지 않는다. */
    suspend fun write(context: Context, runs: List<RunRecord>, weightKg: Int): Int {
        if (runs.isEmpty() || !granted(context)) return 0
        val store = HealthDataService.getStore(context)
        var failed = 0
        for (run in runs) {
            fun buildPoint(includeRoute: Boolean): HealthDataPoint {
                val start = Instant.ofEpochMilli(run.startedAtMs)
                val end = Instant.ofEpochMilli(maxOf(run.startedAtMs + run.durationSec * 1000, run.points.maxOfOrNull { it.timeMs } ?: 0) + 1)
                val route = if (!includeRoute) emptyList() else run.points.filter { it.timeMs >= run.startedAtMs }.map {
                    ExerciseLocation.of(Instant.ofEpochMilli(it.timeMs), it.lng.toFloat(), it.lat.toFloat(), it.altM?.toFloat(), it.accuracyM)
                }
                val session = ExerciseSession.builder()
                    .setStartTime(start).setEndTime(end)
                    .setDuration(Duration.ofSeconds(run.durationSec))
                    .setExerciseType(DataType.ExerciseType.PredefinedExerciseType.RUNNING)
                    .setDistance(run.distanceM.toFloat())
                    .setCalories(run.kcal(weightKg).toFloat())
                    .apply {
                        if (run.steps > 0) {
                            setCount(run.steps).setCountType(DataType.ExerciseType.CountType.STRIDE)
                            if (run.durationSec > 0) setMeanCadence(run.steps * 60f / run.durationSec)
                        }
                    }
                    .apply { if (route.isNotEmpty()) setRoute(route) }
                    .apply { if (run.memo.isNotBlank()) setComment(run.memo) }
                    .build()
                return HealthDataPoint.builder()
                    .setStartTime(start, null).setEndTime(end, null)
                    .setClientDataId(clientId(run.id))
                    .addFieldData(DataType.ExerciseType.EXERCISE_TYPE, DataType.ExerciseType.PredefinedExerciseType.RUNNING)
                    .addFieldData(DataType.ExerciseType.SESSIONS, listOf(session))
                    .build()
            }
            runCatching { remove(context, run.id) } // 다시 보내기 때 중복 방지 (없으면 무시)
            val hasRoute = run.points.any { it.timeMs >= run.startedAtMs }
            val insertResult = runCatching {
                store.insertData(DataTypes.EXERCISE.insertDataRequestBuilder.addData(buildPoint(hasRoute)).build())
            }
            val finalResult = if (insertResult.isFailure && hasRoute) {
                Log.w("SamsungHealth", "insert with route failed for run ${run.id}, retrying without route", insertResult.exceptionOrNull())
                runCatching {
                    store.insertData(DataTypes.EXERCISE.insertDataRequestBuilder.addData(buildPoint(false)).build())
                }
            } else insertResult
            finalResult.onFailure {
                Log.w("SamsungHealth", "insert failed for run ${run.id}", it)
                failed++
            }
        }
        return failed
    }

    /** 앱에서 지운 기록은 삼성 헬스에서도 지운다. */
    suspend fun delete(context: Context, runId: String) {
        if (granted(context)) runCatching { remove(context, runId) }.onFailure { Log.w("SamsungHealth", "delete failed for run $runId", it) }
    }

    private suspend fun remove(context: Context, runId: String) =
        HealthDataService.getStore(context).deleteData(
            DataTypes.EXERCISE.deleteDataRequestBuilder.setIdFilter(IdFilter.fromClientDataId(clientId(runId))).build()
        )
}
