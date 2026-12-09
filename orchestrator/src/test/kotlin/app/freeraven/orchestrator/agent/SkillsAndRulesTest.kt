package app.freeraven.orchestrator.agent

import app.freeraven.core.data.db.RuleEntity
import app.freeraven.core.data.db.RuleKind
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime

class SkillsAndRulesTest {
    private val pack = SkillPackParser.parse(File("src/main/assets/skills.json").readText())

    @Test fun bundledSkillPackIsWellFormed() {
        assertTrue(pack.size >= 12)
        assertEquals(pack.size, pack.map { it.id }.toSet().size)
        pack.forEach {
            assertTrue(it.id, it.description.isNotBlank() && it.instructions.isNotBlank())
            assertTrue(it.id, it.description.length <= 160)
        }
    }

    @Test fun selectorPicksTheRightSkill() {
        val s = SkillSelector(pack.filter { it.phase <= 2 })
        assertEquals("web-research", s.select("research the best wireless earbuds under 100 dollars").first().id)
        assertEquals("translate", s.select("translate this message into French").first().id)
        assertEquals("compare-prices", s.select("compare prices for a robot vacuum").first().id)
        assertTrue(s.select("hello").isEmpty())
    }

    @Test fun disabledSkillsAreNeverPicked() {
        val s = SkillSelector(pack.map { if (it.id == "translate") it.copy(enabled = false) else it })
        assertTrue(s.select("translate this into Spanish").none { it.id == "translate" })
    }

    private fun tool(name: String, desc: String) = object : AgentTool {
        override val spec = ToolSpec(name, desc, JsonObject(emptyMap()))
        override val risk = ToolRisk.READ
        override suspend fun run(args: JsonObject, ctx: ToolContext) = ToolResult("")
    }

    @Test fun shortlistPutsSkillToolsFirstAndCaps() {
        val tools = listOf(tool("web_search", "Search the web"), tool("web_read", "Read a web page"),
            tool("time_now", "Current date and time"), tool("calculator", "Do arithmetic"))
        val skill = pack.first { it.id == "web-research" }
        val picked = ToolShortlist.pick("what time is it", tools, listOf(skill), max = 3)
        assertEquals(listOf("web_search", "web_read", "time_now"), picked.map { it.spec.name })
        // The match comes first; the base set (search, time) fills free slots.
        assertEquals(listOf("calculator", "web_search", "time_now"), ToolShortlist.pick("calculator please", tools, emptyList()).map { it.spec.name })
    }

    private fun rule(kind: RuleKind, text: String, scope: String = "all", enabled: Boolean = true) =
        RuleEntity(text.hashCode().toString(), kind, text, scope, enabled, createdAt = 1, updatedAt = 1)

    @Test fun ruleScopeAndDoRuleSteps() {
        val rules = listOf(
            rule(RuleKind.GUARDRAIL, "Never spend money"),
            rule(RuleKind.GUARDRAIL, "Never mention my health", scope = """["bot-a"]"""),
            rule(RuleKind.DO, "Fact-check claims and give sources"),
            rule(RuleKind.DO, "Answer in this format: Answer / Why / Next steps"),
            rule(RuleKind.DO, "End with a summary", enabled = false),
        )
        val forA = RuleSet.from(rules, "bot-a")
        val forB = RuleSet.from(rules, "bot-b")
        assertEquals(2, forA.guardrails.size)
        assertEquals(listOf("Never spend money"), forB.guardrails)
        assertTrue(forB.wantsFactCheck)
        assertFalse(forB.wantsSummary)
        assertEquals(listOf("Answer", "Why", "Next steps"), forB.answerFormat)
        assertNull(RuleSet.formatSections("Use bullet points"))
    }

    @Test fun promptOrderIsSafetyGuardrailsDoRulesPersonaSkillsTools() {
        val p = PromptBuilder.build(
            persona = "You are Raven.",
            rules = RuleSet(listOf("Never spend money"), listOf("Use bullet points")),
            skills = listOf(pack.first { it.id == "translate" }),
            tools = listOf(ToolSpec("time_now", "Current time", JsonObject(emptyMap()))),
            now = ZonedDateTime.of(2026, 11, 27, 9, 30, 0, 0, ZoneId.of("UTC")),
        )
        val order = listOf("# Always", "# Guardrails", "# Do rules", "# You", "# Skills", "Today is", "# Tools").map { p.indexOf(it) }
        assertTrue(p, order.all { it >= 0 } && order == order.sorted())
        assertTrue(p.contains("Friday 27 November 2026"))
    }

    @Test fun emptyRulesAddNoSections() {
        val p = PromptBuilder.build("", RuleSet.EMPTY, emptyList(), emptyList())
        assertFalse(p.contains("Guardrails") || p.contains("Do rules") || p.contains("# Tools"))
    }
}
