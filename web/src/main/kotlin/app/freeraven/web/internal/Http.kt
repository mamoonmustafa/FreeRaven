package app.freeraven.web.internal

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Generic, identical for every user, so requests carry nothing personal. */
internal const val USER_AGENT = "FreeRaven/0.2 (Android)"

/** Shared client with a whole-call deadline; shares the connection pool of the injected client. */
internal fun OkHttpClient.withCallTimeout(seconds: Long): OkHttpClient =
    newBuilder().callTimeout(seconds, TimeUnit.SECONDS).build()

/**
 * Runs the call without blocking a thread and cancels it when the coroutine is
 * cancelled. The caller owns (and must close) the returned response.
 */
internal suspend fun OkHttpClient.await(request: Request): Response {
    val call = newCall(request)
    return suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) cont.resume(response) { _, _, _ -> response.close() } else response.close()
            }
        })
    }
}

/** Reads at most [limit] bytes of the body. Returns the bytes and whether more was available. */
internal fun Response.readBodyCapped(limit: Long): Pair<ByteArray, Boolean> {
    val source = body?.source() ?: return ByteArray(0) to false
    val buffer = okio.Buffer()
    while (buffer.size < limit) {
        val read = source.read(buffer, minOf(8192L, limit - buffer.size))
        if (read == -1L) return buffer.readByteArray() to false
    }
    val more = !source.exhausted()
    return buffer.readByteArray() to more
}
