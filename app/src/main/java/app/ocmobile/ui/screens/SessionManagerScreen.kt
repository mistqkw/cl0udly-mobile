package app.ocmobile.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ocmobile.Graph
import app.ocmobile.runtime.RuntimeState
import app.ocmobile.ui.Nav
import app.ocmobile.ui.components.Ico
import app.ocmobile.ui.components.IconBtn
import app.ocmobile.ui.components.SectionLabel
import app.ocmobile.ui.components.SmallButton
import app.ocmobile.ui.components.TopBar
import app.ocmobile.ui.components.Txt
import app.ocmobile.ui.theme.Ic
import app.ocmobile.ui.theme.Oc
import app.ocmobile.ui.theme.screenBackdrop

/** Shows the always-on main server and the chats that currently have a running agent. */
@Composable
fun SessionManagerScreen(nav: Nav) {
    val c = Oc.c
    val sessions by Graph.serverPool.sessions.collectAsState()
    val rt by Graph.runtime.state.collectAsState()

    Column(Modifier.fillMaxSize().screenBackdrop("SessionManager")) {
        TopBar("Session Manager", left = { IconBtn(Ic.Back, { nav.pop() }) })

        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).navigationBarsPadding()
                .padding(horizontal = 16.dp).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Txt("All chats share one local server. Files stay isolated per chat.", size = 14.sp, color = c.textDim)

            SectionLabel("Main server")
            ServerCard(
                title = "Main",
                subtitle = "Always on · port ${Graph.serverPool.mainPort}",
                status = when (rt) {
                    is RuntimeState.Running -> "Running"
                    is RuntimeState.Starting -> "Starting…"
                    is RuntimeState.Installing -> "Installing…"
                    is RuntimeState.Crashed -> "Restarting…"
                    else -> "Stopped"
                },
                running = rt is RuntimeState.Running,
                detail = "Handles every chat. Cannot be terminated.",
                actionLabel = null,
                onAction = null,
                terminateLabel = null,
                onTerminate = null,
            )

            SectionLabel(if (sessions.isEmpty()) "Active chat agents (none)" else "Active chat agents (${sessions.size})")
            sessions.forEach { s ->
                ServerCard(
                    title = s.title,
                    subtitle = s.sessionId.take(18),
                    status = when {
                        s.busy && s.viewed -> "Working · open in chat"
                        s.busy -> "Working in background"
                        else -> "Chat is open"
                    },
                    running = true,
                    detail = if (s.busy) "Agent running" else "Idle",
                    actionLabel = "Open chat",
                    onAction = { nav.openChat(s.sessionId) },
                    terminateLabel = if (s.busy) "Stop agent" else null,
                    onTerminate = { Graph.serverPool.terminate(s.sessionId) },
                )
            }
        }
    }
}

@Composable
private fun ServerCard(
    title: String,
    subtitle: String,
    status: String,
    running: Boolean,
    detail: String,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    terminateLabel: String?,
    onTerminate: (() -> Unit)?,
) {
    val c = Oc.c
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(c.surface).padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Ico(Ic.Server, tint = if (running) c.ok else c.textDim, size = 20.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Txt(title, size = 16.sp, weight = FontWeight.SemiBold, maxLines = 1)
                Txt(subtitle, size = 12.sp, color = c.textDim, maxLines = 1)
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt(status, size = 13.sp, color = if (running) c.ok else c.textDim)
            Spacer(Modifier.width(8.dp))
            Txt("·", size = 13.sp, color = c.textDim)
            Spacer(Modifier.width(8.dp))
            Txt(detail, size = 13.sp, color = c.textDim)
        }
        val hasAction = actionLabel != null || terminateLabel != null
        if (hasAction) {
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (actionLabel != null && onAction != null) SmallButton(actionLabel, onAction, filled = true)
                if (terminateLabel != null && onTerminate != null) SmallButton(terminateLabel, onTerminate, danger = true)
            }
        }
    }
}
