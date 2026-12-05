package com.shoonya.echo.ui

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.junit4.createComposeRule
import com.shoonya.echo.core.domain.UserIdProvider
import com.shoonya.echo.core.theme.EchoTheme
import com.shoonya.echo.features.chat.domain.model.Chat
import com.shoonya.echo.features.chat.domain.model.ChatSettings
import com.shoonya.echo.features.chat.domain.model.ChatType
import com.shoonya.echo.features.chat.domain.model.DomainEvent
import com.shoonya.echo.features.chat.domain.model.Message
import com.shoonya.echo.features.chat.domain.model.MessagePage
import com.shoonya.echo.features.chat.domain.model.ServerFrame
import com.shoonya.echo.features.chat.domain.model.WebSocketCommand
import com.shoonya.echo.features.chat.domain.repository.ChatRepository
import com.shoonya.echo.features.chat.domain.repository.WebSocketRepository
import com.shoonya.echo.features.chat.domain.repository.WsConnectionStatus
import com.shoonya.echo.features.chat.domain.usecase.CreateDirectChatUseCase
import com.shoonya.echo.features.chat.domain.usecase.GetChatListUseCase
import com.shoonya.echo.features.chat.presentation.chatlist.ChatListScreen
import com.shoonya.echo.features.chat.presentation.chatlist.ChatListViewModel
import java.time.Instant
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * Issue #49: `ChatListScreen` and `HomeScreen` both collected `ChatListViewModel.events`, so a
 * `NavigateToChat` was turned into a navigation twice (once by the screen's `onChatClicked`,
 * once by the host's own collector). The host owns the events; the screen must not consume them.
 */
class ChatListEventOwnershipTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun navigateToChat_isHandledByTheHostOnly_notTwiceByTheScreen() {
        val viewModel = ChatListViewModel(
            getChatListUseCase = GetChatListUseCase(FakeChatRepository()),
            createDirectChatUseCase = CreateDirectChatUseCase(FakeChatRepository()),
            wsRepository = FakeWebSocketRepository(),
            userIdProvider = object : UserIdProvider {
                override fun getUserId(): String = "me"
            }
        )

        var screenNavigations = 0
        var hostNavigations = 0

        composeTestRule.setContent {
            EchoTheme {
                ChatListScreen(
                    contactIds = emptyList(),
                    viewModel = viewModel,
                    onChatClicked = { screenNavigations++ }
                )
                // Stands in for HomeScreen, the single owner of chat-list events.
                LaunchedEffect(Unit) {
                    viewModel.events.collect { hostNavigations++ }
                }
            }
        }

        composeTestRule.runOnIdle { viewModel.createDirectChat("bob") }
        composeTestRule.waitUntil(timeoutMillis = 5_000) { hostNavigations > 0 }

        composeTestRule.runOnIdle {
            assertEquals(1, hostNavigations)
            assertEquals(0, screenNavigations)
        }
    }

    private class FakeChatRepository : ChatRepository {
        override suspend fun getChatList(contactIds: List<String>): Result<List<Chat>> =
            Result.success(emptyList())

        override suspend fun getChat(chatId: String): Result<Chat> =
            Result.failure(Exception("not used"))

        override suspend fun createDirectChat(targetUserId: String): Result<Chat> =
            Result.success(sampleChat)

        override suspend fun getChatMessages(
            chatId: String,
            limit: Int,
            before: String?
        ): Result<MessagePage> = Result.failure(Exception("not used"))

        override suspend fun sendMessage(
            chatId: String,
            content: String,
            messageType: String
        ): Result<Message> = Result.failure(Exception("not used"))

        override suspend fun getLatestMessage(chatId: String): Result<Message?> =
            Result.success(null)
    }

    private class FakeWebSocketRepository : WebSocketRepository {
        override val events = MutableSharedFlow<DomainEvent>()
        override val connectionStatus = MutableSharedFlow<WsConnectionStatus>()

        override suspend fun connect() = Unit
        override suspend fun disconnect() = Unit
        override fun isConnected(): Boolean = false
        override suspend fun send(command: WebSocketCommand): Result<ServerFrame> =
            Result.failure(Exception("not used"))

        override fun sendRaw(command: WebSocketCommand): Boolean = false
    }

    private companion object {
        val sampleChat = Chat(
            id = "chat_1",
            type = ChatType.DIRECT,
            name = "Bob",
            description = "",
            avatar = "",
            participants = emptyList(),
            ownerId = null,
            participantCount = 2,
            messageCount = 0,
            unreadCount = 0,
            lastMessage = null,
            settings = ChatSettings(),
            createdAt = Instant.now(),
            updatedAt = null
        )
    }
}
