package com.aethersync.app.network

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/** Snapshot of the current Wi-Fi Direct group connection. */
data class P2pConnectionInfo(
    val isConnected: Boolean,
    val isGroupOwner: Boolean,
    val groupOwnerAddress: InetAddress?
)

/**
 * Wi-Fi Direct transport + TCP endpoints.
 *
 * Wraps [WifiP2pManager] with:
 *  - a broadcast receiver exposing peers / connection state as StateFlows
 *  - peer discovery, connect, group creation and teardown
 *  - a stoppable TCP server (host role) and a TCP dial helper (guest role)
 *  - a location-services pre-check: on every Android version discovery
 *    fails silently (error code 0) when location services are off
 *
 * All permission-gated calls are made from the UI layer after the matching
 * runtime permission has been granted; the suppressions below document that
 * contract.
 */
class LocalNetworkManager(context: Context) {

    private val appContext = context.applicationContext
    private val manager: WifiP2pManager =
        appContext.getSystemService(Context.WIFI_P2P_SERVICE) as WifiP2pManager
    private val channel: WifiP2pManager.Channel =
        manager.initialize(appContext, Looper.getMainLooper(), null)
            ?: error("Wi-Fi Direct is unavailable on this device")

    private val _peers = MutableStateFlow<List<WifiP2pDevice>>(emptyList())
    val peers: StateFlow<List<WifiP2pDevice>> = _peers.asStateFlow()

    private val _connection = MutableStateFlow(
        P2pConnectionInfo(isConnected = false, isGroupOwner = false, groupOwnerAddress = null)
    )
    val connection: StateFlow<P2pConnectionInfo> = _connection.asStateFlow()

    private val _p2pEnabled = MutableStateFlow(false)
    val p2pEnabled: StateFlow<Boolean> = _p2pEnabled.asStateFlow()

    private val _thisDevice = MutableStateFlow<WifiP2pDevice?>(null)
    val thisDevice: StateFlow<WifiP2pDevice?> = _thisDevice.asStateFlow()

    private var receiver: BroadcastReceiver? = null
    private val serverLock = Any()
    private var serverSocket: ServerSocket? = null
    @Volatile private var serverWanted = false

    // ------------------------------------------------------------ lifecycle

    /** Registers the P2P broadcast receiver. Call from a lifecycle owner. */
    @Synchronized
    fun register() {
        if (receiver != null) return
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
        }
        val r = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                when (intent.action) {
                    WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                        val state = intent.getIntExtra(
                            WifiP2pManager.EXTRA_WIFI_STATE,
                            WifiP2pManager.WIFI_P2P_STATE_DISABLED
                        )
                        _p2pEnabled.value = state == WifiP2pManager.WIFI_P2P_STATE_ENABLED
                    }
                    WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> refreshPeers()
                    WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> refreshConnection()
                    WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION -> {
                        _thisDevice.value = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            intent.getParcelableExtra(
                                WifiP2pManager.EXTRA_WIFI_P2P_DEVICE,
                                WifiP2pDevice::class.java
                            )
                        } else {
                            @Suppress("DEPRECATION")
                            intent.getParcelableExtra(WifiP2pManager.EXTRA_WIFI_P2P_DEVICE)
                        }
                    }
                }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // These are protected system broadcasts; NOT_EXPORTED is still the
            // correct, lint-clean registration on targetSdk 34+.
            appContext.registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            appContext.registerReceiver(r, filter)
        }
        receiver = r
    }

    @Synchronized
    fun unregister() {
        receiver?.let {
            try {
                appContext.unregisterReceiver(it)
            } catch (e: IllegalArgumentException) {
                // Already unregistered.
            }
        }
        receiver = null
        stopServer()
    }

    // ------------------------------------------------------------- discovery

    /**
     * True when location services are enabled system-wide. Wi-Fi Direct
     * discovery silently fails (onFailure reason=0, no peers ever delivered)
     * when the device-level location toggle is off, regardless of app
     * permissions — surface this to the user before they conclude the app
     * is broken.
     */
    fun isLocationEnabled(): Boolean {
        val lm = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return false
        return try {
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        } catch (e: Exception) {
            false
        }
    }

    /** True when a discovery attempt can plausibly succeed right now. */
    fun canDiscover(): Boolean = _p2pEnabled.value && isLocationEnabled()

    /**
     * Starts peer discovery. [onResult] now carries a human-readable
     * failure reason (null on success) so the UI can tell the user
     * exactly what to fix instead of showing a generic error.
     */
    @SuppressLint("MissingPermission") // enforced: UI requests NEARBY_WIFI_DEVICES/ACCESS_FINE_LOCATION first
    fun discoverPeers(onResult: (Boolean, String?) -> Unit) {
        if (!_p2pEnabled.value) {
            Log.w(TAG, "discoverPeers blocked: wifi p2p disabled")
            onResult(false, "Wi-Fi is off — turn on Wi-Fi to find devices.")
            return
        }
        if (!isLocationEnabled()) {
            Log.w(TAG, "discoverPeers blocked: location services off")
            onResult(
                false,
                "Location services are off — turn them on in Settings, then tap REFRESH."
            )
            return
        }
        manager.discoverPeers(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                refreshPeers()
                onResult(true, null)
            }

            override fun onFailure(reason: Int) {
                Log.w(TAG, "discoverPeers failed reason=$reason")
                onResult(false, p2pReasonText("Finding devices", reason))
            }
        })
    }

    fun stopDiscovery(onResult: ((Boolean) -> Unit)? = null) {
        manager.stopPeerDiscovery(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() { onResult?.invoke(true) }
            override fun onFailure(reason: Int) { onResult?.invoke(false) }
        })
    }

    @SuppressLint("MissingPermission") // enforced: UI requests NEARBY_WIFI_DEVICES/ACCESS_FINE_LOCATION first
    fun refreshPeers() {
        manager.requestPeers(channel) { peers ->
            _peers.value = peers?.deviceList?.toList() ?: emptyList()
        }
    }

    fun refreshConnection() {
        manager.requestConnectionInfo(channel) { info ->
            if (info != null && info.groupFormed) {
                _connection.value = P2pConnectionInfo(
                    isConnected = true,
                    isGroupOwner = info.isGroupOwner,
                    groupOwnerAddress = info.groupOwnerAddress
                )
            } else {
                _connection.value =
                    P2pConnectionInfo(false, isGroupOwner = false, groupOwnerAddress = null)
                _peers.value = emptyList()
            }
        }
    }

    // ------------------------------------------------------- group / connect

    @SuppressLint("MissingPermission") // enforced: UI requests NEARBY_WIFI_DEVICES/ACCESS_FINE_LOCATION first
    fun connectToPeer(device: WifiP2pDevice, onResult: (Boolean, String?) -> Unit) {
        if (!isLocationEnabled()) {
            Log.w(TAG, "connectToPeer blocked: location services off")
            onResult(false, "Location services are off — turn them on in Settings and retry.")
            return
        }
        if (!_p2pEnabled.value) {
            Log.w(TAG, "connectToPeer blocked: wifi p2p disabled")
            onResult(false, "Wi-Fi is off — turn on Wi-Fi and retry.")
            return
        }
        val config = WifiP2pConfig().apply { deviceAddress = device.deviceAddress }
        manager.connect(channel, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                onResult(true, null)
            }

            override fun onFailure(reason: Int) {
                Log.w(TAG, "connect failed reason=$reason")
                onResult(false, p2pReasonText("Connect", reason))
            }
        })
    }

    /** Host role: creates the group (this device becomes the group owner). */
    @SuppressLint("MissingPermission") // enforced: UI requests NEARBY_WIFI_DEVICES/ACCESS_FINE_LOCATION first
    fun createGroup(onResult: (Boolean, String?) -> Unit) {
        if (!isLocationEnabled()) {
            Log.w(TAG, "createGroup blocked: location services off")
            onResult(false, "Location services are off — turn them on in Settings and retry.")
            return
        }
        if (!_p2pEnabled.value) {
            Log.w(TAG, "createGroup blocked: wifi p2p disabled")
            onResult(false, "Wi-Fi is off — turn on Wi-Fi to host a session.")
            return
        }
        manager.createGroup(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                refreshConnection()
                onResult(true, null)
            }

            override fun onFailure(reason: Int) {
                Log.w(TAG, "createGroup failed reason=$reason")
                onResult(false, p2pReasonText("Starting the host network", reason))
            }
        })
    }

    /**
     * Synchronous snapshot of our own Wi-Fi Direct group (SSID + passphrase).
     * Blocking — call from a background thread. Returns null on timeout or
     * when no group exists yet.
     */
    @SuppressLint("MissingPermission") // caller holds the discovery permissions
    fun requestGroupInfo(): android.net.wifi.p2p.WifiP2pGroup? {
        var group: android.net.wifi.p2p.WifiP2pGroup? = null
        val latch = java.util.concurrent.CountDownLatch(1)
        try {
            manager.requestGroupInfo(channel) { g ->
                group = g
                latch.countDown()
            }
            if (!latch.await(2, java.util.concurrent.TimeUnit.SECONDS)) return null
        } catch (e: Exception) {
            return null
        }
        return group
    }

    fun removeGroup(onResult: ((Boolean) -> Unit)? = null) {
        manager.removeGroup(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() { onResult?.invoke(true) }
            override fun onFailure(reason: Int) { onResult?.invoke(false) }
        })
    }

    // ---------------------------------------------------------------- sockets

    /**
     * Starts a TCP server on [port] (bound to all interfaces). Each accepted
     * socket is handed to [onConnection] on the server thread.
     */
    fun startServer(port: Int, onConnection: (Socket) -> Unit, onError: (Exception) -> Unit) {
        stopServer()
        serverWanted = true
        Thread({
            try {
                val server = java.net.ServerSocket().apply {
                    reuseAddress = true
                    bind(java.net.InetSocketAddress(port))
                }
                // Publish the socket BEFORE the stop check so a concurrent
                // stopServer() can always close it (no orphaned accept loop).
                synchronized(serverLock) {
                    if (!serverWanted) {
                        try {
                            server.close()
                        } catch (ignored: IOException) {
                            // ignore
                        }
                        return@Thread
                    }
                    serverSocket = server
                }
                while (!server.isClosed && serverWanted) {
                    val client = try {
                        server.accept()
                    } catch (e: IOException) {
                        break // closed by stopServer() or real failure
                    }
                    client.tcpNoDelay = true
                    onConnection(client)
                }
            } catch (e: IOException) {
                val active = synchronized(serverLock) { serverSocket }
                if (serverWanted && active != null && !active.isClosed) {
                    Log.e(TAG, "server error: ${e.message}")
                    onError(e)
                }
            }
        }, "swipedrop-server").also { it.isDaemon = true }.start()
    }

    @Synchronized
    fun stopServer() {
        serverWanted = false
        val server = synchronized(serverLock) {
            val s = serverSocket
            serverSocket = null
            s
        }
        try {
            server?.close()
        } catch (e: IOException) {
            // ignore
        }
    }

    /**
     * Blocking dial with a real *connect* deadline — call from a background
     * thread. The old `Socket(address, port)` form had no connect timeout
     * (`soTimeout` only bounds later reads), so an unreachable host could
     * park the UI on "Connecting…" for minutes.
     */
    fun connectSocket(address: InetAddress, port: Int, timeoutMs: Int = 10_000): Socket {
        val socket = Socket()
        try {
            socket.connect(java.net.InetSocketAddress(address, port), timeoutMs)
            socket.soTimeout = timeoutMs
            socket.tcpNoDelay = true
            return socket
        } catch (e: Exception) {
            try {
                socket.close()
            } catch (ignored: Exception) {
                // ignore
            }
            throw e
        }
    }

    companion object {
        private const val TAG = "SwipeDrop_Network"

        /**
         * Maps WifiP2pManager failure codes to actionable text. [WifiP2pManager.BUSY]
         * and [WifiP2pManager.ERROR] are the documented public codes; anything
         * else is surfaced verbatim so no failure stays invisible.
         */
        fun p2pReasonText(action: String, reason: Int): String = when (reason) {
            WifiP2pManager.BUSY ->
                "$action failed: Wi-Fi Direct is busy — wait a few seconds and try again."

            WifiP2pManager.ERROR ->
                "$action failed: Wi-Fi Direct error — toggle Wi-Fi off and on, then retry."

            else ->
                "$action failed (Wi-Fi Direct error $reason) — toggle Wi-Fi off and on, then retry."
        }
    }
}
