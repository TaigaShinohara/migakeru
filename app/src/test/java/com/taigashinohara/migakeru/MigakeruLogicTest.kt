package com.taigashinohara.migakeru

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class MigakeruLogicTest {

    private val wed = LocalDate.of(2026, 11, 18) // Wednesday

    @Test
    fun picksExactlyOnePerPillar() {
        val picks = MigakeruLogic.pickToday(wed, emptyMap(), emptySet())
        assertEquals(3, picks.size)
        assertEquals(
            listOf(Item.KARADA, Item.MITAME, Item.KOKORO),
            picks.map { it.pillar },
        )
    }

    @Test
    fun trainingDayPrefersKintore() {
        val picks = MigakeruLogic.pickToday(wed, emptyMap(), emptySet())
        assertEquals("kintore", picks.first { it.pillar == Item.KARADA }.id)
    }

    @Test
    fun graduatedItemsAreExcluded() {
        val picks = MigakeruLogic.pickToday(wed, emptyMap(), setOf("kintore"))
        assertFalse(picks.any { it.id == "kintore" })
    }

    @Test
    fun recentPicksAreAvoidedWhenPossible() {
        val recent = mapOf("kintore" to wed.minusDays(1))
        // Thursday is not a training day, so rotation applies.
        val thu = wed.plusDays(1)
        val recentThu = MigakeruLogic.POOL
            .filter { it.pillar == Item.KARADA }
            .associate { it.id to thu.minusDays(1) }
        val picks = MigakeruLogic.pickToday(thu, recentThu - "walk", emptySet())
        assertEquals("walk", picks.first { it.pillar == Item.KARADA }.id)
        assertTrue(recent.isNotEmpty())
    }

    @Test
    fun graduationNeedsFiveInTwentyOneDays() {
        val four = (0..3).map { wed.minusDays(it.toLong()) }
        val five = (0..4).map { wed.minusDays(it.toLong()) }
        assertFalse(MigakeruLogic.isGraduationReady(four, wed))
        assertTrue(MigakeruLogic.isGraduationReady(five, wed))
        val old = (0..4).map { wed.minusDays(30L + it) }
        assertFalse(MigakeruLogic.isGraduationReady(old, wed))
    }

    /**
     * K1 regression guard (UX review v0.1.2): the graduation threshold must be
     * REACHABLE under the normal pick rotation. Simulates 28 days of perfect
     * completion exactly the way the app builds its recent map.
     */
    @Test
    fun graduationIsReachableUnderNormalRotation() {
        val start = LocalDate.of(2026, 11, 16) // Monday
        val picksByDate = mutableMapOf<LocalDate, List<Item>>()
        val doneDates = mutableMapOf<String, MutableList<LocalDate>>()
        var kintoreReadyDay = -1
        var otherReadyDay = -1
        for (day in 0 until 28) {
            val date = start.plusDays(day.toLong())
            val recent = mutableMapOf<String, LocalDate>()
            for (back in 1..7) {
                val past = date.minusDays(back.toLong())
                picksByDate[past]?.forEach { recent.putIfAbsent(it.id, past) }
            }
            val picks = MigakeruLogic.pickToday(date, recent, emptySet())
            picksByDate[date] = picks
            picks.forEach { doneDates.getOrPut(it.id) { mutableListOf() }.add(date) }
            if (kintoreReadyDay < 0 &&
                MigakeruLogic.isGraduationReady(doneDates["kintore"] ?: emptyList(), date)
            ) {
                kintoreReadyDay = day
            }
            if (otherReadyDay < 0 && doneDates.any { (id, dates) ->
                    id != "kintore" && MigakeruLogic.isGraduationReady(dates, date)
                }
            ) {
                otherReadyDay = day
            }
        }
        // Workout: Mon/Wed/Fri picks -> 5th completion lands on day 9.
        assertTrue("kintore never ready", kintoreReadyDay in 0..14)
        // Rotating items must also graduate within about a month.
        assertTrue("no rotating item ready within 28 days", otherReadyDay in 0..27)
    }

    @Test
    fun focusPillarServesMostStaleItemFirst() {
        // Onboarding answer effect: the focus pillar cycles evenly.
        val thu = wed.plusDays(1) // not a training day
        val recent = mapOf(
            "nails" to thu.minusDays(1),
            "skin" to thu.minusDays(9),
            "hair" to thu.minusDays(5),
        )
        val picks = MigakeruLogic.pickToday(thu, recent, emptySet(), focusPillar = Item.MITAME)
        // Never-picked items count as most stale -> posture comes first.
        assertEquals("posture", picks.first { it.pillar == Item.MITAME }.id)
    }

    @Test
    fun dotWindowSlidesAndClamps() {
        assertEquals(0, MigakeruLogic.dotWindowStart(3, 2))
        assertEquals(0, MigakeruLogic.dotWindowStart(11, 0))
        assertEquals(0, MigakeruLogic.dotWindowStart(11, 2))
        assertEquals(3, MigakeruLogic.dotWindowStart(11, 5))
        assertEquals(6, MigakeruLogic.dotWindowStart(11, 10))
    }

    @Test
    fun praiseIndexNeverRepeatsPrevious() {
        for (seed in 0..20) {
            val idx = MigakeruLogic.pickPraiseIndex(1, 3, seed)
            assertTrue(idx in 0..2 && idx != 1)
        }
        assertEquals(0, MigakeruLogic.pickPraiseIndex(0, 1, 5))
    }

    @Test
    fun swapExcludesCurrentItems() {
        val next = MigakeruLogic.swapCandidate(Item.MITAME, setOf("nails"), emptySet(), 0)
        assertTrue(next != null && next.id != "nails" && next.pillar == Item.MITAME)
    }

    // ---- v0.6.0: UX review v0.5.1 fixes (U1/U2/U3/U4) ----

    /**
     * U1+U2 regression guard, rest model (v0.6.0 re-review fix): simulate
     * a full year of a maximally diligent user — completes everything,
     * accepts every graduation proposal (recomputed after each acceptance,
     * exactly like the app) — the path that crashed the old build on day
     * 21 and, with permanent graduation, converged to 2 alternating items
     * per pillar. The app must keep serving 3 items, never throw, never
     * let a pillar drop below MIN_ACTIVE_PER_PILLAR active items, and —
     * the metric the re-review demanded — every pillar must keep serving
     * at least 4 distinct items in any rolling 30-day window.
     */
    @Test
    fun aYearOfAcceptingEveryGraduationKeepsRotationWidth() {
        val start = LocalDate.of(2026, 11, 16) // Monday
        val recent = mutableMapOf<String, LocalDate>()
        val doneDates = mutableMapOf<String, MutableList<LocalDate>>()
        val restUntil = mutableMapOf<String, LocalDate>()
        var unlocked = emptySet<String>()
        var graduations = 0
        val served = mutableMapOf<String, MutableList<Pair<LocalDate, String>>>()
        fun restingNow(date: LocalDate): Set<String> =
            restUntil.filterValues { date.isBefore(it) }.keys
        for (day in 0 until 365) {
            val date = start.plusDays(day.toLong())
            val picks = MigakeruLogic.pickToday(date, recent, restingNow(date), null, unlocked)
            assertEquals("day $day must serve 3 items", 3, picks.size)
            picks.forEach {
                recent[it.id] = date
                doneDates.getOrPut(it.id) { mutableListOf() }.add(date)
                served.getOrPut(it.pillar) { mutableListOf() }.add(date to it.id)
            }
            val completions = doneDates.mapValues { it.value.toList() }
            var candidates = MigakeruLogic.graduationCandidates(completions, date, restingNow(date), unlocked)
            while (candidates.isNotEmpty()) {
                val c = candidates.first()
                restUntil[c.id] = date.plusDays(MigakeruLogic.GRADUATION_REST_DAYS)
                graduations++
                MigakeruLogic.nextReserve(c.pillar, unlocked)?.let { unlocked = unlocked + it.id }
                candidates = MigakeruLogic.graduationCandidates(completions, date, restingNow(date), unlocked)
            }
            for (pillar in listOf(Item.KARADA, Item.MITAME, Item.KOKORO)) {
                val active = MigakeruLogic.activeItems(unlocked)
                    .count { it.pillar == pillar && it.id !in restingNow(date) }
                assertTrue(
                    "day $day: $pillar dropped to $active active items",
                    active >= MigakeruLogic.MIN_ACTIVE_PER_PILLAR,
                )
            }
            if (day >= 60) {
                val from = date.minusDays(29)
                for (pillar in listOf(Item.KARADA, Item.MITAME, Item.KOKORO)) {
                    val distinct = served[pillar].orEmpty()
                        .filter { !it.first.isBefore(from) }
                        .map { it.second }.toSet().size
                    assertTrue(
                        "day $day: $pillar served only $distinct distinct items in 30 days",
                        distinct >= 4,
                    )
                }
            }
        }
        assertTrue("expected the diligent user to graduate often", graduations >= 10)
        assertTrue("expected reserves to unlock", unlocked.isNotEmpty())
    }

    /** v0.6.0: all three pillars carry the same width (こころ joined at 5). */
    @Test
    fun everyPillarHasFiveBaseItems() {
        for (pillar in listOf(Item.KARADA, Item.MITAME, Item.KOKORO)) {
            assertEquals(5, MigakeruLogic.POOL.count { it.pillar == pillar })
        }
    }

    /** U1 belt-and-braces: even with everything graduated, no throw. */
    @Test
    fun pickTodayNeverThrowsWhenEverythingIsGraduated() {
        val all = (MigakeruLogic.POOL + MigakeruLogic.RESERVE).map { it.id }.toSet()
        val picks = MigakeruLogic.pickToday(wed, emptyMap(), all, null, all)
        assertEquals(3, picks.size)
    }

    /**
     * U3 regression guard: over 180 days with no graduations, every item
     * of the rotating pillars must actually show up in proportion — the
     * old date-modulo rotation served 髪を整える only 3 times in 180 days.
     */
    @Test
    fun rotationServesEveryItemEvenlyOver180Days() {
        val start = LocalDate.of(2026, 11, 16)
        val recent = mutableMapOf<String, LocalDate>()
        val counts = mutableMapOf<String, Int>()
        for (day in 0 until 180) {
            val date = start.plusDays(day.toLong())
            MigakeruLogic.pickToday(date, recent, emptySet()).forEach {
                recent[it.id] = date
                counts[it.id] = (counts[it.id] ?: 0) + 1
            }
        }
        for (pillar in listOf(Item.MITAME, Item.KOKORO)) {
            val items = MigakeruLogic.POOL.filter { it.pillar == pillar }
            val max = items.maxOf { counts[it.id] ?: 0 }
            for (item in items) {
                val c = counts[item.id] ?: 0
                assertTrue("$pillar/${item.id} served only $c times (max $max)", c * 3 >= max)
            }
        }
        assertTrue("髪を整える starved: ${counts["hair"]}", (counts["hair"] ?: 0) >= 20)
        // からだ on non-training days rotates too (kintore owns Mon/Wed/Fri).
        for (item in MigakeruLogic.POOL.filter { it.pillar == Item.KARADA && it.id != "kintore" }) {
            assertTrue("からだ/${item.id} served only ${counts[item.id]}", (counts[item.id] ?: 0) >= 8)
        }
    }

    /** U2: reserves unlock in order, per pillar, and run out cleanly. */
    @Test
    fun reservesUnlockInOrderPerPillar() {
        var unlocked = emptySet<String>()
        val order = mutableListOf<String>()
        while (true) {
            val next = MigakeruLogic.nextReserve(Item.KOKORO, unlocked) ?: break
            order.add(next.id)
            unlocked = unlocked + next.id
        }
        assertEquals(listOf("breath", "sky", "thanks"), order)
        assertEquals(null, MigakeruLogic.nextReserve(Item.KOKORO, unlocked))
        // Other pillars are unaffected by こころ unlocks.
        assertEquals("stretch", MigakeruLogic.nextReserve(Item.KARADA, unlocked)?.id)
    }

    /** U1 guard at the proposal level: the last 2 of a pillar are never proposed. */
    @Test
    fun graduationProposalStopsBeforePillarRunsDry() {
        // こころ has 5 base items; rest 3 away, make a 4th ready:
        // only 1 active would remain after, so no proposal may come out.
        val resting = setOf("meditation", "journal", "decide")
        val completions = mapOf("phone_off" to (0..4).map { wed.minusDays(it.toLong()) })
        val candidates = MigakeruLogic.graduationCandidates(completions, wed, resting, emptySet())
        assertTrue(candidates.none { it.pillar == Item.KOKORO })
        // With 3 active remaining it IS proposed.
        val candidates2 = MigakeruLogic.graduationCandidates(completions, wed, setOf("meditation", "journal"), emptySet())
        assertTrue(candidates2.any { it.id == "phone_off" })
    }

    /** U4: the buddy reacts to state instead of only greeting. */
    @Test
    fun buddyLineReactsToState() {
        val day = LocalDate.of(2026, 11, 24)
        // All done beats everything.
        val allDone = MigakeruLogic.buddyLine(9, day, 3, 3, day.minusDays(10), unlockNear = true)
        assertTrue(allDone.contains("十分") || allDone.contains("完了") || allDone.contains("完璧"))
        // Some progress beats a plain greeting.
        val some = MigakeruLogic.buddyLine(9, day, 1, 3, day.minusDays(1), unlockNear = false)
        assertFalse(some.startsWith("おはよう"))
        // Returning after a gap: welcomed, never blamed.
        val back = MigakeruLogic.buddyLine(9, day, 0, 3, day.minusDays(5), unlockNear = false)
        assertTrue(back.contains("おかえり") || back.contains("久しぶり") || back.contains("戻って"))
        // A 2-day gap is not a "return" yet: plain greeting family.
        val plain = MigakeruLogic.buddyLine(9, day, 0, 3, day.minusDays(2), unlockNear = false)
        assertTrue(plain.startsWith("おはよう"))
        // A slot unlock one day away is pointed at when nothing else applies.
        val unlock = MigakeruLogic.buddyLine(9, day, 0, 3, day.minusDays(1), unlockNear = true)
        assertTrue(unlock.contains("もう1つ"))
        // Greetings rotate across days instead of one fixed sentence.
        val lines = (0..5).map {
            MigakeruLogic.buddyLine(9, day.plusDays(it.toLong()), 0, 3, null, unlockNear = false)
        }
        assertTrue("greetings did not rotate: $lines", lines.toSet().size >= 2)
    }

    /** v0.14.2: the starter challenge leads the catalog at 1 point. */
    @Test
    fun starterChallengeLeadsCatalog() {
        val first = MigakeruLogic.CATALOG.first()
        assertEquals(MigakeruLogic.OPEN_GOAL_ID, first.id)
        assertEquals("アプリを開いて目標を確認する", first.label)
        assertEquals(1, MigakeruLogic.pointsOf(first.id))
        assertTrue(MigakeruLogic.genreById("quick")!!.itemIds.contains(first.id))
        assertTrue(MigakeruLogic.genreById("mental")!!.itemIds.contains(first.id))
    }

    /** A new person starts with the opener plus easy tasks, never the gym. */
    @Test
    fun initialChallengeSet_isThreeGentleTasks() {
        val fresh = MigakeruLogic.initialChallengeSet(null, null)
        assertEquals(listOf(MigakeruLogic.OPEN_GOAL_ID, "water", "music"), fresh)
        val body = MigakeruLogic.initialChallengeSet(Item.KARADA, "neckroll")
        assertEquals(listOf(MigakeruLogic.OPEN_GOAL_ID, "neckroll", "water"), body)
        val heart = MigakeruLogic.initialChallengeSet(Item.KOKORO, null)
        assertEquals(listOf(MigakeruLogic.OPEN_GOAL_ID, "music", "breath"), heart)
        assertTrue(fresh.none { it == "kintore" })
        assertEquals("music", MigakeruLogic.trialItem(Item.KOKORO).id)
        assertEquals("neckroll", MigakeruLogic.trialItem(null).id)
    }

    /** v0.7.0: every catalog challenge carries points in 1..5. */
    @Test
    fun pointsTableCoversCatalog() {
        assertEquals(49, MigakeruLogic.CATALOG.size)
        for (item in MigakeruLogic.CATALOG) {
            val p = MigakeruLogic.pointsOf(item.id)
            assertTrue("${item.id} points out of range: $p", p in 1..5)
        }
        // The hardest to sustain pays the most; the lightest pays 1.
        assertEquals(5, MigakeruLogic.pointsOf("kintore"))
        assertEquals(4, MigakeruLogic.pointsOf("walk"))
        assertEquals(1, MigakeruLogic.pointsOf("breath"))
        assertEquals(1, MigakeruLogic.pointsOf("music"))
    }

    /** v0.7.1: every catalog challenge has a colour and a cheer line. */
    @Test
    fun colorsAndTaglinesCoverCatalog() {
        for (item in MigakeruLogic.CATALOG) {
            assertTrue("${item.id} has no colour", MigakeruLogic.COLORS.containsKey(item.id))
            assertTrue("${item.id} has no tagline", MigakeruLogic.taglineOf(item.id).isNotEmpty())
        }
        // Colours are per challenge: all 49 distinct.
        assertEquals(49, MigakeruLogic.CATALOG.map { MigakeruLogic.colorOf(it.id) }.toSet().size)
    }

    /** v0.10.0: genres are valid shelves and together cover the catalog. */
    @Test
    fun genresCoverCatalog() {
        val catalogIds = MigakeruLogic.CATALOG.map { it.id }.toSet()
        val covered = mutableSetOf<String>()
        for (genre in MigakeruLogic.GENRES) {
            assertTrue("${genre.id} is too small", genre.itemIds.size >= 5)
            assertEquals("${genre.id} has duplicate ids", genre.itemIds.size, genre.itemIds.toSet().size)
            for (id in genre.itemIds) {
                assertTrue("${genre.id} names unknown challenge $id", id in catalogIds)
                covered += id
            }
        }
        assertEquals("every challenge sits on at least one shelf", catalogIds, covered)
        // The quick shelf is exactly the 1-point challenges.
        val quick = MigakeruLogic.genreById("quick")!!
        assertEquals(
            MigakeruLogic.CATALOG.filter { MigakeruLogic.pointsOf(it.id) == 1 }.map { it.id }.toSet(),
            quick.itemIds.toSet(),
        )
    }

    /** v0.7.0: settlement math — done pays points, a miss costs a flat 1. */
    @Test
    fun dayDeltaPaysPointsAndChargesFlatOne() {
        val set = listOf("kintore", "skin", "breath") // 5 + 1 + 1
        assertEquals(7, MigakeruLogic.dayDelta(set, set.toSet()))
        assertEquals(7, MigakeruLogic.dayEarned(set, set.toSet()))
        // Two done, one missed: points of the done minus a flat 1.
        assertEquals(5 + 1 - 1, MigakeruLogic.dayDelta(set, setOf("kintore", "skin")))
        assertEquals(6, MigakeruLogic.dayEarned(set, setOf("kintore", "skin")))
        // None done: −1 per challenge, whatever their points.
        assertEquals(-3, MigakeruLogic.dayDelta(set, emptySet()))
        assertEquals(0, MigakeruLogic.dayDelta(emptyList(), emptySet()))
    }

    /** v0.7.0: the slot-unlock state machine. */
    @Test
    fun unlockStateAdvancesBySettledDays() {
        var s = MigakeruLogic.UnlockState(3, 0, false)
        s = MigakeruLogic.applySettledDay(s, true)
        assertEquals(MigakeruLogic.UnlockState(3, 1, false), s)
        s = MigakeruLogic.applySettledDay(s, true)
        assertEquals(MigakeruLogic.UnlockState(3, 2, false), s)
        // A miss resets the streak, slots untouched.
        s = MigakeruLogic.applySettledDay(s, false)
        assertEquals(MigakeruLogic.UnlockState(3, 0, false), s)
        // Three all-done days in a row unlock +1 and flag the celebration.
        repeat(3) { s = MigakeruLogic.applySettledDay(s, true) }
        assertEquals(MigakeruLogic.UnlockState(4, 0, true), s)
        // At max slots the streak just cycles, no celebration.
        var maxed = MigakeruLogic.UnlockState(MigakeruLogic.MAX_SLOTS, 0, false)
        repeat(3) { maxed = MigakeruLogic.applySettledDay(maxed, true) }
        assertEquals(MigakeruLogic.UnlockState(MigakeruLogic.MAX_SLOTS, 0, false), maxed)
    }

    @Test
    fun greetingCoversAllHoursByTimeOfDay() {
        assertEquals("おはよう！今日も整えていこう！", MigakeruLogic.greetingForHour(5))
        assertEquals("おはよう！今日も整えていこう！", MigakeruLogic.greetingForHour(10))
        assertEquals("こんにちは！調子はどうだい？", MigakeruLogic.greetingForHour(11))
        assertEquals("こんにちは！調子はどうだい？", MigakeruLogic.greetingForHour(16))
        assertEquals("おつかれさま！今日もよくやってる！", MigakeruLogic.greetingForHour(17))
        assertEquals("おつかれさま！今日もよくやってる！", MigakeruLogic.greetingForHour(22))
        assertEquals("夜だな。無理せずいこう。おつかれさま！", MigakeruLogic.greetingForHour(23))
        assertEquals("夜だな。無理せずいこう。おつかれさま！", MigakeruLogic.greetingForHour(0))
        assertEquals("夜だな。無理せずいこう。おつかれさま！", MigakeruLogic.greetingForHour(4))
    }

    // ---------- v0.11.0: Health Connect auto-check ----------

    /** v0.12.0: the accumulation series behind the pride graph. */
    @Test
    fun accumulation_seriesAndStreak() {
        val end = LocalDate.of(2026, 11, 24)
        val done = setOf(
            "walk@2026-11-24", "skin@2026-11-24", "walk@2026-11-23",
            "nails@2026-11-10", "bogus", "walk@not-a-date",
        )
        // 14-day window (11-11..11-24): the 11-10 entry falls outside.
        assertEquals(
            listOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 2),
            MigakeruLogic.dailyCounts(done, end, 14),
        )
        // 30-day window folds everything in; the total never resets.
        val cum = MigakeruLogic.cumulativeSeries(done, end, 30)
        assertEquals(30, cum.size)
        assertEquals(1, cum[15]) // 2026-11-10
        assertEquals(4, cum.last())
        // Streak ends today: 11-23 + 11-24 = 2 (the 11-10 day is isolated).
        assertEquals(2, MigakeruLogic.currentStreak(done, end))
        // A fresh morning (nothing yet today) still counts yesterday's run.
        assertEquals(2, MigakeruLogic.currentStreak(done, end.plusDays(1)))
        assertEquals(0, MigakeruLogic.currentStreak(done, end.plusDays(3)))
        // Earned points come from the four parseable entries.
        val pts = listOf("walk", "walk", "skin", "nails")
            .sumOf { MigakeruLogic.pointsOf(it) }
        assertEquals(pts, MigakeruLogic.earnedPoints(done))
    }

    @Test
    fun autoDone_thresholds() {
        assertEquals(emptySet<String>(), MigakeruLogic.autoDoneIds(MigakeruLogic.HealthFacts()))
        assertEquals(setOf("walk"), MigakeruLogic.autoDoneIds(MigakeruLogic.HealthFacts(steps = 8000)))
        assertEquals(emptySet<String>(), MigakeruLogic.autoDoneIds(MigakeruLogic.HealthFacts(steps = 7999)))
        assertEquals(setOf("stairs"), MigakeruLogic.autoDoneIds(MigakeruLogic.HealthFacts(floors = 1.0)))
        assertEquals(emptySet<String>(), MigakeruLogic.autoDoneIds(MigakeruLogic.HealthFacts(floors = 0.5)))
        assertEquals(setOf("weigh"), MigakeruLogic.autoDoneIds(MigakeruLogic.HealthFacts(hasWeight = true)))
        assertEquals(setOf("kintore"), MigakeruLogic.autoDoneIds(MigakeruLogic.HealthFacts(hasExercise = true)))
        assertEquals(setOf("meditation"), MigakeruLogic.autoDoneIds(MigakeruLogic.HealthFacts(hasMindfulness = true)))
        assertEquals(setOf("sleep_prep"), MigakeruLogic.autoDoneIds(MigakeruLogic.HealthFacts(sleptBeforeMidnight = true)))
        // An exercise session must NOT prove the bodyweight set (HC cannot
        // tell a squat from a plank) — those stay manual on purpose.
        val exerciseOnly = MigakeruLogic.autoDoneIds(MigakeruLogic.HealthFacts(hasExercise = true))
        assertTrue(exerciseOnly.none { it in setOf("squat", "pushup", "plank", "abs", "radio") })
        // Everything at once proves exactly the six auto-checkable ids.
        val all = MigakeruLogic.autoDoneIds(
            MigakeruLogic.HealthFacts(9000, 3.0, true, true, true, true),
        )
        assertEquals(setOf("walk", "stairs", "weigh", "kintore", "meditation", "sleep_prep"), all)
    }

    // ---------- v0.13.0: 今日の空 (weather-fed recommendation) ----------

    private fun sky(
        code: Int = 0, tMax: Double = 22.0, tMin: Double = 12.0,
        uv: Double = 3.0, precip: Int = 0, wind: Double = 10.0,
    ) = MigakeruLogic.DaySky(code, tMax, tMin, uv, precip, wind)

    @Test
    fun skyKind_classifiesByFact() {
        // Rain wins by code, and by probability alone.
        assertEquals(MigakeruLogic.SkyKind.RAIN, MigakeruLogic.skyKind(sky(code = 61)))
        assertEquals(MigakeruLogic.SkyKind.RAIN, MigakeruLogic.skyKind(sky(code = 3, precip = 60)))
        // Snow is an indoor day too.
        assertEquals(MigakeruLogic.SkyKind.RAIN, MigakeruLogic.skyKind(sky(code = 73)))
        // Heat and cold outrank the plain labels.
        assertEquals(MigakeruLogic.SkyKind.HOT, MigakeruLogic.skyKind(sky(tMax = 31.0)))
        assertEquals(MigakeruLogic.SkyKind.COLD, MigakeruLogic.skyKind(sky(tMin = 4.0)))
        assertEquals(MigakeruLogic.SkyKind.UV, MigakeruLogic.skyKind(sky(uv = 7.0)))
        assertEquals(MigakeruLogic.SkyKind.WINDY, MigakeruLogic.skyKind(sky(code = 2, wind = 40.0)))
        assertEquals(MigakeruLogic.SkyKind.CLEAR, MigakeruLogic.skyKind(sky(code = 0)))
        assertEquals(MigakeruLogic.SkyKind.MILD, MigakeruLogic.skyKind(sky(code = 3)))
        // Fact line: label + rounded high, nothing more.
        assertEquals("雨・18℃", MigakeruLogic.skyFactLine(sky(code = 61, tMax = 18.4)))
        assertTrue(MigakeruLogic.skyMessage(MigakeruLogic.SkyKind.RAIN, true).startsWith("おかえり。"))
    }

    @Test
    fun skyPick_skipsSetMembersAndRotates() {
        val date = LocalDate.of(2026, 11, 24)
        val kind = MigakeruLogic.SkyKind.RAIN
        val pick = MigakeruLogic.skyPick(kind, date, emptySet())
        assertNotNull(pick)
        // A pick already in the user's set is never offered.
        val without = MigakeruLogic.skyPick(kind, date, setOf(pick!!))
        assertNotNull(without)
        assertTrue(without != pick)
        // The whole pool in the set -> no pick at all (quiet, no force).
        val wholePool = setOf("plank", "stretch", "squat", "tidy", "reading", "pushup")
        assertEquals(null, MigakeruLogic.skyPick(kind, date, wholePool))
        // Same inputs, same pick (the day does not change its mind).
        assertEquals(pick, MigakeruLogic.skyPick(kind, date, emptySet()))
    }

    // ---- v0.15.1: 自動で付く完了（open_goal）は本人の行為に数えない ----

    private val og = MigakeruLogic.OPEN_GOAL_ID

    @Test
    fun autoCompletionIsRecognisedOnlyForTheStarter() {
        assertTrue(MigakeruLogic.isAutoCompletion("$og@2026-11-18"))
        assertFalse(MigakeruLogic.isAutoCompletion("walk@2026-11-18"))
        assertEquals(setOf("walk@2026-11-18"), MigakeruLogic.ownDone(setOf("$og@2026-11-18", "walk@2026-11-18")))
    }

    @Test
    fun starterOnlyDaysDoNotBuildStreakOrTotals() {
        val done = (0..4).map { "$og@${wed.minusDays(it.toLong())}" }.toSet()
        assertEquals(0, MigakeruLogic.currentStreak(done, wed))
        assertEquals(0, MigakeruLogic.achievementCount(done))
        assertEquals(0, MigakeruLogic.earnedPoints(done))
        assertEquals(List(14) { 0 }, MigakeruLogic.dailyCounts(done, wed, 14))
        assertEquals(List(30) { 0 }, MigakeruLogic.cumulativeSeries(done, wed, 30))
    }

    @Test
    fun ownCompletionOnTheSameDayStillCountsAsBefore() {
        val done = setOf("$og@$wed", "walk@$wed", "$og@${wed.minusDays(1)}", "walk@${wed.minusDays(1)}")
        assertEquals(2, MigakeruLogic.currentStreak(done, wed))
        assertEquals(2, MigakeruLogic.achievementCount(done))
        assertEquals(2 * MigakeruLogic.pointsOf("walk"), MigakeruLogic.earnedPoints(done))
        // A starter-only day in the middle breaks the run (it was not the user's act).
        val gap = setOf("walk@$wed", "$og@${wed.minusDays(1)}", "walk@${wed.minusDays(2)}")
        assertEquals(1, MigakeruLogic.currentStreak(gap, wed))
    }

    @Test
    fun allDoneIgnoresTheStarterAndNeedsSomethingOfTheirOwn() {
        assertFalse(MigakeruLogic.isAllDone(listOf(og), setOf(og)))
        assertFalse(MigakeruLogic.isAllDone(emptyList(), emptySet()))
        assertFalse(MigakeruLogic.isAllDone(listOf(og, "walk"), setOf(og)))
        assertTrue(MigakeruLogic.isAllDone(listOf(og, "walk"), setOf(og, "walk")))
        // The starter manually unchecked does not block an all-done day.
        assertTrue(MigakeruLogic.isAllDone(listOf(og, "walk"), setOf("walk")))
        assertTrue(MigakeruLogic.isAllDone(listOf("walk", "stairs"), setOf("walk", "stairs")))
    }

    @Test
    fun lastActiveDayIgnoresStarterOpens() {
        val done = setOf("$og@${wed.minusDays(1)}", "$og@$wed", "walk@${wed.minusDays(6)}")
        assertEquals(wed.minusDays(6), MigakeruLogic.lastActiveDay(done, wed))
        assertEquals(null, MigakeruLogic.lastActiveDay(setOf("$og@${wed.minusDays(1)}"), wed))
    }

    @Test
    fun returnLineStillAppearsWhenOnlyTheStarterIsDoneToday() {
        // Caller passes own progress (starter excluded): 0 of 1 own done,
        // last own completion 5 days ago -> welcomed back, not "進んでる".
        val last = wed.minusDays(5)
        val line = MigakeruLogic.buddyLine(14, wed, 0, 1, last, false)
        assertTrue(line in listOf("おかえり。待ってたよ。", "久しぶり。今日もここからでいい。", "戻ってきてくれて嬉しいよ。"))
        // A starter-only set has nothing of their own: never "全完了".
        val only = MigakeruLogic.buddyLine(14, wed, 0, MigakeruLogic.ownIds(listOf(og)).size, last, false)
        assertTrue(only in listOf("おかえり。待ってたよ。", "久しぶり。今日もここからでいい。", "戻ってきてくれて嬉しいよ。"))
    }

    // ---- 頻度設定・枠外スターター・ヘルスケア整合性 ----

    @Test
    fun healthGenreMatchesAutoChallengeIds() {
        val healthGenre = MigakeruLogic.genreById("health")!!
        assertEquals(HealthConnectSource.autoChallengeIds, healthGenre.itemIds.toSet())
    }

    @Test
    fun starterDoesNotConsumeSlots() {
        assertEquals(0, MigakeruLogic.usedSlots(listOf(og)))
        assertEquals(3, MigakeruLogic.usedSlots(listOf(og, "walk", "skin", "breath")))
        assertTrue(MigakeruLogic.canAddToSet("kintore", listOf(og, "walk", "skin"), 3))
        assertFalse(MigakeruLogic.canAddToSet("kintore", listOf(og, "walk", "skin", "breath"), 3))
        assertTrue(MigakeruLogic.canAddToSet(og, listOf("walk", "skin", "breath"), 3))
    }

    @Test
    fun scheduleDefaultsAndSerializationRoundTrip() {
        assertEquals(MigakeruLogic.ChallengeSchedule.Weekly(3), MigakeruLogic.scheduleOf("kintore"))
        assertEquals(MigakeruLogic.ChallengeSchedule.Weekly(1), MigakeruLogic.scheduleOf("nails"))
        assertEquals(MigakeruLogic.ChallengeSchedule.Daily, MigakeruLogic.scheduleOf("walk"))
        val samples = listOf(
            MigakeruLogic.ChallengeSchedule.Daily,
            MigakeruLogic.ChallengeSchedule.Weekly(3),
            MigakeruLogic.ChallengeSchedule.Weekdays(setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY)),
        )
        for (s in samples) {
            assertEquals(s, MigakeruLogic.parseSchedule(MigakeruLogic.serializeSchedule(s)))
        }
    }

    @Test
    fun weeklyScheduleEvaluatesWithoutRestDayPenalty() {
        val mon = LocalDate.of(2026, 11, 23)
        val tue = mon.plusDays(1)
        val sun = mon.plusDays(6)
        val set = listOf(og, "kintore")
        val twoDone = setOf("kintore@$mon", "kintore@${mon.plusDays(2)}")
        // Tue (rest day): 0 miss, 0 delta, REST outcome.
        assertEquals(0, MigakeruLogic.dayMisses(set, emptySet(), tue, twoDone))
        assertEquals(0, MigakeruLogic.dayDelta(set, emptySet(), tue, twoDone))
        assertEquals(MigakeruLogic.DayOutcome.REST, MigakeruLogic.evaluateSettledDay(set, emptySet(), tue, twoDone))
        // Sun with only 2/3 done: 1 miss, -1 delta, MISSED outcome.
        assertEquals(1, MigakeruLogic.dayMisses(set, emptySet(), sun, twoDone))
        assertEquals(-1, MigakeruLogic.dayDelta(set, emptySet(), sun, twoDone))
        assertEquals(MigakeruLogic.DayOutcome.MISSED, MigakeruLogic.evaluateSettledDay(set, emptySet(), sun, twoDone))
        // Sun with 3/3 done by Fri: 0 miss, 0 delta, REST outcome.
        val threeDone = twoDone + "kintore@${mon.plusDays(4)}"
        assertEquals(0, MigakeruLogic.dayMisses(set, emptySet(), sun, threeDone))
        assertEquals(0, MigakeruLogic.dayDelta(set, emptySet(), sun, threeDone))
        assertTrue(MigakeruLogic.isRestDay("kintore", sun, threeDone))
        assertEquals(MigakeruLogic.DayOutcome.REST, MigakeruLogic.evaluateSettledDay(set, emptySet(), sun, threeDone))
    }

    @Test
    fun weekdaysSchedulePenalizesOnlyDueDaysAndPaysVoluntary() {
        val mon = LocalDate.of(2026, 11, 23)
        val tue = mon.plusDays(1)
        val wedDay = mon.plusDays(2)
        val schedules = mapOf(
            "kintore" to MigakeruLogic.ChallengeSchedule.Weekdays(
                setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY),
            ),
        )
        val set = listOf("kintore")
        assertTrue(MigakeruLogic.isRestDay("kintore", tue, emptySet(), schedules))
        assertEquals(0, MigakeruLogic.dayDelta(set, emptySet(), tue, emptySet(), schedules = schedules))
        assertEquals(MigakeruLogic.DayOutcome.REST, MigakeruLogic.evaluateSettledDay(set, emptySet(), tue, emptySet(), schedules))
        // Voluntary completion on rest day pays points and counts as ALL_DONE.
        assertEquals(5, MigakeruLogic.dayDelta(set, setOf("kintore"), tue, setOf("kintore@$tue"), schedules = schedules))
        assertEquals(MigakeruLogic.DayOutcome.ALL_DONE, MigakeruLogic.evaluateSettledDay(set, setOf("kintore"), tue, setOf("kintore@$tue"), schedules))
        // Missed due day costs -1 and resets streak.
        assertEquals(-1, MigakeruLogic.dayDelta(set, emptySet(), wedDay, emptySet(), schedules = schedules))
        assertEquals(MigakeruLogic.DayOutcome.MISSED, MigakeruLogic.evaluateSettledDay(set, emptySet(), wedDay, emptySet(), schedules))
    }

    @Test
    fun restOutcomePreservesUnlockStreak() {
        var s = MigakeruLogic.UnlockState(3, 2, false)
        s = MigakeruLogic.applySettledDay(s, MigakeruLogic.DayOutcome.REST)
        assertEquals(MigakeruLogic.UnlockState(3, 2, false), s)
        s = MigakeruLogic.applySettledDay(s, MigakeruLogic.DayOutcome.ALL_DONE)
        assertEquals(MigakeruLogic.UnlockState(4, 0, true), s)
    }

    @Test
    fun customChallengeRoundTripAndPoints() {
        val custom = MigakeruLogic.CustomChallenge("custom_1", Item.KOKORO, "英語を15分勉強する", 4)
        val parsed = MigakeruLogic.parseCustom(MigakeruLogic.serializeCustom(custom))
        assertEquals(custom, parsed)
        assertNull(MigakeruLogic.parseCustom("invalid_format"))
        assertNull(MigakeruLogic.parseCustom("walk|からだ|3|名前"))
        val list = listOf(custom)
        assertEquals("英語を15分勉強する", MigakeruLogic.itemById("custom_1", list)?.label)
        assertEquals(4, MigakeruLogic.pointsOf("custom_1", list))
        assertEquals(4, MigakeruLogic.dayEarned(listOf("custom_1"), setOf("custom_1"), customs = list))
        assertEquals(4, MigakeruLogic.earnedPoints(setOf("custom_1@$wed"), list))
        assertEquals(4, MigakeruLogic.dayDelta(listOf("custom_1"), setOf("custom_1"), wed, setOf("custom_1@$wed"), customs = list))
        assertEquals(-1, MigakeruLogic.dayDelta(listOf("custom_1"), emptySet(), wed, emptySet(), customs = list))
    }

    @Test
    fun reminderTriggerSameDayVsNextDay() {
        val zone = ZoneId.of("Asia/Tokyo")
        val morning = ZonedDateTime.of(2026, 11, 28, 9, 0, 0, 0, zone)
        val expectedToday = ZonedDateTime.of(2026, 11, 28, 21, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(expectedToday, MigakeruLogic.nextReminderTriggerMillis(morning, 21, 0))

        val lateNight = ZonedDateTime.of(2026, 11, 28, 22, 30, 0, 0, zone)
        val expectedTomorrow = ZonedDateTime.of(2026, 11, 29, 21, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(expectedTomorrow, MigakeruLogic.nextReminderTriggerMillis(lateNight, 21, 0))
    }

    @Test
    fun pendingReminderCountSkipsRestDaysStarterAndCompleted() {
        val tue = LocalDate.of(2026, 11, 24) // Tuesday
        val schedules = mapOf(
            "kintore" to MigakeruLogic.ChallengeSchedule.Weekdays(
                setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY),
            ),
        )
        val set = listOf(MigakeruLogic.OPEN_GOAL_ID, "kintore", "skin")
        // Starter is excluded, kintore is a rest day on Tuesday, only skin is pending.
        assertEquals(1, MigakeruLogic.pendingReminderCount(set, emptySet(), tue, emptySet(), schedules))
        assertNotNull(MigakeruLogic.reminderMessage(1))
        // Once skin is completed, pending count drops to 0 and message is null.
        assertEquals(0, MigakeruLogic.pendingReminderCount(set, setOf("skin"), tue, setOf("skin@$tue"), schedules))
        assertNull(MigakeruLogic.reminderMessage(0))
    }

    @Test
    fun longestStreakTracksHistoricalBestIgnoringStarter() {
        val d1 = LocalDate.of(2026, 11, 1)
        val done = setOf(
            "walk@$d1",
            "walk@${d1.plusDays(1)}",
            "walk@${d1.plusDays(2)}",
            "walk@${d1.plusDays(3)}", // 4-day historical best
            "${MigakeruLogic.OPEN_GOAL_ID}@${d1.plusDays(4)}", // starter must not extend streak
            "skin@${d1.plusDays(10)}",
            "skin@${d1.plusDays(11)}", // 2-day recent streak
        )
        assertEquals(4, MigakeruLogic.longestStreak(done))
        assertEquals(0, MigakeruLogic.longestStreak(setOf("${MigakeruLogic.OPEN_GOAL_ID}@$d1")))
    }

    @Test
    fun pillarBreakdownCountsBuiltInAndCustomAndGeneratesHint() {
        val custom = MigakeruLogic.CustomChallenge("custom_1", Item.KOKORO, "英語15分", 3)
        val done = setOf(
            "kintore@$wed",
            "walk@$wed",
            "protein@$wed",
            "custom_1@$wed",
            "${MigakeruLogic.OPEN_GOAL_ID}@$wed",
        )
        val stats = MigakeruLogic.pillarBreakdown(done, listOf(custom))
        assertEquals(3, stats.first { it.pillar == Item.KARADA }.count)
        assertEquals(0, stats.first { it.pillar == Item.MITAME }.count)
        assertEquals(1, stats.first { it.pillar == Item.KOKORO }.count)
        assertTrue(MigakeruLogic.pillarBalanceHint(stats).contains(Item.MITAME))
    }

    @Test
    fun sanitizeUserGoalTrimsAndCapsLength() {
        assertEquals("夏までに体脂肪15%", MigakeruLogic.sanitizeUserGoal("  夏までに\n体脂肪15%  ").replace(" ", ""))
        assertEquals(MigakeruLogic.USER_GOAL_MAX_LENGTH, MigakeruLogic.sanitizeUserGoal("あ".repeat(60)).length)
    }
}

// v0.1.1: design v0.2 §5.3 pool completeness (mitame must have all 5 items).
class MigakeruPoolTest {
    @org.junit.Test
    fun mitamePoolHasAllFiveDesignItems() {
        val mitame = MigakeruLogic.POOL.filter { it.pillar == Item.MITAME }
        org.junit.Assert.assertEquals(5, mitame.size)
        org.junit.Assert.assertNotNull(MigakeruLogic.itemById("clothes"))
    }
}
