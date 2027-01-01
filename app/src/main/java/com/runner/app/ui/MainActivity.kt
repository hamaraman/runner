package com.runner.app.ui

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsRun
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.Settings
import com.runner.app.ui.settings.SettingsScreen
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.activity.compose.BackHandler
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import com.runner.app.R
import com.google.android.gms.ads.MobileAds
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.runner.app.CrashReport
import com.runner.app.RunnerApp
import com.runner.app.ui.plan.PlanScreen
import com.runner.app.ui.race.RaceScreen
import com.runner.app.ui.run.AllRoutesScreen
import com.runner.app.ui.run.CoverRunScreen
import androidx.compose.ui.platform.LocalConfiguration
import com.runner.app.ui.run.RunDetailScreen
import com.runner.app.ui.run.RunScreen
import com.runner.app.ui.run.ShoesScreen
import com.runner.app.ui.theme.RunnerTheme
import com.runner.app.ui.theme.ThemeMode

class MainActivity : ComponentActivity() {
    private val adsReady = mutableStateOf(false)
    private val privacyOptionsRequired = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val themeName by (application as RunnerApp).container.themeMode.state.collectAsStateWithLifecycle()
            val themeMode = ThemeMode.fromName(themeName)
            val isDark = when (themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            LaunchedEffect(isDark) {
                val style = if (isDark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            RunnerTheme(themeMode = themeMode) {
                CrashReport()
                UpdateCheck()
                ReviewPrompt()
                RunnerNav(
                    adsReady = adsReady.value,
                    onPrivacyOptions = if (privacyOptionsRequired.value) {
                        { UserMessagingPlatform.showPrivacyOptionsForm(this) {} }
                    } else null,
                )
            }
        }

        // UMP: 필요한 지역(EEA·영국 등)에서만 동의 폼이 뜬다. 동의 결과와 상관없이 실패해도 앱은 그대로 동작.
        val consent = UserMessagingPlatform.getConsentInformation(this)
        consent.requestConsentInfoUpdate(
            this,
            ConsentRequestParameters.Builder().build(),
            {
                UserMessagingPlatform.loadAndShowConsentFormIfRequired(this) {
                    privacyOptionsRequired.value = consent.privacyOptionsRequirementStatus ==
                        ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED
                    startAds()
                }
            },
            { startAds() },
        )
        startAds() // 이전 세션에서 이미 동의했으면 바로 시작
    }

    // 앱을 켜 둔 채 날짜가 바뀌어도 돌아올 때 정리되도록 onResume에서 부른다
    override fun onResume() {
        super.onResume()
        (application as RunnerApp).container.expirePlan()
    }

    private fun startAds() {
        if (adsReady.value || !UserMessagingPlatform.getConsentInformation(this).canRequestAds()) return
        MobileAds.initialize(this)
        adsReady.value = true
    }
}

private data class Tab(val route: String, val label: String, val icon: @Composable () -> ImageVector)

// 군인 모드(또는 지도 없는 앱)는 대회 탭이 없다. 훈련은 체력검정 3km 위주
private fun buildTabs(military: Boolean) = listOfNotNull(
    Tab("run", "러닝") { Icons.AutoMirrored.Filled.DirectionsRun },
    Tab("plan", "훈련") { Icons.Filled.CalendarMonth },
    Tab("shoes", "러닝화") { ImageVector.vectorResource(R.drawable.ic_shoe) },
    Tab("race", "대회") { Icons.Filled.EmojiEvents }.takeIf { !military },
    Tab("settings", "설정") { Icons.Filled.Settings },
)

@Composable
private fun RunnerNav(adsReady: Boolean, onPrivacyOptions: (() -> Unit)?) {
    // 플립 커버 화면 같은 작은 창에선 탭·광고 없이 러닝 화면만 띄운다 (가로로 눕힌 폰은 폭이 넓어서 제외)
    val config = LocalConfiguration.current
    if (config.screenWidthDp < 400 && config.screenHeightDp < 480) return CoverRunScreen()
    val container = rememberContainer()
    val militaryPref by container.militaryMode.state.collectAsStateWithLifecycle()
    val military = !com.runner.app.BuildConfig.HAS_MAP || militaryPref
    val tabs = remember(military) { buildTabs(military) }
    val nav = rememberNavController()
    val ad = if (adsReady) rememberNativeAd() else null
    // 탭 화면은 Pager에 계속 살려둔다. 탭마다 화면을 새로 만들면 첫 프레임이 길어 전환이 끊긴다.
    val pager = rememberPagerState { tabs.size }
    val scope = rememberCoroutineScope()
    var planRequest by remember { mutableStateOf<Pair<Int, String>?>(null) }
    LaunchedEffect(tabs.size) {
        // 설정 탭에서 군인 모드를 토글하면 탭 개수가 바뀌므로 설정 탭(마지막 탭)에 머무르도록 맞춘다
        if (pager.currentPage >= tabs.size) pager.scrollToPage(tabs.lastIndex)
    }
    fun goTab(page: Int) {
        nav.popBackStack("main", inclusive = false)
        scope.launch { pager.scrollToPage(page) }
    }
    BackHandler(pager.currentPage != 0) { goTab(0) }

    val context = LocalContext.current
    // 탭을 처음 열 때마다 그 탭의 코치마크를 한 번씩 보여준다
    var coachMarkPage by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(pager.currentPage, tabs.size) {
        val current = tabs.getOrNull(pager.currentPage)
        coachMarkPage = pager.currentPage.takeIf { current != null && current.route != "settings" && !context.coachMarkDone(it) }
    }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            bottomBar = {
                NavigationBar(Modifier.coachMarkTarget("coach_tabs")) {
                    tabs.forEachIndexed { i, tab ->
                        NavigationBarItem(
                            selected = pager.currentPage == i,
                            onClick = { goTab(i) },
                            icon = { Icon(tab.icon(), contentDescription = tab.label) },
                            label = { Text(tab.label) },
                        )
                    }
                }
            },
        ) { padding ->
            NavHost(
                nav,
                startDestination = "main",
                modifier = Modifier.padding(padding),
                enterTransition = { EnterTransition.None },
                exitTransition = { ExitTransition.None },
            ) {
                composable("main") {
                    HorizontalPager(pager, userScrollEnabled = false, beyondViewportPageCount = tabs.size - 1, key = { tabs.getOrNull(it)?.route ?: it }) { page ->
                        // NativeAd 하나는 뷰 하나에만 붙일 수 있어서 지금 보이는 탭에만 넘긴다. 위치는 탭마다 정한다
                        val pageAd = ad?.takeIf { pager.currentPage == page }
                        when (tabs.getOrNull(page)?.route) {
                            "run" -> RunScreen(onOpenRun = { id -> nav.navigate("run/$id") }, onOpenAllRoutes = { nav.navigate("routes") }, onOpenShoes = { goTab(2) }, visible = pager.currentPage == page, ad = pageAd)
                            // 대회에서 '훈련표 만들기'를 누를 때마다 새 폼으로 열리게 요청 번호로 키를 준다
                            "plan" -> key(planRequest) { PlanScreen(raceId = planRequest?.second, ad = pageAd) }
                            "shoes" -> ShoesScreen(pageAd)
                            "settings" -> SettingsScreen(onPrivacyOptions = onPrivacyOptions, ad = pageAd)
                            else -> RaceScreen(ad = pageAd, onMakePlan = { raceId ->
                                planRequest = (planRequest?.first ?: 0) + 1 to raceId
                                goTab(1)
                            })
                        }
                    }
                }
                composable("routes") { AllRoutesScreen(onBack = { nav.popBackStack() }) }
                composable("run/{id}", arguments = listOf(navArgument("id") { type = NavType.StringType })) {
                    RunDetailScreen(id = it.arguments?.getString("id").orEmpty(), onBack = { nav.popBackStack() })
                }
            }
        }
        coachMarkPage?.let { page ->
            CoachMarkOverlay(page = page, military = military, onFinished = { coachMarkPage = null })
        }
    }
}
