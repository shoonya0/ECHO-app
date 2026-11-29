package com.shoonya.echo.features.chat.data.repository

import com.shoonya.echo.core.data.remote.SessionManager
import com.shoonya.echo.core.domain.model.SessionEndReason
import com.shoonya.echo.features.chat.data.remote.EchoWebSocketClient
import com.shoonya.echo.features.chat.data.remote.ReconnectManager
import com.shoonya.echo.features.chat.data.remote.WebSocketEvent
import com.shoonya.echo.features.chat.data.remote.WsSessionEnder
import com.shoonya.echo.features.chat.domain.model.DomainEvent
import com.shoonya.echo.features.chat.domain.model.ServerFrame
import com.shoonya.echo.features.chat.domain.model.WebSocketCommand
import com.shoonya.echo.features.chat.domain.model.isWelcomeFrame
import com.shoonya.echo.features.chat.domain.model.toDomainEvent
import com.shoonya.echo.features.chat.domain.repository.WebSocketRepository
import com.shoonya.echo.features.chat.domain.repository.WsConnectionStatus
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import timber.log.Timber

@Singleton
class WebSocketRepositoryImpl(
    private val wsClient: EchoWebSocketClient,
    private val reconnectManager: ReconnectManager,
    private val json: Json,
    private val sessionEnder: WsSessionEnder,
    // Fires when the session ends anywhere, e.g. a REST 401/403 (#27).
    private val sessionEnded: Flow<SessionEndReason>,
    // Test seam: unit tests pass a TestScope so reconnect delays run on virtual time.
    private val scope: CoroutineScope
) : WebSocketRepository {

    @Inject
    constructor(
        wsClient: EchoWebSocketClient,
        reconnectManager: ReconnectManager,
        json: Json,
        sessionEnder: WsSessionEnder,
        sessionManager: SessionManager
    ) : this(
        wsClient,
        reconnectManager,
        json,
        sessionEnder,
        sessionManager.sessionExpired,
        CoroutineScope(SupervisorJob() + Dispatchers.IO)
    )

    // True after disconnect() or a session-ending close, until the next connect(): an
    // event still queued from the old socket must not schedule a reconnect.
    @Volatile
    private var stopped = false

    // Serialises stopped/currentSocketId with the status write, so a welcome frame that was
    // queued before a logout or a reconnect cannot revive the connection (#46).
    private val stateLock = Any()

    // Serialises connect(), disconnect() and a server-ended session end. The state lock alone
    // leaves a window where a login opens a socket that a concurrent disconnect then closes.
    private val lifecycle = Mutex()

    // The socket this repository considers current. connect() pins the id the client returns
    // and a reconnect's Opened may only move it forward (ids are monotonic), so an Opened or
    // welcome still queued for an earlier socket can never re-arm it. 0 until the first.
    private var currentSocketId = NO_SOCKET_ID

    private val pendingRequests = ConcurrentHashMap<String, CompletableDeferred<ServerFrame>>()

    private val _events = MutableSharedFlow<DomainEvent>(replay = 0, extraBufferCapacity = 64)
    override val events: SharedFlow<DomainEvent> = _events.asSharedFlow()

    private val _connectionStatus = MutableStateFlow(WsConnectionStatus.DISCONNECTED)
    override val connectionStatus: SharedFlow<WsConnectionStatus> = _connectionStatus.asStateFlow()

    init {
        // The session can end outside the socket (REST 401/403 → SessionManager.expire): a
        // logged-out user must not keep receiving live events, so close without reconnecting.
        scope.launch {
            sessionEnded.collect { reason ->
                Timber.tag("WS").i("session ended (%s): closing the socket", reason)
                disconnect()
            }
        }
        scope.launch {
            wsClient.events.collect { event ->
                when (event) {
                    is WebSocketEvent.Opened -> {
                        // The upgrade is done, but the server isn't ready until its welcome
                        // frame (#46), which handleRawMessage answers with CONNECTED. A
                        // scheduled reconnect opens its socket here; an id at or below the
                        // current one is a queued leftover from an earlier socket.
                        synchronized(stateLock) {
                            if (!stopped && event.socketId > currentSocketId) {
                                currentSocketId = event.socketId
                            }
                        }
                        Timber.tag(
                            "WS"
                        ).d("socket %d opened; waiting for the welcome frame", event.socketId)
                    }

                    is WebSocketEvent.Message -> handleRawMessage(event.raw, event.socketId)

                    is WebSocketEvent.Disconnected -> {
                        _connectionStatus.value = WsConnectionStatus.DISCONNECTED
                        when {
                            event.code in ReconnectManager.SESSION_ENDED_CODES ->
                                endSession(event.code, event.reason)

                            // 1008: another connection of this account won the slot; the
                            // server may still count the old one (#46).
                            event.code == CLOSE_POLICY_VIOLATION -> {
                                Timber.tag("WS").w("close 1008: %s", event.reason)
                                scheduleReconnect(longBackoff = true)
                            }

                            else -> scheduleReconnect()
                        }
                    }

                    is WebSocketEvent.Error -> {
                        Timber.tag("WS").e("WebSocket error: %s", event.message)
                        _connectionStatus.value = WsConnectionStatus.DISCONNECTED
                        scheduleReconnect()
                    }

                    is WebSocketEvent.ConnectionLimited -> {
                        Timber.tag("WS").w("too many connections: %s", event.message)
                        _connectionStatus.value = WsConnectionStatus.DISCONNECTED
                        scheduleReconnect(longBackoff = true)
                    }

                    is WebSocketEvent.ReconnectFailed -> {
                        _connectionStatus.value = WsConnectionStatus.FAILED
                    }
                }
            }
        }
        // The reconnect manager reports giving up on its own flow, not the client's (#25).
        scope.launch {
            reconnectManager.events.collect { event ->
                if (event is WebSocketEvent.ReconnectFailed) {
                    _connectionStatus.value = WsConnectionStatus.FAILED
                }
            }
        }
    }

    override suspend fun connect() {
        lifecycle.withLock {
            // Several screens call connect(); the client keeps the one socket (#1), and an
            // open one must not be shown as connecting again.
            if (wsClient.isConnected()) return@withLock
            val newSession = synchronized(stateLock) { stopped }
            // Within a live session a retry is already on its way: opening a socket now would
            // race the backoff the server asked for (429/1008) and burn a retry every time a
            // screen opens (#46). After a session ended, a retry left by it is obsolete.
            if (!newSession && reconnectManager.hasPendingReconnect()) {
                Timber.tag("WS").d("connect ignored: a reconnect is already scheduled")
                return@withLock
            }
            if (newSession) reconnectManager.stop()
            synchronized(stateLock) {
                stopped = false
                _connectionStatus.value = WsConnectionStatus.CONNECTING
                // Pin the id of the socket this client owns before any of its frames can be
                // handled, so a queued frame from an earlier socket is recognised as stale.
                wsClient.connect()?.let { currentSocketId = maxOf(currentSocketId, it) }
            }
        }
    }

    override suspend fun disconnect() {
        lifecycle.withLock {
            // currentSocketId keeps its value: a welcome still queued for this socket must stay
            // recognisable as stale rather than matching a reset id.
            synchronized(stateLock) {
                stopped = true
                _connectionStatus.value = WsConnectionStatus.DISCONNECTED
            }
            reconnectManager.stop()
            wsClient.disconnect()
            failPendingRequests()
        }
    }

    // The server closed with 4401/4403: reconnecting would only get 401/403 at the
    // upgrade, so log out instead (server #76, auth-and-connection.md).
    // Suspend: it shares the connect/disconnect lock, so a login can't interleave with it.
    private suspend fun endSession(code: Int, reason: String) {
        lifecycle.withLock {
            Timber.tag("WS").w("session ended by server: %d %s", code, reason)
            synchronized(stateLock) { stopped = true }
            reconnectManager.stop()
            failPendingRequests()
            sessionEnder.endSession(sessionEndReason(code, reason))
        }
    }

    // The close reason is the REST code (server #76), so Login can say why, and a deleted
    // account's local data is cleared (#22).
    private fun sessionEndReason(code: Int, reason: String): SessionEndReason = when {
        code == CLOSE_UNAUTHORIZED && reason == "ACCOUNT_NOT_FOUND" ->
            SessionEndReason.ACCOUNT_NOT_FOUND

        code == CLOSE_FORBIDDEN && reason == "ACCOUNT_BANNED" -> SessionEndReason.ACCOUNT_BANNED

        code == CLOSE_FORBIDDEN && reason == "ACCOUNT_INACTIVE" -> SessionEndReason.ACCOUNT_INACTIVE

        else -> SessionEndReason.EXPIRED
    }

    // Shares the lifecycle lock: a stale event read at the same moment as a logout either
    // schedules before it (and its stop() cancels the retry) or sees stopped and gives up.
    private suspend fun scheduleReconnect(longBackoff: Boolean = false) {
        lifecycle.withLock {
            if (stopped) {
                Timber.tag("WS").d("no reconnect: stopped by disconnect or session end")
                return@withLock
            }
            reconnectManager.onDisconnected(scope, longBackoff)
        }
    }

    private fun failPendingRequests() {
        pendingRequests.values.forEach { deferred ->
            deferred.completeExceptionally(IllegalStateException("WebSocket disconnected"))
        }
        pendingRequests.clear()
    }

    override fun isConnected(): Boolean = wsClient.isConnected()

    override suspend fun send(command: WebSocketCommand): Result<ServerFrame> {
        val deferred = CompletableDeferred<ServerFrame>()
        pendingRequests[command.requestId] = deferred
        val text = json.encodeToString(WebSocketCommand.serializer(), command)
        val sent = wsClient.send(text)
        if (!sent) {
            pendingRequests.remove(command.requestId)
            deferred.completeExceptionally(IllegalStateException("WebSocket not connected"))
        }

        return try {
            val frame = withTimeout(10_000) { deferred.await() }
            when (frame) {
                is ServerFrame.Response -> Result.success(frame)

                is ServerFrame.Error -> {
                    val msg = frame.data.message
                    Timber.tag("WS").e("command error: code=%s msg=%s", frame.data.code, msg)
                    Result.failure(RuntimeException(msg))
                }

                else -> Result.failure(RuntimeException("Unexpected frame type: ${frame.type}"))
            }
        } catch (e: Exception) {
            pendingRequests.remove(command.requestId)
            Result.failure(e)
        }
    }

    override fun sendRaw(command: WebSocketCommand): Boolean {
        val text = json.encodeToString(WebSocketCommand.serializer(), command)
        return wsClient.send(text)
    }

    private fun handleRawMessage(raw: String, socketId: Long) {
        try {
            val element = json.parseToJsonElement(raw)
            if (element.isWelcomeFrame()) {
                // The welcome is always the server's first frame (#168): only now is the
                // connection ready, and only now does a reconnect count as a success (#46).
                // It counts only from the current socket, still not stopped: a frame can sit
                // in the client's buffer while the socket is replaced or the session ends.
                // Nothing reads its clientId/instanceId yet (#30).
                synchronized(stateLock) {
                    if (stopped || socketId != currentSocketId) return
                    _connectionStatus.value = WsConnectionStatus.CONNECTED
                }
                Timber.tag("WS").d("welcome frame received; connection ready")
                reconnectManager.reset()
                return
            }
            val frame = json.decodeFromJsonElement(ServerFrame.serializer(), element)
            val requestId = frame.requestId
            if (requestId != null) {
                val deferred = pendingRequests[requestId]
                if (deferred != null &&
                    (frame is ServerFrame.Response || frame is ServerFrame.Error)
                ) {
                    // Only ack/error frames resolve a pending request. Broadcast frames
                    // (e.g. `message` when the server echoes our requestId back to the
                    // sender) must still be emitted as domain events so the sent message
                    // actually appears in the UI.
                    pendingRequests.remove(requestId)
                    deferred.complete(frame)
                    return
                }
            }
            // Broadcast or uncorrelated frame — convert and emit as a domain event
            val domainEvent = frame.toDomainEvent()
            _events.tryEmit(domainEvent)
        } catch (e: Exception) {
            Timber.tag("WS").e(e, "failed to parse WebSocket frame: %s", raw.take(200))
        }
    }

    private companion object {
        const val NO_SOCKET_ID = 0L
        const val CLOSE_POLICY_VIOLATION = 1008
        const val CLOSE_UNAUTHORIZED = 4401
        const val CLOSE_FORBIDDEN = 4403
    }
}
