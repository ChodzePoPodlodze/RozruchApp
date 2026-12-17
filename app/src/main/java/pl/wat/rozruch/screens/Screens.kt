package pl.wat.rozruch.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import pl.wat.rozruch.run.RunTracker
import pl.wat.rozruch.run.Verifier
import pl.wat.rozruch.state.AppStore
import java.time.LocalDate
import java.time.ZoneId

// ---------------- LOGOWANIE ----------------

@Composable
fun LoginScreen() {
    val scope = rememberCoroutineScope()
    val app by AppStore.state.collectAsState()
    var email by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Poranny rozruch", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text("Zaloguj się, aby kontynuować", style = MaterialTheme.typography.bodyMedium)
        if (!app.isOnline) {
            Spacer(Modifier.height(4.dp))
            Text(
                "Brak internetu – logowanie offline (tylko dla kont, które logowały się już na tym telefonie)",
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center
            )
        }
        Spacer(Modifier.height(24.dp))

        OutlinedTextField(
            value = email,
            onValueChange = { email = it },
            label = { Text("E-mail") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Hasło") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth()
        )

        error?.let {
            Spacer(Modifier.height(12.dp))
            Text(it, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
        }

        Spacer(Modifier.height(16.dp))
        Button(
            onClick = {
                loading = true
                error = null
                scope.launch {
                    try {
                        AppStore.login(email, password)   // po sukcesie stan globalny przełączy ekran
                    } catch (e: Exception) {
                        error = e.message ?: "Nieznany błąd"
                    } finally {
                        loading = false
                    }
                }
            },
            enabled = !loading && email.isNotBlank() && password.isNotBlank(),
            modifier = Modifier.fillMaxWidth().height(48.dp)
        ) {
            if (loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else Text("Zaloguj")
        }
    }
}

// ---------------- PANEL ŻOŁNIERZA ----------------

@Composable
fun RunnerHomeScreen(onStartRun: () -> Unit, onDbCheck: () -> Unit) {
    val app by AppStore.state.collectAsState()
    val runState by RunTracker.state.collectAsState()
    val profile = app.session?.profile ?: return
    val route = app.route

    val hasActiveRun = runState.startedAt > 0 && runState.ownerUid == profile.uid
    val today = LocalDate.now(ZoneId.of("Europe/Warsaw")).toString()
    val myRuns = app.runs.filter { it.userId == profile.uid }
    val todayOk = myRuns.any { it.date == today && it.status == "OK" }
    var warning by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { AppStore.refresh() }

    val scheduleNow = route?.let { Verifier.scheduleProblem(it, System.currentTimeMillis()) }

    Column(Modifier.fillMaxSize().padding(24.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Text("Cześć, ${profile.name}", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text("Rola: żołnierz")
            Text("Przełożony: ${app.supervisorName ?: "nie przypisano"}")
            Spacer(Modifier.height(16.dp))

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Twoja trasa", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    if (route == null) {
                        Text(
                            when {
                                app.loading -> "Ładowanie trasy…"
                                profile.routeId == null -> "Brak przypisanej trasy"
                                else -> "Nie znaleziono trasy: ${profile.routeId}"
                            }
                        )
                    } else {
                        Text(route.name, fontWeight = FontWeight.Bold)
                        Text("Okno: ${route.windowStart}–${route.windowEnd}, pon–pt")
                        Text("Min. dystans: ${"%.1f".format(route.minDistanceM / 1000)} km")
                        Text("Punkty: ${route.checkpoints.joinToString { it.id }}")
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Dzisiaj", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        when {
                            hasActiveRun && runState.running -> "🏃 Trwa bieg"
                            hasActiveRun -> "Masz zakończony bieg do zapisania"
                            todayOk -> "✅ Dzisiejszy rozruch zaliczony"
                            else -> "Rozruch jeszcze niezaliczony"
                        },
                        fontWeight = FontWeight.Bold,
                        color = if (todayOk && !hasActiveRun) Color(0xFF2E7D32) else MaterialTheme.colorScheme.onSurface
                    )
                    if (scheduleNow != null && !hasActiveRun && !todayOk) {
                        Text("⚠ $scheduleNow", color = MaterialTheme.colorScheme.error)
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Button(
                onClick = {
                    when {
                        hasActiveRun -> onStartRun()
                        scheduleNow != null -> warning = scheduleNow
                        else -> onStartRun()
                    }
                },
                enabled = route != null && (hasActiveRun || !todayOk),
                modifier = Modifier.fillMaxWidth().height(56.dp)
            ) {
                Text(
                    when {
                        hasActiveRun -> "Wróć do biegu"
                        todayOk -> "Zaliczone na dziś"
                        else -> "Rozpocznij bieg"
                    }
                )
            }

            Spacer(Modifier.height(16.dp))
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Ostatnie biegi", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    if (myRuns.isEmpty()) Text("Brak zapisanych biegów")
                    myRuns.take(5).forEach { r ->
                        val icon = if (r.status == "OK") "✅" else "❌"
                        val pace = if (r.paceSecPerKm > 0) "%d:%02d".format(r.paceSecPerKm / 60, r.paceSecPerKm % 60) else "--:--"
                        Text("$icon ${r.date}   ${"%.2f".format(r.distanceM / 1000)} km   $pace min/km")
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onDbCheck, modifier = Modifier.fillMaxWidth()) { Text("Sprawdź bazę danych") }
        TextButton(onClick = { AppStore.logout() }, modifier = Modifier.fillMaxWidth()) { Text("Wyloguj") }
    }

    warning?.let { w ->
        AlertDialog(
            onDismissRequest = { warning = null },
            title = { Text("Poza oknem rozruchu") },
            text = {
                Text(
                    w + "\n\n" +
                            if (Verifier.ignoreSchedule) "Tryb testowy: godziny są teraz ignorowane, bieg zostanie sprawdzony bez nich."
                            else "Bieg zostanie zapisany, ale nie będzie zaliczony."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    warning = null
                    onStartRun()
                }) { Text("Biegnę mimo to") }
            },
            dismissButton = {
                TextButton(onClick = { warning = null }) { Text("Anuluj") }
            }
        )
    }
}

// ---------------- DIAGNOSTYKA BAZY ----------------

@Composable
fun DbCheckScreen(onBack: () -> Unit) {
    var rows by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var runCounter by remember { mutableIntStateOf(0) }

    LaunchedEffect(runCounter) {
        rows = null
        rows = AppStore.diagnostics()
    }

    Column(Modifier.fillMaxSize().padding(24.dp)) {
        Text("Diagnostyka bazy", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(16.dp))

        Box(Modifier.weight(1f).fillMaxWidth()) {
            val list = rows
            if (list == null) {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(list) { (label, value) ->
                        val bad = value.startsWith("BŁĄD")
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = if (bad) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                            else CardDefaults.cardColors()
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                                Text(value, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        Button(onClick = { runCounter++ }, enabled = rows != null, modifier = Modifier.fillMaxWidth()) {
            Text("Uruchom ponownie")
        }
        TextButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("Wróć") }
    }
}

// ---------------- EKRAN BŁĘDU ----------------

@Composable
fun ProblemScreen(message: String, onLogout: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Coś jest nie tak", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        Text(message, textAlign = TextAlign.Center)
        Spacer(Modifier.height(24.dp))
        Button(onClick = onLogout, modifier = Modifier.fillMaxWidth()) { Text("Wyloguj") }
    }
}