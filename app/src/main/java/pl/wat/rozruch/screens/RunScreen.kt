package pl.wat.rozruch.screens

import android.Manifest
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import pl.wat.rozruch.run.RunService
import pl.wat.rozruch.run.RunTracker
import pl.wat.rozruch.run.ScanResult
import pl.wat.rozruch.state.AppStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun RunScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val app by AppStore.state.collectAsState()
    val state by RunTracker.state.collectAsState()
    val profile = app.session?.profile ?: return
    val route = app.route

    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var showScanner by remember { mutableStateOf(false) }
    var scanMessage by remember { mutableStateOf<String?>(null) }
    var scanOk by remember { mutableStateOf(false) }

    // po powrocie do apki (np. po ubiciu procesu) wznawiamy GPS, jeśli bieg trwa
    LaunchedEffect(Unit) {
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (RunTracker.state.value.running && granted) RunService.start(context)
    }

    // zegar odświeżany co sekundę w trakcie biegu
    LaunchedEffect(state.running) {
        while (state.running) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }

    // w trakcie biegu nie da się wyjść przyciskiem wstecz
    BackHandler(enabled = state.running && !showScanner) {
        message = "Najpierw zakończ bieg"
    }

    val startRun: () -> Unit = {
        message = null
        scanMessage = null
        RunTracker.start(profile.uid)
        RunService.start(context)
    }

    val locationPermissions = buildList {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()

    val locationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result[Manifest.permission.ACCESS_FINE_LOCATION] == true) startRun()
        else message = "Bez dokładnej lokalizacji nie da się zapisać biegu"
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            showScanner = true
        } else {
            scanOk = false
            scanMessage = "Bez dostępu do aparatu nie zeskanujesz kodu"
        }
    }

    val openScanner: () -> Unit = {
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) showScanner = true else cameraLauncher.launch(Manifest.permission.CAMERA)
    }

    // ---- ekran skanera ----
    if (showScanner) {
        QrScanner(
            onResult = { raw ->
                showScanner = false
                val res = if (route == null) ScanResult.Rejected("Brak trasy") else RunTracker.registerScan(raw, route)
                when (res) {
                    is ScanResult.Ok -> {
                        scanOk = true
                        val extra = if (res.remaining == 0) " – wszystkie punkty zaliczone!" else ""
                        scanMessage = "Zaliczono ${res.checkpointId} (${res.distanceM.toInt()} m od punktu)$extra"
                    }
                    is ScanResult.Rejected -> {
                        scanOk = false
                        scanMessage = res.reason
                    }
                }
            },
            onClose = { showScanner = false }
        )
        return
    }

    // ---- ekran biegu ----
    val started = state.startedAt > 0
    val savedId = state.savedRunId
    val endTime = if (state.running) now else state.endedAt
    val elapsedS = if (started) ((endTime - state.startedAt) / 1000).coerceAtLeast(0) else 0
    val paceS = if (state.distanceM > 50) (elapsedS / (state.distanceM / 1000.0)).toLong() else 0L
    val nextCp = route?.checkpoints?.getOrNull(state.scans.size)
    val lastPoint = state.points.lastOrNull()
    val distToNext: Float? = if (nextCp != null && lastPoint != null) {
        val r = FloatArray(1)
        Location.distanceBetween(lastPoint.lat, lastPoint.lng, nextCp.lat, nextCp.lng, r)
        r[0]
    } else null

    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("Rozruch", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                when {
                    state.running -> "Trwa bieg"
                    savedId != null -> "Bieg zapisany"
                    started -> "Bieg zakończony – zapisz go"
                    else -> "Gotowy do startu"
                },
                style = MaterialTheme.typography.bodyMedium
            )

            Spacer(Modifier.height(24.dp))
            Text(formatDuration(elapsedS), fontSize = 56.sp, fontWeight = FontWeight.Bold)
            Text("czas", style = MaterialTheme.typography.labelMedium)

            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                Stat("%.2f".format(state.distanceM / 1000), "km")
                Stat(if (paceS > 0) formatPace(paceS) else "--:--", "min/km")
            }

            // ---- wynik weryfikacji ----
            state.verdictOk?.let { ok ->
                Spacer(Modifier.height(16.dp))
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = if (ok) Color(0xFFC8E6C9) else MaterialTheme.colorScheme.errorContainer
                    )
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            if (ok) "✅ BIEG ZALICZONY" else "❌ BIEG NIEZALICZONY",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color.Black
                        )
                        state.verdictReasons.forEach { Text("• $it", color = Color.Black) }
                    }
                }
            }

            route?.let { r ->
                Spacer(Modifier.height(16.dp))
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Punkty kontrolne", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(4.dp))
                        r.checkpoints.forEach { cp ->
                            val scan = state.scans.firstOrNull { it.checkpointId == cp.id }
                            Text(
                                if (scan != null) "✅ ${cp.id} – ${formatClock(scan.time)} (${scan.distanceM.toInt()} m)"
                                else "⬜ ${cp.id}"
                            )
                        }
                        if (state.running && nextCp != null && distToNext != null) {
                            Spacer(Modifier.height(8.dp))
                            val inRange = distToNext <= r.radiusM
                            Text(
                                "Do ${nextCp.id}: ${distToNext.toInt()} m" + if (inRange) " – możesz skanować" else "",
                                color = if (inRange) Color(0xFF2E7D32) else MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            scanMessage?.let {
                Spacer(Modifier.height(12.dp))
                Text(
                    it,
                    color = if (scanOk) Color(0xFF2E7D32) else MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
            }

            Spacer(Modifier.height(12.dp))
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Punkty GPS: ${state.points.size}")
                    Text("Dokładność: ${state.lastAccuracy?.let { "%.0f m".format(it) } ?: "—"}")
                    Text("Skoki GPS: ${state.jumps}")
                    if (state.mockDetected) {
                        Text(
                            "Wykryto fałszywą lokalizację!",
                            color = MaterialTheme.colorScheme.error,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            message?.let {
                Spacer(Modifier.height(12.dp))
                Text(it, textAlign = TextAlign.Center)
            }
        }

        Spacer(Modifier.height(12.dp))

        when {
            !started -> {
                Button(
                    onClick = {
                        val granted = ContextCompat.checkSelfPermission(
                            context, Manifest.permission.ACCESS_FINE_LOCATION
                        ) == PackageManager.PERMISSION_GRANTED
                        if (granted) startRun() else locationLauncher.launch(locationPermissions)
                    },
                    enabled = route != null,
                    modifier = Modifier.fillMaxWidth().height(56.dp)
                ) { Text("START") }
                TextButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("Wróć") }
            }

            state.running -> {
                Button(
                    onClick = openScanner,
                    enabled = nextCp != null,
                    modifier = Modifier.fillMaxWidth().height(56.dp)
                ) { Text(if (nextCp != null) "SKANUJ ${nextCp.id}" else "WSZYSTKIE PUNKTY ZALICZONE") }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        RunService.stop(context)
                        RunTracker.stop()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.fillMaxWidth().height(56.dp)
                ) { Text("ZAKOŃCZ BIEG") }
            }

            savedId == null -> {
                Button(
                    onClick = {
                        saving = true
                        scope.launch {
                            try {
                                AppStore.saveRun(RunTracker.state.value)
                                message = "Zapisano bieg"
                            } catch (e: Exception) {
                                message = "Błąd zapisu: ${e.message}"
                            } finally {
                                saving = false
                            }
                        }
                    },
                    enabled = !saving && route != null,
                    modifier = Modifier.fillMaxWidth().height(56.dp)
                ) {
                    if (saving) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Text("ZAPISZ BIEG")
                }
                TextButton(
                    onClick = { RunTracker.reset(); onBack() },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Odrzuć i wróć") }
            }

            else -> {
                Button(
                    onClick = { RunTracker.reset(); onBack() },
                    modifier = Modifier.fillMaxWidth().height(56.dp)
                ) { Text("Wróć do panelu") }
            }
        }
    }
}

@Composable
private fun Stat(value: String, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, fontSize = 32.sp, fontWeight = FontWeight.Bold)
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

private fun formatDuration(s: Long): String =
    "%02d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60)

private fun formatPace(s: Long): String =
    "%d:%02d".format(s / 60, s % 60)

private fun formatClock(ms: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(ms))