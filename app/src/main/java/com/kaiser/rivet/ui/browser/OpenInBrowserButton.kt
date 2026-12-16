package com.kaiser.rivet.ui.browser

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import com.kaiser.rivet.R
import com.kaiser.rivet.browser.BrowserFailure
import com.kaiser.rivet.browser.BrowserUrlPolicy

@Composable
internal fun OpenInBrowserButton(url: String, iconOnly: Boolean = false, currentUrl: () -> String?) {
    val context = LocalContext.current
    val enabled = remember(url) { handoffTarget(url) != null }
    val open: () -> Unit = {
        val target = currentUrl()?.let(::handoffTarget)
        if (target != null) {
            val intent = Intent(Intent.ACTION_VIEW, target).addCategory(Intent.CATEGORY_BROWSABLE)
            // Resolve the default web browser, not a native app registered for this page's host.
            intent.selector = Intent(Intent.ACTION_VIEW, Uri.parse("https://browser.invalid/"))
                .addCategory(Intent.CATEGORY_BROWSABLE)
            try { context.startActivity(intent) }
            catch (_: ActivityNotFoundException) {
                Toast.makeText(context, "No browser is available.", Toast.LENGTH_SHORT).show()
            } catch (_: SecurityException) {
                Toast.makeText(context, "Android wouldn’t open this page in your browser.", Toast.LENGTH_SHORT).show()
            }
        }
    }
    if (iconOnly) {
        val ink = MaterialTheme.colorScheme.onSurface
        IconButton(onClick = open, enabled = enabled,
            colors = IconButtonDefaults.iconButtonColors(contentColor = ink, disabledContentColor = ink.copy(alpha = 0.38f))) {
            Icon(painterResource(R.drawable.ic_open_external), "Open in my browser")
        }
    } else {
        TextButton(onClick = open, enabled = enabled) { Text("Open in my browser") }
    }
}

private fun handoffTarget(url: String): Uri? =
    try { Uri.parse(BrowserUrlPolicy.validate(url)).normalizeScheme() } catch (_: BrowserFailure) { null }
