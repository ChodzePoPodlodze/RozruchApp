package pl.wat.rozruch.run

import android.content.Context
import android.location.Location
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import pl.wat.rozruch.data.Route
import java.util.concurrent.Executors

data class TrackPoint(val lat: Double, val lng: Double, val time: Long, val accuracy: Float)

data class ScanRecord(
    val checkpointId: String,
    val time: Long,
    val lat: Double,
    val lng: Double,
    val distanceM: Double
)

data class RunState(
    val ownerUid: String = "",
    val running: Boolean = false,
    val startedAt: Long = 0L,
    val endedAt: Long = 0L,
    val points: List<TrackPoint> = emptyList(),
    val distanceM: Double = 0.0,
    val jumps: Int = 0,
    val mockDetected: Boolean = false,
    val lastAccuracy: Float? = null,
    val scans: List<ScanRecord> = emptyList(),
    val savedRunId: String? = null,
    val verdictOk: Boolean? = null,
    val verdictReasons: List<String> = emptyList()
)

sealed class ScanResult {
    data class Ok(val checkpointId: String, val distanceM: Double, val remaining: Int) : ScanResult()
    data class Rejected(val reason: String) : ScanResult()
}

object RunTracker {
    private const val MAX_ACCURACY_M = 30f    // gorsze odczyty pomijamy
    private const val MAX_SPEED_MPS = 12.0    // szybciej = "skok" GPS, nie liczymy do dystansu
    private const val MAX_FIX_AGE_S = 60      // pozycja przy skanie nie starsza niż 60 s

    // true = skan zaliczany tylko w promieniu radiusM od punktu
    var checkLocation = true

    private val _state = MutableStateFlow(RunState())
    val state: StateFlow<RunState> = _state.asStateFlow()

    private var appContext: Context? = null
    private val io = Executors.newSingleThreadExecutor()

    // Wywoływane w MainActivity i RunService – wczytuje zapisany bieg z pliku
    fun init(context: Context) {
        if (appContext != null) return
        val ctx = context.applicationContext
        appContext = ctx
        if (_state.value.startedAt == 0L) {
            RunStore.load(ctx)?.let { _state.value = it }
        }
    }

    private fun update(s: RunState) {
        _state.value = s
        val ctx = appContext ?: return
        io.execute { RunStore.save(ctx, s) }
    }

    fun start(ownerUid: String) {
        update(RunState(ownerUid = ownerUid, running = true, startedAt = System.currentTimeMillis()))
    }

    fun stop() {
        update(_state.value.copy(running = false, endedAt = System.currentTimeMillis()))
    }

    fun markSaved(runId: String, verdict: Verdict) {
        update(_state.value.copy(savedRunId = runId, verdictOk = verdict.ok, verdictReasons = verdict.reasons))
    }

    fun reset() {
        update(RunState())
    }

    fun onLocation(loc: Location) {
        val s = _state.value
        if (!s.running) return

        val mock = if (Build.VERSION.SDK_INT >= 31) loc.isMock
        else @Suppress("DEPRECATION") loc.isFromMockProvider

        if (loc.hasAccuracy() && loc.accuracy > MAX_ACCURACY_M) {
            update(s.copy(lastAccuracy = loc.accuracy, mockDetected = s.mockDetected || mock))
            return
        }

        val p = TrackPoint(loc.latitude, loc.longitude, System.currentTimeMillis(), loc.accuracy)
        val last = s.points.lastOrNull()
        var added = 0.0
        var jumps = s.jumps

        if (last != null) {
            val r = FloatArray(1)
            Location.distanceBetween(last.lat, last.lng, p.lat, p.lng, r)
            val dtS = (p.time - last.time).coerceAtLeast(1000) / 1000.0
            if (r[0] / dtS > MAX_SPEED_MPS) jumps++ else added = r[0].toDouble()
        }

        update(
            s.copy(
                points = s.points + p,
                distanceM = s.distanceM + added,
                jumps = jumps,
                mockDetected = s.mockDetected || mock,
                lastAccuracy = loc.accuracy
            )
        )
    }

    fun registerScan(raw: String, route: Route): ScanResult {
        val s = _state.value
        if (!s.running) return ScanResult.Rejected("Bieg nie jest aktywny")

        val cp = route.checkpoints.firstOrNull { it.qr == raw.trim() }
            ?: return ScanResult.Rejected("Nieznany kod QR")

        if (s.scans.any { it.checkpointId == cp.id })
            return ScanResult.Rejected("Punkt ${cp.id} jest już zaliczony")

        val expected = route.checkpoints.getOrNull(s.scans.size)
            ?: return ScanResult.Rejected("Wszystkie punkty są już zaliczone")
        if (cp.id != expected.id)
            return ScanResult.Rejected("Zła kolejność – najpierw ${expected.id}")

        // odległość liczymy zawsze (zapisuje się do bazy), -1 = brak pozycji GPS
        val last = s.points.lastOrNull()
        var distM = -1.0
        if (last != null) {
            val r = FloatArray(1)
            Location.distanceBetween(last.lat, last.lng, cp.lat, cp.lng, r)
            distM = r[0].toDouble()
        }

        if (checkLocation) {
            if (last == null) return ScanResult.Rejected("Brak pozycji GPS – poczekaj chwilę")
            val ageS = (System.currentTimeMillis() - last.time) / 1000
            if (ageS > MAX_FIX_AGE_S)
                return ScanResult.Rejected("Pozycja GPS nieaktualna ($ageS s)")
            if (distM > route.radiusM)
                return ScanResult.Rejected("Za daleko od ${cp.id}: ${distM.toInt()} m (max ${route.radiusM.toInt()} m)")
        }

        val rec = ScanRecord(
            checkpointId = cp.id,
            time = System.currentTimeMillis(),
            lat = last?.lat ?: 0.0,
            lng = last?.lng ?: 0.0,
            distanceM = distM
        )
        update(s.copy(scans = s.scans + rec))
        return ScanResult.Ok(cp.id, distM, route.checkpoints.size - s.scans.size - 1)
    }
}