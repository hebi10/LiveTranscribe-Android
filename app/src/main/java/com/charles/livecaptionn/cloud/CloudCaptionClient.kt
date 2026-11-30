package com.charles.livecaptionn.cloud

import android.content.Context
import android.util.AtomicFile
import com.charles.livecaptionn.BuildConfig
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

enum class CloudPairingResult {
    SUCCESS,
    UNAVAILABLE,
    INVALID_CODE,
    REJECTED,
    NETWORK_FAILURE,
    STORAGE_FAILURE,
}

/** App-wide pairing and active relay connections. Construction never opens a connection. */
class CloudCaptionClient(context: Context) {
    private val transport = RelayCaptionTransport.create(BuildConfig.OPENAI_CAPTION_RELAY_URL)
    private val credentialStore = transport?.let { PairingCredentialStore(context.noBackupFilesDir, it.originId) }
    private val lock = Any()
    private val pairingOperations = Mutex()
    private val activeSessions = mutableSetOf<CloudCaptionSession>()
    private var credential = credentialStore?.read()
    private var revoking = false

    val isConfigured: Boolean get() = transport != null
    val isPaired: Boolean get() = synchronized(lock) { credential != null && !revoking }

    suspend fun pair(code: String): CloudPairingResult = withContext(Dispatchers.IO) {
        val relay = transport ?: return@withContext CloudPairingResult.UNAVAILABLE
        val store = checkNotNull(credentialStore)
        val enteredCode = code.trim()
        if (!RELAY_PAIRING_CODE.matches(enteredCode)) return@withContext CloudPairingResult.INVALID_CODE
        pairingOperations.withLock {
            if (isPaired) return@withLock CloudPairingResult.SUCCESS
            when (val response = relay.pair(enteredCode)) {
                is RelayPairResponse.Paired -> {
                    val saved = synchronized(lock) {
                        if (!store.write(response.token)) false
                        else {
                            credential = response.token
                            true
                        }
                    }
                    if (saved) CloudPairingResult.SUCCESS else {
                        relay.revoke(response.token)
                        CloudPairingResult.STORAGE_FAILURE
                    }
                }

                RelayPairResponse.Rejected -> CloudPairingResult.REJECTED
                RelayPairResponse.Unavailable -> CloudPairingResult.NETWORK_FAILURE
            }
        }
    }

    suspend fun revokePairing(): CloudPairingResult = withContext(Dispatchers.IO) {
        val relay = transport ?: return@withContext CloudPairingResult.UNAVAILABLE
        val store = checkNotNull(credentialStore)
        pairingOperations.withLock {
            val (token, sessions) = synchronized(lock) {
                val current = credential ?: return@withLock CloudPairingResult.SUCCESS
                revoking = true
                current to activeSessions.toList()
            }
            try {
                sessions.forEach { it.abort() }
                if (!relay.revoke(token)) return@withLock CloudPairingResult.NETWORK_FAILURE
                synchronized(lock) {
                    credential = null
                    if (store.write(null)) CloudPairingResult.SUCCESS else CloudPairingResult.STORAGE_FAILURE
                }
            } finally {
                synchronized(lock) { revoking = false }
            }
        }
    }

    /** The caller starts this session after the user consent and audio permissions are valid. */
    fun createSession(
        task: CloudCaptionTask,
        language: String,
        onEvent: (CloudCaptionEvent) -> Unit,
    ): CloudCaptionSession {
        lateinit var session: CloudCaptionSession
        var usedCredential: String? = null
        session = RelayCaptionSession(task, connect = connect@{ listener ->
            val relay = transport ?: return@connect RelayConnection.Rejected("config")
            if (language !in RELAY_CAPTURE_LANGUAGES) return@connect RelayConnection.Rejected("config")
            synchronized(lock) {
                val token = credential?.takeUnless { revoking }
                    ?: return@synchronized RelayConnection.Rejected("auth")
                usedCredential = token
                val socket = relay.connect(task, language, token, listener)
                activeSessions += session
                RelayConnection.Connected(socket)
            }
        }, onEvent = { event ->
            if (event == CloudCaptionEvent.Error("auth")) retireCredential(usedCredential)
            onEvent(event)
        }, onTerminated = {
            synchronized(lock) { activeSessions.remove(session) }
        })
        return session
    }

    private fun retireCredential(rejected: String?) {
        val sessions = synchronized(lock) {
            if (rejected == null || credential != rejected) return
            credential = null
            credentialStore?.write(null)
            activeSessions.toList()
        }
        sessions.forEach { it.abort() }
    }
}

/** App-private storage excluded from Android backup and tied to one configured relay origin. */
private class PairingCredentialStore(directory: File, private val origin: String) {
    private val file = AtomicFile(File(directory, "cloud-caption-pairing.json"))

    fun read(): String? = try {
        val stored = JSONObject(file.readFully().toString(Charsets.UTF_8))
        (stored.opt("token") as? String)?.takeIf {
            stored.opt("origin") == origin && RELAY_PAIRING_TOKEN.matches(it)
        }
    } catch (_: IOException) {
        null
    } catch (_: JSONException) {
        null
    }

    fun write(token: String?): Boolean {
        val output = try {
            file.startWrite()
        } catch (_: IOException) {
            return false
        }
        return try {
            val stored = JSONObject().put("origin", origin).put("token", token ?: JSONObject.NULL)
            output.write(stored.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
            read() == token
        } catch (_: IOException) {
            file.failWrite(output)
            false
        } catch (_: JSONException) {
            file.failWrite(output)
            false
        }
    }
}
