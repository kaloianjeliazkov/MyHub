package dev.myhub.banking.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * Bank login inside the app. When the bank sends us to the redirect URL
 * (https://localhost/callback?code=…), we catch it here, so there is nothing to copy-paste.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BankLoginDialog(
    url: String,
    redirectPrefix: String,
    onCallback: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Log in to your bank", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                }
                AndroidView(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    factory = { ctx ->
                        var handled = false
                        fun catchRedirect(u: String?): Boolean {
                            if (u == null || !u.startsWith(redirectPrefix)) return false
                            if (!handled) { handled = true; onCallback(u) }
                            return true
                        }
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                    val u = request.url.toString()
                                    if (catchRedirect(u)) return true
                                    val scheme = request.url.scheme?.lowercase()
                                    if (scheme != "http" && scheme != "https") {
                                        // e.g. intent:// links that open the bank's own app
                                        runCatching {
                                            val intent = Intent.parseUri(u, Intent.URI_INTENT_SCHEME).apply {
                                                addCategory(Intent.CATEGORY_BROWSABLE)
                                                component = null
                                                selector = null
                                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            }
                                            ctx.startActivity(intent)
                                        }
                                        return true
                                    }
                                    return false
                                }

                                override fun onPageStarted(view: WebView, u: String?, favicon: Bitmap?) {
                                    if (catchRedirect(u)) view.stopLoading()
                                }
                            }
                            loadUrl(url)
                        }
                    },
                )
            }
        }
    }
}
