package com.charles.livecaptionn.monetization

import android.os.Bundle
import androidx.credentials.CustomCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleCredentialTest {
    @Test fun handlesGoogleButtonAndDefaultResultsOnly() {
        val sample = GoogleIdTokenCredential.Builder()
            .setId("example@example.invalid").setIdToken("local-test").build()
        assertTrue(sample === parseGoogleSignIn(sample))
        for (type in listOf(
            GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL,
            GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_SIWG_CREDENTIAL,
        )) {
            val parsed = parseGoogleSignIn(CustomCredential(type, sample.data))
            assertEquals(sample.id, parsed.id)
            assertEquals(sample.idToken, parsed.idToken)
        }
        assertTrue(runCatching { parseGoogleSignIn(CustomCredential("unknown", sample.data)) }.isFailure)
        assertTrue(runCatching {
            parseGoogleSignIn(CustomCredential(GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL, Bundle()))
        }.isFailure)
    }
}
