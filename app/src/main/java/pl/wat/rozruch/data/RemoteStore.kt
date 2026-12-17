package pl.wat.rozruch.data

import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.GeoPoint
import com.google.firebase.firestore.MemoryCacheSettings
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.firestore
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.util.Date

// ===== Zdalna baza: Cloud Firestore =====
class RemoteStore {
    private val db = Firebase.firestore

    init {
        // wyłączamy pamięć offline Firestore – tę rolę pełnią nasze pliki JSON
        try {
            db.firestoreSettings = FirebaseFirestoreSettings.Builder()
                .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build())
                .build()
        } catch (e: Exception) {
            // ustawienia można zmienić tylko przed pierwszym użyciem – ignorujemy
        }
    }

    // każde zapytanie max 8 s, potem uznajemy serwer za niedostępny
    private suspend fun <T> call(block: suspend () -> T): T = withTimeout(8_000) { block() }

    suspend fun getUser(uid: String): UserProfile? = call {
        val s = db.collection("users").document(uid).get(Source.SERVER).await()
        if (s.exists()) toProfile(s) else null
    }

    suspend fun getSubordinates(supervisorUid: String): List<UserProfile> = call {
        db.collection("users").whereEqualTo("supervisorId", supervisorUid)
            .get(Source.SERVER).await()
            .documents.map { toProfile(it) }.sortedBy { it.name }
    }

    suspend fun getRoute(routeId: String): Route? = call {
        val s = db.collection("routes").document(routeId.trim()).get(Source.SERVER).await()
        if (!s.exists()) return@call null
        val start = s.getGeoPoint("start")
        val cps = (s.get("checkpoints") as? List<*>).orEmpty().mapNotNull { item ->
            val m = item as? Map<*, *> ?: return@mapNotNull null
            val gp = m["location"] as? GeoPoint ?: return@mapNotNull null
            Checkpoint(
                id = m["id"] as? String ?: "?",
                order = (m["order"] as? Number)?.toInt() ?: 0,
                lat = gp.latitude,
                lng = gp.longitude,
                qr = (m["qr"] as? String).orEmpty()
            )
        }.sortedBy { it.order }
        Route(
            id = s.id,
            name = s.getString("name") ?: s.id,
            radiusM = s.getDouble("radiusM") ?: 30.0,
            minDistanceM = s.getDouble("minDistanceM") ?: 0.0,
            windowStart = s.getString("windowStart") ?: "06:00",
            windowEnd = s.getString("windowEnd") ?: "08:00",
            startLat = start?.latitude ?: 0.0,
            startLng = start?.longitude ?: 0.0,
            checkpoints = cps
        )
    }

    suspend fun getRunsOfUser(uid: String): List<RunInfo> = call {
        db.collection("runs").whereEqualTo("userId", uid)
            .get(Source.SERVER).await()
            .documents.map { parseRun(it) }
    }

    suspend fun getRunsOfSupervisor(supervisorUid: String): List<RunInfo> = call {
        db.collection("runs").whereEqualTo("supervisorId", supervisorUid)
            .get(Source.SERVER).await()
            .documents.map { parseRun(it) }
    }

    // wysłanie biegu zapisanego lokalnie (JSON -> Firestore)
    suspend fun uploadRun(o: JSONObject) {
        call {
            db.collection("runs").document(o.getString("id")).set(toFirestoreMap(o)).await()
        }
    }

    // ---------- konwersje ----------

    private fun toProfile(s: DocumentSnapshot) = UserProfile(
        uid = s.id,
        email = "",
        name = s.getString("name") ?: "(bez nazwy)",
        role = Role.from(s.getString("role")),
        supervisorId = s.getString("supervisorId")?.trim()?.takeIf { it.isNotBlank() },
        routeId = s.getString("routeId")?.trim()?.takeIf { it.isNotBlank() }
    )

    private fun parseRun(d: DocumentSnapshot) = RunInfo(
        id = d.id,
        userId = d.getString("userId") ?: "",
        routeId = d.getString("routeId") ?: "",
        date = d.getString("date") ?: "",
        status = d.getString("status") ?: "PENDING",
        failReasons = (d.get("failReasons") as? List<*>)?.filterIsInstance<String>() ?: emptyList(),
        startedAt = d.getTimestamp("startedAt")?.toDate()?.time ?: 0L,
        durationS = d.getLong("durationS") ?: 0L,
        distanceM = d.getDouble("distanceM") ?: 0.0,
        paceSecPerKm = d.getLong("avgPaceSecPerKm") ?: 0L,
        jumps = d.getLong("jumps") ?: 0L,
        mockLocation = d.getBoolean("mockLocation") ?: false,
        scans = (d.get("scans") as? List<*>).orEmpty().mapNotNull { s ->
            val m = s as? Map<*, *> ?: return@mapNotNull null
            ScanInfo(
                checkpointId = m["checkpointId"] as? String ?: "?",
                time = (m["time"] as? Timestamp)?.toDate()?.time ?: 0L,
                distanceM = (m["distanceM"] as? Number)?.toDouble() ?: -1.0
            )
        },
        track = (d.get("track") as? List<*>).orEmpty().mapNotNull { p ->
            val m = p as? Map<*, *> ?: return@mapNotNull null
            val lat = (m["lat"] as? Number)?.toDouble() ?: return@mapNotNull null
            val lng = (m["lng"] as? Number)?.toDouble() ?: return@mapNotNull null
            lat to lng
        },
        synced = true
    )

    private fun toFirestoreMap(o: JSONObject): Map<String, Any> {
        val track = o.optJSONArray("track") ?: JSONArray()
        val scans = o.optJSONArray("scans") ?: JSONArray()
        val reasons = o.optJSONArray("failReasons") ?: JSONArray()
        return hashMapOf(
            "userId" to o.optString("userId"),
            "supervisorId" to o.optString("supervisorId"),
            "routeId" to o.optString("routeId"),
            "date" to o.optString("date"),
            "startedAt" to Timestamp(Date(o.optLong("startedAt"))),
            "endedAt" to Timestamp(Date(o.optLong("endedAt"))),
            "durationS" to o.optLong("durationS"),
            "distanceM" to o.optDouble("distanceM", 0.0),
            "avgPaceSecPerKm" to o.optLong("avgPaceSecPerKm"),
            "pointsCount" to o.optInt("pointsCount", track.length()),
            "jumps" to o.optLong("jumps"),
            "mockLocation" to o.optBoolean("mockLocation"),
            "track" to (0 until track.length()).map { i ->
                val p = track.getJSONObject(i)
                mapOf("lat" to p.getDouble("lat"), "lng" to p.getDouble("lng"), "t" to p.optLong("t"))
            },
            "scans" to (0 until scans.length()).map { i ->
                val s = scans.getJSONObject(i)
                mapOf(
                    "checkpointId" to s.optString("checkpointId"),
                    "time" to Timestamp(Date(s.optLong("time"))),
                    "lat" to s.optDouble("lat", 0.0),
                    "lng" to s.optDouble("lng", 0.0),
                    "distanceM" to s.optDouble("distanceM", -1.0)
                )
            },
            "status" to o.optString("status"),
            "failReasons" to (0 until reasons.length()).map { reasons.getString(it) },
            "demo" to o.optBoolean("demo"),
            "createdAt" to FieldValue.serverTimestamp()
        )
    }
}