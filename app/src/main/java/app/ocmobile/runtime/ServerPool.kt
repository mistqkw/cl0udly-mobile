package app.ocmobile.runtime

import app.ocmobile.Graph
import app.ocmobile.api.OpenCodeApi
import app.ocmobile.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Tracks active chat agents for the Session Manager UI.
 *
 * There is a single local OpenCode server shared by all chats. Chats do not get their own proot;
 * file isolation is done with a per-chat vault that is only exposed inside the rootfs while that
 * chat is active. This class just tracks which chats have running agents so they can be shown,
 * opened, or aborted from the manager.
 */
class ServerPool(
    private val app: android.app.Application,
    private val base: RuntimePaths,
    private val prefs: Prefs,
    private val scope: CoroutineScope,
) {
    data class SessionInfo(
        val sessionId: String,
        val title: String,
        val busy: Boolean,
        val viewed: Boolean,
    )

    private val _sessions = MutableStateFlow<List<SessionInfo>>(emptyList())
    val sessions: StateFlow<List<SessionInfo>> = _sessions

    /** Ports is always empty: there is only the main server. Kept so API routing stays a no-op. */
    val ports = MutableStateFlow<Map<String, Int>>(emptyMap())
    fun portFor(sessionId: String?): Int? = null

    val mainPort: Int get() = prefs.serverPort.toIntOrNull() ?: 4096

    fun startReaper(busy: (String) -> Boolean, viewing: (String) -> Boolean) {
        scope.launch(Dispatchers.IO) {
            while (true) {
                val sessions = Graph.chats.allSessions.value.values
                    .filter { it.parentID == null }
                    .filter { busy(it.id) || viewing(it.id) }
                    .map { s ->
                        SessionInfo(
                            sessionId = s.id,
                            title = s.displayTitle.takeIf { it.isNotBlank() } ?: s.title.ifBlank { s.id },
                            busy = busy(s.id),
                            viewed = viewing(s.id),
                        )
                    }
                _sessions.value = sessions
                delay(1_000)
            }
        }
    }

    /** Abort the agent working in this chat. The chat itself stays. */
    fun terminate(sessionId: String) {
        scope.launch(Dispatchers.IO) { runCatching { Graph.api.abort(sessionId, Graph.chats.session(sessionId)?.directory) } }
    }

    fun remove(sessionId: String) = Unit
    fun stopAll() = Unit
}

/** Removes a chat's isolated files from disk. */
object ChatServerCleanup {
    fun delete(app: android.app.Application, base: RuntimePaths, sessionId: String) {
        runCatching {
            java.io.File(base.rootfs.parentFile, "uploadvault/${sessionId.replace(Regex("[^a-zA-Z0-9_-]"), "_")}").deleteRecursively()
        }
    }
}
