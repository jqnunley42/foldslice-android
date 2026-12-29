package com.foldslice.bambulan.socket

import java.net.Socket
import javax.net.SocketFactory

/**
 * Provides unconnected [Socket] instances for LAN transport connections.
 *
 * On Android, callers bind sockets to the active Wi-Fi `Network.socketFactory` so LAN traffic
 * routes directly to the printer even while cellular data remains active for cloud connectivity.
 */
fun interface SocketFactoryProvider {
    fun createSocket(): Socket

    companion object {
        val DEFAULT: SocketFactoryProvider =
            SocketFactoryProvider {
                SocketFactory.getDefault().createSocket()
            }

        fun fromSocketFactory(socketFactory: SocketFactory): SocketFactoryProvider = SocketFactoryProvider { socketFactory.createSocket() }
    }
}
