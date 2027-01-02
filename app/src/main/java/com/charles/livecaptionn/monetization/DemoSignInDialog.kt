package com.charles.livecaptionn.monetization

import android.content.res.ColorStateList
import android.os.Build
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.widget.doAfterTextChanged
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

@Composable
internal fun DemoSignInDialog(wallet: WalletState, dismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var entry by remember { mutableStateOf<EditText?>(null) }
    var valid by remember { mutableStateOf(false) }
    var attempted by remember { mutableStateOf(false) }
    val cancel = {
        scope.cancel()
        entry?.text?.clear()
        dismiss()
    }
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = cancel,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("데모 계정 / Demo") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Enter access code")
                // Keep the edit buffer out of SavedState, content capture and Autofill.
                AndroidView(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    factory = { context ->
                        EditText(context).apply {
                            isSaveEnabled = false
                            isSaveFromParentEnabled = false
                            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
                            }
                            setSingleLine(true)
                            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or
                                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                            hint = "32 letters or digits"
                            // An overlong paste must fail validation, never be shortened to a valid code.
                            filters = arrayOf(InputFilter.LengthFilter(33))
                            doAfterTextChanged { valid = it != null && validDemoCode(it) }
                            entry = this
                        }
                    },
                    onReset = null,
                    onRelease = {
                        it.text.clear()
                        entry = null
                    },
                    update = {
                        it.isEnabled = !wallet.busy
                        it.setTextColor(colors.onSurface.toArgb())
                        it.setHintTextColor(colors.onSurfaceVariant.toArgb())
                        it.backgroundTintList = ColorStateList.valueOf(colors.primary.toArgb())
                    }
                )
                if (wallet.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (attempted) wallet.message?.let { Text(it, color = colors.error) }
            }
        },
        confirmButton = {
            Button(enabled = valid && !wallet.busy && wallet.loginReady, onClick = {
                val code = entry?.text?.toString()
                if (code != null && validDemoCode(code)) {
                    attempted = true
                    scope.launch { TimeWallet.signInDemo(code) }
                }
            }) { Text("Sign in") }
        },
        dismissButton = { TextButton(onClick = cancel) { Text("Cancel") } }
    )
}
