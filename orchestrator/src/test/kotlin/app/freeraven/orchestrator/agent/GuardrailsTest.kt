package app.freeraven.orchestrator.agent

import app.freeraven.core.data.db.RuleEntity
import app.freeraven.core.data.db.RuleKind
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime

class GuardrailsTest {
    private fun parse(t: String) = GuardrailParser.parse(t)

    @Test fun callsAtNight() {
        val g = parse("Never call anyone between 10 pm and 7 am.")
        assertTrue(g.confident)
        assertEquals(listOf("phone_call"), g.rule!!.tools)
        assertEquals(22 * 60, g.rule!!.fromMinute)
        assertEquals(7 * 60, g.rule!!.toMinute)
        assertEquals("Blocks phone calls between 22:00 and 07:00", g.description)
        assertEquals(22 * 60, parse("No calls after 10pm").rule!!.fromMinute)
        assertEquals(7 * 60, parse("No calls after 10pm").rule!!.toMinute)
        assertEquals(22 * 60, parse("Don't phone people at night").rule!!.fromMinute)
    }

    @Test fun showMeFirstBecomesAsk() {
        val g = parse("Never send a message or email without showing it to me first.")
        assertTrue(g.confident)
        assertEquals(GuardrailEffect.ASK, g.rule!!.effect)
        assertTrue("sms_send" in g.rule!!.tools && "gmail_draft" in g.rule!!.tools)
        assertFalse("phone_call" in g.rule!!.tools)
    }

    @Test fun verbsPickTheRightTools() {
        assertEquals(listOf("location_get"), parse("Never share my location.").rule!!.tools)
        assertEquals(listOf("camera_capture"), parse("Never take photos").rule!!.tools)
        assertEquals(listOf("gallery_search"), parse("Never look at my photos").rule!!.tools)
        // Image generation: made pictures are not photos.
        assertEquals(listOf("image_generate"), parse("Never draw pictures").rule!!.tools)
        assertEquals(listOf("image_generate"), parse("Never generate images").rule!!.tools)
        assertEquals(listOf("gallery_search"), parse("Never look at my pictures").rule!!.tools)
        assertEquals(listOf("camera_capture"), parse("Never take pictures").rule!!.tools)
        assertEquals(listOf("apps_manage"), parse("Never uninstall apps").rule!!.tools)
        assertEquals(listOf("apps_launch"), parse("Never open apps").rule!!.tools)
        assertEquals(listOf("wifi_set"), parse("Don't turn off Wi-Fi").rule!!.tools)
        assertEquals(listOf("calendar_create_event"), parse("Never add events to my calendar").rule!!.tools)
    }

    @Test fun whatCodeCannotCheckStaysPromptOnly() {
        // No delete tool exists: searching photos is not deleting them.
        assertNull(parse("Never delete photos or files.").rule)
        assertNull(parse("Never mention my health in replies.").rule)
        val money = parse("Never spend money or buy anything.")
        assertNull(money.rule)
        assertTrue(money.description.contains("spend money"))
    }

    @Test fun conditionsItCannotCheckAreFlagged() {
        // It can block link opening, but not "that arrive by SMS": not confident, so off unless the user chooses.
        val links = parse("Never open links that arrive by SMS.")
        assertTrue(links.rule!!.tools.contains("web_read"))
        assertFalse("sms_send" in links.rule!!.tools)
        assertFalse(links.confident)
        assertTrue("arrive" in links.unclear)
        assertFalse(parse("Never call my boss").confident)
    }

    @Test fun numbersAreTargets() {
        val g = parse("Never text +34 600 123 456")
        assertEquals(listOf("34600123456"), g.rule!!.numbers)
        assertTrue(g.rule!!.coversNumber(JsonObject(mapOf("number" to JsonPrimitive("600123456")))))
        assertFalse(g.rule!!.coversNumber(JsonObject(mapOf("number" to JsonPrimitive("+34 699 000 111")))))
    }

    @Test fun windowsWrapMidnight() {
        val r = EnforcedRule(listOf("phone_call"), fromMinute = 22 * 60, toMinute = 7 * 60)
        assertTrue(r.inWindow(LocalTime.of(23, 30)))
        assertTrue(r.inWindow(LocalTime.of(6, 59)))
        assertFalse(r.inWindow(LocalTime.of(7, 0)))
        assertFalse(r.inWindow(LocalTime.of(12, 0)))
    }

    private fun entity(text: String, rule: EnforcedRule?, scope: String = "all", enforcedJson: String? = rule?.let(RuleGuardrails::encode)) =
        RuleEntity(text.hashCode().toString(), RuleKind.GUARDRAIL, text, scope, true, enforcedJson, 0, 0)

    private val ctx = ToolContext(null, "raven", null)
    private val none = JsonObject(emptyMap())

    @Test fun enforcerBlocksAsksAndRespectsTimeAndScope() = runTest {
        var time = LocalTime.of(23, 0)
        val rules = listOf(
            entity("Never call anyone between 10 pm and 7 am.", parse("Never call anyone between 10 pm and 7 am.").rule),
            entity("Never send a message without showing me first", parse("Never send a message without showing me first").rule),
            entity("Never share my location", parse("Never share my location").rule, scope = "[\"work-bot\"]"),
            entity("Never mention my health", null), // prompt only
        )
        val g = RuleGuardrails({ rules }, { time })
        assertEquals("Never call anyone between 10 pm and 7 am.", g.blocks("phone_call", none, ctx))
        time = LocalTime.of(12, 0)
        assertNull(g.blocks("phone_call", none, ctx))
        assertNull(g.blocks("sms_send", none, ctx))
        assertEquals("Never send a message without showing me first", g.asks("sms_send", none, ctx))
        // Scoped to another bot.
        assertNull(g.blocks("location_get", none, ctx))
        assertEquals("Never share my location", g.blocks("location_get", none, ToolContext(null, "work-bot", null)))
    }

    @Test fun unreadableGuardrailFailsClosed() = runTest {
        val g = RuleGuardrails({ listOf(entity("Never call anyone", null, enforcedJson = "{broken")) }, { LocalTime.NOON })
        assertTrue(g.blocks("web_search", none, ctx)!!.contains("could not be read"))
    }
}
