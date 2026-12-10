package com.kaiser.rivet.browser

import android.view.KeyEvent
import android.webkit.WebChromeClient.FileChooserParams
import android.webkit.WebView
import org.json.JSONObject

internal object BrowserUploadInput {
    fun arm(target: BrowserUploadTarget, selector: String, marker: String): String = """
        (() => {
          const sel = ${JSONObject.quote(selector)}, url = ${JSONObject.quote(target.url)};
          const marker = ${JSONObject.quote(marker)};
          if (window !== window.top || location.href !== url) return {error:'page'};
          let inputs;
          try { inputs = document.querySelectorAll(sel); } catch (_) { return {error:'target'}; }
          const input = inputs[0];
          if (inputs.length !== 1 || !(input instanceof HTMLInputElement) ||
              input.type !== 'file' || input.matches(':disabled')) return {error:'target'};
          if (input.hasAttribute('capture')) return {error:'capture'};
          if (input.hasAttribute('webkitdirectory')) return {error:'directory'};
          const accept = input.getAttribute('accept');
          if ((accept || '').length > 4000) return {error:'types'};
          const multiple = input.multiple;
          const until = performance.now() + ${BrowserUploads.TIMEOUT_MS};
          function remove() {
            window.removeEventListener('keydown', activate, true);
            window.removeEventListener(marker, remove);
          }
          function activate(e) {
            if (!e.isTrusted || e.key !== 'F9') return;
            remove();
            e.preventDefault();
            e.stopImmediatePropagation();
            if (performance.now() >= until || location.href !== url || !input.isConnected ||
                document.querySelector(sel) !== input || input.type !== 'file' || input.matches(':disabled') ||
                input.hasAttribute('capture') || input.hasAttribute('webkitdirectory') ||
                input.getAttribute('accept') !== accept || input.multiple !== multiple) return;
            try {
              input.setAttribute('accept', accept ? accept + ',' + marker : marker);
              if (input.showPicker) input.showPicker(); else input.click();
            } finally {
              if (accept === null) input.removeAttribute('accept'); else input.setAttribute('accept', accept);
            }
          }
          window.addEventListener('keydown', activate, true);
          window.addEventListener(marker, remove, {once:true});
          setTimeout(remove, ${BrowserUploads.TIMEOUT_MS});
          return {accept:accept || '', multiple:multiple};
        })()
    """.trimIndent()

    fun parse(raw: String): UploadInput {
        val obj = runCatching { JSONObject(BrowserElementRefs.unwrapJsResult(raw)) }.getOrNull()
        return when (obj?.optString("error")) {
            "" -> {
                val accept = obj.opt("accept") as? String
                val multiple = obj.opt("multiple") as? Boolean
                if (accept == null || multiple == null) throw targetFailure()
                UploadInput(if (multiple) FileChooserParams.MODE_OPEN_MULTIPLE else FileChooserParams.MODE_OPEN,
                    false, listOf(accept))
            }
            "capture" -> throw BrowserFailure("browser_upload_capture", "This input needs camera capture. Rivet cannot capture a file for it.")
            "directory" -> throw BrowserFailure("browser_upload_mode", "Folder uploads are not supported. Choose a file input.")
            "types" -> throw BrowserFailure("browser_upload_type", "The input has too many accepted types to check. Nothing sent.")
            "page" -> throw BrowserUploads.pageChanged()
            else -> throw targetFailure()
        }
    }

    private fun targetFailure() = BrowserFailure("browser_upload_target",
        "The selector must match one enabled file input on the top-level page.")

    fun disarm(view: WebView, marker: String) {
        view.evaluateJavascript("window.dispatchEvent(new Event(${JSONObject.quote(marker)}))", null)
    }

    // A JS click alone does not give Chromium the user activation required by a file input.
    fun activate(view: WebView) {
        view.requestFocus()
        view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_F9))
        view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_F9))
    }
}
