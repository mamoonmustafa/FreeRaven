package app.freeraven.orchestrator.agent

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.ln

/** A packaged way of doing one job. Instructions and tool names only, never code. */
@Serializable
data class Skill(
    val id: String,
    val name: String,
    /** One line; this is what automatic selection matches against. */
    val description: String,
    val instructions: String,
    val tools: List<String> = emptyList(),
    /** Extra words that should match (synonyms, typical phrasings). */
    val keywords: List<String> = emptyList(),
    /** Phase whose capabilities the skill needs; skills for later phases stay hidden until then. */
    val phase: Int = 2,
    val builtIn: Boolean = true,
    val enabled: Boolean = true,
)

@Serializable
private data class SkillPack(val version: Int, val skills: List<Skill>)

object SkillPackParser {
    private val json = Json { ignoreUnknownKeys = true }
    fun parse(text: String): List<Skill> = json.decodeFromString(SkillPack.serializer(), text).skills
}

/**
 * Picks the skills that fit a request. Lexical BM25-style scoring over name,
 * description and keywords, so it works before any embedding model is
 * installed; Phase 2's embedding search can replace [score] later.
 */
class SkillSelector(private val skills: List<Skill>) {
    private val docs = skills.map { tokens("${it.name} ${it.description} ${it.keywords.joinToString(" ")}") }
    private val avgLen = docs.map { it.size }.average().takeIf { it > 0 } ?: 1.0
    private val df: Map<String, Int> = docs.flatMap { it.toSet() }.groupingBy { it }.eachCount()

    fun select(request: String, max: Int = 3, minScore: Double = 1.2): List<Skill> {
        val q = tokens(request).toSet()
        if (q.isEmpty()) return emptyList()
        return skills.indices
            .map { i -> skills[i] to score(q, docs[i]) }
            .filter { it.second >= minScore && it.first.enabled }
            .sortedByDescending { it.second }
            .take(max)
            .map { it.first }
    }

    private fun score(query: Set<String>, doc: List<String>): Double {
        val n = skills.size.toDouble()
        val k1 = 1.2
        val b = 0.75
        val tf = doc.groupingBy { it }.eachCount()
        return query.sumOf { term ->
            val f = tf[term] ?: return@sumOf 0.0
            val idf = ln(1 + (n - (df[term] ?: 0) + 0.5) / ((df[term] ?: 0) + 0.5))
            idf * (f * (k1 + 1)) / (f + k1 * (1 - b + b * doc.size / avgLen))
        }
    }

    companion object {
        private val STOP = setOf(
            "the", "a", "an", "and", "or", "of", "to", "in", "on", "for", "with", "me", "my", "i", "you", "it",
            "is", "are", "be", "this", "that", "please", "can", "could", "would", "what", "how", "do", "does", "about",
            "from", "at", "by", "as", "some", "any", "get", "give", "make", "tell", "show",
        )

        fun tokens(text: String): List<String> =
            text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 1 && it !in STOP }.map(::stem)

        /** Tiny suffix stripper so "summaries", "summarise" and "summary" meet. */
        private fun stem(w: String): String = when {
            w.length > 5 && w.endsWith("ies") -> w.dropLast(3) + "y"
            w.length > 6 && (w.endsWith("ise") || w.endsWith("ize")) -> w.dropLast(3) + "y"
            w.length > 5 && w.endsWith("ing") -> w.dropLast(3)
            w.length > 4 && w.endsWith("es") && !w.endsWith("ses") -> w.dropLast(2)
            w.length > 3 && w.endsWith("s") && !w.endsWith("ss") -> w.dropLast(1)
            else -> w
        }
    }
}

/**
 * Chooses the tools sent to the model for one request: the
 * tools of the selected skills first, then the best lexical matches among the
 * remaining allowed tools, never more than [max].
 */
object ToolShortlist {
    fun pick(request: String, allowed: List<AgentTool>, skills: List<Skill>, max: Int = 6): List<AgentTool> {
        val byName = allowed.associateBy { it.spec.name }
        val fromSkills = skills.flatMap { it.tools }.distinct().mapNotNull { byName[it] }
        val q = SkillSelector.tokens(request).toSet()
        val rest = allowed.filter { it !in fromSkills }
            .map { t -> t to SkillSelector.tokens("${t.spec.name.replace('_', ' ')} ${t.spec.description}").count { it in q } }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .map { it.first }
        // Questions like "weather tomorrow?" share no words with any tool; keep the basics available.
        val base = BASE.mapNotNull { byName[it] }
        return (fromSkills + rest + base).distinct().take(max)
    }

    /** Offered whenever there is room and the bot has them. */
    val BASE = listOf("web_search", "time_now", "calculator", "memory_search")
}
