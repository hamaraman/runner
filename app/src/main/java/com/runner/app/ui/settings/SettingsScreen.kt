package com.runner.app.ui.settings

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Alignment
import androidx.compose.material3.RadioButton
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.runner.app.ui.theme.ThemeMode
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.PermissionController
import com.runner.app.BuildConfig
import com.runner.app.data.HealthSync
import com.runner.app.data.SamsungHealthSync
import com.runner.app.tracking.TrackingState
import com.runner.app.tracking.TrackingStatus
import com.runner.app.ui.SectionTitle
import com.runner.app.ui.NativeAdCard
import com.runner.app.ui.rememberContainer
import com.runner.app.ui.run.CoachSettingsDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.time.LocalDate

@Composable
fun SettingsScreen(onPrivacyOptions: (() -> Unit)?, ad: com.google.android.gms.ads.nativead.NativeAd? = null) {
    val context = LocalContext.current
    val container = rememberContainer()
    val scope = rememberCoroutineScope()
    var showCoachSettings by remember { mutableStateOf(false) }
    var showThemeDialog by remember { mutableStateOf(false) }
    val themeName by container.themeMode.state.collectAsStateWithLifecycle()
    val themeMode = ThemeMode.fromName(themeName)
    val militaryMode by container.militaryMode.state.collectAsStateWithLifecycle()
    val tracking by TrackingState.state.collectAsStateWithLifecycle()
    var restoreUri by remember { mutableStateOf<Uri?>(null) }

    // 전체 백업: 시스템 저장 창으로 zip을 내보내고, 고른 zip으로 통째로 되돌린다
    fun backupJob(ok: String, fail: String, block: () -> Unit) = scope.launch {
        val success = withContext(Dispatchers.IO) { runCatching(block).isSuccess }
        Toast.makeText(context, if (success) ok else fail, Toast.LENGTH_SHORT).show()
    }
    val saveBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) backupJob("백업을 저장했어요", "백업에 실패했어요") {
            context.contentResolver.openOutputStream(uri)!!.use(container::exportBackup)
        }
    }
    val pickBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { restoreUri = it }

    // Health Connect: 권한을 받으면 지금까지 기록도 한 번에 보낸다 (이후엔 저장할 때마다 자동)
    var healthLinked by remember { mutableStateOf(false) }
    // PackageManager 조회라 매 recomposition마다 부르면 탭 전환이 끊긴다
    val healthAvailable = remember { HealthSync.available(context) }
    LaunchedEffect(Unit) { healthLinked = HealthSync.granted(context) }
    val healthPermission = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) { granted ->
        healthLinked = granted.containsAll(HealthSync.permissions)
        if (healthLinked && container.runs.value.isEmpty()) Toast.makeText(context, "연동됐어요. 보낼 기록은 아직 없어요", Toast.LENGTH_SHORT).show()
        else if (healthLinked) backupJob("기록 ${container.runs.value.size}개를 Health Connect로 보냈어요", "보내지 못했어요") {
            check(runBlocking { HealthSync.write(context, container.runs.value) } == 0)
        }
    }

    // 삼성 헬스: Health Connect의 운동 기록을 안 가져가서 직접 쓴다. 연동하면 지금까지 기록도 한 번에 보낸다
    val samsungAvailable = remember { SamsungHealthSync.available(context) }
    var samsungLinked by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { samsungLinked = SamsungHealthSync.granted(context) }
    fun linkSamsung() = scope.launch {
        val activity = context as? android.app.Activity ?: return@launch
        samsungLinked = SamsungHealthSync.request(activity)
        if (!samsungLinked) Toast.makeText(context, "삼성 헬스 연동을 못 했어요", Toast.LENGTH_SHORT).show()
        else {
            val runs = container.runs.value
            val failed = SamsungHealthSync.write(context, runs, container.coach.value.weightKg)
            // 삼성 헬스엔 오늘이 아니라 각 러닝 날짜에 들어가므로 기간을 알려준다
            val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyy.M.d")
            fun day(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).format(fmt)
            val range = runs.minOfOrNull { it.startedAtMs }?.let { from ->
                val to = runs.maxOf { it.startedAtMs }
                if (day(from) == day(to)) day(from) else "${day(from)}~${day(to)}"
            }
            val msg = when {
                failed > 0 -> "${runs.size - failed}개를 보냈고 ${failed}개는 보내지 못했어요"
                range == null -> "보낼 기록이 없어요"
                else -> "기록 ${runs.size}개를 삼성 헬스로 보냈어요\n삼성 헬스에서 $range 날짜에 표시돼요"
            }
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        SettingsGroup("러닝") {
            SettingsItem("코칭 설정", "음성 코칭 · 인터벌 신호 · 체중 · 보폭") { showCoachSettings = true }
            if (BuildConfig.HAS_MAP) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            if (tracking.status != TrackingStatus.IDLE) {
                                Toast.makeText(context, "러닝 중에는 모드를 바꿀 수 없어요", Toast.LENGTH_SHORT).show()
                            } else {
                                container.militaryMode.update { !it }
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("군인 모드", style = MaterialTheme.typography.titleMedium)
                        Text("GPS·지도 없이 걸음 센서로 기록 · 체력검정 3km 훈련", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        checked = militaryMode,
                        onCheckedChange = { checked ->
                            if (tracking.status != TrackingStatus.IDLE) {
                                Toast.makeText(context, "러닝 중에는 모드를 바꿀 수 없어요", Toast.LENGTH_SHORT).show()
                            } else {
                                container.militaryMode.update { checked }
                            }
                        },
                    )
                }
            }
        }
        SettingsGroup("화면") {
            SettingsItem("테마", themeMode.label) { showThemeDialog = true }
        }
        if (healthAvailable || samsungAvailable) SettingsGroup("연동") {
            if (healthAvailable) SettingsItem(
                "Health Connect",
                if (healthLinked) "연동됨 · 눌러서 기록 다시 보내기" else "눌러서 연동하기",
            ) { healthPermission.launch(HealthSync.permissions) } // 이미 연동됐으면 권한 창 없이 바로 결과가 와서 전체 기록을 다시 보낸다
            if (healthAvailable && samsungAvailable) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            if (samsungAvailable) SettingsItem(
                "삼성 헬스",
                if (samsungLinked) "연동됨 · 눌러서 기록 다시 보내기" else "눌러서 연동하기",
            ) { linkSamsung() }
        }
        SettingsGroup("데이터") {
            SettingsItem("기록 백업", "기록·훈련·신발 정보를 zip 파일로 저장") { saveBackup.launch("runner-backup-${LocalDate.now()}.zip") }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SettingsItem("백업 불러오기", "저장한 zip 파일로 되돌리기") { pickBackup.launch(arrayOf("application/zip", "application/octet-stream")) }
        }
        if (onPrivacyOptions != null) SettingsGroup("개인정보") {
            SettingsItem("개인정보 설정", "광고 동의 변경", onPrivacyOptions)
        }
        if (ad != null) NativeAdCard(ad)
        Spacer(Modifier.height(16.dp))
    }

    if (showThemeDialog) {
        AlertDialog(
            onDismissRequest = { showThemeDialog = false },
            title = { Text("테마") },
            text = {
                Column {
                    ThemeMode.entries.forEach { mode ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                container.themeMode.update { mode.name }
                                showThemeDialog = false
                            }.padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = mode == themeMode, onClick = null)
                            Spacer(Modifier.width(12.dp))
                            Text(mode.label, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showThemeDialog = false }) { Text("닫기") } },
        )
    }

    if (showCoachSettings) {
        CoachSettingsDialog(
            initial = container.coach.value,
            onDismiss = { showCoachSettings = false },
            onSave = { updated ->
                container.coach.update { updated }
                showCoachSettings = false
            },
        )
    }

    restoreUri?.let { uri ->
        AlertDialog(
            onDismissRequest = { restoreUri = null },
            title = { Text("백업을 불러올까요?") },
            text = { Text("지금 있는 기록·훈련·신발 정보가 백업 내용으로 모두 바뀌어요.") },
            confirmButton = {
                TextButton(onClick = {
                    restoreUri = null
                    backupJob("백업을 불러왔어요", "불러오지 못했어요. 러너 백업 파일인지 확인해 주세요") {
                        context.contentResolver.openInputStream(uri)!!.use(container::importBackup)
                    }
                }) { Text("불러오기") }
            },
            dismissButton = { TextButton(onClick = { restoreUri = null }) { Text("취소") } },
        )
    }
}

@Composable
private fun SettingsGroup(title: String, content: @Composable () -> Unit) {
    Column {
        SectionTitle(title)
        Spacer(Modifier.height(4.dp))
        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
            content()
        }
    }
}

@Composable
private fun SettingsItem(title: String, subtitle: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
