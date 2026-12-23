package com.taigashinohara.migakeru

import android.Manifest
import android.app.AlertDialog
import org.robolectric.shadows.ShadowAlertDialog
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.android.controller.ActivityController

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w393dp-h915dp")
class WholeAppRegressionTest {
    private var time = ZonedDateTime.of(2026, 11, 28, 14, 0, 0, 0, ZoneId.of("Asia/Tokyo"))
    private val date get() = time.toLocalDate()
    private val prefs
        get() = RuntimeEnvironment.getApplication().getSharedPreferences("migakeru", Context.MODE_PRIVATE)

    private fun setUp(
        start: LocalDate = date,
        challenge: String = "walk",
        linked: Boolean = false,
    ) {
        prefs.edit().putBoolean("ob_done", true).putBoolean("intro_done", true)
            .putBoolean("ch_init", true).putBoolean("hc_linked", linked)
            .putStringSet("ch_set", setOf(challenge))
            .putStringSet("ch_history", setOf("$start:$challenge"))
            .putString("score_settled_until", start.minusDays(1).toString())
            .apply()
    }

    private fun launch(read: HealthReadSession? = null): ActivityController<MainActivity> {
        AiClients.factory = { UnavailableAiClient }
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        controller.get().now = { time }
        if (read != null) controller.get().openHealthSession = { read }
        controller.setup()
        idle()
        return controller
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun views(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) yieldAll(views(root.getChildAt(i)))
        }
    }

    private fun MainActivity.click(text: String) {
        val button = views(window.decorView).first {
            it.isClickable && it.isShown &&
                ((it as? Button)?.text?.toString() == text || it.contentDescription?.toString() == text)
        }
        assertTrue(button.performClick())
        idle()
    }

    private fun MainActivity.clickFirst(suffix: String) {
        assertTrue(views(window.decorView).first {
            it.isClickable && it.isShown && it.contentDescription?.endsWith(suffix) == true
        }.performClick())
        idle()
    }

    private fun MainActivity.shows(text: String): Boolean =
        views(window.decorView).any {
            it.isShown && ((it as? TextView)?.text?.contains(text) == true || it.contentDescription?.contains(text) == true)
        }

    private fun MainActivity.completionRow(): View = views(window.decorView).first {
        it.isClickable && it.contentDescription?.toString()?.startsWith("未完了：") == true
    }

    private fun completed(): Set<String> = prefs.getStringSet("done", emptySet()).orEmpty()

    @Test
    @Config(sdk = [28])
    fun onboardingAndMainStartOnAndroid9() {
        val activity = launch().get()
        assertTrue(activity.shows("自分のこと、昨日より少し好きになる"))
        activity.click("スキップ")
        // A skipped first launch lands on 今日 with three gentle tasks,
        // not the catalog. The opener is already done; two are still open.
        assertTrue(activity.shows("マイチャレンジ"))
        assertFalse(activity.shows("‹ 今日にもどる"))
        assertTrue(activity.shows("水をコップ1杯飲む"))
        assertTrue(activity.shows("好きな曲を1曲聴く"))
        assertEquals(
            setOf(MigakeruLogic.OPEN_GOAL_ID, "water", "music"),
            prefs.getStringSet("ch_set", emptySet()),
        )
        assertEquals("quick", prefs.getString("catalog_genre", null))
        activity.click("チャレンジを選ぶ")
        assertTrue(activity.shows("水をコップ1杯飲む"))
        assertFalse(activity.shows("筋トレに行く"))
    }

    @Test
    fun bottomTabsRespectNavigationInsets() {
        setUp()
        val activity = launch().get()
        val tab = views(activity.window.decorView).filterIsInstance<Button>()
            .first { it.text == "今日" }
        val bar = tab.parent as View
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 48))
            .build()
        ViewCompat.dispatchApplyWindowInsets(bar, insets)
        assertTrue((bar.layoutParams as FrameLayout.LayoutParams).bottomMargin >= 48)
        assertTrue(tab.isSelected)
    }

    @Test
    fun resumingOnNextDateSettlesYesterdayAndRecordsToday() {
        setUp()
        val previous = date
        val controller = launch()
        controller.pause()
        time = time.plusDays(1)
        controller.resume()
        idle()
        val activity = controller.get()
        activity.completionRow().performClick()
        assertEquals(setOf("walk@$date"), completed())
        assertEquals(previous.toString(), prefs.getString("score_settled_until", null))
        assertEquals(0, prefs.getInt("score_total", 0))
    }

    @Test
    fun skippedIntroductionRemainsFreeAfterFourDaysAndStarterDoesNotChangeProgress() {
        val controller = launch()
        val activity = controller.get()
        activity.click("スキップ")
        assertTrue(activity.shows("0/2"))
        controller.pause()
        time = time.plusDays(4)
        controller.resume()
        idle()
        assertEquals(1, prefs.getInt("score_total", -1))
        repeat(2) { activity.completionRow().performClick() }
        toggleStarter(activity)
        assertTrue(activity.shows("2/2"))
        assertTrue(activity.shows("今日のマイチャレンジ全完了！"))
        controller.pause().stop().destroy()
        assertTrue(launch().get().shows("2/2"))
        assertFalse("open_goal@$date" in completed())
    }

    @Test
    fun scoringOptInIsDatedAndNeverPenalizesAnIncompleteFirstWeek() {
        val weekly = MigakeruLogic.ChallengeSchedule.Weekly(3)
        val sunday = LocalDate.of(2026, 12, 20)
        val monday = sunday.plusDays(1)
        assertEquals(sunday.plusDays(7), ScoringPolicy.firstCheck(sunday, weekly))
        assertEquals(sunday.plusDays(7), ScoringPolicy.firstCheck(monday, weekly))
        val history = ScoringHistory(prefs)
        history.initialize(sunday, emptyMap(), true)
        val rule = ScoringPolicy(mapOf("walk" to weekly), mapOf("walk" to sunday.plusDays(7)))
        prefs.edit().also { history.write(it, sunday, rule) }.apply()
        prefs.edit().also { history.write(it, sunday.plusDays(8), ScoringPolicy(emptyMap())) }.apply()
        fun misses(d: LocalDate) = history.on(d).misses(listOf("walk"), emptySet(), d, emptySet())
        assertEquals(1, misses(sunday.minusDays(1)))
        assertEquals(0, misses(sunday))
        assertEquals(1, misses(sunday.plusDays(7)))
        assertEquals(0, misses(sunday.plusDays(8)))
    }

    private fun currentDialog() = ShadowAlertDialog.getLatestDialog() as AlertDialog

    private fun chooseOption(index: Int) {
        val list = currentDialog().listView
        list.performItemClick(list.adapter.getView(index, null, list), index, list.adapter.getItemId(index))
        idle()
    }

    @Test
    fun dailyScoringRequiresConfirmationAndCanBeStoppedWithoutRewritingYesterday() {
        setUp()
        val controller = launch()
        val activity = controller.get()
        activity.click("チャレンジを選ぶ")
        fun selectDaily(button: Int) {
            activity.click("セット中の頻度・減点を確認")
            chooseOption(0)
            chooseOption(0)
            currentDialog().getButton(button).performClick()
            idle()
        }
        selectDaily(AlertDialog.BUTTON_NEGATIVE)
        assertTrue(ScoringHistory(prefs).on(date).firstChecks.isEmpty())
        selectDaily(AlertDialog.BUTTON_POSITIVE)
        assertEquals(date, ScoringHistory(prefs).on(date).firstChecks["walk"])
        fun tomorrow() {
            controller.pause()
            time = time.plusDays(1)
            controller.resume()
            idle()
        }
        tomorrow()
        assertEquals(-1, prefs.getInt("score_total", 0))
        selectDaily(AlertDialog.BUTTON_NEUTRAL)
        assertTrue(ScoringHistory(prefs).on(date).firstChecks.isEmpty())
        tomorrow()
        assertEquals(-1, prefs.getInt("score_total", 0))
    }

    @Test
    fun replacementPreservesCompletedActionsAndCancelDoesNothing() {
        setUp()
        val set = setOf("music", "water", "neckroll", "open_goal")
        prefs.edit().putStringSet("ch_set", set).putString("catalog_genre", "quick")
            .putStringSet("done", set.map { "$it@$date" }.toSet()).apply()
        val activity = launch().get()
        activity.click("チャレンジを選ぶ")
        val records = completed()
        fun replace(button: Int) {
            activity.clickFirst("を入れ替える")
            chooseOption(0)
            currentDialog().getButton(button).performClick()
            idle()
        }
        replace(AlertDialog.BUTTON_NEGATIVE)
        assertEquals(set, prefs.getStringSet("ch_set", null))
        replace(AlertDialog.BUTTON_POSITIVE)
        val updated = prefs.getStringSet("ch_set", null)!!
        assertTrue("open_goal" in updated)
        assertEquals(3, MigakeruLogic.usedSlots(updated.toList()))
        assertEquals(1, (updated - set).size)
        assertEquals(records, completed())
        activity.click("鏡")
        assertTrue(activity.shows("刺繍2つ"))
        assertTrue(activity.shows("肩と首を回す"))
        assertTrue(activity.shows("水をコップ1杯飲む"))
        activity.click("前の日")
        assertFalse(activity.shows("肩と首を回す"))
    }

    @Test
    fun onlyRestAndStarterNeverCelebrate() {
        setUp(challenge = "music")
        prefs.edit().putStringSet("ch_schedules", setOf("music=weekdays:1"))
            .putStringSet("ch_set", setOf("music", "open_goal")).apply()
        val activity = launch().get()
        assertTrue(activity.shows("今日はお休み"))
        activity.completionRow().performClick()
        idle()
        assertFalse(activity.shows("今日のマイチャレンジ全完了！"))
    }

    @Test
    fun migrationProtectsPreviousBalanceAndKeepsOldRulesOnlyBeforeUpgrade() {
        setUp(start = date.minusDays(2))
        prefs.edit().putInt("score_total", 80).putStringSet("ch_schedules", setOf("walk=weekdays:4,5,6")).apply()
        val controller = launch()
        assertEquals(78, prefs.getInt("score_total", 0))
        assertTrue(controller.get().shows("更新日からお試し"))
        controller.pause()
        time = time.plusDays(1)
        controller.resume()
        idle()
        assertEquals(78, prefs.getInt("score_total", 0))
        assertEquals(setOf("walk=weekdays:4,5,6"), prefs.getStringSet("ch_schedules", null))
    }

    @Test
    fun staleForegroundTapCannotWriteYesterday() {
        setUp()
        val activity = launch().get()
        val stale = activity.completionRow()
        time = time.plusDays(1)
        stale.performClick()
        assertTrue(completed().isEmpty())
        activity.completionRow().performClick()
        assertEquals(setOf("walk@$date"), completed())
    }

    @Test
    fun failedHealthReadDoesNotSettleAndRetryCanRecoverIt() {
        val past = date.minusDays(2)
        setUp(start = past, linked = true)
        var failing = true
        val controller = launch(HealthReadSession { day, ids ->
            if (day == past) {
                if (failing) HealthDayRead(failed = ids) else HealthDayRead(completed = ids)
            } else HealthDayRead()
        })
        val activity = controller.get()
        activity.click("鏡")
        assertTrue(activity.shows("集計中"))
        assertEquals(past.minusDays(1).toString(), prefs.getString("score_settled_until", null))
        assertEquals(0, prefs.getInt("score_total", 0))
        failing = false
        controller.pause().resume()
        idle()
        assertTrue("walk@$past" in completed())
        assertEquals(date.minusDays(1).toString(), prefs.getString("score_settled_until", null))
        assertEquals(MigakeruLogic.pointsOf("walk") - 1, prefs.getInt("score_total", 0))
    }

    @Test
    fun previousDayWithMissingHealthDataWaitsForLateRecord() {
        val previous = date.minusDays(1)
        setUp(start = previous, linked = true)
        var arrives = false
        val controller = launch(HealthReadSession { day, ids ->
            when {
                day != previous -> HealthDayRead()
                arrives -> HealthDayRead(completed = ids)
                else -> HealthDayRead(missing = ids)
            }
        })
        assertEquals(previous.minusDays(1).toString(), prefs.getString("score_settled_until", null))
        arrives = true
        controller.pause().resume()
        idle()
        assertEquals(previous.toString(), prefs.getString("score_settled_until", null))
        assertEquals(MigakeruLogic.pointsOf("walk"), prefs.getInt("score_total", 0))
    }

    @Test
    fun disconnectCancelsPendingHealthWrite() {
        setUp(linked = true)
        val pending = CompletableDeferred<HealthDayRead>()
        val activity = launch(HealthReadSession { _, _ -> pending.await() }).get()
        // v0.15.0: the health link lives on the profile, behind the mirror.
        activity.click("鏡")
        activity.click("プロフィール")
        activity.click("連携をやめる")
        pending.complete(HealthDayRead(completed = setOf("walk")))
        idle()
        assertFalse(prefs.getBoolean("hc_linked", true))
        assertTrue(completed().isEmpty())
    }

    @Test
    fun manualCompletionKeepsItsSourceAndUndoDoesNotGetReapplied() {
        setUp(linked = true)
        var available = false
        val controller = launch(HealthReadSession { _, ids ->
            if (available) HealthDayRead(completed = ids) else HealthDayRead(missing = ids)
        })
        val activity = controller.get()
        activity.completionRow().performClick()
        available = true
        controller.pause().resume()
        idle()
        assertFalse(activity.shows("自動チェック"))
        val doneRow = views(activity.window.decorView).first {
            it.isClickable && it.contentDescription?.toString()?.startsWith("完了：") == true
        }
        doneRow.performClick()
        controller.pause().resume()
        idle()
        assertTrue(completed().isEmpty())
    }

    @Test
    fun oneCompletionInBothShelvesPaysOnceAndAppearsOnceInMirror() {
        val previous = date.minusDays(1)
        setUp(start = previous, challenge = "plank")
        prefs.edit().putStringSet("sky_bonus", setOf("plank@$previous"))
            .putStringSet("done", setOf("plank@$previous")).apply()
        val activity = launch().get()
        val points = MigakeruLogic.pointsOf("plank")
        assertEquals(points, prefs.getInt("score_total", -1))
        activity.click("鏡")
        assertTrue(activity.shows("+$points pt"))
    }

    @Test
    fun alreadySettledDuplicateBonusIsCorrectedExactlyOnce() {
        val previous = date.minusDays(1)
        setUp(start = previous, challenge = "plank")
        val points = MigakeruLogic.pointsOf("plank")
        prefs.edit().putStringSet("sky_bonus", setOf("plank@$previous"))
            .putStringSet("done", setOf("plank@$previous"))
            .putString("score_settled_until", previous.toString()).putInt("score_total", points * 2).apply()
        launch().pause().stop().destroy()
        assertEquals(points, prefs.getInt("score_total", -1))
        launch()
        assertEquals(points, prefs.getInt("score_total", -1))
    }

    @Test
    fun changingTabsKeepsTheOpenJournalDraft() {
        setUp()
        val activity = launch().get()
        activity.click("鏡")
        activity.click("今週の一言を書く")
        views(activity.window.decorView).filterIsInstance<EditText>().first().setText("作業中のメモ")
        activity.click("今日")
        activity.click("鏡")
        assertEquals("作業中のメモ", views(activity.window.decorView).filterIsInstance<EditText>().first().text.toString())
        activity.click("一言を残す")
        assertTrue(activity.shows("今週の一言：作業中のメモ"))
    }

    @Test
    fun onboardingTrialCanBeRevisitedAndKeepsItsFirstChallenge() {
        val activity = launch().get()
        activity.click("次へ")
        activity.click("からだを整えたい")
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        activity.click("完了を試す")
        val trial = views(activity.window.decorView).first {
            it.isClickable && it.contentDescription?.toString() == "未完了：肩と首を回す"
        }
        trial.performClick()
        val record = completed().single()
        activity.click("‹ もどる")
        activity.click("完了を試す")
        activity.click("次へ")
        activity.click("今日をはじめる")
        assertTrue(activity.shows("マイチャレンジ"))
        assertFalse(activity.shows("‹ 今日にもどる"))
        val set = prefs.getStringSet("ch_set", emptySet()) ?: emptySet()
        assertEquals(3, set.size)
        assertTrue(set.contains(MigakeruLogic.OPEN_GOAL_ID))
        assertTrue(set.contains(record.substringBefore('@')))
    }

    /** v0.14.2: opening the app completes the starter challenge. */
    @Test
    fun starterChallengeCompletesOnOpen() {
        setUp(challenge = MigakeruLogic.OPEN_GOAL_ID)
        val activity = launch().get()
        assertTrue(activity.shows("自動加点1ポイント"))
        assertTrue(completed().contains("${MigakeruLogic.OPEN_GOAL_ID}@$date"))
    }

    /** v0.14.2: a manual uncheck of the starter wins for that day. */
    @Test
    fun starterChallengeStaysOffAfterManualUncheck() {
        setUp(challenge = MigakeruLogic.OPEN_GOAL_ID)
        prefs.edit().putStringSet("open_goal_off", setOf(date.toString())).apply()
        launch()
        assertFalse(completed().contains("${MigakeruLogic.OPEN_GOAL_ID}@$date"))
    }

    private fun toggleStarter(activity: MainActivity) {
        views(activity.window.decorView).first {
            it.isClickable && it.contentDescription?.toString()?.endsWith("：アプリを開いて目標を確認する") == true
        }.performClick()
        idle()
    }

    /** Only today's manual-off entry is read, so writes drop older days. */
    @Test
    fun starterManualOffPrunesPastDatesButKeepsToday() {
        setUp(challenge = MigakeruLogic.OPEN_GOAL_ID)
        prefs.edit().putStringSet(
            "open_goal_off", setOf(date.minusDays(9).toString(), date.minusDays(1).toString()),
        ).apply()
        val activity = launch().get()
        assertTrue(completed().contains("${MigakeruLogic.OPEN_GOAL_ID}@$date"))
        toggleStarter(activity)
        assertEquals(setOf(date.toString()), prefs.getStringSet("open_goal_off", emptySet()))
        // Re-checking removes today's entry and stays idempotent.
        toggleStarter(activity)
        assertEquals(emptySet<String>(), prefs.getStringSet("open_goal_off", emptySet()))
    }

    /** v0.15.1: opening alone (starter-only set) never unlocks a slot. */
    @Test
    fun starterOnlyDaysDoNotUnlockSlots() {
        val start = date.minusDays(4)
        setUp(start = start, challenge = MigakeruLogic.OPEN_GOAL_ID)
        prefs.edit().putStringSet(
            "done", (0..4).map { "${MigakeruLogic.OPEN_GOAL_ID}@${start.plusDays(it.toLong())}" }.toSet(),
        ).apply()
        launch()
        assertEquals(date.minusDays(1).toString(), prefs.getString("score_settled_until", null))
        assertEquals(MigakeruLogic.INITIAL_SLOTS, prefs.getInt("ch_slots", MigakeruLogic.INITIAL_SLOTS))
        assertEquals(0, prefs.getInt("ch_streak", 0))
        assertFalse(prefs.getBoolean("ch_unlock_pending", false))
    }

    /** v0.15.1: days where the user did their own challenge still unlock as before. */
    @Test
    fun ownAllDoneDaysStillUnlockSlots() {
        val start = date.minusDays(3)
        setUp(start = start, challenge = "walk")
        val set = setOf(MigakeruLogic.OPEN_GOAL_ID, "walk")
        prefs.edit().putStringSet("ch_set", set)
            .putStringSet("ch_history", setOf("$start:${MigakeruLogic.OPEN_GOAL_ID},walk"))
            .putStringSet(
                "done",
                (0..2).flatMap { listOf("walk@${start.plusDays(it.toLong())}") }.toSet(),
            ).apply()
        launch()
        // Starter was never ticked on those days, yet 3 own all-done days unlock a slot.
        assertEquals(MigakeruLogic.INITIAL_SLOTS + 1, prefs.getInt("ch_slots", 0))
    }

    /** v0.15.1: the starter's auto-complete does not hide the welcome-back line. */
    @Test
    fun welcomeBackStillShowsAfterAGapEvenThoughTheStarterCompletes() {
        setUp(challenge = MigakeruLogic.OPEN_GOAL_ID)
        prefs.edit().putStringSet("done", setOf("walk@${date.minusDays(6)}")).apply()
        val activity = launch().get()
        assertTrue(completed().contains("${MigakeruLogic.OPEN_GOAL_ID}@$date"))
        assertTrue(
            activity.shows("おかえり。待ってたよ。") ||
                activity.shows("久しぶり。今日もここからでいい。") ||
                activity.shows("戻ってきてくれて嬉しいよ。"),
        )
    }

    @Test
    fun forecastRequiresTheRequestedDateAndIncludesTheZone() {
        val response = """
            {"daily":{"time":["2026-11-27","2026-11-28"],"weather_code":[0,61],
            "temperature_2m_max":[22,18],"temperature_2m_min":[12,10],"uv_index_max":[4,2],
            "precipitation_probability_max":[0,80],"wind_speed_10m_max":[8,12]}}
        """.trimIndent()
        assertEquals(61, SkyWeather.parseResponse(response, date)?.code)
        assertNull(SkyWeather.parseResponse(response, date.plusDays(1)))
        assertNotNull(SkyWeather.parseResponse(response, date.minusDays(1)))
        assertTrue(SkyWeather.url(1.0, 2.0, ZoneId.of("America/Los_Angeles")).contains("timezone=America%2FLos_Angeles"))
    }

    @Test
    fun weeklyWorkoutRestDayDoesNotPenalizeOrBreakStreak() {
        // Thursday 2026-11-26: settles Mon (done), Tue (rest), Wed (done).
        time = ZonedDateTime.of(2026, 11, 26, 14, 0, 0, 0, ZoneId.of("Asia/Tokyo"))
        val mon = LocalDate.of(2026, 11, 23)
        val wed = LocalDate.of(2026, 11, 25)
        setUp(start = mon, challenge = "kintore")
        prefs.edit().putStringSet("done", setOf("kintore@$mon", "kintore@$wed")).apply()
        launch()
        assertEquals(MigakeruLogic.pointsOf("kintore") * 2, prefs.getInt("score_total", -1))
        assertEquals(2, prefs.getInt("ch_streak", -1))
    }

    @Test
    fun customChallengeCanBeCreatedCompletedAndDeleted() {
        setUp(challenge = "skin")
        val activity = launch().get()
        val created = activity.addCustomChallenge(Item.KOKORO, "英語を15分勉強する", 4)
        assertNotNull(created)
        val customId = created!!.id
        assertTrue(prefs.getStringSet("ch_set", emptySet())!!.contains(customId))

        // Re-launch to verify custom challenge renders on Today and earns custom points.
        prefs.edit().putStringSet("done", setOf("$customId@$date")).apply()
        val refreshed = launch().get()
        assertTrue(refreshed.shows("英語を15分勉強する"))
        assertTrue(refreshed.shows("4 pt"))

        refreshed.deleteCustomChallenge(customId)
        val history = refreshed.historicalChallenges()
        assertEquals(4, MigakeruLogic.pointsOf(customId, history))
        assertEquals(mapOf(Drum.MOON to 1), Drum.counts(setOf(customId, MigakeruLogic.OPEN_GOAL_ID), history))
        assertFalse(prefs.all.toString().contains(created.label))
        assertTrue(customId !in (prefs.getStringSet("ch_set", emptySet()) ?: emptySet()))
        assertTrue((prefs.getStringSet("ch_custom", emptySet()) ?: emptySet()).isEmpty())
    }

    @Test
    fun skyHasNeutralFallbackAndSnowTakesPriorityOverRain() {
        val day = LaundrySky(12)
        assertFalse(day.rain || day.wind || day.snow)
        assertTrue(day.colors != LaundrySky(23).colors)
        val wet = MigakeruLogic.DaySky(61, 8.0, 3.0, 0.0, 95, 40.0)
        val snow = day.copy(forecast = wet.copy(code = 73))
        assertTrue(day.copy(forecast = wet).rain)
        assertTrue(snow.snow && snow.wind && !snow.rain)
    }

    @Test
    fun roofReturnsToTodayAfterMidnightAndKeepsLegacyGraduation() {
        setUp(challenge = "skin")
        prefs.edit().putStringSet("graduated", setOf("skin")).apply()
        val controller = launch()
        val activity = controller.get()
        activity.click("鏡")
        assertTrue(activity.shows("卒業　" + MigakeruLogic.itemById("skin")!!.label))
        activity.click("前の日")
        val next = time.plusDays(1)
        activity.now = { next }
        controller.pause().resume()
        idle()
        assertTrue(activity.shows("屋上　${next.monthValue}月${next.dayOfMonth}日"))
    }

    @Test
    fun reminderNotificationSuppressedWhenAllDoneAndFiresWhenPending() {
        setUp(challenge = "skin")
        val activity = launch().get()
        activity.enableReminder(21, 0)
        assertTrue(ReminderScheduler.isEnabled(prefs))
        assertEquals(21, ReminderScheduler.hour(prefs))
        assertEquals(0, ReminderScheduler.minute(prefs))

        // Without notification permission on API 33+, reminder is safely skipped.
        assertFalse(ReminderScheduler.showReminderIfNeeded(activity, time))

        // With notification permission granted and pending own challenge -> reminder fires.
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertTrue(ReminderScheduler.showReminderIfNeeded(activity, time))

        // Once today's challenge is done -> smart suppression skips notification.
        prefs.edit().putStringSet("done", setOf("skin@$date")).apply()
        assertFalse(ReminderScheduler.showReminderIfNeeded(activity, time))

        activity.disableReminder()
        assertTrue(!ReminderScheduler.isEnabled(prefs))
    }

    @Test
    fun userGoalCanBeEditedAndShownOnStarterRow() {
        setUp(challenge = MigakeruLogic.OPEN_GOAL_ID)
        val activity = launch().get()
        assertEquals(MigakeruLogic.DEFAULT_USER_GOAL, activity.userGoal())

        activity.saveUserGoal("夏までに姿勢と肌を整える", Item.MITAME)
        assertEquals("夏までに姿勢と肌を整える", activity.userGoal())
        assertEquals(Item.MITAME, prefs.getString("ob_focus", ""))

        val refreshed = launch().get()
        assertTrue(refreshed.shows("夏までに姿勢と肌を整える"))
    }

    @Test
    fun togglingInPlaceKeepsWindowAndRowWhileUpdatingProgressAndFace() {
        setUp(challenge = "skin")
        val activity = launch().get()
        val root = activity.window.decorView
        val shop = views(root).filterIsInstance<LaundryShop>().single()
        val face = views(root).filterIsInstance<FlameFaceView>().single()
        val window = views(shop).first { it.contentDescription?.startsWith("みための窓") == true }
        val row = activity.completionRow()
        repeat(3) {
            assertTrue(row.performClick())
            idle()
            assertTrue(row.isShown && shop.isShown && face.isShown)
            assertTrue(window.contentDescription.contains("今日1件"))
            assertTrue(row.contentDescription.startsWith("完了："))
            assertTrue(activity.shows("今日 +${MigakeruLogic.pointsOf("skin")}"))
            assertTrue(activity.shows("今日のマイチャレンジ全完了！"))
            assertEquals(FlameFaceView.Mood.PROUD, face.mood)
            assertTrue(row.performClick())
            idle()
            assertTrue(activity.completionRow() === row)
            assertTrue(window.contentDescription.contains("今日0件"))
            assertTrue(activity.shows("今日 +0"))
            assertFalse(activity.shows("今日のマイチャレンジ全完了！"))
            assertFalse(face.mood == FlameFaceView.Mood.PROUD)
            assertFalse("skin@$date" in completed())
        }
    }

    @Test
    fun weeklyBadgeChangesWithoutReplacingOtherRows() {
        setUp(challenge = "kintore")
        prefs.edit().putStringSet("ch_set", setOf("skin", "kintore")).apply()
        val activity = launch().get()
        val rows = views(activity.window.decorView).filter { it.contentDescription?.startsWith("未完了：") == true }.toList()
        val workout = rows.single { it.contentDescription.contains("筋トレ") }
        assertTrue(workout.performClick())
        idle()
        assertTrue(activity.shows("週1/3"))
        assertTrue(rows.all { it.isShown })
        assertTrue(workout.performClick())
        idle()
        assertTrue(activity.shows("週0/3"))
    }

    @Test
    fun allActiveDoneBannerAndMirrorPillarBalanceRender() {
        setUp(challenge = "skin")
        prefs.edit().putStringSet("done", setOf("skin@$date", "walk@${date.minusDays(1)}")).apply()
        val activity = launch().get()
        assertTrue(activity.shows("今日のマイチャレンジ全完了！"))

        activity.click("鏡")
        assertTrue(activity.shows("3柱バランス"))
        assertTrue(activity.shows("自己ベスト更新中"))
    }
}
