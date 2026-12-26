package com.taigashinohara.migakeru

import android.app.AlertDialog
import android.content.Context
import android.os.Looper
import android.text.Layout
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.ScrollView
import android.widget.TextView
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlertDialog

/**
 * Pre-delivery UI verification on the JVM (docs/UI_VERIFICATION.md).
 *
 * The build VM has no emulator/KVM, so screens are verified here instead:
 * Robolectric launches the real activity with the real layout pass, the
 * structural assertions catch the v0.4.2 failure shape (a content area
 * measuring 0 high = blank screen), and Roborazzi goldens catch visual
 * regressions of the redesign.
 *
 * The activity gets a fixed clock so dates, greetings and historical
 * assertions are repeatable on every host and day.
 *
 * Note: no RoborazziRule — in Roborazzi 1.40 the rule is built around
 * Espresso/Compose capture roots and rejects plain View captures
 * ("captureRoot is required for LastImage"). The core captureRoboImage()
 * processes record/verify itself from the roborazzi.test.* properties.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h915dp")
class MainActivityScreenTest {

    private val fixedTime = ZonedDateTime.of(2026, 11, 28, 14, 0, 0, 0, ZoneId.of("Asia/Tokyo"))

    /** Goldens live in the source tree so they are committed and verify
     *  runs compare against them. The 2% change threshold absorbs the
     *  flame buddy's animation shimmer; a blank screen is a ~100% diff. */
    private val shotOptions = RoborazziOptions(
        compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.02f),
    )

    private fun shot(activity: MainActivity, name: String) {
        activity.window.decorView.captureRoboImage(
            File("src/test/screenshots/$name.png"),
            shotOptions,
        )
    }

    private fun seedPrefs(obDone: Boolean, introDone: Boolean) {
        RuntimeEnvironment.getApplication()
            .getSharedPreferences("migakeru", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("ob_done", obDone)
            .putBoolean("intro_done", introDone)
            .apply()
    }

    private fun launch(obDone: Boolean, introDone: Boolean = true): MainActivity {
        // v0.16.0: no on-device AI under Robolectric — the buddy
        // speaks the rule-based lines, deterministically.
        AiClients.factory = { UnavailableAiClient }
        seedPrefs(obDone, introDone)
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        controller.get().now = { fixedTime }
        val activity = controller.setup().get()
        settle(activity.window.decorView)
        return activity
    }

    /** Run posted layout/animation work, then pin any alpha the staggered
     *  onboarding fade-in may have left mid-flight. */
    private fun settle(root: View) {
        Robolectric.getForegroundThreadScheduler().advanceBy(3, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
        fun pin(v: View) {
            v.alpha = 1f
            if (v is ViewGroup) for (i in 0 until v.childCount) pin(v.getChildAt(i))
        }
        pin(root)
    }

    private fun allViews(root: View, out: MutableList<View> = mutableListOf()): List<View> {
        out.add(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) allViews(root.getChildAt(i), out)
        return out
    }

    private fun texts(root: View): List<String> =
        allViews(root).flatMap { v ->
            // 文字をアイコンに置き換えた所は、読み上げ名で同じ意味が伝わることを確かめる。
            listOfNotNull((v as? TextView)?.text?.toString(), v.contentDescription?.toString())
        }

    /** The v0.4.2 blank-screen guard: something must actually be laid out. */
    private fun assertNonBlank(activity: MainActivity, vararg expected: String) {
        val root = activity.window.decorView
        assertTrue("decor view has no height", root.height > 0)
        val scroll = allViews(root).filterIsInstance<ScrollView>().firstOrNull()
        assertTrue("no ScrollView in tree", scroll != null)
        assertTrue("scroll view measured 0 high (blank screen shape)", scroll!!.height > 0)
        val page = scroll.getChildAt(0) as? ViewGroup
        assertTrue("page has no children", page != null && page.childCount > 0)
        assertTrue("page measured 0 high (blank screen shape)", page!!.height > 0)
        val found = texts(root)
        assertTrue("no text rendered at all", found.isNotEmpty())
        for (e in expected) {
            assertTrue("missing text '$e' (found: $found)", found.any { it.contains(e) })
        }
    }

    private fun clickTab(activity: MainActivity, name: String) {
        val root = activity.window.decorView
        val btn = allViews(root).firstOrNull {
            it.isClickable && ((it as? Button)?.text?.toString() == name || it.contentDescription?.toString() == name)
        }
        assertTrue("tab button '$name' not found", btn != null)
        btn!!.performClick()
        settle(root)
    }

    @Test
    fun onboardingEntry_rendersNonBlank() {
        val activity = launch(obDone = false)
        assertNonBlank(activity, "何度でも、新しい自分を着ていこう。")
        shot(activity, "onboarding_entry")
    }

    @Test
    fun onboardingChoosesHabitsWithoutRecordingAndRestoresSelection() {
        val activity = launch(obDone = false)
        val prefs = activity.getSharedPreferences("migakeru", Context.MODE_PRIVATE)
        fun choices(screen: MainActivity) = allViews(screen.window.decorView)
            .filterIsInstance<CheckBox>().filter { it.isChecked }.map { it.text.toString() }
        clickTab(activity, "次へ")
        assertTrue("page must not be an unnamed tap target", allViews(activity.window.decorView).none { it is ScrollView && it.isClickable })
        clickTab(activity, "見た目を整えたい")
        assertNonBlank(activity, "今日の習慣を選ぼう", "休んでも減点はありません", "今日をはじめる")
        assertEquals(listOf("肌を保湿する", "髪を整える"), choices(activity))
        clickTab(activity, "髪を整える")
        val restored = recreated(activity)
        assertEquals(listOf("肌を保湿する"), choices(restored))
        shot(restored, "onboarding_choices")
        val start = allViews(restored.window.decorView).filterIsInstance<Button>().single { it.text == "今日をはじめる" }
        clickTab(restored, "肌を保湿する")
        assertTrue(!start.isEnabled)
        clickTab(restored, "髪を整える")
        assertTrue(start.isEnabled)
        assertTrue(!prefs.contains("done") && !prefs.contains("ch_set"))
        clickTab(restored, "今日をはじめる")
        assertNonBlank(restored, "今日の予定", "未完了：髪を整える", "0/1")
        assertEquals(setOf(MigakeruLogic.OPEN_GOAL_ID, "hair"), prefs.getStringSet("ch_set", null))
    }

    /** Sentences break at phrases and balance their lines, whatever the
     *  device locale: no "午後|も…" mid-phrase break, no one-character tail
     *  such as "置けるよ|。" (seen on a real device in the sky invitation).
     *  Every label shares the setting, so the sky card is checked next to
     *  the buddy's line. */
    @Test
    fun sentences_breakByPhraseAndBalanced() {
        val activity = launch(obDone = true)
        val all = allViews(activity.window.decorView)
        val bar = all.first { it.contentDescription?.toString()?.startsWith("応援キャラの挨拶") == true }
        val sentences = listOf(
            all.filterIsInstance<TextView>().first { it.text.toString().startsWith("天気に合うチャレンジを") },
            allViews(bar).filterIsInstance<TextView>().first { it.text.length > 8 },
        )
        for (t in sentences) {
            assertEquals("balanced breaks: ${t.text}", Layout.BREAK_STRATEGY_BALANCED, t.breakStrategy)
            assertEquals("Japanese locale: ${t.text}", "ja", t.textLocale.language)
        }
    }

    /** Large system font: the heading row's date and progress must stay
     *  inside the screen (the v0.15.0 header clipped "0/3" at the edge),
     *  and the progress reads as a sentence, not as dots. */
    @Test
    fun todayScreen_headerFitsAtLargeFontScale() {
        RuntimeEnvironment.setFontScale(2.0f)
        try {
            val activity = launch(obDone = true)
            val root = activity.window.decorView
            val progress = allViews(root).filterIsInstance<TextView>().firstOrNull {
                it.contentDescription?.matches(Regex("\\d+件中\\d+件完了")) == true
            } ?: throw AssertionError("progress has no accessibility description")
            val right = IntArray(2).also { progress.getLocationOnScreen(it) }[0] + progress.width
            assertTrue("progress clipped: right=$right of ${root.width}", right <= root.width)
            val needed = progress.layout.getLineWidth(0) + progress.paddingLeft + progress.paddingRight
            assertTrue("progress text wider than its view", progress.width >= needed.toInt())
            val dateView = allViews(root).filterIsInstance<TextView>().first { it.text.contains("月") && it.text.contains("日（") }
            val dateRight = IntArray(2).also { dateView.getLocationOnScreen(it) }[0] + dateView.width
            val dateBottom = IntArray(2).also { dateView.getLocationOnScreen(it) }[1] + dateView.height
            val progressAt = IntArray(2).also { progress.getLocationOnScreen(it) }
            assertTrue("date clipped", dateRight <= root.width)
            assertTrue("date overlaps progress", dateRight <= progressAt[0] + 1 || dateBottom <= progressAt[1])
            shot(activity, "today_large_font")
        } finally {
            RuntimeEnvironment.setFontScale(1.0f)
        }
    }

    /** 文字1.3倍でも幅があれば、習慣アイコンと横並びの統計を保つ。 */
    @Test
    @Config(qualifiers = "w411dp-h915dp")
    fun largerTextKeepsIconsAndColumnsWhenTheyFit() {
        RuntimeEnvironment.setFontScale(1.3f)
        try {
            val activity = launch(obDone = true)
            fun views() = allViews(activity.window.decorView)
            assertTrue(views().any { it is ChallengeIconView })
            shot(activity, "today_font_1_3")
            clickTab(activity, "鏡")
            fun top(prefix: String) = views().first { it.contentDescription?.startsWith(prefix) == true }.top
            assertEquals(top("累計ポイント"), top("いまの連続"))
            assertEquals(top("累計ポイント"), top("チャレンジ枠"))
            views().filterIsInstance<ScrollView>().first().scrollTo(0, 420)
            settle(activity.window.decorView)
            shot(activity, "mirror_font_1_3")
        } finally {
            RuntimeEnvironment.setFontScale(1.0f)
        }
    }

    @Test
    fun mirrorScreen_weekNavigationReturnsToThisWeek() {
        val activity = launch(obDone = true)
        fun shows(text: String) = allViews(activity.window.decorView).any { (it as? TextView)?.text?.toString() == text }
        clickTab(activity, "鏡")
        clickTab(activity, "前の週")
        assertTrue(shows("11月16日の週"))
        clickTab(activity, "前の週")
        assertTrue(shows("11月9日の週"))
        clickTab(activity, "今週へ")
        assertTrue(shows("今週"))
        val next = allViews(activity.window.decorView).first { it.contentDescription?.toString() == "次の週" }
        assertTrue("future weeks must stay locked", !next.isEnabled)
    }

    @Test
    fun mirrorScreen_profileButtonMeetsTouchTarget() {
        val activity = launch(obDone = true)
        clickTab(activity, "鏡")
        val btn = allViews(activity.window.decorView)
            .first { it.isClickable && it.contentDescription?.toString() == "プロフィール" }
        val min = (48 * activity.resources.displayMetrics.density).toInt()
        assertTrue("profile button ${btn.height}px < 48dp ($min px)", btn.height >= min)
    }

    @Test
    fun shopKeeperFollowsTheClockAndPrioritizesAchievements() {
        val waiting = FlameFaceView.Mood.WAIT
        assertEquals(Tomoshi.Activity.NAP, Tomoshi.activity(4, waiting))
        assertEquals(Tomoshi.Activity.TEA, Tomoshi.activity(5, waiting))
        assertEquals(Tomoshi.Activity.BOOK, Tomoshi.activity(11, waiting))
        assertEquals(Tomoshi.Activity.WAVE, Tomoshi.activity(17, waiting))
        assertEquals(Tomoshi.Activity.NAP, Tomoshi.activity(23, waiting))
        assertEquals(Tomoshi.Activity.CHEER, Tomoshi.activity(23, FlameFaceView.Mood.PROUD))
        assertEquals(Tomoshi.Activity.WAVE, Tomoshi.activity(8, FlameFaceView.Mood.WELCOME))
    }

    @Test
    fun tomoshiAcrossTheDayAndAllDone() {
        seedPrefs(obDone = true, introDone = true)
        AiClients.factory = { UnavailableAiClient }
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        val activity = controller.get()
        var time = fixedTime.withHour(7)
        activity.now = { time }
        controller.setup()
        val root = activity.window.decorView
        settle(root)
        shot(activity, "tomoshi_morning")
        for ((hour, name) in listOf(18 to "tomoshi_evening", 23 to "tomoshi_night")) {
            controller.pause()
            time = fixedTime.withHour(hour)
            controller.resume()
            settle(root)
            assertEquals(hour, allViews(root).filterIsInstance<LaundryShop>().single().sky.hour)
            shot(activity, name)
        }
        val rows = allViews(root).filter { it.isClickable && it.contentDescription?.startsWith("未完了：") == true }
        assertTrue(rows.isNotEmpty())
        rows.forEach { it.performClick() }
        settle(root)
        assertEquals(FlameFaceView.Mood.PROUD, allViews(root).filterIsInstance<FlameFaceView>().single().mood)
        shot(activity, "tomoshi_all_done")
    }

    @Test
    fun washingMachine_opensItsOwnSceneAndRestoresIt() {
        val activity = launch(obDone = true)
        val machine = allViews(activity.window.decorView).filterIsInstance<Button>()
            .first { it.contentDescription?.startsWith("みための窓") == true }
        assertTrue(machine.width > 0 && machine.height > 0)
        machine.performClick()
        settle(activity.window.decorView)
        assertNonBlank(activity, "ガラスの入り江")
        val restored = recreated(activity)
        assertNonBlank(restored, "ガラスの入り江")
        pressBack(restored)
        assertNonBlank(restored, "今日の予定")
    }

    @Test
    fun laundry_countsOnlyRealCompletions() {
        val ids = setOf("walk", "kintore", "nails", "meditation", MigakeruLogic.OPEN_GOAL_ID, "unknown")
        assertEquals(mapOf(Drum.SUN to 2, Drum.STAR to 1, Drum.MOON to 1), Drum.counts(ids))
    }

    @Test
    fun laundry_windowsAndRoofFollowDatesWithoutWritingRecords() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("migakeru", Context.MODE_PRIVATE)
        prefs.edit().putStringSet("done", setOf("walk@2026-11-28", "meditation@2026-11-28", "skin@2026-11-27")).apply()
        val activity = launch(obDone = true)
        val before = prefs.getStringSet("done", emptySet())!!.toSet()
        clickTab(activity, "窓をのぞく")
        assertNonBlank(activity, "月の海", "こころ　今日 1件")
        shot(activity, "drum")
        clickTab(activity, "からだ")
        assertNonBlank(activity, "夕焼けの海", "からだ　今日 1件")
        clickTab(activity, "みため")
        assertNonBlank(activity, "ガラスの入り江", "みため　今日 0件")
        clickTab(activity, "屋上を見る")
        assertNonBlank(activity, "屋上　11月28日", "からだ 1件　こころ 1件")
        shot(activity, "roof")
        clickTab(activity, "前の日")
        assertNonBlank(activity, "屋上　11月27日", "みため 1件")
        clickTab(activity, "次の日")
        assertNonBlank(activity, "屋上　11月28日")
        assertEquals(before, prefs.getStringSet("done", emptySet()))
    }

    @Test
    fun todayScreen_rendersNonBlank() {
        val activity = launch(obDone = true)
        // The slim bar reports only today’s earned points.
        assertNonBlank(activity, "今日の予定", "からだ", "pt")
    }

    /** v0.12.0: the accumulation greets with the running total.
     *  v0.15.0: it lives on the 鏡 now — 今日 no longer carries it.
     *  Dates are seeded relative to the real today: java.time reads
     *  the wall clock under Robolectric, not the pinned scheduler. */
    @Test
    fun todayScreen_showsPrideStrip() {
        val today = fixedTime.toLocalDate()
        fun key(id: String, d: java.time.LocalDate) = "$id@$d"
        RuntimeEnvironment.getApplication()
            .getSharedPreferences("migakeru", Context.MODE_PRIVATE)
            .edit()
            .putStringSet(
                "done",
                setOf(
                    key("walk", today),
                    key("skin", today.minusDays(1)),
                    key("nails", today.minusDays(4)),
                ),
            )
            .apply()
        val activity = launch(obDone = true)
        clickTab(activity, "鏡")
        assertNonBlank(activity, "累計 3 回できた")
    }

    @Test
    fun todayScreen_firstRun_showsIntroCard() {
        val activity = launch(obDone = true, introDone = false)
        assertNonBlank(activity, "今日の予定", "はじめに")
    }

    /** v0.7.0: the catalog is reached from 今日 and lists the challenges. */
    @Test
    fun catalogScreen_rendersNonBlank() {
        val activity = launch(obDone = true)
        val root = activity.window.decorView
        val btn = allViews(root).filterIsInstance<Button>()
            .firstOrNull { it.text.toString() == "チャレンジを選ぶ" }
        assertTrue("catalog button not found", btn != null)
        btn!!.performClick()
        settle(root)
        assertNonBlank(activity, "チャレンジ", "予定の枠", "筋トレに行く")
        shot(activity, "catalog")
    }

    /** v0.10.0: a genre chip filters the catalog to that shelf. */
    @Test
    fun catalogGenre_filtersToShelf() {
        val activity = launch(obDone = true)
        val root = activity.window.decorView
        val btn = allViews(root).filterIsInstance<Button>()
            .firstOrNull { it.text.toString() == "チャレンジを選ぶ" }
        assertTrue("catalog button not found", btn != null)
        btn!!.performClick()
        settle(root)
        val chip = allViews(root).filterIsInstance<TextView>()
            .firstOrNull { it.text.toString() == "メンタル" }
        assertTrue("genre chip not found", chip != null)
        chip!!.performClick()
        settle(root)
        assertNonBlank(activity, "メンタル", "ありがとうを伝える")
        val selected = allViews(root).filterIsInstance<TextView>().single { it.text.toString() == "メンタル" }
        assertTrue(selected.isSelected)
        assertTrue(selected.height >= 48 * activity.resources.displayMetrics.density)
        shot(activity, "catalog_genre")
    }

    /** v0.15.0: the mirror is the accumulation's home now. */
    @Test
    fun mirrorScreen_rendersNonBlank() {
        val activity = launch(obDone = true)
        clickTab(activity, "鏡")
        assertNonBlank(activity, "積み重ね", "プロフィール", "ポイント")
        shot(activity, "mirror")
    }

    /** v0.15.0: the guide is reached from the catalog, not a tab. */
    private fun openGuide(activity: MainActivity) {
        clickTab(activity, "チャレンジを選ぶ")
        clickTab(activity, "やり方図鑑")
    }

    @Test
    fun guideScreen_rendersNonBlank() {
        val activity = launch(obDone = true)
        openGuide(activity)
        // v0.11.2: pillar sections organise the shelf.
        assertNonBlank(activity, "やり方図鑑", "からだ", "みため", "こころ", "爪と手")
        shot(activity, "guide")
    }

    /** v0.11.2: a guide page can set its challenge on the spot. */
    @Test
    fun guideScreen_canSetChallengeFromGuide() {
        val activity = launch(obDone = true)
        val prefs = RuntimeEnvironment.getApplication()
            .getSharedPreferences("migakeru", Context.MODE_PRIVATE)
        // One set challenge in three slots: room to add from the guide.
        prefs.edit().putStringSet("ch_set", setOf("walk")).apply()
        openGuide(activity)
        val root = activity.window.decorView
        val box = allViews(root).firstOrNull { it.contentDescription?.toString() == "爪と手" }
        assertTrue("guide box not found", box != null)
        box!!.performClick()
        settle(root)
        val setBtn = allViews(root).filterIsInstance<Button>()
            .firstOrNull { it.text.toString() == "追加する" }
        assertTrue("set button not found", setBtn != null)
        setBtn!!.performClick()
        settle(root)
        val set = prefs.getStringSet("ch_set", emptySet()) ?: emptySet()
        assertTrue("nails not added to set: $set", "nails" in set)
        assertNonBlank(activity, "セット中")
    }

    /** v0.15.0: personal things live behind the mirror's profile button.
     *  v0.16.0: the on-device AI diagnostics card joins them. */
    @Test
    fun profileScreen_rendersNonBlank() {
        val activity = launch(obDone = true)
        clickTab(activity, "鏡")
        clickTab(activity, "プロフィール")
        assertNonBlank(activity, "プロフィール", "ヘルスケア連携", "相棒のひとこと", "プライバシーポリシー")
        shot(activity, "profile")
    }

    /** v0.16.1 regression: the diagnostics result must re-render the
     *  profile — with the wrong screen check the card froze on
     *  「確認中...」 forever (found on a real device). The fake client
     *  reports UNAVAILABLE, so the answer is the "cannot use" line. */
    @Test
    fun profileAiDiagnostics_completesAndShowsResult() {
        val activity = launch(obDone = true)
        clickTab(activity, "鏡")
        clickTab(activity, "プロフィール")
        clickTab(activity, "相棒のひとこと")
        clickTab(activity, "状態を確認")
        val found = texts(activity.window.decorView)
        assertTrue("busy state must clear: $found", found.none { it.contains("確認中") })
        assertTrue("result must show: $found", found.any { it.contains("この端末ではAIを使えません") })
    }

    /** v0.13.1: opening the app must land on the doing — the checklist
     *  comes first in the page's reading order, the sky follows it.
     *  v0.15.0: no statistics strip closes the page anymore — the
     *  accumulation has exactly one home, the 鏡. */
    @Test
    fun todayScreen_checklistFirstSkyThenStrip() {
        val activity = launch(obDone = true)
        val found = texts(activity.window.decorView)
        val listAt = found.indexOfFirst { it.contains("今日の予定") }
        val skyAt = found.indexOfFirst { it.contains("今日の空") }
        assertTrue("checklist heading missing: $found", listAt >= 0)
        assertTrue("sky card missing: $found", skyAt > listAt)
        assertTrue("no stats on today: $found", found.none { it.contains("積み重ね") })
        shot(activity, "today")
    }

    /** v0.13.0: with the permission granted and a rainy cache seeded,
     *  the sky card offers one indoor pick; tapping adds it as a bonus
     *  row outside the user's set. */
    @Test
    fun skyCard_offersPickAndAddsBonus() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(android.Manifest.permission.ACCESS_COARSE_LOCATION)
        val prefs = app.getSharedPreferences("migakeru", Context.MODE_PRIVATE)
        val today = fixedTime.toLocalDate()
        prefs.edit().putBoolean("sky_enabled", true).apply()
        SkyWeather.writeCache(
            prefs, today,
            MigakeruLogic.DaySky(61, 18.0, 10.0, 2.0, 80, 12.0),
        )
        val activity = launch(obDone = true)
        assertTrue(allViews(activity.window.decorView).filterIsInstance<LaundryShop>().single().sky.rain)
        assertNonBlank(activity, "今日の空", "雨・18℃", "室内でできるやつを置いといたよ。")
        val root = activity.window.decorView
        val addBtn = allViews(root).filterIsInstance<Button>()
            .firstOrNull { it.contentDescription?.endsWith("を今日の分に足す") == true }
        assertTrue("sky add button not found (texts: ${texts(root)})", addBtn != null)
        addBtn!!.performClick()
        settle(root)
        assertNonBlank(activity, "空のおすすめ")
        val bonus = prefs.getStringSet("sky_bonus", emptySet()) ?: emptySet()
        assertTrue("bonus not stored: $bonus", bonus.any { it.endsWith("@$today") })
        val key = bonus.single { it.endsWith("@$today") }
        val item = MigakeruLogic.itemById(key.substringBefore("@"))!!
        val row = allViews(root).single { it.contentDescription == "未完了：${item.label}" }
        val drum = allViews(root).single { it.contentDescription?.startsWith("${item.pillar}の窓") == true }
        row.performClick()
        settle(root)
        assertTrue(drum.isShown && drum.contentDescription.contains("今日1件"))
        assertTrue(row.contentDescription == "完了：${item.label}")
        row.performClick()
        settle(root)
        assertTrue(drum.contentDescription.contains("今日0件"))
        assertTrue(key !in prefs.getStringSet("done", emptySet()).orEmpty())
    }

    @Test
    fun permissionDeniedHidesCachedForecastFromTheShop() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).denyPermissions(android.Manifest.permission.ACCESS_COARSE_LOCATION)
        val prefs = app.getSharedPreferences("migakeru", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("sky_enabled", true).apply()
        SkyWeather.writeCache(prefs, fixedTime.toLocalDate(), MigakeruLogic.DaySky(73, 2.0, -1.0, 0.0, 90, 10.0))
        val activity = launch(obDone = true)
        val shop = allViews(activity.window.decorView).filterIsInstance<LaundryShop>().single()
        assertTrue(shop.sky.forecast == null)
        assertNonBlank(activity, "今日の予定")
    }

    /** v0.13.0: settlement folds a done sky bonus in as pure gain and a
     *  missed one as exactly zero — the bonus can never cost points. */
    @Test
    fun skyBonus_settlesAsPureGain() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("migakeru", Context.MODE_PRIVATE)
        val today = fixedTime.toLocalDate()
        val fmt = java.time.format.DateTimeFormatter.ISO_LOCAL_DATE
        fun key(id: String, d: java.time.LocalDate) = "$id@${d.format(fmt)}"
        prefs.edit()
            .putString("score_settled_until", today.minusDays(3).format(fmt))
            .putStringSet(
                "sky_bonus",
                setOf(key("plank", today.minusDays(2)), key("plank", today.minusDays(1))),
            )
            .putStringSet("done", setOf(key("plank", today.minusDays(1))))
            .apply()
        launch(obDone = true)
        // Only yesterday's bonus was done; the missed one adds nothing
        // and subtracts nothing. No set history exists, so the set side
        // contributes zero too.
        assertTrue(
            "score_total should be exactly the done bonus's points",
            prefs.getInt("score_total", -1) == MigakeruLogic.pointsOf("plank"),
        )
    }

    // ---- v0.15.1: 画面の復元とバック操作 ----

    private fun recreated(activity: MainActivity): MainActivity {
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        val state = android.os.Bundle()
        // Same path the system takes on rotation / process re-creation.
        val m = android.app.Activity::class.java.getDeclaredMethod("performSaveInstanceState", android.os.Bundle::class.java)
        m.isAccessible = true
        m.invoke(activity, state)
        controller.get().now = { fixedTime }
        val next = controller.setup(state).get()
        settle(next.window.decorView)
        return next
    }

    /** What the system does for a back gesture on API 33+: invoke the
     *  top registered OnBackInvokedCallback — ours on a sub-screen, the
     *  Activity's default (onBackPressed → finish) otherwise. */
    private fun pressBack(activity: MainActivity) {
        // Activity hands out a proxy; unwrap to the real (hidden) dispatcher.
        fun field(o: Any, name: String): Any? =
            generateSequence<Class<*>>(o.javaClass) { it.superclass }
                .firstNotNullOfOrNull { c -> runCatching { c.getDeclaredField(name) }.getOrNull() }
                ?.also { it.isAccessible = true }?.get(o)
        var dispatcher: Any = activity.onBackInvokedDispatcher
        while (true) dispatcher = field(dispatcher, "mActualDispatcher") ?: break
        val getTop = dispatcher.javaClass.getMethod("getTopCallback")
        val top = getTop.invoke(dispatcher) as android.window.OnBackInvokedCallback
        top.onBackInvoked()
        settle(activity.window.decorView)
    }

    @Test
    fun guideScreen_survivesRecreate() {
        val activity = launch(obDone = true)
        openGuide(activity)
        val next = recreated(activity)
        assertNonBlank(next, "やり方図鑑", "からだ")
    }

    @Test
    fun profileScreen_survivesRecreate() {
        val activity = launch(obDone = true)
        clickTab(activity, "鏡")
        clickTab(activity, "プロフィール")
        val next = recreated(activity)
        assertNonBlank(next, "プロフィール", "ヘルスケア連携")
    }

    @Test
    fun back_guideToCatalogToToday() {
        val activity = launch(obDone = true)
        openGuide(activity)
        pressBack(activity)
        assertNonBlank(activity, "‹ 今日にもどる")
        assertTrue("catalog back must not finish yet", !activity.isFinishing)
        pressBack(activity)
        assertNonBlank(activity, "今日")
        assertTrue("still on catalog", texts(activity.window.decorView).none { it.contains("‹ 今日にもどる") })
        assertTrue("sub-screen back must not finish", !activity.isFinishing)
        pressBack(activity)
        assertTrue("today is top: back leaves the app", activity.isFinishing)
    }

    @Test
    fun back_profileToMirrorToTodayThenLeaves() {
        val activity = launch(obDone = true)
        clickTab(activity, "鏡")
        clickTab(activity, "プロフィール")
        pressBack(activity)
        assertTrue("profile back returns to the mirror", texts(activity.window.decorView).none { it.contains("ヘルスケア連携") })
        assertTrue("mirror has no today heading", texts(activity.window.decorView).none { it == "今日の予定" })
        assertTrue("profile back must not finish", !activity.isFinishing)
        pressBack(activity)
        assertNonBlank(activity, "今日の予定")
        assertTrue("mirror back returns to today, not out", !activity.isFinishing)
        pressBack(activity)
        assertTrue("today is the only exit", activity.isFinishing)
    }

    @Test
    fun back_mirrorToToday() {
        val activity = launch(obDone = true)
        clickTab(activity, "鏡")
        pressBack(activity)
        assertNonBlank(activity, "今日の予定")
        assertTrue("mirror back must not finish", !activity.isFinishing)
    }

    /** API 26–32 path: no dispatcher, onBackPressed does the same. */
    @Test
    fun back_onBackPressed_matchesGesture() {
        val activity = launch(obDone = true)
        openGuide(activity)
        activity.onBackPressed()
        settle(activity.window.decorView)
        assertNonBlank(activity, "‹ 今日にもどる")
        activity.onBackPressed()
        activity.onBackPressed()
        assertTrue("today back should finish", activity.isFinishing)
    }

    @Test
    fun back_duringOnboarding_isNotIntercepted() {
        val activity = launch(obDone = false)
        pressBack(activity)
        assertTrue("first page back falls through to the system", activity.isFinishing)
    }

    @Test
    fun back_duringOnboarding_returnsToPreviousPage() {
        val activity = launch(obDone = false)
        clickTab(activity, "次へ")
        pressBack(activity)
        assertTrue("page back must not leave the app", !activity.isFinishing)
        assertNonBlank(activity, "何度でも、新しい自分を着ていこう")
    }

    @Test
    @Config(qualifiers = "w320dp-h569dp")
    fun compactTodayKeepsFirstActionAboveNavigation() {
        RuntimeEnvironment.setFontScale(2.0f)
        try {
            val activity = launch(obDone = false)
            clickTab(activity, "スキップ")
            val root = activity.window.decorView
            settle(root)
            val row = allViews(root).first { it.contentDescription?.startsWith("未完了：") == true }
            val nav = allViews(root).filterIsInstance<Button>().first { it.text == "今日" }
            fun y(v: View) = IntArray(2).also { v.getLocationOnScreen(it) }[1]
            assertTrue(row.height > 0 && y(row) >= 0 && y(row) + row.height <= y(nav))
            assertEquals(1, allViews(root).count { it.isClickable && it.contentDescription == "窓をのぞく" })
            shot(activity, "compact_today")
        } finally {
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    /** Skip lands on 今日 with two actions and the separate goal credit. */
    @Test
    fun skip_landsOnTodayWithTwoActionsAndGoal() {
        val activity = launch(obDone = false)
        clickTab(activity, "スキップ")
        assertNonBlank(activity, "今日の予定", "水をコップ1杯飲む", "好きな曲を1曲聴く", "自動加点1ポイント")
        val labels = allViews(activity.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue("automatic credit must be visible without TalkBack", "目標の確認 +1 pt（自動・予定外）" in labels)
        assertTrue("credit cancellation must have its own button", "取り消す" in labels)
        assertTrue(
            "catalog must not be the landing screen",
            texts(activity.window.decorView).none { it.contains("‹ 今日にもどる") },
        )
        val prefs = RuntimeEnvironment.getApplication()
            .getSharedPreferences("migakeru", Context.MODE_PRIVATE)
        assertEquals(
            setOf(MigakeruLogic.OPEN_GOAL_ID, "water", "music"),
            prefs.getStringSet("ch_set", emptySet()),
        )
        shot(activity, "today_first_run")
    }

    @Test
    fun emptySet_explainsHowToChoose() {
        RuntimeEnvironment.getApplication()
            .getSharedPreferences("migakeru", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("ch_init", true)
            .putStringSet("ch_set", emptySet())
            .commit()
        val activity = launch(obDone = true)
        assertNonBlank(activity, "今日の分は、まだない")
    }

    private fun dialogShot(name: String) {
        val decor = ShadowAlertDialog.getLatestDialog().window!!.decorView
        settle(decor)
        // View の撮影は画面本体の中しか探さないので、ダイアログは描いた絵を渡す。
        val image = android.graphics.Bitmap.createBitmap(decor.width, decor.height, android.graphics.Bitmap.Config.ARGB_8888)
        decor.draw(android.graphics.Canvas(image).apply { drawColor(0xFF10132F.toInt()) })
        image.captureRoboImage(File("src/test/screenshots/$name.png"), shotOptions)
    }

    /** ダイアログも画面と同じ色と丸みで出る。端末標準の灰色と青緑には戻さない。 */
    @Test
    fun dialogs_followTheArtDirection() {
        val activity = launch(obDone = true)
        clickTab(activity, "チャレンジを選ぶ")
        clickTab(activity, "習慣をつくる")
        dialogShot("dialog_create")
        clickTab(activity, "セット中の頻度・減点を確認")
        dialogShot("dialog_list")
        clickTab(activity, "鏡")
        clickTab(activity, "プロフィール")
        clickTab(activity, "目標")
        dialogShot("dialog_goal")
        MainActivity::class.java.getDeclaredMethod("showReminderTimePicker").apply { isAccessible = true }.invoke(activity)
        dialogShot("dialog_time")
    }

    @Test
    @Config(sdk = [35], qualifiers = "w411dp-h915dp", fontScale = 1.3f)
    fun createDialog_largerFont() {
        val activity = launch(obDone = true)
        clickTab(activity, "チャレンジを選ぶ")
        clickTab(activity, "習慣をつくる")
        dialogShot("dialog_create_font_1_3")
    }

    @Test
    @Config(sdk = [35], qualifiers = "w411dp-h915dp", fontScale = 1.3f)
    fun otherScreens_largerFont() {
        val activity = launch(obDone = true)
        clickTab(activity, "窓をのぞく")
        shot(activity, "drum_font_1_3")
        clickTab(activity, "今日")
        clickTab(activity, "チャレンジを選ぶ")
        shot(activity, "catalog_font_1_3")
        clickTab(activity, "鏡")
        clickTab(activity, "プロフィール")
        shot(activity, "profile_font_1_3")
    }

    @Test
    @Config(sdk = [35], qualifiers = "w393dp-h915dp", fontScale = 1.6f)
    fun onboardingLargeFont_stacksTheThreeSteps() {
        shot(launch(obDone = false), "onboarding_large_font")
    }

    /** 360dp・1.3倍では、横並びだとカテゴリ名が「から／だ」と折れる。 */
    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp", fontScale = 1.3f)
    fun dialogs_narrowWithLargerFont() {
        val activity = launch(obDone = true)
        clickTab(activity, "チャレンジを選ぶ")
        clickTab(activity, "習慣をつくる")
        dialogShot("dialog_create_narrow")
        val names = allViews(ShadowAlertDialog.getLatestDialog().window!!.decorView)
            .filterIsInstance<android.widget.RadioButton>().filter { it.text.toString() in listOf(Item.KARADA, Item.MITAME, Item.KOKORO) }
        assertEquals(3, names.size)
        names.forEach { assertEquals("${it.text} が折れている", 1, it.lineCount) }
        clickTab(activity, "鏡")
        clickTab(activity, "プロフィール")
        clickTab(activity, "目標")
        dialogShot("dialog_goal_narrow")
    }

    @Test
    fun privacyPolicy_followsTheArtDirection() {
        val activity = Robolectric.buildActivity(PermissionsRationaleActivity::class.java).setup().get()
        settle(activity.window.decorView)
        activity.window.decorView.captureRoboImage(File("src/test/screenshots/privacy.png"), shotOptions)
        allViews(activity.window.decorView).first { (it as? Button)?.text == "‹ もどる" }.performClick()
        assertTrue(activity.isFinishing)
    }

    @Test
    fun skyDialog_namesTheRealScreen() {
        val activity = launch(obDone = true)
        clickTab(activity, "天気を使う")
        val dialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
        val message = shadowOf(dialog).message?.toString()
            ?: throw AssertionError("dialog has no message")
        assertTrue(message.contains("プロフィール"))
        assertTrue("dialog still names a missing screen: $message", !message.contains("わたし"))
    }

    @Test
    fun startupError_offersRetryAndHidesTheStack() {
        val activity = launch(obDone = true)
        val method = MainActivity::class.java.getDeclaredMethod("showError", Throwable::class.java)
        method.isAccessible = true
        method.invoke(activity, IllegalStateException("probe"))
        settle(activity.window.decorView)
        fun shown() = allViews(activity.window.decorView)
            .filter { it.isShown }
            .filterIsInstance<TextView>()
            .map { it.text?.toString().orEmpty() }
        val found = shown()
        assertTrue("plain error missing: $found", found.any { it.contains("うまく開けなかった") })
        assertTrue("retry missing: $found", found.any { it == "もう一度開く" })
        assertTrue("stack is visible by default: $found", found.none { it.contains("IllegalStateException") })
        clickTab(activity, "詳しく")
        assertTrue(shown().any { it.contains("IllegalStateException") })
    }

    @Test
    fun catalog_isOneColumnAtFontScale1_3() {
        RuntimeEnvironment.setFontScale(1.3f)
        try {
            val activity = launch(obDone = true)
            clickTab(activity, "チャレンジを選ぶ")
            val cards = allViews(activity.window.decorView).filter {
                it is ViewGroup && it.contentDescription?.toString()?.contains("ポイント") == true
            }
            assertTrue("no catalog cards", cards.isNotEmpty())
            val rows = cards.map { it.parent as android.view.ViewGroup }.distinct()
            assertTrue(
                "a row still has two cards: ${rows.map { it.childCount }}",
                rows.all { it.childCount == 1 },
            )
        } finally {
            RuntimeEnvironment.setFontScale(1.0f)
        }
    }
}
