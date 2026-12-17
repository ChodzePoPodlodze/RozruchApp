package pl.wat.rozruch.data

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Random
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

// Przykładowe biegi z ostatnich 2 tygodni – tylko do pokazu aplikacji.
// Tworzone lokalnie jako "do wysłania", synchronizacja wysyła je do Firebase.
object DemoData {
    const val ENABLED = true   // false = bez danych demo

    private val zone = ZoneId.of("Europe/Warsaw")

    private val START = 52.2539 to 20.9003
    private val W1 = 52.2600 to 20.9045
    private val CP1 = 52.2575 to 20.8990
    private val CP2 = 52.2560 to 20.8920
    private val W2 = 52.2510 to 20.8930
    private val W3 = 52.2505 to 20.9010

    private val FULL = listOf(START, W1, CP1, CP2, W2, W3, START)
    private val SHORT = listOf(START, W1, CP1, START)

    private enum class Kind { OK, CAR, NO_CP2, SHORT, SKIP }

    private val PATTERN_GOOD = listOf(Kind.OK)
    private val PATTERN_MIXED = listOf(
        Kind.OK, Kind.OK, Kind.CAR, Kind.OK, Kind.SKIP,
        Kind.OK, Kind.NO_CP2, Kind.OK, Kind.OK, Kind.OK
    )
    private val PATTERN_WEAK = listOf(
        Kind.OK, Kind.SKIP, Kind.SHORT, Kind.OK, Kind.SKIP,
        Kind.SKIP, Kind.OK, Kind.SHORT, Kind.SKIP, Kind.OK
    )

    fun buildRuns(uid: String, email: String, supervisorId: String?): List<JSONObject> {
        val pattern = when {
            email.contains("2") -> PATTERN_MIXED   // zolnierz2
            email.contains("3") -> PATTERN_WEAK    // zolnierz3
            else -> PATTERN_GOOD                   // zolnierz1
        }
        val today = LocalDate.now(zone)
        val days = (1..14).map { today.minusDays(it.toLong()) }
            .filter { it.dayOfWeek.value <= 5 }
            .sorted()

        return days.mapIndexedNotNull { i, day ->
            val kind = pattern[i % pattern.size]
            if (kind == Kind.SKIP) null else makeRun(uid, supervisorId ?: "", day, kind)
        }
    }

    private fun makeRun(uid: String, supervisorId: String, day: LocalDate, kind: Kind): JSONObject {
        val rnd = Random((uid + day).hashCode().toLong())

        val startMs = day.atTime(LocalTime.of(6, 0).plusMinutes(5L + rnd.nextInt(40)))
            .atZone(zone).toInstant().toEpochMilli()

        val paceSecPerKm = if (kind == Kind.CAR) 90.0 else 290.0 + rnd.nextInt(60)
        val speed = 1000.0 / paceSecPerKm
        val legs = if (kind == Kind.SHORT) SHORT else FULL

        val pts = mutableListOf<Pair<Double, Double>>()
        val track = JSONArray()
        var t = startMs
        var dist = 0.0
        var prev = legs.first()
        var cp1Time = 0L
        var cp2Time = 0L

        pts += prev
        track.put(point(prev, t))

        for (k in 0 until legs.size - 1) {
            val a = legs[k]
            val b = legs[k + 1]
            val n = max(1, (meters(a, b) / 10).toInt())
            for (j in 1..n) {
                val f = j.toDouble() / n
                val p = (a.first + (b.first - a.first) * f + rnd.nextGaussian() * 0.00002) to
                        (a.second + (b.second - a.second) * f + rnd.nextGaussian() * 0.00002)
                val d = meters(prev, p)
                dist += d
                t += (d / speed * 1000).toLong()
                pts += p
                track.put(point(p, t))
                prev = p
            }
            if (b == CP1 && cp1Time == 0L) { t += 15_000; cp1Time = t }
            if (b == CP2 && cp2Time == 0L) { t += 15_000; cp2Time = t }
        }

        val scans = JSONArray()
        if (cp1Time > 0) scans.put(scan("CP1", cp1Time, CP1, 3.0 + rnd.nextInt(12)))
        if (cp2Time > 0 && kind != Kind.NO_CP2) scans.put(scan("CP2", cp2Time, CP2, 3.0 + rnd.nextInt(12)))

        val durationS = (t - startMs) / 1000
        val realPace = durationS / (dist / 1000.0)
        val reasons = mutableListOf<String>()
        if (dist < 2500) reasons += "Za krótki dystans: %.2f km (min 2.50 km)".format(dist / 1000)
        if (realPace < 180) reasons += "Nierealnie szybkie tempo: ${fmtPace(realPace)} min/km"
        if (cp2Time == 0L || kind == Kind.NO_CP2) reasons += "Brak skanu CP2"
        if (kind == Kind.SHORT) {
            val closest = pts.minOf { meters(it, CP2) }.toInt()
            reasons += "Trasa GPS omija CP2 (najbliżej $closest m)"
        }

        return JSONObject()
            .put("id", "${uid}_$startMs")
            .put("userId", uid)
            .put("supervisorId", supervisorId)
            .put("routeId", "wat-petla")
            .put("date", day.toString())
            .put("startedAt", startMs)
            .put("endedAt", t)
            .put("durationS", durationS)
            .put("distanceM", dist)
            .put("avgPaceSecPerKm", realPace.toLong())
            .put("pointsCount", pts.size)
            .put("jumps", 0)
            .put("mockLocation", false)
            .put("track", track)
            .put("scans", scans)
            .put("status", if (reasons.isEmpty()) "OK" else "FAIL")
            .put("failReasons", JSONArray(reasons))
            .put("demo", true)
            .put("synced", false)
    }

    private fun point(p: Pair<Double, Double>, t: Long): JSONObject =
        JSONObject().put("lat", p.first).put("lng", p.second).put("t", t)

    private fun scan(id: String, time: Long, cp: Pair<Double, Double>, distM: Double): JSONObject =
        JSONObject().put("checkpointId", id).put("time", time)
            .put("lat", cp.first).put("lng", cp.second).put("distanceM", distM)

    private fun meters(a: Pair<Double, Double>, b: Pair<Double, Double>): Double {
        val r = 6_371_000.0
        val la1 = Math.toRadians(a.first)
        val la2 = Math.toRadians(b.first)
        val dLa = la2 - la1
        val dLo = Math.toRadians(b.second - a.second)
        val h = sin(dLa / 2) * sin(dLa / 2) + cos(la1) * cos(la2) * sin(dLo / 2) * sin(dLo / 2)
        return 2 * r * asin(sqrt(h))
    }

    private fun fmtPace(s: Double): String {
        val sec = s.toLong()
        return "%d:%02d".format(sec / 60, sec % 60)
    }
}