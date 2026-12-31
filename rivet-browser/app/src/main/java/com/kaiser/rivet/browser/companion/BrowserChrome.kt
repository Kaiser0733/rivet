package com.kaiser.rivet.browser.companion

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.kaiser.rivet.browser.companion.ManualBrowser.Notice
import com.kaiser.rivet.browser.companion.engine.Navigation.History

internal class BrowserChrome(context: Context, private val browser: ManualBrowser) : LinearLayout(context) {
    private val style = BrowserStyle(context)
    private fun dp(n: Int) = style.dp(n)
    private val ink = style.ink
    private var editingPage = false
    private var attached = true
    private var resumed = false
    private var menuOpen = false
    private var pendingUrl: String? = null
    private val window = (context as? Activity)?.window

    fun resumed(value: Boolean) {
        resumed = value
        updateCapture()
    }

    fun keyboard(visible: Boolean) {
        if (visible == editingPage) return
        editingPage = visible
        updateCapture()
    }

    private fun updateCapture() {
        val safe = attached && resumed && permissions.childCount == 0 && transfers.childCount == 0 &&
            !editingPage && pending == null && !address.hasFocus() && UserCapture.allowed(browser, address.text.toString())
        val target = window ?: return
        val guarded = target.attributes.flags and FLAG_SECURE != 0
        if (safe == guarded) {
            if (safe) target.clearFlags(FLAG_SECURE) else target.addFlags(FLAG_SECURE)
        }
    }

    private val menuStatus = TextView(context).apply {
        setTextColor(style.muted)
        textSize = 12f
        setPadding(dp(8), dp(4), dp(8), dp(6))
    }
    private val noticePill: TextView = TextView(context).apply {
        gravity = Gravity.CENTER
        textSize = 13f
        setTextColor(ink)
        background = style.shape(style.surface, 8)
        elevation = dp(4).toFloat()
        setPadding(dp(14), dp(8), dp(14), dp(8))
        visibility = GONE
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        setOnClickListener {
            removeCallbacks(hideNotice)
            visible(false)
        }
    }
    private val hideNotice: Runnable = Runnable { noticePill.visible(false) }
    private val homeNote = TextView(context).apply {
        setTextColor(style.muted)
        gravity = Gravity.CENTER
        textSize = 12f
        setPadding(dp(8), dp(8), dp(8), dp(4))
        visibility = GONE
    }
    private val warning = TextView(context).apply {
        setText(R.string.save_layout_failed)
        setTextColor(ink)
        visibility = GONE
    }
    val viewport = HumanInputFence(context) { attached && !menuOpen && browser.manual && browser.origin != null }
    val permissions = LinearLayout(context).apply { orientation = VERTICAL }
    val transfers = LinearLayout(context).apply { orientation = VERTICAL }
    private val fence = HumanInputFence(context) { attached && !menuOpen && browser.manual }
    private var address = newAddress()

    private fun newAddress(): EditText = EditText(context).apply {
        setHint(R.string.address)
        setTextColor(ink)
        setHintTextColor(style.muted)
        background = null
        setPadding(dp(14), 0, dp(6), 0)
        textSize = 16f
        minimumHeight = dp(48)
        isSingleLine = true
        isSaveEnabled = false
        setSelectAllOnFocus(true)
        setOnFocusChangeListener { _, _ -> addressChanged() }
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = addressChanged()
        })
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        setOnEditorActionListener { editor, action, _ ->
            if (editor !== address || action != EditorInfo.IME_ACTION_GO) return@setOnEditorActionListener false
            navigate(text.toString())
            true
        }
    }
    // Concentric corners: body radius 20dp - fence padding 8dp = 12dp addressRow; 12dp - 4dp inset = 8dp go button.
    private val go = button(R.string.go, primary = true) { navigate(address.text.toString()) }.apply {
        background = style.action(style.blue, 8, 4)
        setPadding(dp(18), 0, dp(18), 0)
    }
    private val refresh = style.icon(R.string.reload) {
        if (attached && !menuOpen && !address.hasFocus()) browser.history(History.RELOAD)
    }

    private fun addressChanged() {
        val settled = browser.can(History.RELOAD) && !address.hasFocus() &&
            browser.address != null && address.text.toString() == browser.address
        refresh.visible(settled && !browser.loading)
        go.visible(!settled && address.text.isNotBlank())
        updateCapture()
    }

    private val cancel = button(R.string.cancel_load) { browser.cancelLoad() }
    private val addressRow = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = style.shape(style.surface, 8)
        addView(address, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(go)
        addView(refresh)
        addView(cancel)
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
    private val back = button(R.string.back) { browser.history(History.BACK) }
    private val forward = button(R.string.forward) { browser.history(History.FORWARD) }
    private val reload = button(R.string.reload) { browser.history(History.RELOAD) }
    private var selectedSlot = browser.slot
    private var priorNotice: Notice? = null
    private var priorAddress: String? = null
    private val more = style.icon(R.string.more) {
        if (attached && (browser.manual || browser.needsRestart)) menu(!menuOpen)
    }.apply {
        elevation = dp(4).toFloat()
    }
    private val tabPicker = row(tabs[0], tabs[1])
    private val tabActions = row(add, close)
    private val historyActions = row(back, forward, reload)
    private val gearActions = row(off)
    private val menuCard = ScrollView(context).apply {
        isFocusableInTouchMode = true
        background = style.shape(style.page, 22)
        elevation = dp(8).toFloat()
        clipToOutline = true
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            addView(menuStatus, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            for (group in listOf(tabPicker, tabActions, historyActions, gearActions)) {
                group.background = style.shape(style.surface, 14)
                addView(group, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    if (group !== tabPicker) topMargin = dp(4)
                })
            }
            for ((item, label) in listOf(add to R.string.new_tab, close to R.string.close_tab,
                back to R.string.back, forward to R.string.forward, reload to R.string.reload,
                off to R.string.turn_off)) {
                item.background = style.action(style.surface, 12)
                item.setPadding(dp(4), dp(5), dp(4), dp(5))
                item.setCompoundDrawablesWithIntrinsicBounds(null, style.menuGlyph(label), null, null)
            }
        })
    }
    private val menuOverlay = FrameLayout(context).apply {
        visibility = GONE
        setBackgroundColor(0x36101216)
        contentDescription = context.getText(R.string.dismiss_menu)
        setOnClickListener { menu(false) }
        val width = minOf(268, (resources.configuration.screenWidthDp - 24).coerceAtLeast(180))
        addView(menuCard, FrameLayout.LayoutParams(dp(width), LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END)
            .apply { setMargins(dp(8), dp(60), dp(8), dp(8)) })
    }

    private val pageAddress = FrameLayout(context)
    private val homeAddress = FrameLayout(context)
    private val newTab = ScrollView(context).apply {
        background = style.shape(style.home, 20)
        isFillViewport = true
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(10), dp(54), dp(10), dp(18))
            addView(style.portrait(), LayoutParams(dp(104), dp(104)))
            val width = minOf(440, (resources.configuration.screenWidthDp - 36).coerceAtLeast(180))
            addView(homeAddress, LayoutParams(dp(width), LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
            addView(homes(), LayoutParams(dp(minOf(width, 306)), LayoutParams.WRAP_CONTENT))
            addView(homeNote, LayoutParams(dp(width), LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        })
    }

    private fun homes() = row(
        button(R.string.google) { if (browser.live == null) navigate("https://www.google.com/") },
        button(R.string.wikipedia) { if (browser.live == null) navigate("https://www.wikipedia.org/") },
    )

    private fun home(): Boolean = browser.manual && browser.live == null && !browser.loading &&
        browser.parkedHome == null && browser.notice in homeNotices

    private fun placeAddress(onHome: Boolean) {
        val dock = if (onHome) homeAddress else pageAddress
        if (fence.parent === dock) return
        (fence.parent as? FrameLayout)?.removeView(fence)
        dock.addView(fence, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private val body = LinearLayout(context).apply {
        orientation = VERTICAL
        background = style.shape(style.page, 20)
        clipToOutline = true
        addView(warning.apply { setPadding(dp(12), dp(4), dp(12), dp(4)) })
        fence.setPadding(dp(8), dp(8), dp(8), dp(8))
        fence.addView(addressRow)
        pageAddress.addView(fence)
        addView(pageAddress)
        confirmation.setPadding(dp(12), 0, dp(12), 0)
        addView(confirmation)
        addView(permissions)
        addView(transfers)
        addView(FrameLayout(context).apply {
            addView(newTab)
            addView(viewport)
        }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    init {
        orientation = VERTICAL
        isFocusableInTouchMode = true
        val promptGuard = object : OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View, child: View) {
                updateCapture()
                if (child is TextView) {
                    child.setTextColor(ink)
                    child.setPadding(dp(12), dp(4), dp(12), dp(4))
                }
            }

            override fun onChildViewRemoved(parent: View, child: View) = updateCapture()
        }
        permissions.setOnHierarchyChangeListener(promptGuard)
        transfers.setOnHierarchyChangeListener(promptGuard)
        setBackgroundColor(style.frame)
        addView(FrameLayout(context).apply {
            addView(body)
            addView(more, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END).apply {
                setMargins(dp(8), dp(8), dp(8), dp(8))
            })
            addView(noticePill, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                setMargins(dp(12), dp(12), dp(12), dp(12))
            })
            addView(menuOverlay)
        }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
            setMargins(dp(5), dp(5), dp(5), dp(5))
        })
        browser.changed = ::render
        render()
    }

    private fun menu(open: Boolean) {
        if (open && (!attached || !browser.manual && !browser.needsRestart)) return
        menuOpen = open
        if (open) {
            cancelLeave()
            address.clearFocus()
            context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
            menuCard.scrollTo(0, 0)
        }
        render()
        if (open) menuCard.requestFocus() else if (more.isShown) more.requestFocus()
    }

    private fun leave(action: () -> Unit) {
        if (!browser.manual) return
        if (browser.address == null) return action()
        cancelLeave()
        val ticket = Any()
        pending = ticket
        updateCapture()
        val visit = browser.live
        val page = browser.address
        confirmation.addView(TextView(context).apply { setTextColor(ink); setText(R.string.before_leaving) })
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
        updateCapture()
    }

    private fun navigate(text: String) {
        if (!attached || menuOpen || !browser.manual) return
        window?.addFlags(FLAG_SECURE)
        browser.go(text)
        updateCapture()
        if (browser.loading) {
            address.clearFocus()
            context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
        }
    }

    fun warnLayout(failed: Boolean) = warning.visible(failed)

    /** Accept one HTTPS link from an Android VIEW intent; it opens once the browser is foreground. */
    fun requestUrl(raw: String?) {
        val target = raw?.let(BrowserAddressPolicy::web) ?: return
        pendingUrl = target.address
        if (resumed) openPendingUrl()
    }

    fun openPendingUrl() {
        val url = pendingUrl ?: return
        if (!attached || menuOpen || !browser.manual) return
        pendingUrl = null
        navigate(url)
    }

    fun back(): Boolean = when {
        !attached -> false
        menuOpen -> { menu(false); true }
        pending != null -> { cancelLeave(); true }
        else -> browser.history(History.BACK)
    }

    fun detach() {
        attached = false
        menuOpen = false
        noticePill.removeCallbacks(hideNotice)
        noticePill.visible(false)
        menuOverlay.visible(false)
        updateCapture()
        cancelLeave()
        address.text.clear()
        fence.refresh()
        viewport.refresh()
    }

    fun render() {
        if (!attached) return
        val human = browser.manual
        if (!human && !browser.needsRestart) menuOpen = false
        menuOverlay.visible(menuOpen)
        body.importantForAccessibility =
            if (menuOpen) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else IMPORTANT_FOR_ACCESSIBILITY_AUTO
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
        val noticeChanged = priorNotice != browser.notice || browser.needsRestart || browser.closing
        priorNotice = browser.notice
        priorAddress = browser.address
        selectedSlot = browser.slot
        val noticeRes = message(browser.notice)
        val onHome = home()
        val personal = browser.personalOnly
        menuStatus.text = if (personal) {
            context.getString(noticeRes) + " · " + context.getString(R.string.agent_access_off)
        } else {
            context.getString(noticeRes)
        }
        homeNote.setText(R.string.personal_new_tab)
        homeNote.visible(onHome && personal)
        val persistentNotice = browser.closing || browser.needsRestart ||
            browser.notice == Notice.UNAVAILABLE ||
            (browser.notice == Notice.PRIVATE && browser.address == null)
        val quietNotice = browser.notice == Notice.READY || browser.notice == Notice.BUSY
        if (persistentNotice) {
            noticePill.removeCallbacks(hideNotice)
            noticePill.setText(noticeRes)
            noticePill.visible(true)
        } else if (quietNotice) {
            noticePill.removeCallbacks(hideNotice)
            noticePill.visible(false)
        } else if (noticeChanged) {
            noticePill.removeCallbacks(hideNotice)
            noticePill.setText(noticeRes)
            noticePill.visible(true)
            noticePill.postDelayed(hideNotice, NOTICE_TOAST_MS)
        }
        placeAddress(onHome)
        // Reserve right margin on page address bar so the floating 3-dot button never overlaps Go/Stop/Reload.
        fence.setPadding(dp(8), dp(8), if (onHome) dp(8) else dp(56), dp(8))
        fence.refresh()
        viewport.refresh()
        fence.visible(human || browser.needsRestart)
        more.visible(human || browser.needsRestart)
        val showPage = browser.origin != null && !browser.loading
        viewport.visibility = if (showPage) VISIBLE else INVISIBLE
        newTab.visible(onHome)
        listOf(add, close).forEach { it.isEnabled = human }
        tabPicker.visible(human && browser.count > 1)
        tabActions.visible(human)
        historyActions.visible(browser.can(History.BACK) || browser.can(History.FORWARD) || browser.can(History.RELOAD))
        off.isEnabled = human || browser.needsRestart
        address.isEnabled = human
        go.isEnabled = address.isEnabled
        addressChanged()
        cancel.visible(browser.loading)
        cancel.isEnabled = human
        tabs.forEachIndexed { index, button ->
            button.visible(index < browser.count)
            button.isSelected = index == browser.selected
            button.isEnabled = human && !button.isSelected
            button.setTextColor(if (button.isSelected) style.accent else ink)
            button.background = style.action(if (button.isSelected) style.page else style.surface)
        }
        back.isEnabled = browser.can(History.BACK)
        forward.isEnabled = browser.can(History.FORWARD)
        reload.isEnabled = browser.can(History.RELOAD)
        updateCapture()
        if (resumed && pendingUrl != null && human) openPendingUrl()
    }

    private fun message(notice: Notice): Int {
        return when {
            browser.closing -> R.string.closing
            browser.needsRestart -> R.string.restart
            notice == Notice.PRIVATE && browser.address == null -> R.string.private_page
            notice == Notice.PRESSURE -> R.string.pressure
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
            else -> R.string.ready
        }
    }

    private fun button(label: Int, primary: Boolean = false, action: () -> Unit): Button = Button(context).apply {
        setText(label)
        isAllCaps = false
        textSize = 14f
        minWidth = dp(48)
        minimumWidth = dp(48)
        minHeight = dp(48)
        minimumHeight = dp(48)
        stateListAnimator = null
        setPadding(dp(12), dp(4), dp(12), dp(4))
        setTextColor(ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(0xff78808b.toInt(), if (primary) Color.WHITE else ink)
        ))
        if (primary) setTypeface(typeface, Typeface.BOLD)
        background = style.action(if (primary) style.blue else style.surface)
        setOnClickListener {
            if (!attached || !isEnabled) return@setOnClickListener
            if (menuOpen) menu(false)
            action()
        }
    }

    private fun row(vararg items: View) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        for (item in items) addView(item, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(dp(2), dp(2), dp(2), dp(2))
        })
    }

    private companion object {
        val homeNotices = setOf(Notice.READY, Notice.RESTORE, Notice.INVALID, Notice.FAILED, Notice.CANCELLED)
        const val NOTICE_TOAST_MS = 3_500L
    }

    private fun View.visible(show: Boolean) {
        visibility = if (show) VISIBLE else GONE
    }
}
