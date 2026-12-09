package app.freeraven.freebird

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class FreeBirdClientTest {
    private val server = MockWebServer()
    private lateinit var client: FreeBirdClient

    @Before fun setUp() {
        server.start()
        client = FreeBirdClient(FbConnection(server.url("/").toString().trimEnd('/'), "tok123", "dev1"))
    }

    @After fun tearDown() = server.shutdown()

    private fun json(body: String, code: Int = 200) =
        MockResponse().setResponseCode(code).setHeader("content-type", "application/json").setBody(body)

    private fun msg(id: String = "m1", extra: String = "") = """
        {"id":"$id","threadId":"t1","role":"bot","botId":"b1","status":"done","createdAt":"2026-01-01T00:00:00Z",
         "futureField":123,"parts":[{"type":"text","text":"hi"}$extra]}""".trimIndent()

    @Test fun normalizeAddress() {
        assertEquals("http://192.168.1.26:8787", normalizeAddress(" 192.168.1.26:8787/ "))
        assertEquals("https://pc.ts.net", normalizeAddress("https://pc.ts.net/some/path"))
        assertNull(normalizeAddress(""))
        assertNull(normalizeAddress("has space"))
        assertNull(normalizeAddress(":8787"))
    }

    @Test fun pairSuccessSendsCodeAndName() = runBlocking {
        server.enqueue(json("""{"deviceId":"d9","token":"secret"}"""))
        val c = FreeBirdClient.pair(server.url("/").toString(), " 123456 ", "My phone")
        assertEquals("secret", c.token); assertEquals("d9", c.deviceId)
        val req = server.takeRequest()
        assertEquals("/pair/claim", req.path)
        assertNull(req.getHeader("Authorization"))
        assertTrue(req.body.readUtf8().let { it.contains("\"code\":\"123456\"") && it.contains("My phone") })
    }

    private fun pairError(status: Int, body: String): FreeBirdException {
        server.enqueue(json(body, status))
        return try {
            runBlocking { FreeBirdClient.pair(server.url("/").toString(), "000000", "p") }
            fail("expected exception"); error("unreachable")
        } catch (e: FreeBirdException) { e }
    }

    @Test fun pairErrorsAreMapped() {
        assertTrue(pairError(403, """{"error":{"code":"bad_code","message":"x"}}""") is FreeBirdException.BadCode)
        assertTrue(pairError(429, """{"error":{"code":"too_many_attempts","message":"x"}}""") is FreeBirdException.TooManyAttempts)
        assertTrue(pairError(404, """{"error":{"code":"remote_off","message":"x"}}""") is FreeBirdException.RemoteOff)
    }

    @Test fun unreachableServer() {
        server.shutdown()
        try {
            runBlocking { client.bots() }
            fail()
        } catch (e: FreeBirdException.Unreachable) { /* ok */ }
    }

    @Test fun botsSendsBearerAndIgnoresUnknownFields() = runBlocking {
        server.enqueue(json("""{"bots":[{"id":"b1","name":"Raven","isPrimary":true,"threadId":"t1","extra":{"a":1}}]}"""))
        val bots = client.bots()
        assertEquals("Raven", bots.single().name)
        assertEquals("Bearer tok123", server.takeRequest().getHeader("Authorization"))
    }

    @Test fun revokedTokenIsUnauthorized() {
        server.enqueue(json("""{"error":{"code":"unauthorized","message":"no"}}""", 401))
        try { runBlocking { client.threads() }; fail() } catch (e: FreeBirdException.Unauthorized) { /* ok */ }
    }

    @Test fun sendPostsTextAndParsesReply() = runBlocking {
        server.enqueue(json("""{"message":${msg("m2")}}""", 201))
        val sent = client.send("t1", "hello \"quoted\"\nline2")
        assertEquals("m2", sent.id)
        val req = server.takeRequest()
        assertEquals("/api/threads/t1/messages", req.path)
        assertEquals("hello \"quoted\"\nline2", FreeBirdClient.json.parseToJsonElement(req.body.readUtf8())
            .let { (it as kotlinx.serialization.json.JsonObject)["text"]!!.let { v -> (v as kotlinx.serialization.json.JsonPrimitive).content } })
    }

    @Test fun messageSurfacesPendingApprovalsAndQuestions() = runBlocking {
        val tool = """,{"type":"tool","callId":"c","name":"run_command","args":{"cmd":"ls"},"status":"pending_approval",
            "approval":{"id":"ap1","kind":"terminal","summary":"ls","badges":["shell"],"canAlways":true}},
            {"type":"question","questionId":"q1","question":"Which?","options":["a","b"]},
            {"type":"question","questionId":"q2","question":"old","answer":"x"}"""
        server.enqueue(json("""{"messages":[${msg("m1", tool)}]}"""))
        val m = client.messages("t1").single()
        assertEquals("hi", m.text)
        assertEquals("ap1", m.pendingApprovals.single().id)
        assertEquals(listOf("q1"), m.openQuestions.map { it.questionId })
    }

    @Test fun decideAndAnswerAndStop() = runBlocking {
        repeat(3) { server.enqueue(MockResponse().setResponseCode(204)) }
        client.decide("ap1", ApprovalDecision.AllowOnce)
        client.answer("q1", "a")
        client.stop("t1")
        val r1 = server.takeRequest(); val r2 = server.takeRequest(); val r3 = server.takeRequest()
        assertEquals("/api/approvals/ap1", r1.path); assertTrue(r1.body.readUtf8().contains("allow_once"))
        assertEquals("/api/questions/q1", r2.path)
        assertEquals("/api/threads/t1/stop", r3.path)
    }

    @Test fun expiredApprovalIsGone() {
        server.enqueue(json("""{"error":{"code":"expired","message":"This request is no longer waiting."}}""", 410))
        try { runBlocking { client.decide("ap1", ApprovalDecision.Deny) }; fail() }
        catch (e: FreeBirdException.Gone) { assertEquals("This request is no longer waiting.", e.message) }
    }

    @Test fun eventStreamParsesAndResumesWithLastEventId() = runBlocking {
        val sse1 = "retry: 2000\n\nevent: stream.hello\ndata: {\"type\":\"stream.hello\"}\n\n" +
            ": comment\n\nid: e5\nevent: message.created\ndata: {\"type\":\"message.created\",\"message\":${msg("m7").replace("\n", "")}}\n\n" +
            "event: message.delta\ndata: {\"threadId\":\"t1\",\"messageId\":\"m7\",\"text\":\"yo\",\"kind\":\"text\"}\n\n"
        server.enqueue(MockResponse().setHeader("content-type", "text/event-stream").setBody(sse1))
        server.enqueue(MockResponse().setHeader("content-type", "text/event-stream")
            .setBody("event: thread.activity\ndata: {\"threadId\":\"t1\",\"activity\":\"thinking\"}\n\n"))
        val events = client.events(retryMillis = 10).take(4).toList()
        assertTrue(events[0] is FbEvent.Hello)
        assertEquals("m7", (events[1] as FbEvent.MessageCreated).message.id)
        assertEquals("yo", (events[2] as FbEvent.MessageDelta).text)
        assertEquals("thinking", (events[3] as FbEvent.Activity).activity)
        server.takeRequest()
        assertEquals("e5", server.takeRequest().getHeader("Last-Event-ID"))
    }

    @Test fun eventStreamRevokedTokenEndsFlow() {
        server.enqueue(MockResponse().setResponseCode(401))
        try { runBlocking { client.events(10).first() }; fail() } catch (e: FreeBirdException.Unauthorized) { /* ok */ }
    }

    @Test fun garbageBodyBecomesFriendlyError() {
        server.enqueue(json("not json"))
        try { runBlocking { client.bots() }; fail() } catch (e: FreeBirdException.Http) { assertTrue(e.message!!.contains("unexpected")) }
    }

    @Test fun checkpointsListAndRewind() = runBlocking {
        server.enqueue(json("""{"checkpoints":[{"id":"cp_a","botId":"b1","label":"After: hi","kind":"reply","at":"2026-01-01T00:00:00Z","fileCount":3,"totalBytes":120,"extra":1}]}"""))
        val list = client.checkpoints("b1")
        assertEquals(1, list.size)
        assertEquals("After: hi", list[0].label)
        assertEquals("/api/bots/b1/checkpoints", server.takeRequest().path)
        server.enqueue(json("""{"restored":2,"removed":1,"safety":null}"""))
        val r = client.rewind("cp_a")
        assertEquals(2, r.restored)
        assertEquals(1, r.removed)
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/api/checkpoints/cp_a/restore", req.path)
        assertEquals("Bearer tok123", req.getHeader("Authorization"))
    }

    @Test fun rewindWhileBusyIsAnError() {
        server.enqueue(json("""{"error":{"code":"busy","message":"Wait for the reply to finish, or stop it, then rewind."}}""", 409))
        try { runBlocking { client.rewind("cp_a") }; fail("expected error") } catch (e: FreeBirdException) { assertTrue(e.message!!.contains("Wait")) }
    }
}
