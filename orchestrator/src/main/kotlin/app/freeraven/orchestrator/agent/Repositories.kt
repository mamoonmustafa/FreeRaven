package app.freeraven.orchestrator.agent

import android.content.Context
import app.freeraven.core.data.db.RuleDao
import app.freeraven.core.data.db.RuleEntity
import app.freeraven.core.data.db.RuleKind
import app.freeraven.core.data.db.SkillDao
import app.freeraven.core.data.db.SkillEntity
import app.freeraven.core.data.db.SkillOverrideEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Built-in skills (asset) plus the user's own, with on/off switches. */
@Singleton
class SkillLibrary @Inject constructor(
    @ApplicationContext context: Context,
    private val dao: SkillDao,
    private val tools: javax.inject.Provider<Set<@JvmSuppressWildcards AgentTool>>,
) {
    /** Built-in skills whose phase has shipped. Raise as phases land. */
    val availablePhase = 3

    val builtIns: List<Skill> = context.assets.open("skills.json").bufferedReader().use { SkillPackParser.parse(it.readText()) }

    val skills: Flow<List<Skill>> = combine(dao.observeAll(), dao.observeOverrides()) { own, overrides ->
        merge(own, overrides)
    }

    suspend fun current(): List<Skill> = merge(dao.all(), dao.overrides())

    private fun merge(own: List<SkillEntity>, overrides: List<SkillOverrideEntity>): List<Skill> {
        val off = overrides.associate { it.skillId to it.enabled }
        return builtIns.map { it.copy(enabled = off[it.id] ?: true) } +
            own.map { Skill(it.id, it.name, it.description, it.instructions, it.toolNames, phase = 2, builtIn = false, enabled = it.enabled) }
    }

    /** Skills that can actually run now: enabled, their phase has shipped, and every tool they name exists. */
    suspend fun usable(): List<Skill> {
        val names = tools.get().map { it.spec.name }.toSet()
        return current().filter { it.enabled && it.phase <= availablePhase && names.containsAll(it.tools) }
    }

    suspend fun setEnabled(skill: Skill, enabled: Boolean) {
        if (skill.builtIn) dao.setOverride(SkillOverrideEntity(skill.id, enabled))
        else dao.all().firstOrNull { it.id == skill.id }?.let { dao.upsert(it.copy(enabled = enabled, updatedAt = System.currentTimeMillis())) }
    }

    suspend fun saveCustom(id: String?, name: String, description: String, instructions: String, tools: List<String>) {
        val now = System.currentTimeMillis()
        dao.upsert(SkillEntity(id ?: UUID.randomUUID().toString(), name.trim().take(60), description.trim().take(160),
            instructions.trim().take(4000), tools, createdAt = now, updatedAt = now))
    }

    suspend fun deleteCustom(id: String) { dao.all().firstOrNull { it.id == id }?.let { dao.delete(it) } }

    fun export(skill: Skill): String = SkillFiles.export(skill)
    suspend fun import(text: String) = SkillFiles.import(text).let { saveCustom(null, it.name, it.description, it.instructions, it.tools) }
}

@Serializable
private data class SkillFile(val format: String = "freeraven-skill", val version: Int = 1, val name: String,
                             val description: String, val instructions: String, val tools: List<String> = emptyList())

object SkillFiles {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }
    fun export(s: Skill): String = json.encodeToString(SkillFile.serializer(), SkillFile(name = s.name, description = s.description, instructions = s.instructions, tools = s.tools))
    fun import(text: String): Skill {
        val f = runCatching { json.decodeFromString(SkillFile.serializer(), text) }.getOrElse { throw IllegalArgumentException("This is not a FreeRaven skill file") }
        require(f.format == "freeraven-skill") { "This is not a FreeRaven skill file" }
        require(f.name.isNotBlank() && f.instructions.isNotBlank()) { "The skill needs a name and instructions" }
        return Skill("import", f.name, f.description, f.instructions, f.tools, builtIn = false)
    }
}

/** A rule template shown in Settings → Rules for one-tap adding. */
data class RuleTemplate(val kind: RuleKind, val text: String)

@Singleton
class RulesRepository @Inject constructor(private val dao: RuleDao) {
    val rules: Flow<List<RuleEntity>> = dao.observeAll()

    suspend fun ruleSetFor(ownerId: String?): RuleSet = RuleSet.from(dao.enabled(), ownerId)

    /**
     * Saves a rule; returns an error message or null. [enforce] stores the code-enforced form of a
     * guardrail (the user confirmed the interpretation); null keeps it prompt-only.
     */
    suspend fun save(existing: RuleEntity?, kind: RuleKind, text: String, scope: String = "all", enforce: EnforcedRule? = null): String? {
        val t = text.trim()
        if (t.isEmpty()) return "Write the rule first."
        if (t.length > RuleSet.MAX_RULE_CHARS) return "Keep rules under ${RuleSet.MAX_RULE_CHARS} characters (this one is ${t.length})."
        val now = System.currentTimeMillis()
        dao.upsert((existing ?: RuleEntity(UUID.randomUUID().toString(), kind, t, createdAt = now, updatedAt = now))
            .copy(kind = kind, text = t, scope = scope, updatedAt = now,
                enforcedJson = if (kind == RuleKind.GUARDRAIL) enforce?.let(RuleGuardrails::encode) else null))
        return null
    }

    suspend fun setEnabled(rule: RuleEntity, enabled: Boolean) = dao.upsert(rule.copy(enabled = enabled, updatedAt = System.currentTimeMillis()))
    suspend fun delete(rule: RuleEntity) = dao.delete(rule)

    val templates = listOf(
        RuleTemplate(RuleKind.GUARDRAIL, "Never spend money or buy anything."),
        RuleTemplate(RuleKind.GUARDRAIL, "Never send a message or email without showing it to me first."),
        RuleTemplate(RuleKind.GUARDRAIL, "Never call anyone between 10 pm and 7 am."),
        RuleTemplate(RuleKind.GUARDRAIL, "Never share my location."),
        RuleTemplate(RuleKind.GUARDRAIL, "Never delete photos or files."),
        RuleTemplate(RuleKind.GUARDRAIL, "Never mention my health in replies."),
        RuleTemplate(RuleKind.GUARDRAIL, "Never open links that arrive by SMS."),
        RuleTemplate(RuleKind.DO, "End every answer with a short summary."),
        RuleTemplate(RuleKind.DO, "Fact-check claims and give sources."),
        RuleTemplate(RuleKind.DO, "Answer in this format: Answer / Why / Next steps"),
        RuleTemplate(RuleKind.DO, "Use bullet points."),
        RuleTemplate(RuleKind.DO, "Keep answers under 100 words unless I ask for more."),
        RuleTemplate(RuleKind.DO, "Use metric units and 24-hour time."),
    )
}
