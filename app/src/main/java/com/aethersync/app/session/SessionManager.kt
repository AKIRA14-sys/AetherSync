package com.aethersync.app.session

import android.content.Context
import android.net.wifi.p2p.WifiP2pDevice
import android.provider.Settings
import com.aethersync.app.chat.ChatManager
import com.aethersync.app.model.PeerInfo
import com.aethersync.app.model.SessionPhase
import com.aethersync.app.model.SessionRole
import com.aethersync.app.model.SessionUiState
import com.aethersync.app.model.TransferSession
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
import kotlinx.coroutines.withTimeout
import java.net.Socket
import java.util.concurrent.atomic.AtomicReference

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

    private lateinit var appContext: Context

    private val _state = MutableStateFlow(SessionUiState())
    val state: StateFlow<SessionUiState> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var network: LocalNetworkManager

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

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        network = LocalNetworkManager(appContext)
        network.register()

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

    fun setError(message: String) {
        _state.update { it.copy(error = message) }
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    // ------------------------------------------------------------------ hosting

    /**
     * Host role: issue a short-lived one-time code, create the Wi-Fi Direct
     * group, start the TCP server and begin discovery so the guest can see us.
     * Runtime permissions must already be granted by the caller.
     */
    fun startHost() {
        if (activeLink.get() != null) {
            setError("A session is already active.")
            return
        }
        joinToken = null
        issuePairingCode()
        setPhase(SessionPhase.HOSTING, SessionRole.HOST)
        network.startServer(
            port = Protocol.DEFAULT_PORT,
            onConnection = { socket -> handleIncomingSocket(socket) },
            onError = { e -> setError("Pairing server error: ${e.message}") }
        )
        network.createGroup { ok ->
            if (!ok) {
                setError("Could not start a Wi-Fi Direct group. Toggle Wi-Fi and try again.")
                teardownToIdle()
            }
        }
        startDiscoveryLoop()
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
        network.stopServer()
        network.removeGroup()
        teardownToIdle()
    }

    // ------------------------------------------------------------------ joining

    /**
     * Guest role: remember the pairing code (from QR or manual entry) and
     * start discovering nearby devices.
     */
    fun beginJoin(code: String) {
        if (!Pairing.isWellFormed(code)) {
            setError("Pairing codes are 6 digits.")
            return
        }
        if (activeLink.get() != null) {
            setError("A session is already active.")
            return
        }
        joinToken = code
        currentCode = null
        _state.update { it.copy(pairingCode = null, pairingExpiresAt = 0L, peerName = null) }
        setPhase(SessionPhase.DISCOVERING, SessionRole.GUEST)
        startDiscoveryLoop()
    }

    fun cancelJoin() {
        if (_state.value.role != SessionRole.GUEST) return
        joinToken = null
        teardownToIdle()
    }

    fun refreshDiscovery() {
        if (_state.value.phase !in listOf(SessionPhase.DISCOVERING, SessionPhase.HOSTING)) return
        network.discoverPeers { ok ->
            if (!ok && _state.value.phase == SessionPhase.DISCOVERING) {
                setError("Discovery failed — check that Wi-Fi and location are enabled.")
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
        stopDiscoveryLoop()
        network.connectToPeer(device) { ok ->
            if (!ok) {
                setError("Could not connect to ${peer.name}. Refresh and try again.")
                setPhase(SessionPhase.DISCOVERING, SessionRole.GUEST)
                startDiscoveryLoop()
            }
        }
        watchForConnection()
    }

    private fun watchForConnection() {
        connectWatchJob?.cancel()
        connectWatchJob = scope.launch {
            try {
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
                val socket = network.connectSocket(goAddress, Protocol.DEFAULT_PORT)
                startLinkAsGuest(socket)
            } catch (e: Exception) {
                if (_state.value.phase == SessionPhase.CONNECTING) {
                    setError(
                        "Connection timed out — make sure the other device accepted " +
                            "the Wi-Fi Direct invitation."
                    )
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
                joinToken = null
                // startLink already released its own slot (compareAndSet);
                // never blanket-clear here — that could wipe a live link.
                setError(
                    "Pairing failed — check the code and that it has not expired, then try again."
                )
                setPhase(SessionPhase.IDLE, null)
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
                startDiscoveryLoop()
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
        expiryJob?.cancel()
        coordinator?.close()
        coordinator = null
        ChatManager.detach()
        activeLink.set(null)
        teardownToIdle()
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
        scope.launch { activeLink.get()?.decline("user declined") }
    }

    // ---------------------------------------------------------------- sessions

    /** Manual session end / disconnect. */
    fun endSession() {
        scope.launch {
            val link = activeLink.get() ?: run {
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
                if (phase != SessionPhase.DISCOVERING && phase != SessionPhase.HOSTING) break
                network.discoverPeers { }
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
        coordinator?.close()
        coordinator = null
        ChatManager.detach()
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
