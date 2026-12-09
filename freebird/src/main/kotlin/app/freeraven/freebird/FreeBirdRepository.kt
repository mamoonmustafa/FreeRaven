package app.freeraven.freebird

import android.os.Build
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** This phone's pairing with a FreeBird PC, and the client built from it. One per app. */
@Singleton
class FreeBirdRepository @Inject constructor(private val store: ConnectionStore) {
    private val _connection = MutableStateFlow(store.load())

    /** Null until the phone is paired. */
    val connection: StateFlow<FbConnection?> = _connection.asStateFlow()

    /** Pairs with the code shown on the PC. Throws a [FreeBirdException] with a message fit to show. */
    suspend fun pair(address: String, code: String, deviceName: String = defaultDeviceName()) {
        val paired = FreeBirdClient.pair(address, code, deviceName)
        store.save(paired)
        _connection.value = paired
    }

    /** Forgets the pairing on this phone. Revoke it on the PC too (Settings, Devices) to kill the token. */
    fun unpair() {
        store.clear()
        _connection.value = null
    }

    /** A client for the current pairing, or null when not paired. */
    fun client(): FreeBirdClient? = _connection.value?.let { FreeBirdClient(it) }

    private fun defaultDeviceName() = listOfNotNull(Build.MANUFACTURER, Build.MODEL).joinToString(" ").ifBlank { "FreeRaven phone" }
        .let { "FreeRaven · $it".take(60) }
}
