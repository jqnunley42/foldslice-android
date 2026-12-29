package com.foldslice.app.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Looper
import android.util.Log
import com.foldslice.bambulan.socket.SocketFactoryProvider
import java.io.Closeable
import java.io.IOException
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory

/**
 * Pure capability check ensuring a [NetworkCapabilities] snapshot represents a usable, non-roaming
 * Wi-Fi transport without requiring `NET_CAPABILITY_INTERNET` (local IoT printer LANs frequently
 * lack internet routing).
 */
internal fun isUsableWifiTransport(hasWifiTransport: Boolean, isNotRoaming: Boolean): Boolean = hasWifiTransport && isNotRoaming

/**
 * Binds `:bambu-lan` TCP/TLS sockets directly to an active Wi-Fi [Network] via
 * [ConnectivityManager] so LAN printer connections succeed even when cellular data is the default
 * internet route or when the printer's Wi-Fi network has no internet access.
 *
 * Falls back gracefully to [SocketFactory.getDefault] if Wi-Fi is unavailable, roaming, or if a
 * [SecurityException] / system callback restriction occurs.
 */
class WifiNetworkSocketBinder(context: Context, private val logger: (String) -> Unit = { message -> Log.w(LOG_TAG, message) }) :
    SocketFactoryProvider,
    Closeable {
    private val connectivityManager: ConnectivityManager? =
        context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private val trackedWifiNetwork = AtomicReference<Network?>(null)
    private val monitorLock = Any()
    private var monitorCallback: ConnectivityManager.NetworkCallback? = null

    /**
     * Optionally registers a persistent Wi-Fi network callback so [isWifiConnected] stays
     * instantaneous on the main thread even when cellular is the active default network.
     * Call [close] when the owning lifecycle ends.
     */
    fun startMonitoring() {
        val cm = connectivityManager ?: return
        synchronized(monitorLock) {
            if (monitorCallback != null) {
                return
            }
            val callback =
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        val caps = safeGetNetworkCapabilities(cm, network)
                        if (caps != null && isUsableWifiCapabilities(caps)) {
                            trackedWifiNetwork.set(network)
                        }
                    }

                    override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                        if (isUsableWifiCapabilities(networkCapabilities)) {
                            trackedWifiNetwork.set(network)
                        } else {
                            trackedWifiNetwork.compareAndSet(network, null)
                        }
                    }

                    override fun onLost(network: Network) {
                        trackedWifiNetwork.compareAndSet(network, null)
                    }
                }
            try {
                cm.registerNetworkCallback(buildWifiLanRequest(), callback)
                monitorCallback = callback
            } catch (error: SecurityException) {
                logger("Wi-Fi monitoring denied (${error.javaClass.simpleName}); using fallback lookup.")
            } catch (error: RuntimeException) {
                logger("Wi-Fi monitoring registration failed (${error.javaClass.simpleName}); using fallback lookup.")
            }
        }
    }

    /**
     * Returns `true` if a non-roaming Wi-Fi network (with or without internet capability) is active.
     */
    fun isWifiConnected(): Boolean = findActiveWifiNetwork() != null

    /**
     * Creates an unconnected [Socket] bound to the active Wi-Fi [Network] when available, or falls
     * back cleanly to [SocketFactory.getDefault].
     */
    override fun createSocket(): Socket {
        val wifiNetwork = findActiveWifiNetwork()
        if (wifiNetwork != null) {
            try {
                return wifiNetwork.socketFactory.createSocket()
            } catch (error: IOException) {
                logger("Wi-Fi socket creation failed (${error.javaClass.simpleName}); falling back to default socket factory.")
            } catch (error: SecurityException) {
                logger("Wi-Fi socket creation denied (${error.javaClass.simpleName}); falling back to default socket factory.")
            }
        } else {
            logger("No usable non-roaming Wi-Fi network available; falling back to default socket factory.")
        }
        return SocketFactory.getDefault().createSocket()
    }

    /**
     * Releases any callback registered via [startMonitoring]. Safe to call multiple times.
     */
    override fun close() {
        val cm = connectivityManager
        synchronized(monitorLock) {
            val callback = monitorCallback ?: return
            monitorCallback = null
            trackedWifiNetwork.set(null)
            if (cm != null) {
                try {
                    cm.unregisterNetworkCallback(callback)
                } catch (error: IllegalArgumentException) {
                    logger("Wi-Fi callback was already unregistered (${error.javaClass.simpleName}).")
                }
            }
        }
    }

    private fun findActiveWifiNetwork(): Network? {
        val cm = connectivityManager ?: return null

        val activeNetwork = safeGetActiveNetwork(cm)
        if (activeNetwork != null) {
            val activeCaps = safeGetNetworkCapabilities(cm, activeNetwork)
            if (activeCaps != null && isUsableWifiCapabilities(activeCaps)) {
                return activeNetwork
            }
        }

        val cachedNetwork = trackedWifiNetwork.get()
        if (cachedNetwork != null) {
            val cachedCaps = safeGetNetworkCapabilities(cm, cachedNetwork)
            if (cachedCaps != null && isUsableWifiCapabilities(cachedCaps)) {
                return cachedNetwork
            }
            trackedWifiNetwork.compareAndSet(cachedNetwork, null)
        }

        return if (Looper.myLooper() != Looper.getMainLooper()) {
            probeNonDefaultWifiNetwork(cm)
        } else {
            null
        }
    }

    private fun probeNonDefaultWifiNetwork(cm: ConnectivityManager): Network? {
        val foundNetwork = AtomicReference<Network?>(null)
        val latch = CountDownLatch(1)
        val callback =
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val caps = safeGetNetworkCapabilities(cm, network)
                    if (caps != null && isUsableWifiCapabilities(caps) && foundNetwork.compareAndSet(null, network)) {
                        latch.countDown()
                    }
                }

                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    if (isUsableWifiCapabilities(networkCapabilities) && foundNetwork.compareAndSet(null, network)) {
                        latch.countDown()
                    }
                }
            }

        return try {
            cm.registerNetworkCallback(buildWifiLanRequest(), callback)
            latch.await(WIFI_PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            foundNetwork.get()
        } catch (error: SecurityException) {
            logger("Wi-Fi network probe denied (${error.javaClass.simpleName}); falling back to default.")
            null
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            logger("Wi-Fi network probe interrupted (${error.javaClass.simpleName}).")
            null
        } catch (error: RuntimeException) {
            logger("Wi-Fi network probe failed (${error.javaClass.simpleName}); falling back to default.")
            null
        } finally {
            try {
                cm.unregisterNetworkCallback(callback)
            } catch (error: IllegalArgumentException) {
                logger("Transient Wi-Fi callback unregister skipped (${error.javaClass.simpleName}).")
            }
        }
    }

    private fun safeGetActiveNetwork(cm: ConnectivityManager): Network? = try {
        cm.activeNetwork
    } catch (error: SecurityException) {
        logger("Reading active network denied (${error.javaClass.simpleName}).")
        null
    }

    private fun safeGetNetworkCapabilities(cm: ConnectivityManager, network: Network): NetworkCapabilities? = try {
        cm.getNetworkCapabilities(network)
    } catch (error: SecurityException) {
        logger("Reading network capabilities denied (${error.javaClass.simpleName}).")
        null
    }

    private fun isUsableWifiCapabilities(capabilities: NetworkCapabilities): Boolean = isUsableWifiTransport(
        hasWifiTransport = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
        isNotRoaming = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING),
    )

    private fun buildWifiLanRequest(): NetworkRequest = NetworkRequest
        .Builder()
        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        .build()

    companion object {
        private const val LOG_TAG: String = "WifiNetworkSocketBinder"
        private const val WIFI_PROBE_TIMEOUT_MS: Long = 250L
    }
}
