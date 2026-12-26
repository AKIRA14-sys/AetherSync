package com.aethersync.app.session

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.net.wifi.WifiNetworkSuggestion
import android.net.wifi.p2p.WifiP2pDevice
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import com.aethersync.app.chat.ChatManager
import com.aethersync.app.model.PeerInfo
import com.aethersync.app.model.SessionPhase
import com.aethersync.app.model.SessionRole
import com.aethersync.app.model.SessionUiState
import com.aethersync.app.model.TransferSession
import com.aethersync.app.network.HotspotManager
import com.aethersync.app.network.LocalNetworkManager
import com.aethersync.app.protocol.ControlMessage
import com.aethersync.app.protocol.FailureThrottle
import com.aethersync.app.protocol.HandshakeRole
import com.aethersync.app.protocol.Pairing
import com.aethersync.app.protocol.PeerLink
import com.aethersync.app.protocol.Protocol
import com.aethersync.app.service.TransferForegroundService
import com.aethersync.app.transfer.AndroidIncomingSink
import com.aethersync.app.transfer.ContentUriSource
import com.aethersync.app.transfer.OutgoingRequest
import com.aethersync.app.transfer.TransferCoordinator
import android.net.Uri
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/**
 * Process-wide owner of the SwipeDrop session: identity, Wi-Fi Direct
 * discovery, pairing (QR / manual code), mutual approval, the live
 * [PeerLink] and — from Stage 3 — the transfer queue.
 *
 * All callbacks from network/protocol layers are marshalled into this
 * object; the UI only ever reads [state].
 */
object SessionManager : PeerLink.Listener {

    private const val PREFS = "swipedrop"
    private const val KEY_DEVICE_NAME = "device_name"
    const val SESSION_TTL_MILLIS = 30 * 60_000L
    const val DISCOVERY_INTERVAL_MS = 12_000L
    const val CONNECT_TIMEOUT_MS = 25_000L
    /** Wi-Fi Direct group owners always sit on this address. */
    const val GO_FALLBACK_ADDRESS = "192.168.49.1"
    /** Grace period for the silent suggestion to associate by itself. */
    const val SUGGESTION_WAIT_MS = 6_000L
    /** System "Connect to network" dialog timeout (specifier path). */
    const val SPECIFIER_TIMEOUT_MS = 15_000
    /** DHCP settle time after the specifier path reports connected. */
    const val POST_SPECIFIER_WAIT_MS = 6_000L
    /** Per-candidate TCP connect timeout while reaching the host. */
    const val DIAL_TIMEOUT_MS = 6_000
    /** Extra settle time after association before the first dial attempt. */
    const val POST_ASSOC_SETTLE_MS = 1_500L
    /**
     * How long to poll for a local address on the classic P2P path.
     * Secondary only — a miss here must not abort the join when the
     * group owner address is already known (see watchForConnection).
     */
    const val P2P_DHCP_TIMEOUT_MS = 15_000L
    /** Dial every candidate this many times before giving up. */
    const val DIAL_ROUNDS = 2
    /** Pause between dial rounds (lets late DHCP/ARP finish). */
    const val DIAL_RETRY_PAUSE_MS = 2_000L

    private const val TAG = "SwipeDrop_Session"

    private lateinit var appContext: Context

    private val _state = MutableStateFlow(SessionUiState())
    val state: StateFlow<SessionUiState> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var network: LocalNetworkManager
    private var hotspot: HotspotManager? = null
    /** Which temporary network the host is currently using. */
    @Volatile private var hostingViaHotspot: Boolean = false
    /** Invalidates late hotspot/P2P callbacks when hosting is stopped. */
    private val hostAttempt = AtomicLong(0L)

    // ---- pairing / link bookkeeping (only touched from [scope] or UI calls)
    @Volatile private var currentCode: String? = null
    @Volatile private var codeExpiresAt: Long = 0L
    @Volatile private var joinToken: String? = null
    private val handshakeThrottle = FailureThrottle()
    private val activeLink = AtomicReference<PeerLink?>(null)
    private var peerDevices: Map<String, WifiP2pDevice> = emptyMap()
    private var discoveryJob: Job? = null
    private var connectWatchJob: Job? = null
    private var expiryJob: Job? = null
    @Volatile private var coordinator: TransferCoordinator? = null
    /** True while the local user is the one ending/declining (no error toast). */
    @Volatile private var userInitiatedEnd = false
    /** One-shot guard so a location/wi-fi warning doesn't spam the snackbar. */
    @Volatile private var discoverWarned = false
    /** Network we joined silently (guest, QR path) — removed on teardown. */
    @Volatile private var joinedSsid: String? = null
    @Volatile private var joinedNetworkId: Int? = null
    @Volatile private var joinedSuggestion: WifiNetworkSuggestion? = null

    private val wifiManager: WifiManager
        get() = context.getSystemService(Context.WIFI_SERVICE) as WifiManager

    /** Wi-Fi must be on — both roles ride the Wi-Fi radio. */
    @Suppress("DEPRECATION") // isWifiEnabled/setWifiEnabled still report truth
    private fun ensureWifiOn(): Boolean {
        val wm = wifiManager
        if (wm.isWifiEnabled) return true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            // Apps may still flip Wi-Fi on up to Android 9.
            wm.setWifiEnabled(true)
            if (wm.isWifiEnabled) return true
        }
        setError("Turn on Wi-Fi first — SwipeDrop connects the two phones over Wi-Fi.")
        return false
    }

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        network = LocalNetworkManager(appContext)
        network.register()
        hotspot = HotspotManager(appContext)

        val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_DEVICE_NAME, null)
        val fallback = Settings.Global.getString(appContext.contentResolver, Settings.Global.DEVICE_NAME)
        _state.update { it.copy(deviceName = saved ?: fallback ?: "Android device") }

        scope.launch {
            network.peers.collect { devices ->
                val selfAddress = network.thisDevice.value?.deviceAddress
                val visible = devices.filter { it.deviceAddress != selfAddress }
                peerDevices = visible.associateBy { it.deviceAddress }
                _state.update { s ->
                    s.copy(peers = visible.map { d -> d.toPeerInfo() })
                }
            }
        }
    }

    private val context: Context
        get() = if (::appContext.isInitialized) appContext
        else error("SessionManager.init(context) must be called before use")

    // ---------------------------------------------------------------- identity

    fun setDeviceName(name: String) {
        val trimmed = name.trim().take(40).ifBlank { "Android device" }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_DEVICE_NAME, trimmed).apply()
        _state.update { it.copy(deviceName = trimmed) }
    }

    // ------------------------------------------------------------------- phase

    private fun setPhase(phase: SessionPhase, role: SessionRole? = null) {
        _state.update { it.copy(phase = phase, role = role ?: it.role) }
    }

    private fun isCurrentHostAttempt(attempt: Long): Boolean =
        hostAttempt.get() == attempt && _state.value.role == SessionRole.HOST

    private fun isHostingAttempt(attempt: Long): Boolean =
        isCurrentHostAttempt(attempt) && _state.value.phase == SessionPhase.HOSTING

    fun setError(message: String) {
        _state.update { it.copy(error = message) }
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    // ------------------------------------------------------------------ hosting

    /**
     * Host role: issue a short-lived one-time code and start the TCP server.
     * A local-only hotspot is primary so the existing QR can carry its SSID
     * and passphrase. Wi-Fi Direct remains the automatic fallback.
     * Runtime permissions must already be granted by the caller.
     */
    fun startHost() {
        if (activeLink.get() != null) {
            setError("A session is already active.")
            return
        }
        if (!ensureWifiOn()) return
        val attempt = hostAttempt.incrementAndGet()
        hotspot?.close()
        hostingViaHotspot = false
        joinToken = null
        issuePairingCode()
        stopDiscoveryLoop()
        _state.update {
            it.copy(
                groupSsid = null,
                groupPassphrase = null,
                groupCredsFailed = false,
                error = null,
                joinStep = "Starting local hotspot…"
            )
        }
        setPhase(SessionPhase.HOSTING, SessionRole.HOST)
        network.startServer(
            port = Protocol.DEFAULT_PORT,
            onConnection = { socket -> handleIncomingSocket(socket) },
            onError = { e ->
                if (isCurrentHostAttempt(attempt) &&
                    _state.value.phase == SessionPhase.HOSTING
                ) {
                    val message = "Pairing server error: ${e.message}"
                    Log.e(TAG, message)
                    teardownToIdle()
                    setError(message)
                }
            }
        )

        val hs = hotspot ?: run {
            // This should not happen after init, but keep a working fallback.
            startHostViaWifiDirect(attempt)
            return
        }
        hs.start { creds ->
            scope.launch {
                if (!isCurrentHostAttempt(attempt)) return@launch
                if (creds != null) {
                    hostingViaHotspot = true
                    _state.update { s ->
                        s.copy(
                            groupSsid = creds.ssid,
                            groupPassphrase = creds.passphrase,
                            groupCredsFailed = false,
                            error = null
                        )
                    }
                    Log.i(TAG, "Hosting via local-only hotspot ssid=${creds.ssid}")
                    // Do not run P2P discovery on the SoftAP radio. If the
                    // hotspot cannot supply credentials, the fallback below
                    // starts discovery for code-only/classic joining.
                } else {
                    Log.w(TAG, "Hotspot failed — falling back to Wi-Fi Direct")
                    if (isHostingAttempt(attempt)) startHostViaWifiDirect(attempt)
                }
            }
        }
    }

    /** Existing Wi-Fi Direct host path, used when the hotspot is unavailable. */
    private fun startHostViaWifiDirect(attempt: Long) {
        if (!isHostingAttempt(attempt)) return
        hostingViaHotspot = false
        _state.update {
            it.copy(
                groupSsid = null,
                groupPassphrase = null,
                groupCredsFailed = false,
                error = null
            )
        }
        network.createGroup { ok, why ->
            if (isCurrentHostAttempt(attempt)) {
                createGroupHandlingStale(ok, why, retriesLeft = 1, attempt = attempt)
            }
        }
        startDiscoveryLoop()
    }

    /**
     * A leftover group from an earlier session can make createGroup fail
     * with BUSY — remove it once and retry before giving up.
     */
    private fun createGroupHandlingStale(
        ok: Boolean,
        why: String?,
        retriesLeft: Int,
        attempt: Long
    ) {
        if (!isCurrentHostAttempt(attempt)) return
        if (ok) {
            publishGroupCredentials(attempt)
            return
        }
        if (retriesLeft > 0) {
            network.removeGroup {
                if (!isCurrentHostAttempt(attempt)) return@removeGroup
                network.createGroup { ok2, why2 ->
                    if (isCurrentHostAttempt(attempt)) {
                        createGroupHandlingStale(ok2, why2, retriesLeft - 1, attempt)
                    }
                }
            }
            return
        }
        Log.w(TAG, "createGroup failed permanently: $why")
        if (!isHostingAttempt(attempt)) return
        val message = why ?: "Could not start a Wi-Fi Direct group. Toggle Wi-Fi and try again."
        teardownToIdle()
        // teardown resets the UI state; restore the actionable error.
        setError(message)
    }

    /**
     * Reads our group's SSID + passphrase so the pairing QR can let the
     * other phone join the temporary network automatically (no system
     * invitation, no password typed). If the OEM won't hand them over the
     * QR stays code-only and the guest falls back to the classic
     * Wi-Fi Direct invitation flow.
     */
    private fun publishGroupCredentials(attempt: Long) {
        scope.launch {
            repeat(10) {
                if (!isCurrentHostAttempt(attempt)) return@launch
                val group = network.requestGroupInfo()
                if (!isCurrentHostAttempt(attempt)) return@launch
                val ssid = group?.networkName
                val psk = group?.passphrase
                if (!ssid.isNullOrEmpty() && !psk.isNullOrEmpty()) {
                    _state.update { s ->
                        s.copy(groupSsid = ssid, groupPassphrase = psk, groupCredsFailed = false)
                    }
                    return@launch
                }
                delay(400)
            }
            // OEM would not hand over the credentials: tell the host screen
            // so it can stop waiting and warn that auto-join is unavailable.
            if (isCurrentHostAttempt(attempt)) {
                _state.update { it.copy(groupCredsFailed = true) }
            }
        }
    }

    /** Replaces the current code with a fresh one (hosting only). */
    fun regeneratePairingCode() {
        if (_state.value.phase != SessionPhase.HOSTING) return
        issuePairingCode()
    }

    private fun issuePairingCode() {
        val code = Pairing.generateCode()
        currentCode = code
        codeExpiresAt = System.currentTimeMillis() + Pairing.TTL_MILLIS
        _state.update { it.copy(pairingCode = code, pairingExpiresAt = codeExpiresAt) }
    }

    fun stopHosting() {
        if (_state.value.phase != SessionPhase.HOSTING) return
        // teardownToIdle invalidates callbacks and closes the hotspot
        // reservation as well as the TCP/P2P endpoints.
        teardownToIdle()
    }

    // ------------------------------------------------------------------ joining

    /**
     * Guest role: remember the pairing code (from QR or manual entry) and
     * start discovering nearby devices.
     */
    fun beginJoin(code: String, ssid: String? = null, psk: String? = null) {
        if (!Pairing.isWellFormed(code)) {
            setError("Pairing codes are 6 digits.")
            return
        }
        if (activeLink.get() != null) {
            setError("A session is already active.")
            return
        }
        if (!ensureWifiOn()) return
        joinToken = code
        currentCode = null
        discoverWarned = false
        _state.update {
            it.copy(
                pairingCode = null,
                pairingExpiresAt = 0L,
                peerName = null,
                groupSsid = null,
                groupPassphrase = null
            )
        }
        if (!ssid.isNullOrEmpty() && !psk.isNullOrEmpty()) {
            // Xender-style: the QR carried the host network's credentials.
            // Join it directly — no discovery list, no system invitation.
            stopDiscoveryLoop()
            setPhase(SessionPhase.CONNECTING, SessionRole.GUEST)
            _state.update { it.copy(joinStep = "Preparing to join the host's network…") }
            scope.launch { joinHostNetwork(ssid, psk) }
            return
        }
        setPhase(SessionPhase.DISCOVERING, SessionRole.GUEST)
        startDiscoveryLoop()
    }

    /**
     * Silent join of the host's temporary network (QR path):
     * hand the credentials to the OS → it associates by itself → dial the
     * group owner → normal pairing handshake on top.
     */
    private suspend fun joinHostNetwork(ssid: String, psk: String) {
        // Step 1: hand the credentials to Android (silent suggestion on
        // Android 10+, forced connect on 8–9).
        setJoinStep("Offering ${ssid} to Android…")
        val offered = addWifiNetwork(ssid, psk)
        var boundNetwork: Network? = null

        // Step 2: give the silent path a short window to associate.
        var associated = offered && awaitWifiConnection(ssid, SUGGESTION_WAIT_MS)

        // Step 3: force it — a system "Connect to <network>" prompt (the
        // password is pre-filled from the QR; the user only taps Connect).
        // This is the fallback when the silent suggestion is ignored
        // (common while another Wi-Fi with internet stays preferred) or
        // when the user has not approved suggestions for this app.
        if (!associated && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            setJoinStep("Approve the \"Connect\" prompt to join ${ssid}…")
            boundNetwork = joinViaSpecifier(ssid, psk, SPECIFIER_TIMEOUT_MS)
            if (boundNetwork != null) {
                associated = awaitWifiConnection(ssid, POST_SPECIFIER_WAIT_MS, boundNetwork)
            }
        }

        if (!associated) {
            failJoin(
                "Couldn't auto-join the host's temporary network " +
                    "(Wi-Fi on: ${isWifiOn()}, location on: ${isLocationOn()}). " +
                    "Pick the host in the list below to connect by invitation, " +
                    "or scan the QR again."
            )
            return
        }

        // Step 4: let DHCP/ARP settle, then reach the host over the joined
        // network. Dialing the instant we associate is a classic cause of
        // "connection timed out" on real hardware.
        setJoinStep("Network joined — letting it settle, then reaching the host…")
        delay(POST_ASSOC_SETTLE_MS)
        val socket = dialHost(boundNetwork, preferred = null) { attempt ->
            setJoinStep(attempt)
        } ?: run {
            failJoin(
                "Joined the network but couldn't reach the host. " +
                    "Pick the host in the list below to retry by invitation, " +
                    "or make sure it is still hosting and scan again."
            )
            return
        }
        setJoinStep("Securing the channel (about 1 second)…")
        startLinkAsGuest(socket)
    }

    private fun setJoinStep(text: String) {
        _state.update { it.copy(joinStep = text) }
    }

    /**
     * Tries every plausible address of the host and returns the first
     * socket that accepts a TCP connection. Runs [DIAL_ROUNDS] passes with
     * a pause between them — the first pass often races late DHCP/ARP on
     * real hardware. [onAttempt] reports each try for the UI.
     */
    private suspend fun dialHost(
        boundNetwork: Network?,
        preferred: java.net.InetAddress?,
        onAttempt: (String) -> Unit
    ): Socket? {
        val candidates = LinkedHashMap<String, java.net.InetAddress>()
        fun add(address: java.net.InetAddress?) {
            if (address != null) candidates[address.hostAddress ?: return] = address
        }
        add(preferred)
        add(gatewayAddress(boundNetwork))
        // SoftAP and Wi-Fi Direct use different conventional gateways. Try
        // both before unrelated gateways so a home router cannot win the
        // first attempt merely by being the active network.
        add(
            runCatching {
                java.net.InetAddress.getByName(HotspotManager.HOTSPOT_GO_FALLBACK)
            }.getOrNull()
        )
        add(runCatching { java.net.InetAddress.getByName(GO_FALLBACK_ADDRESS) }.getOrNull())
        if (boundNetwork == null) {
            // Unbound (classic path): any known gateway may be the host.
            allGateways().forEach { add(it) }
        }
        Log.i(TAG, "dial candidates: ${candidates.keys.joinToString()}")
        if (candidates.isEmpty()) return null

        repeat(DIAL_ROUNDS) { round ->
            for (address in candidates.values) {
                onAttempt(
                    "Reaching the host at ${address.hostAddress}… " +
                        "(try ${round + 1}/$DIAL_ROUNDS)"
                )
                val socket = try {
                    if (boundNetwork != null) {
                        val s = boundNetwork.socketFactory.createSocket()
                        try {
                            s.connect(
                                java.net.InetSocketAddress(address, Protocol.DEFAULT_PORT),
                                DIAL_TIMEOUT_MS
                            )
                            s.tcpNoDelay = true
                            s.soTimeout = DIAL_TIMEOUT_MS
                            s
                        } catch (e: Exception) {
                            try {
                                s.close()
                            } catch (ignored: Exception) {
                                // ignore
                            }
                            throw e
                        }
                    } else {
                        network.connectSocket(address, Protocol.DEFAULT_PORT, DIAL_TIMEOUT_MS)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "dial ${address.hostAddress} failed: ${e.message}")
                    null
                }
                if (socket != null) return socket
            }
            if (round < DIAL_ROUNDS - 1) delay(DIAL_RETRY_PAUSE_MS)
        }
        return null
    }

    /** Default-route gateways of every network currently known. */
    private fun allGateways(): List<java.net.InetAddress> {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.allNetworks.mapNotNull { n ->
                cm.getLinkProperties(n)
                    ?.routes
                    ?.firstOrNull { it.isDefaultRoute }
                    ?.gateway
            }.distinct()
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * Waits until this device holds a usable local IPv4 (classic P2P
     * path). Wi-Fi Direct on many OEMs (Samsung especially) never fills
     * the legacy WifiManager.connectionInfo for the p2p interface — the
     * address lands on p2p0/p2p-wlan0-0 instead — so the real signal is
     * the interfaces themselves. Callers use this as a settle hint ONLY:
     * a false result must not abort while the group owner address is
     * already known.
     */
    @Suppress("DEPRECATION") // connectionInfo kept as a fast path only
    private suspend fun awaitLocalIp(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            // Fast path: legacy WifiInfo (sometimes filled).
            try {
                if (wifiManager.connectionInfo?.ipAddress != 0) return true
            } catch (e: Exception) {
                // keep polling until the deadline
            }
            // Real interfaces — Wi-Fi Direct usually lands here.
            try {
                val ifaces = java.net.NetworkInterface.getNetworkInterfaces()
                if (ifaces != null) {
                    while (ifaces.hasMoreElements()) {
                        val nif = ifaces.nextElement()
                        if (!nif.isUp || nif.isLoopback) continue
                        val name = (nif.name ?: "").lowercase()
                        // p2p0, p2p-wlan0-0, wlan0, etc.
                        if (!name.contains("p2p") && !name.contains("wlan") &&
                            !name.contains("wifi")
                        ) {
                            continue
                        }
                        val addrs = nif.inetAddresses
                        while (addrs.hasMoreElements()) {
                            val a = addrs.nextElement()
                            if (a is java.net.Inet4Address && !a.isLoopbackAddress) {
                                val host = a.hostAddress ?: continue
                                if (host.startsWith("192.168.") ||
                                    host.startsWith("10.") ||
                                    (host.startsWith("172.") && isPrivate172(host))
                                ) {
                                    Log.i(TAG, "awaitLocalIp: found $host on ${nif.name}")
                                    return true
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "awaitLocalIp interface scan: ${e.message}")
            }
            delay(300)
        }
        return false
    }

    /** True for addresses in 172.16.0.0 – 172.31.255.255. */
    private fun isPrivate172(host: String): Boolean {
        val parts = host.split(".")
        if (parts.size < 2) return false
        val second = parts[1].toIntOrNull() ?: return false
        return second in 16..31
    }

    /** Best-effort dump of local IPv4s for real-device debugging. */
    private fun logLocalAddresses() {
        try {
            val ifaces = java.net.NetworkInterface.getNetworkInterfaces() ?: return
            while (ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val addrs = nif.inetAddresses
                val ipv4 = mutableListOf<String>()
                while (addrs.hasMoreElements()) {
                    val a = addrs.nextElement()
                    if (a is java.net.Inet4Address && !a.isLoopbackAddress) {
                        a.hostAddress?.let { ipv4.add(it) }
                    }
                }
                if (ipv4.isNotEmpty()) {
                    Log.i(TAG, "local ${nif.name}: ${ipv4.joinToString()}")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "logLocalAddresses: ${e.message}")
        }
    }

    /**
     * Forces a connection to the exact network via WifiNetworkSpecifier:
     * Android shows its own "Connect to network" dialog with the password
     * pre-filled (never displayed) and, on accept, associates immediately.
     * Returns the bound [Network] or null when declined / timed out.
     */
    private suspend fun joinViaSpecifier(
        ssid: String,
        psk: String,
        timeoutMs: Int
    ): Network? {
        // The specifier API is Android 10+; guard here (not only at the
        // call site) so lint can see it under minSdk 26.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val specifier = try {
            WifiNetworkSpecifier.Builder()
                .setSsid(ssid)
                .setWpa2Passphrase(psk)
                .build()
        } catch (e: Exception) {
            return null
        }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
            .setNetworkSpecifier(specifier)
            .build()
        val mainHandler = Handler(Looper.getMainLooper())
        return suspendCancellableCoroutine { cont ->
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    runCatching { cm.unregisterNetworkCallback(this) }
                    if (cont.isActive) cont.resume(network)
                }

                override fun onUnavailable() {
                    runCatching { cm.unregisterNetworkCallback(this) }
                    if (cont.isActive) cont.resume(null)
                }
            }
            // Register from the main looper — callbacks are delivered on the
            // registering thread's looper, and our scope runs on IO threads.
            mainHandler.post {
                try {
                    cm.requestNetwork(request, callback, timeoutMs)
                } catch (e: Exception) {
                    if (cont.isActive) cont.resume(null)
                }
            }
            cont.invokeOnCancellation {
                mainHandler.post { runCatching { cm.unregisterNetworkCallback(callback) } }
            }
        }
    }

    /**
     * Silent join failed. Instead of dumping the user at an empty idle
     * screen, drop into the classic discovery list WITH the code still
     * held — the manual/invitation path is one tap away — clean up any
     * half-joined network, and explain what to do next.
     */
    private fun failJoin(message: String) {
        Log.w(TAG, "join failed: $message")
        leaveJoinedWifiNetwork()
        // joinToken is kept on purpose: the code is still valid for a retry.
        setPhase(SessionPhase.DISCOVERING, SessionRole.GUEST)
        discoverWarned = false
        startDiscoveryLoop()
        setError(message)
    }

    /**
     * Offers the host's network to the OS. Android 10+: silent suggestion
     * (the system joins on its own — no dialog, no typed password).
     * Android 8–9: classic addNetwork + forced connect.
     */
    @Suppress("DEPRECATION")
    private fun addWifiNetwork(ssid: String, psk: String): Boolean {
        val wm = wifiManager
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val suggestion = WifiNetworkSuggestion.Builder()
                    .setSsid(ssid)
                    .setWpa2Passphrase(psk)
                    .build()
                // Best-effort cleanup of anything we suggested before.
                // getNetworkSuggestions() is API 30 — guard it; on API 29
                // we just remove the exact object we are about to re-add
                // (no-op when absent) and rely on teardown for the rest.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val stale = wm.networkSuggestions.filter { it.ssid == ssid }
                    if (stale.isNotEmpty()) wm.removeNetworkSuggestions(stale)
                }
                wm.removeNetworkSuggestions(listOf(suggestion))
                val status = wm.addNetworkSuggestions(listOf(suggestion))
                val ok = status == WifiManager.STATUS_NETWORK_SUGGESTIONS_SUCCESS ||
                    status == WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_ADD_DUPLICATE
                joinedSsid = if (ok) ssid else null
                joinedSuggestion = if (ok) suggestion else null
                ok
            } else {
                val conf = WifiConfiguration().apply {
                    SSID = "\"$ssid\""
                    preSharedKey = "\"$psk\""
                    allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA2_PSK)
                }
                val id = wm.addNetwork(conf)
                if (id == -1) return false
                joinedNetworkId = id
                wm.enableNetwork(id, true) && wm.reconnect()
            }
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Polls until we are associated with [ssid] AND hold a DHCP address.
     * Android 12+ can report UNKNOWN_SSID even while associated, so the
     * primary signal is the active (or explicitly bound) network's Wi-Fi
     * transport and link addresses. connectionInfo remains a legacy fallback.
     */
    @Suppress("DEPRECATION") // connectionInfo/ipAddress are legacy fallbacks
    private suspend fun awaitWifiConnection(
        ssid: String,
        timeoutMs: Long,
        boundNetwork: Network? = null
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val want = ssid.trim().removeSurrounding("\"")

        while (System.currentTimeMillis() < deadline) {
            val reported = try {
                wifiManager.connectionInfo?.ssid
            } catch (e: Exception) {
                null
            }
            val normalizedReported = reported?.trim()?.removeSurrounding("\"")
            val reportedUnknown = normalizedReported.isNullOrEmpty() ||
                normalizedReported == WifiManager.UNKNOWN_SSID
            val reportedMatches = reportedUnknown ||
                normalizedReported?.equals(want, ignoreCase = true) == true ||
                normalizedReported?.contains(want, ignoreCase = true) == true

            try {
                // A specifier callback owns an exact Network. Prefer it over
                // the system active network, which can still be the home Wi-Fi.
                val target = boundNetwork ?: cm.activeNetwork
                if (target != null) {
                    val caps = cm.getNetworkCapabilities(target)
                    val lp = cm.getLinkProperties(target)
                    val hasWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                    val hasIpv4 = lp?.linkAddresses?.any {
                        val address = it.address
                        address is java.net.Inet4Address && !address.isLoopbackAddress
                    } == true
                    // For a bound network the callback is authoritative; an
                    // stale/unknown connectionInfo SSID must not reject it.
                    if (hasWifi && hasIpv4 && (boundNetwork != null || reportedMatches)) {
                        Log.i(
                            TAG,
                            "awaitWifiConnection: associated network=$target reportedSsid=$reported"
                        )
                        return true
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "awaitWifiConnection network check: ${e.message}")
            }

            // Legacy fallback for API 26–29 and devices that still expose
            // both the SSID and IPv4 through WifiManager.
            try {
                val info = wifiManager.connectionInfo
                val sid = info?.ssid?.trim()?.removeSurrounding("\"")
                if (!sid.isNullOrEmpty() &&
                    sid != WifiManager.UNKNOWN_SSID &&
                    (sid.equals(want, ignoreCase = true) ||
                        sid.contains(want, ignoreCase = true)) &&
                    info.ipAddress != 0
                ) {
                    return true
                }
            } catch (e: Exception) {
                // permission quirks mid-poll — keep trying until the deadline
            }
            delay(300)
        }
        return false
    }


    /**
     * The address of whoever hands out IPs on [network] (or on the active
     * network when null). Used to find the host on the joined network —
     * the active network can still be a home router with internet, so an
     * explicit network is preferred when we have one.
     */
    private fun gatewayAddress(network: Network?): java.net.InetAddress? {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val target = network ?: cm.activeNetwork ?: return null
            val lp = cm.getLinkProperties(target) ?: return null
            lp.routes.firstOrNull { it.isDefaultRoute }?.gateway
        } catch (e: Exception) {
            null
        }
    }

    /** Removes the silently-joined network so we never auto-rejoin it later. */
    @Suppress("DEPRECATION") // disableNetwork on the legacy path
    private fun leaveJoinedWifiNetwork() {
        val suggestion = joinedSuggestion
        val netId = joinedNetworkId
        joinedSsid = null
        joinedNetworkId = null
        joinedSuggestion = null
        if (suggestion == null && netId == null) return
        try {
            val wm = wifiManager
            if (suggestion != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // Remove the exact object we added — no getNetworkSuggestions
                // (that getter is API 30; this path must work on API 29 too).
                // The SDK guard is redundant at runtime (suggestions only
                // exist on Q+) but required for lint under minSdk 26.
                wm.removeNetworkSuggestions(listOf(suggestion))
            }
            if (netId != null) {
                wm.disableNetwork(netId)
            }
        } catch (e: Exception) {
            // Best effort — a leftover suggestion only matters if stale.
        }
    }

    fun cancelJoin() {
        if (_state.value.role != SessionRole.GUEST) return
        joinToken = null
        teardownToIdle()
    }

    fun refreshDiscovery() {
        if (_state.value.phase !in listOf(SessionPhase.DISCOVERING, SessionPhase.HOSTING)) return
        discoverWarned = false
        network.discoverPeers { ok, why ->
            if (!ok && _state.value.phase == SessionPhase.DISCOVERING) {
                setError(why ?: "Discovery failed — check that Wi-Fi and location are enabled.")
            }
        }
    }

    /** Tap on a discovered peer in the join list. */
    fun connectToPeer(peer: PeerInfo) {
        if (_state.value.role != SessionRole.GUEST) {
            setError("Start joining first.")
            return
        }
        val device = peerDevices[peer.id] ?: run {
            setError("Device no longer visible — refresh the list.")
            return
        }
        if (joinToken == null) {
            setError("Scan the QR code or enter the pairing code first.")
            return
        }
        setPhase(SessionPhase.CONNECTING)
        discoverWarned = false
        setJoinStep("Invitation sent to ${peer.name} — accept the popup on the other phone…")
        // NOTE: do NOT stop discovery here. Stopping peer discovery right
        // before connect() races the provision-discovery exchange on some
        // devices and the invitation never reaches the host — which showed
        // up as a silent "Connection timed out" on the joining phone. The
        // discovery loop keeps running for guests in CONNECTING (see
        // startDiscoveryLoop) and stops itself once the session is up.
        network.connectToPeer(device) { ok, why ->
            if (!ok) {
                Log.w(TAG, "connectToPeer failed: $why")
                setError(why ?: "Could not connect to ${peer.name}. Refresh and try again.")
                setPhase(SessionPhase.DISCOVERING, SessionRole.GUEST)
                startDiscoveryLoop()
            }
        }
        watchForConnection()
    }

    private fun watchForConnection() {
        connectWatchJob?.cancel()
        connectWatchJob = scope.launch {
            // Stage tells the timeout handler WHERE it stopped, so the user
            // gets a precise reason instead of a generic "timed out".
            var stage = "invitation"
            try {
                setJoinStep("Waiting for the other phone to accept the invitation…")
                val info = withTimeout(CONNECT_TIMEOUT_MS) {
                    network.connection.first { it.isConnected }
                }
                val goAddress = info.groupOwnerAddress
                if (goAddress == null) {
                    setError("Connected, but no group owner address was negotiated.")
                    setPhase(SessionPhase.DISCOVERING, SessionRole.GUEST)
                    startDiscoveryLoop()
                    return@launch
                }
                stage = "dhcp"
                setJoinStep("Invitation accepted — waiting for this phone's network address…")
                val gotIp = awaitLocalIp(P2P_DHCP_TIMEOUT_MS)
                if (!gotIp) {
                    // Many OEMs never report an IP for the p2p interface
                    // (legacy connectionInfo stays 0). The group IS up and
                    // the GO address is known — treat this as a warning and
                    // dial anyway instead of aborting with a misleading
                    // "never got an address" error.
                    Log.w(
                        TAG,
                        "No local IP reported yet — dialing group owner anyway (go=$goAddress)"
                    )
                    setJoinStep("Network up — reaching the host…")
                } else {
                    setJoinStep("Address ready — reaching the host…")
                }
                delay(POST_ASSOC_SETTLE_MS)
                stage = "dial"
                logLocalAddresses()
                val socket = dialHost(boundNetwork = null, preferred = goAddress) { attempt ->
                    setJoinStep(attempt)
                } ?: run {
                    Log.w(TAG, "classic-path dial failed for $goAddress")
                    setError(
                        "Joined the network but couldn't reach the host at " +
                            "${goAddress.hostAddress}. Make sure it is still hosting, " +
                            "then retry — or scan the QR for the automatic path."
                    )
                    setPhase(SessionPhase.DISCOVERING, SessionRole.GUEST)
                    startDiscoveryLoop()
                    return@launch
                }
                setJoinStep("Securing the channel (about 1 second)…")
                startLinkAsGuest(socket)
            } catch (e: Exception) {
                Log.w(TAG, "watchForConnection failed at stage=$stage: ${e.message}")
                if (_state.value.phase == SessionPhase.CONNECTING) {
                    val message = when (stage) {
                        "invitation" -> when {
                            !network.p2pEnabled.value ->
                                "Wi-Fi is off — turn it on, then retry."

                            !network.isLocationEnabled() ->
                                "Location services are off — turn them on in Settings, then retry."

                            else ->
                                "Connection timed out — the invitation was not accepted on " +
                                    "the other phone. Accept the popup/notification there, or " +
                                    "SCAN the host's QR to join automatically."
                        }

                        else ->
                            "Couldn't reach the host over the network (stage: $stage). " +
                                "Make sure it is still hosting, then retry."
                    }
                    setError(message)
                    setPhase(SessionPhase.DISCOVERING, SessionRole.GUEST)
                    startDiscoveryLoop()
                }
            }
        }
    }

    // ------------------------------------------------------------- link plumbing

    private fun handleIncomingSocket(socket: Socket) {
        val existing = activeLink.get()
        if (existing != null && !existing.closed) {
            // One session at a time.
            try { socket.close() } catch (e: Exception) { /* ignore */ }
            return
        }
        if (!handshakeThrottle.allow()) {
            // Rate-limiting repeated failed attempts.
            try { socket.close() } catch (e: Exception) { /* ignore */ }
            return
        }
        scope.launch {
            try {
                startLink(socket, HandshakeRole.SERVER)
                handshakeThrottle.recordSuccess()
            } catch (e: Exception) {
                handshakeThrottle.recordFailure()
                try { socket.close() } catch (ignored: Exception) { /* ignore */ }
                // Wrong/expired codes are expected occasionally — the guest
                // shows its own error; the host UI stays quiet.
            }
        }
    }

    private fun startLinkAsGuest(socket: Socket) {
        scope.launch {
            try {
                startLink(socket, HandshakeRole.CLIENT)
            } catch (e: Exception) {
                // startLink already released its own slot (compareAndSet).
                Log.w(TAG, "guest handshake failed: ${e.message}")
                val detail = e.message ?: ""
                val message = when {
                    detail.contains("expired") ->
                        "The pairing code expired — ask the host to tap NEW CODE, " +
                            "then try again."

                    detail.contains("mismatch") || detail.contains("rejected") ||
                        detail.contains("authentication") ->
                        "Pairing failed — the code doesn't match. Check the 6 digits " +
                            "and try again."

                    detail.contains("already active") ->
                        "A session is already active on this phone."

                    detail.contains("timed out") || e is java.io.InterruptedIOException ->
                        "Pairing timed out — the other phone stopped responding. " +
                            "Try again, or scan the QR instead."

                    else ->
                        "Pairing failed — check the code and that it has not expired, " +
                            "then try again."
                }
                failJoin(message)
            }
        }
    }

    private fun startLink(socket: Socket, role: HandshakeRole) {
        val code = when (role) {
            HandshakeRole.SERVER -> {
                currentCode ?: throw IllegalStateException("no active pairing code")
            }

            HandshakeRole.CLIENT -> joinToken
                ?: throw IllegalStateException("no pairing code entered")
        }
        val link = PeerLink(
            socket = socket,
            role = role,
            localName = _state.value.deviceName,
            pairingCode = code,
            listener = this,
            expiresAtMillis = if (role == HandshakeRole.SERVER) codeExpiresAt else Long.MAX_VALUE
        )
        userInitiatedEnd = false
        // CAS so a second simultaneous guest can never clobber a live link.
        if (!activeLink.compareAndSet(null, link)) {
            try {
                socket.close()
            } catch (e: Exception) {
                // ignore
            }
            throw IllegalStateException("a session is already active")
        }
        setPhase(SessionPhase.CONNECTING, _state.value.role)
        // PBKDF2 (600k iterations) makes the handshake take ~1s — say so,
        // otherwise both screens look frozen.
        setJoinStep(
            if (role == HandshakeRole.SERVER) {
                "Peer found — securing the channel (about 1 second)…"
            } else {
                "Securing the channel (about 1 second)…"
            }
        )
        try {
            link.start() // blocking handshake on this IO coroutine
        } catch (e: Exception) {
            // Handshake failed (wrong/expired code, timeout, forged hello):
            // release the slot so the NEXT attempt is not silently refused,
            // and put the host back on its hosting panel. Without this the
            // dead link stayed "active" forever and one failure wedged the
            // whole connection path until app restart.
            activeLink.compareAndSet(link, null)
            if (role == HandshakeRole.SERVER &&
                _state.value.phase == SessionPhase.CONNECTING &&
                _state.value.role == SessionRole.HOST
            ) {
                setPhase(SessionPhase.HOSTING, SessionRole.HOST)
                // SoftAP and P2P discovery compete for the Wi-Fi radio.
                if (!hostingViaHotspot) startDiscoveryLoop()
            }
            throw e
        }
    }

    // ------------------------------------------------------------- PeerLink callbacks

    override fun onLinkReady(peerName: String) {
        _state.update { it.copy(peerName = peerName) }
        setPhase(SessionPhase.AWAITING_APPROVAL)
    }

    override fun onSessionEstablished(peerName: String) {
        // The code was used — expire it immediately (single use).
        currentCode = null
        codeExpiresAt = 0L
        joinToken = null
        _state.update {
            it.copy(
                peerName = peerName,
                pairingCode = null,
                pairingExpiresAt = 0L,
                sessionExpiresAt = System.currentTimeMillis() + SESSION_TTL_MILLIS
            )
        }
        setPhase(SessionPhase.CONNECTED)
        network.stopServer()
        stopDiscoveryLoop()
        connectWatchJob?.cancel()
        startExpiryWatch()
        TransferForegroundService.start(context)
        // Stage 7: chat + Tic-Tac-Toe ride the same encrypted pipe.
        ChatManager.attach(
            sendControl = { msg ->
                val link = activeLink.get()
                if (link != null && !link.closed) {
                    link.sendControl(msg)
                    true
                } else false
            },
            isHost = _state.value.role == SessionRole.HOST,
            peerName = peerName,
            onIncoming = {
                TransferForegroundService.notifyNewMessage(context, peerName)
            }
        )
        coordinator = TransferCoordinator(
            peerName = peerName,
            sendControl = { msg -> activeLink.get()?.sendControl(msg) },
            sendData = { bytes -> activeLink.get()?.sendData(bytes) },
            openSink = { offered -> AndroidIncomingSink(context, offered) },
            onUpdate = { session -> upsertTransfer(session) },
            onLanded = { session ->
                upsertTransfer(session)
                landTransfer(session)
            },
            onProtocolViolation = { reason ->
                scope.launch {
                    setError("Connection error: $reason")
                    endSession()
                }
            }
        )
    }

    override fun onSessionEnded(reason: String) {
        Log.w(TAG, "session ended: $reason (userInitiated=$userInitiatedEnd)")
        expiryJob?.cancel()
        coordinator?.close()
        coordinator = null
        ChatManager.detach()
        activeLink.set(null)
        teardownToIdle()
        // Surface WHY the session died — a silent reset to idle made
        // declines and approval timeouts look like a random failure.
        if (!userInitiatedEnd) {
            val message = when {
                reason.contains("declin") ->
                    "The other phone declined the connection."

                reason.contains("timeout") ->
                    "Pairing timed out — the other phone didn't respond in time."

                reason.contains("ended by user") ->
                    "The other phone ended the session."

                reason.contains("expired") ->
                    "The session expired."

                reason == "connection lost" || reason.contains("write failed") ||
                    reason.contains("protocol error") ->
                    "Connection lost: $reason"

                else -> null
            }
            message?.let { setError(it) }
        }
        userInitiatedEnd = false
    }

    override fun onControl(message: ControlMessage) {
        if (ChatManager.onControl(message)) return
        coordinator?.onControl(message)
    }

    override fun onData(payload: ByteArray) {
        coordinator?.onData(payload)
    }

    // ---------------------------------------------------------------- approval

    fun approvePairing() {
        scope.launch { activeLink.get()?.approve() }
    }

    fun declinePairing() {
        userInitiatedEnd = true
        scope.launch { activeLink.get()?.decline("user declined") }
    }

    // ---------------------------------------------------------------- sessions

    /** Manual session end / disconnect. */
    fun endSession() {
        userInitiatedEnd = true
        scope.launch {
            val link = activeLink.get() ?: run {
                userInitiatedEnd = false
                teardownToIdle()
                return@launch
            }
            link.sendControl(ControlMessage("SESSION_END", mapOf("reason" to "ended by user")))
            link.close("ended by user")
        }
    }

    private fun startExpiryWatch() {
        expiryJob?.cancel()
        expiryJob = scope.launch {
            while (isActive) {
                delay(15_000)
                val expiresAt = _state.value.sessionExpiresAt
                if (expiresAt in 1..System.currentTimeMillis()) {
                    val link = activeLink.get()
                    link?.sendControl(
                        ControlMessage("SESSION_END", mapOf("reason" to "session expired"))
                    )
                    link?.close("session expired")
                    return@launch
                }
            }
        }
    }

    private fun startDiscoveryLoop() {
        stopDiscoveryLoop()
        discoveryJob = scope.launch {
            while (isActive) {
                val phase = _state.value.phase
                val guestConnecting = phase == SessionPhase.CONNECTING &&
                    _state.value.role == SessionRole.GUEST
                if (phase != SessionPhase.DISCOVERING &&
                    phase != SessionPhase.HOSTING &&
                    !guestConnecting
                ) {
                    break
                }
                network.discoverPeers { ok, why ->
                    // Surface "location off / Wi-Fi off" once per join attempt
                    // instead of silently spinning on an empty radar.
                    if (!ok && why != null && !discoverWarned &&
                        _state.value.phase == SessionPhase.DISCOVERING
                    ) {
                        discoverWarned = true
                        setError(why)
                    }
                    if (ok) discoverWarned = false
                }
                delay(DISCOVERY_INTERVAL_MS)
            }
        }
    }

    private fun stopDiscoveryLoop() {
        discoveryJob?.cancel()
        discoveryJob = null
        network.stopDiscovery()
    }

    private fun teardownToIdle() {
        // Invalidate first: a late hotspot/P2P callback must not recreate
        // state or a reservation after this teardown.
        hostAttempt.incrementAndGet()
        hotspot?.close()
        hostingViaHotspot = false
        coordinator?.close()
        coordinator = null
        ChatManager.detach()
        leaveJoinedWifiNetwork()
        stopDiscoveryLoop()
        connectWatchJob?.cancel()
        expiryJob?.cancel()
        network.stopServer()
        network.removeGroup()
        currentCode = null
        codeExpiresAt = 0L
        joinToken = null
        activeLink.set(null)
        _state.update { SessionUiState(deviceName = it.deviceName) }
    }

    // ----------------------------------------------------- preflight / debug

    /** True when the Wi-Fi radio is on (both roles need it). */
    @Suppress("DEPRECATION") // isWifiEnabled still reports the real state
    fun isWifiOn(): Boolean = try {
        wifiManager.isWifiEnabled
    } catch (e: Exception) {
        false
    }

    /** True when system-wide location services are on (discovery needs them). */
    fun isLocationOn(): Boolean =
        if (::network.isInitialized) network.isLocationEnabled() else false

    /** True when the Wi-Fi Direct stack reports enabled. */
    fun isP2pOn(): Boolean =
        if (::network.isInitialized) network.p2pEnabled.value else false

    fun isPermissionGranted(name: String): Boolean = try {
        context.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED
    } catch (e: Exception) {
        false
    }

    /**
     * One-screen dump of everything relevant to a real-device connection
     * problem: toggles, permissions, peers, group/link state and the last
     * user-visible error. Shown by the Connect screen's DIAGNOSTICS button.
     */
    fun diagnostics(): String {
        val sb = StringBuilder()
        fun line(key: String, value: Any?) {
            sb.append(key).append(": ").append(value).append('\n')
        }
        return try {
            val s = _state.value
            line("phase", s.phase)
            line("role", s.role)
            line("joinStep", s.joinStep ?: "-")
            line("lastError", s.error ?: "-")
            line("wifiOn", isWifiOn())
            line("wifiDirect(p2p)", isP2pOn())
            line("locationServices", isLocationOn())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                line("perm.nearbyWifi", isPermissionGranted(Manifest.permission.NEARBY_WIFI_DEVICES))
            }
            line("perm.fineLocation", isPermissionGranted(Manifest.permission.ACCESS_FINE_LOCATION))
            line("perm.camera", isPermissionGranted(Manifest.permission.CAMERA))
            line(
                "peers",
                s.peers.joinToString(", ") { "${it.name} (${it.status})" }
                    .ifEmpty { "none" }
            )
            if (::network.isInitialized) {
                val conn = network.connection.value
                line("p2p.connected", conn.isConnected)
                line("p2p.isGroupOwner", conn.isGroupOwner)
                line("p2p.groupOwnerAddr", conn.groupOwnerAddress?.hostAddress ?: "-")
            }
            line("group.ssid", s.groupSsid ?: "-")
            line("group.credsFailed", s.groupCredsFailed)
            line(
                "host.transport",
                if (hostingViaHotspot) "local-hotspot"
                else if (s.role == SessionRole.HOST) "wifi-direct" else "-"
            )
            line("host.hotspotActive", hotspot?.isActive() == true)
            line("pairingCode", currentCode ?: "-")
            line("joinTokenHeld", joinToken != null)
            val link = activeLink.get()
            line(
                "link",
                link?.let {
                    "active established=${it.established} closed=${it.closed} peer=${it.peerName ?: "-"}"
                } ?: "none"
            )
            line("discoveryLoop", discoveryJob?.isActive == true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                line("wifiSuggestions", try { wifiManager.networkSuggestions.size } catch (e: Exception) { -1 })
            }
            sb.toString().trimEnd()
        } catch (e: Exception) {
            "diagnostics failed: $e"
        }
    }

    // --------------------------------------------------------------- transfers

    /**
     * Hands picked files to the transfer engine (Stage 3). The swipe gesture
     * on the Send screen calls this; progress then flows back through
     * [upsertTransfer] into the UI state.
     */
    fun sendFiles(files: List<com.aethersync.app.model.SelectedFile>) {
        val active = coordinator
        if (active == null || _state.value.phase != SessionPhase.CONNECTED) {
            setError("Connect to a device before sending.")
            return
        }
        if (files.isEmpty()) return
        val requests = files.map { file ->
            val uri = Uri.parse(file.uri)
            OutgoingRequest(
                session = TransferSession(
                    sessionId = UUID.randomUUID().toString(),
                    fileName = file.name,
                    fileSize = file.size,
                    fileType = file.mime,
                    direction = com.aethersync.app.model.TransferDirection.SEND,
                    fileId = UUID.randomUUID().toString(),
                    peerName = _state.value.peerName
                ),
                source = ContentUriSource(context, uri, file.name, file.mime)
            )
        }
        active.enqueue(requests)
    }

    fun cancelTransfer(fileId: String) {
        coordinator?.cancel(fileId)
    }

    fun retryTransfer(fileId: String) {
        val active = coordinator ?: run {
            setError("No active session.")
            return
        }
        val session = _state.value.transfers.find { it.fileId == fileId } ?: return
        when (session.direction) {
            com.aethersync.app.model.TransferDirection.SEND -> active.retry(fileId)
            com.aethersync.app.model.TransferDirection.RECEIVE -> active.requestResume(fileId)
        }
    }

    fun upsertTransfer(session: TransferSession) {
        _state.update { s ->
            val idx = s.transfers.indexOfFirst { it.fileId == session.fileId }
            val list = if (idx >= 0) {
                s.transfers.toMutableList().apply { set(idx, session) }
            } else {
                s.transfers + session
            }
            s.copy(transfers = list)
        }
    }

    fun landTransfer(session: TransferSession) {
        _state.update { it.copy(lastLandedFile = session) }
    }

    fun clearLandedFile() {
        _state.update { it.copy(lastLandedFile = null) }
    }

    fun clearFinishedTransfers() {
        _state.update { s -> s.copy(transfers = s.transfers.filterNot { it.isFinished }) }
    }

    /** Reset everything back to a clean idle state (used by disconnect). */
    fun resetToIdle() {
        _state.update { SessionUiState(deviceName = it.deviceName) }
    }

    private fun WifiP2pDevice.toPeerInfo(): PeerInfo {
        val displayName = deviceName?.takeIf { it.isNotBlank() }
            ?: "Device ${deviceAddress.takeLast(5)}"
        val statusText = when (status) {
            WifiP2pDevice.CONNECTED -> "connected"
            WifiP2pDevice.INVITED -> "invited"
            WifiP2pDevice.FAILED -> "failed"
            WifiP2pDevice.AVAILABLE -> "available"
            else -> "unknown"
        }
        return PeerInfo(id = deviceAddress, name = displayName, status = statusText)
    }
}
