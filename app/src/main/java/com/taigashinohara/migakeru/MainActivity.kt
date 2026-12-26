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
import android.os.SystemClock
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.view.ViewCompat
import androidx.core.view.doOnNextLayout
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
    // 色は意味で使い分ける（docs/ART_DIRECTION.md「色の役割」）。
    // 珊瑚・ミント・金は Drum.tint だけが持ち、カテゴリと「できた」を示す。
    // 操作・選択・見出し・得点は、ここにある温白と淡い青の明るさで分ける。
    private val navy by lazy { getColor(R.color.navy) }
    private val navyLight by lazy { getColor(R.color.navy_light) }
    private val surface by lazy { getColor(R.color.surface) }
    private val line by lazy { getColor(R.color.line) }
    private val ink by lazy { getColor(R.color.ink) }
    private val subOnGlass by lazy { getColor(R.color.sub_on_glass) }
    private val paleBlue by lazy { getColor(R.color.pale_blue) }
    private val muted by lazy { getColor(R.color.muted) }
    private val emptyLine by lazy { getColor(R.color.empty_line) }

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
    private var healthAccess: HealthAccess? = null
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

    // Initial suggestions stay private to the setup screen until the user starts.
    private var obPage = 0
    private var obFocus: String? = null
    private var obSelected: Set<String>? = null
    private lateinit var obContainer: FrameLayout
    private lateinit var obDots: LinearLayout
    private lateinit var obBackBtn: Button
    private lateinit var obSkipBtn: Button
    private val breaks by lazy { HabitBreaks(prefs) }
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
            obSelected = state.getStringArray("onboarding_selected")?.toSet()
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
        outState.putStringArray("onboarding_selected", obSelected?.toTypedArray())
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
        if (!mainShown) return
        if (changed) {
            ReminderScheduler.dismiss(this)
            roofDaysAgo = 0
            weekOffset = 0
            healthSync?.cancel()
            skyJob?.cancel()
        }
        if (isSettled(today)) {
            if (changed) showScreen(currentTab)
            return
        }
        applyOpenGoal(today)
        val settled = refreshProgress(today)
        if (changed || settled) showScreen(currentTab) else refreshClock()
        maybeFetchSky()
    }

    // View listeners capture the date that was displayed. Discard a stale
    // tap if the date changes before a system broadcast or resume arrives.
    private fun isCurrentDate(date: LocalDate): Boolean {
        if (date == today()) return !isSettled(date)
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
        page.addView(label("うまく開けなかった。", 24f, ink, bold = true, sentence = true))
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
                    setTextColor(ink)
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
        if (!prefs.contains("habit_rules_from")) {
            // Keep deductions already finalized by older versions unchanged.
            prefs.edit().putString("habit_rules_from", (settledUntil()?.plusDays(1) ?: displayedDate).toString()).apply()
        }
        if (ReminderScheduler.isEnabled(prefs)) ReminderScheduler.syncFromPrefs(this, now())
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
                setStroke(dp(1), line)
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
            IconTextButton(this).apply {
                text = name
                textSize = 15f
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                compoundDrawablePadding = dp(8)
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
        if (hcLinked() && !isSettled(displayedDate)) refreshProgress(displayedDate)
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
        if (isSettled(date)) return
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
        if (itemId != MigakeruLogic.OPEN_GOAL_ID) ReminderScheduler.dismiss(this)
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
        if (isSettled(today) || id !in challengeSet()) return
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

    private fun healthLinkedFrom(): LocalDate? = prefs.getString("hc_linked_from", null)
        ?.let { runCatching { LocalDate.parse(it, dateFmt) }.getOrNull() }

    // Remember a gap in coverage even after a later grant or disconnect. Manual
    // completions still earn points and count toward the weekly target as usual.
    private fun healthExemptions(date: LocalDate): Set<String> {
        val gaps = prefs.getStringSet("hc_exemptions", null) ?: return emptySet()
        return HealthConnectSource.autoChallengeIds.filterTo(mutableSetOf()) { "$it@$date" in gaps }
    }

    private fun healthEntryNote(id: String, date: LocalDate): String? {
        if (id !in HealthConnectSource.autoChallengeIds) return null
        val access = healthAccess
        val metric = HealthConnectSource.metric(id)
        return when {
            access != null && id in access.unsupported -> "${metric}は手動で記録（端末非対応）。今日は減点なし"
            access != null && id in access.denied -> "${metric}は手動で記録（未許可）。今日は減点なし。鏡のプロフィールで許可を確認できます"
            id in healthExemptions(date) -> "今日は減点なし。タップで記録できます"
            hcLinked() && healthSyncPending && access == null -> "接続待ち。タップで手動記録できます"
            else -> null
        }
    }

    private fun healthStatus(): String {
        val access = healthAccess ?: return if (healthSyncPending) {
            "Health Connect に接続できません。今日は手動で記録できます"
        } else "読み取りの許可を確認中です"
        fun metrics(ids: Set<String>) = ids.joinToString("・") { HealthConnectSource.metric(it) }
        val automatic = HealthConnectSource.autoChallengeIds - access.manual
        return listOfNotNull(
            if (automatic.isNotEmpty()) "自動チェック　${metrics(automatic)}" else null,
            if (access.denied.isNotEmpty()) "手動（未許可）　${metrics(access.denied)}" else null,
            if (access.unsupported.isNotEmpty()) "手動（端末非対応）　${metrics(access.unsupported)}" else null,
            if (access.manual.isNotEmpty()) "自動で確認できない項目は減点しません。「今日」の行をタップして記録できます。" else null,
            if (healthSyncPending) "同期待ち。その日のポイントはまだ確定しません" else null,
        ).joinToString("\n")
    }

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
        if (isSettled(date)) return false
        val wanted = autoCandidates(date) intersect ids
        if (wanted.isEmpty()) return false
        if (date == today()) ReminderScheduler.dismiss(this)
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
        val linkedFrom = healthLinkedFrom()
        val session = withTimeoutOrNull(10_000L) { openHealthSession() }
        val access = session?.access
        val gaps = mutableSetOf<String>()
        val retryDay = prefs.getString("hc_retry_day", null)
            ?.let { runCatching { LocalDate.parse(it, dateFmt) }.getOrNull() }
        var changed = false

        suspend fun read(date: LocalDate): HealthDayRead {
            if (isSettled(date) || (linkedFrom != null && date < linkedFrom)) return HealthDayRead()
            val manual = access?.manual.orEmpty()
            if (manual.isNotEmpty()) {
                for (id in setForDate(date)) if (id in manual) gaps.add("$id@$date")
            }
            val candidates = autoCandidates(date) - manual
            if (candidates.isEmpty()) return HealthDayRead()
            val result = withTimeoutOrNull(10_000L) { session?.read(date, candidates) }
                ?: HealthDayRead(failed = candidates)
            currentCoroutineContext().ensureActive()
            if (hcLinked() && today == today() && !isSettled(today)) {
                changed = mergeAutoDone(date, result.completed) || changed
            }
            return result
        }

        var through = start
        val yesterday = today.minusDays(1)
        var waiting = false
        var failedRead = false
        for (index in 0 until MAX_SETTLEMENT_DAYS) {
            val date = through.plusDays(1)
            if (date.isAfter(yesterday)) break
            val result = read(date)
            val unresolved = autoCandidates(date)
            // Overnight sources can publish the previous day's data late.
            // A successful empty read for an older day can be settled.
            val failed = result.failed intersect unresolved
            // Allow a retry on a later day. An unavailable provider must not
            // freeze the ledger indefinitely or turn an unknown into a miss.
            if (failed.isNotEmpty() && (date == yesterday || retryDay == null || retryDay >= today)) {
                failedRead = true
                waiting = true
                break
            }
            failed.mapTo(gaps) { "$it@$date" }
            if (date == yesterday && result.missing.any { it in unresolved }) {
                waiting = true
                break
            }
            through = date
        }

        // An older pending day must not delay recent automatic checks.
        if (waiting && through.plusDays(1).isBefore(yesterday)) read(yesterday)
        val todaysRead = read(today)
        currentCoroutineContext().ensureActive()
        if (!hcLinked() || today != today()) return
        if (!isSettled(today)) {
            val previous = prefs.getStringSet("hc_exemptions", emptySet()).orEmpty()
            val editor = prefs.edit()
            if (gaps.any { it !in previous }) {
                editor.putStringSet("hc_exemptions", previous + gaps)
                changed = true
            }
            if (failedRead) editor.putString("hc_retry_day", today.toString()) else editor.remove("hc_retry_day")
            editor.apply()
        }
        val settled = settlePastDays(through)
        val pending = waiting || session == null || todaysRead.failed.isNotEmpty()
        val statusChanged = healthSyncPending != pending || healthAccess != access
        healthSyncPending = pending
        healthAccess = access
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
        try {
            val intent = hcSource.permissionContract().createIntent(this, requested)
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_HC_PERMISSIONS)
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(this, "Health Connect の設定から許可を確認してください", Toast.LENGTH_LONG).show()
        }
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
        } else if (hcLinked()) {
            healthSync?.cancel()
            refreshDate()
            Toast.makeText(this, "許可のない項目は手動で記録できます", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "許可されなかったから、連携はお休み", Toast.LENGTH_SHORT).show()
        }
        if (mainShown) showScreen(currentTab)
    }

    private fun disconnectHealth() {
        healthSync?.cancel()
        healthSyncPending = false
        healthAccess = null
        // Stopping a sync must not silently settle the unverified backlog
        // as failures. Manual-only schedules resume the following day.
        val today = today()
        val first = settledUntil()?.plusDays(1) ?: today
        var day = maxOf(first, healthLinkedFrom() ?: first)
        val gaps = prefs.getStringSet("hc_exemptions", emptySet()).orEmpty().toMutableSet()
        while (day <= today) {
            autoCandidates(day).mapTo(gaps) { "$it@$day" }
            day = day.plusDays(1)
        }
        prefs.edit().putBoolean("hc_linked", false).remove("hc_linked_from")
            .remove("hc_retry_day").putStringSet("hc_exemptions", gaps).apply()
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
        if (isSettled(today())) return null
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
        if (isSettled(today())) return
        val active = customChallenges()
        val item = active.firstOrNull { it.id == id } ?: return
        if (doneSet().any { it.startsWith("$id@") }) {
            val archived = MigakeruLogic.serializeCustom(item.copy(label = "削除済み"))
            val old = prefs.getStringSet("ch_archive", emptySet()).orEmpty()
            prefs.edit().putStringSet("ch_archive", old + archived).apply()
        }
        val updated = active.filterNot { it.id == id }
        saveCustomChallenges(updated)
        if (updated.isEmpty() && prefs.getString("catalog_genre", "") == "custom") {
            prefs.edit().remove("catalog_genre").apply()
        }
        val currentSet = challengeSet()
        if (id in currentSet) saveChallengeSet(currentSet - id)
        saveChallengeSchedule(id, MigakeruLogic.ChallengeSchedule.Daily)
    }

    private fun confirmDeleteCustom(item: Item) {
        confirmSetChange(item, delete = true)
    }

    private fun showCreateCustomDialog() {
        var date = today()
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(12), dp(24), dp(4))
        }
        val maxLength = MigakeruLogic.CUSTOM_LABEL_MAX_LENGTH
        form.addView(fieldLabel("名前（${maxLength}文字まで）").apply { setPadding(0, 0, 0, dp(4)) })
        val nameInput = inputField("例：英語を15分勉強する", "").apply { setSingleLine(true) }
        form.addView(nameInput)

        form.addView(fieldLabel("カテゴリ"))
        val pillars = listOf(Item.KARADA, Item.MITAME, Item.KOKORO)
        val pillarGroup = RadioGroup(this).apply {
            orientation = if (tightChoices) RadioGroup.VERTICAL else RadioGroup.HORIZONTAL
        }
        pillars.forEachIndexed { idx, p ->
            pillarGroup.addView(
                choice(p, p, idx == 0),
                if (tightChoices) fullLp(0) else LinearLayout.LayoutParams(0, -2, 1f),
            )
        }
        form.addView(pillarGroup)

        form.addView(fieldLabel("ポイント（続けやすさの目安）"))
        val ptGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        (1..5).forEach { pt ->
            ptGroup.addView(
                choice("$pt", pt, pt == 2).apply { contentDescription = "$pt pt" }, LinearLayout.LayoutParams(0, -2, 1f),
            )
        }
        form.addView(ptGroup)

        form.addView(fieldLabel("頻度"))
        val presets = MigakeruLogic.SCHEDULE_PRESETS
        val freqGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        presets.forEachIndexed { idx, (label, _) ->
            freqGroup.addView(choice(label, idx, idx == 0))
        }
        form.addView(freqGroup)

        val scroll = ScrollView(this).apply { addView(form) }
        val dialog = AlertDialog.Builder(this)
            .setTitle("オリジナル習慣をつくる")
            .setView(scroll)
            .setNegativeButton("やめる", null)
            .setPositiveButton("作成する", null)
            .show()
        // 標準の肯定ボタンは入力エラーでも閉じるので、保存できたときだけ閉じる。
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = nameInput.text.toString().trim()
            if (name.isEmpty() || name.length > maxLength) {
                scroll.scrollTo(0, 0)
                nameInput.requestFocus()
                nameInput.error = if (name.isEmpty()) "習慣の名前を入力してください" else "${maxLength}文字以内で入力してください"
                return@setOnClickListener
            }
            if (!isCurrentDate(date)) {
                date = today()
                dialog.setTitle(if (isSettled(date)) "集計済みの日です。端末の日付を確認してください"
                    else "日付が変わりました。内容を再確認してください")
                return@setOnClickListener
            }
            fun RadioGroup.selectedTag() = findViewById<RadioButton>(checkedRadioButtonId)?.tag
            val pillar = pillarGroup.selectedTag() as? String ?: Item.KARADA
            val points = ptGroup.selectedTag() as? Int ?: 2
            val schedule = presets[freqGroup.selectedTag() as? Int ?: 0].second
            val created = addCustomChallenge(pillar, name, points, schedule) ?: return@setOnClickListener
            dialog.dismiss()
            prefs.edit().putString("catalog_genre", "custom").apply()
            scrollY[4] = 0
            showScreen(4)
            if (created.id in challengeSet()) {
                Toast.makeText(this, "「${created.label}」を予定に追加しました", Toast.LENGTH_SHORT).show()
            } else {
                AlertDialog.Builder(this)
                    .setTitle("習慣を保存しました")
                    .setMessage("「${created.label}」\n\n枠がいっぱいで、まだ予定に入っていません。あとから「作った習慣」で選べます。")
                    .setNegativeButton("あとで", null)
                    .setPositiveButton("入れ替える") { _, _ ->
                        if (isCurrentDate(date)) chooseReplacement(created.toItem())
                    }
                    .show()
            }
        }
    }

    /** The user's current challenge set, in catalog order (custom items last). */
    private fun challengeSet(): List<String> {
        val order = MigakeruLogic.CATALOG.mapIndexed { idx, item -> item.id to idx }.toMap()
        return (prefs.getStringSet("ch_set", null) ?: emptySet())
            .sortedWith(compareBy({ order[it] ?: Int.MAX_VALUE }, { it }))
    }

    // SharedPreferences sets are replaced on save. Index each snapshot once,
    // including when reconstructing several weeks of past schedules.
    private var historyRows: Set<String>? = null
    private val historyIndex = java.util.TreeMap<LocalDate, List<String>>()

    private fun challengeHistory(): java.util.NavigableMap<LocalDate, List<String>> {
        val rows = prefs.getStringSet("ch_history", emptySet()).orEmpty()
        if (rows !== historyRows) {
            historyIndex.clear()
            for (entry in rows) {
                val date = runCatching { LocalDate.parse(entry.substringBefore(":", ""), dateFmt) }.getOrNull() ?: continue
                historyIndex[date] = entry.substringAfter(":", "").split(",").filter { it.isNotEmpty() }
            }
            historyRows = rows
        }
        return historyIndex
    }

    /** User-configured schedule overrides (id -> ChallengeSchedule). */
    private fun challengeSchedules(): Map<String, MigakeruLogic.ChallengeSchedule> =
        (prefs.getStringSet("ch_schedules", emptySet()) ?: emptySet()).mapNotNull { entry ->
            val id = entry.substringBefore("=", "")
            val raw = entry.substringAfter("=", "")
            if (id.isEmpty()) return@mapNotNull null
            MigakeruLogic.parseSchedule(raw)?.let { id to it }
        }.toMap()

    private fun saveChallengeSchedule(id: String, schedule: MigakeruLogic.ChallengeSchedule, commit: Boolean = false) {
        if (isSettled(today())) return
        ReminderScheduler.dismiss(this)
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
        if (isSettled(today)) return
        breaks.change(challengeSet() - ids.toSet(), today, null)
        ReminderScheduler.dismiss(this)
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
        challengeHistory().floorEntry(date)?.value.orEmpty()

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

    private fun isSettled(day: LocalDate) = settledUntil()?.let { day <= it } == true

    private fun dailyPlan(
        ids: List<String>,
        date: LocalDate,
        records: Set<String>,
        schedules: Map<String, MigakeruLogic.ChallengeSchedule>,
    ): HabitPlan {
        if (date.toString() < prefs.getString("habit_rules_from", "").orEmpty()) {
            return HabitPlan.forDate(ids, date, schedules, emptySet(), emptySet()) { false }
        }
        val unverified = healthExemptions(date).filterTo(mutableSetOf()) { "$it@$date" !in records }
        return HabitPlan.forDate(ids, date, schedules, breaks.on(date), unverified) { id ->
            val frequency = MigakeruLogic.scheduleOf(id, schedules)
            (1 until date.dayOfWeek.value).any { offset ->
                val earlier = date.minusDays(offset.toLong())
                id !in setForDate(earlier) ||
                    MigakeruLogic.scheduleOf(id, scoring.on(earlier).schedules) != frequency ||
                    id in breaks.on(earlier) ||
                    (id in healthExemptions(earlier) && "$id@$earlier" !in records)
            }
        }
    }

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
            val doneIds = completionsOn(day, allDone)
            val policy = scoring.on(day)
            val plan = dailyPlan(set, day, allDone, policy.schedules)
            score += MigakeruLogic.dayEarned(set, doneIds, skyBonusFor(day), customs) -
                policy.misses(set - plan.exempt, doneIds, day, allDone)
            val outcome = MigakeruLogic.evaluateSettledDay(set, doneIds, day, allDone, policy.schedules, plan.exempt)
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
        if (!isCurrentDate(date) || skyBonusFor(date) != null || id in challengeSet()) return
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
        ReminderScheduler.dismiss(this)
        ReminderScheduler.ensureChannel(this)
        ReminderScheduler.schedule(this, hour, minute, now())
        Toast.makeText(this, "日別の予定が残っている日は ${ReminderScheduler.formatTime(hour, minute)} にお知らせします", Toast.LENGTH_SHORT).show()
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

    private val surfaceRadius get() = dp(14).toFloat()

    /** [selected] は選択中・セット中。色を足さず、温白の枠で示す。 */
    private fun card(selected: Boolean = false) = GradientDrawable().apply {
        setColor(surface)
        cornerRadius = surfaceRadius
        setStroke(dp(if (selected) 2 else 1), if (selected) ink else line)
    }

    /** Input surface, dark glass (canonical input face 22% -> 18%); focus edge is set by the caller. */
    private fun inputSurface(focused: Boolean): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(Color.argb(56, 255, 255, 255), Color.argb(46, 255, 255, 255)),
    ).apply {
        cornerRadius = surfaceRadius
        if (focused) setStroke(dp(2), ink) else setStroke(dp(1), Color.argb(90, 255, 255, 255))
    }

    /** 1行の入力欄。画面でもダイアログでも同じ見た目にする。 */
    private fun inputField(hint: String, value: String) = EditText(this).apply {
        this.hint = hint
        textSize = 15f
        setText(value)
        setTextColor(ink)
        setHintTextColor(subOnGlass)
        background = inputSurface(false)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        minimumHeight = dp(48)
        setOnFocusChangeListener { v, hasFocus -> v.background = inputSurface(hasFocus) }
    }

    /** 2行ある候補どうしがくっついて読めないので、間を空ける。 */
    private fun AlertDialog.spaceItems() = listView?.run {
        divider = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
        dividerHeight = dp(12)
    }

    /** 入力ダイアログの項目名。 */
    private fun fieldLabel(text: String) = label(text, 13f, subOnGlass, bold = true, sentence = true).apply {
        setPadding(0, dp(16), 0, dp(4))
    }

    private fun choice(text: CharSequence, value: Any?, checked: Boolean) = RadioButton(this).apply {
        id = View.generateViewId()
        this.text = text
        tag = value
        textSize = 15f
        setTextColor(ink)
        minimumHeight = dp(48)
        isChecked = checked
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

    private fun icon(kind: UiIcon.Kind, color: Int = paleBlue, size: Int = 20) = UiIcon(kind, color, dp(size))

    private fun iconView(kind: UiIcon.Kind, color: Int = paleBlue, size: Int = 24) = ImageView(this).apply {
        setImageDrawable(icon(kind, color, size))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** 文字を出さないボタン。読み上げと長押しでは [description] が出る。 */
    private fun iconButton(
        kind: UiIcon.Kind, description: String, quiet: Boolean = false, onClick: () -> Unit,
    ) = ImageButton(this).apply {
        setImageDrawable(icon(kind, ink, 20))
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = description
        tooltipText = description
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        background = if (quiet) null else outlined()
        pressable(this)
        setOnClickListener { onClick() }
    }

    /** 規則や内訳は、必要なときだけここから開く。 */
    private fun infoButton(title: String, body: String) = iconButton(UiIcon.Kind.INFO, "${title}の説明", quiet = true) {
        AlertDialog.Builder(this).setTitle(title).setMessage(body).setPositiveButton("閉じる", null).show()
    }

    private fun outlined() = GradientDrawable().apply {
        cornerRadius = surfaceRadius
        setColor(0x10FFFFFF)
        setStroke(dp(1), 0x66FFFFFF)
    }

    private fun actionButton(text: String, color: Int, icon: UiIcon.Kind?, onClick: () -> Unit) = IconTextButton(this).apply {
        this.text = text
        textSize = 15f
        setTextColor(color)
        minimumHeight = dp(48)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        if (icon != null) {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            compoundDrawablePadding = dp(8)
            setCompoundDrawablesRelativeWithIntrinsicBounds(icon(icon, color, 18), null, null, null)
        }
        pressable(this)
        setOnClickListener { onClick() }
    }

    /** 画面で一番進んでほしい操作。塗りの温白はこれだけ。 */
    private fun primaryButton(text: String, icon: UiIcon.Kind? = null, onClick: () -> Unit) =
        actionButton(text, navy, icon, onClick).apply {
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                setColor(ink)
                cornerRadius = surfaceRadius
            }
        }

    private fun ghostButton(text: String, icon: UiIcon.Kind? = null, onClick: () -> Unit) =
        actionButton(text, ink, icon, onClick).apply { background = outlined() }

    private fun backButton(text: String, onClick: () -> Unit) = actionButton(text, paleBlue, null, onClick).apply {
        background = null
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setPadding(0, dp(8), dp(12), dp(8))
    }

    /** 得点はコインと数字。カテゴリの色とは競わせない。 */
    private fun coinLabel(value: String, size: Float = 13f, color: Int = subOnGlass) = label(value, size, color, bold = true).apply {
        setCompoundDrawablesRelativeWithIntrinsicBounds(icon(UiIcon.Kind.COIN, color, (size + 1).toInt()), null, null, null)
        compoundDrawablePadding = dp(4)
        contentDescription = "$value pt"
    }

    /** できたか・まだかの丸。できたときだけ習慣の色がつく。 */
    private fun checkMark(size: Int = 32) = TextView(this).apply {
        textSize = 15f
        gravity = Gravity.CENTER
        setTextColor(navy)
        typeface = Typeface.DEFAULT_BOLD
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    private fun TextView.setChecked(done: Boolean, color: Int) {
        text = if (done) "✓" else ""
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            if (done) setColor(color) else setStroke(dp(2), emptyLine)
        }
    }

    private fun opaque(rgb: Int) = rgb or Color.BLACK

    /** ボタンの中のカテゴリ名。印だけに色を付ける。 */
    private fun pillarMark(drum: Drum, text: String, gap: String = "　") = android.text.SpannableString("${drum.symbol}$gap$text").apply {
        setSpan(android.text.style.ForegroundColorSpan(opaque(drum.tint)), 0, drum.symbol.length, 0)
    }

    /** カテゴリの見出し。洗濯機の窓と同じ印と色。 */
    private fun pillarHeading(pillar: String): View {
        val drum = Drum.forPillar(pillar)
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(label(drum.symbol, 17f, opaque(drum.tint)).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            addView(label(pillar, 17f, ink, bold = true).apply {
                setPadding(dp(8), 0, 0, 0)
                ViewCompat.setAccessibilityHeading(this, true)
            })
        }
    }

    private fun spacer() = View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }

    /**
     * [sentence] marks running Japanese text (explanations, greetings,
     * taglines) as opposed to a name or title; see [wrapByPhrase].
     */
    /** 横並びでは文字が窮屈か。文字の倍率だけで決めると、幅に余裕のある端末まで縦に伸びる。 */
    private val tightText get() = resources.configuration.run { screenWidthDp / fontScale < 270 }

    /** カテゴリ名の3択を横に並べると、名前が途中で折れる幅か。 */
    private val tightChoices get() = resources.configuration.run { screenWidthDp / fontScale < 300 }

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

    /** 画面の見出し。印は無彩色にして、色は中身の習慣に残す。 */
    private fun headingWithIcon(text: String, iconId: String, size: Float = 24f): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val mark = when (iconId) {
            "journal" -> ShopDetail(this, ShopDetail.Kind.MAGAZINES)
            "ui_locker" -> ShopDetail(this, ShopDetail.Kind.LOCKERS)
            "ui_dispenser" -> ShopDetail(this, ShopDetail.Kind.VENDING)
            else -> iconView(UiIcon.Kind.MIRROR, paleBlue, 28)
        }
        val detail = mark is ShopDetail
        row.addView(mark, LinearLayout.LayoutParams(dp(if (detail) 48 else 34), dp(if (detail) 40 else 34)))
        val t = label(text, size, ink, bold = true)
        ViewCompat.setAccessibilityHeading(t, true)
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
        // A device can move back across midnight. Keep settled records immutable.
        if (index != 0 && index != 1 && index != 6 && isSettled(today())) {
            showScreen(0)
            return
        }
        currentTab = index
        updateBackCallback()
        tabButtons.forEachIndexed { i, b ->
            // Sub-screens belong to a tab visually: catalog (4) and
            // guide (5) under 今日， profile (6) under 鏡.
            val ownerTab = ownerTabOf(index)
            val selected = i == ownerTab
            b.isSelected = selected
            b.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            // 現在地は明るさで示す。塗りの温白は主要ボタンに残しておく。
            val color = if (selected) ink else muted
            b.setTextColor(color)
            b.setCompoundDrawablesRelativeWithIntrinsicBounds(
                icon(if (i == 0) UiIcon.Kind.CHECK else UiIcon.Kind.MIRROR, color, 20), null, null, null,
            )
            b.background = GradientDrawable().apply {
                setColor(if (selected) line else Color.TRANSPARENT)
                cornerRadius = surfaceRadius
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

    // ---------- 初回案内 ----------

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

        const val OB_TOTAL = 3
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
        obPage = idx
        obBackBtn.visibility = if (idx == 0) View.INVISIBLE else View.VISIBLE
        obSkipBtn.visibility = if (idx == OB_TOTAL - 1) View.INVISIBLE else View.VISIBLE
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(24))
        }
        buildObPage(page, idx)
        val scroll = ScrollView(this).apply { addView(page) }
        obContainer.removeAllViews()
        obContainer.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        renderObDots()
        updateBackCallback()
    }

    private fun renderObDots() {
        obDots.removeAllViews()
        obDots.contentDescription = "初回案内 ${obPage + 1} / $OB_TOTAL"
        for (i in 0 until OB_TOTAL) {
            val size = if (i == obPage) 10 else 7
            val dot = View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (i == obPage) ink else SegmentView.EMPTY)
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

    private fun suggestedHabits(): List<String> =
        MigakeruLogic.ownIds(MigakeruLogic.initialChallengeSet(obFocus))

    private fun finishOnboarding(selected: Collection<String> = suggestedHabits()) {
        if (mainShown) return
        haptic(obContainer, true)
        scoring.initialize(today(), challengeSchedules(), false)
        saveChallengeSet(listOf(MigakeruLogic.OPEN_GOAL_ID) + selected)
        prefs.edit()
            .putBoolean("ob_done", true)
            .putInt("ob_version", 3)
            .putBoolean("intro_done", true)
            .putString("ob_focus", obFocus.orEmpty())
            .putBoolean("ch_fresh", true)
            .putString("catalog_genre", "quick")
            .remove("ob_trial_id")
            .remove("ob_trial_date")
            .apply()
        obSelected = null
        if (selected.isEmpty()) currentTab = 4
        showMain()
    }

    private fun choiceButton(text: CharSequence, onClick: (View) -> Unit) = Button(this).apply {
        this.text = text
        textSize = 17f
        setTextColor(ink)
        typeface = Typeface.DEFAULT_BOLD
        background = card()
        setPadding(dp(16), dp(16), dp(16), dp(16))
        pressable(this)
        setOnClickListener { v -> onClick(v) }
    }

    private fun buildObPage(page: LinearLayout, idx: Int) {
        when (idx) {
            0 -> { // フック
                page.addView(label("何度でも、新しい自分を着ていこう。", 24f, ink, bold = true, sentence = true))
                page.addView(LaundryView(this, LaundryView.Place.SHOP, Drum.entries.associateWith { 1 }), fullLp(24))
                page.addView(label(MigakeruLogic.DEFAULT_USER_GOAL, 17f, ink, sentence = true), fullLp(18))
                // できたこと → 窓に景色 → 屋上の服、を絵の順番で伝える。
                val flow = LinearLayout(this).apply {
                    orientation = if (tightText) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                listOf(
                    UiIcon.Kind.CHECK to "できた", UiIcon.Kind.WASHER to "窓に景色", UiIcon.Kind.SHIRT to "屋上に服",
                ).forEachIndexed { i, (kind, text) ->
                    if (tightText) {
                        flow.addView(iconLine(kind, text), fullLp(if (i == 0) 0 else 12))
                        return@forEachIndexed
                    }
                    if (i > 0) flow.addView(iconView(UiIcon.Kind.NEXT, line, 18))
                    flow.addView(LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_HORIZONTAL
                        addView(iconView(kind, ink, 32))
                        addView(label(text, 13f, subOnGlass).apply { gravity = Gravity.CENTER })
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                }
                page.addView(flow, fullLp(24))
                page.addView(primaryButton("次へ") { renderObPage(1) }, fullLp(32))
            }
            1 -> {
                page.addView(label("今いちばん気になるのは？", 24f, ink, bold = true, sentence = true))
                fun choose(pillar: String?) {
                    if (obFocus != pillar) obSelected = null
                    obFocus = pillar
                    renderObPage(2)
                }
                for ((text, pillar) in listOf(
                    "からだを整えたい" to Item.KARADA, "見た目を整えたい" to Item.MITAME, "気持ちを整えたい" to Item.KOKORO,
                )) {
                    val drum = Drum.forPillar(pillar)
                    page.addView(choiceButton(pillarMark(drum, text)) { choose(pillar) }.apply {
                        contentDescription = text
                    }, fullLp(if (drum == Drum.SUN) 24 else 12))
                }
                page.addView(choiceButton("まだわからない") { choose(null) }, fullLp(12))
            }
            else -> {
                val suggestions = suggestedHabits()
                val selected = suggestions.filterTo(mutableSetOf()) { obSelected?.contains(it) != false }
                page.addView(label("今日の習慣を選ぼう", 24f, ink, bold = true, sentence = true))
                page.addView(label("1つから選べます。あとで変えられます。", 15f, subOnGlass, sentence = true), fullLp(8))
                val start = primaryButton("今日をはじめる") { finishOnboarding(selected) }
                fun refreshChoice() {
                    obSelected = selected.toSet()
                    start.isEnabled = selected.isNotEmpty()
                    start.alpha = if (start.isEnabled) 1f else 0.55f
                }
                suggestions.forEachIndexed { index, id ->
                    val item = MigakeruLogic.itemById(id) ?: return@forEachIndexed
                    page.addView(CheckBox(this).apply {
                        text = item.label
                        textSize = 17f
                        setTextColor(ink)
                        typeface = Typeface.DEFAULT_BOLD
                        setPadding(dp(12), dp(14), dp(12), dp(14))
                        minimumHeight = dp(56)
                        isChecked = id in selected
                        background = card(isChecked)
                        setOnCheckedChangeListener { _, checked ->
                            if (checked) selected.add(id) else selected.remove(id)
                            background = card(checked)
                            refreshChoice()
                        }
                    }, fullLp(if (index == 0) 24 else 12))
                }
                refreshChoice()
                page.addView(iconLine(UiIcon.Kind.CHECK, "できたら「今日」で習慣をタップ"), fullLp(24))
                page.addView(iconLine(UiIcon.Kind.COIN, "最初はお試し。休んでも減点はありません"), fullLp(12))
                page.addView(start, fullLp(28))
                page.addView(ghostButton("候補を使わず一覧から選ぶ") { finishOnboarding(emptyList()) }, fullLp(10))
            }
        }
    }

    // ---------- 今日 ----------

    private fun drumScreen() = scrollPage { page ->
        val counts = Drum.counts(completionsOn(today()), historicalChallenges())
        val kind = selectedDrum
        page.addView(backButton("‹ 今日にもどる") { showScreen(0) })
        page.addView(LaundryView(this, LaundryView.Place.SEA, counts, kind), fullLp(12))
        page.addView(label(kind.sea, 24f, ink, bold = true), fullLp(10))
        page.addView(label("${kind.pillar}　今日 ${counts.getOrDefault(kind, 0)}件", 15f, paleBlue), fullLp(6))
        val choices = LinearLayout(this).apply {
            orientation = if (tightChoices) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        }
        for (option in Drum.entries) {
            val button = ghostButton("") {
                selectedDrum = option
                showScreen(7)
            }
            // 色はカテゴリの印だけ。選択は、カタログのカードと同じ温白の枠で示す。
            button.text = pillarMark(option, option.pillar, " ")
            button.contentDescription = option.pillar
            button.isSelected = option == kind
            if (button.isSelected) {
                button.typeface = Typeface.DEFAULT_BOLD
                button.background = card(selected = true)
            }
            val lp = if (choices.orientation == LinearLayout.HORIZONTAL) {
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            } else fullLp(4)
            lp.setMargins(dp(2), dp(2), dp(2), dp(2))
            choices.addView(button, lp)
        }
        page.addView(choices, fullLp(16))
        page.addView(primaryButton("屋上を見る", UiIcon.Kind.SHIRT) {
            roofDaysAgo = 0
            scrollY[1] = 0
            showScreen(1)
        }, fullLp(16))
    }

    private fun roofPanel(today: LocalDate): View {
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val controls = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val title = label("", 17f, ink, bold = true).apply { gravity = Gravity.CENTER }
        val days = SegmentView(this)
        val garments = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(6), dp(14), dp(6))
            background = card()
        }
        val settled = LinearLayout(this).apply { gravity = Gravity.CENTER }
        title.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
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
        val prev = iconButton(UiIcon.Kind.PREV, "前の日") { }
        val next = iconButton(UiIcon.Kind.NEXT, "次の日") { }
        fun render() {
            art.removeAllViews()
            val date = today.minusDays(roofDaysAgo.toLong())
            val ids = completionsOn(date)
            val archive = historicalChallenges()
            val counts = Drum.counts(ids, archive)
            val day = "${date.monthValue}月${date.dayOfMonth}日"
            title.text = day
            title.contentDescription = "屋上　$day、" + if (counts.isEmpty()) "この日の服はまだありません" else
                Drum.entries.filter { it in counts }.joinToString("　") { "${it.pillar} ${counts[it]}件" }
            days.colors = List(7) { if (it == 6 - roofDaysAgo) ink else null }
            garments.removeAllViews()
            settled.removeAllViews()
            val byPillar = MigakeruLogic.ownIds(ids).mapNotNull { MigakeruLogic.itemById(it, archive) }
                .groupBy { Drum.forPillar(it.pillar) }
            for (kind in Drum.entries) {
                val items = byPillar[kind] ?: continue
                for (item in items.sortedBy { it.id }) {
                    val row = LinearLayout(this).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dp(5), 0, dp(5))
                    }
                    row.addView(ChallengeIconView(this, item.id, kind.tint), LinearLayout.LayoutParams(dp(26), dp(26)))
                    row.addView(label(item.label, 15f, ink).apply { setPadding(dp(10), 0, 0, 0) })
                    garments.addView(row)
                }
                val names = items.sortedBy { it.id }.joinToString("\n") { it.label }
                val button = Button(this).apply {
                    contentDescription = "${kind.pillar}の服、刺繍${items.size}つ。行動を見る"
                    setBackgroundResource(android.R.drawable.list_selector_background)
                    setOnClickListener {
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle("$day　${kind.symbol} ${kind.pillar}")
                            .setMessage("1着に${items.size}つの刺繍\n\n$names")
                            .setPositiveButton("閉じる", null).show()
                    }
                }
                button.tag = kind
                art.addView(button, FrameLayout.LayoutParams(0, 0))
            }
            garments.visibility = if (garments.childCount == 0) View.GONE else View.VISIBLE
            if (date <= (settledUntil() ?: today.minusDays(1))) {
                val policy = scoring.on(date)
                if (!policy.legacy) {
                    val set = setForDate(date)
                    val plus = MigakeruLogic.dayEarned(set, ids, skyBonusFor(date), archive)
                    val records = doneSet()
                    val plan = dailyPlan(set, date, records, policy.schedules)
                    val minus = policy.misses(set - plan.exempt, ids, date, records)
                    settled.addView(coinLabel("+$plus"))
                    if (minus > 0) settled.addView(label("　未達 −$minus", 13f, subOnGlass).apply {
                        contentDescription = "未達 −$minus pt"
                    })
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
        val middle = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(title)
            addView(days, LinearLayout.LayoutParams(dp(98), dp(4)).apply { topMargin = dp(6) })
            addView(settled, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
        }
        controls.addView(prev, LinearLayout.LayoutParams(dp(48), dp(48)))
        controls.addView(middle, LinearLayout.LayoutParams(0, -2, 1f))
        controls.addView(next, LinearLayout.LayoutParams(dp(48), dp(48)))
        panel.addView(art, fullLp(6))
        panel.addView(controls, fullLp(8))
        panel.addView(garments, fullLp(8))
        render()
        return panel
    }

    private fun chooseBreak(date: LocalDate, habits: List<Item>) {
        val sunday = date.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
        val paused = breaks.on(date)
        fun chooseDuration(selected: List<Item>) {
            if (!isCurrentDate(date)) return
            val choices = mutableListOf<Pair<String, LocalDate?>>("今日だけ休む" to date)
            if (date < sunday) choices += "今週は休む（日曜まで）" to sunday
            if (selected.any { it.id in paused }) choices += "今日から再開する" to null
            AlertDialog.Builder(this)
                .setTitle(if (selected.size == 1) selected.first().label else "選んだ習慣 " + selected.size + "件")
                .setItems(choices.map { it.first }.toTypedArray()) { _, i ->
                    if (!isCurrentDate(date)) return@setItems
                    val ids = selected.map { it.id }
                    if (!challengeSet().containsAll(ids)) return@setItems
                    val end = choices[i].second
                    breaks.change(ids, date, end)
                    ReminderScheduler.dismiss(this)
                    val note = if (end == null) "今日から再開しました" else
                        "お休みにしました。" + (end.plusDays(1).let { "${it.monthValue}月${it.dayOfMonth}日" }) + "に自動で再開します"
                    Toast.makeText(this, note, Toast.LENGTH_LONG).show()
                    showScreen(0)
                }.setNegativeButton("キャンセル", null).show().spaceItems()
        }
        val selected = habits.filter { it.id !in paused }.toMutableSet()
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(12), dp(22), dp(8))
            addView(label(
                "選んだ習慣の通知と減点を止め、記録は残します。すべて休むと連続日数はそのまま。週目標を休むと今週は判定しません。",
                15f, ink, sentence = true,
            ), fullLp(0))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("お休み・再開する習慣")
            .setView(ScrollView(this).apply { addView(form) })
            .setPositiveButton("次へ") { _, _ -> chooseDuration(selected.toList()) }
            .setNegativeButton("キャンセル", null)
            .create()
        for (item in habits) {
            form.addView(CheckBox(this).apply {
                text = item.label + if (item.id in paused) "（" + resumeLabel(item.id, date) + "）" else ""
                textSize = 16f
                setTextColor(ink)
                minimumHeight = dp(56)
                isChecked = item in selected
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selected.add(item) else selected.remove(item)
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = selected.isNotEmpty()
                }
            }, fullLp(8))
        }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = selected.isNotEmpty()
    }

    private fun resumeLabel(id: String, date: LocalDate) =
        breaks.resumeOn(id, date).let { "${it.monthValue}月${it.dayOfMonth}日から再開" }

    private fun todayScreen(): ScrollView {
        val today = today()
        if (isSettled(today)) return scrollPage { page ->
            page.addView(label("この日は集計済みです", 22f, ink, bold = true, sentence = true))
            page.addView(label("$today の記録は閲覧のみです。端末の日付と時刻をご確認ください。", 16f, subOnGlass, sentence = true), fullLp(14))
            page.addView(primaryButton("この日の記録を見る") { showDayDetails(today) }, fullLp(20))
        }
        // v0.7.0: the day is no longer served — it is the user's own set.
        val setIds = challengeSet()
        val customs = customChallenges()
        val items = setIds.mapNotNull { MigakeruLogic.itemById(it, customs) }
        val allDone = doneSet()
        val schedules = challengeSchedules()
        val ownSetIds = MigakeruLogic.ownIds(setIds)
        val plan = dailyPlan(setIds, today, allDone, schedules)
        val activeOwnIds = plan.due
        val weeklyIds = plan.weekly - plan.paused
        val weeklyOnly = activeOwnIds.isEmpty() && weeklyIds.isNotEmpty()
        val lastActive = lastActiveBefore(today) ?: allDone.asSequence()
            .filter { it.startsWith("${MigakeruLogic.OPEN_GOAL_ID}@") }
            .mapNotNull { runCatching { LocalDate.parse(it.substringAfterLast('@')) }.getOrNull() }
            .filter { it < today }.maxOrNull()
        val bonusId = skyBonusFor(today)
        val history = historicalChallenges()
        return scrollPage { page ->
            val scene = laundrySky()
            val checks = scoring.on(today).firstChecks
            val largeText = resources.configuration.fontScale >= 1.3f
            val compact = resources.configuration.screenHeightDp < 620 ||
                (largeText && resources.configuration.screenHeightDp < 800)
            val topBar = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = card()
                setPadding(dp(10), dp(8), dp(14), dp(8))
            }
            val face = FlameFaceView(this).apply { hour = scene.hour }
            topBar.addView(face, LinearLayout.LayoutParams(dp(40), dp(40)))
            // label() already breaks at phrases and balances the lines.
            val buddyText = label("", 15f, ink, sentence = true)
            // CJK fonts already carry generous line height; a fixed small
            // extra (not a multiplier) keeps a 1.6x font from ballooning.
            buddyText.setLineSpacing(dp(2).toFloat(), 1f)
            buddyText.setPadding(dp(10), 0, dp(8), 0)
            topBar.addView(buddyText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val todayPtsText = coinLabel("+0", 15f, ink)
            topBar.addView(todayPtsText)
            val storefront = LaundryShop(this, emptyMap(), scene) { drum ->
                selectedDrum = drum
                showScreen(7)
            }
            shop = storefront
            if (!compact) {
                page.addView(storefront, fullLp(0))
                page.addView(topBar, fullLp(6))
            }

            // At a large font the title takes the whole line; the date, the
            // window button and the ring share the next one, so nothing clips.
            val title = label("今日の予定", if (compact) 17f else 24f, ink, bold = true)
            ViewCompat.setAccessibilityHeading(title, true)
            val dow = "月火水木金土日"[today.dayOfWeek.value - 1]
            val dateText = label("${today.monthValue}月${today.dayOfMonth}日（$dow）", 13f, paleBlue)
            val headingRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            if (largeText) {
                page.addView(title, fullLp(8))
                headingRow.addView(dateText, LinearLayout.LayoutParams(0, -2, 1f))
            } else {
                headingRow.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(title)
                    addView(dateText)
                }, LinearLayout.LayoutParams(0, -2, 1f))
            }
            val openWindow = iconButton(UiIcon.Kind.WASHER, "窓をのぞく") { showScreen(7) }
            if (!compact) headingRow.addView(openWindow, LinearLayout.LayoutParams(dp(48), dp(48)))
            val ringSize = (48 * resources.configuration.fontScale.coerceIn(1f, 1.7f)).toInt()
            val progress = ProgressRing(this).apply {
                textSize = 13f
                maxLines = 1
                gravity = Gravity.CENTER
                includeFontPadding = false
                setTextColor(ink)
                typeface = Typeface.DEFAULT_BOLD
            }
            if (items.isNotEmpty()) headingRow.addView(
                progress, LinearLayout.LayoutParams(dp(ringSize), dp(ringSize)).apply { marginStart = dp(10) },
            )
            page.addView(headingRow, fullLp(if (largeText) 0 else 10))

            if (weeklyOnly) page.addView(label("日別の予定はありません", 14f, subOnGlass), fullLp(8))
            if (items.isEmpty()) {
                page.addView(label("今日の分は、まだない", 15f, paleBlue), fullLp(16))
            }

            // K4: minimal first-run intro (one card, dismissed once, no wizard).
            if (!prefs.getBoolean("intro_done", false)) {
                val intro = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = card()
                    setPadding(dp(16), dp(16), dp(16), dp(16))
                }
                intro.addView(label("はじめに", 17f, ink, bold = true))
                intro.addView(iconLine(UiIcon.Kind.TUNE, "今日やることを選ぶ"), fullLp(8))
                intro.addView(iconLine(UiIcon.Kind.COIN, "できた分だけポイント"), fullLp(8))
                intro.addView(iconLine(UiIcon.Kind.SLOTS, "3日続くと、枠が増える"), fullLp(8))
                intro.addView(primaryButton("はじめる") {
                    prefs.edit().putBoolean("intro_done", true).apply()
                    showScreen(0)
                }, fullLp(12))
                page.addView(intro, fullLp(16))
            }

            val banner = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = card(selected = true)
                setPadding(dp(16), dp(14), dp(12), dp(14))
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            banner.addView(iconView(UiIcon.Kind.SHIRT, ink, 28))
            val reward = label("", 16f, ink, bold = true, sentence = true).apply { setPadding(dp(12), 0, 0, 0) }
            banner.addView(reward,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            banner.addView(iconView(UiIcon.Kind.NEXT, ink, 20))
            pressable(banner)
            banner.setOnClickListener {
                roofDaysAgo = 0
                scrollY[1] = 0
                showScreen(1)
            }
            banner.visibility = View.GONE
            var currentKey = ""
            fun setGreeting(line: String) {
                if (buddyText.text != line) buddyText.text = line
                topBar.contentDescription = "応援キャラの挨拶：$line"
            }

            var celebrated = false
            fun updateSummary(records: Set<String>, latest: Item? = null) {
                val doneIds = completionsOn(today, records)
                val ownDone = activeOwnIds.count { it in doneIds }
                val ownTotal = activeOwnIds.size
                val garments = Drum.counts(doneIds, history)
                val remaining = weeklyIds.filter { id ->
                    val target = MigakeruLogic.scheduleOf(id, schedules) as MigakeruLogic.ChallengeSchedule.Weekly
                    MigakeruLogic.weekCompletions(id, records, today) < target.timesPerWeek
                }
                val weekPending = remaining.isNotEmpty()
                val dueThisEvening = today.dayOfWeek == DayOfWeek.SUNDAY && remaining.any { it !in plan.exempt }
                val complete = ownTotal > 0 && ownDone == ownTotal && !dueThisEvening
                celebrated = complete
                val aiKey = "daily|$today|$ownDone/$ownTotal|$weekPending|${scene.hour / 6}|${scene.forecast?.code}"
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
                    dueThisEvening -> "週の目標は今日まで。できた分はちゃんと残るよ。"
                    complete && weekPending -> "今日の予定は完了！今週の分は自分のペースで。"
                    weeklyOnly && !weekPending -> "今週の目標を達成！おつかれさま。"
                    garments.isNotEmpty() && ownDone == 0 -> "窓に景色が広がったよ。屋上も見てみよう。"
                    weeklyOnly -> "今日は決まった予定なし。今週の分は好きな日に。"
                    ownTotal > 0 || (lastActive != null && lastActive <= today.minusDays(3)) -> greeting
                    ownSetIds.isNotEmpty() -> "今日はお休み。ゆっくり過ごそう。"
                    else -> "気になることをひとつ選んでみよう。"
                })
                // v0.16.0: ask the on-device AI for a line in the
                // background — once per state of the day per process. If
                // it answers, the bar re-renders with its line; if not,
                // nothing changes. The screen never waits for it.
                if (ownTotal > 0 && !weekPending && (ownDone > 0 || garments.isEmpty()) &&
                    cached == null && buddyAiAttempted.add(aiKey)) {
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
                        streak = MigakeruLogic.currentStreak(records, today, breaks.fullDays(::setForDate)),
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
                    complete || (weeklyOnly && !weekPending) -> FlameFaceView.Mood.PROUD
                    garments.isNotEmpty() -> FlameFaceView.Mood.SMILE
                    lastActive != null && lastActive < today.minusDays(1) -> FlameFaceView.Mood.WELCOME
                    scene.hour !in 5..22 -> FlameFaceView.Mood.NIGHT
                    else -> FlameFaceView.Mood.WAIT
                }
                face.mood = mood
                val earned = "+$earnedToday"
                if (todayPtsText.text != earned) todayPtsText.text = earned
                todayPtsText.contentDescription = "今日 +$earnedToday pt"
                storefront.update(garments, mood)
                progress.text = if (ownTotal > 0) "$ownDone/$ownTotal" else "休"
                progress.segments = activeOwnIds.map { id ->
                    MigakeruLogic.itemById(id, customs)?.takeIf { id in doneIds }
                        ?.let { opaque(Drum.forPillar(it.pillar).tint) }
                }
                progress.contentDescription = when {
                    ownTotal > 0 -> "${ownTotal}件中${ownDone}件完了"
                    ownSetIds.isNotEmpty() -> "今日はお休み"
                    else -> "予定なし"
                }
                progress.visibility = if (ownSetIds.isEmpty() || weeklyOnly) View.GONE else View.VISIBLE
                val stitches = latest?.let { garments[Drum.forPillar(it.pillar)] } ?: 0
                val achievement = when {
                    complete -> "今日の予定を達成！"
                    weeklyOnly && !weekPending -> "今週の目標を達成！"
                    else -> ""
                }
                val stitchNote = if (stitches > 1) "刺繍が" + stitches + "つに増えたよ。" else ""
                reward.text = achievement + stitchNote + "今日の服を見る"
                banner.contentDescription = achievement + stitchNote + "屋上で今日の服を見る。服が" +
                    garments.size + "着、刺繍が" + garments.values.sum() + "つ"
                banner.visibility = if (garments.isNotEmpty()) View.VISIBLE else View.GONE
            }

            fun addChallenge(item: Item, bonus: Boolean = false) {
                val isStarter = item.id == MigakeruLogic.OPEN_GOAL_ID
                val drum = Drum.forPillar(item.pillar)
                val tint = opaque(drum.tint)
                val schedule = MigakeruLogic.scheduleOf(item.id, schedules)
                val onBreak = !bonus && item.id in plan.paused
                val restDay = onBreak || (!bonus && MigakeruLogic.isRestDay(item.id, today, allDone, schedules))
                val stackGoal = isStarter && (tightChoices || largeText)
                val row = LinearLayout(this).apply {
                    if (stackGoal) orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_VERTICAL
                    val vertical = dp(if (isStarter) 8 else 12)
                    setPadding(dp(16), vertical, dp(16), vertical)
                    background = card()
                }
                val mark = checkMark()
                if (!isStarter) row.addView(mark)
                val habitIcon = ChallengeIconView(this, item.id, drum.tint)
                if (!tightText && !isStarter) {
                    row.addView(habitIcon, LinearLayout.LayoutParams(dp(42), dp(42)).apply { leftMargin = dp(12) })
                }
                val texts = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    if (!isStarter) setPadding(dp(12), 0, 0, 0)
                }
                val name = label(
                    if (isStarter) userGoal() else item.label, if (isStarter) 13f else 17f, ink, sentence = isStarter,
                    bold = !isStarter, balance = bonus,
                )
                // The opener is a separate automatic credit. Only its explicit button changes it.
                val goalStatus = if (isStarter) label("", 13f, ink, bold = true, sentence = true).apply {
                    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                    texts.addView(this)
                } else null
                texts.addView(name, fullLp(if (isStarter) 4 else 0))
                row.addView(texts, if (stackGoal) fullLp(0) else LinearLayout.LayoutParams(0, -2, 1f))
                val goalAction = if (isStarter) ghostButton("") {}.apply {
                    textSize = 13f
                    row.addView(this, if (stackGoal) fullLp(8) else LinearLayout.LayoutParams(-2, -2).apply {
                        marginStart = dp(8)
                    })
                } else null

                // 名前の下は、分類の印・得点・今週の進みだけ。
                val meta = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                val week = label("", 14f, subOnGlass)
                val auto = iconView(UiIcon.Kind.WATCH, subOnGlass, 16)
                auto.contentDescription = "自動チェック"
                val state = mutableListOf(item.pillar, "${MigakeruLogic.pointsOf(item.id, customs)}ポイント")
                if (!isStarter) {
                    fun put(v: View, w: Int = -2, h: Int = -2) =
                        meta.addView(v, LinearLayout.LayoutParams(w, h).apply { marginEnd = dp(12) })
                    put(label(drum.symbol, 15f, tint))
                    put(coinLabel("${MigakeruLogic.pointsOf(item.id, customs)}"))
                    if (bonus) {
                        put(iconView(UiIcon.Kind.CLOUD, subOnGlass, 16).apply { contentDescription = "空のおすすめ" })
                        state += "空のおすすめ"
                    }
                    if (!bonus && schedule is MigakeruLogic.ChallengeSchedule.Weekly) {
                        texts.addView(week, fullLp(3))
                    }
                    put(auto)
                    val healthNote = if (bonus) null else healthEntryNote(item.id, today)
                    val note = listOfNotNull(
                        if (onBreak) "お休み中・" + resumeLabel(item.id, today) else if (restDay && schedule !is MigakeruLogic.ChallengeSchedule.Weekly) "おやすみ" else null,
                        if (!bonus && !restDay && schedule is MigakeruLogic.ChallengeSchedule.Weekdays)
                            MigakeruLogic.scheduleLabel(schedule) else null,
                        if (item.id in checks && !restDay && healthNote == null && item.id !in plan.exempt &&
                            checks.getValue(item.id) <= today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
                        ) "減点あり" else null,
                    ).joinToString("　")
                    if (note.isNotEmpty()) {
                        state += note
                        val noteText = label(note, 13f, subOnGlass)
                        if (largeText || tightText || note.length > 7) texts.addView(noteText) else put(noteText)
                    }
                    texts.addView(meta, 1, fullLp(4))
                    if (healthNote != null) {
                        state += healthNote
                        texts.addView(label(healthNote, 13f, subOnGlass, sentence = true), fullLp(4))
                    }
                }

                fun bind(records: Set<String>) {
                    val done = "${item.id}@$today" in records
                    name.setTextColor(if (done || restDay || isStarter) subOnGlass else ink)
                    if (goalAction != null && goalStatus != null) {
                        goalStatus.text = if (done) "目標の確認 +1 pt（自動・予定外）" else "目標の確認（予定外）・今日は加点なし"
                        goalAction.text = if (done) "取り消す" else "元に戻す"
                        goalAction.contentDescription = if (done) "目標の自動加点1ポイントを取り消す" else "目標の自動加点1ポイントを元に戻す"
                        return
                    }
                    mark.setChecked(done, tint)
                    row.contentDescription = if (done) "完了：${item.label}" else "未完了：${item.label}"
                    habitIcon.filled = done
                    val now = state.toMutableList()
                    if (!bonus && schedule is MigakeruLogic.ChallengeSchedule.Weekly) {
                        val n = MigakeruLogic.weekCompletions(item.id, records, today)
                        val left = schedule.timesPerWeek - n
                        val hint = when {
                            left <= 0 -> "達成"
                            item.id in plan.exempt -> "今週は判定なし"
                            today.dayOfWeek != DayOfWeek.SUNDAY -> "日曜までにあと${left}回"
                            done || left > 1 -> "今週は未達（1日1回まで）。枠の連続はリセット"
                            else -> "今日まで・あと1回"
                        }
                        week.text = "今週$n/${schedule.timesPerWeek}回　$hint"
                        now += week.text.toString()
                    }
                    val automatic = done && isAutoDone(item.id, today)
                    auto.visibility = if (automatic) View.VISIBLE else View.GONE
                    if (automatic) now += "自動チェック"
                    ViewCompat.setStateDescription(row, now.joinToString("、"))
                }
                bind(allDone)
                if (!isStarter) pressable(row)
                (goalAction ?: row).setOnClickListener {
                    if (shop !== storefront || !isCurrentDate(today)) return@setOnClickListener
                    val done = !isDone(item.id, today)
                    val wasComplete = celebrated
                    val firstGarment = banner.visibility != View.VISIBLE
                    setDone(item.id, today, done)
                    val records = doneSet()
                    bind(records)
                    updateSummary(records, item.takeIf { done && !isStarter })
                    if (isStarter) return@setOnClickListener
                    if (!done) {
                        Toast.makeText(this, "「${item.label}」の完了を取り消したよ", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    if (firstGarment && banner.isShown) {
                        // Keep the first reward near the action on long lists and at large font sizes.
                        page.removeView(banner)
                        page.addView(banner, page.indexOfChild(row) + 1, fullLp(10))
                        banner.doOnNextLayout {
                            it.requestRectangleOnScreen(android.graphics.Rect(0, 0, it.width, it.height))
                        }
                    }
                    haptic(row, true)
                    selectedDrum = Drum.forPillar(item.pillar)
                    if (ValueAnimator.areAnimatorsEnabled()) {
                        val start = IntArray(2)
                        mark.getLocationInWindow(start)
                        storefront.sendLight(content, selectedDrum, start[0] + mark.width / 2, start[1] + mark.height / 2)
                    }
                    if (!wasComplete && celebrated) {
                        bounce(topBar)
                        banner.post { if (banner.isShown) bounce(banner) }
                        Toast.makeText(this, "今日の予定を達成したよ", Toast.LENGTH_SHORT).show()
                    } else if (bonus) {
                        Toast.makeText(this, "空のおすすめ、できたね", Toast.LENGTH_SHORT).show()
                    }
                }
                page.addView(row, fullLp(if (bonus) 16 else 8))
            }

            val habits = items.filterNot { it.id == MigakeruLogic.OPEN_GOAL_ID }
            habits.filter { it.id in activeOwnIds }.forEach { addChallenge(it) }
            if (activeOwnIds.isNotEmpty()) page.addView(banner, fullLp(10))
            if (weeklyIds.isNotEmpty()) {
                page.addView(label("今週の目標", 17f, ink, bold = true).apply {
                    ViewCompat.setAccessibilityHeading(this, true)
                }, fullLp(16))
                habits.filter { it.id in weeklyIds }.forEach { addChallenge(it) }
            }
            habits.filter { it.id !in activeOwnIds && it.id !in weeklyIds }.forEach { addChallenge(it) }
            bonusId?.takeUnless { it in setIds }?.let { MigakeruLogic.itemById(it) }?.let { addChallenge(it, bonus = true) }
            if (activeOwnIds.isEmpty()) page.addView(banner, fullLp(10))
            if (compact) {
                page.addView(storefront, fullLp(14))
                page.addView(topBar, fullLp(6))
                page.addView(openWindow, fullLp(6))
            }
            items.firstOrNull { it.id == MigakeruLogic.OPEN_GOAL_ID }?.let { addChallenge(it) }
            updateSummary(allDone)
            if (prefs.getBoolean("show_scoring_notice", false) && checks.isEmpty()) {
                val notice = ghostButton("更新日からお試し。未達でも減りません", UiIcon.Kind.CHECK) {
                    prefs.edit().remove("show_scoring_notice").apply()
                    showScreen(0)
                }
                notice.wrapByPhrase()
                notice.contentDescription = "これまでの得点と頻度はそのまま。更新日からお試しになり、未達でも減りません。確認"
                page.addView(notice, fullLp(10))
            }

            // v0.7.0: a freshly unlocked slot is celebrated here, with the
            // way into the catalog one tap away.
            if (prefs.getBoolean("ch_unlock_pending", false)) {
                val box = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = card(selected = true)
                    setPadding(dp(16), dp(16), dp(16), dp(16))
                }
                box.addView(iconLine(UiIcon.Kind.SLOTS, "枠が1つ増えたよ", 17f))
                box.addView(primaryButton("チャレンジを選ぶ", UiIcon.Kind.PLUS) { showScreen(4) }, fullLp(12))
                page.addView(box, fullLp(16))
            } else {
                page.addView(ghostButton("チャレンジを選ぶ", UiIcon.Kind.TUNE) { showScreen(4) }, fullLp(16))
            }

            if (habits.isNotEmpty()) {
                val action = if (plan.paused.isEmpty()) "休む" else "お休みを変更・再開"
                page.addView(ghostButton(action) { chooseBreak(today, habits) }, fullLp(8))
            }

            // v0.13.1: the sky lives below the list — (1) what there
            // is to DO today, (2) the reason the outside world brought.
            // v0.15.0: the accumulation strip that used to close this
            // screen is gone — statistics have one home now, the 鏡.
            skyCard(today, setIds)?.let { page.addView(it, fullLp(16)) }

        }
    }

    /** アイコンと短い一言を横に並べた1行。 */
    private fun iconLine(kind: UiIcon.Kind, text: String, size: Float = 15f) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(iconView(kind))
        addView(label(text, size, ink, bold = size > 15f, sentence = true).apply { setPadding(dp(12), 0, 0, 0) },
            LinearLayout.LayoutParams(0, -2, 1f))
    }

    /** 積み重ねのカード。大きな数字とグラフが主役で、数え方はⓘに置く。 */
    private fun accumulationCard(today: LocalDate, tall: Boolean = false): View {
        val doneAll = doneSet()
        val accCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card()
            setPadding(dp(16), dp(8), dp(8), dp(12))
        }
        val accHead = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        accHead.addView(iconView(UiIcon.Kind.CHART))
        accHead.addView(label("積み重ね", 17f, ink, bold = true).apply { setPadding(dp(10), 0, 0, 0) })
        accHead.addView(spacer())
        accHead.addView(infoButton(
            "積み重ね",
            "自分でできた行動の回数です。自動の目標確認は含みません。外した習慣の記録も残ります。\n\n線は30日の合計の増え方、棒はその日にできた回数（14日分）です。",
        ))
        accCard.addView(accHead)
        val ownCount = MigakeruLogic.achievementCount(doneAll)
        if (ownCount == 0) {
            // Opening the app checks one item by itself. That point lives
            // on the score below; this card only counts what the person did.
            accCard.addView(label("ひとつできたら、ここが伸びるよ", 15f, subOnGlass, sentence = true), fullLp(0))
            return accCard
        }
        val total = LinearLayout(this).apply { gravity = Gravity.BOTTOM }
        total.addView(label("$ownCount", 24f, ink, bold = true).apply { contentDescription = "累計 $ownCount 回できた" })
        total.addView(label(" 回", 15f, subOnGlass).apply { setPadding(0, 0, dp(14), dp(2)) })
        accCard.addView(total)
        val cumulative = MigakeruLogic.cumulativeSeries(doneAll, today, 30)
        val daily = MigakeruLogic.dailyCounts(doneAll, today, 14)
        accCard.addView(
            AccumulationChartView(this, cumulative, daily).apply {
                contentDescription = "直近30日の累積は ${cumulative.first()} 回から ${cumulative.last()} 回。" +
                    "直近14日の合計は ${daily.sum()} 回、今日は ${daily.last()} 回"
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            },
            LinearLayout.LayoutParams(-1, dp(if (tall) 150 else 110)).apply {
                topMargin = dp(8)
                marginEnd = dp(8)
            },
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
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card()
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        fun heading(kind: UiIcon.Kind) {
            head.addView(iconView(kind))
            head.addView(label("今日の空", 17f, ink, bold = true).apply { setPadding(dp(10), 0, 0, 0) })
            head.addView(spacer())
            box.addView(head)
        }
        if (!skyEnabled() || !skyPermissionGranted()) {
            if (!skyEnabled() && prefs.getBoolean("sky_invite_off", false)) return null
            heading(UiIcon.Kind.CLOUD)
            box.setPadding(dp(16), dp(4), dp(8), dp(12))
            head.addView(iconButton(UiIcon.Kind.CLOSE, "天気は今はいい", quiet = true) {
                turnOffSky()
                showScreen(0)
            })
            box.addView(label("天気に合うチャレンジを、毎朝1つ", 13f, subOnGlass, sentence = true), fullLp(0))
            box.addView(ghostButton("天気を使う") { enableSky() }, fullLp(10).apply { marginEnd = dp(8) })
            return box
        }

        val cached = SkyWeather.readCache(prefs)
        if (cached == null || cached.first != today) {
            heading(UiIcon.Kind.CLOUD)
            box.addView(label(skyError ?: "今日の予報を取得中", 13f, subOnGlass, sentence = true), fullLp(6))
            if (skyError != null) box.addView(ghostButton("天気を再取得") {
                maybeFetchSky()
                showScreen(0)
            }, fullLp(8))
            return box
        }
        val sky = cached.second
        val kind = MigakeruLogic.skyKind(sky)
        heading(when (kind) {
            MigakeruLogic.SkyKind.RAIN -> UiIcon.Kind.RAIN
            MigakeruLogic.SkyKind.HOT -> UiIcon.Kind.HOT
            MigakeruLogic.SkyKind.COLD -> UiIcon.Kind.COLD
            MigakeruLogic.SkyKind.WINDY -> UiIcon.Kind.WIND
            MigakeruLogic.SkyKind.UV, MigakeruLogic.SkyKind.CLEAR -> UiIcon.Kind.SUN
            MigakeruLogic.SkyKind.MILD -> UiIcon.Kind.CLOUD
        })
        val fact = label(MigakeruLogic.skyFactLine(sky), 15f, ink, bold = true)
        if (resources.configuration.fontScale > 1.2f || resources.configuration.screenWidthDp < 380) {
            box.addView(fact, fullLp(6))
        } else head.addView(fact)

        // 足したあとは一覧の行が答えになるので、カードは天気だけに戻す。
        if (skyBonusFor(today) != null) return box
        val last = lastActiveBefore(today)
        val welcomeBack = last != null &&
            java.time.temporal.ChronoUnit.DAYS.between(last, today) >= 3
        box.addView(label(MigakeruLogic.skyMessage(kind, welcomeBack), 13f, subOnGlass, sentence = true), fullLp(6))
        val pick = MigakeruLogic.skyPick(kind, today, setIds.toSet())
        val pickItem = pick?.let { MigakeruLogic.itemById(it) }
        if (pick != null && pickItem != null) {
            box.addView(ghostButton(pickItem.label, UiIcon.Kind.PLUS) {
                if (isCurrentDate(today)) {
                    addSkyBonus(pick, today)
                    showScreen(0)
                }
            }.apply { contentDescription = "${pickItem.label}を今日の分に足す" }, fullLp(10))
        }
        return box
    }

    // ---------- チャレンジ（カタログ） ----------

    /**
     * v0.7.0: the catalog. All 24 challenges grouped by pillar (the
     * onboarding focus pillar first), each with its points; set/unset
     * within the slot limit. Reached from 今日， not a tab of its own.
     * v0.7.1: a two-column wall of colourful cards — icon medallion,
     * points, and a cheer line per challenge (user's request).
     */
    private fun catalogScreen(): ScrollView {
        val setIds = challengeSet()
        val slots = slotCount()
        val customs = customChallenges()
        val usedSlots = MigakeruLogic.usedSlots(setIds)
        return scrollPage { page ->
            page.addView(backButton("‹ 今日にもどる") { showScreen(0) })
            page.addView(headingWithIcon("チャレンジ", "ui_dispenser"), fullLp(8))
            // v0.15.0: the guide lost its tab; its doorway lives here,
            // where "how do I do this?" actually comes up — while choosing.
            val guide = ghostButton("やり方図鑑", UiIcon.Kind.BOOK) { showScreen(5) }
            val create = ghostButton("つくる", UiIcon.Kind.PLUS) { showCreateCustomDialog() }
            create.contentDescription = "習慣をつくる"
            if (resources.configuration.screenWidthDp >= 360 && resources.configuration.fontScale <= 1.1f) {
                val tools = LinearLayout(this)
                tools.addView(guide, LinearLayout.LayoutParams(0, -2, 1f))
                tools.addView(create, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
                page.addView(tools, fullLp(12))
            } else {
                page.addView(guide, fullLp(12))
                page.addView(create, fullLp(8))
            }
            val selected = MigakeruLogic.ownIds(setIds).mapNotNull { MigakeruLogic.itemById(it, customs) }
            val slotHead = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            slotHead.addView(label("予定の枠 $usedSlots / $slots", 17f, ink, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
            slotHead.addView(infoButton(
                "お試しと継続",
                "追加した習慣は、お試し（加点のみ）から始まります。\n\n頻度の画面で「継続（減点あり）」に切り替えられます。お試しに戻すと、その日から減点はありません。\n\n目標の確認は枠に数えません。",
            ))
            val frequency = if (selected.isEmpty()) null else ghostButton("頻度・減点を確認", UiIcon.Kind.TUNE) {
                val checks = scoring.on(today()).firstChecks
                val schedules = challengeSchedules()
                val labels = selected.map {
                    val mode = if (it.id in checks) "継続・減点あり" else "お試し"
                    "${it.label}\n${MigakeruLogic.scheduleLabel(MigakeruLogic.scheduleOf(it.id, schedules))} ・ $mode"
                }
                AlertDialog.Builder(this).setTitle("変更する習慣を選ぶ")
                    .setItems(labels.toTypedArray()) { _, i -> showScheduleDialog(selected[i]) }
                    .setNegativeButton("閉じる", null).show().spaceItems()
            }.apply { contentDescription = "セット中の頻度・減点を確認" }
            val inlineFrequency = resources.configuration.screenWidthDp >= 380 && resources.configuration.fontScale <= 1.1f
            if (frequency != null && inlineFrequency) slotHead.addView(frequency)
            page.addView(slotHead, fullLp(16))
            // 枠は数字だけでなく、入っている習慣と空きの丸で見せる。
            val slotStrip = LinearLayout(this).apply {
                contentDescription = "枠${slots}つのうち${usedSlots}つを使用中"
            }
            for (i in 0 until maxOf(slots, selected.size)) {
                val item = selected.getOrNull(i)
                val view = if (item != null) ChallengeIconView(this, item.id, Drum.forPillar(item.pillar).tint) else View(this).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setStroke(dp(2), emptyLine, dp(4).toFloat(), dp(3).toFloat())
                    }
                }
                slotStrip.addView(view, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(8) })
            }
            page.addView(slotStrip, fullLp(4))
            if (frequency != null && !inlineFrequency) page.addView(frequency, fullLp(8))
            // v0.10.0: genre shelves — chips switch the catalog between
            // the pillar view (ぜんぶ) and one cross-cutting genre.
            page.addView(genreChipRow(customs.isNotEmpty()), fullLp(16))
            val genreId = prefs.getString("catalog_genre", "").orEmpty()
            if (genreId == "custom" && customs.isNotEmpty()) {
                val latestFirst = customs.sortedByDescending {
                    it.id.removePrefix(MigakeruLogic.CUSTOM_ID_PREFIX).toIntOrNull()
                }
                addCardGrid(page, latestFirst.map { it.toItem() }, setIds, slots, columns = 1)
                return@scrollPage
            }
            val genre = MigakeruLogic.genreById(genreId)
            if (genre != null) {
                addCardGrid(page, genre.itemIds.mapNotNull { MigakeruLogic.itemById(it, customs) }, setIds, slots)
                return@scrollPage
            }
            val focus = prefs.getString("ob_focus", null)?.takeIf { it.isNotEmpty() }
            val pillars = listOf(Item.KARADA, Item.MITAME, Item.KOKORO)
                .sortedBy { if (it == focus) 0 else 1 }
            for (pillar in pillars) {
                page.addView(pillarHeading(pillar), fullLp(24))
                val pillarItems = MigakeruLogic.CATALOG.filter { it.pillar == pillar } +
                    customs.filter { it.pillar == pillar }.map { it.toItem() }
                addCardGrid(page, pillarItems, setIds, slots)
            }
        }
    }

    /** 先に外す習慣を選び、変更の影響を見てから入れ替える。 */
    private fun chooseReplacement(incoming: Item) {
        val date = today()
        val customs = customChallenges()
        val candidates = MigakeruLogic.ownIds(challengeSet()).mapNotNull { MigakeruLogic.itemById(it, customs) }
        val schedules = challengeSchedules()
        val labels = candidates.map { item ->
            item.label + "　" + MigakeruLogic.scheduleLabel(MigakeruLogic.scheduleOf(item.id, schedules))
        }
        AlertDialog.Builder(this)
            .setTitle("「${incoming.label}」と入れ替える習慣")
            .setItems(labels.toTypedArray()) { _, index ->
                if (isCurrentDate(date)) confirmSetChange(candidates[index], incoming)
            }
            .setNegativeButton("キャンセル", null).show().spaceItems()
    }

    private fun confirmSetChange(outgoing: Item, incoming: Item? = null, delete: Boolean = false) {
        val date = today()
        val before = challengeSet()
        val after = before - outgoing.id + listOfNotNull(incoming?.id)
        val records = doneSet()
        val done = completionsOn(date, records)
        val bonus = skyBonusFor(date)
        val customs = customChallenges()
        val schedules = challengeSchedules()
        fun frequency(item: Item) = MigakeruLogic.scheduleLabel(MigakeruLogic.scheduleOf(item.id, schedules))
        fun progress(ids: List<String>): String {
            val due = dailyPlan(ids, date, records, schedules).due
            return if (due.isEmpty()) "予定なし" else "${due.count { it in done }}/${due.size}"
        }
        val (title, action) = when {
            delete -> "習慣を削除しますか？" to "削除する"
            incoming != null -> "予定を入れ替えますか？" to "入れ替える"
            else -> "予定から外しますか？" to "外す"
        }
        val message = buildString {
            val verb = if (delete) "削除" else "外す"
            appendLine("$verb　${outgoing.label}（${frequency(outgoing)}）")
            if (incoming != null) appendLine("追加　${incoming.label}（${frequency(incoming)}・お試し）")
            if (outgoing.id in before) {
                val oldPoints = MigakeruLogic.dayEarned(before, done, bonus, customs)
                val newPoints = MigakeruLogic.dayEarned(after, done, bonus, customs)
                appendLine("\n今日の加点　$oldPoints pt → $newPoints pt")
                appendLine("日別の進捗　${progress(before)} → ${progress(after)}")
                appendLine("\n今日から予定を変更します。明日以降も元の予定には戻りません。")
                if (outgoing.id in scoring.on(date).firstChecks) appendLine("この習慣の「減点あり」は今日から解除されます。")
                if (outgoing.id != MigakeruLogic.OPEN_GOAL_ID && MigakeruLogic.ownIds(after).isEmpty()) {
                    appendLine("予定が空のまま日付が変わると、次の枠までの連続が途切れます。今日だけ休むなら「今日」の「休む」を使えます。")
                }
            }
            if (delete) {
                append("\nカタログから削除し、過去の名前も「削除済み」に変わります。名前は元に戻せません。記録と服は残ります。")
            } else {
                append("\n記録と服は残ります。")
            }
        }
        AlertDialog.Builder(this).setTitle(title)
            .setMessage(message)
            .setPositiveButton(action) { _, _ ->
                if (!isCurrentDate(date)) return@setPositiveButton
                if (before != challengeSet() || records != doneSet() || bonus != skyBonusFor(date)) {
                    Toast.makeText(this, "記録が変わりました。もう一度確認してください", Toast.LENGTH_LONG).show()
                } else if (delete) {
                    deleteCustomChallenge(outgoing.id)
                    Toast.makeText(this, "習慣を削除しました", Toast.LENGTH_SHORT).show()
                } else {
                    saveChallengeSet(after)
                }
                showScreen(currentTab)
            }.setNegativeButton("キャンセル", null).show()
    }

    private val catalogColumns
        get() = if (resources.configuration.fontScale >= 1.3f || resources.configuration.screenWidthDp < 360) 1 else 2

    private fun addCardGrid(
        page: LinearLayout, items: List<Item>, setIds: List<String>, slots: Int, columns: Int = catalogColumns,
    ) {
        val date = today()
        val schedules = challengeSchedules()
        for (pair in items.chunked(columns)) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEachIndexed { idx, item ->
                val inSet = item.id in setIds
                val canSet = MigakeruLogic.canAddToSet(item.id, setIds, slots)
                val cardView = challengeCard(item, inSet, canSet, schedules) {
                    if (!isCurrentDate(date)) return@challengeCard
                    when {
                        inSet -> confirmSetChange(item)
                        !canSet -> chooseReplacement(item)
                        else -> {
                            saveChallengeSet(setIds + item.id)
                            if (item.id == MigakeruLogic.OPEN_GOAL_ID) applyOpenGoal(date)
                            // 応援のひとことは一覧に並べず、選んだ瞬間に届ける。
                            Toast.makeText(
                                this, "追加したよ。${MigakeruLogic.taglineOf(item.id, customChallenges())}", Toast.LENGTH_SHORT,
                            ).show()
                            showScreen(4)
                        }
                    }
                }
                val lp = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f,
                )
                if (pair.size > 1) {
                    if (idx == 0) lp.rightMargin = dp(6) else lp.leftMargin = dp(6)
                }
                row.addView(cardView, lp)
            }
            page.addView(row, fullLp(12))
        }
    }

    /** v0.10.0: a horizontally scrolling row of genre filter chips. */
    private fun genreChipRow(hasCustoms: Boolean): HorizontalScrollView {
        val current = prefs.getString("catalog_genre", "") ?: ""
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        var selectedChip: TextView? = null
        fun chip(id: String, title: String, caption: String = "") {
            val selected = current == id
            val tv = TextView(this).apply {
                text = title
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (selected) navy else ink)
                background = GradientDrawable().apply {
                    cornerRadius = surfaceRadius
                    if (selected) {
                        setColor(ink)
                    } else {
                        setColor(Color.TRANSPARENT)
                        setStroke(dp(1), 0x66FFFFFF)
                    }
                }
                minimumHeight = dp(48)
                gravity = Gravity.CENTER
                isSelected = selected
                pressable(this)
                setPadding(dp(14), dp(7), dp(14), dp(7))
                contentDescription = listOf("ジャンル: $title", caption).filter { it.isNotEmpty() }.joinToString("。")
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
        if (hasCustoms) chip("custom", "作った習慣")
        for (g in MigakeruLogic.GENRES) chip(g.id, g.title, g.caption)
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

    /** カタログの1枚。塗りの印と温白の枠がセット中、右上のボタンで入れ外しする。 */
    private fun challengeCard(
        item: Item,
        inSet: Boolean,
        canSet: Boolean,
        schedules: Map<String, MigakeruLogic.ChallengeSchedule>,
        onToggle: () -> Unit,
    ): LinearLayout {
        val customs = customChallenges()
        val isStarter = item.id == MigakeruLogic.OPEN_GOAL_ID
        val isCustom = MigakeruLogic.isCustomId(item.id)
        val status = when {
            isCustom && inSet -> "予定に追加済み"
            isCustom -> "まだ予定に入っていません"
            inSet -> "セット中"
            else -> null
        }
        val pts = MigakeruLogic.pointsOf(item.id, customs)
        val schedule = MigakeruLogic.scheduleOf(item.id, schedules)
        val scheduleText = if (isStarter) "枠外・自動" else MigakeruLogic.scheduleLabel(schedule)
        val cardView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card(inSet)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            contentDescription = "${item.label}、${pts}ポイント、$scheduleText、${MigakeruLogic.taglineOf(item.id, customs)}" +
                status?.let { "、$it" }.orEmpty()
        }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(
            ChallengeIconView(this, item.id, Drum.forPillar(item.pillar).tint, filled = inSet),
            LinearLayout.LayoutParams(dp(48), dp(48)),
        )
        top.addView(spacer())
        val (action, verb) = when {
            inSet -> UiIcon.Kind.MINUS to "外す"
            canSet -> UiIcon.Kind.PLUS to "追加する"
            else -> UiIcon.Kind.SWAP to "入れ替える"
        }
        if (!isCustom || inSet) top.addView(iconButton(action, "${item.label}を$verb") { onToggle() })
        cardView.addView(top)
        // 2-column card: compact type & fixed 2dp extra line spacing prevent
        // awkward line breaks and excessive vertical gaps.
        cardView.addView(label(item.label, if (catalogColumns == 1) 17f else 15f, ink, bold = true).apply {
            setLineSpacing(dp(2).toFloat(), 1f)
        }, fullLp(8))
        if (isCustom && status != null) {
            cardView.addView(label(status, 15f, paleBlue, sentence = true), fullLp(4))
        }
        cardView.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        val facts = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        facts.addView(coinLabel("$pts"))
        // 毎日が基本なので、違うときだけ頻度を書く。
        if (isStarter || (!inSet && schedule != MigakeruLogic.ChallengeSchedule.Daily)) {
            facts.addView(label(scheduleText, 13f, paleBlue).apply { setPadding(dp(12), 0, 0, 0) })
        }
        cardView.addView(facts, fullLp(6))
        if (inSet && !isStarter) {
            val mode = if (item.id in scoring.on(today()).firstChecks) "減点あり" else "お試し"
            cardView.addView(ghostButton("$scheduleText・$mode") { showScheduleDialog(item) }.apply {
                textSize = 13f
                contentDescription = "頻度：$scheduleText、$mode。変更する"
            }, fullLp(8))
        }
        if (isCustom && !inSet) {
            cardView.addView(ghostButton(verb, action, onToggle).apply {
                textSize = 13f
                contentDescription = "${item.label}を$verb"
            }, fullLp(8))
            cardView.addView(ghostButton("削除", UiIcon.Kind.TRASH) { confirmDeleteCustom(item) }.apply {
                textSize = 13f
                contentDescription = "${item.label}を削除"
            }, fullLp(8))
        }
        return cardView
    }

    // ---------- 鏡 ----------

    private fun showDayDetails(date: LocalDate) {
        val records = doneSet()
        val done = completionsOn(date, records)
        val set = setForDate(date)
        val customs = historicalChallenges()
        val bonus = skyBonusFor(date)
        val policy = scoring.on(date)
        val plan = dailyPlan(set, date, records, policy.schedules)
        val settled = isSettled(date)
        val pending = !settled && date < today()
        val earned = MigakeruLogic.dayEarned(set, done, bonus, customs)
        fun name(id: String) = if (id == MigakeruLogic.OPEN_GOAL_ID) "目標の確認（自動）"
            else MigakeruLogic.itemById(id, customs)?.label ?:
                if (MigakeruLogic.isCustomId(id)) "削除済み" else "過去の習慣"
        val missed = if (settled) set.filter {
            it !in plan.exempt && policy.misses(listOf(it), done, date, records) > 0
        } else emptyList()
        val body = buildString {
            appendLine("できたこと")
            if (done.isEmpty()) appendLine("この日の記録はありません")
            for (id in done.sortedBy { it == MigakeruLogic.OPEN_GOAL_ID }) {
                val credit = when {
                    id in set || id == bonus -> "+" + MigakeruLogic.pointsOf(id, customs) + " pt"
                    set.isEmpty() && bonus == null -> "記録のみ"
                    else -> "予定外・加点なし"
                }
                appendLine("・" + name(id) + "　" + credit)
            }
            if (plan.paused.isNotEmpty()) {
                appendLine()
                appendLine("お休み　" + plan.paused.joinToString("、") { name(it) })
            }
            for (id in plan.weekly) {
                val target = MigakeruLogic.scheduleOf(id, policy.schedules) as MigakeruLogic.ChallengeSchedule.Weekly
                val n = MigakeruLogic.weekCompletions(id, records, date)
                appendLine()
                appendLine(name(id) + "　この日まで週$n/" + target.timesPerWeek + "回" +
                    if (id in plan.exempt) "（週の判定なし）" else "")
            }
            if (missed.isNotEmpty()) {
                appendLine()
                appendLine("未達による減点")
                missed.forEach { appendLine("・" + name(it) + "　−1 pt") }
            }
            appendLine()
            when {
                pending -> append("集計中。まだ残高には含まれません")
                !settled -> append("今日の獲得　+$earned pt（判定は翌日）")
                else -> append("加点 +$earned pt　減点 −" + missed.size + " pt　合計 " + (earned - missed.size) + " pt")
            }
            if (policy.legacy) append("\n更新前の点数は参考値です")
        }
        AlertDialog.Builder(this).setTitle("$date の記録").setMessage(body)
            .setPositiveButton("閉じる", null).show()
    }

    private fun mirrorScreen(): ScrollView {
        val today = today()
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            .plusWeeks(weekOffset.toLong())
        val fontScale = resources.configuration.fontScale
        return scrollPage { page ->
            // v0.15.0: the 鏡 is now the one home for everything that
            // shows accumulation (the old わたし screen's role), and
            // the personal things live behind the profile button.
            val mirrorHead = headingWithIcon("鏡", "ui_mirror")
            mirrorHead.addView(spacer())
            mirrorHead.addView(iconButton(UiIcon.Kind.PERSON, "プロフィール") { showScreen(6) })
            page.addView(mirrorHead)
            page.addView(roofPanel(today), fullLp(6))

            page.addView(accumulationCard(today, tall = true), fullLp(12))
            val customs = historicalChallenges()
            val doneAll = doneSet()
            val mirrorEarned = if (isSettled(today)) 0 else MigakeruLogic.dayEarned(challengeSet(), completionsOn(today), skyBonusFor(today), customs)
            val daysOff = breaks.fullDays(::setForDate)
            val meStreak = MigakeruLogic.currentStreak(doneAll, today, daysOff)
            val bestStreak = MigakeruLogic.longestStreak(doneAll, daysOff)
            val stats = LinearLayout(this).apply {
                orientation = if (tightText) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                background = card()
                setPadding(dp(8), dp(14), dp(8), dp(14))
            }
            fun stat(kind: UiIcon.Kind, value: String, caption: String, description: String): LinearLayout {
                val tile = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    contentDescription = description
                }
                tile.addView(iconView(kind))
                tile.addView(label(value, 17f, ink, bold = true).apply {
                    // 「日」が付く数字だけ行が高くならないよう、3つの高さを揃える。
                    if (Build.VERSION.SDK_INT >= 28) isFallbackLineSpacing = false
                }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
                tile.addView(label(caption, 13f, subOnGlass), LinearLayout.LayoutParams(-2, -2))
                stats.addView(tile, if (tightText) fullLp(8) else LinearLayout.LayoutParams(0, -2, 1f))
                return tile
            }
            stat(UiIcon.Kind.COIN, "${scoreTotal() + mirrorEarned}", "ポイント",
                "累計ポイント ${scoreTotal() + mirrorEarned} pt" +
                    if (isSettled(today)) "、集計済み" else "、今日 +$mirrorEarned")
            stat(UiIcon.Kind.STREAK, "${meStreak}日", if (bestStreak > meStreak) "ベスト ${bestStreak}日" else "連続", when {
                meStreak >= 1 && bestStreak > meStreak -> "いまの連続 $meStreak 日、自己ベスト $bestStreak 日"
                meStreak >= 1 -> "いまの連続 $meStreak 日、自己ベスト更新中"
                bestStreak >= 1 -> "いまの連続はまだ、自己ベスト $bestStreak 日"
                else -> "いまの連続はまだ、今日から"
            })
            val used = MigakeruLogic.usedSlots(challengeSet())
            val slotTile = stat(UiIcon.Kind.SLOTS, "$used/${slotCount()}", "枠", "チャレンジ枠 ${slotCount()}、セット中 $used")
            if (slotCount() < MigakeruLogic.MAX_SLOTS) {
                val reached = unlockStreak().coerceIn(0, MigakeruLogic.UNLOCK_STREAK_DAYS)
                slotTile.addView(SegmentView(this).apply {
                    colors = List(MigakeruLogic.UNLOCK_STREAK_DAYS) { if (it < reached) ink else null }
                }, LinearLayout.LayoutParams(dp(54), dp(5)).apply { topMargin = dp(6) })
                slotTile.contentDescription = "${slotTile.contentDescription}、次の枠まで $reached/${MigakeruLogic.UNLOCK_STREAK_DAYS}日"
            }
            val statInfo = infoButton(
                "ポイントと枠",
                "確定しているポイントは ${scoreTotal()} pt です。減点は「継続」にした習慣だけです。\n\n" +
                    "「連続」は自分で行動した日数です。枠は別に数え、予定を3日達成すると増えます。判定は翌日。お休みの日は進みを保ちます。毎日の予定がなくても、週目標に取り組んだ日は進みます。\n\n週目標は日曜に判定し、未達なら枠の連続達成が途切れます。週の途中から始めた習慣、休んだ週の目標、目標の確認と枠外の天気は判定しません。",
            )
            page.addView(FrameLayout(this).apply {
                addView(stats, FrameLayout.LayoutParams(-1, -2))
                addView(statInfo, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.END or Gravity.TOP))
            }, fullLp(12))

            // K3: week navigation (past weeks stay reachable, future locked).
            fun moveWeek(by: Int) {
                weekOffset += by
                journalOpenKey = null
                showScreen(1)
            }
            val nav = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            nav.addView(iconButton(UiIcon.Kind.PREV, "前の週") { moveWeek(-1) })
            val weekTitle = if (weekOffset == 0) "今週" else "${monday.monthValue}月${monday.dayOfMonth}日の週"
            val weekCenter = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
            }
            weekCenter.addView(label(weekTitle, 17f, ink, bold = true).apply {
                gravity = Gravity.CENTER
                ViewCompat.setAccessibilityHeading(this, true)
            })
            // 1週前なら「次の週」で足りる。もっと戻ったときだけ近道を出す。
            if (weekOffset < -1) weekCenter.addView(backButton("今週へ") { moveWeek(-weekOffset) }.apply {
                setPadding(dp(16), dp(8), dp(16), dp(8))
            }, LinearLayout.LayoutParams(-2, -2))
            nav.addView(weekCenter, LinearLayout.LayoutParams(0, -2, 1f))
            nav.addView(iconButton(UiIcon.Kind.NEXT, "次の週") { moveWeek(1) }.apply {
                isEnabled = weekOffset < 0
                alpha = if (isEnabled) 1f else 0.35f
            })
            page.addView(nav, fullLp(20))

            val weekCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = card()
                setPadding(dp(16), dp(12), dp(16), dp(12))
            }
            // v0.7.0: days under the challenge system show their own set
            // (one icon per challenge) and the day's points; older days keep
            // the plain completion count they were recorded with.
            fun signed(v: Int) = if (v >= 0) "+$v" else "−${-v}"
            var weekPoints = 0
            var weekHasPoints = false
            var hasLegacyPoints = false
            var hasPendingDays = false
            val settled = settledUntil()
            val planStart = challengeHistory().keys.minOrNull()
            var weekCount = 0
            for (off in 0..6) {
                val d = monday.plusDays(off.toLong())
                val future = d.isAfter(today)
                val dow = "月火水木金土日"[off]
                val stackDay = setForDate(d).size * 27 + 75 + 160 * fontScale > resources.configuration.screenWidthDp
                val row = LinearLayout(this).apply {
                    orientation = if (stackDay) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(4), 0, dp(4))
                }
                row.addView(label("$dow　${d.dayOfMonth}", 15f, if (future) muted else ink, bold = d == today).apply {
                    contentDescription = "${d.monthValue}月${d.dayOfMonth}日（$dow）" + if (future) "、これから" else ""
                })
                if (!stackDay) row.addView(spacer())
                var daySummary = ""
                if (!future) {
                    val set = setForDate(d)
                    val bonus = skyBonusFor(d)
                    val doneIds = completionsOn(d)
                    if (set.isNotEmpty() || bonus != null || (planStart != null && d >= planStart)) {
                        val policy = scoring.on(d)
                        val plan = dailyPlan(set, d, doneAll, policy.schedules)
                        val planned = plan.due
                        val strip = LinearLayout(this).apply {
                            contentDescription = "通常 ${planned.count { it in doneIds }} / ${planned.size}" +
                                if (bonus != null && bonus !in set) {
                                    if (bonus in doneIds) "、天気のおすすめ 完了" else "、天気のおすすめ 未完了"
                                } else ""
                        }
                        for (id in if (bonus != null && bonus !in set) set + bonus else set) {
                            val item = MigakeruLogic.itemById(id, customs)
                            val tint = if (item == null || id == MigakeruLogic.OPEN_GOAL_ID) paleBlue
                                else Drum.forPillar(item.pillar).tint
                            val iv = ChallengeIconView(this, id, tint, filled = id in doneIds)
                            strip.addView(iv, LinearLayout.LayoutParams(dp(24), dp(24)).apply { leftMargin = dp(3) })
                        }
                        row.addView(strip)
                        if (d.isBefore(today) && (settled == null || d.isAfter(settled))) {
                            daySummary = "集計中"
                            hasPendingDays = true
                            row.addView(label("　集計中", 13f, subOnGlass))
                        } else {
                            val earned = MigakeruLogic.dayEarned(set, doneIds, bonus, customs)
                            val misses = if (isSettled(d)) policy.misses(set - plan.exempt, doneIds, d, doneAll) else 0
                            val dayPt = earned - misses
                            daySummary = "${signed(dayPt)} pt"
                            weekPoints += dayPt
                            weekHasPoints = true
                            if (policy.legacy) hasLegacyPoints = true
                            row.addView(label(signed(dayPt), 13f, subOnGlass, bold = true).apply {
                                gravity = Gravity.END
                                contentDescription = "${signed(dayPt)} pt"
                            }, LinearLayout.LayoutParams(if (stackDay) -2 else (dp(40) * fontScale).toInt(), -2))
                        }
                    } else {
                        val count = doneIds.size
                        daySummary = "${count}件完了"
                        weekCount += count
                        // Legacy days: a row of small dots, one per completion.
                        val dots = LinearLayout(this).apply { contentDescription = "${count}件完了" }
                        repeat(count) {
                            val dot = View(this).apply {
                                background = GradientDrawable().apply {
                                    shape = GradientDrawable.OVAL
                                    setColor(paleBlue)
                                }
                            }
                            dots.addView(dot, LinearLayout.LayoutParams(dp(10), dp(10)).apply { leftMargin = dp(3) })
                        }
                        row.addView(dots)
                    }
                }
                if (!future) {
                    row.minimumHeight = dp(48)
                    row.addView(iconView(UiIcon.Kind.NEXT, paleBlue, 16))
                    row.contentDescription = d.monthValue.toString() + "月" + d.dayOfMonth + "日（$dow）の記録と内訳を見る"
                    pressable(row)
                    ViewCompat.setStateDescription(row, daySummary)
                    row.setOnClickListener { showDayDetails(d) }
                }
                weekCard.addView(row)
            }
            val totalRow = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(8), 0, 0)
            }
            totalRow.addView(label("合計", 13f, subOnGlass), LinearLayout.LayoutParams(0, -2, 1f))
            totalRow.addView(if (weekHasPoints) coinLabel(signed(weekPoints), 17f, ink) else label("$weekCount 個", 17f, ink, bold = true))
            weekCard.addView(ShopDetail(this, ShopDetail.Kind.PERFORATION), LinearLayout.LayoutParams(-1, dp(16)))
            weekCard.addView(totalRow)
            if (hasLegacyPoints) {
                weekCard.addView(label("更新前の日は参考値です", 13f, subOnGlass).apply {
                    contentDescription = "更新前の日別・週計は当時の頻度を復元できないため参考値です。"
                })
            }
            if (hasPendingDays) {
                weekCard.addView(label("集計中の日は、合計にまだ入りません", 13f, subOnGlass, sentence = true))
            }
            page.addView(weekCard, fullLp(12))

            val jKey = "journal_${monday.format(dateFmt)}"
            val savedJournal = prefs.getString(jKey, "") ?: ""
            val draft = journalDrafts[jKey]
            if (isSettled(today) || (weekOffset != 0 && draft == null)) {
                if (savedJournal.isNotEmpty()) {
                    val past = LinearLayout(this).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        background = card()
                        setPadding(dp(16), dp(12), dp(16), dp(12))
                    }
                    past.addView(iconView(UiIcon.Kind.PENCIL, size = 20))
                    past.addView(label(savedJournal, 15f, ink).apply {
                        setPadding(dp(10), 0, 0, 0)
                        contentDescription = "この週の一言：$savedJournal"
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    page.addView(past, fullLp(12))
                }
            } else if (journalOpenKey != jKey) {
                val text = when {
                    draft != null -> "下書きの続きを書く"
                    savedJournal.isEmpty() -> "今週の一言を書く"
                    else -> savedJournal
                }
                page.addView(ghostButton(text, UiIcon.Kind.PENCIL) {
                    journalOpenKey = jKey
                    showScreen(1)
                }.apply { if (text == savedJournal) contentDescription = "今週の一言：$savedJournal" }, fullLp(12))
            } else {
                val edit = inputField("この週の一言（1行でいい）", draft ?: savedJournal).apply {
                    doAfterTextChanged { journalDrafts[jKey] = it?.toString().orEmpty() }
                }
                page.addView(edit, fullLp(12))
                page.addView(primaryButton("一言を残す") {
                    if (!isCurrentDate(today)) return@primaryButton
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
                page.addView(label("卒業した習慣", 17f, ink, bold = true), fullLp(24))
                grad.forEach { id ->
                    val item = MigakeruLogic.itemById(id) ?: return@forEach
                    val box = LinearLayout(this).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        background = card()
                        setPadding(dp(16), dp(12), dp(12), dp(12))
                    }
                    box.addView(
                        ShopDetail(this, ShopDetail.Kind.FOLDED),
                        LinearLayout.LayoutParams(dp(40), dp(34)),
                    )
                    box.addView(label(item.label, 17f, ink, bold = true).apply {
                        setPadding(dp(10), 0, 0, 0)
                        contentDescription = "卒業　${item.label}"
                    })
                    page.addView(box, fullLp(8))
                }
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
        Guide("階段の使い方", "エレベーターより階段。日常がそのまま運動になる。\n・一段ずつ、つま先で押し上げる\n・手すりは「支え」程度に軽く\n・下りは膝を守ってゆっくり\nコツ：2階分だけでも十分。できる日に、無理のない段数で。", "stairs", Item.KARADA),
        Guide("筋トレの始め方", "週に2〜3回、大きい筋肉から。\n・脚→胸・背中→腕の順が効率的\n・「あと2回できる」重さで止める\n・筋肉痛の日は休む（休む日に育つ）\nコツ：行けた日はカレンダーに印。見える化が続く秘訣。", "kintore", Item.KARADA),
        Guide("スクワットの形", "椅子に座るつもりで、お尻を後ろへ。\n・足は肩幅、つま先は少し外向き\n・膝はつま先と同じ向きに出す\n・10回×2セットから\nコツ：深さより形。浅くても、毎日10回が効く。", "squat", Item.KARADA),
        Guide("腕立てとプランク", "きつい日は膝をついてOK。形が先。\n・腕立て：体は一直線、お腹に力を入れる\n・プランク：20秒から。腰を反らさない\n・できない日は回数を半分に\nコツ：疲れている日は休んでも大丈夫。", "pushup", Item.KARADA),
        Guide("ラジオ体操のコツ", "本気でやると、立派な全身運動。\n・伸ばす所はしっかり伸ばす\n・ジャンプは小さくてOK\n・朝やると体が目覚める\nコツ：動画に合わせて3分。準備いらずが強み。", "radio", Item.KARADA),
        Guide("ストレッチの順番", "ほぐすのは、固い所から。\n・首→肩→背中→腰→脚の順\n・1か所20秒、痛い手前で止める\n・お風呂上がりが一番伸びる\nコツ：反動はつけない。呼吸を止めない。", "stretch", Item.KARADA),
        Guide("首・肩のほぐし方", "こりは、ためる前に流す。\n・首をゆっくり大きく回す（左右3回ずつ）\n・肩を耳に近づけて、ストンと落とす\n・1時間に1回が目安\nコツ：スマホを見たあとにやると決めると忘れない。", "neckroll", Item.KARADA),
        Guide("湯船の入り方", "シャワーだけの日を、湯船の日に変える。\n・38〜40℃で10〜15分\n・肩までつかって深呼吸を3回\n・上がる前に足首だけ冷水も◎（無理はしない）\nコツ：スマホは持ち込まない。頭を空にする時間に。", "bath", Item.KARADA),
        Guide("水分の取り方", "のどが渇く前に、少しずつ。\n・朝起きてコップ1杯\n・1日1.5リットルが目安\n・食事と一緒だと無理なく増える\nコツ：水筒が見える場所にあると、自然と飲める。", "water", Item.KARADA),
        Guide("たんぱく質の目安", "筋肉の材料は、毎食少しずつ。\n・目安は体重×1.2g（70kgなら約84g）\n・卵・魚・肉・大豆をローテーション\n・朝に1品足すと届きやすい\nコツ：完璧より「毎食1品」。プロテインは補助でOK。", "protein", Item.KARADA),
        Guide("体重の見方", "体重を測ったら、今日の記録は完了。\n・変化を見たいときは同じ時間帯や服装で\n・食事や水分で数字は自然に変わります\nコツ：増減に点数はつきません。自分に合ったペースで。", "weigh", Item.KARADA),
        Guide("目の休め方", "遠くを見るだけで、目はリセットされる。\n・20分に1回、20秒遠くを見る\n・まばたきを意識して増やす\n・画面は目より少し下に\nコツ：窓の外の空が、いちばん手軽な休憩。", "eyes", Item.KARADA),
        Guide("寝る前1時間", "眠りの質は、夜の過ごし方で決まる。\n・照明を落として、画面を置く\n・湯船→軽いストレッチ→布団の順\n・明日の服を出しておくと朝も楽\nコツ：自分の生活に合った時刻に少しずつ支度を始めよう。", "sleep_prep", Item.KARADA),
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
        Guide("瞑想の入り方", "静かにするコツは「呼吸を数える」だけ。\n・座って目を閉じる\n・吐く息を数える（1〜10を繰り返す）\n・雑念が来たら「戻る」が練習そのもの\nコツ：タイマーを10分にセット。短く試したい日は、好きな長さで始めてみよう。\n記録の目安：この習慣は1回10分。自動チェックも10分以上の瞑想が対象です。", "meditation", Item.KOKORO),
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
        page.addView(backButton("‹ チャレンジにもどる") { showScreen(4) })
        page.addView(headingWithIcon("やり方図鑑", "journal"), fullLp(8))
        // v0.11.2: grouped by pillar (からだ／みため／こころ) — the same
        // order as everywhere else, so a page is findable at a glance.
        val set = challengeSet()
        for (pillar in listOf(Item.KARADA, Item.MITAME, Item.KOKORO)) {
            page.addView(pillarHeading(pillar), fullLp(20))
            guides.withIndex().filter { it.value.pillar == pillar }.forEach { (i, g) ->
                val open = openGuide == i
                val item = MigakeruLogic.itemById(g.icon)
                val inSet = item != null && item.id in set
                val box = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = card()
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                    contentDescription = g.title
                    ViewCompat.setStateDescription(
                        this, (if (open) "展開中" else "折りたたみ") + if (inSet) "、セット中" else "",
                    )
                }
                val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                head.addView(
                    ChallengeIconView(this, g.icon, Drum.forPillar(g.pillar).tint, filled = inSet),
                    LinearLayout.LayoutParams(dp(36), dp(36)),
                )
                head.addView(label(g.title, 17f, ink, bold = true).apply { setPadding(dp(12), 0, 0, 0) },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                head.addView(iconView(if (open) UiIcon.Kind.UP else UiIcon.Kind.DOWN, size = 18))
                box.addView(head)
                if (open) {
                    addGuideBody(box, g.body)
                    if (item != null && !inSet) {
                        box.addView(label("習慣　" + item.label, 15f, ink, bold = true), fullLp(10))
                    }
                    // v0.11.2: reading turns into doing — the guide's challenge
                    // can be set right here, so the page has a use, not just text.
                    when {
                        item == null -> Unit
                        inSet -> box.addView(iconLine(UiIcon.Kind.CHECK, "セット中"), fullLp(12))
                        !MigakeruLogic.canAddToSet(item.id, set, slotCount()) ->
                            box.addView(ghostButton("入れ替える", UiIcon.Kind.SWAP) { chooseReplacement(item) }, fullLp(12))
                        else -> box.addView(ghostButton("追加する", UiIcon.Kind.PLUS) {
                            saveChallengeSet(set + item.id)
                            Toast.makeText(this, "「${item.label}」を追加したよ", Toast.LENGTH_SHORT).show()
                            showScreen(5)
                        }, fullLp(12))
                    }
                }
                pressable(box)
                box.setOnClickListener {
                    openGuide = if (open) -1 else i
                    showScreen(5)
                }
                page.addView(box, fullLp(8))
            }
        }
    }

    /** 本文を、要点・番号つきの手順・電球のコツに分けて並べる。 */
    private fun addGuideBody(box: LinearLayout, body: String) {
        var step = 0
        for (text in body.lines()) {
            when {
                text.startsWith("・") -> {
                    step++
                    val row = LinearLayout(this)
                    row.addView(label("$step", 13f, ink, bold = true).apply {
                        gravity = Gravity.CENTER
                        setLineSpacing(0f, 1f)
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(line)
                        }
                    }, LinearLayout.LayoutParams(dp(24), dp(24)))
                    row.addView(label(text.drop(1), 15f, subOnGlass, sentence = true).apply { setPadding(dp(10), 0, 0, 0) },
                        LinearLayout.LayoutParams(0, -2, 1f))
                    box.addView(row, fullLp(8))
                }
                text.startsWith("コツ：") -> {
                    val row = LinearLayout(this)
                    row.addView(iconView(UiIcon.Kind.BULB, ink))
                    row.addView(label(text.removePrefix("コツ："), 15f, ink, sentence = true).apply {
                        setPadding(dp(10), 0, 0, 0)
                        contentDescription = text
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    box.addView(row, fullLp(12))
                }
                else -> box.addView(label(text, 15f, ink, bold = true, sentence = true), fullLp(10))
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
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card()
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        box.addView(label("バランス", 17f, ink, bold = true).apply {
            contentDescription = "3柱バランス。${MigakeruLogic.pillarBalanceHint(stats)}"
        })
        for (stat in stats) {
            val drum = Drum.forPillar(stat.pillar)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                contentDescription = "${stat.pillar} ${stat.count}回、${Math.round(stat.ratio * 100f)}%"
            }
            val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            head.addView(label(drum.symbol, 15f, opaque(drum.tint)))
            head.addView(label(stat.pillar, 13f, ink).apply { setPadding(dp(6), 0, 0, 0) })
            head.addView(spacer())
            head.addView(label("${stat.count}", 15f, ink, bold = true))
            row.addView(head)
            val track = LinearLayout(this).apply {
                background = GradientDrawable().apply {
                    setColor(SegmentView.EMPTY)
                    cornerRadius = dp(4).toFloat()
                }
            }
            val share = stat.ratio.coerceIn(0f, 1f)
            if (share > 0f) track.addView(View(this).apply {
                background = GradientDrawable().apply {
                    setColor(opaque(drum.tint))
                    cornerRadius = dp(4).toFloat()
                }
            }, LinearLayout.LayoutParams(0, dp(8), share))
            if (share < 1f) track.addView(View(this), LinearLayout.LayoutParams(0, dp(8), 1f - share))
            row.addView(track, LinearLayout.LayoutParams(-1, dp(8)).apply { topMargin = dp(4) })
            box.addView(row, fullLp(10))
        }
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
            setPadding(dp(24), dp(12), dp(24), dp(4))
        }
        val goalInput = inputField(MigakeruLogic.DEFAULT_USER_GOAL, prefs.getString("user_goal", "").orEmpty()).apply {
            setSingleLine(true)
        }
        form.addView(goalInput)

        form.addView(fieldLabel("いまの重心（カタログの上位に並びます）"))
        val currentFocus = prefs.getString("ob_focus", null)?.takeIf { it.isNotEmpty() }
        val options = listOf(null to "指定なし", Item.KARADA to Item.KARADA, Item.MITAME to Item.MITAME, Item.KOKORO to Item.KOKORO)
        val group = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        options.forEach { (value, labelText) ->
            group.addView(choice(labelText, value, value == currentFocus))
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

    /** 設定の1項目。アイコン・名前・いまの状態を1行にし、行ごと押せる。 */
    private fun settingCard(
        kind: UiIcon.Kind, title: String, sub: String?, trailing: View? = null, onClick: (() -> Unit)? = null,
    ): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = card()
            setPadding(dp(16), dp(6), dp(16), dp(6))
        }
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(52)
        }
        row.addView(iconView(kind))
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(8), dp(4))
            addView(label(title, 17f, ink, bold = true))
            if (sub != null) addView(label(sub, 13f, subOnGlass, sentence = true))
        }
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        if (trailing != null) row.addView(trailing)
        if (onClick != null) {
            row.contentDescription = title
            val switch = (trailing as? ShopDetail)?.let { if (it.active) "オン" else "オフ" }
            ViewCompat.setStateDescription(row, listOfNotNull(switch, sub).joinToString("、"))
            pressable(row)
            row.setOnClickListener { onClick() }
        }
        box.addView(row)
        return box
    }

    private fun switchView(on: Boolean) = ShopDetail(this, ShopDetail.Kind.SWITCH, on).apply {
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(40))
    }

    private fun profileScreen(): ScrollView = scrollPage { page ->
        page.addView(backButton("‹ 鏡にもどる") { showScreen(1) })
        page.addView(headingWithIcon("プロフィール", "ui_locker"), fullLp(8))

        val focus = prefs.getString("ob_focus", null)?.takeIf { it.isNotEmpty() }
        val goalSub = userGoal() + (focus?.let { "\n${Drum.forPillar(it).symbol} ${it}を多めに" } ?: "")
        page.addView(settingCard(UiIcon.Kind.TARGET, "目標", goalSub, iconView(UiIcon.Kind.PENCIL, size = 20)) {
            showEditGoalDialog()
        }, fullLp(16))

        // v0.11.0: Health Connect linkage (read-only auto-check).
        val hcCard = when {
            hcLinked() -> settingCard(UiIcon.Kind.HEART, "ヘルスケア連携", healthStatus()).apply {
                val actions = LinearLayout(this@MainActivity).apply {
                    orientation = if (resources.configuration.fontScale >= 1.3f) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                }
                val wide = actions.orientation == LinearLayout.VERTICAL
                actions.addView(ghostButton("再試行") { refreshDate() },
                    if (wide) fullLp(0) else LinearLayout.LayoutParams(0, -2, 1f))
                actions.addView(ghostButton("許可を見直す") { requestHealthPermissions() },
                    if (wide) fullLp(8) else LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
                addView(actions, fullLp(4))
                addView(ghostButton("Health Connect の設定を開く") {
                    if (hcSource.openSettings()) {
                        healthSync?.cancel()
                    } else {
                        Toast.makeText(this@MainActivity, "Android の設定で「ヘルスコネクト」を検索してください", Toast.LENGTH_LONG).show()
                    }
                }, fullLp(8))
                addView(label("解除後は手動記録になります。今日までの未確認分は減点せず、明日から通常の判定に戻ります。",
                    13f, subOnGlass, sentence = true), fullLp(12))
                addView(ghostButton("連携をやめる") { disconnectHealth() }, fullLp(8).apply { bottomMargin = dp(8) })
            }
            !hcSource.isAvailable() -> settingCard(UiIcon.Kind.HEART, "ヘルスケア連携", "この端末では使えません")
            else -> settingCard(UiIcon.Kind.HEART, "ヘルスケア連携", "歩数や運動を読み取り、自動でチェック（任意）",
                iconView(UiIcon.Kind.NEXT, size = 18)) { requestHealthPermissions() }
        }
        page.addView(hcCard, fullLp(8))

        val skyBlocked = skyEnabled() && !skyPermissionGranted()
        val skySetting = settingCard(UiIcon.Kind.CLOUD, "今日の空",
            if (skyBlocked) "位置情報が許可されていません" else "天気に合うチャレンジを毎朝1つ", switchView(skyEnabled())) {
            if (skyEnabled()) {
                turnOffSky()
                showScreen(6)
            } else enableSky()
        }
        if (skyBlocked) skySetting.addView(
            ghostButton("位置情報の許可を見直す") { enableSky() }, fullLp(4).apply { bottomMargin = dp(8) },
        )
        page.addView(skySetting, fullLp(8))

        val reminding = ReminderScheduler.isEnabled(prefs)
        val timeLabel = ReminderScheduler.formatTime(ReminderScheduler.hour(prefs), ReminderScheduler.minute(prefs))
        val reminder = settingCard(UiIcon.Kind.BELL, "リマインダー",
            (if (reminding) "$timeLabel に" else "") + "毎日・曜日指定の未完了分だけ通知。週目標は対象外です", switchView(reminding)) {
            if (reminding) disableReminder() else requestReminderOrEnable()
        }
        if (reminding) reminder.addView(
            ghostButton("時刻を変える", UiIcon.Kind.CLOCK) { showReminderTimePicker() },
            fullLp(4).apply { bottomMargin = dp(8) },
        )
        page.addView(reminder, fullLp(8))

        // v0.16.0: on-device AI diagnostics — the guide's 3-piece
        // set. This is the ONLY place the model can be downloaded;
        // the normal flow never starts a download on its own.
        // v0.16.1: the async completions below re-render only while
        // the profile is showing — currentTab holds the SCREEN index
        // (6 here), not the owning tab. Checking == 1 here froze the
        // card on 「確認中...」 on real devices.
        val aiCard = settingCard(UiIcon.Kind.CHAT, "相棒のひとこと",
            aiDiagMessage ?: "対応端末では端末内のAIも使えます（任意）",
            iconView(if (aiDetailsOpen) UiIcon.Kind.UP else UiIcon.Kind.DOWN, size = 18)) {
            aiDetailsOpen = !aiDetailsOpen
            showScreen(6)
        }
        if (aiBusy) {
            aiCard.addView(label("確認中…", 13f, subOnGlass), fullLp(8))
        } else if (aiDetailsOpen) {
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
                        AiStatus.UNAVAILABLE -> "この端末ではAIを使えません。相棒はいつも通り話しかけます。"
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
                        "ひとことを作れませんでした。相棒はいつも通り話しかけます。"
                    }
                    aiDiagDetail = aiEngine.lastErrorDetail.takeIf { it.isNotEmpty() }
                    if (currentTab == 6) showScreen(6)
                }
            }, fullLp(12))
        }
        if (aiDetailsOpen) aiDiagDetail?.let {
            aiCard.addView(label("詳細：$it", 13f, subOnGlass), fullLp(8))
        }
        if (aiCard.childCount > 1) aiCard.setPadding(dp(16), dp(6), dp(16), dp(14))
        page.addView(aiCard, fullLp(8))

        page.addView(settingCard(UiIcon.Kind.SHIELD, "プライバシーポリシー", null, iconView(UiIcon.Kind.NEXT, size = 18)) {
            startActivity(Intent(this, PermissionsRationaleActivity::class.java))
        }, fullLp(8))

        page.addView(ghostButton("記録をすべて消す", UiIcon.Kind.TRASH) {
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
                    healthAccess = null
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
                    obSelected = null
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
