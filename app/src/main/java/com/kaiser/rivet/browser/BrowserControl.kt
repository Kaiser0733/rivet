package com.kaiser.rivet.browser

import android.webkit.WebView
import java.lang.ref.WeakReference
import java.util.UUID
import org.json.JSONObject

internal class BrowserControl(
    view: WebView,
    val page: BrowserUploadTarget,
    val windowId: String,
    val query: BrowserControlQuery,
    val target: BrowserClickTarget,
) {
    val renderer = WeakReference(view)
    var consumed = false
}

internal class BrowserControlQuery(
    private val selector: String? = null,
    private val text: String? = null,
    private val x: Int? = null,
    private val y: Int? = null,
) {
    val tap = x != null && y != null
    private val attempt = UUID.randomUUID().toString()

    private fun locate(): String = if (tap) """
        const viewport = window.visualViewport;
        const x = (viewport ? viewport.width : innerWidth) * $x / 1000;
        const y = (viewport ? viewport.height : innerHeight) * $y / 1000;
        const el = document.elementFromPoint(x, y);
    """ else """
        const sel = ${JSONObject.quote(selector.orEmpty())}, text = ${JSONObject.quote(text.orEmpty())};
        const ref = /^#(\d+)$/.exec(sel);
        const controls = () => document.querySelectorAll('a,button,input,[role=button]');
        let el = ref ? controls()[Number(ref[1])-1] : sel && document.querySelector(sel);
        if (!el && text) el = Array.from(controls()).find(node => {
            const caption = ['submit','button','reset'].includes(node.type) ? node.value : '';
            return (node.innerText || caption || '').toLowerCase().includes(text.toLowerCase());
        });
    """

    // One pending review per node. No dispatch capability or grant lives in the page.
    fun inspect() = script("""
        Object.defineProperty(el, slot, {configurable:true, value:(id, node, owner, parent, value) =>
            id === attempt && node === el && owner === control && parent === form && value === signature});
        return details;
    """)

    fun check() = script("""
        if (!matches()) return false;
        return details;
    """)

    // Hit-test and activation must share a JS turn. Android touch injection could hit another node.
    fun activate(): String {
        val action = if (tap) """
            if (el.matches('textarea,[contenteditable=true]') ||
                (el.tagName === 'INPUT' && ['text','search','url','tel','email','number','password'].includes(el.type))) {
                el.focus();
            } else {
                el.dispatchEvent(new MouseEvent('click', {view:window, clientX:x, clientY:y,
                    bubbles:true, cancelable:true, composed:true, detail:1}));
            }
        """ else "el.click();"
        return script("""
            if (!matches()) return false;
            delete el[slot];
            $action
            return true;
        """)
    }

    private fun script(operation: String): String {
        val script = """
            (() => {
              ${locate()}
              if (!el || !el.isConnected || typeof el.click !== 'function' ||
                  el.closest('iframe,frame,object,embed,canvas')) return false;
              const owner = el.closest('a,button,input,select,textarea,label,[role=button]') || el;
              const control = owner.control || owner;
              if (control.matches(':disabled,[aria-disabled=true]')) return false;
              const form = control.form || control.closest('form');
              const tag = control.tagName.toLowerCase(), type = (control.type || '').toLowerCase();
              const caption = tag === 'input' && ['submit','button','reset'].includes(type) ? control.value : '';
              const visible = tag === 'textarea' || control.isContentEditable ? '' : control.innerText;
              const label = (visible || caption || control.getAttribute('aria-label') || '').trim();
              const risky = type === 'submit' || /submit|send|publish|pay|buy|post|delete|confirm/i.test(label);
              const details = {found:true, risky, inForm:!!form, tag, description:label || tag};
              const signature = JSON.stringify([location.href, details, type, control.name, control.id,
                  control.getAttribute('role'), control.getAttribute('aria-label'), tag === 'button' && control.value,
                  control.href, control.target, control.formAction, control.formMethod, control.formTarget,
                  form && [form.action, form.method, form.target, form.enctype],
                  ${if (tap) "[x,y,scrollX,scrollY]" else "null"}]);
              if (signature.length > 8192) return false;
              const attempt = '$attempt', slot = Symbol.for('rivet.pageControl');
              const matches = () => typeof el[slot] === 'function' &&
                  el[slot](attempt, el, control, form, signature) === true;
              $operation
            })()
        """.trimIndent()
        if (script.length > BrowserEvalPolicy.MAX_SCRIPT_CHARS) {
            throw BrowserFailure("invalid_arguments", "The browser selector or text is too long.")
        }
        return script
    }
}
