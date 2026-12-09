package app.freeraven.core.model.download

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** Lets the UI cancel the model the worker is downloading right now. */
@Singleton
class DownloadControl @Inject constructor() {
    private val cancelled = ConcurrentHashMap.newKeySet<String>()
    private val active = ConcurrentHashMap.newKeySet<String>()

    fun begin(id: String) {
        cancelled.remove(id)
        active.add(id)
    }

    fun end(id: String) {
        active.remove(id)
        cancelled.remove(id)
    }

    /** Returns true if [id] was being downloaded (the worker will stop and clean up). */
    fun cancel(id: String): Boolean {
        if (id !in active) return false
        cancelled.add(id)
        return true
    }

    fun isCancelled(id: String) = id in cancelled
}
