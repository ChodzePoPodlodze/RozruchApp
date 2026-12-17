package pl.wat.rozruch.run

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

// Zapis stanu biegu do pliku, żeby nic nie zginęło po zamknięciu apki
object RunStore {
    private const val FILE = "run_state.json"

    fun save(context: Context, s: RunState) {
        val dir = context.filesDir
        val target = File(dir, FILE)
        if (s.startedAt == 0L) {
            target.delete()
            return
        }

        val o = JSONObject()
        o.put("ownerUid", s.ownerUid)
        o.put("running", s.running)
        o.put("startedAt", s.startedAt)
        o.put("endedAt", s.endedAt)
        o.put("distanceM", s.distanceM)
        o.put("jumps", s.jumps)
        o.put("mockDetected", s.mockDetected)
        s.lastAccuracy?.let { o.put("lastAccuracy", it.toDouble()) }
        s.savedRunId?.let { o.put("savedRunId", it) }
        s.verdictOk?.let { o.put("verdictOk", it) }

        val pts = JSONArray()
        s.points.forEach {
            pts.put(
                JSONObject()
                    .put("lat", it.lat)
                    .put("lng", it.lng)
                    .put("t", it.time)
                    .put("acc", it.accuracy.toDouble())
            )
        }
        o.put("points", pts)

        val scans = JSONArray()
        s.scans.forEach {
            scans.put(
                JSONObject()
                    .put("checkpointId", it.checkpointId)
                    .put("time", it.time)
                    .put("lat", it.lat)
                    .put("lng", it.lng)
                    .put("distanceM", it.distanceM)
            )
        }
        o.put("scans", scans)

        val reasons = JSONArray()
        s.verdictReasons.forEach { reasons.put(it) }
        o.put("verdictReasons", reasons)

        // zapis przez plik tymczasowy, żeby nie zostawić uszkodzonego pliku
        val tmp = File(dir, "$FILE.tmp")
        tmp.writeText(o.toString())
        tmp.renameTo(target)
    }

    fun load(context: Context): RunState? = try {
        val f = File(context.filesDir, FILE)
        if (!f.exists()) {
            null
        } else {
            val o = JSONObject(f.readText())
            val pts = o.optJSONArray("points") ?: JSONArray()
            val scans = o.optJSONArray("scans") ?: JSONArray()
            val reasons = o.optJSONArray("verdictReasons") ?: JSONArray()

            RunState(
                ownerUid = o.optString("ownerUid", ""),
                running = o.optBoolean("running"),
                startedAt = o.optLong("startedAt"),
                endedAt = o.optLong("endedAt"),
                points = (0 until pts.length()).map { i ->
                    val p = pts.getJSONObject(i)
                    TrackPoint(
                        lat = p.getDouble("lat"),
                        lng = p.getDouble("lng"),
                        time = p.getLong("t"),
                        accuracy = p.optDouble("acc", 0.0).toFloat()
                    )
                },
                distanceM = o.optDouble("distanceM", 0.0),
                jumps = o.optInt("jumps"),
                mockDetected = o.optBoolean("mockDetected"),
                lastAccuracy = if (o.has("lastAccuracy")) o.getDouble("lastAccuracy").toFloat() else null,
                scans = (0 until scans.length()).map { i ->
                    val s = scans.getJSONObject(i)
                    ScanRecord(
                        checkpointId = s.getString("checkpointId"),
                        time = s.getLong("time"),
                        lat = s.getDouble("lat"),
                        lng = s.getDouble("lng"),
                        distanceM = s.getDouble("distanceM")
                    )
                },
                savedRunId = if (o.has("savedRunId")) o.getString("savedRunId") else null,
                verdictOk = if (o.has("verdictOk")) o.getBoolean("verdictOk") else null,
                verdictReasons = (0 until reasons.length()).map { reasons.getString(it) }
            )
        }
    } catch (e: Exception) {
        null
    }
}