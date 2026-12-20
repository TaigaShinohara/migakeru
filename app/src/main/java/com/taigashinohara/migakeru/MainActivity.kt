package com.taigashinohara.migakeru

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import android.animation.ValueAnimator
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters

/** 夜明けのランドリー。画面の挿絵は保存済みの記録から毎回再構成する。 */
class MainActivity : Activity() {
    private var selectedDrum = Drum.MOON
    private var roofDaysAgo = 0
    private val navy = 0xFF10132F.toInt()
    private val navyLight = 0xFF21204A.toInt()
    private val orange = 0xFFFF926D.toInt()
    private val orangeHi = 0xFFFFA484.toInt()
    private val orangeLo = 0xFFFF916B.toInt()
    private val mint = 0xFF65DFD7.toInt()
    private val mintHi = 0xFF99F5DE.toInt()
    private val goldText = 0xFFFFDA91.toInt()
    private val ink = 0xFFFFF4E4.toInt()
    private val subOnGlass = 0xFFDADDF8.toInt()
    private val paleBlue = 0xFFC4C8E9.toInt()
    private val white = Color.WHITE

    private lateinit var content: FrameLayout
    private lateinit var tabButtons: List<Button>
    private var currentTab = 0
    private val scrollY = mutableMapOf<Int, Int>()
    private var journalOpenKey: String? = null
    private val journalDrafts = mutableMapOf<String, String>()
    private var weekOffset = 0
    private var openGuide = -1
    /** Profile keeps the on-device AI controls folded until asked. */
    private var aiDetailsOpen = false

    // v0.11.0: Health Connect auto-check plumbing.
    private val hcScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val hcSource by lazy { HealthConnectSource(this) }
    internal var openHealthSession: suspend () -> HealthReadSession? = { hcSource.openSession() }
    private var healthSync: Job? = null
    private var healthSyncPending = false
    private var healthPermissionMissing = false
    private var healthRevocation: Job? = null
    private var mainShown = false
    internal var now: () -> ZonedDateTime = { ZonedDateTime.now() }
    private fun today(): LocalDate = now().toLocalDate()
    private var shop: LaundryShop? = null
    private var roofSky: LaundrySky? = null
    private fun laundrySky(): LaundrySky {
        val time = now()
        val forecast = if (skyEnabled() && skyPermissionGranted()) {
            SkyWeather.readCache(prefs)?.takeIf { it.first == time.toLocalDate() }?.second
        } else null
        return LaundrySky(time.hour, time.minute, forecast)
    }
    private var displayedDate = today()
    private var displayedZone = ZoneId.systemDefault()
    private val dateChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_TIME_TICK && displayedDate == today()) {
                refreshClock()
            } else refreshDate()
        }
    }

    private fun refreshClock() {
        roofSky?.let { shown ->
            val fresh = laundrySky()
            if (shown.copy(minute = fresh.minute) != fresh) showScreen(1)
            return
        }
        val current = shop ?: return
        val sky = laundrySky()
        if (current.sky.copy(minute = sky.minute) != sky) showScreen(0)
        else current.minute(sky.minute)
    }

    // Onboarding state (mobile_onboarding skill; design v0.5 §5.5).
    private var obPage = 0
    private var obFocus: String? = null
    private var lastPraise = -1
    private lateinit var obContainer: FrameLayout
    private lateinit var obDots: LinearLayout
    private lateinit var obBackBtn: Button
    private lateinit var obSkipBtn: Button
    private val obHandler = Handler(Looper.getMainLooper())
    private var pendingAdvance: Runnable? = null

    private val choicePraises = listOf(
        "教えてくれてありがとう。",
        "なるほど。それがいちばん気になるんだね。",
        "いいね。そこから整えていこう。",
    )
    private val trialPraises = listOf(
        "できた。それが最初の一歩。",
        "その調子。タップ1つで十分。",
        "うん、もう始まってる。",
    )
    private val scoring by lazy { ScoringHistory(prefs) }
    private val prefs by lazy { getSharedPreferences("migakeru", MODE_PRIVATE) }

    private val dateFmt = DateTimeFormatter.ISO_LOCAL_DATE

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.let { state ->
            currentTab = state.getInt("tab").takeIf { it in VALID_SCREENS } ?: 0
            selectedDrum = Drum.entries.getOrNull(state.getInt("drum", 2)) ?: Drum.MOON
            roofDaysAgo = state.getInt("roof_days").coerceIn(0, 6)
            weekOffset = state.getInt("week_offset")
            openGuide = state.getInt("open_guide", -1)
            journalOpenKey = state.getString("open_journal")
            state.getBundle("journal_drafts")?.let { drafts ->
                drafts.keySet().forEach { key -> drafts.getString(key)?.let { journalDrafts[key] = it } }
            }
            obPage = state.getInt("onboarding_page").coerceIn(0, OB_TOTAL - 1)
            obFocus = state.getString("onboarding_focus")
        }
        try {
            if (!prefs.getBoolean("ob_done", false)) {
                showOnboarding()
            } else {
                showMain()
            }
        } catch (t: Throwable) {
            showError(t)
        }
    }

    override fun onStart() {
        super.onStart()
        registerReceiver(dateChanges, IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        })
    }

    override fun onResume() {
        super.onResume()
        refreshDate()
    }

    override fun onStop() {
        unregisterReceiver(dateChanges)
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", currentTab)
        outState.putInt("drum", selectedDrum.ordinal)
        outState.putInt("roof_days", roofDaysAgo)
        outState.putInt("week_offset", weekOffset)
        outState.putInt("open_guide", openGuide)
        outState.putString("open_journal", journalOpenKey)
        outState.putBundle("journal_drafts", Bundle().apply {
            journalDrafts.forEach { (key, draft) -> putString(key, draft) }
        })
        outState.putInt("onboarding_page", obPage)
        outState.putString("onboarding_focus", obFocus)
    }

    // ---------- バック操作 ----------
    // Sub-screens (catalog / guide / profile) step back to their parent,
    // the same destination as their on-screen "‹ …にもどる" button; the
    // mirror tab returns to the first tab (今日), and only 今日 falls
    // through to the system (leave the app).
    // API 33+: a framework OnBackInvokedCallback, registered only while
    // the current screen has a back target so the system's predictive
    // back-to-home animation stays intact on 今日. API 26–32 have no such
    // dispatcher and no androidx.activity dependency is worth adding for
    // them, so onBackPressed delegates to the same handler.
    private val backCallback by lazy(LazyThreadSafetyMode.NONE) {
        if (Build.VERSION.SDK_INT >= 33) OnBackInvokedCallback { handleBack() } else null
    }
    private var backCallbackRegistered = false

    private fun handleBack(): Boolean {
        if (!mainShown) {
            if (obPage > 0) {
                renderObPage(obPage - 1)
                return true
            }
            return false
        }
        val parent = BACK_TARGET[currentTab] ?: return false
        showScreen(parent)
        return true
    }

    private fun updateBackCallback() {
        if (Build.VERSION.SDK_INT < 33) return
        val want = if (mainShown) currentTab in BACK_TARGET else obPage > 0
        if (want == backCallbackRegistered) return
        val cb = backCallback ?: return
        if (want) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
        } else {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(cb)
        }
        backCallbackRegistered = want
    }

    @Deprecated("API 26-32 only; API 33+ uses OnBackInvokedCallback")
    override fun onBackPressed() {
        if (!handleBack()) @Suppress("DEPRECATION") super.onBackPressed()
    }

    override fun onDestroy() {
        cancelPendingAdvance()
        aiScope.cancel()
        hcScope.cancel()
        super.onDestroy()
    }

    private fun refreshDate() {
        val today = today()
        val zone = ZoneId.systemDefault()
        val changed = displayedDate != today || displayedZone != zone
        displayedDate = today
        displayedZone = zone
        if (!mainShown) {
            if (changed && ::obContainer.isInitialized && obPage == OB_TRIAL) renderObPage(obPage)
            return
        }
        if (changed) {
            roofDaysAgo = 0
            weekOffset = 0
            healthSync?.cancel()
            skyJob?.cancel()
        }
        applyOpenGoal(today)
        val settled = refreshProgress(today)
        if (changed || settled) showScreen(currentTab) else refreshClock()
        maybeFetchSky()
    }

    // View listeners capture the date that was displayed. Discard a stale
    // tap if the date changes before a system broadcast or resume arrives.
    private fun isCurrentDate(date: LocalDate): Boolean {
        if (date == today()) return true
        refreshDate()
        Toast.makeText(this, "日付が変わったよ。今日の分をタップしてね", Toast.LENGTH_SHORT).show()
        return false
    }

    private fun applyTopInset(
        view: View,
        baseTopDp: Int,
        bottomDp: Int,
        sidesDp: Int = 0,
        padBottomInset: Boolean = false,
    ) {
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(dp(sidesDp) + bars.left, dp(baseTopDp) + bars.top, dp(sidesDp) + bars.right,
                dp(bottomDp) + if (padBottomInset) bars.bottom else 0)
            insets
        }
    }

    private fun applyBottomInset(view: View, sidesDp: Int = 0, bottomDp: Int = 0) {
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val layout = v.layoutParams as FrameLayout.LayoutParams
            layout.setMargins(dp(sidesDp) + bars.left, 0, dp(sidesDp) + bars.right, dp(bottomDp) + bars.bottom)
            v.layoutParams = layout
            insets
        }
    }

    /** A startup failure must be readable, and must offer a way back. */
    private fun showError(t: Throwable) {
        val root = FrameLayout(this)
        root.addView(backgroundLayer(), FrameLayout.LayoutParams(-1, -1))
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(48), dp(20), dp(24))
        }
        page.addView(label("うまく開けなかった。", 22f, white, bold = true, sentence = true))
        page.addView(
            label("もう一度開いてみて。それでも同じなら、「詳しく」を開いて、その内容を教えて。", 15f, paleBlue, sentence = true),
            fullLp(8),
        )
        page.addView(primaryButton("もう一度開く") {
            try {
                if (!prefs.getBoolean("ob_done", false)) showOnboarding() else showMain()
            } catch (again: Throwable) {
                showError(again)
            }
        }, fullLp(24))
        val detail = TextView(this).apply {
            text = "${t.javaClass.simpleName}\n${t.message}\n\n" +
                t.stackTraceToString().lineSequence().take(12).joinToString("\n")
            setTextColor(paleBlue)
            textSize = 13f
            visibility = View.GONE
        }
        page.addView(ghostButton("詳しく") {
            detail.visibility = if (detail.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }, fullLp(12))
        page.addView(detail, fullLp(12))
        val scroll = ScrollView(this).apply { addView(page) }
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
    }

    /**
     * v0.4.1 diagnostic: after the first layout pass, verify the main column
     * actually measured. If the content area collapsed, draw the measured
     * numbers as an overlay on the root (the root demonstrably paints).
     */
    private fun selfCheck(root: FrameLayout, mode: String) {
        root.post {
            val info = StringBuilder("診断モード: $mode")
            var broken = false
            try {
                info.append(" / ob_done=${prefs.getBoolean("ob_done", false)}")
                info.append(" / root=${root.width}x${root.height}")
                if (mode == "main") {
                    info.append(" / content=${content.width}x${content.height} 子=${content.childCount}")
                    val sv = content.getChildAt(0) as? ScrollView
                    val page = sv?.getChildAt(0) as? LinearLayout
                    info.append(" / sv=${sv?.width}x${sv?.height} page=${page?.width}x${page?.height} page子=${page?.childCount}")
                    if (content.height == 0 || page == null || page.childCount == 0 || page.height == 0) broken = true
                } else {
                    info.append(" / ob子=${obContainer.childCount} ob=${obContainer.width}x${obContainer.height}")
                    if (obContainer.height == 0 || obContainer.childCount == 0) broken = true
                }
            } catch (t: Throwable) {
                info.append(" / 診断中の例外: ${t.javaClass.simpleName}: ${t.message}")
                broken = true
            }
            if (broken) {
                val tv = TextView(this).apply {
                    text = info.toString()
                    setTextColor(white)
                    textSize = 13f
                    setBackgroundColor(Color.argb(200, 0, 0, 0))
                    setPadding(dp(16), dp(40), dp(16), dp(16))
                }
                root.addView(tv, FrameLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }
    }

    private fun showMain() {
        displayedDate = today()
        displayedZone = ZoneId.systemDefault()
        scoring.initialize(displayedDate, challengeSchedules(), prefs.contains("ch_set"))
        initChallengeSystem(displayedDate)
        repairDuplicateBonusPoints()
        applyOpenGoal(displayedDate)
        mainShown = true
        // Initial rendering happens after local settlement.
        if (!hcLinked()) settlePastDays(displayedDate.minusDays(1))
        val root = FrameLayout(this)
        root.addView(backgroundLayer(), FrameLayout.LayoutParams(-1, -1))

        // v0.4.2: no LinearLayout weight for the content area. The v0.4.1
        // on-device diagnostic showed the weight-1 child measuring 0 high
        // (blank screen) on the user's Pixel, so the layout is now pure
        // FrameLayout layering — the mechanism that demonstrably paints
        // (background, overlays). The tab bar overlays the bottom and the
        // content keeps clear of it via bottom padding.
        content = FrameLayout(this)
        content.setPadding(0, 0, 0, dp(92))
        applyTopInset(content, 0, 92, padBottomInset = true)
        root.addView(content, FrameLayout.LayoutParams(-1, -1))

        // Tab bar: one reading-glass surface (dark-side tint), floating.
        val tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.argb(26, 255, 255, 255), Color.argb(18, 255, 255, 255)),
            ).apply {
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.argb(89, 0x83, 0xC7, 0xED))
            }
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        val barLp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM,
        )
        barLp.setMargins(dp(12), 0, dp(12), dp(12))
        // v0.15.0 (user's structure): two tabs only — 今日 (the todo)
        // and 鏡 (the accumulation). The catalog and guide hang under
        // 今日； the profile hangs under 鏡.
        val names = listOf("今日", "鏡")
        tabButtons = names.mapIndexed { i, name ->
            Button(this).apply {
                text = name
                textSize = 15f
                setOnClickListener { showScreen(i) }
            }
        }
        tabButtons.forEach {
            tabBar.addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(tabBar, barLp)
        applyBottomInset(tabBar, sidesDp = 12, bottomDp = 12)
        setContentView(root)
        showScreen(currentTab)
        selfCheck(root, "main")
        if (hcLinked()) refreshProgress(displayedDate)
        maybeFetchSky()
    }

    private fun backgroundLayer() = View(this).apply {
        background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(navyLight, navy),
        )
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---------- storage ----------

    private fun doneSet(): MutableSet<String> =
        prefs.getStringSet("done", emptySet())?.toMutableSet() ?: mutableSetOf()

    private fun isDone(itemId: String, date: LocalDate) = doneSet().contains("$itemId@${date.format(dateFmt)}")

    private fun setDone(itemId: String, date: LocalDate, done: Boolean) {
        val set = doneSet()
        val key = "$itemId@${date.format(dateFmt)}"
        if (done) set.add(key) else set.remove(key)
        val editor = prefs.edit().putStringSet("done", set)
        if (itemId in HealthConnectSource.autoChallengeIds) {
            val off = hcOffSet()
            val auto = hcAutoSet()
            if (done) off.remove(key) else off.add(key)
            auto.remove(key)
            editor.putStringSet("hc_off", off).putStringSet("hc_auto", auto)
        }
        if (itemId == MigakeruLogic.OPEN_GOAL_ID) {
            // Same rule as the health auto-checks: a manual uncheck wins
            // for the rest of the day; the opener does not re-check it.
            val off = openGoalOffDates()
            val day = date.format(dateFmt)
            if (done) off.remove(day) else off.add(day)
            // Only today's entry is ever read, so older days are dropped
            // on every write (ISO dates compare correctly as strings).
            val todayKey = today().format(dateFmt)
            off.removeAll { it < todayKey }
            editor.putStringSet("open_goal_off", off)
        }
        editor.apply()
    }

    /** Dates on which the user manually unchecked the starter challenge. */
    private fun openGoalOffDates(): MutableSet<String> =
        prefs.getStringSet("open_goal_off", emptySet())?.toMutableSet() ?: mutableSetOf()

    /**
     * v0.14.2: the starter challenge completes the moment the app is
     * opened (user's request) — one checklist item is already filled,
     * so starting the day feels like progress, not homework.
     */
    private fun applyOpenGoal(today: LocalDate) {
        val id = MigakeruLogic.OPEN_GOAL_ID
        if (id !in challengeSet()) return
        if (isDone(id, today)) return
        if (today.format(dateFmt) in openGoalOffDates()) return
        setDone(id, today, true)
    }

    private fun doneDatesFor(itemId: String): List<LocalDate> =
        doneSet().filter { it.startsWith("$itemId@") }
            .mapNotNull { runCatching { LocalDate.parse(it.substringAfter("@"), dateFmt) }.getOrNull() }

    private fun completionsOn(date: LocalDate, records: Set<String> = doneSet()): Set<String> {
        val suffix = "@${date.format(dateFmt)}"
        return records.filter { it.endsWith(suffix) }.map { it.substringBeforeLast('@') }.toSet()
    }

    /** Ever-graduated item ids — the permanent badge record （鏡画面）. */
    private fun badges(): Set<String> = prefs.getStringSet("graduated", emptySet()) ?: emptySet()

    // ---------- v0.11.0: Health Connect auto-check ----------

    private fun hcLinked(): Boolean = prefs.getBoolean("hc_linked", false)

    /** "id@date" entries the health data checked off (same shape as done). */
    private fun hcAutoSet(): MutableSet<String> =
        prefs.getStringSet("hc_auto", emptySet())?.toMutableSet() ?: mutableSetOf()

    private fun isAutoDone(itemId: String, date: LocalDate) =
        hcAutoSet().contains("$itemId@${date.format(dateFmt)}")

    /** Auto-checks the user manually undid — never re-added that day. */
    private fun hcOffSet(): MutableSet<String> =
        prefs.getStringSet("hc_off", emptySet())?.toMutableSet() ?: mutableSetOf()

    private fun mergeAutoDone(date: LocalDate, ids: Set<String>): Boolean {
        if (!hcLinked() || ids.isEmpty()) return false
        val wanted = autoCandidates(date) intersect ids
        if (wanted.isEmpty()) return false
        val keys = wanted.map { "$it@${date.format(dateFmt)}" }
        prefs.edit()
            .putStringSet("done", doneSet() + keys)
            .putStringSet("hc_auto", hcAutoSet() + keys)
            .apply()
        return true
    }

    private fun autoCandidates(date: LocalDate): Set<String> {
        val off = hcOffSet()
        val done = completionsOn(date)
        return setForDate(date).filterTo(mutableSetOf()) {
            it in HealthConnectSource.autoChallengeIds && it !in done && "$it@${date.format(dateFmt)}" !in off
        }
    }

    private fun refreshProgress(today: LocalDate): Boolean {
        if (!hcLinked()) return settlePastDays(today.minusDays(1))
        if (healthSync?.isActive == true) return false
        healthSync = hcScope.launch { syncHealthThenSettle(today) }
        return false
    }

    private suspend fun syncHealthThenSettle(today: LocalDate) {
        val start = settledUntil() ?: return
        val linkedFrom = prefs.getString("hc_linked_from", null)
            ?.let { runCatching { LocalDate.parse(it, dateFmt) }.getOrNull() }
        val session = openHealthSession()
        var changed = false

        suspend fun read(date: LocalDate): HealthDayRead {
            if (linkedFrom != null && date.isBefore(linkedFrom)) return HealthDayRead()
            val candidates = autoCandidates(date)
            if (candidates.isEmpty()) return HealthDayRead()
            val result = session?.read(date, candidates) ?: HealthDayRead(failed = candidates)
            currentCoroutineContext().ensureActive()
            if (hcLinked() && today == today()) {
                changed = mergeAutoDone(date, result.completed) || changed
            }
            return result
        }

        var through = start
        val yesterday = today.minusDays(1)
        var waiting = false
        for (index in 0 until MAX_SETTLEMENT_DAYS) {
            val date = through.plusDays(1)
            if (date.isAfter(yesterday)) break
            val result = read(date)
            val unresolved = autoCandidates(date)
            // Overnight sources can publish the previous day's data late.
            // A successful empty read for an older day can be settled.
            if (result.failed.any { it in unresolved } ||
                (date == yesterday && result.missing.any { it in unresolved })
            ) {
                waiting = true
                break
            }
            through = date
        }

        // An older pending day must not delay recent automatic checks.
        if (waiting && through.plusDays(1).isBefore(yesterday)) read(yesterday)
        val todaysRead = read(today)
        if (!hcLinked() || today != today()) return
        val settled = settlePastDays(through)
        val pending = waiting || todaysRead.failed.isNotEmpty()
        val missingPermission = session?.hasReadPermission == false
        val statusChanged = healthSyncPending != pending || healthPermissionMissing != missingPermission
        healthSyncPending = pending
        healthPermissionMissing = missingPermission
        if (mainShown && (changed || settled || statusChanged)) showScreen(currentTab)
    }

    private fun requestHealthPermissions() {
        if (healthRevocation?.isActive == true) {
            Toast.makeText(this, "連携解除を処理中です", Toast.LENGTH_SHORT).show()
            return
        }
        val requested = hcSource.requestablePermissions()
        if (requested.isEmpty()) {
            Toast.makeText(this, "Health Connect が見つからなかった", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = hcSource.permissionContract().createIntent(this, requested)
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_HC_PERMISSIONS)
    }

    @Deprecated("The HC permission contract is launched manually (plain Activity).")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_HC_PERMISSIONS) return
        val granted = runCatching {
            hcSource.permissionContract().parseResult(resultCode, data)
        }.getOrDefault(emptySet())
        if (granted.isNotEmpty()) {
            val editor = prefs.edit().putBoolean("hc_linked", true)
            if (!hcLinked()) editor.putString("hc_linked_from", today().format(dateFmt))
            editor.apply()
            healthSync?.cancel()
            refreshDate()
            Toast.makeText(this, "許可された項目を自動チェックするよ", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "許可されなかったから、連携はお休み", Toast.LENGTH_SHORT).show()
        }
        if (mainShown) showScreen(currentTab)
    }

    private fun disconnectHealth() {
        healthSync?.cancel()
        healthSyncPending = false
        healthPermissionMissing = false
        prefs.edit().putBoolean("hc_linked", false).remove("hc_linked_from").apply()
        healthRevocation = hcScope.launch {
            val revoked = hcSource.revokePermissions()
            val message = if (revoked) "連携をやめて、読み取り権限を解除したよ"
                else "連携を停止しました。権限は Health Connect の設定で確認できます"
            Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
        }
        refreshDate()
        showScreen(currentTab)
    }

    /** Most recent completion day before [today]; null if none yet. */
    private fun lastActiveBefore(today: LocalDate): LocalDate? =
        MigakeruLogic.lastActiveDay(doneSet(), today)

    // ---------- v0.7.0: チャレンジ＆ポイント ----------

    /** User-created custom challenges, sorted deterministically by id. */
    private fun customChallenges(): List<MigakeruLogic.CustomChallenge> =
        (prefs.getStringSet("ch_custom", emptySet()) ?: emptySet())
            .mapNotNull { MigakeruLogic.parseCustom(it) }
            .sortedBy { it.id }

    // Keep the pillar and original point value for historical totals, never the deleted name.
    internal fun historicalChallenges() = customChallenges() +
        prefs.getStringSet("ch_archive", emptySet()).orEmpty().mapNotNull(MigakeruLogic::parseCustom)

    private fun saveCustomChallenges(list: List<MigakeruLogic.CustomChallenge>) {
        prefs.edit().putStringSet(
            "ch_custom",
            list.map { MigakeruLogic.serializeCustom(it) }.toSet(),
        ).apply()
    }

    internal fun addCustomChallenge(
        pillar: String,
        rawLabel: String,
        points: Int,
        schedule: MigakeruLogic.ChallengeSchedule = MigakeruLogic.ChallengeSchedule.Daily,
    ): MigakeruLogic.CustomChallenge? {
        val label = MigakeruLogic.sanitizeCustomLabel(rawLabel)
        if (label.isEmpty()) return null
        val existing = customChallenges()
        val nextSeq = (prefs.getInt("ch_custom_seq", existing.size) + 1).coerceAtLeast(1)
        val id = "${MigakeruLogic.CUSTOM_ID_PREFIX}$nextSeq"
        val created = MigakeruLogic.CustomChallenge(id, pillar, label, points.coerceIn(1, 5))
        prefs.edit().putInt("ch_custom_seq", nextSeq).apply()
        saveCustomChallenges(existing + created)
        if (schedule != MigakeruLogic.ChallengeSchedule.Daily) {
            saveChallengeSchedule(id, schedule)
        }
        val currentSet = challengeSet()
        if (MigakeruLogic.canAddToSet(id, currentSet, slotCount())) {
            saveChallengeSet(currentSet + id)
        }
        return created
    }

    internal fun deleteCustomChallenge(id: String) {
        val active = customChallenges()
        val item = active.firstOrNull { it.id == id } ?: return
        if (doneSet().any { it.startsWith("$id@") }) {
            val archived = MigakeruLogic.serializeCustom(item.copy(label = "削除済み"))
            val old = prefs.getStringSet("ch_archive", emptySet()).orEmpty()
            prefs.edit().putStringSet("ch_archive", old + archived).apply()
        }
        val updated = active.filterNot { it.id == id }
        saveCustomChallenges(updated)
        val currentSet = challengeSet()
        if (id in currentSet) saveChallengeSet(currentSet - id)
        saveChallengeSchedule(id, MigakeruLogic.ChallengeSchedule.Daily)
    }

    private fun confirmDeleteCustom(item: Item) {
        AlertDialog.Builder(this)
            .setTitle("『${item.label}』を削除しますか？")
            .setMessage("カタログとセットから外します。これまでの累計記録は残ります。")
            .setNegativeButton("やめる", null)
            .setPositiveButton("削除する") { _, _ ->
                deleteCustomChallenge(item.id)
                Toast.makeText(this, "『${item.label}』を削除したよ", Toast.LENGTH_SHORT).show()
                showScreen(currentTab)
            }
            .show()
    }

    private fun showCreateCustomDialog() {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val nameInput = EditText(this).apply {
            hint = "例：英語を15分勉強する（24文字まで）"
            setSingleLine(true)
        }
        form.addView(nameInput)

        val pillarHeader = TextView(this).apply {
            text = "カテゴリ"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(12), 0, dp(4))
        }
        form.addView(pillarHeader)
        val pillars = listOf(Item.KARADA, Item.MITAME, Item.KOKORO)
        val pillarGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        pillars.forEachIndexed { idx, p ->
            val rb = RadioButton(this).apply {
                id = View.generateViewId()
                text = p
                isChecked = idx == 0
            }
            pillarGroup.addView(rb)
        }
        form.addView(pillarGroup)

        val ptHeader = TextView(this).apply {
            text = "ポイント（続けやすさの目安）"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(12), 0, dp(4))
        }
        form.addView(ptHeader)
        val ptGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        (1..5).forEach { pt ->
            val rb = RadioButton(this).apply {
                id = View.generateViewId()
                text = "${pt}pt"
                tag = pt
                isChecked = pt == 2
            }
            ptGroup.addView(rb)
        }
        form.addView(ptGroup)

        val freqHeader = TextView(this).apply {
            text = "頻度"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(12), 0, dp(4))
        }
        form.addView(freqHeader)
        val presets = MigakeruLogic.SCHEDULE_PRESETS
        val freqGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        presets.forEachIndexed { idx, (label, _) ->
            val rb = RadioButton(this).apply {
                id = View.generateViewId()
                text = label
                tag = idx
                isChecked = idx == 0
            }
            freqGroup.addView(rb)
        }
        form.addView(freqGroup)

        val scroll = ScrollView(this).apply { addView(form) }
        AlertDialog.Builder(this)
            .setTitle("オリジナル習慣をつくる")
            .setView(scroll)
            .setNegativeButton("やめる", null)
            .setPositiveButton("作成する") { _, _ ->
                val raw = nameInput.text?.toString().orEmpty()
                val chosenPillar = (0 until pillarGroup.childCount)
                    .map { pillarGroup.getChildAt(it) as RadioButton }
                    .firstOrNull { it.isChecked }?.text?.toString() ?: Item.KARADA
                val chosenPts = (0 until ptGroup.childCount)
                    .map { ptGroup.getChildAt(it) as RadioButton }
                    .firstOrNull { it.isChecked }?.tag as? Int ?: 2
                val chosenFreqIdx = (0 until freqGroup.childCount)
                    .map { freqGroup.getChildAt(it) as RadioButton }
                    .firstOrNull { it.isChecked }?.tag as? Int ?: 0
                val created = addCustomChallenge(chosenPillar, raw, chosenPts, presets[chosenFreqIdx].second)
                if (created == null) {
                    Toast.makeText(this, "習慣の名前を入力してね", Toast.LENGTH_SHORT).show()
                } else {
                    val inSet = created.id in challengeSet()
                    val msg = if (inSet) "『${created.label}』を作成してセットしたよ" else "『${created.label}』を作成したよ"
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    showScreen(4)
                }
            }
            .show()
    }

    /** The user's current challenge set, in catalog order (custom items last). */
    private fun challengeSet(): List<String> {
        val order = MigakeruLogic.CATALOG.mapIndexed { idx, item -> item.id to idx }.toMap()
        return (prefs.getStringSet("ch_set", null) ?: emptySet())
            .sortedWith(compareBy({ order[it] ?: Int.MAX_VALUE }, { it }))
    }

    /** Set history: the date a set took effect -> its challenge ids. */
    private fun challengeHistory(): Map<LocalDate, List<String>> =
        (prefs.getStringSet("ch_history", emptySet()) ?: emptySet()).mapNotNull { entry ->
            val datePart = entry.substringBefore(":", "")
            if (datePart.isEmpty()) return@mapNotNull null
            val ids = entry.substringAfter(":", "").split(",").filter { it.isNotEmpty() }
            runCatching { LocalDate.parse(datePart, dateFmt) to ids }.getOrNull()
        }.toMap()

    /** User-configured schedule overrides (id -> ChallengeSchedule). */
    private fun challengeSchedules(): Map<String, MigakeruLogic.ChallengeSchedule> =
        (prefs.getStringSet("ch_schedules", emptySet()) ?: emptySet()).mapNotNull { entry ->
            val id = entry.substringBefore("=", "")
            val raw = entry.substringAfter("=", "")
            if (id.isEmpty()) return@mapNotNull null
            MigakeruLogic.parseSchedule(raw)?.let { id to it }
        }.toMap()

    private fun saveChallengeSchedule(id: String, schedule: MigakeruLogic.ChallengeSchedule, commit: Boolean = false) {
        val updated = challengeSchedules().toMutableMap()
        if (schedule == MigakeruLogic.scheduleOf(id)) updated.remove(id) else updated[id] = schedule
        val date = today()
        val previous = scoring.on(date)
        val checks = if (commit) {
            val first = previous.firstChecks[id]?.takeIf { MigakeruLogic.scheduleOf(id, previous.schedules) == schedule }
                ?: ScoringPolicy.firstCheck(date, schedule)
            previous.firstChecks + (id to first)
        } else previous.firstChecks - id
        val editor = prefs.edit()
        if (commit) editor.remove("show_scoring_notice")
        scoring.write(editor, date, ScoringPolicy(updated, checks))
        editor.putStringSet(
            "ch_schedules",
            updated.map { "${it.key}=${MigakeruLogic.serializeSchedule(it.value)}" }.toSet(),
        ).apply()
    }

    private fun showScheduleDialog(item: Item) {
        val date = today()
        val policy = scoring.on(date)
        val current = MigakeruLogic.scheduleOf(item.id, challengeSchedules())
        val presets = MigakeruLogic.SCHEDULE_PRESETS
        val labels = presets.map { it.first }.toTypedArray()
        val checked = presets.indexOfFirst { it.second == current }
        val builder = AlertDialog.Builder(this)
            .setTitle("頻度を選ぶ｜" + item.label)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                dialog.dismiss()
                val (label, schedule) = presets[which]
                val first = policy.firstChecks[item.id]?.takeIf { current == schedule }
                    ?: ScoringPolicy.firstCheck(date, schedule)
                val timing = if (first < date) "継続中（初回判定 $first）" else "初回判定　$first"
                val rule = if (schedule is MigakeruLogic.ChallengeSchedule.Weekly)
                    "月曜から日曜までに目標に届かなければ、週に1回 −1 pt。" else "予定日に未完了なら1日 −1 pt。休養日は対象外。"
                fun save(commit: Boolean) {
                    if (!isCurrentDate(date) || item.id !in challengeSet()) return
                    saveChallengeSchedule(item.id, schedule, commit)
                    showScreen(currentTab)
                }
                AlertDialog.Builder(this)
                    .setTitle(item.label + "・" + label)
                    .setMessage("お試しは今日から加点のみ。継続をやめても過去の精算は変わりません。\n\n減点あり　$timing\n$rule アプリを開かなかった日も対象です。頻度からいつでもお試しに戻せます。")
                    .setPositiveButton("継続する（減点あり）") { _, _ -> save(true) }
                    .setNeutralButton("お試し（加点のみ）") { _, _ -> save(false) }
                    .setNegativeButton("キャンセル", null).show()
            }
            .setNegativeButton("閉じる", null)
        if (MigakeruLogic.isCustomId(item.id)) {
            builder.setNeutralButton("この習慣を削除") { _, _ -> confirmDeleteCustom(item) }
        }
        builder.show()
    }

    private fun saveChallengeSet(ids: List<String>) {
        val today = today()
        val history = challengeHistory() + (today to ids)
        val checkNow = ids.any { it !in challengeSet() && it in HealthConnectSource.autoChallengeIds }
        val editor = prefs.edit()
            .putStringSet("ch_set", ids.toSet())
            .putStringSet(
                "ch_history",
                history.map { "${it.key.format(dateFmt)}:${it.value.joinToString(",")}" }.toSet(),
            )
        val previous = scoring.on(today)
        val checks = previous.firstChecks.filterKeys { it in ids }
        if (checks != previous.firstChecks) scoring.write(editor, today, previous.copy(firstChecks = checks))
        // Filling the last free slot ends the unlock celebration.
        if (MigakeruLogic.usedSlots(ids) >= slotCount()) editor.putBoolean("ch_unlock_pending", false)
        editor.apply()
        if (checkNow && hcLinked()) {
            healthSync?.cancel()
            refreshProgress(today)
        }
    }

    /** The challenge set that was in effect on [date] (empty before v0.7.0). */
    private fun setForDate(date: LocalDate): List<String> =
        challengeHistory().filterKeys { !it.isAfter(date) }.maxByOrNull { it.key }?.value
            ?: emptyList()

    private fun slotCount(): Int = prefs.getInt("ch_slots", MigakeruLogic.INITIAL_SLOTS)
    private fun unlockStreak(): Int = prefs.getInt("ch_streak", 0)
    private fun scoreTotal(): Int = prefs.getInt("score_total", 0)

    /**
     * One-time v0.7.0 setup. Upgraders keep the 3 items the old system
     * served today as their first set (continuity, no cold start);
     * brand-new users (ch_fresh, set by onboarding) start empty and pick
     * their own 3 in the catalog. Settlement starts from the install
     * day — past days are never judged by rules that did not exist.
     */
    private fun initChallengeSystem(today: LocalDate) {
        if (prefs.getBoolean("ch_init", false)) return
        val editor = prefs.edit().putBoolean("ch_init", true)
        if (!prefs.contains("ch_set") && !prefs.getBoolean("ch_fresh", false)) {
            val defaults = legacyTodayPicks(today).map { it.id }
            editor.putStringSet("ch_set", defaults.toSet())
            editor.putStringSet(
                "ch_history",
                setOf("${today.format(dateFmt)}:${defaults.joinToString(",")}"),
            )
        }
        if (!prefs.contains("score_settled_until")) {
            editor.putString("score_settled_until", today.minusDays(1).format(dateFmt))
        }
        editor.apply()
    }

    /**
     * Settle every unsettled day up to yesterday (user's rule): per set
     * challenge, done = +its points, missed = −1 flat. All-done days feed
     * the slot-unlock streak. Idempotent — settled_until only moves on.
     */
    private fun settledUntil(): LocalDate? =
        prefs.getString("score_settled_until", null)?.let { runCatching { LocalDate.parse(it, dateFmt) }.getOrNull() }

    private fun settlePastDays(through: LocalDate): Boolean {
        var cursor = settledUntil() ?: return false
        if (!cursor.isBefore(through)) return false
        var score = scoreTotal()
        var state = MigakeruLogic.UnlockState(
            slotCount(), unlockStreak(), prefs.getBoolean("ch_unlock_pending", false),
        )
        val allDone = doneSet()
        val customs = historicalChallenges()
        var day = cursor.plusDays(1)
        var guard = 0
        while (!day.isAfter(through) && guard < MAX_SETTLEMENT_DAYS) {
            val set = setForDate(day)
            val doneIds = completionsOn(day)
            val policy = scoring.on(day)
            score += MigakeruLogic.dayEarned(set, doneIds, skyBonusFor(day), customs) -
                policy.misses(set, doneIds, day, allDone)
            val outcome = MigakeruLogic.evaluateSettledDay(set, doneIds, day, allDone, policy.schedules)
            state = MigakeruLogic.applySettledDay(state, outcome)
            cursor = day
            day = day.plusDays(1)
            guard++
        }
        prefs.edit()
            .putInt("score_total", score)
            .putInt("ch_slots", state.slots)
            .putInt("ch_streak", state.streak)
            .putBoolean("ch_unlock_pending", state.pendingUnlock)
            .putString("score_settled_until", cursor.format(dateFmt))
            .apply()
        return true
    }

    /** Older builds booked a completed bonus twice if it was also in the set. */
    private fun repairDuplicateBonusPoints() {
        if (prefs.getBoolean("score_unique_bonus", false)) return
        val through = settledUntil() ?: return
        val excess = skyBonusSet().sumOf { entry ->
            val date = runCatching { LocalDate.parse(entry.substringAfterLast('@'), dateFmt) }.getOrNull()
            val id = entry.substringBeforeLast('@')
            if (date != null && !date.isAfter(through) && id in setForDate(date) && isDone(id, date)) {
                MigakeruLogic.pointsOf(id)
            } else 0
        }
        prefs.edit().putBoolean("score_unique_bonus", true).putInt("score_total", scoreTotal() - excess).apply()
    }

    // ---------- v0.13.0: 今日の空 ----------

    private fun skyPermissionGranted(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Sky bonuses ever added, as "id@yyyy-MM-dd" entries. */
    private fun skyBonusSet(): MutableSet<String> =
        prefs.getStringSet("sky_bonus", emptySet())?.toMutableSet() ?: mutableSetOf()

    private fun skyBonusFor(date: LocalDate): String? =
        skyBonusSet().firstOrNull { it.endsWith("@${date.format(dateFmt)}") }
            ?.substringBeforeLast('@')

    private fun addSkyBonus(id: String, date: LocalDate) {
        if (skyBonusFor(date) != null || id in challengeSet()) return
        val set = skyBonusSet()
        set.add("$id@${date.format(dateFmt)}")
        prefs.edit().putStringSet("sky_bonus", set).apply()
    }

    private var skyJob: Job? = null
    private var skyError: String? = null

    // v0.16.0: on-device AI for the buddy's line. The engine is lazy
    // and every failure inside it falls back to the rule-based line;
    // the today screen never waits on it.
    private val aiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val aiEngine by lazy { BuddyAiEngine(AiClients.factory(), prefs) }
    private var buddyAiJob: Job? = null
    private val buddyAiAttempted = mutableSetOf<String>()
    // Diagnostics card state (profile screen).
    private var aiBusy = false
    private var aiDiagMessage: String? = null
    private var aiDiagDetail: String? = null

    private fun skyEnabled(): Boolean = prefs.getBoolean("sky_enabled", false)

    private fun enableSky() {
        AlertDialog.Builder(this)
            .setTitle("今日の空を使いますか？")
            .setMessage("天気を見るために、おおまかな場所と時間帯を Open-Meteo に送ります。健康の記録やメモは送りません。\n止める場所は、鏡のプロフィールです。")
            .setNegativeButton("やめる", null)
            .setPositiveButton("天気を使う") { _, _ ->
                if (skyPermissionGranted()) {
                    turnOnSky()
                } else {
                    requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION), REQ_SKY)
                }
            }
            .show()
    }

    private fun turnOnSky() {
        prefs.edit().putBoolean("sky_enabled", true).remove("sky_invite_off").apply()
        maybeFetchSky()
        showScreen(currentTab)
    }

    private fun turnOffSky() {
        skyJob?.cancel()
        skyError = null
        prefs.edit()
            .putBoolean("sky_enabled", false)
            .putBoolean("sky_invite_off", true)
            .remove(SkyWeather.CACHE_KEY)
            .remove(SkyWeather.CACHE_AT_KEY)
            .remove(SkyWeather.CACHE_ZONE_KEY)
            .apply()
    }

    private fun maybeFetchSky() {
        if (!skyEnabled() || !skyPermissionGranted() || skyJob?.isActive == true) return
        val today = today()
        val zone = ZoneId.systemDefault()
        if (SkyWeather.isFresh(prefs, today)) return
        skyError = null
        skyJob = hcScope.launch {
            val location = weatherLocation()
            if (!skyEnabled() || !skyPermissionGranted() || today() != today || ZoneId.systemDefault() != zone) {
                return@launch
            }
            if (location == null) {
                skyError = "現在地を取得できません。位置情報を確認して、もう一度試せます。"
            } else {
                val forecast = withContext(Dispatchers.IO) {
                    SkyWeather.fetch(location.latitude, location.longitude, today, zone)
                }
                if (!skyEnabled() || !skyPermissionGranted() || today() != today || ZoneId.systemDefault() != zone) {
                    return@launch
                }
                if (forecast != null) SkyWeather.writeCache(prefs, today, forecast, zone)
                else skyError = "予報を取得できません。通信状態を確認して、もう一度試せます。"
            }
            if (mainShown && currentTab == 0) showScreen(0)
        }
    }

    private suspend fun weatherLocation(): Location? {
        if (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
        val manager = getSystemService(LocationManager::class.java) ?: return null
        return try {
            val providers = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
            val now = SystemClock.elapsedRealtimeNanos()
            val latest = providers.mapNotNull { provider ->
                try {
                    manager.getLastKnownLocation(provider)
                } catch (_: SecurityException) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                }
            }.filter { now - it.elapsedRealtimeNanos in 0L..7_200_000_000_000L }
                .maxByOrNull { it.elapsedRealtimeNanos }
            if (latest != null) return latest

            val provider = providers.firstOrNull { manager.isProviderEnabled(it) } ?: return null
            withTimeoutOrNull(5_000) {
                suspendCancellableCoroutine { continuation ->
                    val signal = CancellationSignal()
                    continuation.invokeOnCancellation { signal.cancel() }
                    LocationManagerCompat.getCurrentLocation(
                        manager, provider, signal, ContextCompat.getMainExecutor(this@MainActivity),
                    ) { continuation.resume(it) }
                }
            }
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    internal fun enableReminder(hour: Int = ReminderScheduler.hour(prefs), minute: Int = ReminderScheduler.minute(prefs)) {
        prefs.edit()
            .putBoolean(ReminderScheduler.PREF_ENABLED, true)
            .putInt(ReminderScheduler.PREF_HOUR, hour.coerceIn(0, 23))
            .putInt(ReminderScheduler.PREF_MINUTE, minute.coerceIn(0, 59))
            .apply()
        ReminderScheduler.ensureChannel(this)
        ReminderScheduler.schedule(this, hour, minute, now())
        Toast.makeText(this, "毎日 ${ReminderScheduler.formatTime(hour, minute)} にお知らせするよ", Toast.LENGTH_SHORT).show()
        if (mainShown) showScreen(currentTab)
    }

    private fun requestReminderOrEnable() {
        if (ReminderScheduler.hasNotificationPermission(this)) {
            enableReminder()
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_REMINDER)
        } else {
            enableReminder()
        }
    }

    internal fun disableReminder() {
        prefs.edit().putBoolean(ReminderScheduler.PREF_ENABLED, false).apply()
        ReminderScheduler.cancel(this)
        Toast.makeText(this, "リマインダーをオフにしたよ", Toast.LENGTH_SHORT).show()
        if (mainShown) showScreen(currentTab)
    }

    private fun showReminderTimePicker() {
        val h = ReminderScheduler.hour(prefs)
        val m = ReminderScheduler.minute(prefs)
        TimePickerDialog(this, { _, pickedHour, pickedMinute ->
            enableReminder(pickedHour, pickedMinute)
        }, h, m, true).show()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQ_SKY -> {
                if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                    turnOnSky()
                } else {
                    Toast.makeText(this, "位置情報の許可がないので、天気はお休み", Toast.LENGTH_SHORT).show()
                }
            }
            REQ_REMINDER -> {
                if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                    enableReminder()
                } else {
                    Toast.makeText(this, "通知の許可がないので、リマインダーはお休み", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /** v0.7.0: the old auto-picks survive only as an upgrader's first set. */
    private fun legacyTodayPicks(date: LocalDate): List<Item> {
        val saved = prefs.getString("pick_${date.format(dateFmt)}", null)
        if (saved != null) {
            val items = saved.split(",").mapNotNull { MigakeruLogic.itemById(it) }
            if (items.size == 3) return items
        }
        val focus = prefs.getString("ob_focus", null)?.takeIf { it.isNotEmpty() }
        return MigakeruLogic.pickToday(date, emptyMap(), emptySet(), focus, emptySet())
    }

    // ---------- shared UI helpers ----------

    private fun card(done: Boolean = false) = GradientDrawable().apply {
        setColor(if (done) 0xFF174453.toInt() else 0xFF292D56.toInt())
        cornerRadius = dp(14).toFloat()
        setStroke(dp(1), if (done) mint else 0xFF474E80.toInt())
    }

    /** Input surface, dark glass (canonical input face 22% -> 18%); focus edge is set by the caller. */
    private fun inputSurface(focused: Boolean): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(Color.argb(56, 255, 255, 255), Color.argb(46, 255, 255, 255)),
    ).apply {
        cornerRadius = dp(13).toFloat()
        if (focused) setStroke(dp(2), orange) else setStroke(dp(1), Color.argb(90, 255, 255, 255))
    }

    /** Press state: dip alpha while touched (quality.md state completeness). */
    private fun pressable(v: View) {
        v.setOnTouchListener { view, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> view.alpha = 0.82f
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.alpha = 1f
            }
            false
        }
    }

    private fun primaryButton(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        textSize = 15f
        setTextColor(navy)
        typeface = Typeface.DEFAULT_BOLD
        background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(orangeHi, orangeLo),
        ).apply { cornerRadius = dp(13).toFloat() }
        pressable(this)
        setOnClickListener { onClick() }
    }

    private fun ghostButton(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        textSize = 15f
        setTextColor(white)
        background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.argb(20, 255, 255, 255), Color.argb(14, 255, 255, 255)),
        ).apply {
            cornerRadius = dp(13).toFloat()
            setStroke(dp(1), Color.argb(110, 255, 255, 255))
        }
        pressable(this)
        setOnClickListener { onClick() }
    }

    /** Small mint-tinted button for use ON a glass card (the 戻す action). */
    private fun lightButton(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        textSize = 15f
        setTextColor(goldText)
        background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.argb(46, 0x83, 0xC7, 0xED), Color.argb(34, 0x83, 0xC7, 0xED)),
        ).apply {
            cornerRadius = dp(13).toFloat()
            setStroke(dp(1), Color.argb(120, 0x83, 0xC7, 0xED))
        }
        pressable(this)
        setOnClickListener { onClick() }
    }

    /**
     * [sentence] marks running Japanese text (explanations, greetings,
     * taglines) as opposed to a name or title; see [wrapByPhrase].
     */
    private fun label(
        text: String, size: Float, color: Int, bold: Boolean = false, sentence: Boolean = false,
        balance: Boolean = false,
    ) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setLineSpacing(dp(3).toFloat(), 1f)
        when {
            sentence -> wrapByPhrase()
            balance -> {
                breakStrategy = if (Build.VERSION.SDK_INT >= 29) {
                    android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED
                } else {
                    @Suppress("WrongConstant")
                    android.text.Layout.BREAK_STRATEGY_BALANCED
                }
            }
        }
    }

    /**
     * Line breaking for Japanese sentences, so no text breaks mid-phrase
     * ("午後|も…") or leaves a one-character tail ("置けるよ|。"). Balanced
     * breaks even out the lines; the phrase dictionary (API 33+) only
     * applies to Japanese text, whatever the device locale is, so the text
     * is tagged as Japanese. Only for sentences: on a name such as
     * "たんぱく質を1品足す" the dictionary does not know the word and would
     * split it ("たんぱく|質を…"), so titles keep the default breaking.
     */
    private fun TextView.wrapByPhrase() {
        // The same value in both classes; API 29+ names it in LineBreaker.
        breakStrategy = if (android.os.Build.VERSION.SDK_INT >= 29) {
            android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED
        } else {
            @Suppress("WrongConstant")
            android.text.Layout.BREAK_STRATEGY_BALANCED
        }
        textLocale = java.util.Locale.JAPANESE
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            lineBreakWordStyle = android.graphics.text.LineBreakConfig.LINE_BREAK_WORD_STYLE_PHRASE
        }
    }

    private fun pillarChip(pillar: String) = TextView(this).apply {
        text = "${Drum.forPillar(pillar).symbol} $pillar"
        textSize = 13f
        val color = Drum.forPillar(pillar).tint
        setTextColor(color or Color.BLACK)
        typeface = Typeface.DEFAULT_BOLD
        background = GradientDrawable().apply {
            setColor(0x18000000 or color)
            cornerRadius = dp(6).toFloat()
        }
        setPadding(dp(8), dp(4), dp(8), dp(4))
    }

    /**
     * v0.8.0: screen headings get an icon medallion, so every screen
     * opens with a bit of colour and shape instead of bare text.
     */
    private fun headingWithIcon(text: String, iconId: String, rgb: Int, size: Float = 26f): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val icon = when (iconId) {
            "ui_switch" -> ShopDetail(this, ShopDetail.Kind.SWITCH, ReminderScheduler.isEnabled(prefs))
            "journal" -> ShopDetail(this, ShopDetail.Kind.MAGAZINES)
            "ui_locker" -> ShopDetail(this, ShopDetail.Kind.LOCKERS)
            "ui_dispenser" -> ShopDetail(this, ShopDetail.Kind.VENDING)
            else -> ChallengeIconView(this, iconId, rgb)
        }
        val detail = icon is ShopDetail
        row.addView(icon, LinearLayout.LayoutParams(dp(if (detail) 48 else 34), dp(if (detail) 40 else 34)))
        val t = label(text, size, white, bold = true)
        t.setPadding(dp(10), 0, 0, 0)
        row.addView(t)
        return row
    }

    private fun scrollPage(build: (LinearLayout) -> Unit): ScrollView {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(24))
        }
        build(page)
        val tab = currentTab
        return ScrollView(this).apply {
            addView(page)
            setOnScrollChangeListener { _, _, y, _, _ -> this@MainActivity.scrollY[tab] = y }
            post { scrollTo(0, this@MainActivity.scrollY[tab] ?: 0) }
        }
    }

    private fun showScreen(index: Int) {
        currentTab = index
        updateBackCallback()
        tabButtons.forEachIndexed { i, b ->
            // Sub-screens belong to a tab visually: catalog (4) and
            // guide (5) under 今日， profile (6) under 鏡.
            val ownerTab = ownerTabOf(index)
            val selected = i == ownerTab
            b.isSelected = selected
            b.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            // Mint marks the active tab.
            b.setTextColor(if (selected) navy else Color.rgb(0xBD, 0xBD, 0xC6))
            b.background = if (selected) GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(mintHi, mint),
            ).apply { cornerRadius = dp(13).toFloat() } else GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                cornerRadius = dp(13).toFloat()
            }
        }
        shop = null
        roofSky = null
        content.removeAllViews()
        content.addView(
            when (index) {
                0 -> todayScreen()
                1 -> mirrorScreen()
                4 -> catalogScreen()
                5 -> guideScreen()
                6 -> profileScreen()
                7 -> drumScreen()
                else -> todayScreen()
            },
            FrameLayout.LayoutParams(-1, -1),
        )
    }

    private fun fullLp(margin: Int): LinearLayout.LayoutParams {
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(margin)
        return lp
    }

    // ---------- オンボーディング (design v0.5 §5.5, mobile_onboarding skill) ----------
    // Hook, focus, scoring, first completion, then challenge selection.

    private companion object {
        // Screen numbers: 0 今日 / 1 鏡 are the tabs; 4 catalog, 5 guide
        // and 6 profile are sub-screens. SCREEN_PARENT is the single
        // source of truth for both the back destination and which tab a
        // sub-screen visually belongs to.
        val SCREEN_PARENT = mapOf(4 to 0, 5 to 4, 6 to 1, 7 to 0)
        val VALID_SCREENS = setOf(0, 1) + SCREEN_PARENT.keys

        // Back destinations: the sub-screens' parents, plus 鏡 → 今日 (the
        // second tab returns to the first; 今日 itself leaves the app).
        val BACK_TARGET = SCREEN_PARENT + (1 to 0)

        fun ownerTabOf(screen: Int): Int =
            generateSequence(screen) { SCREEN_PARENT[it] }.last()

        const val OB_TOTAL = 5
        const val OB_TRIAL = 3
        const val REQ_HC_PERMISSIONS = 4110
        /** v0.13.0: request code for the coarse-location (sky) permission. */
        const val REQ_SKY = 7013
        const val REQ_REMINDER = 7014
        private const val MAX_SETTLEMENT_DAYS = 400
    }

    private fun showOnboarding() {
        val root = FrameLayout(this)
        root.addView(backgroundLayer(), FrameLayout.LayoutParams(-1, -1))
        // v0.4.2: same FrameLayout layering as showMain (no weight child) —
        // the onboarding container was the one measured 0 high on-device.
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(12), dp(12), 0)
            applyTopInset(this, 12, 0, sidesDp = 12)
        }
        fun topBtn(text: String) = Button(this).apply {
            this.text = text
            textSize = 13f
            setTextColor(paleBlue)
            background = GradientDrawable().apply { setColor(Color.TRANSPARENT) }
        }
        obBackBtn = topBtn("‹ もどる").apply {
            setOnClickListener { handleBack() }
        }
        top.addView(obBackBtn)
        top.addView(View(this), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        obSkipBtn = topBtn("スキップ").apply {
            setOnClickListener { finishOnboarding() }
        }
        top.addView(obSkipBtn)
        obContainer = FrameLayout(this)
        obContainer.setPadding(0, dp(60), 0, dp(56))
        applyTopInset(obContainer, 60, 56, padBottomInset = true)
        root.addView(obContainer, FrameLayout.LayoutParams(-1, -1))
        root.addView(top, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        obDots = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(20))
        }
        root.addView(obDots, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        applyBottomInset(obDots)
        setContentView(root)
        renderObPage(obPage)
        selfCheck(root, "ob")
    }

    private fun renderObPage(idx: Int) {
        cancelPendingAdvance()
        obPage = idx
        obBackBtn.visibility = if (idx == 0) View.INVISIBLE else View.VISIBLE
        obSkipBtn.visibility = if (idx == OB_TOTAL - 1) View.INVISIBLE else View.VISIBLE
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(24))
        }
        buildObPage(page, idx)
        val scroll = ScrollView(this).apply { addView(page) }
        scroll.setOnClickListener {
            // A tap during the praise pause cuts straight to the next page.
            if (pendingAdvance != null) firePendingAdvance()
        }
        obContainer.removeAllViews()
        obContainer.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        // Staggered entry: headline -> visual -> the rest.
        for (i in 0 until page.childCount) {
            if (!ValueAnimator.areAnimatorsEnabled()) break
            val child = page.getChildAt(i)
            child.alpha = 0f
            child.animate().alpha(1f).setStartDelay(i * 140L).setDuration(300).start()
        }
        renderObDots()
        updateBackCallback()
    }

    private fun renderObDots() {
        obDots.removeAllViews()
        val start = MigakeruLogic.dotWindowStart(OB_TOTAL, obPage)
        val end = minOf(start + 5, OB_TOTAL)
        for (i in start until end) {
            val isEdge = (i == start && start > 0) || (i == end - 1 && end < OB_TOTAL)
            val size = when {
                i == obPage -> 10
                isEdge -> 5
                else -> 7
            }
            val dot = View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (i == obPage) goldText else Color.argb(80, 0x83, 0xC7, 0xED))
                }
            }
            val lp = LinearLayout.LayoutParams(dp(size), dp(size))
            lp.setMargins(dp(4), 0, dp(4), 0)
            obDots.addView(dot, lp)
        }
    }

    private fun bounce(v: View) {
        if (!ValueAnimator.areAnimatorsEnabled()) return
        v.animate().scaleX(1.05f).scaleY(1.05f).setDuration(150)
            .withEndAction { v.animate().scaleX(1f).scaleY(1f).setDuration(180).start() }
            .start()
    }

    private fun haptic(v: View, success: Boolean) {
        v.performHapticFeedback(
            if (success && Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM
            else HapticFeedbackConstants.VIRTUAL_KEY,
        )
    }

    private fun praiseFrom(set: List<String>): String {
        val i = MigakeruLogic.pickPraiseIndex(lastPraise, set.size, (System.nanoTime() % 997).toInt())
        lastPraise = i
        return set[i]
    }

    private fun scheduleAdvance(next: Int, delayMs: Long = 1050) {
        cancelPendingAdvance()
        val r = Runnable {
            pendingAdvance = null
            renderObPage(next)
        }
        pendingAdvance = r
        obHandler.postDelayed(r, delayMs)
    }

    private fun cancelPendingAdvance() {
        pendingAdvance?.let { obHandler.removeCallbacks(it) }
        pendingAdvance = null
    }

    private fun firePendingAdvance() {
        val r = pendingAdvance ?: return
        obHandler.removeCallbacks(r)
        pendingAdvance = null
        r.run()
    }

    private fun finishOnboarding(quiet: Boolean = false) {
        cancelPendingAdvance()
        if (!quiet) obContainer.performHapticFeedback(
            if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM
            else HapticFeedbackConstants.VIRTUAL_KEY,
        )
        prefs.edit()
            .putBoolean("ob_done", true)
            .putInt("ob_version", 2)
            .putBoolean("intro_done", true)
            .putString("ob_focus", obFocus ?: "")
            .putBoolean("ch_fresh", true)
            // First look at the catalog is the easy shelf, not the gym.
            .putString("catalog_genre", "quick")
            .apply()
        val today = today()
        val trial = prefs.getString("ob_trial_id", null)
        val trialCounts = trial != null && trial != MigakeruLogic.OPEN_GOAL_ID &&
            prefs.getString("ob_trial_date", null) == today.toString() && isDone(trial, today)
        scoring.initialize(today, challengeSchedules(), false)
        saveChallengeSet(MigakeruLogic.initialChallengeSet(obFocus, if (trialCounts) trial else null))
        prefs.edit().remove("ob_trial_id").remove("ob_trial_date").apply()
        if (quiet) Toast.makeText(this, "今日の予定は、あとから変えられるよ", Toast.LENGTH_SHORT).show()
        showMain()
    }

    private fun choiceButton(text: String, onClick: (View) -> Unit) = Button(this).apply {
        this.text = text
        textSize = 17f
        setTextColor(ink)
        typeface = Typeface.DEFAULT_BOLD
        background = card()
        setPadding(dp(16), dp(16), dp(16), dp(16))
        setOnClickListener { v -> onClick(v) }
    }

    private fun buildObPage(page: LinearLayout, idx: Int) {
        when (idx) {
            0 -> { // フック
                page.addView(label("ミガケル　／　夜明けのランドリー", 15f, mint, bold = true))
                page.addView(label("何度でも、新しい自分を着ていこう。", 26f, ink, bold = true, sentence = true), fullLp(16))
                page.addView(LaundryView(this, LaundryView.Place.SHOP, Drum.entries.associateWith { 1 }), fullLp(24))
                page.addView(label(MigakeruLogic.DEFAULT_USER_GOAL, 17f, ink, sentence = true), fullLp(18))
                page.addView(label("店番の炎、トモシです。できたことをタップすると、洗濯機の窓に景色が浮かびます。「鏡」で屋上の服を見てみよう。", 15f, paleBlue, sentence = true), fullLp(10))
                page.addView(primaryButton("次へ") { renderObPage(1) }, fullLp(32))
            }
            1 -> { // 選択（1問だけ・3択・3つ目は逃げ道）
                page.addView(label("今いちばん気になるのは？", 26f, white, bold = true))
                page.addView(label("選んだ内容で、最初の提案が少し変わる。", 15f, paleBlue, sentence = true), fullLp(8))
                val praise = label("", 15f, white, bold = true).apply { alpha = 0f }
                var chosen = false
                fun choose(v: View, pillar: String?) {
                    if (chosen) return
                    chosen = true
                    obFocus = pillar
                    bounce(v)
                    haptic(v, true)
                    praise.text = praiseFrom(choicePraises)
                    praise.animate().alpha(1f).setDuration(200).start()
                    scheduleAdvance(2)
                }
                page.addView(choiceButton("からだを整えたい") { v -> choose(v, Item.KARADA) }, fullLp(24))
                page.addView(choiceButton("見た目を整えたい") { v -> choose(v, Item.MITAME) }, fullLp(12))
                page.addView(choiceButton("気持ちを整えたい") { v -> choose(v, Item.KOKORO) }, fullLp(12))
                page.addView(choiceButton("まだわからない") { v -> choose(v, null) }, fullLp(12))
                page.addView(praise, fullLp(24))
            }
            2 -> {
                page.addView(label("自分のペースで選ぶ。", 26f, white, bold = true, sentence = true))
                val focusNote = when (obFocus) {
                    Item.KARADA -> "からだを多めにするよ。"
                    Item.MITAME -> "見た目を多めにするよ。"
                    Item.KOKORO -> "気持ちを多めにするよ。"
                    else -> ""
                }
                page.addView(label(
                    "はじめに、やさしい習慣を2つ。目標の確認は別に記録するよ。${focusNote}合わなければ、あとから変えられる。",
                    15f, paleBlue, sentence = true,
                ), fullLp(8))
                page.addView(label(
                    "最初はお試し。できた分だけ加点され、休んでも減りません。あとから習慣ごとに減点ありの継続を選べます。", 15f, ink, sentence = true,
                ), fullLp(24))
                page.addView(primaryButton("完了を試す") { renderObPage(OB_TRIAL) }, fullLp(32))
            }
            OB_TRIAL -> {
                val today = today()
                // v0.7.0: the trial is the easiest challenge of the focus
                // pillar (no focus -> からだ） — a gentle first completion.
                val item = MigakeruLogic.trialItem(obFocus)
                page.addView(label("試しに、タップしてみて。", 26f, white, bold = true, sentence = true))
                page.addView(label("これは本物の記録になる。タップで完了を試せる。", 15f, paleBlue, sentence = true), fullLp(8))
                val praise = label("", 15f, white, bold = true).apply { alpha = 0f }
                var trialDone = isDone(item.id, today)
                // Built inline (not miniRow) so the mark can flip in place.
                val mark = TextView(this).apply {
                    text = if (trialDone) "✓" else ""
                    textSize = 15f
                    gravity = Gravity.CENTER
                    setTextColor(navy)
                    if (trialDone) typeface = Typeface.DEFAULT_BOLD
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        if (trialDone) setColor(orange) else setStroke(dp(2), Color.argb(170, 0x83, 0xC7, 0xED))
                    }
                    layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
                }
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = card(trialDone)
                    setPadding(dp(16), dp(16), dp(16), dp(16))
                    contentDescription = item.label
                }
                row.addView(mark)
                val texts = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), 0, 0, 0)
                }
                val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                chipRow.addView(pillarChip(item.pillar))
                texts.addView(chipRow)
                texts.addView(label(item.label, 17f, ink, bold = true))
                row.addView(texts)
                val next = primaryButton("次へ") { renderObPage(OB_TOTAL - 1) }.apply {
                    visibility = if (trialDone) View.VISIBLE else View.GONE
                }
                pressable(row)
                row.setOnClickListener { v ->
                    if (!isCurrentDate(today)) return@setOnClickListener
                    if (trialDone) {
                        renderObPage(OB_TOTAL - 1)
                        return@setOnClickListener
                    }
                    trialDone = true
                    setDone(item.id, today, true)
                    prefs.edit()
                        .putString("ob_trial_id", item.id)
                        .putString("ob_trial_date", today.toString())
                        .apply()
                    next.visibility = View.VISIBLE
                    mark.text = "✓"
                    mark.setTextColor(navy)
                    mark.typeface = Typeface.DEFAULT_BOLD
                    mark.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(orange)
                    }
                    row.background = card(true)
                    bounce(v)
                    haptic(v, true)
                    praise.text = praiseFrom(trialPraises)
                    praise.animate().alpha(1f).setDuration(200).start()
                }
                page.addView(row, fullLp(24))
                page.addView(praise, fullLp(16))
                page.addView(next, fullLp(16))
                page.addView(ghostButton("あとで試す") { finishOnboarding(quiet = true) }, fullLp(24))
            }
            else -> { // 接続
                page.addView(label("今日の予定を、用意したよ。", 26f, white, bold = true, sentence = true))
                page.addView(
                    label(
                        if (prefs.getString("ob_trial_date", null) == today().toString())
                            "試したものも、今日の分に入る。合わなければ、あとから変えられる。"
                        else "合わなければ、あとから変えられる。",
                        15f, paleBlue, sentence = true,
                    ),
                    fullLp(8),
                )
                // v0.8.0: a sparkle to start on.
                val sparkLp = LinearLayout.LayoutParams(dp(64), dp(64))
                sparkLp.gravity = Gravity.CENTER_HORIZONTAL
                sparkLp.topMargin = dp(24)
                page.addView(ChallengeIconView(this, "ui_sparkle", 0xFFD379), sparkLp)
                page.addView(primaryButton("今日をはじめる") { finishOnboarding() }, fullLp(32))
            }
        }
    }

    // ---------- 今日 ----------

    private fun drumScreen() = scrollPage { page ->
        val counts = Drum.counts(completionsOn(today()), historicalChallenges())
        val kind = selectedDrum
        page.addView(ghostButton("‹ 今日にもどる") { showScreen(0) })
        page.addView(LaundryView(this, LaundryView.Place.SEA, counts, kind), fullLp(12))
        page.addView(label(kind.sea, 26f, ink, bold = true), fullLp(10))
        val n = counts.getOrDefault(kind, 0)
        val line = if (n == 0) "今日はここで、ひと息つこう。" else when (kind) {
            Drum.SUN -> "夕日が波を染めてるよ。"
            Drum.STAR -> "水面がきらきらしてるね。"
            Drum.MOON -> "今夜は、波の音がよく聞こえるね。"
        }
        page.addView(label("${kind.pillar}　今日 ${n}件　／　$line", 15f, paleBlue, sentence = true), fullLp(6))
        val choices = LinearLayout(this).apply {
            orientation = if (resources.configuration.fontScale >= 1.4f) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        }
        for (option in Drum.entries) {
            val button = ghostButton(option.pillar) {
                selectedDrum = option
                showScreen(7)
            }
            button.isSelected = option == kind
            if (button.isSelected) {
                button.setTextColor(navy)
                button.background = GradientDrawable().apply {
                    setColor(option.tint or Color.BLACK)
                    cornerRadius = dp(13).toFloat()
                }
            }
            val lp = if (choices.orientation == LinearLayout.HORIZONTAL) {
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            } else fullLp(4)
            lp.setMargins(dp(2), dp(2), dp(2), dp(2))
            choices.addView(button, lp)
        }
        page.addView(choices, fullLp(16))
        page.addView(primaryButton("屋上で今日の記録を見る") {
            roofDaysAgo = 0
            scrollY[1] = 0
            showScreen(1)
        }, fullLp(16))
    }

    private fun roofPanel(today: LocalDate): View {
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val controls = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val title = label("", 15f, ink, bold = true).apply { gravity = Gravity.CENTER }
        val summary = label("", 13f, subOnGlass, sentence = true)
        val garments = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        summary.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        val art = object : FrameLayout(this) {
            override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
                super.onLayout(changed, left, top, right, bottom)
                val scale = height / 156f
                for (i in 1 until childCount) {
                    val target = getChildAt(i)
                    val kind = target.tag as Drum
                    val x = width / 2 + (kind.ordinal - 1) * 93 * scale
                    target.layout((x - 44 * scale).toInt(), (20 * scale).toInt(),
                        (x + 44 * scale).toInt(), (120 * scale).toInt())
                }
            }
        }
        val prev = ghostButton("‹") { }
        val next = ghostButton("›") { }
        prev.contentDescription = "屋上の前の日"
        next.contentDescription = "屋上の次の日"
        fun render() {
            art.removeAllViews()
            val date = today.minusDays(roofDaysAgo.toLong())
            val ids = completionsOn(date)
            val archive = historicalChallenges()
            val counts = Drum.counts(ids, archive)
            title.text = "屋上　${date.monthValue}月${date.dayOfMonth}日"
            summary.text = if (counts.isEmpty()) "この日の服はまだありません" else
                Drum.entries.filter { it in counts }.joinToString("　") { "${it.pillar} ${counts[it]}件" }
            garments.removeAllViews()
            val byPillar = MigakeruLogic.ownIds(ids).mapNotNull { MigakeruLogic.itemById(it, archive) }
                .groupBy { Drum.forPillar(it.pillar) }
            for (kind in Drum.entries) {
                val items = byPillar[kind] ?: continue
                val line = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = card()
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                }
                line.addView(label("${kind.symbol} ${kind.pillar}　1着 ・ 刺繍 ${items.size}つ", 13f, kind.tint or Color.BLACK, bold = true))
                for (item in items.sortedBy { it.id }) line.addView(label(item.label, 15f, ink), fullLp(3))
                garments.addView(line, fullLp(6))
                val names = items.sortedBy { it.id }.joinToString("\n") { it.label }
                val button = Button(this).apply {
                    contentDescription = "${kind.pillar}の服、刺繍${items.size}つ。行動を見る"
                    setBackgroundResource(android.R.drawable.list_selector_background)
                    setOnClickListener {
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle("${title.text}　${kind.symbol} ${kind.pillar}")
                            .setMessage("1着に${items.size}つの刺繍\n\n$names")
                            .setPositiveButton("閉じる", null).show()
                    }
                }
                button.tag = kind
                art.addView(button, FrameLayout.LayoutParams(0, 0))
            }
            if (MigakeruLogic.OPEN_GOAL_ID in ids) {
                garments.addView(label("目標の確認は服とは別の記録です", 13f, paleBlue), fullLp(6))
            }
            if (date <= (settledUntil() ?: today.minusDays(1))) {
                val policy = scoring.on(date)
                if (!policy.legacy) {
                    val set = setForDate(date)
                    val plus = MigakeruLogic.dayEarned(set, ids, skyBonusFor(date), archive)
                    val minus = policy.misses(set, ids, date, doneSet())
                    garments.addView(label("この日の精算　獲得 +$plus pt　未達 −$minus pt", 13f, subOnGlass), fullLp(6))
                }
            }
            roofSky = if (roofDaysAgo == 0) laundrySky() else null
            val scene = LaundryView(this, LaundryView.Place.ROOF, counts, sky = roofSky ?: LaundrySky())
            art.addView(scene, 0, FrameLayout.LayoutParams(-1, -2))
            prev.isEnabled = roofDaysAgo < 6
            next.isEnabled = roofDaysAgo > 0
            for (b in listOf(prev, next)) b.alpha = if (b.isEnabled) 1f else 0.35f
        }
        prev.setOnClickListener { if (roofDaysAgo < 6) { roofDaysAgo++; render() } }
        next.setOnClickListener { if (roofDaysAgo > 0) { roofDaysAgo--; render() } }
        controls.addView(prev, LinearLayout.LayoutParams(dp(52), dp(48)))
        controls.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        controls.addView(next, LinearLayout.LayoutParams(dp(52), dp(48)))
        panel.addView(label("直近7日間の服 ・ 週の集計とは別にめくれます", 13f, subOnGlass, sentence = true))
        panel.addView(art, fullLp(6))
        panel.addView(controls, fullLp(6))
        panel.addView(summary, fullLp(4))
        panel.addView(garments)
        render()
        return panel
    }

    private fun todayScreen(): ScrollView {
        val today = today()
        // v0.7.0: the day is no longer served — it is the user's own set.
        val setIds = challengeSet()
        val customs = customChallenges()
        val items = setIds.mapNotNull { MigakeruLogic.itemById(it, customs) }
        val allDone = doneSet()
        val schedules = challengeSchedules()
        val ownSetIds = MigakeruLogic.ownIds(setIds)
        // Rest days depend on weekdays and prior days only. Changes to schedules
        // and the date still rebuild the page through showScreen.
        val activeOwnIds = ownSetIds.filter { !MigakeruLogic.isRestDay(it, today, allDone, schedules) }
        val lastActive = lastActiveBefore(today) ?: allDone.asSequence()
            .filter { it.startsWith("${MigakeruLogic.OPEN_GOAL_ID}@") }
            .mapNotNull { runCatching { LocalDate.parse(it.substringAfterLast('@')) }.getOrNull() }
            .filter { it < today }.maxOrNull()
        val bonusId = skyBonusFor(today)
        val history = historicalChallenges()
        return scrollPage { page ->
            val scene = laundrySky()
            val checks = scoring.on(today).firstChecks
            // At a large font scale the points column would leave the line
            // only ~8 characters, forcing mid-phrase breaks, so the points
            // drop below the line instead of sitting beside it.
            val largeText = resources.configuration.fontScale >= 1.3f
            val compact = resources.configuration.screenHeightDp < 620 ||
                (largeText && resources.configuration.screenHeightDp < 800)
            val topBar = LinearLayout(this).apply {
                orientation = if (largeText) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                gravity = if (largeText) Gravity.NO_GRAVITY else Gravity.CENTER_VERTICAL
                background = card()
                setPadding(dp(10), dp(8), dp(14), dp(8))
            }
            val buddyRow = if (largeText) {
                LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }.also { topBar.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
            } else topBar
            val face = FlameFaceView(this).apply { hour = scene.hour }
            buddyRow.addView(face, LinearLayout.LayoutParams(dp(40), dp(40)))
            // label() already breaks at phrases and balances the lines.
            val buddyText = label("", 15f, ink, bold = true, sentence = true)
            // CJK fonts already carry generous line height; a fixed small
            // extra (not a multiplier) keeps a 1.6x font from ballooning.
            buddyText.setLineSpacing(dp(2).toFloat(), 1f)
            buddyText.setPadding(dp(10), 0, dp(8), 0)
            buddyRow.addView(buddyText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val todayPtsText = label("", 13f, goldText, bold = true)
            todayPtsText.gravity = Gravity.END
            if (largeText) todayPtsText.setPadding(dp(10), 0, 0, 0)
            topBar.addView(todayPtsText, LinearLayout.LayoutParams(if (largeText) -1 else -2, -2))
            val storefront = LaundryShop(this, emptyMap(), scene) { drum ->
                selectedDrum = drum
                showScreen(7)
            }
            shop = storefront
            if (!compact) {
                page.addView(storefront, fullLp(0))
                page.addView(topBar, fullLp(6))
            }

            // The heading stays alone on its line (the title may wrap at a
            // large font scale); the date and the progress share a quiet
            // second line, so nothing is clipped however big the text is.
            val headingRow = headingWithIcon("マイチャレンジ", "ui_target", 0xFF9979, if (compact) 18f else 24f)
            (headingRow.getChildAt(1) as TextView).layoutParams =
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            val separateButton = largeText || resources.configuration.screenWidthDp < 380
            if (!separateButton && !compact) headingRow.addView(lightButton("窓をのぞく") { showScreen(7) })
            page.addView(headingRow, fullLp(6))
            if (separateButton && !compact) page.addView(lightButton("窓をのぞく") { showScreen(7) })

            val dow = "月火水木金土日"[today.dayOfWeek.value - 1]
            val subRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                // Align under the title (icon 34dp + its 10dp gap).
                setPadding(dp(44), 0, 0, 0)
            }
            val dateText = label("${today.monthValue}月${today.dayOfMonth}日（$dow）", 13f, paleBlue)
            if (largeText || resources.configuration.screenWidthDp < 360) {
                subRow.orientation = LinearLayout.VERTICAL
                subRow.setPadding(0, 0, 0, 0)
                subRow.addView(dateText)
            } else subRow.addView(dateText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val progress = label("", 14f, goldText, bold = true)
            progress.setPadding(dp(10), 0, 0, 0)
            if (items.isNotEmpty()) subRow.addView(progress)
            page.addView(subRow, fullLp(0))

            if (items.isEmpty()) {
                page.addView(
                    label("今日の分は、まだない。下のボタンから、${slotCount()}つまで選べる。", 15f, paleBlue, sentence = true),
                    fullLp(16),
                )
            }

            // K4: minimal first-run intro (one card, dismissed once, no wizard).
            if (!prefs.getBoolean("intro_done", false)) {
                val intro = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = card()
                    setPadding(dp(16), dp(16), dp(16), dp(16))
                }
                intro.addView(label("はじめに", 17f, ink, bold = true))
                for (line in listOf(
                    "今日やることを、自分で選ぶ",
                    "できた分だけポイント。むずかしいものほど高い",
                    "全部できた日が続くと、もう1つ選べるようになる",
                )) {
                    val lineRow = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dp(3), 0, dp(3))
                    }
                    lineRow.addView(
                        ChallengeIconView(this, "ui_sparkle", 0xFFD379),
                        LinearLayout.LayoutParams(dp(18), dp(18)),
                    )
                    val lt = label(line, 15f, subOnGlass)
                    lt.setPadding(dp(8), 0, 0, 0)
                    lineRow.addView(lt)
                    intro.addView(lineRow)
                }
                intro.addView(primaryButton("はじめる") {
                    prefs.edit().putBoolean("intro_done", true).apply()
                    showScreen(0)
                }, fullLp(12))
                page.addView(intro, fullLp(16))
            }

            val banner = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = card(done = true)
                (background as GradientDrawable).setStroke(dp(2), mint)
                setPadding(dp(16), dp(14), dp(16), dp(14))
            }
            banner.addView(
                ChallengeIconView(this, "ui_sparkle", 0xFFD54F),
                LinearLayout.LayoutParams(dp(36), dp(36)),
            )
            val bannerTexts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, 0, 0)
            }
            bannerTexts.addView(label("今日のマイチャレンジ全完了！", 15f, goldText, bold = true))
            bannerTexts.addView(label("屋上で今日の服を見る　›", 15f, mint, bold = true))
            pressable(banner)
            banner.setOnClickListener {
                roofDaysAgo = 0
                scrollY[1] = 0
                showScreen(1)
            }
            banner.addView(bannerTexts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            banner.visibility = View.GONE
            var currentKey = ""
            fun setGreeting(line: String) {
                if (buddyText.text != line) buddyText.text = line
                topBar.contentDescription = "応援キャラの挨拶：$line"
            }

            fun updateSummary(records: Set<String>) {
                val doneIds = completionsOn(today, records)
                val ownDone = activeOwnIds.count { it in doneIds }
                val ownTotal = activeOwnIds.size
                val complete = activeOwnIds.isNotEmpty() && ownDone == ownTotal
                val aiKey = "tomoshi|$today|$ownDone/$ownTotal|${scene.hour / 6}|${scene.forecast?.code}"
                val cached = aiEngine.cachedLine(aiKey)
                val greeting = cached ?: MigakeruLogic.buddyLine(
                    now().hour,
                    today,
                    // v0.15.1: the auto-completed starter is not progress.
                    ownDone,
                    ownTotal,
                    lastActive,
                    unlockStreak() == MigakeruLogic.UNLOCK_STREAK_DAYS - 1 &&
                        slotCount() < MigakeruLogic.MAX_SLOTS && ownSetIds.isNotEmpty(),
                )
                val earnedToday = MigakeruLogic.dayEarned(setIds, doneIds, bonusId, customs)
                currentKey = aiKey
                setGreeting(when {
                    ownTotal > 0 || (lastActive != null && lastActive <= today.minusDays(3)) -> greeting
                    ownSetIds.isNotEmpty() -> "今日はお休み。ゆっくり過ごそう。"
                    else -> "気になることをひとつ選んでみよう。"
                })
                // v0.16.0: ask the on-device AI for a line in the
                // background — once per state of the day per process. If
                // it answers, the bar re-renders with its line; if not,
                // nothing changes. The screen never waits for it.
                if (ownTotal > 0 && cached == null && buddyAiAttempted.add(aiKey)) {
                    val skySummary = scene.forecast?.let { sky ->
                        val kind = when (MigakeruLogic.skyKind(sky)) {
                            MigakeruLogic.SkyKind.RAIN -> "雨"
                            MigakeruLogic.SkyKind.HOT -> "暑い"
                            MigakeruLogic.SkyKind.COLD -> "寒い"
                            MigakeruLogic.SkyKind.UV -> "日差しが強い"
                            MigakeruLogic.SkyKind.WINDY -> "風が強い"
                            MigakeruLogic.SkyKind.CLEAR -> "晴れ"
                            else -> "穏やか"
                        }
                        "$kind・最高${sky.tempMax.toInt()}℃"
                    }
                    val facts = BuddyFacts(
                        hour = now().hour,
                        doneToday = ownDone,
                        totalToday = ownTotal,
                        streak = MigakeruLogic.currentStreak(records, today),
                        earnedToday = earnedToday,
                        skySummary = skySummary,
                        returnedAfterGap = lastActive != null && !lastActive.isAfter(today.minusDays(3)),
                    )
                    buddyAiJob?.cancel()
                    buddyAiJob = aiScope.launch {
                        val line = runCatching { aiEngine.tryLine(aiKey, facts) }.getOrNull()
                        if (line != null && currentKey == aiKey && shop === storefront) setGreeting(line)
                    }
                }
                val mood = when {
                    complete -> FlameFaceView.Mood.PROUD
                    ownDone > 0 -> FlameFaceView.Mood.SMILE
                    lastActive != null && lastActive < today.minusDays(1) -> FlameFaceView.Mood.WELCOME
                    scene.hour !in 5..22 -> FlameFaceView.Mood.NIGHT
                    else -> FlameFaceView.Mood.WAIT
                }
                face.mood = mood
                val earned = "今日 +$earnedToday pt"
                if (todayPtsText.text != earned) todayPtsText.text = earned
                storefront.update(Drum.counts(doneIds, history), mood)
                progress.text = when {
                    ownTotal > 0 -> "今日の予定　$ownDone/$ownTotal"
                    ownSetIds.isNotEmpty() -> "今日はお休み"
                    else -> "予定なし"
                }
                progress.contentDescription = if (ownTotal == 0) progress.text else "${ownTotal}件中${ownDone}件完了"
                banner.visibility = if (complete) View.VISIBLE else View.GONE
            }

            fun addChallenge(item: Item, bonus: Boolean = false) {
                val isStarter = item.id == MigakeruLogic.OPEN_GOAL_ID
                val schedule = MigakeruLogic.scheduleOf(item.id, schedules)
                val restDay = !bonus && MigakeruLogic.isRestDay(item.id, today, allDone, schedules)
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    val vertical = dp(if (isStarter) 8 else if (bonus) 16 else 12)
                    setPadding(dp(16), vertical, dp(16), vertical)
                }
                val mark = TextView(this).apply {
                    textSize = 15f
                    gravity = Gravity.CENTER
                    setTextColor(navy)
                    typeface = Typeface.DEFAULT_BOLD
                }
                row.addView(mark, LinearLayout.LayoutParams(dp(32), dp(32)))
                if (!largeText && !isStarter) {
                    val icon = ChallengeIconView(this, item.id, Drum.forPillar(item.pillar).tint)
                    row.addView(icon, LinearLayout.LayoutParams(dp(38), dp(38)).apply { leftMargin = dp(10) })
                }
                val texts = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), 0, 0, 0)
                }
                if (bonus) texts.addView(label("空のおすすめ", 13f, goldText, bold = true))
                val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                chipRow.addView(pillarChip(item.pillar))
                chipRow.addView(label("　${MigakeruLogic.pointsOf(item.id, customs)} pt", 13f, goldText, bold = true))
                if (!isStarter) texts.addView(chipRow)
                val badge = label("", 13f, subOnGlass)
                val name = label(item.label, if (isStarter) 13f else 17f, ink, bold = !isStarter, balance = bonus)
                texts.addView(name)
                if (isStarter) {
                    texts.addView(label("目標：${userGoal()}", 13f, goldText).apply {
                        setLineSpacing(dp(1).toFloat(), 1f)
                    })
                }
                row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

                fun bind(records: Set<String>) {
                    val done = "${item.id}@$today" in records
                    row.contentDescription = if (done) "完了：${item.label}" else "未完了：${item.label}"
                    if (isStarter) name.text = if (done) "目標の確認　自動 ＋1 pt" else "目標を確認する　＋1 pt"
                    row.background = if (isStarter) inputSurface(false) else card(done)
                    mark.text = if (done) "✓" else ""
                    mark.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        if (done) setColor(orange) else setStroke(dp(2), Color.argb(170, 0x83, 0xC7, 0xED))
                    }
                    name.setTextColor(if (done || restDay) subOnGlass else ink)
                    if (isStarter) {
                        row.contentDescription = (if (done) "確認済み、自動加点1ポイント、取り消す" else "未確認、1ポイント") +
                            "、目標は${userGoal()}：${item.label}"
                        return
                    }
                    val meta = buildList {
                        when {
                            bonus -> Unit
                            schedule is MigakeruLogic.ChallengeSchedule.Weekly -> {
                                val n = MigakeruLogic.weekCompletions(item.id, records, today)
                                add(if (n >= schedule.timesPerWeek && !done) "今週クリア" else "週$n/${schedule.timesPerWeek}")
                            }
                            schedule is MigakeruLogic.ChallengeSchedule.Weekdays ->
                                add(if (restDay && !done) "休養日" else MigakeruLogic.scheduleLabel(schedule))
                        }
                        if (item.id in checks && !restDay) add("継続")
                        if (done && isAutoDone(item.id, today)) add("⌚ 自動チェック")
                        if (done) add("完了")
                    }.joinToString("　")
                    val separate = largeText || resources.configuration.screenWidthDp < 380 || meta.length > 4
                    val target = if (separate) texts else chipRow
                    if (badge.parent !== target) {
                        (badge.parent as? LinearLayout)?.removeView(badge)
                        target.addView(badge, if (separate) 1 else -1)
                    }
                    badge.visibility = if (meta.isEmpty()) View.GONE else View.VISIBLE
                    badge.text = if (separate) meta else "　$meta"
                    badge.setTextColor(if (done) goldText else subOnGlass)
                    badge.typeface = if (done) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                }

                bind(allDone)
                pressable(row)
                row.setOnClickListener {
                    if (shop !== storefront || !isCurrentDate(today)) return@setOnClickListener
                    val done = !isDone(item.id, today)
                    val wasComplete = banner.visibility == View.VISIBLE
                    setDone(item.id, today, done)
                    val records = doneSet()
                    bind(records)
                    updateSummary(records)
                    if (!done) {
                        Toast.makeText(this, "「${item.label}」の完了を取り消したよ", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    haptic(row, true)
                    if (!isStarter) {
                        selectedDrum = Drum.forPillar(item.pillar)
                        if (ValueAnimator.areAnimatorsEnabled()) {
                            val start = IntArray(2)
                            mark.getLocationInWindow(start)
                            storefront.sendLight(content, selectedDrum, start[0] + mark.width / 2, start[1] + mark.height / 2)
                        }
                    }
                    if (!wasComplete && banner.visibility == View.VISIBLE) {
                        bounce(topBar)
                        banner.post { if (banner.isShown) bounce(banner) }
                        Toast.makeText(this, "全完了！今日の自分をしっかり磨いたね", Toast.LENGTH_SHORT).show()
                    } else if (bonus) {
                        Toast.makeText(this, "空のおすすめ、できたね", Toast.LENGTH_SHORT).show()
                    }
                }
                page.addView(row, fullLp(if (bonus) 16 else 8))
            }

            items.filterNot { it.id == MigakeruLogic.OPEN_GOAL_ID }.forEach { addChallenge(it) }
            bonusId?.takeUnless { it in setIds }?.let { MigakeruLogic.itemById(it) }?.let { addChallenge(it, bonus = true) }
            page.addView(banner, fullLp(16))
            if (compact) {
                page.addView(storefront, fullLp(14))
                page.addView(topBar, fullLp(6))
                page.addView(lightButton("窓をのぞく") { showScreen(7) }, fullLp(6))
            }
            items.firstOrNull { it.id == MigakeruLogic.OPEN_GOAL_ID }?.let { addChallenge(it) }
            updateSummary(allDone)
            if (prefs.getBoolean("show_scoring_notice", false) && checks.isEmpty()) {
                val notice = lightButton("これまでの得点と頻度はそのまま。更新日からお試しになり、未達でも減りません。　確認") {
                    prefs.edit().remove("show_scoring_notice").apply()
                    showScreen(0)
                }
                page.addView(notice, fullLp(10))
            }

            // v0.7.0: a freshly unlocked slot is celebrated here, with the
            // way into the catalog one tap away.
            if (prefs.getBoolean("ch_unlock_pending", false)) {
                val box = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = card()
                    setPadding(dp(16), dp(16), dp(16), dp(16))
                }
                val flagLp = LinearLayout.LayoutParams(dp(46), dp(46))
                flagLp.gravity = Gravity.CENTER_HORIZONTAL
                box.addView(ChallengeIconView(this, "decide", 0xFF5252), flagLp)
                val unlockText = label("もう1つ選べるようになった。今日の分に足せる。", 15f, ink, bold = true, sentence = true)
                unlockText.gravity = Gravity.CENTER
                box.addView(unlockText, fullLp(8))
                box.addView(primaryButton("チャレンジを選ぶ") { showScreen(4) }, fullLp(12))
                page.addView(box, fullLp(16))
            } else {
                page.addView(ghostButton("チャレンジを選ぶ・変える") { showScreen(4) }, fullLp(16))
            }

            // v0.13.1: the sky lives below the list — (1) what there
            // is to DO today, (2) the reason the outside world brought.
            // v0.15.0: the accumulation strip that used to close this
            // screen is gone — statistics have one home now, the 鏡.
            skyCard(today, setIds)?.let { page.addView(it, fullLp(16)) }

        }
    }

    /**
     * v0.12.0: the accumulation card — the mint mountain of everything
     * done so far. Pride first, recording second. Since v0.15.0 it
     * lives on the 鏡, as that screen's hero (tall).
     */
    private fun accumulationCard(today: LocalDate, tall: Boolean = false): View {
        val doneAll = doneSet()
        val accCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card()
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val accHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        accHead.addView(
            ChallengeIconView(this, "chart", 0xFFC107),
            LinearLayout.LayoutParams(dp(30), dp(30)),
        )
        val accTitle = label("わたしの積み重ね", 17f, ink, bold = true)
        accTitle.setPadding(dp(10), 0, 0, 0)
        accHead.addView(accTitle)
        accCard.addView(accHead)
        val ownCount = MigakeruLogic.achievementCount(doneAll)
        val accTotalLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(6) }
        if (ownCount == 0) {
            // Opening the app checks one item by itself. That point lives
            // on the score below; this card only counts what the person did.
            accCard.addView(
                label("ひとつできたら、ここに足あとが残ります。", 15f, goldText, bold = true, sentence = true),
                accTotalLp,
            )
            return accCard
        }
        accCard.addView(
            label("累計 ${MigakeruLogic.achievementCount(doneAll)} 回 ・ ${MigakeruLogic.earnedPoints(doneAll, historicalChallenges())} pt 分の「できた」\n目標確認・減点を除く行動の合計", 15f, goldText, bold = true),
            accTotalLp,
        )
        val accChartLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(if (tall) 150 else 110),
        ).apply { topMargin = dp(8) }
        val cumulative = MigakeruLogic.cumulativeSeries(doneAll, today, 30)
        val daily = MigakeruLogic.dailyCounts(doneAll, today, 14)
        accCard.addView(
            AccumulationChartView(this, cumulative, daily).apply {
                contentDescription = "直近30日の累積は ${cumulative.first()} 回から ${cumulative.last()} 回。" +
                    "直近14日の合計は ${daily.sum()} 回、今日は ${daily.last()} 回"
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            },
            accChartLp,
        )
        accCard.addView(label("線は、30日の合計の増え方。棒は、その日にできた回数。", 13f, subOnGlass, sentence = true), fullLp(8))
        val accStreak = MigakeruLogic.currentStreak(doneAll, today)
        val accCapLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) }
        accCard.addView(
            label(
                if (accStreak >= 2) "$accStreak 日連続で積み重ね中。それ、すごいことだよ。"
                else "グラフは、続けた分だけ伸びていく。",
                13f, paleBlue, sentence = true,
            ),
            accCapLp,
        )
        return accCard
    }

    /**
     * v0.13.0: the 今日の空 card. Three quiet states:
     * - no permission yet: a one-time invitation (dismissible);
     * - permission but no fresh cache: nothing (the fetch is silent);
     * - facts in hand: the weather, one quiet line, and — when the pool
     *   has someone outside the user's set — one tappable pick.
     * The user's own set is never touched by this card.
     */
    private fun skyCard(today: LocalDate, setIds: List<String>): View? {
        if (!skyEnabled() || !skyPermissionGranted()) {
            if (!skyEnabled() && prefs.getBoolean("sky_invite_off", false)) return null
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = card()
                setPadding(dp(16), dp(14), dp(16), dp(14))
            }
            val head = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            head.addView(
                ShopDetail(this, ShopDetail.Kind.WINDOW),
                LinearLayout.LayoutParams(dp(30), dp(30)),
            )
            val title = label("今日の空", 17f, ink, bold = true)
            title.setPadding(dp(10), 0, 0, 0)
            head.addView(title)
            box.addView(head)
            val inviteLp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
            box.addView(
                label("天気に合うチャレンジを、毎朝1つだけ置けるよ。", 13f, subOnGlass, sentence = true),
                inviteLp,
            )
            // v0.13.1: the invitation stays slim — two small buttons
            // side by side, never a wall between the user and the day.
            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val halfLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            val halfLpR = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { setMargins(dp(10), 0, 0, 0) }
            btnRow.addView(primaryButton("天気を使う") {
                enableSky()
            }, halfLp)
            btnRow.addView(ghostButton("今はいい") {
                turnOffSky()
                showScreen(0)
            }, halfLpR)
            val btnRowLp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
            box.addView(btnRow, btnRowLp)
            return box
        }

        val cached = SkyWeather.readCache(prefs)
        if (cached == null || cached.first != today) {
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = card()
                setPadding(dp(16), dp(14), dp(16), dp(14))
                addView(label("今日の空", 17f, ink, bold = true))
                addView(label(skyError ?: "今日の予報を取得中", 13f, subOnGlass, sentence = true), fullLp(6))
                if (skyError != null) addView(ghostButton("天気を再取得") {
                    maybeFetchSky()
                    showScreen(0)
                }, fullLp(8))
            }
        }
        val sky = cached.second
        val kind = MigakeruLogic.skyKind(sky)
        // v0.15.0: the sky is a slim strip on 今日 — one glance, then
        // back to the todo. Its detail (the pick button) stays inside.
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card()
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(
            ShopDetail(this, ShopDetail.Kind.WINDOW),
            LinearLayout.LayoutParams(dp(26), dp(26)),
        )
        val title = label("今日の空", 15f, ink, bold = true)
        title.setPadding(dp(10), 0, 0, 0)
        head.addView(title)
        head.addView(View(this), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val fact = label(MigakeruLogic.skyFactLine(sky), 15f, goldText, bold = true)
        box.addView(head)
        if (resources.configuration.fontScale > 1.2f || resources.configuration.screenWidthDp < 380) {
            box.addView(fact, fullLp(6))
        } else head.addView(fact)

        val last = lastActiveBefore(today)
        val welcomeBack = last != null &&
            java.time.temporal.ChronoUnit.DAYS.between(last, today) >= 3
        val msgLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(6) }
        box.addView(label(MigakeruLogic.skyMessage(kind, welcomeBack), 13f, subOnGlass, sentence = true), msgLp)

        val bonus = skyBonusFor(today)
        if (bonus != null) {
            box.addView(
                label("おすすめは、今日の分に入ってるよ。", 13f, paleBlue, sentence = true),
                msgLp,
            )
        } else {
            val pick = MigakeruLogic.skyPick(kind, today, setIds.toSet())
            val pickItem = pick?.let { MigakeruLogic.itemById(it) }
            if (pick != null && pickItem != null) {
                val btnLp = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(10) }
                box.addView(primaryButton("＋ ${pickItem.label} を今日の分に足す") {
                    if (isCurrentDate(today)) {
                        addSkyBonus(pick, today)
                        showScreen(0)
                    }
                }, btnLp)
            }
        }
        return box
    }

    // ---------- チャレンジ（カタログ） ----------

    /**
     * v0.7.0: the catalog. All 24 challenges grouped by pillar (the
     * onboarding focus pillar first), each with its points; set/unset
     * within the slot limit. Reached from 今日， not a tab of its own.
     * v0.7.1: a two-column wall of colourful cards — icon medallion,
     * points pill, and a cheer line per challenge (user's request).
     */
    private fun catalogScreen(): ScrollView {
        val setIds = challengeSet()
        val slots = slotCount()
        val customs = customChallenges()
        val usedSlots = MigakeruLogic.usedSlots(setIds)
        val hasStarter = MigakeruLogic.OPEN_GOAL_ID in setIds
        return scrollPage { page ->
            page.addView(ghostButton("‹ 今日にもどる") { showScreen(0) })
            page.addView(headingWithIcon("チャレンジ", "ui_dispenser", 0xFF9979), fullLp(16))
            // v0.15.0: the guide lost its tab; its doorway lives here,
            // where "how do I do this?" actually comes up — while choosing.
            page.addView(ghostButton("やり方図鑑を開く") { showScreen(5) }, fullLp(10))
            page.addView(lightButton("＋ オリジナル習慣をつくる") { showCreateCustomDialog() }, fullLp(8))
            val slotText = "今日の分　セット中 $usedSlots / $slots" + if (hasStarter) "（目標は別枠）" else ""
            page.addView(label(slotText, 17f, white, bold = true), fullLp(8))
            page.addView(label(
                "追加時はお試しで、加点のみ。「頻度」から減点ありの継続を選べます。お試しに戻すと今日から減点なし。",
                13f, subOnGlass, sentence = true,
            ), fullLp(8))
            val selected = MigakeruLogic.ownIds(setIds).mapNotNull { MigakeruLogic.itemById(it, customs) }
            if (selected.isNotEmpty()) {
                page.addView(ghostButton("セット中の頻度・減点を確認") {
                    val checks = scoring.on(today()).firstChecks
                    val schedules = challengeSchedules()
                    val labels = selected.map {
                        val mode = if (it.id in checks) "継続・減点あり" else "お試し"
                        "${it.label}\n${MigakeruLogic.scheduleLabel(MigakeruLogic.scheduleOf(it.id, schedules))} ・ $mode"
                    }
                    AlertDialog.Builder(this).setTitle("変更する習慣を選ぶ")
                        .setItems(labels.toTypedArray()) { _, i -> showScheduleDialog(selected[i]) }
                        .setNegativeButton("閉じる", null).show()
                }, fullLp(8))
            }
            // v0.10.0: genre shelves — chips switch the catalog between
            // the pillar view (ぜんぶ) and one cross-cutting genre.
            page.addView(genreChipRow(), fullLp(14))
            val genre = MigakeruLogic.genreById(prefs.getString("catalog_genre", "") ?: "")
            if (genre != null) {
                page.addView(label(genre.title, 17f, white, bold = true), fullLp(16))
                page.addView(label(genre.caption, 13f, paleBlue), fullLp(4))
                addCardGrid(page, genre.itemIds.mapNotNull { MigakeruLogic.itemById(it, customs) }, setIds, slots)
                return@scrollPage
            }
            val focus = prefs.getString("ob_focus", null)?.takeIf { it.isNotEmpty() }
            val pillars = listOf(Item.KARADA, Item.MITAME, Item.KOKORO)
                .sortedBy { if (it == focus) 0 else 1 }
            for (pillar in pillars) {
                // v0.8.0: each pillar heading carries a representative icon.
                val pillarIcon = when (pillar) {
                    Item.KARADA -> "kintore"
                    Item.MITAME -> "hair"
                    else -> "thanks"
                }
                val pillarRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                pillarRow.addView(
                    ChallengeIconView(this, pillarIcon, Drum.forPillar(pillar).tint),
                    LinearLayout.LayoutParams(dp(24), dp(24)),
                )
                val pillarLabel = label(pillar, 17f, white, bold = true)
                pillarLabel.setPadding(dp(8), 0, 0, 0)
                pillarRow.addView(pillarLabel)
                page.addView(pillarRow, fullLp(24))
                val pillarItems = MigakeruLogic.CATALOG.filter { it.pillar == pillar } +
                    customs.filter { it.pillar == pillar }.map { it.toItem() }
                addCardGrid(page, pillarItems, setIds, slots)
            }
        }
    }

    /** One catalog card: icon medallion + points pill, name, cheer line, action. */
    /** v0.10.0: the 2-column card grid, shared by pillar and genre views. */
    private fun chooseReplacement(incoming: Item) {
        val customs = customChallenges()
        val candidates = MigakeruLogic.ownIds(challengeSet()).mapNotNull { MigakeruLogic.itemById(it, customs) }
        val schedules = challengeSchedules()
        val labels = candidates.map { item ->
            item.label + "　" + MigakeruLogic.scheduleLabel(MigakeruLogic.scheduleOf(item.id, schedules))
        }
        AlertDialog.Builder(this)
            .setTitle("「${incoming.label}」と入れ替える習慣")
            .setItems(labels.toTypedArray()) { _, index -> confirmSetChange(candidates[index], incoming) }
            .setNegativeButton("キャンセル", null).show()
    }

    private fun confirmSetChange(outgoing: Item, incoming: Item? = null) {
        val date = today()
        val before = challengeSet()
        val after = before - outgoing.id + listOfNotNull(incoming?.id)
        val records = doneSet()
        val done = completionsOn(date, records)
        val bonus = skyBonusFor(date)
        val customs = customChallenges()
        val schedules = challengeSchedules()
        fun frequency(item: Item) = MigakeruLogic.scheduleLabel(MigakeruLogic.scheduleOf(item.id, schedules))
        fun summary(ids: List<String>): String {
            val points = MigakeruLogic.dayEarned(ids, done, bonus, customs)
            val active = MigakeruLogic.ownIds(ids).filterNot { MigakeruLogic.isRestDay(it, date, records, schedules) }
            val progress = if (active.isEmpty()) "予定なし" else "${active.count { it in done }}/${active.size}"
            return "$points pt ・ $progress"
        }
        val message = buildString {
            appendLine("外す　${outgoing.label}（${frequency(outgoing)}）")
            if (incoming != null) appendLine("追加　${incoming.label}（${frequency(incoming)}・お試し）")
            appendLine("\n今日の加点と予定")
            appendLine("${summary(before)} → ${summary(after)}")
            append("\n記録と服は残ります。外した習慣は今日から判定の対象外です。")
        }
        AlertDialog.Builder(this).setTitle("今日の分を変更しますか？")
            .setMessage(message)
            .setPositiveButton(if (incoming == null) "外す" else "入れ替える") { _, _ ->
                if (!isCurrentDate(date)) return@setPositiveButton
                if (before != challengeSet() || records != doneSet() || bonus != skyBonusFor(date)) {
                    Toast.makeText(this, "記録が変わりました。もう一度確認してください", Toast.LENGTH_LONG).show()
                } else {
                    saveChallengeSet(after)
                }
                showScreen(currentTab)
            }.setNegativeButton("キャンセル", null).show()
    }

    private fun addCardGrid(page: LinearLayout, items: List<Item>, setIds: List<String>, slots: Int) {
        val schedules = challengeSchedules()
        // At a larger font the two-column cards get too narrow to read a name.
        val columns = if (resources.configuration.fontScale >= 1.3f || resources.configuration.screenWidthDp < 360) 1 else 2
        for (pair in items.chunked(columns)) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEachIndexed { idx, item ->
                val inSet = item.id in setIds
                val canSet = MigakeruLogic.canAddToSet(item.id, setIds, slots)
                val cardView = challengeCard(item, inSet, canSet, schedules) {
                    when {
                        inSet -> confirmSetChange(item)
                        !canSet -> chooseReplacement(item)
                        else -> {
                            saveChallengeSet(setIds + item.id)
                            Toast.makeText(this, "「${item.label}」を追加しました", Toast.LENGTH_SHORT).show()
                            showScreen(4)
                        }
                    }
                }
                val lp = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f,
                )
                if (idx == 0) lp.rightMargin = dp(6) else lp.leftMargin = dp(6)
                row.addView(cardView, lp)
            }
            page.addView(row, fullLp(12))
        }
    }

    /** v0.10.0: a horizontally scrolling row of genre filter chips. */
    private fun genreChipRow(): HorizontalScrollView {
        val current = prefs.getString("catalog_genre", "") ?: ""
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        var selectedChip: TextView? = null
        fun chip(id: String, title: String) {
            val selected = current == id
            val tv = TextView(this).apply {
                text = title
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (selected) navy else ink)
                background = GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    if (selected) {
                        setColor(mint)
                    } else {
                        setColor(Color.TRANSPARENT)
                        setStroke(dp(1), mint)
                    }
                }
                setPadding(dp(14), dp(7), dp(14), dp(7))
                contentDescription = "ジャンル: $title"
                setOnClickListener {
                    prefs.edit().putString("catalog_genre", id).apply()
                    showScreen(4)
                }
            }
            if (selected) selectedChip = tv
            row.addView(
                tv,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { rightMargin = dp(8) },
            )
        }
        chip("", "ぜんぶ")
        for (g in MigakeruLogic.GENRES) chip(g.id, g.title)
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
            // Keep the selected chip in view after a rebuild — without
            // this the row resets to the start and the active genre's
            // chip can sit off-screen.
            selectedChip?.let { sel ->
                post { scrollTo((sel.left - dp(8)).coerceAtLeast(0), 0) }
            }
        }
    }

    private fun challengeCard(
        item: Item,
        inSet: Boolean,
        canSet: Boolean,
        schedules: Map<String, MigakeruLogic.ChallengeSchedule>,
        onToggle: () -> Unit,
    ): LinearLayout {
        val customs = customChallenges()
        val rgb = Drum.forPillar(item.pillar).tint
        val colorInt = Color.rgb((rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF)
        val isStarter = item.id == MigakeruLogic.OPEN_GOAL_ID
        val isCustom = MigakeruLogic.isCustomId(item.id)
        val pts = MigakeruLogic.pointsOf(item.id, customs)
        val schedule = MigakeruLogic.scheduleOf(item.id, schedules)
        val scheduleText = if (isStarter) "枠外・自動" else MigakeruLogic.scheduleLabel(schedule)
        val cardView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card(inSet)
            if (inSet) (background as GradientDrawable).setStroke(dp(2), mint)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            contentDescription = "${item.label}、${pts}ポイント、$scheduleText" +
                if (inSet) "、セット中" else ""
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(
            ChallengeIconView(this, item.id, rgb),
            LinearLayout.LayoutParams(dp(48), dp(48)),
        )
        top.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        val pill = TextView(this).apply {
            text = "$pts pt"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            val whiteContrast = androidx.core.graphics.ColorUtils.calculateContrast(Color.WHITE, colorInt)
            val blackContrast = androidx.core.graphics.ColorUtils.calculateContrast(Color.BLACK, colorInt)
            setTextColor(if (whiteContrast >= blackContrast) Color.WHITE else Color.BLACK)
            background = GradientDrawable().apply {
                setColor(colorInt)
                cornerRadius = dp(12).toFloat()
            }
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        top.addView(pill)
        cardView.addView(top)
        cardView.addView(View(this).apply {
            background = GradientDrawable().apply {
                setColor(if (inSet) mint else 0xFF596195.toInt())
                cornerRadius = dp(2).toFloat()
            }
        }, LinearLayout.LayoutParams(-1, dp(3)).apply { topMargin = dp(5) })
        // 2-column card: compact type & fixed 2dp extra line spacing prevent
        // awkward line breaks and excessive vertical gaps.
        val name = label(item.label, 15f, ink, bold = true).apply {
            setLineSpacing(dp(2).toFloat(), 1f)
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(44)
        }
        cardView.addView(name, fullLp(6))
        val cheer = label(MigakeruLogic.taglineOf(item.id, customs), 13f, subOnGlass, sentence = true).apply {
            setLineSpacing(dp(2).toFloat(), 1f)
            minimumHeight = dp(38)
        }
        cardView.addView(cheer, fullLp(2))
        if (!inSet || isStarter) {
            val freq = label(scheduleText, 13f, if (isStarter) goldText else paleBlue).apply {
                setLineSpacing(dp(1).toFloat(), 1f)
            }
            cardView.addView(freq, fullLp(4))
        }
        cardView.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        if (inSet && !isStarter) {
            val committed = item.id in scoring.on(today()).firstChecks
            cardView.addView(label(if (committed) "継続・減点あり" else "お試し・加点のみ", 13f, goldText), fullLp(5))
            val freqBtn = ghostButton("頻度：$scheduleText") { showScheduleDialog(item) }.apply {
                textSize = 13f
            }
            cardView.addView(freqBtn, fullLp(8))
        }
        when {
            inSet -> cardView.addView(lightButton("外す") { onToggle() }, fullLp(6))
            canSet -> cardView.addView(lightButton("セットする") { onToggle() }, fullLp(8))
            else -> cardView.addView(lightButton("入れ替える") { onToggle() }, fullLp(8))
        }
        if (isCustom && !inSet) {
            val delBtn = ghostButton("削除") { confirmDeleteCustom(item) }.apply { textSize = 13f }
            cardView.addView(delBtn, fullLp(6))
        }
        return cardView
    }

    // ---------- 鏡 ----------

    private fun mirrorScreen(): ScrollView {
        val today = today()
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            .plusWeeks(weekOffset.toLong())
        return scrollPage { page ->
            // v0.15.0: the 鏡 is now the one home for everything that
            // shows accumulation (the old わたし screen's role), and
            // the personal things live behind the profile button.
            val mirrorHead = headingWithIcon("鏡", "ui_mirror", 0x4FC3F7)
            mirrorHead.addView(View(this), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val profileBtn = Button(this).apply {
                text = "プロフィール"
                textSize = 13f
                setTextColor(goldText)
                // 40dp pill look, 48dp touch target: the inset adds the
                // extra hit area without changing how it looks.
                background = android.graphics.drawable.InsetDrawable(
                    GradientDrawable().apply {
                        cornerRadius = dp(20).toFloat()
                        setStroke(dp(1), Color.argb(150, 0x83, 0xC7, 0xED))
                        setColor(Color.argb(30, 0x83, 0xC7, 0xED))
                    },
                    0, dp(4), 0, dp(4),
                )
                setOnClickListener { showScreen(6) }
            }
            page.addView(mirrorHead)
            if (resources.configuration.fontScale >= 1.3f) page.addView(profileBtn, fullLp(6))
            else mirrorHead.addView(profileBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)))
            page.addView(roofPanel(today), fullLp(8))

            page.addView(accumulationCard(today, tall = true), fullLp(12))
            val stats = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = card()
                setPadding(dp(16), dp(12), dp(16), dp(12))
            }
            fun statRow(iconId: String, rgb: Int, text: String, bold: Boolean) {
                val r = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(5), 0, dp(5))
                }
                r.addView(ChallengeIconView(this, iconId, rgb), LinearLayout.LayoutParams(dp(30), dp(30)))
                val t = label(text, 15f, ink, bold = bold)
                t.setPadding(dp(10), 0, 0, 0)
                r.addView(t)
                stats.addView(r)
            }
            val customs = historicalChallenges()
            val mirrorEarned = MigakeruLogic.dayEarned(challengeSet(), completionsOn(today), skyBonusFor(today), customs)
            statRow("ui_coin", 0xFFC107, "累計ポイント：${scoreTotal() + mirrorEarned} pt（今日 +$mirrorEarned）", bold = true)
            stats.addView(label("確定 ${scoreTotal()} pt ＋ 今日の獲得分。減点は継続中の習慣だけ。", 13f, subOnGlass))
            val doneAll = doneSet()
            val meStreak = MigakeruLogic.currentStreak(doneAll, today)
            val bestStreak = MigakeruLogic.longestStreak(doneAll)
            val streakLabel = when {
                meStreak >= 1 && bestStreak > meStreak -> "いまの連続：$meStreak 日（自己ベスト：$bestStreak 日）"
                meStreak >= 1 -> "いまの連続：$meStreak 日（自己ベスト更新中）"
                bestStreak >= 1 -> "いまの連続：まだ（自己ベスト：$bestStreak 日）"
                else -> "いまの連続：まだ（今日から）"
            }
            statRow("stairs", MigakeruLogic.colorOf("stairs"), streakLabel, bold = false)
            statRow("decide", MigakeruLogic.colorOf("decide"), "チャレンジ枠：${slotCount()}（セット中 ${MigakeruLogic.usedSlots(challengeSet())}）", bold = false)
            stats.addView(label("枠は予定を3日達成すると増えます。お試しも対象。週目標は日曜に判定し、目標の確認と枠外の天気は含みません。", 13f, paleBlue), fullLp(6))
            page.addView(stats, fullLp(12))

            // K3: week navigation (past weeks stay reachable, future locked).
            val nav = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            nav.addView(ghostButton("‹ 前の週") {
                weekOffset--
                journalOpenKey = null
                showScreen(1)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (weekOffset < 0) {
                val spacer = View(this)
                nav.addView(spacer, LinearLayout.LayoutParams(dp(12), 1))
                nav.addView(ghostButton("今週へ ›") {
                    weekOffset = 0
                    journalOpenKey = null
                    showScreen(1)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            page.addView(nav, fullLp(12))
            val weekTitle = if (weekOffset == 0) "今週" else "${monday.monthValue}月${monday.dayOfMonth}日の週"
            page.addView(label(weekTitle, 17f, white, bold = true), fullLp(12))

            fun receipt() = card().apply {
                setColor(0xFF39314B.toInt())
                cornerRadius = dp(5).toFloat()
            }
            val weekCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = receipt()
                setPadding(dp(16), dp(12), dp(16), dp(12))
            }
            val stackWeek = resources.configuration.fontScale >= 1.3f || resources.configuration.screenWidthDp < 440
            // v0.7.0: days under the challenge system show their own set
            // (dots per challenge) and the day's points; older days keep
            // the plain completion count they were recorded with.
            fun signedPt(v: Int) = (if (v >= 0) "+$v" else "−${-v}") + " pt"
            var weekPoints = 0
            var weekHasPoints = false
            var hasLegacyPoints = false
            var hasPendingDays = false
            val settled = settledUntil()
            val allDone = doneSet()
            var weekCount = 0
            for (off in 0..6) {
                val d = monday.plusDays(off.toLong())
                val future = d.isAfter(today)
                val dow = "月火水木金土日"[off]
                val stackDay = stackWeek && (resources.configuration.fontScale >= 1.3f ||
                    setForDate(d).size * 27 + 265 > resources.configuration.screenWidthDp)
                val row = LinearLayout(this).apply {
                    orientation = if (stackDay) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(4), 0, dp(4))
                }
                row.addView(label("$dow　${d.monthValue}/${d.dayOfMonth}", 15f, ink, bold = true))
                if (!stackDay) row.addView(View(this), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                if (future) {
                    // Future days are not "missed" days: different mark entirely.
                    row.addView(label("これから", 13f, subOnGlass))
                } else {
                    val set = setForDate(d)
                    val bonus = skyBonusFor(d)
                    val doneIds = completionsOn(d)
                    if (set.isNotEmpty() || bonus != null) {
                        // v0.8.0: the day's set as mini icons — bright when
                        // done, faded when not — instead of ●○ characters.
                        val policy = scoring.on(d)
                        val planned = MigakeruLogic.ownIds(set).filterNot { MigakeruLogic.isRestDay(it, d, allDone, policy.schedules) }
                        val strip = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            contentDescription = "通常 ${planned.count { it in doneIds }} / ${planned.size}" +
                                if (bonus != null && bonus !in set) {
                                    if (bonus in doneIds) "、天気のおすすめ 完了" else "、天気のおすすめ 未完了"
                                } else ""
                        }
                        for (id in if (bonus != null && bonus !in set) set + bonus else set) {
                            val item = MigakeruLogic.itemById(id, customs)
                            val tint = if (item == null || id == MigakeruLogic.OPEN_GOAL_ID) MigakeruLogic.colorOf(id, customs)
                                else Drum.forPillar(item.pillar).tint
                            val iv = ChallengeIconView(this, id, tint)
                            iv.alpha = if (id in doneIds) 1f else 0.25f
                            val ilp = LinearLayout.LayoutParams(dp(24), dp(24))
                            ilp.leftMargin = dp(3)
                            iv.layoutParams = ilp
                            strip.addView(iv)
                        }
                        row.addView(strip)
                        if (d.isBefore(today) && (settled == null || d.isAfter(settled))) {
                            hasPendingDays = true
                            row.addView(label("　集計中", 13f, subOnGlass))
                        } else {
                            val earned = MigakeruLogic.dayEarned(set, doneIds, bonus, customs)
                            val misses = if (d == today) 0 else policy.misses(set, doneIds, d, allDone)
                            val dayPt = earned - misses
                            weekPoints += dayPt
                            weekHasPoints = true
                            if (policy.legacy) hasLegacyPoints = true
                            row.addView(label("　${signedPt(dayPt)}", 13f, subOnGlass))
                        }
                    } else {
                        val count = doneIds.size
                        weekCount += count
                        // Legacy days: a row of small orange dots, one per completion.
                        val dots = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                        repeat(count) {
                            val dot = View(this).apply {
                                background = GradientDrawable().apply {
                                    shape = GradientDrawable.OVAL
                                    setColor(orange)
                                }
                            }
                            val dlp = LinearLayout.LayoutParams(dp(10), dp(10))
                            dlp.leftMargin = dp(3)
                            dot.layoutParams = dlp
                            dots.addView(dot)
                        }
                        row.addView(dots)
                    }
                }
                weekCard.addView(row)
            }
            val totalRow = LinearLayout(this).apply {
                orientation = if (stackWeek) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                setPadding(0, dp(8), 0, 0)
            }
            if (weekHasPoints) {
                totalRow.addView(
                    ChallengeIconView(this, "ui_coin", 0xFFC107),
                    LinearLayout.LayoutParams(dp(22), dp(22)),
                )
                val totalLabel = label(if (weekOffset == 0) "今週のポイント" else "この週のポイント", 13f, subOnGlass)
                totalLabel.setPadding(dp(6), 0, 0, 0)
                totalRow.addView(totalLabel)
                if (!stackWeek) totalRow.addView(View(this), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                totalRow.addView(label(signedPt(weekPoints), 17f, ink, bold = true))
            } else {
                totalRow.addView(label(if (weekOffset == 0) "今週の積み重ね" else "この週の積み重ね", 13f, subOnGlass))
                if (!stackWeek) totalRow.addView(View(this), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                totalRow.addView(label("$weekCount 個", 17f, ink, bold = true))
            }
            weekCard.addView(ShopDetail(this, ShopDetail.Kind.PERFORATION), LinearLayout.LayoutParams(-1, dp(16)))
            weekCard.addView(totalRow)
            if (hasLegacyPoints) {
                weekCard.addView(label("更新前の日別・週計は当時の頻度を復元できないため参考値です。", 13f, subOnGlass))
            }
            if (hasPendingDays) {
                weekCard.addView(label("集計中の日は、週のポイントにまだ入っていません。", 13f, subOnGlass, sentence = true))
            }
            if (!weekHasPoints && weekCount == 0 && weekOffset == 0 && MigakeruLogic.ownDone(doneSet()).isEmpty()) {
                weekCard.addView(label("ここに、できた日が並んでいく。", 13f, subOnGlass, sentence = true))
            }
            page.addView(weekCard, fullLp(16))

            val jKey = "journal_${monday.format(dateFmt)}"
            val savedJournal = prefs.getString(jKey, "") ?: ""
            val draft = journalDrafts[jKey]
            if (weekOffset != 0 && draft == null) {
                if (savedJournal.isNotEmpty()) {
                    val past = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        background = receipt()
                        setPadding(dp(16), dp(12), dp(16), dp(12))
                    }
                    past.addView(label("この週の一言", 13f, subOnGlass))
                    past.addView(label(savedJournal, 15f, ink, bold = true))
                    page.addView(past, fullLp(16))
                }
            } else if (journalOpenKey != jKey) {
                val text = when {
                    draft != null -> "下書きの続きを書く"
                    savedJournal.isEmpty() -> "今週の一言を書く"
                    else -> "今週の一言：$savedJournal"
                }
                page.addView(ghostButton(text) {
                    journalOpenKey = jKey
                    showScreen(1)
                }, fullLp(16))
            } else {
                val edit = EditText(this).apply {
                    hint = "この週の一言（1行でいい）"
                    textSize = 15f
                    setText(draft ?: savedJournal)
                    doAfterTextChanged { journalDrafts[jKey] = it?.toString().orEmpty() }
                    setTextColor(ink)
                    setHintTextColor(subOnGlass)
                    background = inputSurface(false)
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                    setOnFocusChangeListener { v, hasFocus -> v.background = inputSurface(hasFocus) }
                }
                page.addView(edit, fullLp(16))
                page.addView(primaryButton("一言を残す") {
                    prefs.edit().putString(jKey, edit.text.toString()).apply()
                    journalDrafts.remove(jKey)
                    journalOpenKey = null
                    Toast.makeText(this, "残したよ", Toast.LENGTH_SHORT).show()
                    showScreen(1)
                }, fullLp(12))
            }

            page.addView(pillarBalanceCard(doneAll, customs), fullLp(20))

            // v0.15.0: graduated habits moved here from the old
            // わたし screen — they are accumulation too.
            val grad = badges()
            if (grad.isNotEmpty()) {
                page.addView(label("卒業した習慣", 17f, white, bold = true), fullLp(24))
                grad.forEach { id ->
                    val item = MigakeruLogic.itemById(id) ?: return@forEach
                    val box = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        background = card()
                        setPadding(dp(16), dp(12), dp(12), dp(12))
                    }
                    box.addView(
                        ShopDetail(this, ShopDetail.Kind.FOLDED),
                        LinearLayout.LayoutParams(dp(40), dp(34)),
                    )
                    val gradLabel = label("卒業　${item.label}", 15f, ink, bold = true)
                    gradLabel.setPadding(dp(10), 0, 0, 0)
                    box.addView(gradLabel)
                    page.addView(box, fullLp(12))
                }
                page.addView(
                    label("前の方式で身につけた習慣の記録。これからもここに残る。", 13f, paleBlue, sentence = true),
                    fullLp(8),
                )
            }
        }
    }

    // ---------- 図鑑 ----------

    /** v0.8.0: each guide borrows the icon of its closest challenge. */
    private data class Guide(val title: String, val body: String, val icon: String, val pillar: String)

    /**
     * v0.11.2: the guide shelf, enriched — one page per challenge theme,
     * each with the point, the steps and one tip, grouped by pillar so it
     * scans like the rest of the app. The icon doubles as the challenge id
     * for the set-from-guide action.
     */
    private val guides = listOf(
        // ---- からだ ----
        Guide("歩き方", "視線は少し遠く、歩幅は普段より少しだけ大きく。\n・背筋を伸ばして、かかとから着地\n・腕は軽く振る（スマホはしまって）\n・1日8,000歩が目安。届かない日は「昨日より多く」でOK\nコツ：歩く速さは、隣の人と話せるくらいがちょうどいい。", "walk", Item.KARADA),
        Guide("階段の使い方", "エレベーターより階段。日常がそのまま運動になる。\n・一段ずつ、つま先で押し上げる\n・手すりは「支え」程度に軽く\n・下りは膝を守ってゆっくり\nコツ：2階分だけでも十分。毎日続く方が勝つ。", "stairs", Item.KARADA),
        Guide("筋トレの始め方", "週に2〜3回、大きい筋肉から。\n・脚→胸・背中→腕の順が効率的\n・「あと2回できる」重さで止める\n・筋肉痛の日は休む（休む日に育つ）\nコツ：行けた日はカレンダーに印。見える化が続く秘訣。", "kintore", Item.KARADA),
        Guide("スクワットの形", "椅子に座るつもりで、お尻を後ろへ。\n・足は肩幅、つま先は少し外向き\n・膝はつま先と同じ向きに出す\n・10回×2セットから\nコツ：深さより形。浅くても、毎日10回が効く。", "squat", Item.KARADA),
        Guide("腕立てとプランク", "きつい日は膝をついてOK。形が先。\n・腕立て：体は一直線、お腹に力を入れる\n・プランク：20秒から。腰を反らさない\n・できない日は回数を半分に\nコツ：「0回で終わる日」を作らないのが一番大事。", "pushup", Item.KARADA),
        Guide("ラジオ体操のコツ", "本気でやると、立派な全身運動。\n・伸ばす所はしっかり伸ばす\n・ジャンプは小さくてOK\n・朝やると体が目覚める\nコツ：動画に合わせて3分。準備いらずが強み。", "radio", Item.KARADA),
        Guide("ストレッチの順番", "ほぐすのは、固い所から。\n・首→肩→背中→腰→脚の順\n・1か所20秒、痛い手前で止める\n・お風呂上がりが一番伸びる\nコツ：反動はつけない。呼吸を止めない。", "stretch", Item.KARADA),
        Guide("首・肩のほぐし方", "こりは、ためる前に流す。\n・首をゆっくり大きく回す（左右3回ずつ）\n・肩を耳に近づけて、ストンと落とす\n・1時間に1回が目安\nコツ：スマホを見たあとにやると決めると忘れない。", "neckroll", Item.KARADA),
        Guide("湯船の入り方", "シャワーだけの日を、湯船の日に変える。\n・38〜40℃で10〜15分\n・肩までつかって深呼吸を3回\n・上がる前に足首だけ冷水も◎（無理はしない）\nコツ：スマホは持ち込まない。頭を空にする時間に。", "bath", Item.KARADA),
        Guide("水分の取り方", "のどが渇く前に、少しずつ。\n・朝起きてコップ1杯\n・1日1.5リットルが目安\n・食事と一緒だと無理なく増える\nコツ：水筒が見える場所にあると、自然と飲める。", "water", Item.KARADA),
        Guide("たんぱく質の目安", "筋肉の材料は、毎食少しずつ。\n・目安は体重×1.2g（70kgなら約84g）\n・卵・魚・肉・大豆をローテーション\n・朝に1品足すと届きやすい\nコツ：完璧より「毎食1品」。プロテインは補助でOK。", "protein", Item.KARADA),
        Guide("体重の見方", "数字は、1日ではなく流れで見る。\n・毎朝、トイレのあと・同じ服で\n・増えた日は「水分かも」で流す\n・比べるのは先週の自分と\nコツ：週の平均が下がっていれば勝ち。", "weigh", Item.KARADA),
        Guide("目の休め方", "遠くを見るだけで、目はリセットされる。\n・20分に1回、20秒遠くを見る\n・まばたきを意識して増やす\n・画面は目より少し下に\nコツ：窓の外の空が、いちばん手軽な休憩。", "eyes", Item.KARADA),
        Guide("寝る前1時間", "眠りの質は、夜の過ごし方で決まる。\n・照明を落として、画面を置く\n・湯船→軽いストレッチ→布団の順\n・明日の服を出しておくと朝も楽\nコツ：0時前に布団に入れたら、その日は勝ち。", "sleep_prep", Item.KARADA),
        Guide("朝の光", "起きたらカーテンを開ける。体内時計のリセットボタン。\n・曇りでも効果あり（外の光は強い）\n・ついでに深呼吸を3回\n・朝食とセットにすると続く\nコツ：目覚ましを止めたら、そのままカーテンへ。", "sky", Item.KARADA),
        // ---- みため ----
        Guide("爪と手", "手は顔と同じくらい見られている。\n・爪は短く、やすりで形を整える\n・洗ったあとは保湿までが1セット\n・ささくれは切らずにケア\nコツ：爪切りはお風呂上がりが割れにくい。", "nails", Item.MITAME),
        Guide("肌の保湿", "量より「毎日同じ手順」が効く。\n・洗顔はぬるま湯、こすらない\n・洗顔のあと1分以内に保湿\n・朝は日焼け止めまでが手順\nコツ：高いものより、続くもの。手順を固定する。", "skin", Item.MITAME),
        Guide("髪の整え方", "寝ぐせは、濡らして乾かし直すのが最短。\n・根元を濡らしてドライヤーで形を作る\n・整髪料は米粒ほどから、足りなければ足す\n・最後に冷風で固定\nコツ：つけすぎが一番の失敗。少なめから。", "hair", Item.MITAME),
        Guide("眉の整え方", "眉で顔の印象は大きく変わる。整えるのは「余分」だけ。\n・眉間の産毛を取る\n・下側のはみ出しを整える\n・長すぎる毛だけカット\nコツ：抜きすぎ注意。1週間に1回、明るい場所で。", "brow", Item.MITAME),
        Guide("姿勢", "耳と肩が縦に並ぶ位置が、正解。\n・壁に背中をつけて30秒、感覚を覚える\n・座るときは骨盤を立てる\n・目線は少し遠くに\nコツ：気づいたときに直す。その回数が姿勢を作る。", "posture", Item.MITAME),
        Guide("香りは控えめに", "近くでだけ分かるくらいが「整っている」。\n・香水は1プッシュ（手首か首筋）\n・つけるのは出かける30分前\n・汗のケアが先、香りは後\nコツ：自分で匂わないくらいが、他人にはちょうどいい。", "scent", Item.MITAME),
        Guide("歯と口元", "口元が清潔だと、笑顔に自信が出る。\n・夜はフロス→歯磨きの順\n・舌も軽くケア\n・磨く時間は2分が目安\nコツ：フロスは「1本だけ」でも始める価値あり。", "teeth", Item.MITAME),
        Guide("唇のケア", "唇は、乾燥する前に守る。\n・リップは朝と寝る前に\n・なめるのは逆効果（乾く）\n・水を飲むのもケアのうち\nコツ：枕元にリップを置くと忘れない。", "lips", Item.MITAME),
        Guide("靴の手入れ", "足元が綺麗な人は、信頼される。\n・帰ったらブラシでほこりを落とす\n・週1で汚れを拭く\n・同じ靴を連日履かない\nコツ：玄関にブラシがあると、習慣になる。", "shoes", Item.MITAME),
        Guide("服は前日に決める", "朝の迷いをゼロにする仕掛け。\n・寝る前に明日1式を出しておく\n・迷ったら「よく着る組み合わせ」で固定\n・靴と時計まで決めると完璧\nコツ：決断は夜の自分に任せて、朝は着るだけ。", "clothes", Item.MITAME),
        // ---- こころ ----
        Guide("瞑想の入り方", "静かにするコツは「呼吸を数える」だけ。\n・座って目を閉じる\n・吐く息を数える（1〜10を繰り返す）\n・雑念が来たら「戻る」が練習そのもの\nコツ：3分で十分。タイマーを使うと楽。", "meditation", Item.KOKORO),
        Guide("深呼吸のやり方", "3回で、心は落ち着く。\n・鼻から4秒吸う\n・口から8秒かけて吐く\n・これを3セット\nコツ：吐く方を長くするのがコツ。ソワソワしたらまずこれ。", "breath", Item.KOKORO),
        Guide("ありがとうの伝え方", "伝えた分だけ、関係が温まる。\n・「ありがとう＋何が嬉しかったか」をセットで\n・その日のうちに伝える\n・短くていい、LINEでもいい\nコツ：照れくさいときほど、短くサッと。", "thanks", Item.KOKORO),
        Guide("1行日記の書き方", "書くと、気持ちが整う。長さは1行でいい。\n・「今日よかったこと」を1つ\n・事実だけ書く（評価はいらない）\n・寝る前の2分で\nコツ：書けない日は「なし」と書いて完了にする。", "journal", Item.KOKORO),
        Guide("スマホとの距離", "通知はまとめて見る。集中は自分で守る。\n・通知は必要なものだけ残す\n・食事中は手の届かない場所へ\n・寝る1時間前は別室に\nコツ：「置く場所」を決めるのが一番効く。", "phone_off", Item.KOKORO),
        Guide("決めたことを守る", "小さく決めて、必ず守る。\n・約束は「できる大きさ」で決める\n・守れたら自分で認める\n・破れたら、次はもっと小さく\nコツ：守れた回数が、自信の正体。", "decide", Item.KOKORO),
        Guide("音楽で切り替える", "1曲で、気分は切り替わる。\n・「切り替え用」の1曲を決めておく\n・朝用／集中用／休息用に分ける\n・聴くタイミングを固定する\nコツ：曲を合図にすると、体が勝手に切り替わる。", "music", Item.KOKORO),
        Guide("お茶の時間", "温かい飲み物は、手軽な休息。\n・淹れる所作そのものが休憩\n・夕方以降はカフェイン控えめに\n・湯気で3回深呼吸\nコツ：マグカップをお気に入りにすると、時間が特別になる。", "tea", Item.KOKORO),
    )

    private fun guideScreen(): ScrollView = scrollPage { page ->
        // v0.15.0: no longer a tab — reached from the catalog, so it
        // carries its own way back.
        page.addView(ghostButton("‹ チャレンジにもどる") { showScreen(4) })
        page.addView(headingWithIcon("整え図鑑", "journal", 0x76EFDE), fullLp(16))
        // v0.14.0 (minimal pass): the two-sentence explainer under the
        // heading is gone — the shelf explains itself, and the text
        // repeated on every visit what the first visit taught.
        // v0.11.2: grouped by pillar (からだ／みため／こころ) — the same
        // order as everywhere else, so a page is findable at a glance.
        for (pillar in listOf(Item.KARADA, Item.MITAME, Item.KOKORO)) {
            page.addView(label(pillar, 17f, white, bold = true), fullLp(20))
            guides.withIndex().filter { it.value.pillar == pillar }.forEach { (i, g) ->
            val open = openGuide == i
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = card()
                setPadding(dp(16), dp(12), dp(16), dp(12))
                contentDescription = g.title
                ViewCompat.setStateDescription(this, if (open) "展開中" else "折りたたみ")
            }
            val head = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            head.addView(
                ChallengeIconView(this, g.icon, Drum.forPillar(g.pillar).tint),
                LinearLayout.LayoutParams(dp(30), dp(30)),
            )
            val guideTitle = label(g.title, 17f, ink, bold = true)
            guideTitle.setPadding(dp(10), 0, 0, 0)
            head.addView(guideTitle)
            head.addView(View(this), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            head.addView(label(if (open) "−" else "＋", 17f, subOnGlass, bold = true))
            box.addView(head)
            if (open) {
                box.addView(label(g.body, 15f, subOnGlass, sentence = true))
                // v0.11.2: reading turns into doing — the guide's challenge
                // can be set right here, so the page has a use, not just text.
                val item = MigakeruLogic.itemById(g.icon)
                if (item != null) {
                    val set = challengeSet()
                    val actionLp = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp(10) }
                    when {
                        item.id in set -> box.addView(
                            label("今日の分に入っている", 13f, goldText, bold = true), actionLp,
                        )
                        !MigakeruLogic.canAddToSet(item.id, set, slotCount()) -> box.addView(
                            lightButton("入れ替える") { chooseReplacement(item) }, actionLp,
                        )
                        else -> box.addView(lightButton("今日の分にする") {
                            saveChallengeSet(set + item.id)
                            Toast.makeText(this, "「${item.label}」を今日の分にしたよ", Toast.LENGTH_SHORT).show()
                            showScreen(5)
                        }, actionLp)
                    }
                }
            }
            pressable(box)
            box.setOnClickListener {
                openGuide = if (open) -1 else i
                showScreen(5)
            }
            page.addView(box, fullLp(12))
            }
        }
    }

    // ---------- わたし ----------

    /**
     * v0.15.0: the profile — what used to be the personal half of the
     * old わたし screen (goal, health link, sky switch, privacy,
     * wipe). Reached from the 鏡's profile button; statistics stayed
     * on the 鏡 itself.
     */
    private fun pillarBalanceCard(
        doneAll: Set<String>,
        customs: List<MigakeruLogic.CustomChallenge>,
    ): View {
        val stats = MigakeruLogic.pillarBreakdown(doneAll, customs)
        val total = stats.sumOf { it.count }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card()
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        box.addView(label("3柱バランス", 17f, ink, bold = true))
        for (stat in stats) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(10), 0, 0)
            }
            val head = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            head.addView(label(stat.pillar, 13f, ink, bold = true))
            head.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            val pct = if (total > 0) Math.round(stat.ratio * 100f) else 0
            head.addView(label("${stat.count} 回（$pct%）", 13f, subOnGlass))
            row.addView(head)

            val track = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                background = GradientDrawable().apply {
                    setColor(Color.argb(40, 255, 255, 255))
                    cornerRadius = dp(4).toFloat()
                }
            }
            val fillWeight = stat.ratio.coerceIn(0f, 1f)
            val barColor = when (stat.pillar) {
                Item.KARADA -> Color.rgb(0xFF, 0x70, 0x43)
                Item.MITAME -> Color.rgb(0xEC, 0x40, 0x7A)
                else -> Color.rgb(0x26, 0xC6, 0xDA)
            }
            if (fillWeight > 0f) {
                val fill = View(this).apply {
                    background = GradientDrawable().apply {
                        setColor(barColor)
                        cornerRadius = dp(4).toFloat()
                    }
                }
                track.addView(fill, LinearLayout.LayoutParams(0, dp(8), fillWeight))
            }
            if (fillWeight < 1f) {
                track.addView(View(this), LinearLayout.LayoutParams(0, dp(8), 1f - fillWeight))
            }
            val trackLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)).apply {
                topMargin = dp(4)
            }
            row.addView(track, trackLp)
            box.addView(row)
        }
        box.addView(
            label(MigakeruLogic.pillarBalanceHint(stats), 13f, paleBlue, sentence = true),
            fullLp(10),
        )
        return box
    }

    internal fun userGoal(): String {
        val saved = MigakeruLogic.sanitizeUserGoal(prefs.getString("user_goal", "").orEmpty())
        return saved.ifEmpty { MigakeruLogic.DEFAULT_USER_GOAL }
    }

    internal fun saveUserGoal(rawGoal: String, focus: String?) {
        val clean = MigakeruLogic.sanitizeUserGoal(rawGoal)
        val editor = prefs.edit()
        if (clean.isEmpty() || clean == MigakeruLogic.DEFAULT_USER_GOAL) {
            editor.remove("user_goal")
        } else {
            editor.putString("user_goal", clean)
        }
        editor.putString("ob_focus", focus.orEmpty())
        editor.apply()
    }

    private fun showEditGoalDialog() {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val goalInput = EditText(this).apply {
            hint = MigakeruLogic.DEFAULT_USER_GOAL
            setText(prefs.getString("user_goal", "").orEmpty())
            setSingleLine(true)
        }
        form.addView(goalInput)

        val focusHeader = TextView(this).apply {
            text = "いまの重心（カタログの上位に並びます）"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(12), 0, dp(4))
        }
        form.addView(focusHeader)
        val currentFocus = prefs.getString("ob_focus", null)?.takeIf { it.isNotEmpty() }
        val options = listOf(null to "指定なし", Item.KARADA to Item.KARADA, Item.MITAME to Item.MITAME, Item.KOKORO to Item.KOKORO)
        val group = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        options.forEach { (value, labelText) ->
            val rb = RadioButton(this).apply {
                id = View.generateViewId()
                text = labelText
                tag = value
                isChecked = value == currentFocus
            }
            group.addView(rb)
        }
        form.addView(group)

        AlertDialog.Builder(this)
            .setTitle("目標と重心を編集")
            .setView(form)
            .setNegativeButton("やめる", null)
            .setPositiveButton("保存する") { _, _ ->
                val chosenFocus = (0 until group.childCount)
                    .map { group.getChildAt(it) as RadioButton }
                    .firstOrNull { it.isChecked }?.tag as? String
                saveUserGoal(goalInput.text?.toString().orEmpty(), chosenFocus)
                Toast.makeText(this, "目標を保存したよ", Toast.LENGTH_SHORT).show()
                showScreen(6)
            }
            .show()
    }

    private fun profileScreen(): ScrollView = scrollPage { page ->
        page.addView(ghostButton("‹ 鏡にもどる") { showScreen(1) })
        page.addView(headingWithIcon("プロフィール", "ui_locker", 0xFF98B3), fullLp(16))

        page.addView(label("目標", 17f, white, bold = true), fullLp(8))
        val goalCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card()
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        goalCard.addView(label(userGoal(), 15f, ink, bold = true, sentence = true))
        val focus = prefs.getString("ob_focus", null)?.takeIf { it.isNotEmpty() }
        if (focus != null) {
            goalCard.addView(label("重心は「$focus」。", 13f, subOnGlass), fullLp(6))
        }
        goalCard.addView(ghostButton("目標・重心を編集する") { showEditGoalDialog() }, fullLp(10))
        page.addView(goalCard, fullLp(8))

        // v0.11.0: Health Connect linkage (read-only auto-check).
        page.addView(label("ヘルスケア連携", 17f, white, bold = true), fullLp(24))
        val hcCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card()
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        when {
            hcLinked() -> {
                val status = when {
                    !hcSource.isAvailable() -> "Health Connect に接続できません"
                    healthSyncPending -> "同期待ち。データが取れるまで、その日のポイントはまだ確定しない"
                    healthPermissionMissing -> "読み取りが許可されていません。タップで記録できます"
                    else -> "連携中。Androidで許可された項目を読み取り、対応するチャレンジを自動チェックします"
                }
                hcCard.addView(label(status, 15f, ink, sentence = true))
                hcCard.addView(ghostButton("再試行") { refreshDate() }, fullLp(12))
                hcCard.addView(ghostButton("許可を見直す") { requestHealthPermissions() }, fullLp(12))
                hcCard.addView(ghostButton("連携をやめる") { disconnectHealth() }, fullLp(12))
            }
            !hcSource.isAvailable() -> {
                hcCard.addView(label("この端末では Health Connect が使えないみたい。タップ記録だけで大丈夫。", 15f, ink, sentence = true))
            }
            else -> {
                hcCard.addView(label("歩数や運動のデータとつなぐと、できたチャレンジが自動でチェックされる。読み取りだけ、任意。", 15f, ink, sentence = true))
                hcCard.addView(primaryButton("ヘルスケアと連携する") { requestHealthPermissions() }, fullLp(12))
            }
        }
        page.addView(hcCard, fullLp(12))
        page.addView(label("今日の空", 17f, white, bold = true), fullLp(24))
        if (skyEnabled()) {
            if (!skyPermissionGranted()) {
                page.addView(ghostButton("位置情報の許可を見直す") { enableSky() }, fullLp(8))
            }
            page.addView(ghostButton("天気を停止する") {
                turnOffSky()
                showScreen(6)
            }, fullLp(8))
        } else {
            page.addView(ghostButton("天気を使う") { enableSky() }, fullLp(8))
        }
        // v0.16.0: on-device AI diagnostics — the guide's 3-piece
        // set. This is the ONLY place the model can be downloaded;
        // the normal flow never starts a download on its own.
        // v0.16.1: the async completions below re-render only while
        // the profile is showing — currentTab holds the SCREEN index
        // (6 here), not the owning tab. Checking == 1 here froze the
        // card on 「確認中...」 on real devices.
        page.addView(label("相棒のひとこと", 17f, white, bold = true), fullLp(24))
        val aiCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card()
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        aiCard.addView(
            label(
                aiDiagMessage
                    ?: "対応した端末では、相棒のひとことを端末の中のAIが書くことがある。任意で、失敗しても今まで通りの文句が出る。",
                15f, ink,
            ),
        )
        if (aiBusy) {
            aiCard.addView(label("確認中…", 13f, subOnGlass), fullLp(8))
        } else if (!aiDetailsOpen) {
            aiCard.addView(ghostButton("くわしく見る") {
                aiDetailsOpen = true
                showScreen(6)
            }, fullLp(12))
        } else {
            aiCard.addView(ghostButton("状態を確認") {
                aiBusy = true
                showScreen(6)
                aiScope.launch {
                    val d = runCatching { aiEngine.diagnose() }.getOrNull()
                    aiBusy = false
                    aiDiagMessage = when (d?.status) {
                        AiStatus.AVAILABLE -> "いま使える状態。相棒のひとことは端末AIが書くことがある。"
                        AiStatus.NEEDS_DOWNLOAD -> "モデルがまだ端末にない。「モデルを準備」で入れられる（大きいのでWi-Fi推奨）。"
                        AiStatus.DOWNLOADING -> "モデルをダウンロード中みたい。少し待ってから確認して。"
                        AiStatus.UNAVAILABLE -> "この端末では端末AIは使えない。今まで通りの文句で大丈夫。"
                        else -> "状態を確認できなかった。生成だけ試す手もあるので、「生成を試す」を押してみて。"
                    }
                    aiDiagDetail = d?.detail?.takeIf { it.isNotEmpty() }
                    if (currentTab == 6) showScreen(6)
                }
            }, fullLp(12))
            aiCard.addView(ghostButton("モデルを準備") {
                aiBusy = true
                aiDiagMessage = "モデルの準備中…"
                showScreen(6)
                aiScope.launch {
                    val ok = runCatching {
                        aiEngine.prepareModel { progress ->
                            if (aiDiagMessage != progress) {
                                aiDiagMessage = progress
                                if (currentTab == 6) showScreen(6)
                            }
                        }
                    }.getOrDefault(false)
                    aiBusy = false
                    aiDiagMessage = if (ok) {
                        "モデルの準備ができた。次に今日の画面を開いたときから、端末AIのひとことが出ることがある。"
                    } else {
                        "モデルの準備ができなかった。電波のいい場所で、もう一度試してみて。"
                    }
                    aiDiagDetail = aiEngine.lastErrorDetail.takeIf { it.isNotEmpty() }
                    if (currentTab == 6) showScreen(6)
                }
            }, fullLp(12))
            aiCard.addView(ghostButton("生成を試す") {
                aiBusy = true
                showScreen(6)
                aiScope.launch {
                    val sample = runCatching { aiEngine.verifyGeneration() }.getOrNull()
                    aiBusy = false
                    aiDiagMessage = if (sample != null) {
                        "生成できた：「$sample」"
                    } else {
                        "生成はできなかった。対応していない端末では、ずっと今まで通りの文句になる。"
                    }
                    aiDiagDetail = aiEngine.lastErrorDetail.takeIf { it.isNotEmpty() }
                    if (currentTab == 6) showScreen(6)
                }
            }, fullLp(12))
            aiCard.addView(ghostButton("閉じる") {
                aiDetailsOpen = false
                showScreen(6)
            }, fullLp(12))
        }
        aiDiagDetail?.let {
            aiCard.addView(label("詳細：$it", 13f, subOnGlass), fullLp(8))
        }
        page.addView(aiCard, fullLp(12))

        val reminder = headingWithIcon("リマインダー通知", "ui_switch", 0x76EFDE, 17f)
        page.addView(reminder, fullLp(24))
        val remCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card()
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        if (ReminderScheduler.isEnabled(prefs)) {
            val timeLabel = ReminderScheduler.formatTime(
                ReminderScheduler.hour(prefs),
                ReminderScheduler.minute(prefs),
            )
            remCard.addView(label("毎日 $timeLabel にお知らせ（未完了がある日だけ）", 15f, ink, bold = true, sentence = true))
            remCard.addView(ghostButton("時刻を変える") { showReminderTimePicker() }, fullLp(12))
            remCard.addView(ghostButton("リマインダーをオフにする") { disableReminder() }, fullLp(8))
        } else {
            remCard.addView(label("毎日決まった時間に、未完了のチャレンジをそっとお知らせします。全部終わっている日は通知しません。", 15f, ink, sentence = true))
            remCard.addView(primaryButton("リマインダーをオンにする") { requestReminderOrEnable() }, fullLp(12))
        }
        page.addView(remCard, fullLp(12))

        page.addView(ghostButton("プライバシーポリシー") {
            startActivity(Intent(this, PermissionsRationaleActivity::class.java))
        }, fullLp(12))

        page.addView(ghostButton("記録をすべて消す") {
            AlertDialog.Builder(this)
                .setTitle("記録をすべて消しますか？")
                .setMessage("完了・ポイント・卒業の記録、一言メモ、設定を消し、初回案内から始めます。戻せません。")
                .setNegativeButton("やめる", null)
                .setPositiveButton("消す") { _, _ ->
                    healthSync?.cancel()
                    skyJob?.cancel()
                    aiScope.coroutineContext.cancelChildren()
                    buddyAiAttempted.clear()
                    aiBusy = false
                    aiDiagMessage = null
                    aiDiagDetail = null
                    ReminderScheduler.cancel(this)
                    healthSyncPending = false
                    healthPermissionMissing = false
                    skyError = null
                    prefs.edit().clear().apply()
                    journalOpenKey = null
                    journalDrafts.clear()
                    scrollY.clear()
                    weekOffset = 0
                    roofDaysAgo = 0
                    selectedDrum = Drum.MOON
                    openGuide = -1
                    currentTab = 0
                    mainShown = false
                    obPage = 0
                    obFocus = null
                    aiDetailsOpen = false
                    Toast.makeText(this, "全部消したよ", Toast.LENGTH_SHORT).show()
                    showOnboarding()
                }
                .show()
        }, fullLp(24))
        // Version comes from the package itself so this label never goes stale.
        val versionName = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull() ?: ""
        page.addView(label("ミガケル v$versionName", 13f, paleBlue), fullLp(12))
    }
}
