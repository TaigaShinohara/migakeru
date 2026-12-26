package com.taigashinohara.migakeru

import android.content.SharedPreferences
import com.taigashinohara.migakeru.MigakeruLogic.ChallengeSchedule
import java.time.DayOfWeek
import java.time.LocalDate

/**
 * A weekly habit is never a daily obligation. Only a full, uninterrupted
 * Monday–Sunday period can break the slot streak or incur a weekly deduction.
 * An exempt habit can still earn points and make a garment.
 */
internal data class HabitPlan(
    val due: List<String>,
    val weekly: List<String>,
    val paused: Set<String>,
    val exempt: Set<String>,
) {
    companion object {
        fun forDate(
            ids: List<String>,
            date: LocalDate,
            schedules: Map<String, ChallengeSchedule>,
            paused: Set<String>,
            unverified: Set<String>,
            interruptedWeek: (String) -> Boolean,
        ): HabitPlan {
            val own = MigakeruLogic.ownIds(ids)
            val weekly = own.filter { MigakeruLogic.scheduleOf(it, schedules) is ChallengeSchedule.Weekly }
            return HabitPlan(
                due = own.filter { it !in paused && MigakeruLogic.isDueOn(it, date, schedules) },
                weekly = weekly,
                paused = paused,
                exempt = paused + unverified + weekly.filter(interruptedWeek),
            )
        }
    }
}

/** A pause is a dated exception, never a change to the set or scoring consent. */
internal class HabitBreaks(private val prefs: SharedPreferences) {
    private val key = "habit_breaks"
    private fun entries() = prefs.getStringSet(key, emptySet()).orEmpty()

    fun on(date: LocalDate): Set<String> = entries().asSequence()
        .filter { it.endsWith("@$date") }
        .map { it.substringBeforeLast('@') }.toSet()

    fun resumeOn(id: String, date: LocalDate): LocalDate {
        val days = entries()
        var resume = date
        while ("$id@$resume" in days) resume = resume.plusDays(1)
        return resume
    }

    // A whole day off bridges an activity streak without adding a day to it.
    fun fullDays(habitsOn: (LocalDate) -> List<String>): Set<LocalDate> = entries()
        .groupBy { it.substringAfterLast('@') }.mapNotNull { (key, values) ->
            val date = runCatching { LocalDate.parse(key) }.getOrNull() ?: return@mapNotNull null
            val own = MigakeruLogic.ownIds(habitsOn(date))
            date.takeIf { own.isNotEmpty() && own.all { "$it@$date" in values } }
        }.toSet()

    fun change(ids: Collection<String>, date: LocalDate, through: LocalDate?) {
        val days = entries().toMutableSet()
        // Resuming or shortening a break never rewrites a previous day's decision.
        for (day in date.dayOfWeek.value..DayOfWeek.SUNDAY.value) {
            val d = date.plusDays((day - date.dayOfWeek.value).toLong())
            for (id in ids) {
                val entry = "$id@$d"
                if (through != null && d <= through) days.add(entry) else days.remove(entry)
            }
        }
        prefs.edit().putStringSet(key, days).apply()
    }
}
