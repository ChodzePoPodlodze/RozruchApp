package pl.wat.rozruch.data

import org.json.JSONArray
import org.json.JSONObject
import pl.wat.rozruch.run.RunState
import pl.wat.rozruch.run.Verdict
import java.time.Instant
import java.time.ZoneId

// ===== Lokalna kopia danych w plikach JSON =====
//  - kopia danych z Firebase do pracy bez internetu
//  - kolejka biegów zapisanych offline (synced = false), wysyłanych po odzyskaniu połączenia
class LocalStore {
    private val zone = ZoneId.of("Europe/Warsaw")

    // ---------------- użytkownicy ----------------

    private fun usersJson(): List<JSONObject> {
        val arr = LocalDb.readRaw(LocalDb.USERS)?.optJSONArray("users") ?: return emptyList()
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    private fun toProfile(o: JSONObject) = UserProfile(
        uid = o.getString("uid"),
        email = o.optString("email"),
        name = o.optString("name", "(bez nazwy)"),
        role = Role.from(o.optString("role")),
        supervisorId = o.optString("supervisorId").trim().takeIf { it.isNotBlank() },
        routeId = o.optString("routeId").trim().takeIf { it.isNotBlank() }
    )

    private fun roleName(r: Role) = when (r) {
        Role.RUNNER -> "runner"
        Role.SUPERVISOR -> "supervisor"
        Role.UNKNOWN -> "unknown"
    }

    // dodaje albo aktualizuje użytkownika (zachowuje e-mail i hash hasła, jeśli już były)
    private fun upsertUser(p: UserProfile, email: String?) {
        val root = LocalDb.readRaw(LocalDb.USERS) ?: JSONObject()
        val arr = root.optJSONArray("users") ?: JSONArray()
        var found: JSONObject? = null
        for (i in 0 until arr.length()) {
            val u = arr.getJSONObject(i)
            if (u.optString("uid") == p.uid) found = u
        }
        val u = found ?: JSONObject().also { arr.put(it) }
        u.put("uid", p.uid)
        u.put("name", p.name)
        u.put("role", roleName(p.role))
        if (p.supervisorId != null) u.put("supervisorId", p.supervisorId) else u.remove("supervisorId")
        if (p.routeId != null) u.put("routeId", p.routeId) else u.remove("routeId")
        val mail = email ?: p.email.takeIf { it.isNotBlank() }
        if (mail != null) u.put("email", mail)
        root.put("users", arr)
        LocalDb.writeRaw(LocalDb.USERS, root)
    }

    suspend fun cacheUser(p: UserProfile, email: String? = null) {
        LocalDb.io { upsertUser(p, email) }
    }

    suspend fun cacheUsers(list: List<UserProfile>) {
        LocalDb.io { list.forEach { upsertUser(it, null) } }
    }

    suspend fun findUserByEmail(email: String): UserProfile? = LocalDb.io {
        usersJson()
            .firstOrNull { it.optString("email").trim().equals(email.trim(), ignoreCase = true) }
            ?.let { toProfile(it) }
    }

    suspend fun getUser(uid: String): UserProfile? = LocalDb.io {
        usersJson().firstOrNull { it.optString("uid") == uid }?.let { toProfile(it) }
    }

    suspend fun getSubordinates(supervisorUid: String): List<UserProfile> = LocalDb.io {
        usersJson()
            .filter { it.optString("supervisorId").trim() == supervisorUid }
            .map { toProfile(it) }
            .sortedBy { it.name }
    }

    suspend fun getCachedPasswordHash(uid: String): String? = LocalDb.io {
        usersJson().firstOrNull { it.optString("uid") == uid }
            ?.optString("cachedHash")
            ?.takeIf { it.isNotBlank() }
    }

    suspend fun setCachedPasswordHash(uid: String, hash: String) {
        LocalDb.io {
            val root = LocalDb.readRaw(LocalDb.USERS) ?: return@io
            val arr = root.optJSONArray("users") ?: return@io
            for (i in 0 until arr.length()) {
                val u = arr.getJSONObject(i)
                if (u.optString("uid") == uid) {
                    u.put("cachedHash", hash)
                    u.put("lastOnlineLogin", System.currentTimeMillis())
                }
            }
            LocalDb.writeRaw(LocalDb.USERS, root)
        }
    }

    // ---------------- trasy ----------------

    suspend fun cacheRoute(r: Route) {
        LocalDb.io {
            val root = LocalDb.readRaw(LocalDb.ROUTES) ?: JSONObject()
            val old = root.optJSONArray("routes") ?: JSONArray()
            val list = JSONArray()
            for (i in 0 until old.length()) {
                val o = old.getJSONObject(i)
                if (o.optString("id") != r.id) list.put(o)
            }
            val cps = JSONArray()
            r.checkpoints.forEach {
                cps.put(
                    JSONObject().put("id", it.id).put("order", it.order)
                        .put("lat", it.lat).put("lng", it.lng).put("qr", it.qr)
                )
            }
            list.put(
                JSONObject()
                    .put("id", r.id).put("name", r.name)
                    .put("radiusM", r.radiusM).put("minDistanceM", r.minDistanceM)
                    .put("windowStart", r.windowStart).put("windowEnd", r.windowEnd)
                    .put("startLat", r.startLat).put("startLng", r.startLng)
                    .put("checkpoints", cps)
            )
            root.put("routes", list)
            LocalDb.writeRaw(LocalDb.ROUTES, root)
        }
    }

    suspend fun getRoute(routeId: String): Route? = LocalDb.io {
        val arr = LocalDb.readRaw(LocalDb.ROUTES)?.optJSONArray("routes") ?: return@io null
        val o = (0 until arr.length()).map { arr.getJSONObject(it) }
            .firstOrNull { it.optString("id") == routeId.trim() } ?: return@io null
        val cps = o.optJSONArray("checkpoints") ?: JSONArray()
        Route(
            id = o.getString("id"),
            name = o.optString("name", routeId),
            radiusM = o.optDouble("radiusM", 30.0),
            minDistanceM = o.optDouble("minDistanceM", 0.0),
            windowStart = o.optString("windowStart", "06:00"),
            windowEnd = o.optString("windowEnd", "08:00"),
            startLat = o.optDouble("startLat", 0.0),
            startLng = o.optDouble("startLng", 0.0),
            checkpoints = (0 until cps.length()).map { i ->
                val c = cps.getJSONObject(i)
                Checkpoint(c.getString("id"), c.optInt("order"), c.getDouble("lat"), c.getDouble("lng"), c.optString("qr"))
            }.sortedBy { it.order }
        )
    }

    // ---------------- biegi ----------------

    private fun runsList(uid: String): List<JSONObject> {
        val arr = LocalDb.readRaw(LocalDb.runsFile(uid))?.optJSONArray("runs") ?: return emptyList()
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    private fun writeRuns(uid: String, list: List<JSONObject>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        LocalDb.writeRaw(LocalDb.runsFile(uid), JSONObject().put("userId", uid).put("runs", arr))
    }

    private fun upsertRuns(uid: String, newRuns: List<JSONObject>) {
        val ids = newRuns.map { it.optString("id") }.toSet()
        val kept = runsList(uid).filter { it.optString("id") !in ids }
        writeRuns(uid, kept + newRuns)
    }

    // nowy bieg zawsze najpierw trafia do JSON jako "do wysłania"
    suspend fun newPendingRun(profile: UserProfile, s: RunState, verdict: Verdict): String {
        val durationS = ((s.endedAt - s.startedAt) / 1000).coerceAtLeast(0)
        val pace = if (s.distanceM > 50) (durationS / (s.distanceM / 1000.0)).toLong() else 0L
        val date = Instant.ofEpochMilli(s.startedAt).atZone(zone).toLocalDate().toString()
        val id = "${profile.uid}_${s.startedAt}"   // stałe ID = brak duplikatów

        val track = JSONArray()
        s.points.forEach { track.put(JSONObject().put("lat", it.lat).put("lng", it.lng).put("t", it.time)) }

        val scans = JSONArray()
        s.scans.forEach {
            scans.put(
                JSONObject().put("checkpointId", it.checkpointId).put("time", it.time)
                    .put("lat", it.lat).put("lng", it.lng).put("distanceM", it.distanceM)
            )
        }

        val run = JSONObject()
            .put("id", id)
            .put("userId", profile.uid)
            .put("supervisorId", profile.supervisorId ?: "")
            .put("routeId", profile.routeId ?: "")
            .put("date", date)
            .put("startedAt", s.startedAt)
            .put("endedAt", s.endedAt)
            .put("durationS", durationS)
            .put("distanceM", s.distanceM)
            .put("avgPaceSecPerKm", pace)
            .put("pointsCount", s.points.size)
            .put("jumps", s.jumps)
            .put("mockLocation", s.mockDetected)
            .put("track", track)
            .put("scans", scans)
            .put("status", verdict.status)
            .put("failReasons", JSONArray(verdict.reasons))
            .put("synced", false)

        LocalDb.io { upsertRuns(profile.uid, listOf(run)) }
        return id
    }

    suspend fun addPendingRuns(uid: String, runs: List<JSONObject>) {
        LocalDb.io { upsertRuns(uid, runs) }
    }

    suspend fun pendingRuns(uid: String): List<JSONObject> = LocalDb.io {
        runsList(uid).filter { !it.optBoolean("synced", true) }
    }

    suspend fun pendingCount(uid: String): Int = LocalDb.io {
        runsList(uid).count { !it.optBoolean("synced", true) }
    }

    suspend fun markSynced(uid: String, runId: String) {
        LocalDb.io {
            val list = runsList(uid)
            list.filter { it.optString("id") == runId }.forEach { it.put("synced", true) }
            writeRuns(uid, list)
        }
    }

    // zapis kopii biegów pobranych z Firebase (niewysłane biegi zostają)
    suspend fun cacheRemoteRuns(uid: String, remote: List<RunInfo>) {
        LocalDb.io {
            val remoteIds = remote.map { it.id }.toSet()
            val pending = runsList(uid).filter { !it.optBoolean("synced", true) && it.optString("id") !in remoteIds }
            writeRuns(uid, remote.map { runToJson(it) } + pending)
        }
    }

    suspend fun getRunsForUsers(uids: List<String>): List<RunInfo> = LocalDb.io {
        uids.flatMap { uid -> runsList(uid).map { parseRun(it) } }.sortedByDescending { it.startedAt }
    }

    private fun runToJson(r: RunInfo): JSONObject {
        val scans = JSONArray()
        r.scans.forEach {
            scans.put(JSONObject().put("checkpointId", it.checkpointId).put("time", it.time).put("distanceM", it.distanceM))
        }
        val track = JSONArray()
        r.track.forEach { track.put(JSONObject().put("lat", it.first).put("lng", it.second)) }
        return JSONObject()
            .put("id", r.id)
            .put("userId", r.userId)
            .put("routeId", r.routeId)
            .put("date", r.date)
            .put("startedAt", r.startedAt)
            .put("endedAt", r.startedAt + r.durationS * 1000)
            .put("durationS", r.durationS)
            .put("distanceM", r.distanceM)
            .put("avgPaceSecPerKm", r.paceSecPerKm)
            .put("jumps", r.jumps)
            .put("mockLocation", r.mockLocation)
            .put("scans", scans)
            .put("track", track)
            .put("status", r.status)
            .put("failReasons", JSONArray(r.failReasons))
            .put("synced", true)
    }

    private fun parseRun(o: JSONObject): RunInfo {
        val reasons = o.optJSONArray("failReasons") ?: JSONArray()
        val scans = o.optJSONArray("scans") ?: JSONArray()
        val track = o.optJSONArray("track") ?: JSONArray()
        return RunInfo(
            id = o.optString("id"),
            userId = o.optString("userId"),
            routeId = o.optString("routeId"),
            date = o.optString("date"),
            status = o.optString("status", "PENDING"),
            failReasons = (0 until reasons.length()).map { reasons.getString(it) },
            startedAt = o.optLong("startedAt"),
            durationS = o.optLong("durationS"),
            distanceM = o.optDouble("distanceM", 0.0),
            paceSecPerKm = o.optLong("avgPaceSecPerKm"),
            jumps = o.optLong("jumps"),
            mockLocation = o.optBoolean("mockLocation"),
            scans = (0 until scans.length()).map { i ->
                val s = scans.getJSONObject(i)
                ScanInfo(s.optString("checkpointId", "?"), s.optLong("time"), s.optDouble("distanceM", -1.0))
            },
            track = (0 until track.length()).map { i ->
                val p = track.getJSONObject(i)
                p.getDouble("lat") to p.getDouble("lng")
            },
            synced = o.optBoolean("synced", true)
        )
    }

    // ---------------- dane demo ----------------

    suspend fun demoSeeded(uid: String): Boolean = LocalDb.io { LocalDb.exists("demo_$uid.flag") }

    suspend fun markDemoSeeded(uid: String) {
        LocalDb.io { LocalDb.writeRaw("demo_$uid.flag", JSONObject().put("seeded", true)) }
    }

    // ---------------- sesja ----------------

    suspend fun loadSession(): StoredSession? = LocalDb.io {
        val o = LocalDb.readRaw(LocalDb.SESSION) ?: return@io null
        val uid = o.optString("uid")
        if (uid.isBlank()) null else StoredSession(uid, o.optBoolean("offline"))
    }

    suspend fun saveSession(uid: String, offline: Boolean) {
        LocalDb.io { LocalDb.writeRaw(LocalDb.SESSION, JSONObject().put("uid", uid).put("offline", offline)) }
    }

    suspend fun clearSession() {
        LocalDb.io { LocalDb.deleteRaw(LocalDb.SESSION) }
    }
}