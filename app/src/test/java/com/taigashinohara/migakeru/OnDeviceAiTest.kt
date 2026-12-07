package com.taigashinohara.migakeru

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Scriptable fake client: counts calls, replays queued outputs. */
class FakeAiClient(
    var status: AiStatus = AiStatus.AVAILABLE,
    var statusThrows: Boolean = false,
    var throwFirstGenerates: Int = 0,
) : AiTextClient {
    val outputs = ArrayDeque<String>()
    var checkCalls = 0
    var generateCalls = 0
    var downloadCalls = 0
    override var lastErrorDetail: String = ""

    override suspend fun checkStatus(): AiStatus {
        checkCalls++
        if (statusThrows) {
            lastErrorDetail = "FakeStatusError: boom"
            throw AiException("status failed")
        }
        return status
    }

    override suspend fun downloadModel(onProgress: (String) -> Unit): Boolean {
        downloadCalls++
        return true
    }

    override suspend fun generate(prompt: String): String {
        generateCalls++
        if (generateCalls <= throwFirstGenerates) {
            lastErrorDetail = "FakeGenError: warmup"
            throw AiException("generation failed")
        }
        return outputs.removeFirstOrNull() ?: "いい調子だね"
    }
}

/** For screen tests: the AI simply does not exist there. */
object UnavailableAiClient : AiTextClient {
    override suspend fun checkStatus(): AiStatus = AiStatus.UNAVAILABLE
    override suspend fun downloadModel(onProgress: (String) -> Unit): Boolean = false
    override suspend fun generate(prompt: String): String = throw AiException("unavailable")
    override val lastErrorDetail: String = ""
}

/**
 * v0.16.0: the on-device AI state machine, verified entirely with a
 * fake client (the guide's test pattern — no real device needed).
 * The invariants that matter: the normal flow never downloads,
 * determined statuses are cached, a failed status check earns one
 * probe per day, the first generation failure gets one warm-up
 * retry, and invalid output is regenerated once, then dropped.
 */
@RunWith(RobolectricTestRunner::class)
class OnDeviceAiTest {

    private lateinit var prefs: SharedPreferences
    private val facts = BuddyFacts(
        hour = 9, doneToday = 1, totalToday = 3, streak = 2,
        earnedToday = 3, skySummary = "晴れ・最高20℃", returnedAfterGap = false,
    )

    @Before
    fun setUp() {
        prefs = RuntimeEnvironment.getApplication()
            .getSharedPreferences("migakeru_ai_test", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
    }

    private fun engine(client: FakeAiClient) = BuddyAiEngine(client, prefs)

    @Test
    fun available_generatesAndCachesLine() = runBlocking {
        val client = FakeAiClient()
        client.outputs.add(" いい朝だね ")
        val e = engine(client)
        assertEquals("いい朝だね", e.tryLine("k1", facts))
        // Second call for the same key: served from the line cache.
        assertEquals("いい朝だね", e.tryLine("k1", facts))
        assertEquals(1, client.generateCalls)
    }

    @Test
    fun needsDownload_neverGeneratesAndCachesStatus() = runBlocking {
        val client = FakeAiClient(status = AiStatus.NEEDS_DOWNLOAD)
        val e = engine(client)
        assertNull(e.tryLine("k1", facts))
        assertNull(e.tryLine("k2", facts))
        assertEquals(0, client.generateCalls)
        assertEquals(0, client.downloadCalls)
        assertEquals("status checked once, then cached", 1, client.checkCalls)
    }

    @Test
    fun unavailable_neverGenerates() = runBlocking {
        val client = FakeAiClient(status = AiStatus.UNAVAILABLE)
        val e = engine(client)
        assertNull(e.tryLine("k1", facts))
        assertEquals(0, client.generateCalls)
    }

    @Test
    fun checkFailed_probeSuccessPromotesToAvailable() = runBlocking {
        val client = FakeAiClient(statusThrows = true)
        client.outputs.add("ただいま")
        val e = engine(client)
        assertEquals("ただいま", e.tryLine("k1", facts))
        assertEquals(1, client.generateCalls)
        // Promoted: the next key goes through the normal path.
        client.statusThrows = false
        client.outputs.add("次の文")
        assertEquals("次の文", e.tryLine("k2", facts))
    }

    @Test
    fun checkFailed_probeOnlyOncePerDay() = runBlocking {
        val client = FakeAiClient(statusThrows = true, throwFirstGenerates = 99)
        val e = engine(client)
        assertNull(e.tryLine("k1", facts))
        val callsAfterProbe = client.generateCalls
        assertTrue("probe includes the warm-up retry", callsAfterProbe >= 2)
        assertNull(e.tryLine("k2", facts))
        assertEquals("no second probe today", callsAfterProbe, client.generateCalls)
    }

    @Test
    fun firstGenerationFailure_retriesOnceAfterWarmup() = runBlocking {
        val client = FakeAiClient(throwFirstGenerates = 1)
        client.outputs.add("あたたまった")
        val e = engine(client)
        assertEquals("あたたまった", e.tryLine("k1", facts))
        assertEquals(2, client.generateCalls)
    }

    @Test
    fun invalidOutput_regeneratedOnceThenDropped() = runBlocking {
        val client = FakeAiClient()
        client.outputs.add("x".repeat(100)) // too long
        client.outputs.add("短い一言")
        val e = engine(client)
        assertEquals("短い一言", e.tryLine("k1", facts))
        assertEquals(2, client.generateCalls)
    }

    @Test
    fun prompt_carriesFactsAndHouseRules() {
        val p = BuddyPrompt.build(facts)
        assertTrue(p.contains("3件中1件"))
        assertTrue(p.contains("責めない"))
        assertTrue(p.contains("盛らない"))
        assertTrue(p.contains("40字以内"))
    }

    @Test
    fun validate_gatesOutput() {
        assertEquals("一行目", BuddyPrompt.validate("一行目\n二行目"))
        assertEquals("素の一言", BuddyPrompt.validate("「素の一言」"))
        assertNull(BuddyPrompt.validate(""))
        assertNull(BuddyPrompt.validate("x".repeat(61)))
        assertNull(BuddyPrompt.validate("見て http://example.com"))
        assertNull(BuddyPrompt.validate("```json"))
    }

    @Test
    fun diagnose_reportsStatusAndCachesIt() = runBlocking {
        val client = FakeAiClient(status = AiStatus.NEEDS_DOWNLOAD)
        val e = engine(client)
        val d = e.diagnose()
        assertEquals(AiStatus.NEEDS_DOWNLOAD, d.status)
        // Cached: the normal flow now refuses without re-checking.
        assertNull(e.tryLine("k1", facts))
        assertEquals(1, client.checkCalls)
    }
}
