package app.hermes.android.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hermes.android.core.Haptics
import app.hermes.android.model.Bot
import app.hermes.android.model.Routine
import app.hermes.android.vm.AppStore
import kotlinx.coroutines.launch

/** A bot's Routines: its Hermes cron jobs. Long-press a routine to delete it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RoutinesScreen(bot: Bot) {
    val scope = rememberCoroutineScope()
    val machine = AppStore.machine(bot.machineID)
    var routines by remember { mutableStateOf<List<Routine>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf<Routine?>(null) }

    suspend fun load() {
        loading = true
        try { routines = machine?.routines(bot).orEmpty(); error = null } catch (e: Exception) { error = e.message }
        loading = false
    }
    LaunchedEffect(bot.id) { load() }

    OverlayScreen("Routines", closeIsBack = false, actions = {
        IconButton({ Nav.push("new-routine") { NewRoutineScreen(bot) { scope.launch { load() } } } }) {
            Icon(Icons.Default.Add, "New routine", tint = Theme.textPrimary)
        }
    }) {
        LazyColumn {
            if (loading && routines.isEmpty()) item { Box(Modifier.fillMaxWidth().padding(30.dp), contentAlignment = Alignment.Center) { Spinner() } }
            else if (routines.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Default.Schedule, null, tint = Theme.textTertiary, modifier = Modifier.size(36.dp))
                    Text("No routines yet", color = Theme.textPrimary, fontWeight = FontWeight.SemiBold)
                    Text("Routines run ${bot.displayName} on a schedule, like a morning briefing or a weekly report.",
                        color = Theme.textSecondary, fontSize = 13.sp, textAlign = TextAlign.Center)
                }
            }
            items(routines, key = { it.id }) { r ->
                Row(Modifier.fillMaxWidth().combinedClickable(onClick = {}, onLongClick = { Haptics.tap(); confirmDelete = r })
                    .padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(r.name.ifEmpty { r.prompt }, color = Theme.textPrimary, fontWeight = FontWeight.Medium, maxLines = 2)
                        Text(r.schedule, color = Theme.textSecondary, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                        if (r.enabled && r.nextRun != null) Text("Next: ${r.nextRun}", color = Theme.textTertiary, fontSize = 12.sp)
                        if (r.lastStatus != null && r.lastStatus != "ok") Text("Last run: ${r.lastStatus}", color = Theme.danger, fontSize = 12.sp)
                    }
                    Switch(r.enabled, { on ->
                        scope.launch {
                            try { machine?.setRoutine(r, on, bot); Haptics.tap() } catch (e: Exception) { error = e.message }
                            load()
                        }
                    }, colors = SwitchDefaults.colors(checkedTrackColor = Theme.success, checkedThumbColor = Color.White))
                }
            }
            item {
                if (routines.isNotEmpty()) Text("Long-press a routine to delete it.", color = Theme.textTertiary, fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                ErrorText(error)
            }
        }
    }
    confirmDelete?.let { r ->
        ConfirmDialog("Delete “${r.name.ifEmpty { r.prompt.take(40) }}”?", null, "Delete",
            onConfirm = { scope.launch { try { machine?.removeRoutine(r, bot) } catch (e: Exception) { error = e.message }; load() } },
            onDismiss = { confirmDelete = null })
    }
}

@Composable
private fun NewRoutineScreen(bot: Bot, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var schedule by remember { mutableStateOf("every day at 8am") }
    var prompt by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    OverlayScreen("New routine", closeIsBack = false, actions = {
        TextButton(enabled = prompt.isNotEmpty() && schedule.isNotEmpty() && !busy, onClick = {
            scope.launch {
                busy = true
                try {
                    AppStore.machine(bot.machineID)?.addRoutine(bot, name.ifEmpty { prompt.take(40) }, schedule, prompt)
                    onDone(); Haptics.success(); Nav.pop()
                } catch (e: Exception) { error = e.message } finally { busy = false }
            }
        }) { if (busy) Spinner(18.dp) else Text("Add", color = Theme.textPrimary, fontWeight = FontWeight.SemiBold) }
    }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("What should ${bot.displayName} do?", color = Theme.textSecondary, fontSize = 13.sp)
            Field(prompt, { prompt = it }, "Summarise my unread email and today's calendar", singleLine = false, minLines = 3)
            Field(name, { name = it }, "Name")
            Field(schedule, { schedule = it }, "Schedule")
            Text("Plain words (\"every weekday at 9am\", \"every 2h\") or cron (\"0 9 * * 1-5\").", color = Theme.textTertiary, fontSize = 12.sp)
            ErrorText(error)
        }
    }
}
