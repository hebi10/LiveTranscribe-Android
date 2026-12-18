package com.charles.livecaptionn.account

import android.app.Activity
import android.content.Context
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import com.charles.livecaptionn.BuildConfig
import com.charles.livecaptionn.monetization.SubscriptionController
import com.charles.livecaptionn.monetization.TimeBilling
import com.charles.livecaptionn.monetization.TimeProduct
import com.charles.livecaptionn.monetization.TimeReceipt
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import java.io.EOFException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

internal enum class AccountAccess { DISABLED, LOGIN_ONLY, WALLET }

internal fun accountAccess(debug: Boolean, appId: String, projectId: String, apiKey: String,
    webClientId: String, origin: String, integrityProject: Long): AccountAccess = when {
    debug || appId.isBlank() || projectId.isBlank() || apiKey.isBlank() || webClientId.isBlank() ->
        AccountAccess.DISABLED
    !origin.startsWith("https://") || integrityProject <= 0L -> AccountAccess.LOGIN_ONLY
    else -> AccountAccess.WALLET
}

internal fun configuredAccess() = accountAccess(
    BuildConfig.DEBUG, BuildConfig.LIVE_FIREBASE_APP_ID, BuildConfig.LIVE_FIREBASE_PROJECT_ID,
    BuildConfig.LIVE_FIREBASE_API_KEY, BuildConfig.LIVE_GOOGLE_WEB_CLIENT_ID,
    BuildConfig.LIVE_SERVICE_URL, BuildConfig.PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER
)

internal enum class ReceiptAction { OTHER_ACCOUNT, WAIT, VERIFY }

internal fun TimeReceipt.action(accountId: String) = when {
    owner != accountId -> ReceiptAction.OTHER_ACCOUNT
    !purchased -> ReceiptAction.WAIT
    else -> ReceiptAction.VERIFY
}

data class AccountState(
    val configured: Boolean = false,
    val walletConfigured: Boolean = false,
    val signedIn: Boolean = false,
    val email: String? = null,
    val remainingSeconds: Long? = null,
    val busy: Boolean = false,
    val checkoutOpen: Boolean = false,
    val deletionRequested: Boolean = false,
    val prices: Map<Int, String> = emptyMap(),
    val history: List<TimeEntry> = emptyList(),
    val message: String? = null
) {
    private val walletAvailable get() = configured && walletConfigured && signedIn &&
        !busy && !checkoutOpen && !deletionRequested
    val canStart get() = walletAvailable && (remainingSeconds ?: 0L) > 0
    val canCheckout get() = walletAvailable && remainingSeconds != null && prices.isNotEmpty()
}

/** Called only after this refresh has obtained a wallet from the server for the same user. */
internal fun AccountState.pendingCredit(failure: Exception): AccountState {
    val retryable = when (failure) {
        is WalletFailure -> failure.code in setOf(408, 409, 429) || failure.code in 500..599
        is SocketTimeoutException, is SocketException, is UnknownHostException, is EOFException -> true
        else -> false
    }
    if (!retryable) throw failure
    return copy(prices = emptyMap(), message = "결제를 확인 중입니다. 잠시 후 다시 조회해 주세요.")
}

/** Main-thread only. An ordinary resume or connection event cannot resolve a Play sheet. */
internal class WalletRefreshQueue {
    private var pending: Boolean? = null

    fun request(state: AccountState, resolveCheckout: Boolean): Boolean {
        if (state.busy) {
            // A result can arrive inside launchBillingFlow, before checkoutOpen is set.
            pending = pending == true || resolveCheckout
            return false
        }
        return !state.checkoutOpen || resolveCheckout
    }

    fun take(): Boolean? = pending.also { pending = null }
}

class AccountController(context: Context) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val access = configuredAccess()
    private val auth = configuredAuth()
    private val walletConfigured = auth != null && access == AccountAccess.WALLET
    private val api by lazy { WalletApi(app) }
    private val credentials by lazy { CredentialManager.create(app) }
    private val mutable = MutableStateFlow(identity())
    val state = mutable.asStateFlow()
    private var billing: TimeBilling? = null
    private val refreshQueue = WalletRefreshQueue()
    private var accountId: String? = null
    @Volatile private var walletUid: String? = null

    private fun configuredAuth(): FirebaseAuth? {
        if (access == AccountAccess.DISABLED) return null
        return try {
            val options = FirebaseOptions.Builder()
                .setApplicationId(BuildConfig.LIVE_FIREBASE_APP_ID)
                .setProjectId(BuildConfig.LIVE_FIREBASE_PROJECT_ID)
                .setApiKey(BuildConfig.LIVE_FIREBASE_API_KEY)
                .build()
            val client = FirebaseApp.getApps(app).firstOrNull { it.name == "live" }
                ?: FirebaseApp.initializeApp(app, options, "live")
            FirebaseAuth.getInstance(client)
        } catch (_: Exception) {
            null
        }
    }

    private fun identity(message: String? = null): AccountState {
        val user = auth?.currentUser
        return AccountState(configured = auth != null, walletConfigured = walletConfigured,
            signedIn = user != null, email = user?.email, message = message)
    }

    private fun resetIdentity(message: String? = null) {
        walletUid = null
        accountId = null
        mutable.value = identity(message).copy(busy = mutable.value.busy)
    }

    internal fun bindBilling(subscription: SubscriptionController) {
        if (!walletConfigured) return
        billing?.onChanged = null
        billing = subscription.timeBilling.also { client ->
            client.onChanged = { purchaseResult -> scheduleRefresh(resolveCheckout = purchaseResult) }
        }
    }

    // Never cache Firebase tokens in settings, saved state, logs or intent extras.
    private suspend fun token(): String {
        if (!walletConfigured) throw WalletFailure(403)
        val user = auth?.currentUser ?: throw WalletFailure(401)
        val value = user.getIdToken(false).await().token
        if (value.isNullOrBlank() || auth.currentUser?.uid != user.uid) throw WalletFailure(401)
        return value
    }

    suspend fun ticket(): String? {
        if (!walletConfigured || !state.value.canStart) return null
        val user = auth?.currentUser ?: return null
        if (user.uid != walletUid) return null
        return api.ticket(token()).takeIf { auth.currentUser?.uid == user.uid && walletUid == user.uid }
    }

    private fun runExclusive(action: suspend () -> Unit) {
        if (mutable.value.busy || auth == null) return
        mutable.value = mutable.value.copy(busy = true, message = null)
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: GetCredentialCancellationException) {
                resetIdentity("로그인을 취소했습니다.")
            } catch (failure: Exception) {
                val message = when ((failure as? WalletFailure)?.code) {
                    401 -> "다시 로그인해 주세요."
                    403 -> "Play 설치와 테스트 계정 권한을 확인해 주세요."
                    409 -> "결제를 확인 중입니다. 잠시 후 다시 조회해 주세요."
                    else -> if (auth.currentUser == null) "Google 로그인에 실패했습니다. 다시 시도해 주세요."
                        else "계정 정보를 확인하지 못했습니다. 연결 후 다시 조회해 주세요."
                }
                resetIdentity(message)
            } finally {
                mutable.value = mutable.value.copy(busy = false)
                refreshQueue.take()?.let { scheduleRefresh(resolveCheckout = it) }
            }
        }
    }

    internal fun signIn(activity: Activity) {
        if (auth == null || mutable.value.signedIn) return
        runExclusive {
            val option = GetSignInWithGoogleOption.Builder(BuildConfig.LIVE_GOOGLE_WEB_CLIENT_ID).build()
            val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
            val result = credentials.getCredential(activity, request).credential
            require(result.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL)
            val google = GoogleIdTokenCredential.createFrom(result.data)
            auth.signInWithCredential(GoogleAuthProvider.getCredential(google.idToken, null)).await()
            resetIdentity()
            if (walletConfigured) syncWallet()
        }
    }

    internal fun signOut() {
        if (mutable.value.checkoutOpen || auth == null) return
        runExclusive {
            auth.signOut()
            resetIdentity()
            credentials.clearCredentialState(ClearCredentialStateRequest())
        }
    }

    internal fun requestDeletion() {
        if (!walletConfigured || !mutable.value.signedIn || mutable.value.checkoutOpen) return
        runExclusive {
            val uid = auth?.currentUser?.uid ?: throw WalletFailure(401)
            if (walletUid != null && uid != walletUid) throw WalletFailure(401)
            val receipt = api.deleteAccount(token())
            check(receipt.deleting)
            applyWallet(receipt, uid)
        }
    }

    fun refresh() = scheduleRefresh(resolveCheckout = false)

    // Explicit recovery for a lost Play callback. It never launches a new purchase.
    internal fun checkPurchases() = scheduleRefresh(resolveCheckout = true)

    private fun scheduleRefresh(resolveCheckout: Boolean) {
        // Billing callbacks and service shutdown can arrive off the main thread.
        scope.launch { requestRefresh(resolveCheckout) }
    }

    private fun requestRefresh(resolveCheckout: Boolean) {
        if (auth == null || !refreshQueue.request(mutable.value, resolveCheckout)) return
        val uid = auth.currentUser?.uid
        if (!walletConfigured || uid == null) {
            resetIdentity(mutable.value.message)
            return
        }
        if (walletUid != uid) resetIdentity()
        runExclusive { syncWallet() }
    }

    private fun applyWallet(snapshot: WalletSnapshot, uid: String) {
        if (auth?.currentUser?.uid != uid) throw WalletFailure(401)
        walletUid = uid
        accountId = snapshot.accountId
        mutable.value = identity().copy(
            busy = true, remainingSeconds = snapshot.seconds, deletionRequested = snapshot.deleting,
            history = snapshot.history,
            message = if (snapshot.deleting) "탈퇴 요청을 접수했습니다. 확인이 끝날 때까지 이용이 중단됩니다." else null
        )
    }

    private suspend fun syncWallet() {
        if (!walletConfigured) return
        val uid = auth?.currentUser?.uid ?: throw WalletFailure(401)
        val bearer = token()
        val wallet = api.wallet(bearer)
        applyWallet(wallet, uid)
        if (wallet.deleting) return
        val play = billing
        val outstanding = play?.outstanding()
        if (auth.currentUser?.uid != uid) throw WalletFailure(401)
        if (play == null || outstanding == null) {
            mutable.value = mutable.value.copy(message = "Play 연결 후 충전할 수 있습니다.")
            return
        }
        var pending = false
        var foreign = false
        for (receipt in outstanding) {
            when (receipt.action(wallet.accountId)) {
                ReceiptAction.OTHER_ACCOUNT -> { foreign = true; continue }
                ReceiptAction.WAIT -> { pending = true; continue }
                ReceiptAction.VERIFY -> Unit
            }
            // The server verifies ownership, grants once and consumes. Never increment locally.
            val confirmed = try {
                api.credit(bearer, receipt)
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                if (auth.currentUser?.uid != uid) throw WalletFailure(401)
                mutable.value = mutable.value.pendingCredit(failure)
                return
            }
            check(wallet.accountId == confirmed.accountId)
            applyWallet(confirmed, uid)
            if (confirmed.deleting) return
        }
        val prices = if (pending || foreign) emptyMap() else play.prices()
        if (auth.currentUser?.uid != uid) throw WalletFailure(401)
        mutable.value = mutable.value.copy(prices = prices, message = when {
            foreign -> "미처리 결제가 있습니다. 구매할 때 사용한 계정으로 로그인해 주세요."
            pending -> "결제 대기 중입니다. 승인되면 다시 조회해 주세요."
            prices.isEmpty() -> "충전 상품을 확인하지 못했습니다. 잠시 후 다시 조회해 주세요."
            else -> null
        })
    }

    internal fun checkout(activity: Activity, minutes: Int) {
        val current = mutable.value
        if (!current.canCheckout) return
        val product = TimeProduct.catalog.singleOrNull { it.minutes == minutes } ?: return
        val price = current.prices[minutes] ?: return
        val play = billing ?: return
        runExclusive {
            val uid = auth?.currentUser?.uid ?: throw WalletFailure(401)
            if (uid != walletUid) throw WalletFailure(401)
            val prepared = api.prepare(token(), product)
            check(prepared.accountId == accountId && !prepared.deleting)
            val receipts = play.outstanding()
            if (auth.currentUser?.uid != uid) throw WalletFailure(401)
            if (receipts == null || receipts.isNotEmpty() || prepared.seconds != current.remainingSeconds) {
                syncWallet()
                return@runExclusive
            }
            if (play.launch(activity, product.minutes, price, prepared.accountId)) {
                mutable.value = mutable.value.copy(checkoutOpen = true, prices = emptyMap(),
                    message = "결제 확인 중입니다.")
            } else {
                mutable.value = mutable.value.copy(prices = emptyMap(),
                    message = "결제를 열지 못했습니다. 가격을 다시 조회해 주세요.")
            }
        }
    }
}
