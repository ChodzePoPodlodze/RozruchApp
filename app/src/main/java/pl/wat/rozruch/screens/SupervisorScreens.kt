package pl.wat.rozruch.screens

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.launch
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import pl.wat.rozruch.data.Route
import pl.wat.rozruch.data.RunInfo
import pl.wat.rozruch.data.UserProfile
import pl.wat.rozruch.state.AppStore
import java.text.SimpleDateFormat
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

private val ZONE = ZoneId.of("Europe/Warsaw")
private val GREEN_BG = Color(0xFFC8E6C9)
private val RED_BG = Color(0xFFFFCDD2)
private val ORANGE_BG = Color(0xFFFFE0B2)
private val GRAY_BG = Color(0xFFE0E0E0)
private val DAY_NAMES = listOf("Pn", "Wt", "Śr", "Cz", "Pt")

// ---------------- PANEL PRZEŁOŻONEGO ----------------

@Composable
fun SupervisorHomeScreen(
    weekOffset: Int,
    onWeekChange: (Int) -> Unit,
    onOpenRun: (RunInfo, String) -> Unit,
    onDbCheck: () -> Unit
) {
    val app by AppStore.state.collectAsState()
    val profile = app.session?.profile ?: return
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) { AppStore.refresh() }

    val today = LocalDate.now(ZONE)
    val monday = today.with(DayOfWeek.MONDAY).plusWeeks(weekOffset.toLong())
    val days = (0..4).map { monday.plusDays(it.toLong()) }
    val fmt = DateTimeFormatter.ofPattern("dd.MM")

    Column(Modifier.fillMaxSize().padding(24.dp)) {
        Text("Cześć, ${profile.name}", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("Rola: przełożony")
        Spacer(Modifier.height(16.dp))

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { onWeekChange(weekOffset - 1) }) { Text("◀") }
            Text(
                "${monday.format(fmt)} – ${days.last().format(fmt)}" + if (weekOffset == 0) " (ten tydzień)" else "",
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.Center,
                fontWeight = FontWeight.Bold
            )
            TextButton(onClick = { onWeekChange(weekOffset + 1) }, enabled = weekOffset < 0) { Text("▶") }
        }
        Text(
            "✅ zaliczony   ❌ niezaliczony   ⚠ brak biegu",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(12.dp))

        Box(Modifier.weight(1f).fillMaxWidth()) {
            val err = app.error
            when {
                err != null -> Text("Błąd: $err", color = MaterialTheme.colorScheme.error)
                app.loading && app.subordinates.isEmpty() -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                app.subordinates.isEmpty() -> Text("Brak przypisanych żołnierzy.")
                else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(app.subordinates) { u ->
                        SubordinateWeekCard(
                            user = u,
                            days = days,
                            userRuns = app.runs.filter { it.userId == u.uid },
                            today = today,
                            onOpen = { run -> onOpenRun(run, u.name) }
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { scope.launch { AppStore.refresh() } },
                modifier = Modifier.weight(1f)
            ) { Text("Odśwież") }
            OutlinedButton(onClick = onDbCheck, modifier = Modifier.weight(1f)) { Text("Baza") }
        }
        TextButton(onClick = { AppStore.logout() }, modifier = Modifier.fillMaxWidth()) { Text("Wyloguj") }
    }
}

@Composable
private fun SubordinateWeekCard(
    user: UserProfile,
    days: List<LocalDate>,
    userRuns: List<RunInfo>,
    today: LocalDate,
    onOpen: (RunInfo) -> Unit
) {
    val dayRuns = days.map { d -> bestRun(userRuns, d.toString()) }
    val done = dayRuns.count { it?.status == "OK" }
    val due = days.count { !it.isAfter(today) }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(user.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text("$done/$due", fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                days.forEachIndexed { i, d ->
                    val run = dayRuns[i]
                    val (bg, label) = when {
                        run?.status == "OK" -> GREEN_BG to "✅"
                        run?.status == "FAIL" -> RED_BG to "❌"
                        run != null -> GRAY_BG to "?"
                        d.isAfter(today) -> GRAY_BG to "–"
                        d == today -> GRAY_BG to "…"
                        else -> ORANGE_BG to "⚠"
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(bg)
                            .then(if (run != null) Modifier.clickable { onOpen(run) } else Modifier)
                            .padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(DAY_NAMES[i], fontSize = 12.sp, color = Color.Black)
                        Text(label, fontSize = 18.sp, color = Color.Black)
                    }
                }
            }
        }
    }
}

private fun bestRun(runs: List<RunInfo>, date: String): RunInfo? =
    runs.filter { it.date == date }
        .sortedWith(compareByDescending<RunInfo> { it.status == "OK" }.thenByDescending { it.startedAt })
        .firstOrNull()

// ---------------- SZCZEGÓŁY BIEGU ----------------

@Composable
fun RunDetailScreen(run: RunInfo, userName: String, onBack: () -> Unit) {
    var route by remember { mutableStateOf<Route?>(null) }
    var routeLoaded by remember { mutableStateOf(false) }

    LaunchedEffect(run.routeId) {
        route = try {
            if (run.routeId.isNotBlank()) AppStore.getRoute(run.routeId) else null
        } catch (e: Exception) {
            null
        }
        routeLoaded = true
    }

    val ok = run.status == "OK"

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text(userName, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("${run.date}, start ${clock(run.startedAt)}")
        Spacer(Modifier.height(8.dp))

        Box(
            Modifier.fillMaxWidth().height(280.dp).clip(RoundedCornerShape(12.dp)).background(GRAY_BG)
        ) {
            if (routeLoaded) RunMap(run, route)
            else CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
        Spacer(Modifier.height(12.dp))

        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = if (ok) GREEN_BG else RED_BG)
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        when (run.status) {
                            "OK" -> "✅ BIEG ZALICZONY"
                            "FAIL" -> "❌ BIEG NIEZALICZONY"
                            else -> "? BRAK WERYFIKACJI"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.Black
                    )
                    run.failReasons.forEach { Text("• $it", color = Color.Black) }
                }
            }

            Spacer(Modifier.height(8.dp))
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Statystyki", style = MaterialTheme.typography.titleMedium)
                    Text("Dystans: %.2f km".format(run.distanceM / 1000))
                    Text("Czas: ${duration(run.durationS)}")
                    Text("Tempo: ${if (run.paceSecPerKm > 0) pace(run.paceSecPerKm) + " min/km" else "—"}")
                    Text("Punkty GPS: ${run.track.size}")
                    Text("Skoki GPS: ${run.jumps}")
                    Text("Fałszywa lokalizacja: ${if (run.mockLocation) "TAK" else "nie"}")
                }
            }

            Spacer(Modifier.height(8.dp))
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Skany QR", style = MaterialTheme.typography.titleMedium)
                    if (run.scans.isEmpty()) Text("Brak skanów")
                    run.scans.forEach { s ->
                        val d = if (s.distanceM < 0) "brak GPS" else "${s.distanceM.toInt()} m od punktu"
                        Text("${s.checkpointId} – ${clock(s.time)}, $d")
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        Button(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("Wróć") }
    }
}

@Composable
private fun RunMap(run: RunInfo, route: Route?) {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            Configuration.getInstance().load(ctx, ctx.getSharedPreferences("osmdroid", Context.MODE_PRIVATE))
            Configuration.getInstance().userAgentValue = ctx.packageName

            MapView(ctx).apply {
                setTileSource(TileSourceFactory.MAPNIK)
                setMultiTouchControls(true)

                val pts = run.track.map { GeoPoint(it.first, it.second) }
                if (pts.size >= 2) {
                    val line = Polyline(this)
                    line.setPoints(pts)
                    line.outlinePaint.color = android.graphics.Color.rgb(25, 118, 210)
                    line.outlinePaint.strokeWidth = 10f
                    overlays.add(line)
                }

                route?.checkpoints?.forEach { cp ->
                    val m = Marker(this)
                    m.position = GeoPoint(cp.lat, cp.lng)
                    m.title = cp.id
                    m.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                    overlays.add(m)
                }

                val all = pts + (route?.checkpoints?.map { GeoPoint(it.lat, it.lng) } ?: emptyList())
                controller.setZoom(15.0)
                if (all.isNotEmpty()) controller.setCenter(all.first())
                if (all.size >= 2) {
                    addOnFirstLayoutListener { _, _, _, _, _ ->
                        zoomToBoundingBox(BoundingBox.fromGeoPoints(all), false, 60)
                    }
                }
            }
        },
        onRelease = { it.onDetach() }
    )
}

private fun clock(ms: Long): String =
    if (ms <= 0) "—" else SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(ms))

private fun duration(s: Long): String =
    "%02d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60)

private fun pace(s: Long): String =
    "%d:%02d".format(s / 60, s % 60)