package com.runner.core

/** GPS 없이 걸음 수로 거리를 재는 계산 (지도 없는 앱). 거리 = 걸음 수 × 보폭. */
object Stride {
    /** 보정 전 기본 보폭(m). 성인 달리기 평균쯤. */
    const val DEFAULT_M = 1.0

    /** 실제 거리와 그때 걸음 수로 보폭을 다시 구한다. 걸음이 너무 적거나 말이 안 되는 값이면 null. */
    fun calibrate(actualM: Double, steps: Int): Double? =
        if (steps < 100) null else (actualM / steps).takeIf { it in 0.4..2.2 }
}

/** 최근 [windowMs] 동안의 (시각, 누적 거리) 표본으로 현재 페이스(초/km)를 구한다. */
class StepPace(private val windowMs: Long = 60_000) {
    private val samples = ArrayDeque<Pair<Long, Double>>()

    fun add(timeMs: Long, totalM: Double) {
        samples.addLast(timeMs to totalM)
        while (samples.first().first < timeMs - windowMs) samples.removeFirst()
    }

    fun reset() = samples.clear()

    fun recentPaceSec(): Double? {
        if (samples.size < 2) return null
        val (t0, d0) = samples.first()
        val (t1, d1) = samples.last()
        val sec = (t1 - t0) / 1000.0
        val dist = d1 - d0
        if (sec < 20 || dist < 30) return null
        return sec / (dist / 1000.0)
    }
}
