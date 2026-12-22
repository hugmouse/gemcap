package mysh.dev.gemcap.network

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.net.Socket

/**
 * Own a blocking TCP socket for one request. A normal job completion handler only
 * runs after blocked I/O returns. Register a cancellation listener before starting
 * I/O so cancelling the request closes the socket even during connect or TLS read.
 */
internal suspend fun <T> withCancellableSocket(block: suspend (Socket) -> T): T = coroutineScope {
    val socket = Socket()
    fun closeSocket() {
        runCatching { socket.close() }
    }

    val listener = launch(start = CoroutineStart.UNDISPATCHED) {
        suspendCancellableCoroutine<Unit> { continuation ->
            continuation.invokeOnCancellation { closeSocket() }
        }
    }

    try {
        ensureActive()
        block(socket)
    } catch (error: Exception) {
        // Closing a blocked socket often throws IOException. When cancelled,
        // report coroutine cancellation instead of failing its parent.
        ensureActive()
        throw error
    } finally {
        closeSocket()
        listener.cancel()
    }
}
