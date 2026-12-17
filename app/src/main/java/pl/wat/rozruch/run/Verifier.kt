package pl.wat.rozruch.run

import android.location.Location
import pl.wat.rozruch.data.Route
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

data class Verdict(val ok: Boolean, val reasons: List<String>) {
    val status: String get() = if (ok) "OK" else "FAIL"
}

object Verifier {
    // TRYB TESTOWY: true = pomija dzień tygodnia i okno godzinowe (żeby testować wieczorem).
    // Na produkcji ustaw false.
    var ignoreSchedule = true

    private val zone = ZoneId.of("Europe/Warsaw")
    private const val MIN_PACE_S = 180          // szybciej niż 3:00/km = nierealne (rower, auto)
    private const val MAX_PACE_S = 540          // wolniej niż 9:00/km = marsz
    private const val MAX_JUMPS = 5             // dopuszczalne skoki GPS
    private const val TRACK_TOLERANCE_M = 50.0  // ślad musi przejść tak blisko każdego punktu
    private const val MIN_POINTS = 30           // minimum punktów GPS w biegu

    // Zwraca opis problemu z dniem/godziną albo null, jeśli wszystko OK
    fun scheduleProblem(route: Route, timeMs: Long): String? {
        val t = Instant.ofEpochMilli(timeMs).atZone(zone)
        if (t.dayOfWeek == DayOfWeek.SATURDAY || t.dayOfWeek == DayOfWeek.SUNDAY) {
            return "Weekend – rozruch obowiązuje od poniedziałku do piątku"
        }
        val from = LocalTime.parse(route.windowStart)
        val to = LocalTime.parse(route.windowEnd)
        val time = t.toLocalTime()
        if (time.isBefore(from) || time.isAfter(to)) {
            return "Godzina %02d:%02d poza oknem %s–%s".format(time.hour, time.minute, route.windowStart, route.windowEnd)
        }
        return null
    }

    fun verify(s: RunState, route: Route): Verdict {
        val reasons = mutableListOf<String>()

        // 1. Dzień i godzina startu
        if (!ignoreSchedule) {
            scheduleProblem(route, s.startedAt)?.let { reasons.add(it) }
        }

        // 2. Dystans
        if (s.distanceM < route.minDistanceM) {
            reasons.add("Za krótki dystans: %.2f km (min %.2f km)".format(s.distanceM / 1000, route.minDistanceM / 1000))
        }

        // 3. Tempo
        val durationS = (s.endedAt - s.startedAt) / 1000.0
        if (s.distanceM > 100) {
            val pace = durationS / (s.distanceM / 1000.0)
            if (pace < MIN_PACE_S) reasons.add("Nierealnie szybkie tempo: ${fmtPace(pace)} min/km")
            if (pace > MAX_PACE_S) reasons.add("Za wolne tempo: ${fmtPace(pace)} min/km")
        }

        // 4. Jakość GPS
        if (s.points.size < MIN_POINTS) reasons.add("Za mało punktów GPS (${s.points.size})")
        if (s.mockDetected) reasons.add("Wykryto fałszywą lokalizację")
        if (s.jumps > MAX_JUMPS) reasons.add("Za dużo skoków GPS (${s.jumps})")

        // 5. Skany QR: wszystkie, w kolejności, przy punkcie
        route.checkpoints.forEachIndexed { i, cp ->
            val scan = s.scans.firstOrNull { it.checkpointId == cp.id }
            if (scan == null) {
                reasons.add("Brak skanu ${cp.id}")
                return@forEachIndexed
            }
            if (s.scans.indexOf(scan) != i) reasons.add("Zła kolejność skanu ${cp.id}")
            if (scan.distanceM < 0) {
                reasons.add("Skan ${cp.id} bez pozycji GPS")
            } else if (scan.distanceM > route.radiusM) {
                reasons.add("Skan ${cp.id} ${scan.distanceM.toInt()} m od punktu (max ${route.radiusM.toInt()} m)")
            }
        }

        // 6. Ślad GPS musi przejść obok każdego punktu
        route.checkpoints.forEach { cp ->
            val min = s.points.minOfOrNull { dist(it.lat, it.lng, cp.lat, cp.lng) }
            if (min == null) {
                reasons.add("Trasa GPS omija ${cp.id}")
            } else if (min > TRACK_TOLERANCE_M) {
                reasons.add("Trasa GPS omija ${cp.id} (najbliżej ${min.toInt()} m)")
            }
        }

        return Verdict(reasons.isEmpty(), reasons)
    }

    private fun dist(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val r = FloatArray(1)
        Location.distanceBetween(lat1, lng1, lat2, lng2, r)
        return r[0].toDouble()
    }

    private fun fmtPace(s: Double): String {
        val sec = s.toLong()
        return "%d:%02d".format(sec / 60, sec % 60)
    }
}