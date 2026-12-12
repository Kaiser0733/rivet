package com.kaiser.rivet.browser.companion

import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.kaiser.rivet.browser.companion.ManualBrowser.Notice
import com.kaiser.rivet.browser.companion.control.BrowserControl.Owner
import com.kaiser.rivet.browser.companion.engine.Navigation.History

internal class BrowserChrome(context: Context, private val browser: ManualBrowser) : LinearLayout(context) {
    private val status = TextView(context).apply {
        textSize = 18f
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val site = TextView(context).apply { isSaveEnabled = false }
    private val fence = HumanInputFence(context) { browser.manual }
    private val address = EditText(context).apply {
        setHint(R.string.address)
        isSingleLine = true
        isSaveEnabled = false
        setSelectAllOnFocus(true)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_GO) return@setOnEditorActionListener false
            browser.go(text.toString())
            true
        }
    }
    private val go = button(R.string.go) { browser.go(address.text.toString()) }
    private val tabs = arrayOf(
        button(R.string.first_tab) { browser.select(0) },
        button(R.string.second_tab) { browser.select(1) }
    )
    private val add = button(R.string.new_tab, browser::add)
    private val close = button(R.string.close_tab, browser::close)
    private val back = button(R.string.back) { back() }
    private val forward = button(R.string.forward) { browser.history(History.FORWARD) }
    private val reload = button(R.string.reload) { browser.history(History.RELOAD) }
    private val take = button(R.string.take, browser::take)
    private val give = button(R.string.hand_back, browser::handBack)
    private val stop = button(R.string.stop_work, browser::stop)
    private var selectedSlot = browser.slot

    init {
        orientation = VERTICAL
        val inset = (12 * resources.displayMetrics.density).toInt()
        setPadding(inset, inset, inset, inset)
        addView(status)
        addView(site)
        val controls = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(row(tabs[0], tabs[1], add, close))
            addView(row(address, go).apply {
                (address.layoutParams as LayoutParams).weight = 4f
            })
            addView(row(back, forward, reload))
        }
        fence.addView(controls)
        addView(fence)
        addView(row(take, give, stop))
        browser.changed = ::render
        render()
    }

    fun back(): Boolean = browser.history(History.BACK)

    fun render() {
        val state = browser.chrome
        val human = browser.manual
        if (selectedSlot != browser.slot || !human || browser.notice == Notice.PRIVATE) {
            address.text.clear()
        }
        selectedSlot = browser.slot
        status.setText(message(state.owner, state.checkResult, state.paused))
        site.text = browser.origin.takeIf { human }.orEmpty()
        site.visible(site.text.isNotEmpty())
        fence.refresh()
        listOf(address, go, add, close).forEach { it.isEnabled = human }
        tabs.forEachIndexed { index, button ->
            button.visible(index < browser.count)
            button.isSelected = index == browser.selected
            button.isEnabled = human && !button.isSelected
        }
        back.isEnabled = browser.can(History.BACK)
        forward.isEnabled = browser.can(History.FORWARD)
        reload.isEnabled = browser.can(History.RELOAD)
        take.visible(state.owner == Owner.AGENT || state.owner == Owner.HAND_BACK)
        stop.visible(state.paused)
        give.visible(state.canResume && human)
    }

    private fun message(owner: Owner, unresolved: Boolean, paused: Boolean): Int {
        val notice = browser.notice
        return when {
            browser.closing -> R.string.closing
            owner == Owner.OFF && notice == Notice.PRESSURE -> R.string.pressure
            owner == Owner.OFF -> R.string.off
            owner == Owner.REVOKING -> R.string.revoking
            owner == Owner.HAND_BACK -> R.string.handing_back
            unresolved -> R.string.uncertain
            owner == Owner.AGENT -> R.string.watch
            notice == Notice.PRIVATE -> R.string.private_page
            notice == Notice.HELD -> R.string.held
            notice == Notice.FULL -> R.string.full
            notice == Notice.INVALID -> R.string.invalid
            notice == Notice.FAILED -> R.string.failed
            notice == Notice.BUSY -> R.string.loading
            notice == Notice.RESTORE -> R.string.restore
            notice == Notice.UNAVAILABLE -> R.string.unavailable
            notice == Notice.STOPPED -> R.string.stopped
            paused -> R.string.paused
            else -> R.string.ready
        }
    }

    private fun button(label: Int, action: () -> Unit) = Button(context).apply {
        setText(label)
        isAllCaps = false
        setOnClickListener { action() }
    }

    private fun row(vararg items: View) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        for (item in items) addView(item, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun View.visible(show: Boolean) {
        visibility = if (show) VISIBLE else GONE
    }
}
