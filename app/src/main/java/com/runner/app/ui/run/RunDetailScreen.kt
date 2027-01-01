@file:OptIn(ExperimentalMaterial3Api::class)

package com.runner.app.ui.run

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.CardDefaults
import androidx.compose.ui.Alignment
import com.runner.app.ui.SplitBars
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.runner.app.ui.DateTimeFmt
import com.runner.app.ui.SectionTitle
import com.runner.app.ui.StatBlock
import com.runner.app.ui.millisToLocal
import com.runner.app.ui.rememberContainer
import com.runner.app.ui.shareText
import com.runner.core.Geo
import com.runner.core.Gpx
import com.runner.core.Pace
import com.runner.core.RunRecord
import com.runner.core.kcal

@Composable
fun RunDetailScreen(id: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val container = rememberContainer()
    val runs by container.runs.state.collectAsStateWithLifecycle()
    val run = runs.firstOrNull { it.id == id }
    var confirmDelete by remember { mutableStateOf(false) }
    var editDistance by remember { mutableStateOf(false) }
    // 시스템 저장 창으로 GPX 파일을 내보낸다 → 지도 앱에서 불러오기
    val saveGpx = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gpx+xml")) { uri ->
        if (uri == null || run == null) return@rememberLauncherForActivityResult
        val ok = runCatching {
            context.contentResolver.openOutputStream(uri)!!.use { it.write(Gpx.from(run).toByteArray()) }
        }.isSuccess
        Toast.makeText(context, if (ok) "경로를 저장했어요" else "저장에 실패했어요", Toast.LENGTH_SHORT).show()
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(run?.let { millisToLocal(it.startedAtMs).format(DateTimeFmt) } ?: "기록") },
            windowInsets = WindowInsets(0),
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "뒤로") } },
            actions = {
                if (run != null) {
                    if (run.points.isNotEmpty()) {
                        IconButton(onClick = { saveGpx.launch("run-${millisToLocal(run.startedAtMs).toLocalDate()}.gpx") }) {
                            Icon(Icons.Filled.Place, "경로 저장(GPX)")
                        }
                    }
                    IconButton(onClick = {
                        shareText(
                            context,
                            "오늘 %.2fkm 달렸어요! 🏃 %s · 평균 %s/km".format(
                                run.distanceM / 1000, Pace.formatDuration(run.durationSec), Pace.format(run.paceSecPerKm),
                            ),
                        )
                    }) { Icon(Icons.Filled.Share, "공유") }
                    // 군인 모드 / 지도 없는 앱(또는 GPS 경로 없는 기록): 걸음 수로 잰 거리를 실제 거리로 고치고 보폭을 보정한다
                    if (container.isMilitary || run.points.isEmpty()) {
                        IconButton(onClick = { editDistance = true }) { Icon(Icons.Filled.Edit, "거리 수정") }
                    }
                    IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, "삭제") }
                }
            },
        )
        if (run == null) {
            Text("기록을 찾을 수 없어요.", Modifier.padding(16.dp))
        } else {
            RunDetailBody(run)
        }
    }

    if (editDistance && run != null) {
        var km by remember { mutableStateOf("%.2f".format(run.distanceM / 1000)) }
        AlertDialog(
            onDismissRequest = { editDistance = false },
            title = { Text("실제 거리 입력") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (run.steps > 0) "트랙·연병장처럼 거리를 아는 곳을 달렸다면 실제 거리를 넣어 주세요. 보폭이 보정돼서 다음 러닝부터 더 정확해져요. (이번 걸음 수 ${run.steps}보)"
                        else "이 기록의 거리를 고쳐요.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        km, { km = it }, singleLine = true, suffix = { Text("km") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val m = km.replace(',', '.').toDoubleOrNull()?.times(1000)
                    if (m == null || m <= 0) {
                        Toast.makeText(context, "거리를 숫자로 입력해 주세요 (예: 3.2)", Toast.LENGTH_SHORT).show()
                    } else {
                        container.correctRunDistance(run.id, m)
                        editDistance = false
                    }
                }) { Text("저장") }
            },
            dismissButton = { TextButton(onClick = { editDistance = false }) { Text("취소") } },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("이 기록을 삭제할까요?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    container.deleteRun(id)
                    onBack()
                }) { Text("삭제", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("취소") } },
        )
    }
}

@Composable
private fun RunDetailBody(run: RunRecord) {
    val splits = remember(run.id) { Geo.splitsSec(run.points) }
    val gainM = remember(run.id) { Geo.elevationGainM(run.points) }
    val coach by rememberContainer().coach.state.collectAsStateWithLifecycle()
    LazyColumn(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            RouteMap(run.points, Modifier.fillMaxWidth().height(320.dp))
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text("%.2f".format(run.distanceM / 1000), style = MaterialTheme.typography.displayMedium)
                        Text(" km", Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        StatBlock("시간", Pace.formatDuration(run.durationSec))
                        StatBlock("평균 페이스", Pace.format(run.paceSecPerKm))
                        StatBlock("칼로리", "${run.kcal(coach.weightKg)}kcal")
                        if (gainM >= 1) StatBlock("오르막", "+%.0fm".format(gainM))
                    }
                    RunShoeRow(run.id, run.shoeId, Modifier.padding(top = 8.dp))
                }
            }
        }
        if (splits.isNotEmpty()) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        SectionTitle("구간 기록 (km당 페이스)")
                        SplitBars(splits)
                    }
                }
            }
        }
        item { Spacer(Modifier.height(8.dp)) }
    }
}
