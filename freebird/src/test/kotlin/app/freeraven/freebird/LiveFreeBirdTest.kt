package app.freeraven.freebird

import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Runs against a real FreeBird server, only when FREEBIRD_LIVE_ADDRESS and FREEBIRD_LIVE_CODE are set
 * (start FreeBird with MROG_REMOTE=1, then POST /api/remote/pairing for the code). Skipped otherwise.
 */
class LiveFreeBirdTest {
    private val address = System.getenv("FREEBIRD_LIVE_ADDRESS")
    private val code = System.getenv("FREEBIRD_LIVE_CODE")

    @Test fun pairListChatAndStream() = runBlocking {
        assumeTrue(address != null && code != null)
        val bad = runCatching { FreeBirdClient.pair(address!!, "000000", "x") }.exceptionOrNull()
        assertTrue("wrong code: $bad", bad is FreeBirdException.BadCode)

        val conn = FreeBirdClient.pair(address!!, code!!, "Live test phone")
        val client = FreeBirdClient(conn)
        val bots = client.bots()
        assertTrue("need at least one bot", bots.isNotEmpty())
        val bot = bots.first()
        assertTrue(client.threads().any { it.id == bot.threadId })

        val seen = async { withTimeout(15_000) { client.events().first { it is FbEvent.MessageCreated } } }
        kotlinx.coroutines.delay(500)
        val sent = client.send(bot.threadId, "hello from FreeRaven live test")
        assertEquals("user", sent.role)
        assertTrue(seen.await() is FbEvent.MessageCreated)
        assertTrue(client.messages(bot.threadId).any { it.id == sent.id })

        // Reused code must fail; a bogus token must be rejected.
        val reuse = runCatching { FreeBirdClient.pair(address, code, "again") }.exceptionOrNull()
        assertTrue(reuse is FreeBirdException.BadCode)
        val forged = runCatching { FreeBirdClient(conn.copy(token = conn.token + "x")).bots() }.exceptionOrNull()
        assertTrue(forged is FreeBirdException.Unauthorized)
    }
}
