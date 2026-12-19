package m8.tw.noorkamal.tw

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

data class DashboardChatMessage(
    val sender: String,
    val text: String
)

object DashboardChatBridge {
    private val _coreStatus = MutableStateFlow("TAP TO INITIALIZE")
    val coreStatus = _coreStatus.asStateFlow()

    fun updateCoreStatus(status: String) {
        _coreStatus.value = status
    }


    private val _messages = MutableStateFlow<List<DashboardChatMessage>>(emptyList())
    val messages = _messages.asStateFlow()

    private val _outgoing = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val outgoing = _outgoing.asSharedFlow()

    fun sendUserMessage(text: String) {
        val message = text.trim()
        if (message.isEmpty()) return

        _messages.value = _messages.value + DashboardChatMessage("You", message)
        _outgoing.tryEmit(message)
    }

    fun updateUserTranscript(text: String) {
        updateLatest("You", text)
    }

    fun updateAssistantTranscript(text: String) {
        updateLatest("TW", text)
    }

    private fun updateLatest(sender: String, text: String) {
        val value = text.trim()
        if (value.isEmpty()) return

        val current = _messages.value.toMutableList()
        if (current.lastOrNull()?.sender == sender) {
            current[current.lastIndex] = DashboardChatMessage(sender, value)
        } else {
            current.add(DashboardChatMessage(sender, value))
        }
        _messages.value = current
    }
}
