package com.charles.livecaptionn.monetization

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.Credential
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.Purchase
import com.charles.livecaptionn.BuildConfig
import com.charles.livecaptionn.cloud.isRelayOrigin
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Process-wide account state. The relay is authoritative for every balance and trial. */
internal object TimeWallet {
    val enabled: Boolean get() = BuildConfig.TIME_METERING_ENABLED
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val ledger = WalletLedger(::idToken, WalletApi::post)
    private val mutable = ledger.mutable
    val state: StateFlow<WalletState> = mutable.asStateFlow()
    private val play = TimeBilling(ledger, scope)
    private var auth: FirebaseAuth? = null
    private var credentials: CredentialManager? = null
    private var webClientId = ""
    private var uid: String? = null
    private var checking: Job? = null

    @SuppressLint("DiscouragedApi") // The resource exists only in builds configured for Firebase.
    fun initialize(context: Context) {
        if (!enabled || auth != null) return
        val app = context.applicationContext
        try {
            val id = app.resources.getIdentifier("default_web_client_id", "string", app.packageName)
            check(id != 0 && isRelayOrigin(BuildConfig.CAPTION_RELAY_ORIGIN))
            webClientId = app.getString(id).trim()
            check(webClientId.isNotBlank())
            credentials = CredentialManager.create(app)
            val firebase = FirebaseAuth.getInstance()
            auth = firebase
            syncAccount()
            firebase.addAuthStateListener { syncAccount() }
        } catch (_: Exception) {
            // An incomplete configuration must never opt a metered build into free translation.
            mutable.value = WalletState(message = "이 버전에서는 Google 로그인을 준비할 수 없습니다.")
        }
    }

    private fun syncAccount() {
        val user = auth?.currentUser?.takeIf { user ->
            user.providerData.any { it.providerId == GoogleAuthProvider.PROVIDER_ID }
        }
        if (mutable.value.loginReady && uid == user?.uid) return
        checking?.cancel()
        uid = user?.uid
        ledger.changeAccount(uid != null)
        play.accountChanged()
        if (uid != null) onResume()
    }

    private suspend fun idToken(forceRefresh: Boolean): String? {
        val session = ledger.generation
        val user = auth?.currentUser?.takeIf { it.uid == uid } ?: return null
        return try {
            withTimeoutOrNull(10_000L) { user.getIdToken(forceRefresh).await().token }
                ?.takeIf { session == ledger.generation && user.uid == auth?.currentUser?.uid && it.isNotBlank() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    suspend fun token(): String? = withContext(Dispatchers.Main.immediate) { ledger.accessToken() }

    suspend fun refresh(current: () -> Boolean): Boolean = withContext(Dispatchers.Main.immediate) {
        ledger.execute(WalletRequest.balance, current)
    }

    suspend fun refreshAfterAudio(current: () -> Boolean) = withContext(Dispatchers.Main.immediate) {
        ledger.refreshAfterAudio(current)
    }

    suspend fun usage(op: String, id: String, active: Boolean = true): Boolean {
        val request = WalletRequest.usage(op, id, active) ?: return false
        return withContext(Dispatchers.Main.immediate) { ledger.execute(request) }
    }

    fun onResume() {
        if (!enabled || !mutable.value.signedIn || mutable.value.busy || checking?.isActive == true) return
        checking = scope.launch {
            if (ledger.execute(WalletRequest.balance) && !mutable.value.demo) play.restore()
        }
    }

    fun refreshPurchases(reconnect: () -> Unit) {
        if (!mutable.value.demo && !play.ready) reconnect()
        onResume()
    }

    fun bindBilling(billing: BillingClient) {
        if (!enabled) return
        play.bind(billing)
        val previous = checking
        if (previous?.isActive == true && mutable.value.checkoutPending) {
            // A new connection may arrive while a query from the old connection is finishing.
            scope.launch {
                previous.join()
                if (play.ready) onResume()
            }
        } else onResume()
    }

    fun unbindBilling(billing: BillingClient) {
        if (enabled) play.unbind(billing)
    }

    fun onPurchasesUpdated(result: BillingResult, purchases: List<Purchase>?): Boolean =
        enabled && play.onPurchasesUpdated(result, purchases.orEmpty())

    suspend fun purchase(activity: Activity, pack: TimePack, sessionBusy: () -> Boolean) =
        play.purchase(activity, pack, sessionBusy)

    // Used only on the account screen. Do not copy the email into wallet storage or relay bodies.
    fun accountLabel(): String? = auth?.currentUser?.takeIf { it.uid == uid }?.email

    suspend fun signInDemo(code: String) {
        if (!enabled || auth == null || auth?.currentUser != null || uid != null) return
        if (ledger.signInDemo(code)) play.accountChanged()
    }

    fun signIn(activity: Activity) = authenticate(activity, deleting = false)

    fun deleteAccount(activity: Activity) = authenticate(activity, deleting = true)

    private fun authenticate(activity: Activity, deleting: Boolean) {
        val firebase = auth ?: return
        val manager = credentials ?: return
        val current = mutable.value
        if (current.demo || current.busy || deleting != current.signedIn || activity.isFinishing || activity.isDestroyed) return
        if (deleting && (current.checkoutPending || current.accountId == null)) return
        val session = ledger.generation
        mutable.value = current.copy(busy = true, message = null)
        scope.launch {
            try {
                val option = GetSignInWithGoogleOption.Builder(webClientId)
                    .setNonce(UUID.randomUUID().toString()).build()
                val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
                val credential = manager.getCredential(context = activity, request = request).credential
                if (ledger.generation != session) return@launch
                val google = parseGoogleSignIn(credential)
                val proof = GoogleAuthProvider.getCredential(google.idToken, null)
                if (deleting) {
                    val user = firebase.currentUser?.takeIf { it.uid == uid } ?: return@launch
                    // Reauthenticate the current user. Never switch accounts during a deletion.
                    user.reauthenticate(proof).await()
                    if (session != ledger.generation || user.uid != firebase.currentUser?.uid) return@launch
                    if (ledger.execute(WalletRequest.delete)) {
                        clearAccount("계정이 삭제되었습니다.")
                    }
                } else {
                    firebase.signInWithCredential(proof).await()
                    syncAccount()
                }
            } catch (_: NoCredentialException) {
                if (session == ledger.generation) {
                    mutable.value = mutable.value.copy(message = "기기에 Google 계정을 추가한 뒤 다시 시도해 주세요.")
                }
            } catch (_: GetCredentialCancellationException) {
                // Dismissing the chooser leaves the current account unchanged.
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (session == ledger.generation) {
                    mutable.value = mutable.value.copy(message = if (deleting)
                        "계정 삭제를 확인하지 못했습니다. 로그인한 Google 계정으로 다시 인증해 주세요."
                    else "Google 로그인에 실패했습니다. 계정과 연결 상태를 확인해 주세요.")
                }
            } finally {
                if (session == ledger.generation) mutable.value = mutable.value.copy(busy = false)
            }
        }
    }

    fun signOut() {
        if (!mutable.value.signedIn || mutable.value.busy) return
        if (mutable.value.demo) {
            checking?.cancel()
            ledger.changeAccount(false)
            play.accountChanged()
        } else clearAccount(null)
    }

    private fun clearAccount(message: String?) {
        auth?.signOut()
        syncAccount()
        val session = ledger.generation
        mutable.value = mutable.value.copy(busy = true, message = message)
        scope.launch {
            try {
                withTimeoutOrNull(5_000L) {
                    credentials?.clearCredentialState(ClearCredentialStateRequest())
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Firebase has already signed out. The next sign-in always shows the account chooser.
            } finally {
                if (ledger.generation == session) mutable.value = mutable.value.copy(busy = false)
            }
        }
    }
}

internal fun parseGoogleSignIn(credential: Credential): GoogleIdTokenCredential {
    if (credential is GoogleIdTokenCredential) return credential
    check(credential is CustomCredential &&
        (credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL ||
            credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_SIWG_CREDENTIAL)) {
        "Unexpected Google credential type"
    }
    return GoogleIdTokenCredential.createFrom(credential.data)
}
