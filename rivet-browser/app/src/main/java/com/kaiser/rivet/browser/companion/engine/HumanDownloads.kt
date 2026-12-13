package com.kaiser.rivet.browser.companion.engine

import android.app.Activity
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.kaiser.rivet.browser.companion.BrowserChrome
import com.kaiser.rivet.browser.companion.ManualBrowser
import com.kaiser.rivet.browser.companion.R
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Executors

// The site never chooses a path, handler or name. The OS picker is opened only by a local tap.
internal class HumanDownloads(private val context: Context, private val browser: ManualBrowser) {
    private class Transfer(val visit: TabVisit, val input: InputStream) {
        var request = 0
        @Volatile var cancelled = false
        var copying = false
    }

    private val main = Handler(Looper.getMainLooper())
    private val writer = Executors.newSingleThreadExecutor()
    private var active: Transfer? = null
    private var request = 1024
    private var message = 0
    private var saved: Uri? = null
    private var bar: LinearLayout? = null
    private val expiry = Runnable { active?.takeUnless { it.copying }?.let { cancel(it) } }

    fun attach(chrome: BrowserChrome) {
        bar = chrome.transfers
        render()
    }

    fun detach() {
        bar?.removeAllViews()
        bar = null
    }

    fun offer(visit: TabVisit, input: InputStream) {
        if (active != null || !browser.manual || browser.live !== visit || bar == null) {
            runCatching { input.close() }
            if (active != null) browser.blocked(visit, ManualBrowser.Notice.FILE_LIMIT)
            return
        }
        saved = null
        active = Transfer(visit, input)
        message = R.string.file_offer
        main.postDelayed(expiry, 60_000)
        render()
    }

    fun abandon(visit: TabVisit) {
        val transfer = active ?: return
        if (transfer.visit === visit && !transfer.copying) cancel(transfer)
    }

    private fun choose(transfer: Transfer) {
        if (transfer !== active || transfer.request != 0 || transfer.visit !== browser.live || !browser.manual) return
        val activity = bar?.context as? Activity ?: return
        if (request >= 65535) return cancel(transfer, R.string.file_error)
        transfer.request = ++request
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/octet-stream")
            .putExtra(Intent.EXTRA_TITLE, "download.bin")
        try {
            activity.startActivityForResult(intent, request)
        } catch (_: Exception) {
            cancel(transfer, R.string.file_error)
        }
    }

    fun result(code: Int, data: Intent?) {
        val transfer = active ?: return
        if (code == 0 || transfer.request != code || transfer.copying) return
        val uri = data?.data
        if (uri?.scheme != ContentResolver.SCHEME_CONTENT || transfer.visit !== browser.live ||
            !browser.manual) return cancel(transfer)
        main.removeCallbacks(expiry)
        transfer.copying = true
        message = R.string.file_pending
        browser.transferring(true)
        render()
        writer.execute {
            val ok = runCatching {
                transfer.input.use { input ->
                    context.contentResolver.openOutputStream(uri, "w")?.use { out ->
                        copy(input, out) { transfer.cancelled }
                    } ?: false
                }
            }.getOrDefault(false)
            main.post {
                if (transfer === active) {
                    active = null
                    saved = uri.takeIf { ok && !transfer.cancelled }
                    message = if (saved != null) R.string.file_saved else R.string.file_error
                    browser.transferring(false)
                    render()
                }
            }
        }
    }

    private fun cancel(transfer: Transfer, reason: Int = 0) {
        if (transfer !== active) return
        main.removeCallbacks(expiry)
        transfer.cancelled = true
        runCatching { transfer.input.close() }
        if (!transfer.copying) {
            active = null
            message = reason
        } else {
            message = R.string.file_error
        }
        render()
    }

    fun shutdown() {
        active?.let { cancel(it) }
        detach()
        writer.shutdownNow()
    }

    private fun open(uri: Uri) {
        if (saved !== uri || !browser.manual) return
        val activity = bar?.context as? Activity ?: return
        val view = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            activity.startActivity(Intent.createChooser(view, null))
        } catch (_: Exception) {
            saved = null
            render()
        }
    }

    private fun dismiss() {
        saved = null
        message = 0
        render()
    }

    private fun render() {
        val row = bar ?: return
        row.removeAllViews()
        if (message == 0 || !browser.manual) return
        row.addView(TextView(row.context).apply { setText(message) })
        val controls = LinearLayout(row.context)
        row.addView(controls)
        fun button(id: Int, action: () -> Unit) {
            controls.addView(Button(row.context).apply {
                isAllCaps = false
                setText(id)
                setOnClickListener { if (browser.manual) action() }
            })
        }
        val current = active
        if (current != null) {
            if (current.request == 0) button(R.string.file_save) { choose(current) }
            button(R.string.file_cancel) { cancel(current) }
        } else {
            saved?.let { button(R.string.file_open) { open(it) } }
            button(R.string.file_close, ::dismiss)
        }
    }

    companion object {
        internal fun copy(input: InputStream, output: OutputStream, cancelled: () -> Boolean): Boolean {
            var remaining = 128_000_000
            val buffer = ByteArray(32 * 1024)
            while (!cancelled()) {
                val n = input.read(buffer)
                if (n == -1) return !cancelled()
                if (n <= 0 || n > remaining || cancelled()) return false
                output.write(buffer, 0, n)
                remaining -= n
            }
            return false
        }
    }
}
