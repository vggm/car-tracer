package dev.lnk.cartrace.service

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/** UI -> service commands. In-process only: no broadcast, no exported component. */
object Controls {
    enum class Command { RECONNECT_OBD, RETRY_UPLOAD }

    private val _commands = MutableSharedFlow<Command>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val commands: SharedFlow<Command> = _commands

    fun reconnectObd() { _commands.tryEmit(Command.RECONNECT_OBD) }
    fun retryUpload() { _commands.tryEmit(Command.RETRY_UPLOAD) }
}
