package com.taigashinohara.migakeru

import android.content.SharedPreferences
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate

/**
 * v0.16.0: on-device AI (Gemini Nano) for the buddy's line on 今日.
 *
 * The design follows the field-proven pattern from アイデアホリホリ
 * (see 端末AI組み込みガイド): the raw client is never trusted on its
 * own — a state machine sits on top with timeouts, one warm-up retry,
 * a probe for devices whose status check fails while generation
 * works, and a hard rule that the normal flow NEVER downloads the
 * model (that happens only from the profile's diagnostics).
 *
 * Every failure falls back to the rule-based buddy line, silently.
 * The AI is a bonus voice, never a dependency.
 */

enum class AiStatus { AVAILABLE, NEEDS_DOWNLOAD, DOWNLOADING, UNAVAILABLE, CHECK_FAILED }

class AiException(message: String) : Exception(message)

/** The raw generation client. Faked in tests; ML Kit in production. */
interface AiTextClient {
    /** Throws AiException when the status cannot be determined. */
    suspend fun checkStatus(): AiStatus

    /** Downloads the model, reporting a short progress label. */
    suspend fun downloadModel(onProgress: (String) -> Unit): Boolean

    /** Generates one completion. Throws AiException on any failure. */
    suspend fun generate(prompt: String): String

    /** Last failure detail (class + message, capped) for diagnostics. */
    val lastErrorDetail: String
}

/** Factory hook so tests can substitute a fake client before launch. */
object AiClients {
    var factory: () -> AiTextClient = { MlKitAiClient() }
}

/** ML Kit GenAI Prompt implementation. Every call is Throwable-safe:
 *  under Robolectric or on devices without AICore the SDK can fail
 *  with linkage errors, and none of that may ever reach the UI. */
class MlKitAiClient : AiTextClient {
    @Volatile
    override var lastErrorDetail: String = ""
        private set

    private fun record(t: Throwable) {
        lastErrorDetail = (t.javaClass.simpleName + ": " + (t.message ?: "")).take(300)
    }

    override suspend fun checkStatus(): AiStatus = try {
        when (Generation.getClient().checkStatus()) {
            FeatureStatus.AVAILABLE -> AiStatus.AVAILABLE
            FeatureStatus.DOWNLOADABLE -> AiStatus.NEEDS_DOWNLOAD
            FeatureStatus.DOWNLOADING -> AiStatus.DOWNLOADING
            else -> AiStatus.UNAVAILABLE
        }
    } catch (t: Throwable) {
        record(t)
        throw AiException("status check failed")
    }

    override suspend fun downloadModel(onProgress: (String) -> Unit): Boolean {
        var completed = false
        var failed = false
        try {
            Generation.getClient().download().collect { st ->
                when (st) {
                    is DownloadStatus.DownloadStarted ->
                        onProgress("ダウンロード中… ${(st.bytesToDownload / 1_000_000)} MB")
                    is DownloadStatus.DownloadCompleted -> completed = true
                    is DownloadStatus.DownloadFailed -> {
                        failed = true
                        st.e?.let { record(it) }
                    }
                    else -> {}
                }
            }
        } catch (t: Throwable) {
            record(t)
            failed = true
        }
        return completed || !failed
    }

    override suspend fun generate(prompt: String): String = try {
        val resp = Generation.getClient().generateContent(prompt)
        resp.candidates.firstOrNull()?.text?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw AiException("empty response")
    } catch (e: AiException) {
        throw e
    } catch (t: Throwable) {
        record(t)
        throw AiException("generation failed")
    }
}

/** Facts about today that the buddy line may react to. */
data class BuddyFacts(
    val hour: Int,
    val doneToday: Int,
    val totalToday: Int,
    val streak: Int,
    val earnedToday: Int,
    val skySummary: String?,
    val returnedAfterGap: Boolean,
)

object BuddyPrompt {
    /**
     * The buddy-line prompt. The house rules are baked in: one short
     * line, no blame, no streak pressure, no exaggeration — the six
     * shared principles, enforced at the prompt.
     */
    fun build(facts: BuddyFacts): String {
        val band = when (facts.hour) {
            in 5..10 -> "朝"
            in 11..16 -> "昼"
            in 17..22 -> "夕方から夜"
            else -> "深夜"
        }
        val situation = buildString {
            append("時間帯は${band}。")
            if (facts.totalToday > 0) {
                append("今日のチャレンジは${facts.totalToday}件中${facts.doneToday}件できた。")
            }
            if (facts.earnedToday > 0) append("今日すでに${facts.earnedToday}ポイント得ている。")
            if (facts.streak >= 2) append("連続${facts.streak}日続いている。")
            if (facts.returnedAfterGap) append("数日ぶりにアプリを開いた。")
            facts.skySummary?.let { append("外の様子：$it。") }
        }
        return """
あなたは夜のコインランドリーで店番をする小さな炎「トモシ」。相棒として穏やかに話す。名前を推測しない。
状況：$situation
上の状況に合う、相棒からの一言を1行だけ書いてください。
条件：
・40字以内、1行だけ。絵文字・記号・引用符は使わない
・責めない、急かさない。連続記録で圧をかけない
・盛らない、煽らない。大げさな褒め言葉は使わない
・できていないことを指摘しない
一言だけを出力してください。説明や前置きは不要です。
""".trimIndent()
    }

    /**
     * Output gate: one line, short, plain. Anything else is rejected
     * and the caller falls back — a malformed AI line never reaches
     * the screen.
     */
    fun validate(raw: String): String? {
        val line = raw.trim().lines().firstOrNull()?.trim()?.trim('"', '「', '」', '『', '』')
            ?: return null
        if (line.isEmpty() || line.length > 60) return null
        if (line.contains("http") || line.contains("```")) return null
        return line
    }
}

/**
 * The state machine. Status determinations are cached in prefs so a
 * device that cannot run the model is not re-probed on every open;
 * a failed status check still earns one generation probe per day,
 * because some devices fail the check yet generate fine.
 */
class BuddyAiEngine(
    private val client: AiTextClient,
    private val prefs: SharedPreferences,
) {
    val lastErrorDetail: String get() = client.lastErrorDetail

    private fun cachedStatus(): AiStatus? =
        when (prefs.getString(KEY_STATUS, null)) {
            "available" -> AiStatus.AVAILABLE
            "needs_download" -> AiStatus.NEEDS_DOWNLOAD
            "unavailable" -> AiStatus.UNAVAILABLE
            else -> null
        }

    private fun cacheStatus(status: AiStatus) {
        val v = when (status) {
            AiStatus.AVAILABLE -> "available"
            AiStatus.NEEDS_DOWNLOAD -> "needs_download"
            AiStatus.UNAVAILABLE -> "unavailable"
            else -> null
        }
        if (v != null) prefs.edit().putString(KEY_STATUS, v).apply()
    }

    /** Cached AI line for [key] (date + progress), if one was made. */
    fun cachedLine(key: String): String? =
        if (prefs.getString(KEY_LINE_KEY, null) == key) prefs.getString(KEY_LINE, null) else null

    /**
     * Try to produce an AI buddy line for [facts]. Returns null when
     * the AI cannot or should not speak — the caller keeps the
     * rule-based line. Never downloads the model.
     */
    suspend fun tryLine(key: String, facts: BuddyFacts): String? {
        cachedLine(key)?.let { return it }
        when (cachedStatus()) {
            AiStatus.UNAVAILABLE, AiStatus.NEEDS_DOWNLOAD -> return null
            else -> {}
        }
        val status = try {
            withTimeoutOrNull(STATUS_TIMEOUT_MS) { client.checkStatus() }
                ?: throw AiException("status timeout")
        } catch (e: AiException) {
            return probe(key, facts)
        }
        return when (status) {
            AiStatus.AVAILABLE -> {
                cacheStatus(AiStatus.AVAILABLE)
                generateWithRetries(key, facts)
            }
            AiStatus.NEEDS_DOWNLOAD -> {
                cacheStatus(AiStatus.NEEDS_DOWNLOAD)
                null
            }
            AiStatus.UNAVAILABLE -> {
                cacheStatus(AiStatus.UNAVAILABLE)
                null
            }
            AiStatus.DOWNLOADING -> null // transient; ask again later
            AiStatus.CHECK_FAILED -> probe(key, facts)
        }
    }

    /** Status check failed: try one real generation (once per day). */
    private suspend fun probe(key: String, facts: BuddyFacts): String? {
        val today = LocalDate.now().toString()
        if (prefs.getString(KEY_PROBE_DATE, null) == today) return null
        prefs.edit().putString(KEY_PROBE_DATE, today).apply()
        val line = generateWithRetries(key, facts)
        if (line != null) cacheStatus(AiStatus.AVAILABLE)
        return line
    }

    /**
     * Generation with the guide's retry policy: one warm-up retry on
     * failure (AICore often fails its first call), and one
     * regeneration when the output fails validation.
     */
    private suspend fun generateWithRetries(key: String, facts: BuddyFacts): String? {
        val prompt = BuddyPrompt.build(facts)
        var validations = 0
        var warmupUsed = false
        while (true) {
            val raw = try {
                withTimeoutOrNull(GENERATE_TIMEOUT_MS) { client.generate(prompt) }
            } catch (e: AiException) {
                null
            }
            if (raw == null) {
                if (!warmupUsed) {
                    warmupUsed = true
                    delay(WARMUP_WAIT_MS)
                    continue
                }
                return null
            }
            val line = BuddyPrompt.validate(raw)
            if (line != null) {
                prefs.edit().putString(KEY_LINE_KEY, key).putString(KEY_LINE, line).apply()
                return line
            }
            validations++
            if (validations >= 2) return null
        }
    }

    // ---------- diagnostics (profile screen only) ----------

    data class Diagnosis(val status: AiStatus, val detail: String)

    /** Fresh status check for the diagnostics card. */
    suspend fun diagnose(): Diagnosis {
        val status = try {
            withTimeoutOrNull(STATUS_TIMEOUT_MS) { client.checkStatus() }
                ?: AiStatus.CHECK_FAILED
        } catch (e: AiException) {
            AiStatus.CHECK_FAILED
        }
        if (status == AiStatus.AVAILABLE || status == AiStatus.NEEDS_DOWNLOAD ||
            status == AiStatus.UNAVAILABLE
        ) {
            cacheStatus(status)
        }
        return Diagnosis(status, client.lastErrorDetail)
    }

    /** Model download — only ever called from the profile screen. */
    suspend fun prepareModel(onProgress: (String) -> Unit): Boolean {
        val ok = client.downloadModel(onProgress)
        if (ok) {
            // Re-check so the cached status reflects the new model.
            val status = try {
                client.checkStatus()
            } catch (e: AiException) {
                AiStatus.CHECK_FAILED
            }
            if (status == AiStatus.AVAILABLE) cacheStatus(AiStatus.AVAILABLE)
        }
        return ok
    }

    /** One sample generation for the diagnostics card. */
    suspend fun verifyGeneration(): String? {
        val raw = try {
            withTimeoutOrNull(GENERATE_TIMEOUT_MS) {
                client.generate("自己磨きアプリの相棒として、朝の挨拶を1行、30字以内で書いてください。絵文字は使わないでください。")
            }
        } catch (e: AiException) {
            null
        } ?: return null
        return BuddyPrompt.validate(raw)
    }

    companion object {
        private const val KEY_STATUS = "ai_status"
        private const val KEY_PROBE_DATE = "ai_probe_date"
        private const val KEY_LINE = "ai_line"
        private const val KEY_LINE_KEY = "ai_line_key"
        private const val STATUS_TIMEOUT_MS = 6_000L
        private const val GENERATE_TIMEOUT_MS = 18_000L
        private const val WARMUP_WAIT_MS = 1_000L
    }
}
