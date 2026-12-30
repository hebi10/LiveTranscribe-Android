package com.charles.livecaptionn.monetization

import android.app.Activity
import android.content.Context
import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Same UI contract as withAds. Never retains a Context or initializes an SDK. */
@Suppress("UNUSED_PARAMETER")
internal class AdsConsentController(context: Context) {
    val state: StateFlow<ConsentUiState> = MutableStateFlow(ConsentUiState())
    fun refresh(activity: Activity) = Unit
    fun showPrivacyOptions(activity: Activity) = Unit
}

@Suppress("UNUSED_PARAMETER")
@Composable
internal fun HomeAdBanner(visible: Boolean) = Unit
