package com.taigashinohara.migakeru

import android.content.SharedPreferences
import androidx.core.content.edit
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import java.util.TreeMap
import com.taigashinohara.migakeru.MigakeruLogic.ChallengeSchedule

/** A dated snapshot, so a later opt-in or frequency change never rewrites a pending day. */
internal data class ScoringPolicy(
    val schedules: Map<String, ChallengeSchedule>,
    val firstChecks: Map<String, LocalDate> = emptyMap(),
    val legacy: Boolean = false,
) {
    fun misses(set: List<String>, done: Set<String>, date: LocalDate, records: Set<String>): Int {
        val enrolled = if (legacy) set else set.filter { id ->
            firstChecks[id]?.let { !date.isBefore(it) } == true
        }
        return MigakeruLogic.dayMisses(enrolled, done, date, records, schedules)
    }

    fun encode(date: LocalDate): String {
        val frequencies = schedules.entries.joinToString(";") { (id, s) -> "$id=${MigakeruLogic.serializeSchedule(s)}" }
        val checks = firstChecks.entries.joinToString(";") { (id, d) -> "$id=$d" }
        return "$date|$frequencies|$checks"
    }

    companion object {
        fun firstCheck(date: LocalDate, schedule: ChallengeSchedule): LocalDate = when (schedule) {
            ChallengeSchedule.Daily -> date
            is ChallengeSchedule.Weekdays -> schedule.days.minOf { date.with(TemporalAdjusters.nextOrSame(it)) }
            is ChallengeSchedule.Weekly -> date.with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY)).plusDays(6)
        }

        fun decode(entry: String): Pair<LocalDate, ScoringPolicy>? = runCatching {
            val (day, frequencies, checks) = entry.split('|')
            val date = LocalDate.parse(day)
            val schedules = frequencies.split(';').mapNotNull { part ->
                MigakeruLogic.parseSchedule(part.substringAfter('='))?.let { part.substringBefore('=') to it }
            }.toMap()
            val enrolled = checks.split(';').filter { it.isNotEmpty() }.associate {
                it.substringBefore('=') to LocalDate.parse(it.substringAfter('='))
            }
            date to ScoringPolicy(schedules, enrolled, legacy = date == LocalDate.MIN)
        }.getOrNull()
    }
}

internal class ScoringHistory(private val prefs: SharedPreferences) {
    private val key = "scoring_history"
    private fun entries() = prefs.getStringSet(key, emptySet()).orEmpty()

    fun initialize(today: LocalDate, schedules: Map<String, ChallengeSchedule>, existing: Boolean) {
        if (prefs.contains(key)) return
        val initial = ScoringPolicy(schedules)
        prefs.edit {
            putStringSet(key, setOf(initial.encode(LocalDate.MIN), initial.encode(today)))
            putBoolean("show_scoring_notice", existing)
        }
    }

    private var lastRows: Set<String>? = null
    private val index = TreeMap<LocalDate, ScoringPolicy>()

    fun on(date: LocalDate): ScoringPolicy {
        // Only replace preference sets, never mutate them. Reuse the index across catch-up days.
        val rows = entries()
        if (rows !== lastRows) {
            index.clear()
            rows.mapNotNull(ScoringPolicy::decode).toMap(index)
            lastRows = rows
        }
        return index.floorEntry(date)?.value ?: ScoringPolicy(emptyMap())
    }

    fun write(editor: SharedPreferences.Editor, date: LocalDate, policy: ScoringPolicy) {
        val rows = entries().filterNot { it.startsWith("$date|") }.toMutableSet()
        rows.add(policy.encode(date))
        editor.putStringSet(key, rows)
    }
}
