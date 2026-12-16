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

    /** SDK가 Android 10+만 지원하고, 삼성 헬스가 깔려 있어야 한다. */
    fun available(context: Context) = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
        runCatching { context.packageManager.getPackageInfo(SHEALTH, 0) }.isSuccess

    suspend fun granted(context: Context): Boolean = available(context) && runCatching {
        HealthDataService.getStore(context).getGrantedPermissions(permissions).containsAll(permissions)
    }.getOrDefault(false)

    /** 삼성 헬스 권한 창을 띄운다. 이미 있으면 바로 true. */
    suspend fun request(activity: Activity): Boolean = runCatching {
        val store = HealthDataService.getStore(activity)
        store.getGrantedPermissions(permissions).containsAll(permissions) ||
            store.requestPermissions(permissions, activity).containsAll(permissions)
    }.onFailure { Log.w("SamsungHealth", "permission failed", it) }.getOrDefault(false)

    /** 권한이 있으면 보내고 실패한 건수를 돌려준다. 같은 run.id는 지우고 다시 써서 중복되지 않는다. */
    suspend fun write(context: Context, runs: List<RunRecord>, weightKg: Int): Int {
        if (runs.isEmpty() || !granted(context)) return 0
        val store = HealthDataService.getStore(context)
        var failed = 0
        for (run in runs) {
            val start = Instant.ofEpochMilli(run.startedAtMs)
            val end = Instant.ofEpochMilli(maxOf(run.startedAtMs + run.durationSec * 1000, run.points.maxOfOrNull { it.timeMs } ?: 0) + 1)
            val route = run.points.filter { it.timeMs >= run.startedAtMs }.map {
                ExerciseLocation.of(Instant.ofEpochMilli(it.timeMs), it.lng.toFloat(), it.lat.toFloat(), it.altM?.toFloat(), it.accuracyM)
            }
            val session = ExerciseSession.builder()
                .setStartTime(start).setEndTime(end)
                .setDuration(Duration.ofSeconds(run.durationSec))
                .setExerciseType(DataType.ExerciseType.PredefinedExerciseType.RUNNING)
                .setDistance(run.distanceM.toFloat())
                .setCalories(run.kcal(weightKg).toFloat())
                .apply { if (route.isNotEmpty()) setRoute(route) }
                .apply { if (run.memo.isNotBlank()) setComment(run.memo) }
                .build()
            val point = HealthDataPoint.builder()
                .setStartTime(start, null).setEndTime(end, null)
                .setClientDataId("run-${run.id}")
                .addFieldData(DataType.ExerciseType.EXERCISE_TYPE, DataType.ExerciseType.PredefinedExerciseType.RUNNING)
                .addFieldData(DataType.ExerciseType.SESSIONS, listOf(session))
                .build()
            runCatching {
                remove(context, run.id) // 다시 보내기 때 중복 방지
                store.insertData(DataTypes.EXERCISE.insertDataRequestBuilder.addData(point).build())
            }.onFailure {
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
            DataTypes.EXERCISE.deleteDataRequestBuilder.setIdFilter(IdFilter.fromClientDataId("run-$runId")).build()
        )
}
