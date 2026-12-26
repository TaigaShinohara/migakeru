package com.taigashinohara.migakeru

import android.content.Context
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContract
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.feature.ExperimentalMindfulnessSessionApi
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.FloorsClimbedRecord
import androidx.health.connect.client.records.MindfulnessSessionRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlin.reflect.KClass

internal fun interface HealthReadSession {
    val access: HealthAccess get() = HealthAccess()
    suspend fun read(date: LocalDate, challengeIds: Set<String>): HealthDayRead
}

/** A grant for one record type says nothing about the other types. */
internal data class HealthAccess(
    val denied: Set<String> = emptySet(),
    val unsupported: Set<String> = emptySet(),
) {
    val manual: Set<String> = denied + unsupported
}

internal data class HealthDayRead(
    val completed: Set<String> = emptySet(),
    val missing: Set<String> = emptySet(),
    val failed: Set<String> = emptySet(),
)

@OptIn(ExperimentalMindfulnessSessionApi::class)
internal class HealthConnectSource(private val context: Context) {
    companion object {
        private val permissionsByChallenge = mapOf(
            "walk" to HealthPermission.getReadPermission(StepsRecord::class),
            "stairs" to HealthPermission.getReadPermission(FloorsClimbedRecord::class),
            "weigh" to HealthPermission.getReadPermission(WeightRecord::class),
            "kintore" to HealthPermission.getReadPermission(ExerciseSessionRecord::class),
            "sleep_prep" to HealthPermission.getReadPermission(SleepSessionRecord::class),
            "meditation" to HealthPermission.getReadPermission(MindfulnessSessionRecord::class),
        )
        val autoChallengeIds: Set<String> = permissionsByChallenge.keys

        fun metric(id: String): String = when (id) {
            "walk" -> "歩数"
            "stairs" -> "階数"
            "weigh" -> "体重"
            "kintore" -> "筋トレ"
            "sleep_prep" -> "睡眠"
            "meditation" -> "瞑想"
            else -> id
        }

        fun accessFor(granted: Set<String>, supportsMindfulness: Boolean): HealthAccess {
            val unsupported = if (supportsMindfulness) emptySet() else setOf("meditation")
            val denied = permissionsByChallenge.filterValues { it !in granted }.keys - unsupported
            return HealthAccess(denied, unsupported)
        }
    }

    fun isAvailable(): Boolean = healthCall {
        HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE
    } ?: false

    private fun clientOrNull(): HealthConnectClient? =
        if (isAvailable()) healthCall { HealthConnectClient.getOrCreate(context) } else null

    private fun supportsMindfulness(client: HealthConnectClient): Boolean =
        client.features.getFeatureStatus(HealthConnectFeatures.FEATURE_MINDFULNESS_SESSION) ==
            HealthConnectFeatures.FEATURE_STATUS_AVAILABLE

    fun requestablePermissions(): Set<String> {
        val client = clientOrNull() ?: return emptySet()
        val supportsMindfulness = healthCall { supportsMindfulness(client) } ?: false
        return permissionsByChallenge.filterKeys { it != "meditation" || supportsMindfulness }.values.toSet()
    }

    fun permissionContract(): ActivityResultContract<Set<String>, Set<String>> =
        PermissionController.createRequestPermissionResultContract()

    fun openSettings(): Boolean = healthCall {
        context.startActivity(Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS))
    } != null

    suspend fun revokePermissions(): Boolean {
        val client = clientOrNull() ?: return false
        return healthCall { client.permissionController.revokeAllPermissions() } != null
    }

    /** Null means the provider or permission query failed. An empty grant set is a successful read. */
    suspend fun openSession(): HealthReadSession? {
        val client = clientOrNull() ?: return null
        val granted = healthCall { client.permissionController.getGrantedPermissions() } ?: return null
        val mindfulness = healthCall { supportsMindfulness(client) } ?: false
        val zone = ZoneId.systemDefault()
        return object : HealthReadSession {
            override val access = accessFor(granted, mindfulness)

            override suspend fun read(date: LocalDate, challengeIds: Set<String>): HealthDayRead {
                val completed = mutableSetOf<String>()
                val missing = mutableSetOf<String>()
                val failed = mutableSetOf<String>()
                val dayStart = date.atStartOfDay(zone).toInstant()
                val dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant()
                val range = TimeRangeFilter.between(dayStart, dayEnd)
                for (id in challengeIds) {
                    if (id !in autoChallengeIds || id in access.manual) continue
                    when (healthCall { meetsChallenge(client, id, date, zone, range) }) {
                        true -> completed.add(id)
                        false -> missing.add(id)
                        null -> failed.add(id)
                    }
                }
                return HealthDayRead(completed, missing, failed)
            }
        }
    }

    private suspend fun meetsChallenge(
        client: HealthConnectClient,
        id: String,
        date: LocalDate,
        zone: ZoneId,
        range: TimeRangeFilter,
    ): Boolean {
        val facts = when (id) {
            "walk" -> MigakeruLogic.HealthFacts(steps =
                (client.aggregate(AggregateRequest(setOf(StepsRecord.COUNT_TOTAL), range))
                    .get(StepsRecord.COUNT_TOTAL) ?: 0).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            "stairs" -> MigakeruLogic.HealthFacts(floors =
                client.aggregate(AggregateRequest(setOf(FloorsClimbedRecord.FLOORS_CLIMBED_TOTAL), range))
                    .get(FloorsClimbedRecord.FLOORS_CLIMBED_TOTAL) ?: 0.0)
            "weigh" -> MigakeruLogic.HealthFacts(hasWeight = anyRecord(client, WeightRecord::class, range) { true })
            "kintore" -> MigakeruLogic.HealthFacts(hasExercise = anyRecord(client, ExerciseSessionRecord::class, range) {
                it.exerciseType == ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING ||
                    it.exerciseType == ExerciseSessionRecord.EXERCISE_TYPE_WEIGHTLIFTING
            })
            "meditation" -> MigakeruLogic.HealthFacts(hasMindfulness = anyRecord(client, MindfulnessSessionRecord::class, range) {
                it.mindfulnessSessionType == MindfulnessSessionRecord.MINDFULNESS_SESSION_TYPE_MEDITATION &&
                    Duration.between(it.startTime, it.endTime) >= Duration.ofMinutes(10)
            })
            "sleep_prep" -> {
                val sleepRange = TimeRangeFilter.between(
                    date.atTime(18, 0).atZone(zone).toInstant(),
                    date.plusDays(1).atTime(12, 0).atZone(zone).toInstant(),
                )
                MigakeruLogic.HealthFacts(sleptBeforeMidnight = anyRecord(client, SleepSessionRecord::class, sleepRange) {
                    val start = it.startTime.atZone(zone)
                    start.toLocalDate() == date && start.hour >= 18 &&
                        Duration.between(it.startTime, it.endTime) >= Duration.ofHours(3)
                })
            }
            else -> return false
        }
        return id in MigakeruLogic.autoDoneIds(facts)
    }

    private suspend fun <T : Record> anyRecord(
        client: HealthConnectClient,
        type: KClass<T>,
        range: TimeRangeFilter,
        matches: (T) -> Boolean,
    ): Boolean {
        var token: String? = null
        do {
            val response = client.readRecords(ReadRecordsRequest(type, range, pageToken = token))
            if (response.records.any(matches)) return true
            token = response.pageToken
        } while (token != null)
        return false
    }

    private inline fun <T> healthCall(read: () -> T): T? = try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
