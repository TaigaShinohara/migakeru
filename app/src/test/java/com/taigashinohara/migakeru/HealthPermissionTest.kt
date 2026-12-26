package com.taigashinohara.migakeru

import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.WeightRecord
import java.time.LocalDate
import java.time.ZoneId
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w393dp-h915dp")
class HealthPermissionTest {
    private val monday = LocalDate.of(2026, 11, 23)
    private var today = monday.plusDays(1)
    private val prefs get() = RuntimeEnvironment.getApplication()
        .getSharedPreferences("migakeru", Context.MODE_PRIVATE)
    private val settled get() = LocalDate.parse(prefs.getString("score_settled_until", null)!!)
    private val balance get() = prefs.getInt("score_total", 0)
    private val gaps get() = prefs.getStringSet("hc_exemptions", emptySet()).orEmpty()
    private val done get() = prefs.getStringSet("done", emptySet()).orEmpty()

    private fun seed(vararg ids: String, linkedFrom: LocalDate = monday) {
        val policy = ScoringPolicy(emptyMap(), ids.associateWith { monday })
        prefs.edit().putBoolean("ob_done", true).putBoolean("intro_done", true)
            .putBoolean("ch_init", true).putBoolean("hc_linked", true)
            .putString("hc_linked_from", linkedFrom.toString())
            .putStringSet("ch_set", ids.toSet())
            .putStringSet("ch_history", setOf("$monday:${ids.joinToString(",")}"))
            .putStringSet("scoring_history", setOf(policy.encode(monday)))
            .putString("score_settled_until", monday.minusDays(1).toString())
            .apply()
    }

    private fun launch(session: HealthReadSession?): ActivityController<MainActivity> {
        AiClients.factory = { UnavailableAiClient }
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        controller.get().now = { today.atTime(14, 0).atZone(ZoneId.of("Asia/Tokyo")) }
        controller.get().openHealthSession = { session }
        controller.setup()
        idle()
        return controller
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun views(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) yieldAll(views(root.getChildAt(i)))
    }

    private fun MainActivity.click(text: String) {
        val target = views(window.decorView).first {
            it.isShown && it.isClickable &&
                (it.contentDescription?.toString() == text || (it as? TextView)?.text?.toString() == text)
        }
        assertTrue(target.performClick())
        idle()
    }

    private fun MainActivity.shows(text: String) = views(window.decorView)
        .filterIsInstance<TextView>().any { it.isShown && it.text.contains(text) }

    @Test
    fun grantsAndUnsupportedTypesAreReportedIndividually() {
        val weight = HealthPermission.getReadPermission(WeightRecord::class)
        val access = HealthConnectSource.accessFor(setOf(weight), supportsMindfulness = false)
        assertEquals(setOf("walk", "stairs", "kintore", "sleep_prep"), access.denied)
        assertEquals(setOf("meditation"), access.unsupported)
        assertFalse("weigh" in access.manual)
        assertEquals(HealthConnectSource.autoChallengeIds, HealthConnectSource.accessFor(emptySet(), true).denied)
    }

    @Test
    fun partialGrantProtectsOnlyUnknownActionsAndManualCheckStillEarnsPoints() {
        seed("walk", "weigh", "meditation")
        val partial = object : HealthReadSession {
            override val access = HealthAccess(denied = setOf("walk"), unsupported = setOf("meditation"))
            override suspend fun read(date: LocalDate, challengeIds: Set<String>): HealthDayRead {
                assertEquals(setOf("weigh"), challengeIds)
                return HealthDayRead(completed = challengeIds)
            }
        }
        val controller = launch(partial)
        val activity = controller.get()
        assertEquals(monday, settled)
        assertEquals(MigakeruLogic.pointsOf("weigh"), balance)
        assertTrue("walk@$monday" in gaps && "meditation@$monday" in gaps)
        assertFalse("weigh@$monday" in gaps)
        assertTrue(activity.shows("歩数は手動で記録（未許可）"))
        assertTrue(activity.shows("瞑想は手動で記録（端末非対応）"))
        activity.click("未完了：${MigakeruLogic.itemById("walk")!!.label}")
        assertTrue("walk@$today" in done)
        activity.click("鏡")
        activity.click("プロフィール")
        assertTrue(activity.shows("手動（未許可）　歩数"))
        assertTrue(activity.shows("手動（端末非対応）　瞑想"))
        assertTrue(activity.shows("Health Connect の設定を開く"))
        controller.pause().stop().destroy()

        // A grant on Wednesday cannot turn Tuesday's uncovered meditation into a deduction.
        today = today.plusDays(1)
        launch(HealthReadSession { _, _ -> HealthDayRead() })
        assertEquals(today.minusDays(1), settled)
        assertEquals(2 * MigakeruLogic.pointsOf("weigh") + MigakeruLogic.pointsOf("walk"), balance)
    }

    @Test
    fun noGrantCannotErasePriorOrUnrelatedMisses() {
        seed("walk", "skin", linkedFrom = today)
        val unavailable = object : HealthReadSession {
            override val access = HealthAccess(denied = HealthConnectSource.autoChallengeIds)
            override suspend fun read(date: LocalDate, challengeIds: Set<String>): HealthDayRead =
                error("No permitted types")
        }
        val controller = launch(unavailable)
        assertEquals(-2, balance)
        assertFalse("walk@$monday" in gaps)
        controller.pause()
        today = today.plusDays(1)
        controller.resume()
        idle()
        assertEquals(-3, balance)
        assertEquals(today.minusDays(1), settled)
    }

    @Test
    fun midweekGapProtectsThisWeekButNotTheNextFullWeek() {
        seed("kintore")
        today = monday.plusDays(2)
        val denied = object : HealthReadSession {
            override val access = HealthAccess(denied = setOf("kintore"))
            override suspend fun read(date: LocalDate, challengeIds: Set<String>): HealthDayRead =
                error("No permitted types")
        }
        launch(denied).pause().stop().destroy()
        assertTrue("kintore@$today" in gaps)
        today = monday.plusDays(7)
        val controller = launch(HealthReadSession { _, _ -> HealthDayRead() })
        assertEquals(today.minusDays(1), settled)
        assertEquals(0, balance)
        controller.pause()
        today = today.plusDays(7)
        controller.resume()
        idle()
        assertEquals(today.minusDays(1), settled)
        assertEquals(-1, balance)
    }

    @Test
    fun persistentReadFailureRetriesThenSettlesWithoutAMiss() {
        seed("walk")
        prefs.edit().putInt("ch_streak", 2).apply()
        val controller = launch(HealthReadSession { _, ids -> HealthDayRead(failed = ids) })
        assertEquals(monday.minusDays(1), settled)
        controller.pause().stop().destroy()
        today = today.plusDays(1)
        launch(null)
        assertEquals(monday, settled)
        assertEquals(0, balance)
        assertTrue("walk@$monday" in gaps)
        assertEquals(2, prefs.getInt("ch_streak", 0))
    }

    @Test
    fun disconnectProtectsBacklogAndTodayOnly() {
        seed("walk")
        val controller = launch(null)
        val activity = controller.get()
        activity.click("鏡")
        activity.click("プロフィール")
        activity.click("連携をやめる")
        assertEquals(monday, settled)
        assertEquals(setOf("walk@$monday", "walk@$today"), gaps)
        assertEquals(0, balance)
        controller.pause()
        today = today.plusDays(2)
        controller.resume()
        idle()
        assertEquals(-1, balance)
    }

    @Test
    fun settledDayCannotTakeAnotherAutomaticCheckOrChangeExemptions() {
        seed("walk", "weigh")
        prefs.edit().putString("score_settled_until", today.toString()).apply()
        launch(object : HealthReadSession {
            override val access = HealthAccess(denied = setOf("walk"))
            override suspend fun read(date: LocalDate, challengeIds: Set<String>) =
                HealthDayRead(completed = challengeIds)
        })
        assertTrue(done.isEmpty())
        assertTrue(gaps.isEmpty())
        assertEquals(today, settled)
    }
}
