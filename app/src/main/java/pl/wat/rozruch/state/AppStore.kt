package pl.wat.rozruch.state

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import pl.wat.rozruch.data.AuthService
import pl.wat.rozruch.data.DemoData
import pl.wat.rozruch.data.LocalDb
import pl.wat.rozruch.data.LocalStore
import pl.wat.rozruch.data.RemoteStore
import pl.wat.rozruch.data.Role
import pl.wat.rozruch.data.Route
import pl.wat.rozruch.data.RunInfo
import pl.wat.rozruch.data.UserProfile
import pl.wat.rozruch.run.RunState
import pl.wat.rozruch.run.RunTracker
import pl.wat.rozruch.run.Verdict
import pl.wat.rozruch.run.Verifier
import java.util.Date

// ===== Globalny stan aplikacji (single source of truth) =====

data class Session(val profile: UserProfile, val offline: Boolean)

data class AppState(
    val initialized: Boolean = false,
    val session: Session? = null,
    val isOnline: Boolean = true,
    val route: Route? = null,
    val supervisorName: String? = null,
    val subordinates: List<UserProfile> = emptyList(),
    val runs: List<RunInfo> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,           // błąd odczytu danych lokalnych
    val syncInfo: String? = null,        // ostrzeżenie o synchronizacji (np. serwer niedostępny)
    val pendingSync: Int = 0,            // ile biegów czeka na wysłanie do Firebase
    val dataFrom: String = "—"           // skąd ostatnio odświeżono dane
)

object AppStore {
    private const val FROM_SERVER = "serwer (Firebase)"
    private const val FROM_PHONE = "telefon (JSON)"

    private val _state = MutableStateFlow(AppState())
    val state: StateFlow<AppState> = _state.asStateFlow()

    private lateinit var local: LocalStore
    private lateinit var remote: RemoteStore
    private lateinit var auth: AuthService

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val refreshLock = Mutex()

    fun init(context: Context) {
        if (::local.isInitialized) return
        val app = context.applicationContext
        LocalDb.init(app)
        local = LocalStore()
        remote = RemoteStore()
        auth = AuthService(local, remote)
        RunTracker.init(app)

        // nasłuch internetu: po odzyskaniu połączenia -> automatyczna synchronizacja
        NetworkMonitor.start(app) { online ->
            val wasOnline = _state.value.isOnline
            _state.update { it.copy(isOnline = online) }
            if (online && !wasOnline && _state.value.session != null) {
                scope.launch { refresh() }
            }
        }
        scope.launch { restoreSession() }
    }

    // ---------------- akcje ----------------

    private suspend fun restoreSession() {
        val saved = local.loadSession()
        val profile = saved?.let { local.getUser(it.uid) }
        if (saved == null || profile == null) {
            local.clearSession()
            _state.update { it.copy(initialized = true, session = null) }
            return
        }
        _state.update { it.copy(initialized = true, session = Session(profile, saved.offline)) }
        refresh()
    }

    suspend fun login(email: String, password: String) {
        val res = auth.signIn(email, password, _state.value.isOnline)
        val p = res.profile
        local.saveSession(p.uid, offline = !res.online)

        // dane demo: tylko dla żołnierza, raz, przy logowaniu online
        if (DemoData.ENABLED && res.online && p.role == Role.RUNNER && !local.demoSeeded(p.uid)) {
            local.addPendingRuns(p.uid, DemoData.buildRuns(p.uid, p.email, p.supervisorId))
            local.markDemoSeeded(p.uid)
        }

        _state.update {
            it.copy(
                session = Session(p, offline = !res.online),
                route = null, supervisorName = null,
                subordinates = emptyList(), runs = emptyList(),
                error = null, syncInfo = null, pendingSync = 0
            )
        }
        scope.launch { refresh() }
    }

    fun logout() {
        auth.signOut()
        scope.launch { local.clearSession() }
        _state.update { AppState(initialized = true, isOnline = it.isOnline) }
    }

    // synchronizacja (jeśli jest internet) + wczytanie danych z JSON do stanu
    suspend fun refresh() {
        refreshLock.withLock { doRefresh() }
    }

    private suspend fun doRefresh() {
        val session = _state.value.session ?: return
        var p = session.profile
        _state.update { it.copy(loading = true) }

        var from = FROM_PHONE
        var info: String? = null

        if (_state.value.isOnline) {
            try {
                if (auth.ensureFirebaseSession(p)) {
                    syncPending(p.uid)          // 1. wysyłka zaległych biegów
                    p = downloadToCache(p)      // 2. pobranie świeżych danych do JSON
                    from = FROM_SERVER
                } else {
                    info = "Zaloguj się ponownie z internetem, żeby zsynchronizować dane"
                }
            } catch (e: Exception) {
                info = "Serwer niedostępny – pokazuję dane zapisane w telefonie"
            }
        }

        // ekran zawsze czyta z JSON (tam są dane z serwera i niewysłane biegi)
        try {
            if (_state.value.session?.profile?.uid != p.uid) return   // ktoś się w międzyczasie wylogował
            val pending = local.pendingCount(p.uid)
            val newSession = Session(p, offline = session.offline && from != FROM_SERVER)

            if (p.role == Role.SUPERVISOR) {
                val subs = local.getSubordinates(p.uid)
                val runs = local.getRunsForUsers(subs.map { it.uid })
                _state.update {
                    it.copy(
                        session = newSession, subordinates = subs, runs = runs,
                        loading = false, error = null, syncInfo = info,
                        pendingSync = pending, dataFrom = from
                    )
                }
            } else {
                val route = p.routeId?.let { local.getRoute(it) }
                val supName = p.supervisorId?.let { local.getUser(it)?.name }
                val runs = local.getRunsForUsers(listOf(p.uid))
                _state.update {
                    it.copy(
                        session = newSession, route = route, supervisorName = supName, runs = runs,
                        loading = false, error = null, syncInfo = info,
                        pendingSync = pending, dataFrom = from
                    )
                }
            }
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, error = e.message ?: e.toString()) }
        }
    }

    private suspend fun syncPending(uid: String) {
        local.pendingRuns(uid).forEach { run ->
            remote.uploadRun(run)
            local.markSynced(uid, run.getString("id"))
        }
    }

    private suspend fun downloadToCache(p: UserProfile): UserProfile {
        val fresh = remote.getUser(p.uid)?.copy(email = p.email) ?: p
        local.cacheUser(fresh)

        if (fresh.role == Role.SUPERVISOR) {
            val subs = remote.getSubordinates(fresh.uid)
            local.cacheUsers(subs)
            val runs = remote.getRunsOfSupervisor(fresh.uid)
            subs.forEach { u -> local.cacheRemoteRuns(u.uid, runs.filter { it.userId == u.uid }) }
            runs.map { it.routeId }.filter { it.isNotBlank() }.distinct().forEach { id ->
                remote.getRoute(id)?.let { local.cacheRoute(it) }
            }
        } else {
            fresh.routeId?.let { id -> remote.getRoute(id)?.let { local.cacheRoute(it) } }
            fresh.supervisorId?.let { id -> remote.getUser(id)?.let { local.cacheUser(it) } }
            local.cacheRemoteRuns(fresh.uid, remote.getRunsOfUser(fresh.uid))
        }
        return fresh
    }

    // bieg zawsze najpierw do JSON, potem (jeśli jest internet) synchronizacja
    suspend fun saveRun(run: RunState): Verdict {
        val s = _state.value
        val p = s.session?.profile ?: throw Exception("Nie zalogowano")
        val route = s.route ?: throw Exception("Brak trasy")
        val v = Verifier.verify(run, route)
        val id = local.newPendingRun(p, run, v)
        RunTracker.markSaved(id, v)
        scope.launch { refresh() }
        return v
    }

    suspend fun getRoute(routeId: String): Route? {
        local.getRoute(routeId)?.let { return it }
        if (!_state.value.isOnline) return null
        return try {
            remote.getRoute(routeId)?.also { local.cacheRoute(it) }
        } catch (e: Exception) {
            null
        }
    }

    // ---------------- diagnostyka ----------------

    suspend fun diagnostics(): List<Pair<String, String>> {
        val s = _state.value
        val session = s.session ?: return listOf("Sesja" to "BŁĄD: nie zalogowano")
        val p = session.profile
        val out = mutableListOf<Pair<String, String>>()

        out += "Użytkownik" to "${p.name} (${p.email})"
        out += "UID" to p.uid
        out += "Rola" to p.role.name
        out += "Internet" to if (s.isOnline) "jest" else "BRAK"
        out += "Tryb logowania" to if (session.offline) "OFFLINE (zapamiętane hasło)" else "ONLINE (Firebase)"
        out += "Sesja Firebase" to (auth.firebaseEmail ?: "brak")
        out += "Źródło danych" to s.dataFrom
        out += "Biegi do wysłania" to "${s.pendingSync}"
        s.syncInfo?.let { out += "Synchronizacja" to it }
        out += check("Hasło zapamiętane do offline") {
            if (local.getCachedPasswordHash(p.uid) == null) "nie" else "tak"
        }
        out += check("Połączenie z Firebase") {
            if (!s.isOnline) "pominięto – brak internetu"
            else {
                val t = System.currentTimeMillis()
                remote.getUser(p.uid)
                "OK (${System.currentTimeMillis() - t} ms)"
            }
        }
        out += check("Pliki JSON") {
            LocalDb.io {
                LocalDb.folder().listFiles()
                    ?.filter { it.name.endsWith(".json") }
                    ?.sortedBy { it.name }
                    ?.joinToString("\n") { "${it.name} (${it.length()} B)" }
                    ?: "brak"
            }
        }
        out += check("Zapis i odczyt JSON") {
            val t = System.currentTimeMillis()
            val back = LocalDb.io {
                LocalDb.writeRaw("diagnostics.json", JSONObject().put("lastCheck", t))
                LocalDb.readRaw("diagnostics.json")?.optLong("lastCheck")
            }
            if (back == t) "OK, ${Date(t)}" else "BŁĄD: odczytano inną wartość"
        }
        out += "Stan globalny" to
                "biegów: ${s.runs.size}, podwładnych: ${s.subordinates.size}, trasa: ${s.route?.name ?: "—"}"
        return out
    }

    private suspend fun check(label: String, block: suspend () -> String): Pair<String, String> =
        try {
            label to block()
        } catch (e: Exception) {
            label to "BŁĄD: ${e.message}"
        }
}

// ===== Nasłuch połączenia z internetem =====
object NetworkMonitor {
    private var started = false

    fun start(context: Context, onChange: (Boolean) -> Unit) {
        if (started) return
        started = true
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return

        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        onChange(caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true)

        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                onChange(networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
            }

            override fun onLost(network: Network) {
                onChange(false)
            }
        })
    }
}