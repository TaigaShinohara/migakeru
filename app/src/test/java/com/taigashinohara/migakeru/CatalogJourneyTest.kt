package com.taigashinohara.migakeru

import android.app.AlertDialog
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w393dp-h915dp")
class CatalogJourneyTest {
    private var time = ZonedDateTime.of(2026, 11, 28, 14, 0, 0, 0, ZoneId.of("Asia/Tokyo"))
    private val date get() = time.toLocalDate()
    private val prefs get() = RuntimeEnvironment.getApplication().getSharedPreferences("migakeru", Context.MODE_PRIVATE)
    private val selected get() = prefs.getStringSet("ch_set", null).orEmpty()
    private val customs get() = prefs.getStringSet("ch_custom", null).orEmpty().mapNotNull(MigakeruLogic::parseCustom)
    private val dialog get() = ShadowAlertDialog.getLatestDialog() as AlertDialog
    private val form get() = dialog.window!!.decorView
    private val full = setOf("kintore", "music", "water")

    private fun catalog(ids: Set<String>): View {
        AiClients.factory = { UnavailableAiClient }
        val history = ids.joinToString(",")
        prefs.edit().putBoolean("ob_done", true).putBoolean("intro_done", true)
            .putStringSet("ch_set", ids).putStringSet("ch_history", setOf("$date:$history"))
            .putString("catalog_genre", "quick").apply()
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        controller.get().now = { time }
        controller.setup()
        idle()
        return controller.get().window.decorView.also { it.tap("チャレンジを選ぶ") }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (i in 0 until childCount) yieldAll(getChildAt(i).descendants())
        }
    }

    private fun View.tap(label: String) {
        val target = descendants().first { v ->
            v.isShown && v.isClickable &&
                ((v as? TextView)?.text?.toString() == label || v.contentDescription?.toString() == label)
        }
        assertTrue(target.performClick() || target is android.widget.RadioButton)
        idle()
    }

    private fun View.expect(vararg fragments: String) {
        val text = descendants().filterIsInstance<TextView>().filter { it.isShown }.joinToString("\n") { it.text }
        fragments.forEach { assertTrue("Missing $it in $text", text.contains(it)) }
    }

    private fun press(which: Int = AlertDialog.BUTTON_POSITIVE) {
        assertTrue(dialog.getButton(which).performClick())
        idle()
    }

    private fun View.create(name: String) {
        tap("習慣をつくる")
        form.descendants().filterIsInstance<EditText>().single().setText(name)
        press()
    }

    @Test
    fun emptyNameCanBeFixedWithoutLosingChoicesAndNewHabitIsVisibleEvenFromQuickFilter() {
        val page = catalog(setOf("water"))
        page.tap("習慣をつくる")
        val name = form.descendants().filterIsInstance<EditText>().single()
        form.tap(Item.KOKORO)
        form.tap("4 pt")
        form.tap("週2回")
        for (invalid in listOf("　 ", "あ".repeat(25))) {
            name.setText(invalid)
            press()
            assertTrue(dialog.isShowing)
            assertNotNull(name.error)
            assertTrue(customs.isEmpty())
        }
        name.setText("英語で日記を書く")
        press()
        val created = customs.single()
        assertEquals(Item.KOKORO, created.pillar)
        assertEquals(4, created.points)
        assertTrue(created.id in selected)
        page.expect("英語で日記を書く", "予定に追加済み", "週2回", "頻度・減点を確認")
    }

    @Test
    fun fullCatalogOffersReplacementPreviewAndKeepsOldRecord() {
        val policy = ScoringPolicy(emptyMap(), mapOf("water" to date))
        prefs.edit().putStringSet("scoring_history", setOf(policy.encode(date)))
            .putStringSet("done", setOf("water@$date")).apply()
        val page = catalog(full)
        page.create("散歩")
        form.expect("散歩", "まだ予定に入っていません", "入れ替える", "あとで")
        assertEquals(full, selected)
        press()
        val list = dialog.listView
        val row = (0 until list.count).first { list.adapter.getItem(it).toString().startsWith("水を") }
        list.performItemClick(list.adapter.getView(row, null, list), row, list.adapter.getItemId(row))
        idle()
        form.expect("散歩", "1 pt → 0 pt", "日別の進捗　1/2 → 0/2", "明日以降", "解除", "記録と服は残ります")
        press()
        assertEquals(full - "water" + customs.single().id, selected)
        assertTrue("water@$date" in prefs.getStringSet("done", null).orEmpty())
        assertFalse("water" in ScoringHistory(prefs).on(date).firstChecks)
        page.expect("散歩", "予定に追加済み")
    }

    @Test
    fun laterKeepsTheSavedHabitReachableAndReplacementCanBeCancelled() {
        val page = catalog(full)
        page.create("植物に水をやる")
        press(AlertDialog.BUTTON_NEGATIVE)
        page.expect("植物に水をやる", "まだ予定に入っていません", "入れ替える")
        page.tap("メンタル")
        page.tap("作った習慣")
        page.tap("植物に水をやるを入れ替える")
        assertEquals(full.size, dialog.listView.count)
        press(AlertDialog.BUTTON_NEGATIVE)
        assertEquals(full, selected)
        page.expect("植物に水をやる", "まだ予定に入っていません")
    }

    @Test
    fun deletionWarnsAboutLostNameAndKeepsRecordAndOriginalValue() {
        val page = catalog(emptySet())
        page.create("日記")
        val id = customs.single().id
        prefs.edit().putStringSet("done", setOf("$id@$date")).apply()
        page.tap("毎日・お試し")
        press(AlertDialog.BUTTON_NEUTRAL)
        form.expect("日記", "削除済み", "元に戻せません", "記録と服", "2 pt → 0 pt", "連続が途切れます")
        press()
        assertTrue(customs.isEmpty() && selected.isEmpty())
        val archived = prefs.getStringSet("ch_archive", null).orEmpty().single()
        assertFalse(archived.contains("日記"))
        assertEquals(2, MigakeruLogic.parseCustom(archived)?.points)
        assertTrue("$id@$date" in prefs.getStringSet("done", null).orEmpty())
        assertFalse(prefs.getString("catalog_genre", null) == "custom")
    }

    @Test
    fun midnightRequiresAnotherConfirmationBeforeSavingOrDeleting() {
        val page = catalog(full)
        page.tap("習慣をつくる")
        val name = form.descendants().filterIsInstance<EditText>().single()
        name.setText("散歩")
        time = time.plusDays(1)
        press()
        assertTrue(customs.isEmpty())
        assertEquals("散歩", name.text.toString())
        press()
        press(AlertDialog.BUTTON_NEGATIVE)
        page.tap("散歩を削除")
        time = time.plusDays(1)
        press()
        assertEquals("散歩", customs.single().label)
        assertEquals(full, selected)
    }

    @Test
    fun firstRunFullSetSwapKeepsTheAutomaticPointAndExcludesItFromCandidates() {
        AiClients.factory = { UnavailableAiClient }
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        controller.get().now = { time }
        controller.setup()
        idle()
        val page = controller.get().window.decorView
        page.tap("スキップ")
        page.tap("未完了：水をコップ1杯飲む")
        page.tap("チャレンジを選ぶ")
        val third = page.descendants().first {
            it.isShown && it.isClickable && it.contentDescription?.endsWith("を追加する") == true
        }
        assertTrue(third.performClick())
        idle()
        assertEquals(3, MigakeruLogic.usedSlots(selected))
        page.create("英語を15分勉強する")
        form.expect("まだ予定に入っていません")
        press()
        val list = dialog.listView
        assertEquals(3, list.count)
        val row = (0 until list.count).first { list.adapter.getItem(it).toString().startsWith("水を") }
        list.performItemClick(list.adapter.getView(row, null, list), row, list.adapter.getItemId(row))
        idle()
        form.expect("2 pt → 1 pt")
        press()
        assertTrue("open_goal" in selected && customs.single().id in selected && "water" !in selected)
        assertTrue("water@$date" in prefs.getStringSet("done", null).orEmpty())
    }
}
