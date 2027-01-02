package com.charles.livecaptionn.monetization

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class WalletReply(val status: Int, val body: String? = null)

/** Accessed on Main. Serialize snapshots, but invalidate the session immediately on sign-out. */
internal class WalletLedger(
    private val credential: suspend (forceRefresh: Boolean) -> String?,
    private val post: suspend (bearer: String, request: WalletRequest) -> WalletReply
) {
    private val requests = Mutex()
    // This credential never enters observable state, saved state, Firebase or Play.
    private var demoBearer: String? = null
    val mutable = MutableStateFlow(WalletState())
    var generation = 0L
        private set

    fun changeAccount(signedIn: Boolean) {
        generation++
        demoBearer = null
        mutable.value = WalletState(signedIn = signedIn, loginReady = true)
    }

    suspend fun accessToken(forceRefresh: Boolean = false): String? {
        if (!mutable.value.signedIn) return null
        if (mutable.value.demo) return demoBearer
        val session = generation
        return credential(forceRefresh)?.takeIf { generation == session }
    }

    suspend fun signInDemo(code: String): Boolean {
        val initial = mutable.value
        if (initial.signedIn || initial.busy || !initial.loginReady || !validDemoCode(code)) return false
        val session = generation
        mutable.value = initial.copy(busy = true, message = null)
        try {
            val bearer = "review-v1.$code"
            val reply = post(bearer, WalletRequest.balance)
            currentCoroutineContext().ensureActive()
            if (generation != session) return false
            val balance = if (reply.status == 200 && reply.body != null)
                parseWalletBalance(reply.body, null) else null
            if (balance == null || balance.salesEnabled) {
                val message = when (reply.status) {
                    401, 403 -> "데모 코드를 확인해 주세요. Check the access code."
                    429 -> "잠시 후 다시 시도해 주세요. Try again later."
                    else -> "데모 계정을 확인하지 못했습니다. Please try again."
                }
                mutable.value = initial.copy(message = message)
                return false
            }
            generation++
            demoBearer = bearer
            mutable.value = WalletState(signedIn = true, loginReady = true, demo = true,
                seconds = balance.seconds, images = balance.images, accountId = balance.accountId,
                audioActive = balance.audioActive)
            return true
        } finally {
            if (generation == session) mutable.value = mutable.value.copy(busy = false)
        }
    }

    /** A socket may close before the relay settles the last audio reservation. */
    suspend fun refreshAfterAudio(current: () -> Boolean) {
        val session = generation
        // Check once immediately, then at most four more times across the 10 s lease.
        // Never hold the request mutex over a delay or follow a new account/session.
        for (wait in longArrayOf(0L, 500L, 1_500L, 3_000L, 5_500L)) {
            delay(wait)
            if (session != generation || !current() || !execute(WalletRequest.balance, current)) return
            if (!mutable.value.audioActive) return
        }
        if (session == generation && current()) {
            mutable.value = mutable.value.copy(seconds = null,
                message = "번역 시간 정산을 확인하지 못했습니다. 잠시 뒤 잔액을 다시 확인해 주세요.")
        }
    }

    suspend fun execute(request: WalletRequest, current: () -> Boolean = { true }): Boolean {
        if (!mutable.value.signedIn) return false
        val demo = mutable.value.demo
        if (demo && (request === WalletRequest.delete || request.op == "purchase")) return false
        val session = generation
        fun stale() = session != generation || !current()
        return requests.withLock {
            if (stale()) return@withLock false
            val owner = mutable.value.accountId
            if (owner == null && request !== WalletRequest.balance) return@withLock false

            suspend fun send(force: Boolean, operation: WalletRequest = request): WalletReply {
                val bearer = accessToken(force)
                if (stale() || bearer.isNullOrBlank()) return WalletReply(401)
                return post(bearer, operation)
            }

            // Deletion requires fresh reauthentication and an explicit confirmation for every attempt.
            val deleting = request === WalletRequest.delete
            val first = send(deleting)
            val reply = if (first.status == 401 && !demo && !deleting && !stale()) send(true) else first
            if (stale()) return@withLock false
            // A delayed Play verification does not invalidate the user's existing time.
            // Re-read the server ledger once. Never count a balance reply as a verified receipt.
            val recovering = request.op == "purchase" && reply.status != 200 && reply.status != 401
            val snapshot = if (recovering) send(false, WalletRequest.balance) else reply
            if (stale()) return@withLock false
            val balance = if (snapshot.status == 200 && snapshot.body != null)
                parseWalletBalance(snapshot.body, owner) else null
            if (demo && (snapshot.status == 401 || snapshot.status == 403 || balance?.salesEnabled == true)) {
                changeAccount(false)
                mutable.value = mutable.value.copy(message = "데모 계정에 다시 로그인해 주세요. Sign in again.")
                return@withLock false
            }
            val state = mutable.value
            if (balance == null) {
                mutable.value = state.failed(snapshot.status)
                return@withLock false
            }
            mutable.value = state.copy(
                accountId = balance.accountId, seconds = balance.seconds, images = balance.images,
                salesEnabled = balance.salesEnabled, audioActive = balance.audioActive, message = null,
                prices = if (balance.salesEnabled && !recovering) state.prices else emptyMap()
            )
            !recovering
        }
    }
}

internal fun validDemoCode(value: CharSequence): Boolean =
    value.length == 32 && value.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }
