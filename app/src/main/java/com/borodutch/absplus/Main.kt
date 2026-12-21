package com.borodutch.absplus

import android.Manifest
import android.content.ComponentName
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.icu.text.ListFormatter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.text.HtmlCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import androidx.core.widget.doAfterTextChanged
import androidx.media3.common.util.Util
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDragHandleView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.DynamicColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.navigationrail.NavigationRailView
import com.google.android.material.imageview.ShapeableImageView
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.shape.ShapeAppearanceModel
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.common.util.concurrent.ListenableFuture
import org.json.JSONObject
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min
import com.google.android.material.R as M

class Main : AppCompatActivity() {
    private lateinit var content: FrameLayout
    private lateinit var root: LinearLayout
    private lateinit var bar: BottomNavigationView // phones
    private lateinit var rail: NavigationRailView // windows at least 600dp wide
    private lateinit var railFoot: View // Feedback at the rail's foot
    private var signedIn = false // the tabs show (not on the sign-in page)
    private var tabId = 0
    private lateinit var banner: View
    private var wasOffline = false
    private var ticks = 0
    private lateinit var mini: MaterialCardView
    private lateinit var miniCover: Cover
    private lateinit var miniTitle: TextView
    private lateinit var miniSub: TextView
    private lateinit var miniPlay: MaterialButton
    private lateinit var miniProg: LinearProgressIndicator
    private lateinit var dlBar: MaterialCardView
    private lateinit var dlCover: Cover
    private lateinit var dlTitle: TextView
    private lateinit var dlSub: TextView
    private lateinit var dlProg: LinearProgressIndicator
    private var dlWas = false
    private var sheet: ((MediaController, Now, Double, Boolean) -> Unit)? = null // updates the open player sheet
    private var fut: ListenableFuture<MediaController>? = null
    private var ctl: MediaController? = null
    private val h = Handler(Looper.getMainLooper())
    private var generation = 0
    private var loadRows = LinearLayoutHolder()
    private class LinearLayoutHolder {
        var box: LinearLayout? = null
        var owner = 0
        val requests = HashMap<String, Any>()
        val statuses = HashMap<String, LoadStatus>()
    }
    private var playRequest = 0
    private var pendingPlay: String? = null
    private var pendingPlayScope: Abs.Scope? = null
    private var playStatus: LoadStatus? = null
    private var pinging = false
    private var screen = 0 // visible page identity; retained pages still receive their own results
    // Retain the view, data and controls rather than re-running a list builder on Back.
    private class Page(val render: () -> Unit, val view: View?, val generation: Int,
        val library: String?, val resume: (() -> Unit)?, val loads: LinearLayoutHolder)
    private var retainPage = false
    private var onReturn: (() -> Unit)? = null
    private val stack = ArrayDeque<Page>()
    private var cur: () -> Unit = {}
    private var onDl: (() -> Unit)? = null // current screen's reaction to a download finishing, starting or being cancelled
    private var onDlTick: (() -> Unit)? = null // ...and to download progress (every second while something downloads)
    private val speeds = listOf(1f, 1.25f, 1.5f, 1.75f, 2f, 0.8f)
    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = pop()
    }

    override fun onCreate(b: Bundle?) {
        enableEdgeToEdge()
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(b)
        Abs.init(this)
        Dl.load()
        content = FrameLayout(this)
        ViewCompat.setOnApplyWindowInsetsListener(content) { v, i ->
            v.setPadding(0, i.getInsets(WindowInsetsCompat.Type.statusBars()).top, 0, 0)
            i
        }
        mini = miniPlayer()
        dlBar = downloadBar()
        bar = tabs(BottomNavigationView(this))
        rail = tabs(NavigationRailView(this)).apply { menuGravity = Gravity.CENTER }
        railFoot = button(getString(R.string.action_feedback), R.drawable.i_feedback, androidx.appcompat.R.attr.borderlessButtonStyle) { sendFeedback() }
            .apply { iconGravity = MaterialButton.ICON_GRAVITY_TOP; setTextAppearance(res(M.attr.textAppearanceLabelMedium)); setTextColor(color(M.attr.colorOnSurfaceVariant)); iconTint = textColors; maxLines = 2; setPaddingRelative(0, paddingTop, 0, paddingBottom) }
        banner = row(
            text(getString(R.string.banner_offline), M.attr.textAppearanceLabelLarge).apply { setTextColor(color(M.attr.colorOnErrorContainer)) }.lp(0, -2, 1f),
            button(getString(R.string.action_retry), style = androidx.appcompat.R.attr.borderlessButtonStyle) { retryConnection() }
                .apply { setTextColor(color(M.attr.colorOnErrorContainer)) },
        ).pad(16, 0).apply { setBackgroundColor(color(M.attr.colorErrorContainer)); visibility = View.GONE }
        // as wide as the rail, whatever the label
        val railCol = col(rail.lp(-2, 0, 1f), railFoot.lp(-1, -2)).apply { setBackgroundColor(color(M.attr.colorSurface)) }
        root = col(row(railCol.lp(-2, -1), col(content.lp(-1, 0, 1f), banner, dlBar, mini).lp(0, -1, 1f)).lp(-1, 0, 1f), bar)
        // The bar pads itself clear of the navigation bar; without it (rail, sign-in) the page does. Sides: landscape cutouts.
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, i ->
            val s = i.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val bottom = if (bar.isVisible) 0 else s.bottom
            v.setPadding(s.left, 0, s.right, bottom)
            i.inset(s.left, 0, s.right, bottom) // so the rail and the bar don't pad the same sides again
        }
        setContentView(root)
        layoutNav()
        onBackPressedDispatcher.addCallback(this, back)
        if (Abs.me == null || Abs.loginPending) login() else {
            tab(0)
            Dl.start(this) // pick up downloads left unfinished last time
        }
    }

    override fun onStart() {
        super.onStart()
        Abs.progressSync.wake()
        RatingPrompt.used(this)
        val f = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlayerService::class.java))).buildAsync()
        fut = f
        f.addListener({ if (fut === f && !isDestroyed) { ctl = runCatching { f.get() }.getOrNull(); restore() } }, mainExecutor)
        tick.run()
        Dl.onChange = { msg ->
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                msg?.let(::toast)
                onDl?.invoke()
                updateDl()
            }
        }
        onDl?.invoke() // downloads may have finished while we were in the background
    }

    override fun onStop() {
        Dl.onChange = null
        h.removeCallbacks(tick)
        fut?.let { MediaController.releaseFuture(it) }
        fut = null
        ctl = null
        playRequest++
        pendingPlay = null
        playStatus?.success()
        playStatus = null
        super.onStop()
    }

    override fun onConfigurationChanged(c: android.content.res.Configuration) {
        super.onConfigurationChanged(c)
        layoutNav()
        // Pages lay out from their own width (page, list, Flip, Columns); only grids and tiles sized from the window
        // need telling. Nothing is rebuilt, so a fold, rotation or window resize keeps every page's state.
        fun resize(v: View) {
            if (v is RecyclerView) {
                (v.layoutManager as? GridLayoutManager)?.spanCount = span()
                v.adapter?.notifyDataSetChanged()
            } else if (v is ViewGroup) for (i in 0 until v.childCount) resize(v.getChildAt(i))
        }
        stack.forEach { it.view?.let(::resize) }
        resize(content)
    }

    private val tick = object : Runnable {
        override fun run() {
            updatePlayer()
            updateDl()
            // a calm moment: playback stopped without an error, the player sheet closed
            ctl?.let { if (!it.isPlaying && it.playerError == null && sheet == null && !Abs.offline) RatingPrompt.ask(this@Main) }
            refreshConnection()
            if (Abs.offline && ++ticks % 10 == 0) retryConnection()
            h.postDelayed(this, 1000)
        }
    }

    private fun refreshConnection() {
        banner.isVisible = Abs.offline
        if (Abs.offline == wasOffline) return
        wasOffline = Abs.offline
        // Retain controls and layout managers, but never retain stale offline membership.
        // Hidden pages refresh on Back, when their load/status owner is active again.
        onReturn?.invoke()
    }

    private fun retryConnection() {
        if (pinging) return
        refreshConnection() // Observe the offline page before a successful probe flips the flag.
        pinging = true
        val retry = (banner as ViewGroup).getChildAt(1) as MaterialButton
        retry.isEnabled = false
        retry.text = getString(R.string.status_connecting)
        bg({ Abs.ping() }, { pinging = false; retry.isEnabled = true; retry.text = getString(R.string.action_retry) }) {
            pinging = false
            retry.isEnabled = true
            retry.text = getString(R.string.action_retry)
            refreshConnection()
        }
    }

    // --- navigation

    private fun <T : NavigationBarView> tabs(v: T) = v.apply {
        menu.add(0, 0, 0, getString(R.string.tab_home)).setIcon(R.drawable.i_home)
        menu.add(0, 1, 1, getString(R.string.tab_library)).setIcon(R.drawable.i_auto_stories)
        menu.add(0, 2, 2, getString(R.string.tab_series)).setIcon(R.drawable.i_collections_bookmark)
        menu.add(0, 3, 3, getString(R.string.tab_favorites)).setIcon(R.drawable.i_favorite)
        // tab() selects the same item in the other view, which calls this again with the tab already shown
        setOnItemSelectedListener { if (it.itemId != tabId) tab(it.itemId); true }
        setOnItemReselectedListener { tab(it.itemId) }
        labelVisibilityMode = NavigationBarView.LABEL_VISIBILITY_LABELED
    }

    /** The rail on wide windows, the bar on narrow ones, neither while signed out. */
    private fun layoutNav() {
        rail.isVisible = signedIn && wide()
        railFoot.isVisible = rail.isVisible
        bar.isVisible = signedIn && !wide()
        ViewCompat.requestApplyInsets(root)
    }

    /** Grid columns: at least 104dp each like iOS's compact grid, 140dp on tablet-sized windows (not a phone on its side,
     * which would show only a row and a half). */
    private fun span() = resources.configuration.let { c ->
        val big = wide() && c.screenHeightDp >= 480
        // phones: the old width / 96dp exactly
        if (!wide()) max(4, c.screenWidthDp / 96) else max(4, (c.screenWidthDp - 100) / if (big) 144 else 96)
    }

    private fun tab(i: Int) {
        tabId = i
        for (v in listOf(bar, rail)) if (v.selectedItemId != i) v.selectedItemId = i
        stack.clear()
        back.isEnabled = false
        cur = when (i) { 0 -> ::home; 1 -> ::library; 2 -> ::series; else -> ::favorites }
        cur()
    }

    private fun push(s: () -> Unit) {
        stack.addLast(Page(cur, content.getChildAt(0).takeIf { retainPage }, screen, Abs.p.getString("lib", null), onReturn, loadRows))
        cur = s
        back.isEnabled = true
        s()
    }

    private fun pop() {
        val page = stack.removeLastOrNull() ?: return
        cur = page.render
        back.isEnabled = stack.isNotEmpty()
        if (page.view == null || page.library != Abs.p.getString("lib", null)) {
            cur() // an explicit context change must not reuse the old list
        } else {
            screen = page.generation
            playRequest++
            pendingPlay = null
            playStatus?.success()
            playStatus = null
            loadRows = page.loads
            retainPage = true
            onDl = page.resume
            onDlTick = null
            onReturn = page.resume
            show(page.view)
            page.loads.box?.let { box ->
                (box.parent as? ViewGroup)?.removeView(box)
                content.addView(box, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            }
            // Update badges/progress without replacing data, controls or layout managers.
            fun refresh(v: View) {
                if (v is RecyclerView) v.adapter?.notifyDataSetChanged()
                else if (v is ViewGroup) for (i in 0 until v.childCount) refresh(v.getChildAt(i))
            }
            refresh(page.view)
            onReturn?.invoke()
        }
    }

    private fun begin() {
        screen = ++generation
        playRequest++
        pendingPlay = null
        playStatus?.success()
        playStatus = null
        loadRows = LinearLayoutHolder().also { it.owner = screen }
        retainPage = false
        onReturn = null
        onDl = null
        onDlTick = null
        if (!signedIn) { signedIn = true; layoutNav() }
    }

    private fun show(v: View) {
        content.removeAllViews()
        content.addView(v)
    }

    /** Each page owns its status rows, including while retained behind details. */
    private fun status(label: String): LoadStatus {
        var box = loadRows.box
        if (box == null) {
            box = col()
            loadRows.box = box
            // Overlay feedback instead of changing the RecyclerView viewport as requests settle.
            if (loadRows.owner == screen) content.addView(box, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }
        return LoadStatus(label).also { box.addView(it.view) }
    }

    private inner class LoadStatus(private val label: String) {
        private val message = text("", M.attr.textAppearanceBodySmall, muted = true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        private val spinner = CircularProgressIndicator(this@Main).apply {
            isIndeterminate = true; indicatorSize = dp(20); trackThickness = dp(2)
        }
        private val retry = button(getString(R.string.action_retry), style = androidx.appcompat.R.attr.borderlessButtonStyle) {}
        val view = row(spinner.lp(dp(28), dp(28)), message.lp(0, -2, 1f), retry).pad(16, 4).apply {
            setBackgroundColor(color(M.attr.colorSurface))
        }
        fun loading(retained: Boolean) {
            view.isVisible = true; spinner.isVisible = true; retry.isVisible = false
            message.text = getString(if (retained) R.string.status_updating else R.string.status_loading, label)
        }
        fun success() { view.isVisible = false }
        fun failed(retained: Boolean, e: Throwable, again: () -> Unit) {
            view.isVisible = true; spinner.isVisible = false; retry.isVisible = true
            message.text = if (Abs.offline) {
                getString(if (retained) R.string.status_offline_saved else R.string.status_offline_unavailable, label)
            } else getString(if (retained) R.string.status_update_failed else R.string.status_load_failed, label)
            val expired = e is Expired || e is HttpErr && e.code == 401
            if (expired) { message.text = getString(R.string.status_session_expired); retry.text = getString(R.string.action_sign_in) } else retry.text = getString(R.string.action_retry)
            retry.setOnClickListener { if (expired) login() else again() }
        }
    }

    private fun header(title: String) =
        row(text(title, M.attr.textAppearanceHeadlineMedium).lp(0, -2, 1f),
            icon(R.drawable.i_feedback, getString(R.string.action_feedback)) { sendFeedback() },
            icon(R.drawable.i_settings, getString(R.string.action_settings)) { push(::settings) }).pad(16, 8)

    private fun subHeader(title: String) =
        row(icon(R.drawable.i_arrow_back, getString(R.string.action_back)) { pop() }, text(title, M.attr.textAppearanceTitleLarge, 1).lp(0, -2, 1f)).pad(4, 4)

    private fun section(title: String) = text(title, M.attr.textAppearanceTitleMedium).pad(16, 12)

    // --- login

    private var loginAttempt: Abs.LoginAttempt? = null

    override fun onDestroy() {
        loginAttempt?.cancel()
        super.onDestroy()
    }

    private fun login() {
        Abs.requireLogin()
        loginAttempt?.cancel()
        screen = ++generation
        playRequest++
        pendingPlay = null
        playStatus?.success()
        playStatus = null
        loadRows = LinearLayoutHolder().also { it.owner = screen }
        retainPage = false
        onReturn = null
        stack.clear()
        back.isEnabled = false
        signedIn = false
        layoutNav()
        val url = field(getString(R.string.hint_server_url), Abs.server, InputType.TYPE_TEXT_VARIATION_URI)
        val user = field(getString(R.string.hint_username))
        val pass = field(getString(R.string.hint_password), "", InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val go = button(getString(R.string.action_sign_in)) {}
        go.setOnClickListener {
            if (!go.isEnabled) return@setOnClickListener
            go.isEnabled = false
            go.text = getString(R.string.status_signing_in)
            val gen = screen
            val attempt = Abs.beginLogin().also { loginAttempt = it }
            val base = url.str(); val username = user.str(); val password = pass.str()
            thread {
                val result = runCatching { Abs.login(base, username, password, true, attempt) }
                runOnUiThread {
                    if (!isDestroyed && gen == screen && loginAttempt === attempt && !attempt.cancelled) {
                        result.fold({ tab(0) }, { go.isEnabled = true; go.text = getString(R.string.action_sign_in); err(it) })
                    }
                }
            }
        }
        val logo = ImageView(this).apply { setImageResource(R.drawable.logo) }.lp(dp(96), dp(96), m = 8)
        val c = col(
            logo, text("ABS+", M.attr.textAppearanceHeadlineMedium).apply { gravity = Gravity.CENTER },
            text(getString(R.string.tagline), muted = true).apply { gravity = Gravity.CENTER }.pad(0, 4).lp(m = 8),
            url.lp(m = 4), user.lp(m = 4), pass.lp(m = 4), go.lp(m = 8),
            // where people get stuck: one tap to ask
            button(getString(R.string.action_send_feedback), style = androidx.appcompat.R.attr.borderlessButtonStyle) { sendFeedback() }.lp(-2, -2, m = 8), pad = 24,
        ).apply { gravity = Gravity.CENTER_HORIZONTAL }
        show(page(c, 480))
    }

    private fun logout() = confirm(getString(R.string.confirm_logout)) {
        ctl?.clearMediaItems()
        Abs.logout()
        login()
    }

    // --- home: continue listening (server, all devices) + recently played (this device)

    private fun home() {
        begin()
        retainPage = true
        var all = listOf<Card>()
        var items = listOf<Card>()
        val cont = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
            clipToPadding = false
            pad(10, 0)
            adapter = Rv({ items.size }, { tile(-2) }, { v, i ->
                // a quarter of a phone's width, iOS's 150 points on wide windows
                v.layoutParams.width = if (wide()) dp(150) else dp(resources.configuration.screenWidthDp) / 4 - dp(5)
                bindTile(v, items[i])
                v.setOnClickListener { playCard(items[i]) }
                v.setOnLongClickListener { push { item(items[i].id) }; true }
            })
        }
        val contTitle = section(getString(R.string.section_continue_listening))
        val empty = text(getString(R.string.empty_continue_listening), muted = true).pad(16, 4).apply { isVisible = false }
        val hist = Columns(this, dp(560)) // two columns of recently played when there's room, like iOS
        var loaded = false
        val page = NestedScrollView(this).apply { addView(col(header(getString(R.string.tab_home)), contTitle, cont, empty, section(getString(R.string.section_recently_played)), hist).pad(0, 0)) }
        fun refresh() {
            val lm = cont.layoutManager as LinearLayoutManager
            val first = lm.findFirstVisibleItemPosition()
            val anchor = lm.findViewByPosition(first)
            val key = (anchor?.tag as? Tile)?.key
            // right to left, the offset is measured from the end (right) edge
            val offset = anchor?.let {
                if (cont.layoutDirection == View.LAYOUT_DIRECTION_RTL) cont.width - cont.paddingRight - lm.getDecoratedRight(it)
                else lm.getDecoratedLeft(it) - cont.paddingLeft
            }
            items = avail(all)
            empty.isVisible = loaded && items.isEmpty()
            contTitle.isVisible = loaded || items.isNotEmpty()
            cont.isVisible = items.isNotEmpty()
            cont.adapter?.notifyDataSetChanged()
            val at = items.indexOfFirst { it.key == key }
            if (at >= 0 && offset != null) lm.scrollToPositionWithOffset(at, offset)
            hist.removeAllViews()
            Abs.history().filter { !Abs.offline || Abs.downloaded(it.first) }.forEach { (c, at) ->
                hist.addView(listRow(c, DateUtils.getRelativeTimeSpanString(at), { playCard(c) }) { push { item(c.id) } })
            }
            if (hist.childCount == 0) hist.addView(text(getString(R.string.empty_recently_played), muted = true).pad(16, 4))
        }
        onReturn = { refresh() }
        onDl = onReturn
        show(page)
        refresh()
        load("/api/me", retained = true, label = getString(R.string.label_progress)) { cont.adapter?.notifyDataSetChanged() }
        load("/api/me/items-in-progress?limit=20", retained = true, label = getString(R.string.label_continue_listening)) { j ->
            val a = j.getJSONArray("libraryItems")
            loaded = true
            all = (0 until a.length()).map { a.getJSONObject(it) }.map { li ->
                val c = Card.item(li)
                li.optJSONObject("recentEpisode")?.let { Card(c.id, it.str("title"), c.title, it.getString("id")) } ?: c
            }
            refresh()
        }
    }

    // --- library

    private fun library() {
        begin()
        retainPage = true
        val chips = ChipGroup(this).apply { isSingleLine = true; isSingleSelection = true; isSelectionRequired = true }
        val search = field(getString(R.string.hint_search)).apply {
            startIconDrawable = ContextCompat.getDrawable(context, R.drawable.i_search)
            val r = dp(28).toFloat()
            setBoxCornerRadii(r, r, r, r)
        }
        val empty = text("", muted = true).pad(16, 4).apply { isVisible = false }
        var loaded = false
        var membershipLoaded = false
        var online = if (Abs.offline) Abs.downloads().map { Abs.cachedCard(it.name, getString(R.string.unknown_item)) } else listOf<Card>()
        var shown = online
        var sel = Abs.p.getString("lib", null)
        val owner = screen
        val rows = loadRows
        val captured = Abs.scope()
        fun ownsLibrary() = captured == Abs.scope() && Abs.p.getString("lib", null) == sel &&
            (owner == screen || stack.any { it.generation == owner })
        var request = 0
        var g = grid(Abs.p.getFloat("ratio:$sel", 1f)) { shown }
        val heading = header(getString(R.string.tab_library))
        val title = heading.getChildAt(0) as TextView
        val selector = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) }.pad(16, 0)
        fun filter(preservePosition: Boolean = true) {
            val lm = g.layoutManager as GridLayoutManager
            val first = lm.findFirstVisibleItemPosition()
            val key = (lm.findViewByPosition(first)?.tag as? Tile)?.key
            val offset = lm.findViewByPosition(first)?.let { lm.getDecoratedTop(it) - g.paddingTop }
            val all = if (Abs.offline) Abs.downloads().map { Abs.cachedCard(it.name, getString(R.string.unknown_item)) } else online
            val q = search.str().trim()
            shown = avail(if (q.isEmpty()) all else all.filter { it.title.contains(q, true) || it.sub.contains(q, true) })
            title.text = getString(if (Abs.offline) R.string.title_downloaded else R.string.tab_library)
            selector.isVisible = !Abs.offline
            empty.text = if (Abs.offline && q.isEmpty()) getString(R.string.empty_downloaded)
                else if (!Abs.offline && membershipLoaded && sel == null) getString(R.string.empty_libraries)
                else if (q.isNotEmpty()) getString(R.string.empty_search) else getString(R.string.empty_library)
            empty.isVisible = (loaded || Abs.offline || membershipLoaded && sel == null) && shown.isEmpty()
            g.adapter?.notifyDataSetChanged()
            if (!preservePosition) lm.scrollToPositionWithOffset(0, 0)
            else if (key != null && offset != null) {
                val at = shown.indexOfFirst { it.key == key }
                if (at >= 0) lm.scrollToPositionWithOffset(at, offset)
            }
        }
        search.editText!!.doAfterTextChanged { filter(preservePosition = false) }
        val page = col(heading, selector, search.lp(m = 0).pad(16, 4), empty, g.lp(-1, 0, 1f))
        show(page)
        fun refresh() {
            val current = ++request
            // Supersede old title retries as soon as authoritative membership is requested.
            rows.requests.keys.filter { it.startsWith("/api/libraries/") }.toList().forEach { path ->
                rows.requests.remove(path)
                rows.statuses.remove(path)?.let { (it.view.parent as? ViewGroup)?.removeView(it.view) }
            }
            fun valid() = ownsLibrary() && current == request
            // Cached membership must never authorize requests to a revoked library.
            load("/api/libraries", retained = true, label = getString(R.string.label_libraries), cacheFirst = false, valid = ::valid) membership@{ j ->
                if (Abs.offline) return@membership
                val libs = j.getJSONArray("libraries")
                val available = (0 until libs.length()).map { libs.getJSONObject(it).getString("id") }
                val selected = sel?.takeIf { it in available } ?: available.firstOrNull()
                val changed = selected != sel
                sel = selected
                membershipLoaded = true
                Abs.p.edit().putString("lib", selected).apply()
                if (changed) {
                    online = emptyList()
                    loaded = false
                    search.editText!!.setText("")
                    filter(preservePosition = false)
                }
                chips.removeAllViews()
                for (i in 0 until libs.length()) {
                    val l = libs.getJSONObject(i)
                    val id = l.getString("id")
                    // ABS coverAspectRatio: 1 = square, 0 = book (1.6)
                    Abs.p.edit().putFloat("ratio:$id", if (l.optJSONObject("settings")?.optInt("coverAspectRatio", 1) == 0) 1.6f else 1f).apply()
                    chips.addView(Chip(this).apply {
                        text = l.getString("name")
                        isCheckable = true
                        isChecked = id == sel
                        setOnClickListener { if (id != sel) { Abs.p.edit().putString("lib", id).apply(); library() } }
                    })
                }
                filter()
                if (selected == null) return@membership
                if (changed) {
                    page.removeView(g)
                    g = grid(Abs.p.getFloat("ratio:$selected", 1f)) { shown }
                    page.addView(g.lp(-1, 0, 1f))
                }
                load("/api/libraries/$selected/items?minified=1&sort=media.metadata.title", retained = true,
                    label = getString(R.string.label_titles), valid = { valid() && sel == selected }) titles@{ json ->
                    if (Abs.offline) return@titles
                    val r = json.getJSONArray("results")
                    loaded = true
                    online = (0 until r.length()).map { Card.item(r.getJSONObject(it)) }
                    filter()
                }
            }
            load("/api/me", retained = true, label = getString(R.string.label_progress)) { g.adapter?.notifyDataSetChanged() }
        }
        onReturn = {
            filter()
            if (!Abs.offline) refresh()
            else {
                request++
                rows.statuses.values.forEach { it.success() }
            }
        }
        onDl = { filter() }
        filter()
        if (!Abs.offline) refresh()
    }

    // --- series (from the server's book libraries)

    private fun series() {
        begin()
        val box = col()
        var seriesVersion = 0
        val empty = text(getString(R.string.empty_series), muted = true).pad(16, 4).apply { isVisible = false }
        show(page(col(header(getString(R.string.tab_series)), box, empty), 720))
        load("/api/libraries", label = getString(R.string.label_libraries)) { j ->
            val version = ++seriesVersion
            val libs = j.getJSONArray("libraries").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.filter { it.str("mediaType") == "book" }
            val boxes = libs.map { col() }
            val completed = BooleanArray(libs.size)
            empty.isVisible = libs.isEmpty()
            box.removeAllViews()
            boxes.forEach { box.addView(it) }
            libs.forEachIndexed { i, l ->
                val id = l.getString("id")
                val ratio = Abs.p.getFloat("ratio:$id", 1f)
                load("/api/libraries/$id/series?limit=1000&sort=name", label = getString(R.string.label_series_of, l.getString("name"))) seriesResult@{ sj ->
                    if (version != seriesVersion) return@seriesResult
                    val a = sj.getJSONArray("results")
                    boxes[i].removeAllViews()
                    if (libs.size > 1 && a.length() > 0) boxes[i].addView(section(l.getString("name")))
                    for (k in 0 until a.length()) {
                        val se = a.getJSONObject(k)
                        val books = cards(se.getJSONArray("books"))
                        val name = se.getString("name")
                        boxes[i].addView(listRow(Card(books.firstOrNull()?.id ?: "", name, ""), resources.getQuantityString(R.plurals.books_count, books.size, books.size), null) { push { shelf(name, books, ratio) } })
                    }
                    completed[i] = true
                    empty.isVisible = completed.all { it } && boxes.all { it.childCount == 0 }
                }
            }
        }
    }

    private fun cards(a: org.json.JSONArray) = (0 until a.length()).map { Card.item(a.getJSONObject(it)) }

    private fun shelf(name: String, cards: List<Card>, ratio: Float) {
        begin()
        retainPage = true
        var shown = avail(cards)
        val g = grid(ratio) { shown }
        onReturn = {
            val lm = g.layoutManager as GridLayoutManager
            val first = lm.findFirstVisibleItemPosition()
            val key = (lm.findViewByPosition(first)?.tag as? Tile)?.key
            val offset = lm.findViewByPosition(first)?.let { lm.getDecoratedTop(it) - g.paddingTop }
            shown = avail(cards)
            g.adapter?.notifyDataSetChanged()
            val at = shown.indexOfFirst { it.key == key }
            if (at >= 0 && offset != null) lm.scrollToPositionWithOffset(at, offset)
        }
        onDl = onReturn
        show(col(subHeader(name), g.lp(-1, 0, 1f)))
    }

    // --- favorites (synced via the server, see Abs.favs)

    private fun favorites() {
        begin()
        retainPage = true
        val owner = screen
        var favs = avail(Abs.favs())
        var membershipLoaded = false
        val empty = text(getString(R.string.empty_favorites), muted = true).pad(16, 4)
        val g = grid(1f) { favs }
        fun refresh() {
            val lm = g.layoutManager as GridLayoutManager
            val first = lm.findFirstVisibleItemPosition()
            val key = (lm.findViewByPosition(first)?.tag as? Tile)?.key
            val offset = lm.findViewByPosition(first)?.let { lm.getDecoratedTop(it) - g.paddingTop }
            favs = avail(Abs.favs())
            empty.isVisible = membershipLoaded && favs.isEmpty()
            g.adapter?.notifyDataSetChanged()
            val at = favs.indexOfFirst { it.key == key }
            if (at >= 0 && offset != null) lm.scrollToPositionWithOffset(at, offset)
        }
        onReturn = { refresh() }
        onDl = onReturn
        show(col(header(getString(R.string.tab_favorites)), empty, g.lp(-1, 0, 1f)))
        refresh()
        empty.isVisible = false
        load("/api/me", retained = true, label = getString(R.string.label_favorites)) {
            membershipLoaded = true
            refresh()
            favs.filter { it.title.isEmpty() }.forEach { c ->
                load("/api/items/${c.id}", retained = true, label = getString(R.string.label_favorite_details)) { item ->
                    Abs.fillFavCard(Card.item(item))
                    if (ownsPage(owner, true)) refresh()
                }
            }
        }
    }

    // --- settings

    private fun settings() {
        begin()
        val body = col(subHeader(getString(R.string.title_settings)))
        body.addView(section(getString(R.string.section_account)))
        body.addView(row(
            col(text(Abs.me ?: "", M.attr.textAppearanceTitleSmall), text(Abs.server, M.attr.textAppearanceBodySmall, 1, muted = true)).lp(0, -2, 1f),
            button(getString(R.string.action_log_out), style = M.attr.materialButtonOutlinedStyle) { logout() },
        ).pad(16, 4))

        body.addView(section(getString(R.string.section_linked_accounts)))
        body.addView(text(getString(R.string.linked_accounts_info), M.attr.textAppearanceBodySmall, muted = true).pad(16, 0))
        val accts = Abs.accounts()
        if (accts.isEmpty()) body.addView(text(getString(R.string.linked_accounts_none), muted = true).pad(16, 8))
        accts.forEach { a ->
            val n = Abs.p.all.keys.count { it.startsWith("share:") && a in Abs.p.getStringSet(it, emptySet())!! }
            body.addView(row(
                col(text(a, M.attr.textAppearanceTitleSmall), text(resources.getQuantityString(R.plurals.shared_on_titles, n, n), M.attr.textAppearanceBodySmall, muted = true)).lp(0, -2, 1f),
                icon(R.drawable.i_delete, getString(R.string.action_unlink_account, a)) {
                    confirm(getString(R.string.confirm_unlink, a)) { Abs.unlink(a); settings() }
                },
            ).pad(16, 4))
        }
        body.addView(button(getString(R.string.action_link_account), R.drawable.i_group, M.attr.materialButtonOutlinedStyle) { addAccount { settings() } }.lp(-2, -2)
            .also { (it.layoutParams as LinearLayout.LayoutParams).marginStart = dp(16) })

        body.addView(section(getString(R.string.section_storage)))
        val dls = Abs.downloadRows(getString(R.string.unknown_item))
        val busy = Dl.jobs.size.takeIf { it > 0 }?.let { " · " + resources.getQuantityString(R.plurals.downloading_count, it, it) } ?: ""
        body.addView(row(
            col(text(getString(R.string.title_downloads), M.attr.textAppearanceTitleSmall),
                text(resources.getQuantityString(R.plurals.items_count, dls.size, dls.size) + " · ${mb(dls.sumOf { it.size })}$busy", M.attr.textAppearanceBodySmall, muted = true)).lp(0, -2, 1f),
        ).pad(16, 10).apply {
            setBackgroundResource(res(android.R.attr.selectableItemBackground))
            setOnClickListener { push(::downloads) }
        })
        body.addView(section(getString(R.string.section_about)))
        val version = packageManager.getPackageInfo(packageName, 0)
        body.addView(button(getString(R.string.action_send_feedback), style = androidx.appcompat.R.attr.borderlessButtonStyle) { sendFeedback() }.lp(-1, -2))
        listOf(
            getString(R.string.action_website) to "https://absplus.app",
            getString(R.string.action_source_code) to "https://github.com/backmeupplz/absplus",
            getString(R.string.action_privacy_policy) to "https://absplus.app/privacy/",
        ).forEach { (label, url) ->
            body.addView(button(label, style = androidx.appcompat.R.attr.borderlessButtonStyle) {
                runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
                    .onFailure { toast(getString(R.string.no_app_opens, url)) }
            }.lp(-1, -2))
        }
        body.addView(text(getString(R.string.version, version.versionName, version.longVersionCode), muted = true).pad(16, 12))
        show(page(body))
    }

    // --- downloads on this device (deleting never touches the server)

    private fun downloads() {
        begin()
        val body = col(subHeader(getString(R.string.title_downloads)))
        val jobs = Dl.jobs.toList()
        if (jobs.isNotEmpty()) {
            body.addView(row(
                section(getString(R.string.section_downloading)).lp(0, -2, 1f),
                button(getString(R.string.action_cancel_all), style = androidx.appcompat.R.attr.borderlessButtonStyle) {
                    confirm(resources.getQuantityString(R.plurals.confirm_cancel_all, jobs.size, jobs.size)) { jobs.forEach { Dl.cancel(it.n) }; Abs.dlChanged(); downloads() }
                }.apply { isVisible = jobs.size > 1 },
            ).apply { setPaddingRelative(0, 0, dp(8), 0) })
            val rows = jobs.map { jobRow(it).also { (v, _) -> body.addView(v) } }
            onDlTick = { rows.forEach { it.second() } }
        }
        onDl = { downloads() }
        val items = Abs.downloadRows(getString(R.string.unknown_item)).map { it to it.size }
        val total = items.sumOf { it.second }
        if (jobs.isNotEmpty() && items.isNotEmpty()) body.addView(section(getString(R.string.section_on_this_device)))
        if (items.isEmpty() && jobs.isEmpty()) body.addView(text(getString(R.string.empty_downloaded), muted = true).pad(16, 4))
        if (items.isNotEmpty()) {
            body.addView(row(
                text(resources.getQuantityString(R.plurals.items_count, items.size, items.size) + " · ${mb(total)}", muted = true).lp(0, -2, 1f),
                button(getString(R.string.action_remove_all), R.drawable.i_delete, M.attr.materialButtonOutlinedStyle) {
                    confirm(resources.getQuantityString(R.plurals.confirm_remove_all, items.size, items.size, mb(total))) {
                        Abs.downloads().forEach { Abs.removeAll(it) }
                        downloads()
                    }
                },
            ).pad(16, 4))
            items.forEach { (d, size) ->
                val c = d.card
                body.addView(listRow(c, "${c.sub} · ${mb(size)}", R.drawable.i_delete, {
                    confirm(getString(R.string.confirm_remove_download, c.title)) { d.remove(); downloads() }
                }) { push { item(c.id) } })
            }
        }
        show(page(body, 720))
    }

    /** a title in the download queue, with live progress and a cancel button; returns the view and its updater */
    private fun jobRow(j: Dl.Job): Pair<View, () -> Unit> {
        val cover = Cover(this).lp(dp(56), dp(56))
        Covers.load(cover, j.n.item)
        val meta = text("", M.attr.textAppearanceBodySmall, 1, muted = true)
        val prog = LinearProgressIndicator(this).apply { max = 1000; trackThickness = dp(4); trackCornerRadius = dp(2) }.lp(m = 0)
        (prog.layoutParams as LinearLayout.LayoutParams).topMargin = dp(6)
        val r = row(
            cover,
            button(getString(R.string.action_retry), style = androidx.appcompat.R.attr.borderlessButtonStyle) { Dl.retry(this, j); downloads() }.apply { isVisible = j.error != null },
            col(text(j.n.title, M.attr.textAppearanceTitleSmall, 2), meta, prog).pad(14, 0).lp(0, -2, 1f),
            icon(R.drawable.i_close, getString(R.string.action_cancel_download_of, j.n.title)) { confirm(getString(R.string.confirm_cancel_download, j.n.title)) { Dl.cancel(j.n); Dl.start(this); Abs.dlChanged(); downloads() } },
        ).pad(16, 8)
        r.setBackgroundResource(res(android.R.attr.selectableItemBackground))
        r.setOnClickListener { push { item(j.n.item) } }
        val upd = {
            meta.text = dlStatus(j)
            progress(prog, j)
        }
        upd()
        return r to upd
    }

    /** "45% · 47 of 105 MB", "Queued" or "Waiting for connection" */
    private fun dlStatus(j: Dl.Job) = j.error?.text(this) ?: when {
        j !== Dl.next -> getString(R.string.dl_queued)
        j.waiting -> getString(R.string.dl_waiting)
        else -> getString(R.string.dl_progress, (Dl.pct(j) * 100).toInt(), mb(j.got), mb(j.total))
    }

    /** determinate while bytes are coming in, indeterminate while queued or waiting */
    private fun progress(p: com.google.android.material.progressindicator.BaseProgressIndicator<*>, j: Dl.Job) {
        val known = j === Dl.next && !j.waiting && j.error == null && j.total > 0
        if (p.isIndeterminate == known) { // can't switch modes while shown
            val v = p.visibility
            p.visibility = View.INVISIBLE
            p.isIndeterminate = !known
            p.visibility = v
        }
        if (known) p.setProgressCompat((Dl.pct(j) * 1000).toInt(), true)
    }

    private fun mb(b: Long) = Formatter.formatShortFileSize(this, b) // units in the UI language, like iOS

    // --- tiles & rows

    private class Tile(val cover: Cover, val badge: View, val prog: LinearProgressIndicator, val title: TextView, val sub: TextView, var key: String = "")

    /** offline: only what's playable without the server */
    private fun avail(cards: List<Card>) = if (Abs.offline) cards.filter { Abs.downloaded(it) } else cards

    // Each page owns its filtered snapshot and refreshes it with its viewport anchor.
    private fun grid(ratio: Float, cards: () -> List<Card>) = RecyclerView(this).apply {
        layoutManager = GridLayoutManager(context, span())
        clipToPadding = false
        pad(10, 4)
        adapter = Rv({ cards().size }, { tile(-1, ratio) }, { v, i ->
            val c = cards()[i]
            bindTile(v, c)
            v.setOnClickListener { push { item(c.id) } }
        })
    }

    private fun tile(width: Int, ratio: Float = 1f): View {
        val cover = Cover(this, ratio)
        val badge = ImageView(this).apply {
            setImageResource(R.drawable.i_download_done_fill)
            imageTintList = android.content.res.ColorStateList.valueOf(color(M.attr.colorOnPrimary))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color(androidx.appcompat.R.attr.colorPrimary)) }
            pad(3)
        }
        val frame = FrameLayout(this).apply {
            addView(cover)
            addView(badge, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.TOP or Gravity.END).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
        }
        val prog = LinearProgressIndicator(this).apply { max = 1000; trackThickness = dp(3); trackCornerRadius = dp(2) }.lp(m = 0)
        (prog.layoutParams as LinearLayout.LayoutParams).topMargin = dp(4)
        val title = text("", M.attr.textAppearanceLabelLarge, 2).pad(0, 4)
        val sub = text("", M.attr.textAppearanceBodySmall, 1, muted = true)
        return col(frame, prog, title, sub).apply {
            pad(4)
            layoutParams = RecyclerView.LayoutParams(width, -2)
            tag = Tile(cover, badge, prog, title, sub)
            setBackgroundResource(res(android.R.attr.selectableItemBackground))
        }
    }

    private fun bindTile(v: View, c: Card) = (v.tag as Tile).run {
        key = c.key
        Covers.load(cover, c.id)
        title.text = c.title
        sub.text = c.sub
        badge.isVisible = Abs.downloaded(c)
        val p = Abs.pct(c.key) ?: 0.0
        prog.visibility = if (p > 0) View.VISIBLE else View.INVISIBLE
        prog.progress = (p * 1000).toInt()
    }

    private fun listRow(c: Card, meta: CharSequence, play: (() -> Unit)?, open: () -> Unit) =
        listRow(c, meta, R.drawable.i_play_arrow_fill, play, open)

    private fun listRow(c: Card, meta: CharSequence, actionIcon: Int, action: (() -> Unit)?, open: () -> Unit): View {
        val cover = Cover(this).lp(dp(56), dp(56))
        if (c.id.isNotEmpty()) Covers.load(cover, c.id)
        val r = row(cover, col(text(c.title, M.attr.textAppearanceTitleSmall, 2), text(meta, M.attr.textAppearanceBodySmall, 1, muted = true)).pad(14, 0).lp(0, -2, 1f))
        if (action != null) r.addView(icon(actionIcon, if (actionIcon == R.drawable.i_delete) getString(R.string.action_remove_download_of, c.title) else getString(R.string.action_play_title, c.title), M.attr.materialIconButtonFilledTonalStyle) { action() })
        r.pad(16, 8)
        r.setBackgroundResource(res(android.R.attr.selectableItemBackground))
        r.setOnClickListener { open() }
        return r
    }

    // --- item page

    private fun item(id: String) {
        begin()
        val rv = list(900).apply { layoutManager = LinearLayoutManager(context) }
        show(col(subHeader(""), rv.lp(-1, 0, 1f)))
        load("/api/items/$id?expanded=1", label = getString(R.string.label_title)) { renderItem(rv, it) }
    }

    private fun renderItem(rv: RecyclerView, j: JSONObject) {
        val c = Card.item(j)
        val m = j.getJSONObject("media")
        val md = m.getJSONObject("metadata")
        val book = j.getString("mediaType") == "book"
        val cover = ShapeableImageView(this).apply {
            adjustViewBounds = true
            maxHeight = dp(300)
            minimumWidth = dp(200)
            minimumHeight = dp(200)
            shapeAppearanceModel = ShapeAppearanceModel().withCornerSize(dp(16).toFloat())
            elevation = dp(6).toFloat()
        }
        Covers.load(cover, c.id)
        val centered = mutableListOf<View>() // centered under the cover, aligned to its side beside it
        val head = col(
            text(c.title, M.attr.textAppearanceHeadlineSmall).also { centered += it }.pad(0, 4),
            text(c.sub, M.attr.textAppearanceTitleMedium, 2, muted = true).also { centered += it },
        )
        // Cover beside the details when the page has room for both (iOS: 560 points, details 400), unless the text is
        // too big for half of it. The page lays this out from its own width, so folding or rotating keeps it.
        val top = Flip(this, { it >= dp(560) && resources.configuration.fontScale < 1.5f }) { side, width ->
            val w = min(dp(300), width - paddingLeft - paddingRight - dp(400))
            cover.layoutParams = LinearLayout.LayoutParams(if (side) w else -2, -2).apply {
                setMargins(dp(8), dp(8), dp(8), dp(8))
                marginEnd = dp(if (side) 24 else 8) // between the cover and the details, on either side in RTL
            }
            cover.maxHeight = dp(if (side) 480 else 300)
            head.layoutParams = LinearLayout.LayoutParams(if (side) 0 else -1, -2, if (side) 1f else 0f)
            gravity = if (side) Gravity.TOP else Gravity.CENTER_HORIZONTAL
            head.gravity = if (side) Gravity.START else Gravity.CENTER_HORIZONTAL
            centered.forEach { v -> if (v is TextView) v.gravity = if (side) Gravity.START else Gravity.CENTER else (v as LinearLayout).gravity = if (side) Gravity.START or Gravity.CENTER_VERTICAL else Gravity.CENTER }
        }.apply { addView(cover); addView(head) }.pad(16)

        val fav = icon(if (Abs.isFav(c.id)) R.drawable.i_favorite_fill else R.drawable.i_favorite,
            getString(if (Abs.isFav(c.id)) R.string.action_remove_favorite else R.string.action_add_favorite)) {}
        fav.setOnClickListener {
            if (!fav.isEnabled) return@setOnClickListener
            fav.isEnabled = false
            val on = Abs.toggleFav(c)
            val state = status(getString(R.string.label_favorites_sync))
            val owner = screen
            val syncScope = Abs.scope()
            var syncing = false
            fun sync() {
                if (syncing || syncScope != Abs.scope()) return
                syncing = true
                fav.isEnabled = false
                state.loading(true)
                bg({ Abs.pushFavs(); check(!JSONObject(Abs.p.getString("favq", "{}")).has(c.id)) }, { e ->
                    syncing = false
                    if (e is StaleSession || syncScope != Abs.scope()) state.success()
                    else if (owner == screen) { fav.isEnabled = true; state.failed(true, e, ::sync) }
                }) { syncing = false; if (owner == screen) { fav.isEnabled = true; state.success() } }
            }
            sync()
            fav.icon = ContextCompat.getDrawable(this, if (on) R.drawable.i_favorite_fill else R.drawable.i_favorite)
            fav.contentDescription = getString(if (on) R.string.action_remove_favorite else R.string.action_add_favorite)
            toast(getString(if (on) R.string.toast_favorite_added else R.string.toast_favorite_removed))
        }
        val share = icon(R.drawable.i_group, getString(R.string.action_share_progress)) { share(c.id, c.title) }
        var eps = listOf<Now>()
        var epAdapter: Rv? = null

        if (book) {
            val ts = Abs.tracks(m.optJSONArray("tracks") ?: org.json.JSONArray())
            val n = Now(c.id, null, c.title, c.sub, ts)
            val p = Abs.pct(c.id) ?: 0.0
            val meta = listOfNotNull(Abs.fmt(n.duration), resources.getQuantityString(R.plurals.files_count, ts.size, ts.size).takeIf { ts.size > 1 },
                if (p >= 1) getString(R.string.progress_finished) else if (p > 0) getString(R.string.progress_done, (p * 100).toInt()) else null)
            head.addView(text(meta.joinToString(" · "), muted = true).also { centered += it }.pad(0, 6))
            val dl = dlView()
            fun updDl() = bindDl(dl, n)
            updDl()
            onDl = { updDl() }
            onDlTick = { updDl() }
            val play = button(getString(if (p > 0 && p < 1) R.string.action_resume else R.string.action_play), R.drawable.i_play_arrow_fill) { play(n) }
            play.isEnabled = ts.isNotEmpty()
            if (ts.isEmpty()) head.addView(text(getString(R.string.no_audio), muted = true).also { centered += it })
            head.addView(row(play.lp(-2, -2), dl, fav, share).also { centered += it }.pad(0, 8))
        } else {
            val a = m.getJSONArray("episodes")
            val list = (0 until a.length()).map { a.getJSONObject(it) }.filter { it.has("audioFile") }
                .filter { !Abs.offline || Abs.done(c.id, Abs.track(it.getJSONObject("audioFile"), 0.0)) }.sortedByDescending { it.optLong("publishedAt") }
            eps = list.map { Now(c.id, it.getString("id"), it.str("title"), c.title, listOf(Abs.track(it.getJSONObject("audioFile"), 0.0))) }
            val dates = list.map { it.optLong("publishedAt").takeIf { t -> t > 0 }?.let { t -> DateUtils.formatDateTime(this, t, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH) } }
            head.addView(text(resources.getQuantityString(R.plurals.episodes_count, eps.size, eps.size), muted = true).also { centered += it }.pad(0, 6))
            head.addView(row(fav, share).also { centered += it })
            val ad = Rv({ eps.size }, { episodeRow() }, { v, i -> bindEpisode(v, eps[i], dates[i]) })
            onDl = { ad.notifyDataSetChanged() }
            onDlTick = { if (Dl.jobs.any { it.n.item == c.id }) ad.notifyDataSetChanged() }
            epAdapter = ad
        }
        val desc = HtmlCompat.fromHtml(md.str("description"), HtmlCompat.FROM_HTML_MODE_COMPACT).trim()
        if (desc.isNotEmpty()) head.addView(text(desc, M.attr.textAppearanceBodyMedium, 4).apply {
            setOnClickListener { maxLines = if (maxLines == 4) Int.MAX_VALUE else 4 }
        }.pad(4, 8))
        if (!book) head.addView(text(getString(R.string.section_episodes), M.attr.textAppearanceTitleMedium).lp().pad(0, 8))
        top.layoutParams = RecyclerView.LayoutParams(-1, -2)
        val one = Rv({ 1 }, { top.also { (it.parent as? ViewGroup)?.removeView(it) } }, { _, _ -> })
        val position = rv.layoutManager?.onSaveInstanceState()
        rv.adapter = epAdapter?.let { ConcatAdapter(one, it) } ?: one
        position?.let { rv.layoutManager?.onRestoreInstanceState(it) }
    }

    private class EpRow(val title: TextView, val meta: TextView, val dl: View, val play: MaterialButton)

    private fun episodeRow(): View {
        val title = text("", M.attr.textAppearanceTitleSmall, 2)
        val meta = text("", M.attr.textAppearanceBodySmall, 1, muted = true)
        val dl = dlView()
        val play = icon(R.drawable.i_play_arrow_fill, getString(R.string.action_play_episode), M.attr.materialIconButtonFilledTonalStyle) {}
        return row(col(title, meta).lp(0, -2, 1f), dl, play).apply {
            pad(16, 6)
            layoutParams = RecyclerView.LayoutParams(-1, -2)
            setBackgroundResource(res(android.R.attr.selectableItemBackground))
            tag = EpRow(title, meta, dl, play)
        }
    }

    private fun bindEpisode(v: View, n: Now, date: String?) = (v.tag as EpRow).run {
        val t = n.tracks[0]
        val p = Abs.pct(n.key)
        title.text = n.title
        meta.text = listOfNotNull(date, Abs.fmt(n.duration), p?.let { if (it >= 1) getString(R.string.progress_finished) else getString(R.string.progress_percent, (it * 100).toInt()) }).joinToString(" · ")
        bindDl(dl, n)
        play.contentDescription = getString(R.string.action_play_title, n.title)
        play.setOnClickListener { play(n) }
        v.setOnClickListener { play(n) }
    }

    private class DlView(val btn: MaterialButton, val ring: CircularProgressIndicator)

    /** download button; while the title downloads, a ring around a stop icon shows its progress */
    private fun dlView(): View {
        val btn = icon(R.drawable.i_download, getString(R.string.action_download)) {}
        val ring = CircularProgressIndicator(this).apply { max = 1000; indicatorSize = dp(30); trackThickness = dp(3); isVisible = false }
        return FrameLayout(this).apply {
            addView(btn)
            addView(ring, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            tag = DlView(btn, ring)
        }
    }

    /** done -> remove, queued or downloading -> cancel, otherwise (incl. partial) -> download what's missing */
    private fun bindDl(v: View, n: Now) = (v.tag as DlView).run {
        val done = n.tracks.isNotEmpty() && n.tracks.all { Abs.done(n.item, it) }
        btn.isEnabled = n.tracks.isNotEmpty()
        val j = if (done) null else Dl.job(n.key)
        btn.icon = ContextCompat.getDrawable(this@Main, if (done) R.drawable.i_download_done_fill else if (j != null) R.drawable.i_stop else R.drawable.i_download)
        btn.contentDescription = when {
            done -> getString(R.string.action_remove_download_of, n.title)
            j != null -> getString(R.string.action_cancel_download_of, n.title)
            else -> getString(R.string.action_download_of, n.title)
        }
        ring.isVisible = j != null
        if (j != null) progress(ring, j)
        btn.setOnClickListener { if (done || j != null) removeDl(n, j != null) else download(n) }
    }

    private fun download(n: Now) {
        // Android 13+ hides the download progress notification until the app may post notifications
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        Dl.add(this, n)
        toast(getString(R.string.toast_downloading))
        onDl?.invoke()
        updateDl()
    }

    private fun removeDl(n: Now, busy: Boolean = false) = confirm(getString(if (busy) R.string.confirm_cancel_download else R.string.confirm_remove_download_short, n.title)) {
        if (busy) { Dl.cancel(n); Dl.start(this) } else Abs.remove(n.tracks.map { Abs.file(n.item, it) })
        Abs.dlChanged()
        onDl?.invoke()
        updateDl()
    }

    // --- the bar above the mini player while something downloads; tapping it opens the downloads screen

    private fun downloadBar(): MaterialCardView {
        dlCover = Cover(this).lp(dp(36), dp(36))
        dlTitle = text("", M.attr.textAppearanceTitleSmall, 1)
        dlSub = text("", M.attr.textAppearanceBodySmall, 1, muted = true)
        dlProg = LinearProgressIndicator(this).apply { max = 1000; trackThickness = dp(2) }
        val arrow = ImageView(this).apply {
            setImageResource(R.drawable.i_download)
            imageTintList = android.content.res.ColorStateList.valueOf(color(M.attr.colorOnSurfaceVariant))
        }
        return MaterialCardView(this, null, M.attr.materialCardViewFilledStyle).apply {
            addView(col(row(dlCover, col(dlTitle, dlSub).pad(12, 0).lp(0, -2, 1f), arrow.lp(dp(24), dp(24), m = 8)).pad(8, 4), dlProg))
            setOnClickListener { if (cur != this@Main::downloads) push(::downloads) }
            visibility = View.GONE
        }.lp(m = 8).also { (it.layoutParams as LinearLayout.LayoutParams).bottomMargin = 0 }
    }

    private fun updateDl() {
        val j = Dl.next ?: Dl.jobs.firstOrNull()
        dlBar.isVisible = j != null && Abs.me != null && signedIn
        if (j != null) {
            if (!Covers.isBound(dlCover, j.n.item)) Covers.load(dlCover, j.n.item)
            dlTitle.text = j.n.title
            dlSub.text = dlStatus(j) + (Dl.jobs.size - 1).let { if (it > 0) " · " + resources.getQuantityString(R.plurals.dl_more, it, it) else "" }
            progress(dlProg, j)
        }
        if (j != null || dlWas) onDlTick?.invoke()
        dlWas = j != null
    }

    // --- progress sharing

    private fun share(id: String, name: String) {
        val epoch = Abs.mediaEpoch
        val accts = Abs.accounts()
        val cur = Abs.shares(id)
        val checked = BooleanArray(accts.size) { accts[it] in cur }
        val d = MaterialAlertDialogBuilder(this).setTitle(getString(R.string.share_title, name))
            .setNeutralButton(getString(R.string.action_link_account)) { _, _ -> addAccount { share(id, name) } }
            .setNegativeButton(getString(R.string.action_cancel), null)
        if (accts.isEmpty()) d.setMessage(getString(R.string.share_none))
        else d.setMultiChoiceItems(accts.toTypedArray(), checked) { _, i, c -> checked[i] = c }
            .setPositiveButton(getString(R.string.action_save)) { _, _ ->
                if (epoch != Abs.mediaEpoch) return@setPositiveButton
                val sel = accts.filterIndexed { i, _ -> checked[i] }.toSet()
                val added = sel - cur
                if (added.isEmpty()) Abs.setShares(id, sel)
                else confirm(getString(R.string.share_confirm, name, ListFormatter.getInstance(resources.configuration.locales[0]).format(added))) {
                    Abs.setShares(id, sel)
                    toast(getString(R.string.toast_progress_shared))
                }
            }
        d.show()
    }

    private fun addAccount(then: () -> Unit) {
        val user = field(getString(R.string.hint_username))
        val pass = field(getString(R.string.hint_password), "", InputType.TYPE_TEXT_VARIATION_PASSWORD)
        var attempt: Abs.LoginAttempt? = null
        val message = text(getString(R.string.link_info), muted = true)
        val d = MaterialAlertDialogBuilder(this).setTitle(getString(R.string.link_title))
            .setView(col(message, user, pass, pad = 20))
            .setNegativeButton(getString(R.string.action_cancel), null).setPositiveButton(getString(R.string.action_link), null).create()
        d.setOnDismissListener { attempt?.cancel() }
        val gen = screen
        var running = false
        d.show()
        run {
            val go = d.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
            go.setOnClickListener {
                if (running) return@setOnClickListener
                running = true; go.isEnabled = false; go.text = getString(R.string.status_linking)
                d.setCancelable(false)
                d.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).isEnabled = false
                val current = Abs.beginLogin().also { attempt = it }
                val base = Abs.server
                val username = user.str(); val password = pass.str()
                bg({ Abs.login(base, username, password, false, current) }, {
                    if (it is StaleSession) { d.dismiss(); return@bg }
                    running = false; go.isEnabled = true; go.text = getString(R.string.action_link)
                    d.setCancelable(true)
                    d.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).isEnabled = true
                    message.text = if (it.message == null) getString(R.string.link_failed) else errorText(it)
                }) {
                    d.dismiss()
                    if (gen == screen) { if (it == Abs.me) toast(getString(R.string.link_self)) else { toast(getString(R.string.toast_linked, it)); then() } }
                }
            }
        }
    }

    // --- playback

    private fun playCard(c: Card) = preparePlay(c.key, Abs.scope(playback = true)) { captured ->
        val path = "/api/items/${c.id}?expanded=1"
        fun decode(raw: String): Now {
            val j = JSONObject(raw)
            Abs.validateCachedResponse(path, j)
            val m = j.getJSONObject("media")
            val n = if (c.ep == null) Now(c.id, null, c.title, c.sub, Abs.tracks(m.getJSONArray("tracks")))
            else {
                val a = m.getJSONArray("episodes")
                val e = (0 until a.length()).map { a.getJSONObject(it) }.first { it.getString("id") == c.ep }
                Now(c.id, c.ep, e.str("title"), Card.item(j).title, listOf(Abs.track(e.getJSONObject("audioFile"), 0.0)))
            }
            check(n.tracks.isNotEmpty()) { "No audio" }
            return n
        }
        runCatching { Abs.cached(path, captured)?.let(::decode) }.getOrNull() ?: decode(Abs.get(path, captured) { decode(it) })
    }

    private fun play(n: Now, captured: Abs.Scope = Abs.scope(playback = true)) = preparePlay(n.key, captured) { n }

    private fun preparePlay(key: String, captured: Abs.Scope, get: (Abs.Scope) -> Now) {
        if (captured != Abs.scope(playback = true) || Abs.loginPending || !signedIn) return
        if (pendingPlay == key && pendingPlayScope == captured) return
        pendingPlay = key
        pendingPlayScope = captured
        val request = ++playRequest
        val gen = screen
        val requestScope = Abs.scope()
        playStatus?.success()
        val state = status(getString(R.string.label_audio))
        playStatus = state
        state.loading(false)
        bg({
            Abs.inScope(captured) {}
            val n = get(captured)
            check(n.tracks.isNotEmpty()) { "No audio" }
            n to Abs.positions(n, captured)
        }, { e ->
            if (request != playRequest || gen != screen || captured != Abs.scope(playback = true) || e is StaleScope || e is StaleSession) {
                state.success()
                if (request == playRequest) pendingPlay = null
                return@bg
            }
            if (request == playRequest && gen == screen) {
                pendingPlay = null
                state.failed(false, e) { state.success(); preparePlay(key, captured, get) }
            }
        }) { (n, ps) ->
            if (request != playRequest || gen != screen || captured != Abs.scope(playback = true)) {
                state.success()
                if (request == playRequest) pendingPlay = null
                return@bg
            }
            pendingPlay = null
            state.success()
            if (ctl == null) { state.failed(false, IllegalStateException("Player not ready")) { state.success(); preparePlay(key, captured, get) }; return@bg }
            if (ps.size == 1) start(n, ps[0].time, captured = captured)
            else MaterialAlertDialogBuilder(this).setTitle(getString(R.string.resume_from, n.title))
                .setItems(ps.map { "${it.who.ifEmpty { getString(R.string.position_you) }} — ${Abs.fmt(it.time)}" }.toTypedArray()) { _, i ->
                    if (request == playRequest && gen == screen) Abs.ifCurrent(requestScope) { start(n, ps[i].time, captured = captured) }
                }.setNegativeButton(getString(R.string.action_cancel), null).show()
        }
    }

    /** After an app restart: put the last title back in the player, paused, at its latest position. */
    private fun restore() {
        val captured = Abs.scope(playback = true)
        Abs.ifCurrent(captured) {
            val c = ctl ?: return@ifCurrent
            if (c.mediaItemCount > 0 || Abs.me == null || Abs.loginPending || !signedIn) return@ifCurrent
            val n = Abs.now ?: Abs.loadNow() ?: return@ifCurrent
            // Show the last title right away from this device's position, then let the server move it on.
            start(n, Abs.localPos(n, captured)?.time ?: 0.0, play = false, captured = captured)
            if (c.mediaItemCount == 0) return@ifCurrent
            val request = playRequest
            val shown = Abs.pos(c, n)
            scopedBg(captured, { Abs.positions(n, captured).first().time }, {}) { t ->
                val target = if (t > n.duration - 5) 0.0 else t
                // Another device got further: follow it while nobody has touched the restored player.
                if (request == playRequest && pendingPlay == null && ctl === c && !c.playWhenReady && Abs.now === n &&
                    kotlin.math.abs(Abs.pos(c, n) - shown) < 1 && kotlin.math.abs(target - shown) > 1) seek(target)
            }
        }
    }

    private fun start(n: Now, t: Double, play: Boolean = true, captured: Abs.Scope) = Abs.ifCurrent(captured) {
        if (Abs.me == null || Abs.loginPending || !signedIn) return@ifCurrent
        val c = ctl ?: return@ifCurrent toast(getString(R.string.player_not_ready))
        Abs.now?.let { old -> if (old.key != n.key && c.mediaItemCount > 0 && Abs.nowScope == captured) Abs.pos(c, old).let { p -> Abs.push(old, p, false) } }
        Abs.bindPlayback(n, captured)
        Abs.saveNow(n)
        if (play) Abs.addHistory(n)
        val target = if (t > n.duration - 5) 0.0 else t
        // BookPlayer takes the start in book time, so the controller shows it before the session answers.
        c.setMediaItems(Abs.mediaItems(n, captured), n.at(target).first, (target * 1000).toLong())
        c.setPlaybackSpeed(Abs.p.getFloat("speed", 1f))
        c.prepare()
        if (!play) return@ifCurrent updatePlayer()
        c.play()
        updatePlayer()
        if (stack.isEmpty() && tabId == 0) home()
    }

    private fun seek(t: Double) {
        val n = Abs.now ?: return
        ctl?.seekTo(n.at(t).first, (t * 1000).toLong()) // book time, see BookPlayer
    }

    private fun miniPlayer(): MaterialCardView {
        miniCover = Cover(this).lp(dp(44), dp(44))
        miniTitle = text("", M.attr.textAppearanceTitleSmall, 1)
        miniSub = text("", M.attr.textAppearanceBodySmall, 1, muted = true)
        miniPlay = icon(R.drawable.i_play_arrow_fill, getString(R.string.action_play)) { ctl?.let { if (it.playerError != null) it.prepare(); Util.handlePlayPauseButtonAction(it) } }
        miniProg = LinearProgressIndicator(this).apply { max = 1000; trackThickness = dp(2); layoutDirection = View.LAYOUT_DIRECTION_LTR } // a timeline, so not mirrored
        return MaterialCardView(this, null, M.attr.materialCardViewFilledStyle).apply {
            addView(col(row(miniCover, col(miniTitle, miniSub).pad(12, 0).lp(0, -2, 1f), miniPlay).pad(8, 6), miniProg))
            setOnClickListener { openSheet() }
            visibility = View.GONE
        }.lp(m = 8)
    }

    private fun updatePlayer() {
        val c = ctl
        val n = Abs.now
        mini.isVisible = c != null && n != null && c.mediaItemCount > 0 && Abs.me != null && signedIn
        if (c == null || n == null || c.mediaItemCount == 0) return
        val pos = Abs.pos(c, n)
        val playing = !Util.shouldShowPlayButton(c)
        if (!Covers.isBound(miniCover, n.item)) Covers.load(miniCover, n.item)
        miniTitle.text = n.title
        miniSub.text = when {
            c.playerError != null -> getString(R.string.playback_failed)
            c.playbackState == androidx.media3.common.Player.STATE_BUFFERING -> getString(R.string.buffering)
            else -> n.author
        }
        miniPlay.contentDescription = getString(if (c.playerError != null) R.string.action_retry_playback else if (playing) R.string.action_pause else R.string.action_play)
        miniPlay.icon = ContextCompat.getDrawable(this, if (playing) R.drawable.i_pause_fill else R.drawable.i_play_arrow_fill)
        miniProg.progress = (pos / n.duration * 1000).toInt()
        sheet?.invoke(c, n, pos, playing)
    }

    private fun openSheet() {
        val n = Abs.now ?: return
        val d = BottomSheetDialog(this)
        val cover = Cover(this)
        Covers.load(cover, n.item)
        val title = text(n.title, M.attr.textAppearanceHeadlineSmall, 2).apply { gravity = Gravity.CENTER }
        val sub = text(n.author, M.attr.textAppearanceTitleMedium, 1, muted = true).apply { gravity = Gravity.CENTER }
        var dragging = false
        val slider = Slider(this).apply {
            contentDescription = getString(R.string.playback_position)
            valueTo = max(1f, n.duration.toFloat())
            setLabelFormatter { Abs.fmt(it.toDouble()) }
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(s: Slider) { dragging = true }
                override fun onStopTrackingTouch(s: Slider) { dragging = false; seek(s.value.toDouble()) }
            })
        }
        val el = text("", M.attr.textAppearanceLabelMedium, muted = true)
        val rem = text("", M.attr.textAppearanceLabelMedium, muted = true).apply { textDirection = View.TEXT_DIRECTION_LTR } // "-1:02:03", not "1:02:03-"
        val play = icon(R.drawable.i_play_arrow_fill, getString(R.string.action_play), M.attr.materialIconButtonFilledStyle) { ctl?.let { if (it.playerError != null) it.prepare(); Util.handlePlayPauseButtonAction(it) } }.apply {
            iconSize = dp(36)
            iconPadding = 0
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START // with no text this centers the icon
            setPadding(0, 0, 0, 0)
            insetTop = 0
            insetBottom = 0
        }
        val speed = button("1×", style = androidx.appcompat.R.attr.borderlessButtonStyle) {}
            .apply { contentDescription = getString(R.string.playback_speed, "1×") }
        speed.setOnClickListener {
            val c = ctl ?: return@setOnClickListener
            val s = speeds[(speeds.indexOf(c.playbackParameters.speed) + 1) % speeds.size]
            c.setPlaybackSpeed(s)
            Abs.p.edit().putFloat("speed", s).apply()
        }
        val controls = row(
            speed.lp(dp(72), -2),
            icon(R.drawable.i_replay_30, getString(R.string.action_rewind_30)) { ctl?.seekBack() }.apply { iconSize = dp(32) },
            play.lp(dp(80), dp(80), m = 12),
            icon(R.drawable.i_forward_30, getString(R.string.action_forward_30)) { ctl?.seekForward() }.apply { iconSize = dp(32) },
            View(this).lp(dp(72), 1),
        ).apply { gravity = Gravity.CENTER; layoutDirection = View.LAYOUT_DIRECTION_LTR }
        // Media controls and the timeline stay left to right in RTL languages (Material bidirectionality guidance).
        val panel = col(
            title.pad(16, 4), sub.pad(16, 0),
            slider.lp(m = 0).pad(8, 12), row(el.lp(0, -2, 1f), rem).apply { layoutDirection = View.LAYOUT_DIRECTION_LTR }.pad(24, 0), controls.pad(0, 12),
        ).apply { gravity = Gravity.CENTER_HORIZONTAL }
        // A window wider than tall puts the cover beside the controls; it follows rotation and folding while open, and
        // keeps the views (and a drag on the slider) as it flips.
        val split = Flip(this, { it >= dp(560) && resources.configuration.run { screenWidthDp > screenHeightDp } }) { side, width ->
            val size = if (side) minOf(dp(360), width * 2 / 5, dp(resources.configuration.screenHeightDp - 120)).coerceAtLeast(dp(120))
                else min(width - dp(64), dp(360))
            cover.layoutParams = LinearLayout.LayoutParams(size, size).apply {
                setMargins(dp(8), dp(8), dp(8), dp(8))
                marginStart = dp(if (side) 24 else 8)
            }
            // stacked, the controls stay at a comfortable width (iOS: 560 points) in a wide portrait sheet
            panel.layoutParams = LinearLayout.LayoutParams(if (side) 0 else min(width, dp(560)), -2, if (side) 1f else 0f)
            gravity = if (side) Gravity.CENTER_VERTICAL else Gravity.CENTER_HORIZONTAL
        }.apply { addView(cover); addView(panel) }
        val body = col(BottomSheetDragHandleView(this), split).apply { gravity = Gravity.CENTER_HORIZONTAL; setPadding(0, 0, 0, dp(24)) }
        d.setContentView(NestedScrollView(this).apply { addView(body) })
        d.behavior.maxWidth = dp(840) // Material's 640dp leaves no room for the cover beside the controls
        d.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        d.behavior.skipCollapsed = true
        sheet = { c, now, pos, playing ->
            if (now.key != n.key) d.dismiss()
            if (!dragging) slider.value = pos.toFloat().coerceIn(0f, slider.valueTo)
            sub.text = when { c.playerError != null -> getString(R.string.playback_failed); c.playbackState == androidx.media3.common.Player.STATE_BUFFERING -> getString(R.string.buffering); else -> now.author }
            el.text = Abs.fmt(pos)
            rem.text = "-" + Abs.fmt(max(0.0, now.duration - pos))
            play.icon = ContextCompat.getDrawable(this, if (playing) R.drawable.i_pause_fill else R.drawable.i_play_arrow_fill)
            play.contentDescription = getString(if (playing) R.string.action_pause else R.string.action_play)
            speed.text = "${c.playbackParameters.speed}×".replace(".0×", "×")
            speed.contentDescription = getString(R.string.playback_speed, speed.text)
        }
        d.setOnDismissListener { sheet = null }
        d.show()
        updatePlayer()
    }

    // --- helpers

    private fun ownsPage(gen: Int, retained: Boolean) = gen == screen || retained && stack.any {
        it.generation == gen && it.library == Abs.p.getString("lib", null)
    }

    /** Cache-first rendering with a page-owned, retryable terminal state. */
    private fun load(path: String, retained: Boolean = false, label: String = getString(R.string.label_content),
        cacheFirst: Boolean = true, valid: (() -> Boolean)? = null, render: (JSONObject) -> Unit) {
        val rows = loadRows
        val gen = rows.owner
        val captured = Abs.scope()
        val requestId = Any()
        rows.requests[path] = requestId
        rows.statuses.remove(path)?.let { (it.view.parent as? ViewGroup)?.removeView(it.view) }
        val state = status(label)
        rows.statuses[path] = state
        var rendered: String? = null
        var running = false
        fun deliver(raw: String) = Abs.ifCurrent(captured) {
            if (raw != rendered) {
                val current = loadRows
                loadRows = rows
                try {
                    val json = JSONObject(raw)
                    Abs.validateCachedResponse(path, json)
                    if (path == "/api/me") Abs.setMe(json, captured)
                    render(json); rendered = raw
                } finally { if (loadRows === rows) loadRows = current }
            }
        }
        fun ownsRequest() = rows.requests[path] === requestId && captured == Abs.scope() &&
            (valid?.invoke() ?: ownsPage(gen, retained))
        // Cache is a small local snapshot. Membership can explicitly require a fresh response.
        if (cacheFirst && ownsRequest()) runCatching { Abs.cached(path, captured)?.let(::deliver) }
        fun request() {
            if (running || !ownsRequest()) return
            running = true
            state.loading(rendered != null)
            bg({ Abs.get(path, captured) }, { e ->
                running = false
                if (ownsRequest() && e !is StaleScope) state.failed(rendered != null, e, ::request) else state.success()
            }) { raw ->
                running = false
                if (ownsRequest()) {
                    runCatching { deliver(raw) }.fold({ state.success() }, { state.failed(rendered != null, it, ::request) })
                } else state.success()
            }
        }
        request()
    }

    private fun <T> scopedBg(captured: Abs.Scope, work: () -> T, fail: (Throwable) -> Unit = ::err, done: (T) -> Unit): Thread {
        val epoch = Abs.mediaEpoch
        return thread {
            val r = runCatching { Abs.sessionWork(epoch) { Abs.inScope(captured) {}; work() } }
            runOnUiThread {
                if (!isDestroyed && epoch == Abs.mediaEpoch) Abs.ifCurrent(captured) { r.fold(done, fail) }
            }
        }
    }

    private fun <T> bg(work: () -> T, fail: (Throwable) -> Unit = ::err, done: (T) -> Unit): Thread {
        val epoch = Abs.mediaEpoch
        val owner = Abs.server to Abs.me
        return thread {
            val r = runCatching { Abs.sessionWork(epoch, work) }
            runOnUiThread {
                if (!isDestroyed && (epoch != Abs.mediaEpoch || owner != (Abs.server to Abs.me))) {
                    // Only terminal cleanup is delivered for the old owner, never its result.
                    fail(StaleSession())
                } else if (!isDestroyed) {
                    runCatching { Abs.inSession(epoch) { Abs.sessionWork(epoch) { r.fold(done, fail) } } }
                        .exceptionOrNull()?.let { if (it !is StaleSession) err(it) }
                }
            }
        }
    }

    private fun err(e: Throwable) {
        if (e is StaleSession || e is StaleScope) return
        toast(errorText(e))
        if (e is Expired) login()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun confirm(msg: String, yes: () -> Unit): androidx.appcompat.app.AlertDialog {
        val epoch = Abs.mediaEpoch
        return MaterialAlertDialogBuilder(this).setMessage(msg)
            .setNegativeButton(getString(R.string.action_cancel), null).setPositiveButton(getString(R.string.action_ok)) { _, _ -> if (epoch == Abs.mediaEpoch) yes() }.show()
    }

    private fun field(hint: String, v: String = "", type: Int = 0) = TextInputLayout(this).apply {
        this.hint = hint
        addView(TextInputEditText(context).apply {
            setText(v)
            // Single line first: setSingleLine swaps in SingleLineTransformationMethod, which would unmask a password set
            // before it; a password input type keeps the line single and installs PasswordTransformationMethod.
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or type
        })
        if (type == InputType.TYPE_TEXT_VARIATION_PASSWORD) endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
    }

    private fun TextInputLayout.str() = editText!!.text.toString()
}
