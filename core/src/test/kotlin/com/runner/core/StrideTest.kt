package com.runner.core

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull

class StrideTest {
    @Test fun calibrate() {
        assertEquals(1.0, Stride.calibrate(400.0, 400)!!, 1e-9)
        assertNull(Stride.calibrate(400.0, 50)) // 걸음이 너무 적음
        assertNull(Stride.calibrate(5000.0, 400)) // 보폭 12.5m는 말이 안 됨
    }

    @Test fun recentPace() {
        val p = StepPace()
        assertNull(p.recentPaceSec())
        // 1초에 3m씩 2분 → 최근 1분만 보고 333초/km
        for (s in 0..120) p.add(s * 1000L, s * 3.0)
        assertEquals(1000.0 / 3, p.recentPaceSec()!!, 1.0)
        p.reset()
        assertNull(p.recentPaceSec())
    }
}
