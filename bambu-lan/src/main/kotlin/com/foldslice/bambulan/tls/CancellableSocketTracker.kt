package com.foldslice.bambulan.tls

import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Job
import java.io.Closeable
import java.net.Socket
import kotlin.coroutines.CoroutineContext

/**
 * Tracks active sockets for a single suspend operation so coroutine cancellation closes them
 * immediately instead of waiting for blocking I/O timeouts to expire.
 */
internal class CancellableSocketTracker : Closeable {
    private val lock = Any()
    private val sockets = ArrayList<Socket>(2)

    @Volatile
    private var cancelled = false

    fun attachTo(context: CoroutineContext): DisposableHandle? =
        context[Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                cancelAndCloseAll()
            }
        }

    fun track(socket: Socket) {
        val shouldCloseImmediately =
            synchronized(lock) {
                if (cancelled) {
                    true
                } else {
                    sockets.add(socket)
                    false
                }
            }
        if (shouldCloseImmediately) {
            TofuTlsSocketConnector.closeQuietly(socket)
        }
    }

    fun cancelAndCloseAll() {
        val snapshot =
            synchronized(lock) {
                cancelled = true
                val copy = sockets.toList()
                sockets.clear()
                copy
            }
        for (socket in snapshot.asReversed()) {
            TofuTlsSocketConnector.closeQuietly(socket)
        }
    }

    override fun close() {
        val snapshot =
            synchronized(lock) {
                val copy = sockets.toList()
                sockets.clear()
                copy
            }
        for (socket in snapshot.asReversed()) {
            TofuTlsSocketConnector.closeQuietly(socket)
        }
    }
}
