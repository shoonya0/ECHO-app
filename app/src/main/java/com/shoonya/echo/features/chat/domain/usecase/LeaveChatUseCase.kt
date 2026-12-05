package com.shoonya.echo.features.chat.domain.usecase

import com.shoonya.echo.features.chat.domain.model.WebSocketCommand
import com.shoonya.echo.features.chat.domain.repository.WebSocketRepository
import javax.inject.Inject

class LeaveChatUseCase @Inject constructor(private val wsRepository: WebSocketRepository) {
    /**
     * Not `suspend`: the send is fire-and-forget, so a caller that is being torn down
     * (the chat screen's `onCleared`) can still deliver it. A coroutine launched from
     * `viewModelScope` there would be cancelled before it ran (#51).
     */
    operator fun invoke(chatId: String): Result<Unit> {
        val command = WebSocketCommand.LeaveChat(chatId = chatId)
        wsRepository.sendRaw(command)
        return Result.success(Unit)
    }
}
