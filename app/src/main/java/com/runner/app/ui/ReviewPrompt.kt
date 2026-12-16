package com.runner.app.ui

import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import com.google.android.play.core.review.ReviewManagerFactory
import com.runner.app.RunnerApp
import kotlinx.coroutines.flow.map

/** 러닝이 새로 저장되고 누적 3회 이상이면 Play 인앱 리뷰를 띄운다. 실제 노출 횟수는 Play가 제한하고, 실패는 조용히 무시. */
@Composable
fun ReviewPrompt() {
    val activity = LocalContext.current as? Activity ?: return
    LaunchedEffect(Unit) {
        if (!activity.installedFromPlay()) return@LaunchedEffect
        val runs = (activity.application as RunnerApp).container.runs.state
        var last = -1
        runs.map { it.size }.collect { count ->
            // 늘었을 때만(새 러닝 저장). 첫 로드·삭제는 건너뛴다
            val added = last in 0 until count
            last = count
            if (!added || count < 3) return@collect
            runCatching {
                val manager = ReviewManagerFactory.create(activity)
                manager.launchReviewFlow(activity, manager.requestReviewFlow().await()).await()
            }
        }
    }
}
