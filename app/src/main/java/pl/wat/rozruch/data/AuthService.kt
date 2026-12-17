package pl.wat.rozruch.data

import com.google.firebase.Firebase
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.auth
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest

// ===== Logowanie: Firebase Authentication + tryb offline =====
class AuthService(private val local: LocalStore, private val remote: RemoteStore) {
    private val auth = Firebase.auth

    // hasło po logowaniu offline trzymamy TYLKO w pamięci (nie na dysku),
    // żeby po powrocie internetu po cichu zalogować się do Firebase i zsynchronizować dane
    private var memCredentials: Pair<String, String>? = null

    data class LoginResult(val profile: UserProfile, val online: Boolean)

    val firebaseEmail: String? get() = auth.currentUser?.email

    suspend fun signIn(email: String, password: String, networkAvailable: Boolean): LoginResult {
        val mail = email.trim().lowercase()
        val h = hash("$mail:$password")

        // 1. jest internet -> Firebase
        if (networkAvailable) {
            val firebaseOk = try {
                withTimeoutOrNull(10_000) {
                    auth.signInWithEmailAndPassword(mail, password).await()
                } != null
            } catch (e: FirebaseAuthInvalidCredentialsException) {
                throw Exception("Zły e-mail lub hasło")
            } catch (e: FirebaseAuthInvalidUserException) {
                throw Exception("Zły e-mail lub hasło")
            } catch (e: FirebaseNetworkException) {
                false
            }

            if (firebaseOk) {
                val fbUid = auth.currentUser?.uid ?: throw Exception("Błąd logowania Firebase")
                val profile = (try { remote.getUser(fbUid) } catch (e: Exception) { null })
                    ?: local.getUser(fbUid)
                    ?: throw Exception("Brak profilu w bazie dla tego konta")
                val withEmail = profile.copy(email = mail)
                local.cacheUser(withEmail, mail)        // kopia profilu w JSON
                local.setCachedPasswordHash(fbUid, h)   // do logowania offline
                memCredentials = null
                return LoginResult(withEmail, online = true)
            }
        }

        // 2. brak internetu -> porównanie z zapamiętanym hashem
        val cached = local.findUserByEmail(mail)
            ?: throw Exception("Brak internetu. Pierwsze logowanie na tym telefonie wymaga połączenia.")
        val cachedHash = local.getCachedPasswordHash(cached.uid)
            ?: throw Exception("Brak internetu. Pierwsze logowanie na tym telefonie wymaga połączenia.")
        if (cachedHash != h) throw Exception("Zły e-mail lub hasło")

        memCredentials = mail to password
        return LoginResult(cached, online = false)
    }

    // przed synchronizacją: upewniamy się, że jest sesja Firebase tego użytkownika
    suspend fun ensureFirebaseSession(p: UserProfile): Boolean {
        if (auth.currentUser?.uid == p.uid) return true
        val c = memCredentials ?: return false
        return try {
            withTimeoutOrNull(10_000) { auth.signInWithEmailAndPassword(c.first, c.second).await() } != null &&
                    auth.currentUser?.uid == p.uid
        } catch (e: Exception) {
            false
        }
    }

    fun signOut() {
        auth.signOut()
        memCredentials = null
    }

    companion object {
        // hash SHA-256 – hasła nigdy nie zapisujemy jawnym tekstem
        fun hash(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
                .joinToString("") { "%02x".format(it) }
    }
}