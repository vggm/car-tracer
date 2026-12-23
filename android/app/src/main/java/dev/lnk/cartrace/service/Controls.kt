package dev.lnk.cartrace.service

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/** UI -> service commands. In-process only: no broadcast, no exported component. */
object Controls {
    sealed interface Command {
        data object RECONNECT_OBD : Command
        data object RETRY_UPLOAD : Command
        data class ReadDtc(val id: String) : Command
        data class ClearDtc(val id: String) : Command
    }

    private val _commands = MutableSharedFlow<Command>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val commands: SharedFlow<Command> = _commands

    fun reconnectObd() { _commands.tryEmit(Command.RECONNECT_OBD) }
    fun retryUpload() { _commands.tryEmit(Command.RETRY_UPLOAD) }
    fun readDtc(id: String) { _commands.tryEmit(Command.ReadDtc(id)) }
    fun clearDtc(id: String) { _commands.tryEmit(Command.ClearDtc(id)) }
}
