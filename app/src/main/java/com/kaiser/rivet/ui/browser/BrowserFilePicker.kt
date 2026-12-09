package com.kaiser.rivet.ui.browser

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.webkit.MimeTypeMap
import android.webkit.WebChromeClient.FileChooserParams
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.kaiser.rivet.browser.BrowserFailure
import com.kaiser.rivet.browser.BrowserSession
import com.kaiser.rivet.browser.UploadInput

private class PickerReply {
    var callback: ((Array<Uri>?) -> Unit)? = null

    fun finish(uris: Array<Uri>?) {
        val reply = callback
        callback = null
        reply?.invoke(uris)
    }
}

@Composable
internal fun BrowserFilePicker(session: BrowserSession) {
    val context = LocalContext.current
    val reply = remember(session) { PickerReply() }
    fun finish(uris: List<Uri>) {
        reply.finish(uris.takeIf { it.isNotEmpty() && it.all { uri -> userGrantedDocument(context, uri) } }?.toTypedArray())
    }
    val single = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        finish(listOfNotNull(uri))
    }
    val many = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), ::finish)
    DisposableEffect(session) {
        session.userFilePicker = { spec, callback ->
            if (reply.callback != null) false else {
                reply.callback = callback
                try {
                    val mimeMap = MimeTypeMap.getSingleton()
                    val accept = try { UploadInput.tokens(spec.accept) } catch (_: BrowserFailure) { emptyList() }
                    val types = accept.mapNotNull {
                        when {
                            '/' in it -> it
                            it.startsWith('.') -> mimeMap.getMimeTypeFromExtension(it.removePrefix("."))
                            else -> null
                        }
                    }.distinct().ifEmpty { listOf("*/*") }.toTypedArray()
                    if (spec.mode == FileChooserParams.MODE_OPEN_MULTIPLE) many.launch(types) else single.launch(types)
                    true
                } catch (_: RuntimeException) {
                    reply.callback = null
                    false
                }
            }
        }
        onDispose { session.userFilePicker = null; reply.finish(null) }
    }
}

internal fun userGrantedDocument(context: Context, uri: Uri): Boolean {
    val authority = uri.authority?.substringAfterLast('@') ?: return false
    if (uri.scheme != "content") return false
    // A picker result is untrusted; never return Rivet's own providers to a page.
    @Suppress("DEPRECATION")
    val own = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PROVIDERS).providers
    if (own.orEmpty().any { authority in it.authority.orEmpty().split(';') }) return false
    return context.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) ==
        PackageManager.PERMISSION_GRANTED
}
