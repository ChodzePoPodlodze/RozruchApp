package pl.wat.rozruch

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import pl.wat.rozruch.data.Role
import pl.wat.rozruch.data.RunInfo
import pl.wat.rozruch.run.RunService
import pl.wat.rozruch.run.RunTracker
import pl.wat.rozruch.screens.DbCheckScreen
import pl.wat.rozruch.screens.LoginScreen
import pl.wat.rozruch.screens.ProblemScreen
import pl.wat.rozruch.screens.RunDetailScreen
import pl.wat.rozruch.screens.RunScreen
import pl.wat.rozruch.screens.RunnerHomeScreen
import pl.wat.rozruch.screens.SupervisorHomeScreen
import pl.wat.rozruch.state.AppStore
import pl.wat.rozruch.ui.theme.RozruchAppTheme

// Nawigacja między ekranami (stan UI). Dane trzyma AppStore.
sealed interface Screen {
    data object Home : Screen
    data object DbCheck : Screen
    data object Run : Screen
    data class RunDetail(val run: RunInfo, val userName: String) : Screen
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppStore.init(applicationContext)   // Firebase + kopia JSON, sesja, bieg, nasłuch sieci
        enableEdgeToEdge()
        setContent {
            RozruchAppTheme {
                Scaffold { padding ->
                    App(Modifier.padding(padding))
                }
            }
        }
    }
}

@Composable
fun App(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val app by AppStore.state.collectAsState()
    var screen by remember { mutableStateOf<Screen>(Screen.Home) }
    var weekOffset by remember { mutableIntStateOf(0) }
    val session = app.session

    // po zalogowaniu / przywróceniu sesji: wybór ekranu startowego
    LaunchedEffect(session?.profile?.uid) {
        val p = session?.profile ?: return@LaunchedEffect
        val rs = RunTracker.state.value
        if (rs.startedAt > 0 && rs.ownerUid != p.uid) {
            // niedokończony bieg innej osoby na tym telefonie -> czyścimy
            RunService.stop(context)
            RunTracker.reset()
        }
        weekOffset = 0
        screen = if (p.role == Role.RUNNER && rs.startedAt > 0 && rs.ownerUid == p.uid) Screen.Run else Screen.Home
    }

    Column(modifier.fillMaxSize()) {
        // pasek stanu połączenia i synchronizacji (z globalnego stanu)
        val bannerText: String? = when {
            !app.isOnline -> "Brak internetu – dane zapisują się w telefonie (JSON)" +
                    if (app.pendingSync > 0) " • do wysłania: ${app.pendingSync}" else ""
            app.syncInfo != null -> app.syncInfo
            app.pendingSync > 0 -> "Wysyłanie zaległych biegów: ${app.pendingSync}…"
            session?.offline == true -> "Zalogowano offline (zapamiętane hasło)"
            else -> null
        }
        if (bannerText != null) {
            Text(
                bannerText,
                color = Color.Black,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFFFFE0B2))
                    .padding(vertical = 6.dp)
            )
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                !app.initialized -> CircularProgressIndicator(Modifier.align(Alignment.Center))

                session == null -> LoginScreen()

                session.profile.role == Role.UNKNOWN -> ProblemScreen(
                    message = "Profil ma nieznaną rolę.\nUstaw w bazie pole role na \"runner\" albo \"supervisor\".",
                    onLogout = { AppStore.logout() }
                )

                else -> when (val s = screen) {
                    Screen.Home ->
                        if (session.profile.role == Role.SUPERVISOR) {
                            SupervisorHomeScreen(
                                weekOffset = weekOffset,
                                onWeekChange = { weekOffset = it },
                                onOpenRun = { run, name -> screen = Screen.RunDetail(run, name) },
                                onDbCheck = { screen = Screen.DbCheck }
                            )
                        } else {
                            RunnerHomeScreen(
                                onStartRun = { screen = Screen.Run },
                                onDbCheck = { screen = Screen.DbCheck }
                            )
                        }

                    Screen.DbCheck -> {
                        BackHandler { screen = Screen.Home }
                        DbCheckScreen(onBack = { screen = Screen.Home })
                    }

                    Screen.Run -> {
                        BackHandler { screen = Screen.Home }
                        RunScreen(onBack = { screen = Screen.Home })
                    }

                    is Screen.RunDetail -> {
                        BackHandler { screen = Screen.Home }
                        RunDetailScreen(
                            run = s.run,
                            userName = s.userName,
                            onBack = { screen = Screen.Home }
                        )
                    }
                }
            }
        }
    }
}