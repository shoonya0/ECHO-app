package com.shoonya.echo.chat

import com.shoonya.echo.core.data.remote.NetworkModule
import com.shoonya.echo.core.domain.model.SessionEndReason
import com.shoonya.echo.fakes.FakeWebSocketFactory
import com.shoonya.echo.features.chat.data.remote.EchoWebSocketClient
import com.shoonya.echo.features.chat.data.remote.ReconnectManager
import com.shoonya.echo.features.chat.data.repository.WebSocketRepositoryImpl
import com.shoonya.echo.features.chat.domain.model.DomainEvent
import com.shoonya.echo.features.chat.domain.repository.WsConnectionStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import timber.log.Timber

/**
 * Drives the real client, reconnect manager and repository against a fake socket factory;
 * reconnect delays run on the test scheduler's virtual time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WebSocketRepositoryImplTest {

    private val factory = FakeWebSocketFactory()
    private var token: String? = "tok"
    private val client = EchoWebSocketClient(factory, { token }, "ws://test/ws")
    private val reconnectManager = ReconnectManager(client)
    private val endReasons = mutableListOf<SessionEndReason>()
    private val sessionsEnded get() = endReasons.size
    private val sessionEnded = MutableSharedFlow<SessionEndReason>(extraBufferCapacity = 1)

    private fun TestScope.repository() = WebSocketRepositoryImpl(
        client,
        reconnectManager,
        NetworkModule.provideJson(),
        { endReasons += it },
        sessionEnded,
        backgroundScope
    ).also { runCurrent() } // start collecting client events

    private suspend fun WebSocketRepositoryImpl.status() = connectionStatus.first()

    // The server's first frame on every socket; the connection is only ready on it (#46).
    private val welcome =
        """{"type":"response","userId":"u1",
           "data":{"clientId":"cl1","instanceId":"s1","status":"connected"},
           "timestamp":"2026-11-20T10:00:00Z"}"""

    private fun serverSendsWelcome() = factory.last.serverSends(welcome)

    // Longer than the largest backoff (16 s + 1 s jitter). advanceUntilIdle() would not
    // run the reconnect: it ignores work in backgroundScope.
    private fun TestScope.waitOutReconnectDelay() {
        advanceTimeBy(60_000)
        runCurrent()
    }

    // #46: the upgrade alone is not ready — the server's welcome frame is.
    @Test
    fun `connect reports connecting, then connected on the welcome frame`() = runTest {
        val repo = repository()

        repo.connect()
        assertEquals(WsConnectionStatus.CONNECTING, repo.status())

        factory.last.serverOpens()
        runCurrent()
        assertEquals(WsConnectionStatus.CONNECTING, repo.status())

        serverSendsWelcome()
        runCurrent()
        assertEquals(WsConnectionStatus.CONNECTED, repo.status())
        assertEquals(true, repo.isConnected())
    }

    // A second connect() while the first handshake is in flight must keep the socket (and
    // its id) current, or its welcome would be rejected and the status stuck on CONNECTING.
    @Test
    fun `connect while the socket is connecting keeps it ready`() = runTest {
        val repo = repository()
        repo.connect() // socket 1, still connecting
        repo.connect() // the client keeps socket 1; its id must stay current

        factory.last.serverOpens()
        serverSendsWelcome()
        runCurrent()

        assertEquals(1, factory.sockets.size)
        assertEquals(WsConnectionStatus.CONNECTED, repo.status())
    }

    @Test
    fun `connect while connected opens no second socket and stays connected`() = runTest {
        val repo = repository()
        repo.connect()
        factory.last.serverOpens()
        serverSendsWelcome()
        runCurrent()

        repo.connect()
        runCurrent()

        assertEquals(1, factory.sockets.size)
        assertEquals(WsConnectionStatus.CONNECTED, repo.status())
    }

    @Test
    fun `server frames become domain events`() = runTest {
        val repo = repository()
        val events = mutableListOf<DomainEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repo.events.collect { events += it }
        }
        repo.connect()
        factory.last.serverOpens()

        factory.last.serverSends(
            """{"type":"typing","chatId":"c1","userId":"u2","data":{"userId":"u2","isTyping":true}}"""
        )
        runCurrent()

        assertEquals(1, events.size)
    }

    // #30: the server's first frame on every socket; ResponseData can't hold it.
    @Test
    fun `the welcome frame is recognised quietly and later frames still work`() = runTest {
        val errors = mutableListOf<String>()
        val tree = object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                if (priority >= 5) errors += message // 5 = Log.WARN
            }
        }
        Timber.plant(tree)
        try {
            val repo = repository()
            val events = mutableListOf<DomainEvent>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                repo.events.collect { events += it }
            }
            repo.connect()
            factory.last.serverOpens()

            serverSendsWelcome()
            factory.last.serverSends(
                """{"type":"typing","chatId":"c1","userId":"u2","data":{"userId":"u2","isTyping":true}}"""
            )
            runCurrent()

            assertEquals(emptyList<String>(), errors)
            assertEquals(1, events.size)
            assertTrue(events.single() is DomainEvent.TypingUpdate)
        } finally {
            Timber.uproot(tree)
        }
    }

    @Test
    fun `an abnormal close reconnects with a new socket`() = runTest {
        val repo = repository()
        repo.connect()
        factory.last.serverOpens()

        factory.last.serverCloses(1001, "going away")
        runCurrent()
        assertEquals(WsConnectionStatus.DISCONNECTED, repo.status())
        waitOutReconnectDelay()

        assertEquals(2, factory.sockets.size)
    }

    @Test
    fun `a failure reconnects with a new socket`() = runTest {
        val repo = repository()
        repo.connect()

        factory.last.fails()
        waitOutReconnectDelay()

        assertEquals(2, factory.sockets.size)
    }

    @Test
    fun `close 1011 (server could not set up) reconnects`() = runTest {
        val repo = repository()
        repo.connect()
        factory.last.serverOpens()

        factory.last.serverCloses(1011, "try again")
        waitOutReconnectDelay()

        assertEquals(2, factory.sockets.size)
    }

    // Server #76: 4401 (TOKEN_REVOKED, TOKEN_EXPIRED, ACCOUNT_NOT_FOUND) and
    // 4403 (ACCOUNT_BANNED, ACCOUNT_INACTIVE) mean the session is over.
    @Test
    fun `close 4401 ends the session and does not reconnect`() = runTest {
        assertSessionEndsOn(4401, "TOKEN_REVOKED")
    }

    @Test
    fun `close 4403 ends the session and does not reconnect`() = runTest {
        assertSessionEndsOn(4403, "ACCOUNT_BANNED")
    }

    // Follow-up to #20/#23: the close reason says why, so Login can tell the user.
    @Test
    fun `close 4403 ACCOUNT_BANNED ends the session as banned`() = runTest {
        assertSessionEndsOn(4403, "ACCOUNT_BANNED", SessionEndReason.ACCOUNT_BANNED)
    }

    @Test
    fun `close 4403 ACCOUNT_INACTIVE ends the session as inactive`() = runTest {
        assertSessionEndsOn(4403, "ACCOUNT_INACTIVE", SessionEndReason.ACCOUNT_INACTIVE)
    }

    @Test
    fun `close 4401 TOKEN_EXPIRED ends the session as expired`() = runTest {
        assertSessionEndsOn(4401, "TOKEN_EXPIRED", SessionEndReason.EXPIRED)
    }

    // #22: the account was deleted; SessionManager clears its local data on this reason.
    @Test
    fun `close 4401 ACCOUNT_NOT_FOUND ends the session as account not found`() = runTest {
        assertSessionEndsOn(4401, "ACCOUNT_NOT_FOUND", SessionEndReason.ACCOUNT_NOT_FOUND)
    }

    @Test
    fun `close 4403 with an unknown reason ends the session as expired`() = runTest {
        assertSessionEndsOn(4403, "SOMETHING_NEW", SessionEndReason.EXPIRED)
    }

    private suspend fun TestScope.assertSessionEndsOn(
        code: Int,
        reason: String,
        expected: SessionEndReason? = null
    ) {
        val repo = repository()
        repo.connect()
        factory.last.serverOpens()

        factory.last.serverCloses(code, reason)
        runCurrent()
        waitOutReconnectDelay()

        assertEquals(1, factory.sockets.size)
        assertEquals(1, sessionsEnded)
        expected?.let { assertEquals(listOf(it), endReasons) }
        assertEquals(WsConnectionStatus.DISCONNECTED, repo.status())
    }

    // #27: a REST 401/403 ends the session in SessionManager; the open socket must close too.
    @Test
    fun `a session ended elsewhere closes the socket and does not reconnect`() = runTest {
        val repo = repository()
        repo.connect()
        factory.last.serverOpens()
        runCurrent()

        sessionEnded.emit(SessionEndReason.ACCOUNT_INACTIVE)
        runCurrent()
        factory.last.serverAcksClose()
        waitOutReconnectDelay()

        assertEquals(1000, factory.last.closeCode)
        assertEquals(1, factory.sockets.size)
        assertEquals(false, repo.isConnected())
        assertEquals(WsConnectionStatus.DISCONNECTED, repo.status())
    }

    // #26: a rejected upgrade ends the session like 4401/4403, without reconnecting.
    @Test
    fun `handshake 401 ends the session and does not reconnect`() = runTest {
        assertHandshakeEndsSession(401, """{"code":"TOKEN_REVOKED"}""")
    }

    @Test
    fun `handshake 403 ends the session and does not reconnect`() = runTest {
        assertHandshakeEndsSession(403, """{"code":"ACCOUNT_BANNED"}""")
    }

    private suspend fun TestScope.assertHandshakeEndsSession(httpCode: Int, body: String) {
        val repo = repository()
        repo.connect()

        factory.last.serverRejectsUpgrade(httpCode, body)
        runCurrent()
        waitOutReconnectDelay()

        assertEquals(1, factory.sockets.size)
        assertEquals(1, sessionsEnded)
    }

    @Test
    fun `handshake 503 (auth unavailable) reconnects and keeps the session`() = runTest {
        val repo = repository()
        repo.connect()

        factory.last.serverRejectsUpgrade(503, """{"code":"AUTH_UNAVAILABLE"}""")
        waitOutReconnectDelay()

        assertEquals(2, factory.sockets.size)
        assertEquals(0, sessionsEnded)
    }

    @Test
    fun `connect without a token schedules no reconnect`() = runTest {
        token = null
        val repo = repository()

        repo.connect()
        runCurrent()
        token = "tok" // a reconnect, if one were scheduled, would now open a socket
        waitOutReconnectDelay()

        assertEquals(0, factory.sockets.size)
        assertEquals(0, sessionsEnded)
        assertEquals(WsConnectionStatus.FAILED, repo.status())
    }

    @Test
    fun `an abnormal close does not end the session`() = runTest {
        val repo = repository()
        repo.connect()
        factory.last.serverOpens()

        factory.last.serverCloses(1001, "going away")
        waitOutReconnectDelay()

        assertEquals(0, sessionsEnded)
    }

    @Test
    fun `disconnect (logout) does not reconnect`() = runTest {
        val repo = repository()
        repo.connect()
        factory.last.serverOpens()
        runCurrent()

        repo.disconnect()
        factory.last.serverAcksClose()
        waitOutReconnectDelay()

        assertEquals(1, factory.sockets.size)
        assertEquals(1000, factory.last.closeCode)
        assertEquals(WsConnectionStatus.DISCONNECTED, repo.status())
        assertEquals(0, sessionsEnded)
    }

    @Test
    fun `disconnect cancels a reconnect that is already scheduled`() = runTest {
        val repo = repository()
        repo.connect()
        factory.last.fails()
        runCurrent() // reconnect scheduled

        repo.disconnect()
        waitOutReconnectDelay()

        assertEquals(1, factory.sockets.size)
    }

    @Test
    fun `a failure still queued when disconnect runs does not reconnect`() = runTest {
        val repo = repository()
        repo.connect()
        factory.last.fails() // Error queued; the collector has not run yet

        repo.disconnect()
        waitOutReconnectDelay()

        assertEquals(1, factory.sockets.size)
    }

    @Test
    fun `connect after a session-ending close reconnects normally again`() = runTest {
        val repo = repository()
        repo.connect()
        factory.last.serverOpens()
        factory.last.serverCloses(4401, "TOKEN_EXPIRED")
        runCurrent()

        repo.connect() // logged in again
        factory.last.fails()
        waitOutReconnectDelay()

        assertEquals(3, factory.sockets.size)
    }

    @Test
    fun `connect after disconnect opens a new socket`() = runTest {
        val repo = repository()
        repo.connect()
        factory.last.serverOpens()
        repo.disconnect()

        repo.connect()

        assertEquals(2, factory.sockets.size)
    }

    @Test
    fun `reconnect gives up after five attempts`() = runTest {
        val repo = repository()
        repo.connect()

        repeat(10) {
            factory.last.fails()
            waitOutReconnectDelay()
        }

        assertEquals(6, factory.sockets.size) // the first socket + 5 retries
    }

    // #46: close 1008 means another connection of this account won the slot. A normal 1 s
    // backoff would only race the old socket, so retry on the longer connection-limit delay.
    @Test
    fun `close 1008 backs off longer than a normal failure`() = runTest {
        val repo = repository()
        repo.connect()
        factory.last.serverOpens()
        serverSendsWelcome()
        runCurrent()

        factory.last.serverCloses(1008, "another connection won")
        runCurrent()
        assertEquals(WsConnectionStatus.DISCONNECTED, repo.status())

        advanceTimeBy(5_000) // a normal reconnect would already have fired by now
        runCurrent()
        assertEquals(1, factory.sockets.size)

        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(2, factory.sockets.size)
        assertEquals(0, sessionsEnded)
    }

    // #46: handshake 429 — the account already holds the server's five connections.
    @Test
    fun `handshake 429 backs off longer than a normal failure`() = runTest {
        val repo = repository()
        repo.connect()

        factory.last.serverRejectsUpgrade(429, "Too many connections")
        runCurrent()

        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(1, factory.sockets.size)

        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(2, factory.sockets.size)
        assertEquals(0, sessionsEnded)
    }

    // The welcome frame proves the retry worked, so the retry counter resets (#46).
    @Test
    fun `a reconnect that reaches the welcome frame resets the retry budget`() = runTest {
        val repo = repository()
        repo.connect()
        factory.last.serverRejectsUpgrade(429, "Too many connections")
        advanceTimeBy(60_000)
        runCurrent()

        factory.last.serverOpens()
        serverSendsWelcome()
        runCurrent()

        // Five normal failures after the reset mean five retries, not four.
        repeat(5) {
            factory.last.fails()
            waitOutReconnectDelay()
        }

        assertEquals(7, factory.sockets.size) // 1 + the 429 retry + 5 normal retries
    }

    // #46: a welcome queued for a socket that has since been replaced must not report the
    // new one as ready. Opened(1) is still queued too, so it must not re-arm socket 1 either.
    @Test
    fun `a welcome from a replaced socket does not report connected`() = runTest {
        val repo = repository()
        repo.connect()
        factory.sockets[0].serverOpens() // Opened(1) queued, not processed
        factory.sockets[0].serverSends(welcome) // welcome(1) queued behind it

        repo.disconnect() // app-initiated, so no Disconnected event is queued
        repo.connect() // socket 2 opens before the queue is drained

        runCurrent()
        assertEquals(2, factory.sockets.size)
        assertEquals(WsConnectionStatus.CONNECTING, repo.status())

        factory.last.serverOpens()
        serverSendsWelcome()
        runCurrent()
        assertEquals(WsConnectionStatus.CONNECTED, repo.status())
    }

    // #46: connect() during a backoff must not race it — that would burn a retry each time
    // a chat screen opens and could reach FAILED long before the five slow attempts did.
    @Test
    fun `connect during a connection-limit backoff opens no socket`() = runTest {
        val repo = repository()
        repo.connect()
        factory.last.serverRejectsUpgrade(429, "Too many connections")
        runCurrent()

        repo.connect() // e.g. opening a chat screen while the server asked us to wait
        runCurrent()
        assertEquals(1, factory.sockets.size)

        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(2, factory.sockets.size)
    }

    @Test
    fun `connect during a scheduled reconnect waits for it`() = runTest {
        val repo = repository()
        repo.connect()
        factory.last.fails()
        runCurrent()

        repo.connect()
        runCurrent()
        assertEquals(1, factory.sockets.size)

        waitOutReconnectDelay()
        assertEquals(2, factory.sockets.size)
    }

    // The welcome can be buffered when the user logs out before the collector runs; it must
    // not report a connection that was closed on purpose.
    @Test
    fun `a welcome frame queued before disconnect does not report connected`() = runTest {
        val repo = repository()
        repo.connect()
        factory.last.serverOpens()
        factory.last.serverSends(welcome) // queued: the repository's collector has not run
        repo.disconnect()

        runCurrent()

        assertEquals(WsConnectionStatus.DISCONNECTED, repo.status())
        assertEquals(false, repo.isConnected())
    }

    // #25: the reconnect manager reports giving up on its own flow.
    @Test
    fun `status becomes failed once the reconnect retries run out`() = runTest {
        val repo = repository()
        repo.connect()

        repeat(6) {
            factory.last.fails()
            waitOutReconnectDelay()
        }

        assertEquals(WsConnectionStatus.FAILED, repo.status())
    }

    @Test
    fun `connect after the retries ran out connects again`() = runTest {
        val repo = repository()
        repo.connect()
        repeat(6) {
            factory.last.fails()
            waitOutReconnectDelay()
        }

        repo.connect()
        factory.last.serverOpens()
        serverSendsWelcome()
        runCurrent()

        assertEquals(WsConnectionStatus.CONNECTED, repo.status())
    }
}
