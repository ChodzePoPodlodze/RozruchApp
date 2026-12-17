package pl.wat.rozruch.data

// ===== Modele danych aplikacji =====

enum class Role {
    RUNNER, SUPERVISOR, UNKNOWN;

    companion object {
        fun from(value: String?): Role = when (value?.trim()?.lowercase()) {
            "runner" -> RUNNER
            "supervisor" -> SUPERVISOR
            else -> UNKNOWN
        }
    }
}

data class UserProfile(
    val uid: String,
    val email: String,
    val name: String,
    val role: Role,
    val supervisorId: String?,
    val routeId: String? = null
)

data class Checkpoint(
    val id: String,
    val order: Int,
    val lat: Double,
    val lng: Double,
    val qr: String
)

data class Route(
    val id: String,
    val name: String,
    val radiusM: Double,
    val minDistanceM: Double,
    val windowStart: String,
    val windowEnd: String,
    val startLat: Double,
    val startLng: Double,
    val checkpoints: List<Checkpoint>
)

data class ScanInfo(val checkpointId: String, val time: Long, val distanceM: Double)

data class RunInfo(
    val id: String,
    val userId: String,
    val routeId: String,
    val date: String,
    val status: String,
    val failReasons: List<String>,
    val startedAt: Long,
    val durationS: Long,
    val distanceM: Double,
    val paceSecPerKm: Long,
    val jumps: Long,
    val mockLocation: Boolean,
    val scans: List<ScanInfo>,
    val track: List<Pair<Double, Double>>,
    val synced: Boolean = true          // false = zapisany offline, czeka na wysłanie do Firebase
)

// zapisana sesja (kto zalogowany i czy offline)
data class StoredSession(val uid: String, val offline: Boolean)