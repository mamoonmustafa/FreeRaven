package app.freeraven.freebird

import app.freeraven.security.SecretStore
import javax.inject.Inject
import javax.inject.Singleton

/** Where this phone is paired: the PC's address and this device's own token. */
data class FbConnection(val baseUrl: String, val token: String, val deviceId: String)

interface ConnectionStore {
    fun load(): FbConnection?
    fun save(connection: FbConnection)
    fun clear()
}

/** Keeps the pairing in the Android Keystore-backed [SecretStore]; the token never touches plain storage. */
@Singleton
class SecureConnectionStore @Inject constructor(private val secrets: SecretStore) : ConnectionStore {
    override fun load(): FbConnection? {
        val url = secrets.get(URL) ?: return null
        val token = secrets.get(TOKEN) ?: return null
        return FbConnection(url, token, secrets.get(DEVICE).orEmpty())
    }

    override fun save(connection: FbConnection) {
        secrets.put(URL, connection.baseUrl)
        secrets.put(TOKEN, connection.token)
        secrets.put(DEVICE, connection.deviceId)
    }

    override fun clear() {
        listOf(URL, TOKEN, DEVICE).forEach(secrets::remove)
    }

    private companion object {
        const val URL = "freebird.url"
        const val TOKEN = "freebird.token"
        const val DEVICE = "freebird.device"
    }
}

/** For tests. */
class MemoryConnectionStore(private var value: FbConnection? = null) : ConnectionStore {
    override fun load() = value
    override fun save(connection: FbConnection) { value = connection }
    override fun clear() { value = null }
}

/**
 * Turns what a person types into a base URL: "192.168.1.26:8787", "pc.tailnet.ts.net:8787" or a full http(s) URL.
 * Returns null when it can't be an address. A bare host gets http because FreeBird has no TLS on a LAN.
 */
fun normalizeAddress(input: String): String? {
    val text = input.trim().trimEnd('/')
    if (text.isEmpty() || text.any { it.isWhitespace() }) return null
    val withScheme = if (text.startsWith("http://") || text.startsWith("https://")) text else "http://$text"
    val authority = withScheme.substringAfter("://").substringBefore('/')
    if (authority.isEmpty() || authority.startsWith(':')) return null
    return "${withScheme.substringBefore("://")}://$authority"
}
