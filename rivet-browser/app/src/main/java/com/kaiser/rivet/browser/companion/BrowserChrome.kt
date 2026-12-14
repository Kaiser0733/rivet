package com.kaiser.rivet.browser.companion

import android.content.Context
import android.text.InputType
import android.text.TextUtils
import android.view.inputmethod.InputMethodManager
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
    private var attached = true
    private val status = TextView(context).apply {
        textSize = 14f
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val site = TextView(context).apply {
        isSaveEnabled = false
        textDirection = TEXT_DIRECTION_LTR
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.START
        setTextIsSelectable(true)
    }
    private val warning = TextView(context).apply {
        setText(R.string.save_layout_failed)
        visibility = GONE
    }
    val viewport = HumanInputFence(context) { attached && browser.manual && browser.origin != null && !browser.loading }
    val permissions = LinearLayout(context).apply { orientation = VERTICAL }
    val transfers = LinearLayout(context).apply { orientation = VERTICAL }
    private val fence = HumanInputFence(context) { attached && browser.manual }
    private var address = newAddress()

    private fun newAddress(): EditText = EditText(context).apply {
        setHint(R.string.address)
        isSingleLine = true
        isSaveEnabled = false
        setSelectAllOnFocus(true)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        setOnEditorActionListener { editor, action, _ ->
            if (editor !== address || action != EditorInfo.IME_ACTION_GO) return@setOnEditorActionListener false
            navigate(text.toString())
            true
        }
    }
    private val go = button(R.string.go) { navigate(address.text.toString()) }
    private val cancel = button(R.string.cancel_load) { browser.cancelLoad() }
    private val addressRow = row(address, go, cancel).apply {
        (address.layoutParams as LayoutParams).weight = 4f
    }
    private val off = button(R.string.turn_off) {
        if (browser.needsRestart) browser.off() else leave { browser.off() }
    }
    private val tabs = arrayOf(
        button(R.string.first_tab) { leave { browser.select(0) } },
        button(R.string.second_tab) { leave { browser.select(1) } }
    )
    private val add = button(R.string.new_tab) {
        if (browser.count == 2) browser.add() else leave(browser::add)
    }
    private val close = button(R.string.close_tab) { leave(browser::close) }
    private val confirmation = LinearLayout(context).apply { orientation = VERTICAL }
    private var pending: Any? = null
    private val back = button(R.string.back) { back() }
    private val forward = button(R.string.forward) { browser.history(History.FORWARD) }
    private val reload = button(R.string.reload) { browser.history(History.RELOAD) }
    private val take = button(R.string.take, browser::take)
    private val give = button(R.string.hand_back, browser::handBack)
    private val stop = button(R.string.stop_work, browser::stop)
    private var selectedSlot = browser.slot
    private var priorNotice: Notice? = null
    private var priorAddress: String? = null
    private val base = (8 * resources.displayMetrics.density).toInt()

    init {
        orientation = VERTICAL
        status.setPadding(base, base, base, 0)
        site.setPadding(base, 0, base, 0)
        warning.setPadding(base, 0, base, 0)
        addView(warning)
        addView(status)
        addView(site)
        val controls = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(row(tabs[0], tabs[1], add, close))
            addView(addressRow)
        }
        fence.addView(controls)
        addView(fence)
        addView(row(take, give, stop))
        addView(confirmation)
        addView(permissions)
        addView(transfers)
        addView(viewport, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(row(back, forward, reload, off))
        browser.changed = ::render
        render()
    }

    private fun leave(action: () -> Unit) {
        if (!browser.manual) return
        if (browser.address == null) return action()
        cancelLeave()
        val ticket = Any()
        pending = ticket
        val visit = browser.live
        val page = browser.address
        confirmation.addView(TextView(context).apply { setText(R.string.before_leaving) })
        confirmation.addView(row(
            button(R.string.stay) { cancelLeave() },
            button(R.string.leave) {
                if (pending !== ticket) return@button
                cancelLeave()
                if (browser.live === visit && browser.address == page && browser.manual) action()
            }
        ))
    }

    private fun cancelLeave() {
        pending = null
        confirmation.removeAllViews()
    }

    private fun navigate(text: String) {
        if (!attached || !browser.manual || browser.loading) return
        browser.go(text)
        if (browser.loading) {
            address.clearFocus()
            context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
        }
    }

    fun warnLayout(failed: Boolean) = warning.visible(failed)

    fun back(): Boolean = attached && browser.history(History.BACK)

    fun detach() {
        attached = false
        cancelLeave()
        address.text.clear()
        site.text = ""
        fence.refresh()
        viewport.refresh()
    }

    fun render() {
        if (!attached) return
        val state = browser.chrome
        val human = browser.manual
        val enteringPrivate = browser.notice == Notice.PRIVATE && priorNotice != Notice.PRIVATE
        val switched = selectedSlot != browser.slot
        if (switched) {
            // A keyboard can deliver a queued edit after the old tab loses focus.
            val old = address
            address = newAddress()
            old.clearFocus()
            old.text.clear()
            addressRow.removeView(old)
            addressRow.addView(address, 0, old.layoutParams)
        }
        if (switched || !human || enteringPrivate || browser.address != priorAddress ||
            priorNotice == null || browser.notice == Notice.LOST && priorNotice != Notice.LOST) {
            cancelLeave()
            address.setText(if (human) browser.address ?: browser.parkedHome.orEmpty() else "")
        }
        priorNotice = browser.notice
        priorAddress = browser.address
        selectedSlot = browser.slot
        status.setText(message(state.owner, state.checkResult, state.paused))
        site.text = browser.origin.takeIf { human }.orEmpty()
        site.visible(site.text.isNotEmpty())
        fence.refresh()
        viewport.refresh()
        viewport.visibility = if (browser.origin != null && !browser.loading) VISIBLE else INVISIBLE
        listOf(add, close).forEach { it.isEnabled = human }
        off.isEnabled = human || browser.needsRestart
        address.isEnabled = human && !browser.loading
        go.isEnabled = address.isEnabled
        go.visible(!browser.loading)
        cancel.visible(browser.loading)
        cancel.isEnabled = human && browser.loading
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
            browser.needsRestart -> R.string.restart
            notice == Notice.PRIVATE -> R.string.private_page
            notice == Notice.HELD -> R.string.held
            notice == Notice.FULL -> R.string.full
            notice == Notice.INVALID -> R.string.invalid
            notice == Notice.RESTORE && browser.parkedHome != null -> R.string.parked
            notice == Notice.BLOCKED -> R.string.blocked
            notice == Notice.DENIED -> R.string.permission_denied
            notice == Notice.FILE_LIMIT -> R.string.file_limit
            notice == Notice.POPUP -> R.string.popup
            notice == Notice.REPOST -> R.string.repost
            notice == Notice.CANCELLED -> R.string.cancelled
            notice == Notice.LOST -> R.string.lost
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
        textSize = 14f
        minimumHeight = (48 * resources.displayMetrics.density).toInt()
        val gap = (4 * resources.displayMetrics.density).toInt()
        setPadding(gap, 0, gap, 0)
        setOnClickListener { if (attached) action() }
    }

    private fun row(vararg items: View) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        for (item in items) addView(item, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun View.visible(show: Boolean) {
        visibility = if (show) VISIBLE else GONE
    }
}
