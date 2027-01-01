package com.charles.livecaptionn.monetization

import kotlinx.coroutines.delay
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
    val mutable = MutableStateFlow(WalletState())
    var generation = 0L
        private set

    fun changeAccount(signedIn: Boolean) {
        generation++
        mutable.value = WalletState(signedIn = signedIn, loginReady = true)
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
        val session = generation
        fun stale() = session != generation || !current()
        return requests.withLock {
            if (stale()) return@withLock false
            val owner = mutable.value.accountId
            if (owner == null && request !== WalletRequest.balance) return@withLock false

            suspend fun send(force: Boolean, operation: WalletRequest = request): WalletReply {
                val bearer = credential(force)
                if (stale() || bearer.isNullOrBlank()) return WalletReply(401)
                return post(bearer, operation)
            }

            // Deletion requires fresh reauthentication and an explicit confirmation for every attempt.
            val deleting = request === WalletRequest.delete
            val first = send(deleting)
            val reply = if (first.status == 401 && !deleting && !stale()) send(true) else first
            if (stale()) return@withLock false
            // A delayed Play verification does not invalidate the user's existing time.
            // Re-read the server ledger once. Never count a balance reply as a verified receipt.
            val recovering = request.op == "purchase" && reply.status != 200 && reply.status != 401
            val snapshot = if (recovering) send(false, WalletRequest.balance) else reply
            if (stale()) return@withLock false
            val balance = if (snapshot.status == 200 && snapshot.body != null)
                parseWalletBalance(snapshot.body, owner) else null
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
