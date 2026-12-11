package com.runner.app.ui.run

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.runner.core.TrackPoint

/** 지도 없는 빌드(nomap): 지도 자리를 아무것도 그리지 않는다. GPS 기록 자체는 그대로 남는다. */
@Suppress("UNUSED_PARAMETER")
@Composable
fun RouteMap(points: List<TrackPoint>, modifier: Modifier = Modifier, follow: Boolean = false, markers: Boolean = true, joinSegments: Boolean = true) = Unit
