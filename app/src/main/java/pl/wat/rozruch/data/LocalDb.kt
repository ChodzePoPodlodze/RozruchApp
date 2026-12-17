package pl.wat.rozruch.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

// ===== Niskopoziomowa obsługa plików JSON (folder files/db w pamięci aplikacji) =====
object LocalDb {
    const val USERS = "users.json"
    const val ROUTES = "routes.json"
    const val SESSION = "session.json"
    fun runsFile(uid: String) = "runs_$uid.json"

    private var dir: File? = null
    private val mutex = Mutex()

    fun init(context: Context) {
        if (dir != null) return
        val d = File(context.filesDir, "db")
        d.mkdirs()
        dir = d
    }

    fun folder(): File = dir ?: error("LocalDb.init() nie zostało wywołane")

    fun readRaw(name: String): JSONObject? {
        val f = File(folder(), name)
        if (!f.exists()) return null
        return try {
            JSONObject(f.readText())
        } catch (e: Exception) {
            null
        }
    }

    // zapis przez plik tymczasowy, żeby przy awarii nie zostawić uszkodzonego pliku
    fun writeRaw(name: String, obj: JSONObject) {
        val target = File(folder(), name)
        val tmp = File(folder(), "$name.tmp")
        tmp.writeText(obj.toString(2))
        if (!tmp.renameTo(target)) {
            target.delete()
            tmp.renameTo(target)
        }
    }

    fun deleteRaw(name: String) {
        File(folder(), name).delete()
    }

    fun exists(name: String): Boolean = File(folder(), name).exists()

    // operacje na plikach w tle i po kolei (bez wyścigów)
    suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock { block() }
    }
}