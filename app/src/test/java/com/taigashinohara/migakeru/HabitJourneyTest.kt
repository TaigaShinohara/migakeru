package com.taigashinohara.migakeru

import android.Manifest
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.TextView
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w393dp-h915dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HabitJourneyTest {
    private var time = ZonedDateTime.of(2026, 11, 30, 14, 0, 0, 0, ZoneId.of("Asia/Tokyo"))
    private val today get() = time.toLocalDate()
    private val prefs get() = RuntimeEnvironment.getApplication().getSharedPreferences("migakeru", Context.MODE_PRIVATE)
    private val dialog get() = ShadowAlertDialog.getLatestDialog() as AlertDialog
    private val records get() = prefs.getStringSet("done", null).orEmpty()
    private lateinit var controller: ActivityController<MainActivity>
    private val activity get() = controller.get()
    private val root get() = activity.window.decorView
    private val notified get() = activity.getSystemService(NotificationManager::class.java)!!
        .activeNotifications.any { it.id == ReminderScheduler.NOTIFICATION_ID }

    private fun seed(vararg ids: String, since: LocalDate = today, checks: Set<String> = emptySet()) {
        prefs.edit().putBoolean("ob_done", true).putBoolean("intro_done", true).putBoolean("ch_init", true)
            .putStringSet("ch_set", ids.toSet()).putStringSet("ch_history", setOf("$since:" + ids.joinToString(",")))
            .putString("score_settled_until", today.minusDays(1).toString()).putInt("ch_streak", 2)
            .putStringSet("scoring_history", setOf(ScoringPolicy(emptyMap(), checks.associateWith { since }).encode(since)))
            .apply()
    }

    private fun launch() {
        AiClients.factory = { UnavailableAiClient }
        controller = Robolectric.buildActivity(MainActivity::class.java)
        activity.now = { time }
        controller.setup()
        idle()
    }

    private fun move(days: Long) {
        controller.pause()
        time = time.plusDays(days)
        controller.resume()
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }

    private fun click(name: String) {
        val button = views(root).first { it.isClickable && it.isShown &&
            ((it as? Button)?.text?.toString() == name || it.contentDescription?.toString() == name) }
        assertTrue(button.performClick() || button is CheckBox)
        idle()
    }

    private fun shows(text: String) = views(root).any {
        it.isShown && ((it as? TextView)?.text?.contains(text) == true || it.contentDescription?.contains(text) == true)
    }

    private fun shot(name: String, view: View = root) {
        shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        val file = File("src/test/screenshots/$name.png")
        val options = RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.02f))
        if (view === root) {
            view.captureRoboImage(file, options)
        } else {
            // Dialog windows are separate from the Activity's Espresso view hierarchy.
            val bitmap = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(bitmap).apply { drawColor(0xFF10132F.toInt()) })
            bitmap.captureRoboImage(file, options)
        }
    }

    private fun reminders() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        activity.enableReminder(21, 0)
        idle()
    }

    private fun notifyNow() = ReminderScheduler.showReminderIfNeeded(activity, time.withHour(21))

    @Test
    fun mondayWorkoutIsWeeklyAndNeverTriggersADailyReminder() {
        seed("water", "open_goal", "kintore")
        launch()
        reminders()
        assertTrue(notifyNow())
        click("未完了：水をコップ1杯飲む")
        assertTrue(shows("1/1") && shows("今週0/3回") && shows("今日の予定を達成！"))
        assertFalse(notified)
        assertFalse(notifyNow())
        shot("habit_monday")
        move(1)
        assertEquals(4, prefs.getInt("ch_slots", 0))
        assertEquals(2, prefs.getInt("score_total", 0))
    }

    @Test
    fun sundayAdditionNeverBreaksAnExistingStreak() {
        time = time.plusDays(6)
        seed("water", "open_goal", "kintore", checks = setOf("kintore"))
        launch()
        click("未完了：水をコップ1杯飲む")
        click("未完了：筋トレに行く")
        assertTrue(shows("今週1/3回") && shows("今週は判定なし"))
        move(1)
        assertEquals(4, prefs.getInt("ch_slots", 0))
        assertEquals(7, prefs.getInt("score_total", 0))
    }

    @Test
    fun completeWeekShowsSundayShortfallAndSettlesOnce() {
        val monday = today
        time = time.plusDays(6)
        seed("water", "open_goal", "kintore", since = monday, checks = setOf("kintore"))
        launch()
        click("未完了：水をコップ1杯飲む")
        click("未完了：筋トレに行く")
        assertTrue(shows("今週1/3回") && shows("1日1回まで") && shows("連続はリセット"))
        assertFalse(shows("今日の予定を達成！"))
        shot("habit_sunday")
        move(1)
        assertEquals(0, prefs.getInt("ch_streak", -1))
        assertEquals(3, prefs.getInt("ch_slots", 0))
        assertEquals(6, prefs.getInt("score_total", 0))
    }

    @Test
    fun firstRecordOpensRoofAndSecondStitchSurvivesCompletionMessage() {
        launch()
        click("次へ")
        click("気持ちを整えたい")
        click("今日をはじめる")
        assertFalse(shows("今日の服を見る"))
        click("未完了：好きな曲を1曲聴く")
        assertTrue(shows("1/2") && shows("今日の服を見る"))
        shot("first_garment")
        click("屋上で今日の服を見る。服が1着、刺繍が1つ")
        assertTrue(shows("刺繍1つ"))
        click("今日")
        click("未完了：深呼吸を3回")
        assertTrue(shows("今日の予定を達成！") && shows("刺繍が2つ"))
        click("完了：好きな曲を1曲聴く")
        click("完了：深呼吸を3回")
        assertFalse(shows("今日の服を見る"))
    }

    @Test
    fun eitherSuggestionCanBeDeclinedAndCatalogStillOpens() {
        launch()
        click("次へ")
        click("まだわからない")
        click("水をコップ1杯飲む")
        click("好きな曲を1曲聴く")
        click("候補を使わず一覧から選ぶ")
        assertTrue(shows("習慣をつくる"))
        assertEquals(setOf("open_goal"), prefs.getStringSet("ch_set", null))
        assertEquals(setOf("open_goal@$today"), records)
    }

    private fun selectDuration(label: String) {
        assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
        idle()
        val list = dialog.listView
        val index = (0 until list.count).first { list.adapter.getItem(it).toString() == label }
        list.performItemClick(list.adapter.getView(index, null, list), index, list.adapter.getItemId(index))
        idle()
    }

    @Test
    fun dayOffStopsRemindersAndPreservesBothStreaksAndScoringConsent() {
        seed("water", since = today.minusDays(1), checks = setOf("water"))
        prefs.edit().putStringSet("done", setOf("water@" + today.minusDays(1))).apply()
        launch()
        reminders()
        assertTrue(notifyNow())
        click("休む")
        selectDuration("今日だけ休む")
        assertTrue(shows("12月1日から再開"))
        shot("habit_break")
        assertFalse(notified)
        assertFalse(notifyNow())
        move(1)
        assertTrue(notifyNow())
        assertTrue(shows("減点あり"))
        assertEquals(0, prefs.getInt("score_total", -1))
        assertEquals(2, prefs.getInt("ch_streak", 0))
        click("未完了：水をコップ1杯飲む")
        val breaks = HabitBreaks(prefs).fullDays { listOf("water") }
        assertEquals(2, MigakeruLogic.currentStreak(records, today, breaks))
        assertEquals(2, MigakeruLogic.longestStreak(records, breaks))
        move(1)
        assertEquals(4, prefs.getInt("ch_slots", 0))
    }

    @Test
    fun aSecondBreakDoesNotShortenAnExistingWeekOff() {
        seed("water", "music")
        launch()
        click("休む")
        fun choices() = views(dialog.window!!.decorView).filterIsInstance<CheckBox>()
        choices().single { it.text.startsWith("好きな曲") }.performClick()
        selectDuration("今週は休む（日曜まで）")
        assertEquals(setOf("water"), HabitBreaks(prefs).on(today))
        move(1)
        click("お休みを変更・再開")
        assertFalse(choices().single { it.text.startsWith("水を") }.isChecked)
        selectDuration("今日だけ休む")
        assertEquals(setOf("water", "music"), HabitBreaks(prefs).on(today))
        move(1)
        assertEquals(setOf("water"), HabitBreaks(prefs).on(today))
        assertTrue(shows("12月7日から再開"))
        move(5)
        assertTrue(HabitBreaks(prefs).on(today).isEmpty())
        assertTrue(shows("0/2"))
    }

    @Test
    fun manualResumeAndDelayedOrObsoleteReminders() {
        seed("water", "music")
        launch()
        reminders()
        assertTrue(notifyNow())
        click("未完了：水をコップ1杯飲む")
        assertFalse(notified)
        assertTrue(notifyNow())
        activity.disableReminder()
        assertFalse(notified)
        reminders()
        click("休む")
        selectDuration("今週は休む（日曜まで）")
        click("お休みを変更・再開")
        views(dialog.window!!.decorView).filterIsInstance<CheckBox>().forEach { it.performClick() }
        selectDuration("今日から再開する")
        assertTrue(shows("1/2"))
        val stale = Intent().putExtra(ReminderScheduler.TARGET_DATE, today.minusDays(1).toString())
        ReminderScheduler.onAlarm(activity, stale, time.withHour(0))
        assertFalse(notified)
        ReminderScheduler.onAlarm(activity, Intent().putExtra(ReminderScheduler.TARGET_DATE, today.toString()), time.withHour(21))
        assertTrue(notified)
    }

    @Test
    fun settledDayIsReadOnlyEvenAfterClockRollback() {
        time = time.plusDays(6)
        seed("water", "open_goal")
        launch()
        click("未完了：水をコップ1杯飲む")
        move(1)
        assertEquals(2, prefs.getInt("score_total", -1))
        move(-1)
        assertTrue(shows("閲覧のみ"))
        assertFalse(shows("完了：水をコップ1杯飲む"))
        click("鏡")
        assertTrue(shows("累計ポイント 2 pt、集計済み"))
        assertFalse(shows("今週の一言を書く"))
        assertTrue("water@$today" in records)
        move(1)
        assertEquals(2, prefs.getInt("score_total", -1))
    }

    @Test
    fun oldWeekNamesSwappedRecordsAndKeepsDeletedNamesPrivate() {
        val friday = today.minusDays(10)
        seed("water", since = friday)
        prefs.edit().putStringSet("done", setOf("music@$friday", "custom_removed@$friday", "water@$friday")).apply()
        launch()
        click("鏡")
        repeat(2) { click("前の週") }
        click("11月20日（金）の記録と内訳を見る")
        val text = requireNotNull(dialog.findViewById<TextView>(android.R.id.message)).text.toString()
        assertTrue(text.contains("好きな曲を1曲聴く　予定外・加点なし"))
        assertTrue(text.contains("削除済み") && text.contains("水をコップ1杯飲む　+1 pt"))
        assertTrue(text.contains("合計 1 pt"))
        shot("past_day", dialog.window!!.decorView)
    }

    @Test
    fun weeklyOnlyOnSundayDoesNotSuggestWaitingForTomorrow() {
        val monday = today
        time = time.plusDays(6)
        seed("kintore", since = monday)
        prefs.edit().putStringSet("done", setOf("kintore@$monday", "kintore@" + monday.plusDays(2))).apply()
        launch()
        assertTrue(shows("週の目標は今日まで") && shows("あと1回"))
        reminders()
        assertFalse(notifyNow())
        click("未完了：筋トレに行く")
        assertTrue(shows("今週の目標を達成！") && shows("今週3/3回"))
        move(1)
        assertEquals(4, prefs.getInt("ch_slots", -1))
    }

    @Test
    fun reminderIsRestoredAtStartupAndAfterPackageUpdate() {
        seed("water")
        prefs.edit().putBoolean(ReminderScheduler.PREF_ENABLED, true).apply()
        launch()
        val alarms = shadowOf(activity.getSystemService(android.app.AlarmManager::class.java)!!)
        assertEquals(1, alarms.scheduledAlarms.size)
        ReminderScheduler.cancel(activity)
        assertTrue(alarms.scheduledAlarms.isEmpty())
        ReminderReceiver().onReceive(activity, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertEquals(1, alarms.scheduledAlarms.size)
        activity.disableReminder()
        ReminderReceiver().onReceive(activity, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertTrue(alarms.scheduledAlarms.isEmpty())
    }

    @Test
    fun removingEveryPlanDoesNotTurnAnOpenerIntoALegacyAchievement() {
        seed()
        prefs.edit().putStringSet("done", setOf("open_goal@$today")).apply()
        launch()
        click("鏡")
        assertFalse(shows("1件完了"))
        val day = views(root).first { it.contentDescription?.endsWith("の記録と内訳を見る") == true }
        assertEquals("+0 pt", day.stateDescription?.toString())
        day.performClick()
        idle()
        val details = requireNotNull(dialog.findViewById<TextView>(android.R.id.message))
        assertTrue(details.text.contains("今日の獲得　+0 pt"))
    }

    @Test
    fun deletedHabitWithOnlyAMissIsStillAnonymous() {
        val previous = today.minusDays(1)
        seed("water")
        prefs.edit().putStringSet("ch_history", setOf("$previous:custom_99", "$today:water"))
            .putStringSet("scoring_history", setOf(ScoringPolicy(emptyMap(), mapOf("custom_99" to previous)).encode(previous)))
            .putInt("score_total", -1).apply()
        launch()
        click("鏡")
        click("前の週")
        click("11月29日（日）の記録と内訳を見る")
        val details = requireNotNull(dialog.findViewById<TextView>(android.R.id.message))
        assertTrue(details.text.contains("削除済み　−1 pt"))
    }
}
