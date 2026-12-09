package app.freeraven.orchestrator.agent

import app.freeraven.core.data.SettingsRepository
import app.freeraven.core.data.db.KnowledgeFile
import app.freeraven.core.data.db.MemoryDao
import app.freeraven.core.data.db.MemoryEntity
import app.freeraven.inference.llm.EmbeddingEngine
import app.freeraven.inference.llm.Vectors
import kotlinx.coroutines.flow.Flow
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class MemoryHit(val content: String, val source: String, val score: Float)

/**
 * Memories and knowledge files. Searches by meaning with
 * the installed embedding model, and by word match when none is installed.
 * Vectors are stored with the model id they came from, so switching models
 * re-embeds instead of comparing vectors from different models.
 */
@Singleton
class MemoryStore @Inject constructor(
    private val dao: MemoryDao,
    private val embeddings: EmbeddingEngine,
    private val settings: SettingsRepository,
) {
    fun knowledge(botId: String): Flow<List<KnowledgeFile>> = dao.observeKnowledge(botId)

    suspend fun save(botId: String?, agentId: String?, text: String, source: String = "chat") {
        val vec = embeddings.embedDocument(text)
        dao.upsert(MemoryEntity(UUID.randomUUID().toString(), botId, agentId, text, source,
            embedding = vec?.let(Vectors::toBytes), createdAt = System.currentTimeMillis()))
        markModel()
    }

    /** Adds a text file to a bot's knowledge, cut into chunks that fit the embedding window. */
    suspend fun addKnowledge(botId: String, name: String, text: String): Int {
        val source = "file:$name"
        dao.deleteSource(botId, source) // re-adding a file replaces it
        val chunks = KnowledgeChunker.split(text)
        for (c in chunks) save(botId, null, c, source)
        return chunks.size
    }

    suspend fun removeKnowledge(botId: String, source: String) = dao.deleteSource(botId, source)

    suspend fun search(botId: String?, query: String, limit: Int = 6, agentId: String? = null): List<MemoryHit> {
        val all = dao.forOwner(botId ?: "", agentId ?: "")
        if (all.isEmpty()) return emptyList()
        val q = embeddings.embedQuery(query)
        if (q != null) {
            ensureEmbedded(all)
            val fresh = dao.forOwner(botId ?: "", agentId ?: "")
            val ranked = fresh.mapNotNull { m -> m.embedding?.let { MemoryHit(m.content, m.source, Vectors.cosine(q, Vectors.fromBytes(it))) } }
                .filter { it.score >= MIN_SCORE }.sortedByDescending { it.score }.take(limit)
            if (ranked.isNotEmpty()) return ranked
        }
        // Word match: used without an embedding model, or when nothing is close in meaning.
        val words = SkillSelector.tokens(query).toSet()
        return all.map { m -> MemoryHit(m.content, m.source, SkillSelector.tokens(m.content).count { it in words }.toFloat()) }
            .filter { it.score > 0 }.sortedByDescending { it.score }.take(limit)
    }

    /** Embeds memories saved before a model was installed, and re-embeds after a model change. */
    private suspend fun ensureEmbedded(all: List<MemoryEntity>) {
        val current = embeddings.modelId() ?: return
        if (settings.embeddingModel() != current) {
            dao.clearEmbeddings()
            settings.setEmbeddingModel(current)
        }
        for (m in dao.pendingEmbedding().filter { p -> all.any { it.id == p.id } }.take(200)) {
            embeddings.embedDocument(m.content)?.let { dao.setEmbedding(m.id, Vectors.toBytes(it)) }
        }
    }

    private suspend fun markModel() {
        val current = embeddings.modelId() ?: return
        if (settings.embeddingModel() == null) settings.setEmbeddingModel(current)
    }

    companion object {
        /** Below this cosine similarity a memory is not considered related. */
        const val MIN_SCORE = 0.35f
    }
}

/** Cuts text into ~800-character chunks at paragraph, then sentence, boundaries. */
object KnowledgeChunker {
    fun split(text: String, size: Int = 800, maxChunks: Int = 400): List<String> {
        val paras = text.replace("\r", "").split(Regex("\n\\s*\n")).map { it.trim() }.filter { it.isNotEmpty() }
        val pieces = paras.flatMap { p -> if (p.length <= size) listOf(p) else sentences(p, size) }
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        for (p in pieces) {
            if (cur.isNotEmpty() && cur.length + p.length + 2 > size) { out += cur.toString(); cur.clear() }
            if (cur.isNotEmpty()) cur.append("\n\n")
            cur.append(p)
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out.take(maxChunks)
    }

    private fun sentences(p: String, size: Int): List<String> {
        val parts = p.split(Regex("(?<=[.!?])\\s+"))
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        for (s in parts) {
            val piece = if (s.length > size) s.chunked(size) else listOf(s)
            for (x in piece) {
                if (cur.isNotEmpty() && cur.length + x.length + 1 > size) { out += cur.toString(); cur.clear() }
                if (cur.isNotEmpty()) cur.append(' ')
                cur.append(x)
            }
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }
}
