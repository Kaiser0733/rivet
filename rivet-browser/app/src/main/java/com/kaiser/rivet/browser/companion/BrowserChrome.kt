package com.kaiser.rivet.browser.companion

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.kaiser.rivet.browser.companion.ManualBrowser.Notice
import com.kaiser.rivet.browser.companion.control.BrowserControl.Owner
import com.kaiser.rivet.browser.companion.engine.Navigation.History

internal class BrowserChrome(context: Context, private val browser: ManualBrowser) : LinearLayout(context) {
    private val ink = 0xff17191d.toInt()
    private val blue = 0xff0667cd.toInt()
    private fun dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()
    private fun pill(color: Int, radius: Int = 20) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private var attached = true
    private var resumed = false
    private val window = (context as? Activity)?.window

    fun resumed(value: Boolean) {
        resumed = value
        updateCapture()
    }

    private fun updateCapture() {
        val safe = attached && resumed && permissions.childCount == 0 && transfers.childCount == 0 &&
            !address.hasFocus() && UserCapture.allowed(browser, address.text.toString())
        val target = window ?: return
        val guarded = target.attributes.flags and FLAG_SECURE != 0
        if (safe == guarded) {
            if (safe) target.clearFlags(FLAG_SECURE) else target.addFlags(FLAG_SECURE)
        }
    }

    private val status = TextView(context).apply {
        textSize = 14f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.WHITE)
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val site = TextView(context).apply {
        isSaveEnabled = false
        setTextColor(0xffc4c8d0.toInt())
        textSize = 12f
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
        setTextColor(ink)
        setHintTextColor(0xff555c66.toInt())
        background = null
        setPadding(dp(14), 0, dp(6), 0)
        textSize = 16f
        minimumHeight = dp(48)
        isSingleLine = true
        isSaveEnabled = false
        setSelectAllOnFocus(true)
        setOnFocusChangeListener { _, _ -> updateCapture() }
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = updateCapture()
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
    private val go = button(R.string.go, primary = true) { navigate(address.text.toString()) }
    private val cancel = button(R.string.cancel_load) { browser.cancelLoad() }
    private val addressRow = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = pill(0xfff1f3f6.toInt(), 28)
        val inset = dp(4)
        setPadding(inset, inset, inset, inset)
        addView(address, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(go)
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
    private val take = button(R.string.take, true, browser::take)
    private val give = button(R.string.hand_back, true, browser::handBack)
    private val stop = button(R.string.stop_work, action = browser::stop)
    private var selectedSlot = browser.slot
    private var priorNotice: Notice? = null
    private var priorAddress: String? = null
    private val more = button(R.string.more_symbol) { menu(!menu.isShown) }.apply {
        contentDescription = context.getString(R.string.more)
        setTextColor(Color.WHITE)
        textSize = 20f
        background = RippleDrawable(ColorStateList.valueOf(0x33ffffff), pill(0xff303138.toInt(), 24), null)
    }
    private val menu: ScrollView = ScrollView(context).apply {
        visibility = GONE
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = pill(0xfff1f3f6.toInt(), 22)
            addView(row(tabs[0], tabs[1]))
            addView(row(add, close))
            addView(row(back, forward, reload))
            addView(row(off))
            val id = context.getString(R.string.test_build_id)
            if (id.isNotBlank()) addView(TextView(context).apply {
                text = id
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(ink)
                setPadding(0, dp(8), 0, dp(6))
            })
        })
    }
    private val home = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(0, dp(58), 0, dp(12))
        addView(ImageView(context).apply {
            setImageResource(R.mipmap.browser_launcher)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LayoutParams(dp(74), dp(74)))
        addView(TextView(context).apply {
            gravity = Gravity.CENTER
            textSize = 21f
            setTextColor(ink)
            setTypeface(typeface, Typeface.BOLD)
            setText(R.string.new_tab)
            setPadding(0, dp(14), 0, dp(14))
        })
        addView(button(R.string.google) {
            if (isShown && browser.live == null) navigate("https://www.google.com/")
        }, LayoutParams(dp(144), LayoutParams.WRAP_CONTENT))
    }
    private val newTab = ScrollView(context).apply { addView(home) }
    private val controlStrip = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(6), dp(8), dp(6))
        setBackgroundColor(0xff101114.toInt())
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            addView(status)
            addView(site)
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(take)
        addView(give)
        addView(more, LayoutParams(dp(48), dp(48)).apply { marginStart = dp(6) })
    }

    init {
        orientation = VERTICAL
        isFocusableInTouchMode = true
        val promptGuard = object : OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View, child: View) = updateCapture()
            override fun onChildViewRemoved(parent: View, child: View) = updateCapture()
        }
        permissions.setOnHierarchyChangeListener(promptGuard)
        transfers.setOnHierarchyChangeListener(promptGuard)
        setBackgroundColor(Color.WHITE)
        addView(controlStrip)
        warning.setPadding(dp(12), dp(4), dp(12), dp(4))
        addView(warning)
        fence.setPadding(dp(10), dp(10), dp(10), dp(8))
        fence.addView(addressRow)
        addView(fence)
        addView(row(stop))
        confirmation.setPadding(dp(12), 0, dp(12), 0)
        addView(confirmation)
        addView(permissions)
        addView(transfers)
        addView(FrameLayout(context).apply {
            addView(newTab)
            addView(viewport)
            addView(menu, FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(10), 0, dp(10), dp(8)) })
        }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        browser.changed = ::render
        render()
    }

    private fun menu(open: Boolean) {
        menu.visible(open)
        if (open) {
            cancelLeave()
            address.clearFocus()
            context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
            menu.scrollTo(0, 0)
            menu.alpha = 0f
            menu.animate().alpha(1f).setDuration(120).start()
            // Never forward an overflow selection to an underlying website.
            viewport.visibility = INVISIBLE
            newTab.visibility = INVISIBLE
        } else {
            menu.animate().cancel()
            menu.alpha = 1f
            render()
        }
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
        if (menu.isShown) menu(false)
        window?.addFlags(FLAG_SECURE)
        browser.go(text)
        updateCapture()
        if (browser.loading) {
            address.clearFocus()
            context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
        }
    }

    fun warnLayout(failed: Boolean) = warning.visible(failed)

    fun back(): Boolean = when {
        !attached -> false
        menu.isShown -> { menu(false); true }
        pending != null -> { cancelLeave(); true }
        else -> browser.history(History.BACK)
    }

    fun detach() {
        attached = false
        updateCapture()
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
        if (!human && !browser.needsRestart) menu.visible(false)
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
        fence.visible(human || browser.needsRestart)
        more.visible(human || browser.needsRestart)
        val showPage = browser.origin != null && !browser.loading && menu.visibility != VISIBLE
        viewport.visibility = if (showPage) VISIBLE else INVISIBLE
        newTab.visible(human && browser.live == null && !browser.loading && menu.visibility != VISIBLE &&
            browser.parkedHome == null && (browser.notice == Notice.READY || browser.notice == Notice.RESTORE))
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
            button.setTextColor(if (button.isSelected) blue else ink)
        }
        back.isEnabled = browser.can(History.BACK)
        forward.isEnabled = browser.can(History.FORWARD)
        reload.isEnabled = browser.can(History.RELOAD)
        take.visible(state.owner == Owner.AGENT || state.owner == Owner.HAND_BACK)
        stop.visible(state.paused)
        give.visible(state.canResume && human)
        updateCapture()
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
            notice == Notice.STOPPED -> R.string.stopped
            paused -> R.string.paused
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
        val fill = if (primary) blue else 0xffebeff4.toInt()
        background = RippleDrawable(ColorStateList.valueOf(0x260066cc), pill(fill, 24), null)
        setOnClickListener {
            if (!attached || !isEnabled) return@setOnClickListener
            if (label != R.string.more_symbol && menu.isShown) menu(false)
            action()
        }
    }

    private fun row(vararg items: View) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        for (item in items) addView(item, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(dp(2), dp(2), dp(2), dp(2))
        })
    }

    private fun View.visible(show: Boolean) {
        visibility = if (show) VISIBLE else GONE
    }
}
