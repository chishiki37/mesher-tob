package app.hermes.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.hermes.android.model.Bot
import app.hermes.android.model.ChatRoute
import app.hermes.android.model.ProactiveTask
import app.hermes.android.net.RpcError
import app.hermes.android.vm.AppStore
import app.hermes.android.vm.Machine
import app.hermes.android.vm.pulseDefault
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private data class TaskEntry(val machine: Machine, val owner: Bot, val task: ProactiveTask, val epoch: Int) {
    val id get() = machine.id + ":" + task.id
    val root get() = owner.path.ifEmpty { "~/.hermes" } + "/proactive-tasks"
    val receipt get() = root + "/dismissed/" + task.id + ".json"
    val current get() = machine.isSignedIn && machine.planEpoch == epoch
    val sourceBot get() = machine.bots.firstOrNull { it.name == task.source }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TasksScreen(openMenu: () -> Unit) {
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf(emptyList<TaskEntry>()) }
    var query by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var failures by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    val busy = remember { mutableStateListOf<String>() }
    val dismissed = remember { mutableStateListOf<String>() }
    val key = AppStore.machines.filter { it.isSignedIn }.map { Triple(it.id, it.planEpoch, it.bots.map(Bot::name)) }

    suspend fun refresh() {
        if (loading) return
        loading = true
        try {
            val next = mutableListOf<TaskEntry>()
            var failed = 0
            for (machine in AppStore.machines.filter { it.isSignedIn }) {
                val owner = machine.pulseDefault ?: continue
                val epoch = machine.planEpoch
                val root = owner.path.ifEmpty { "~/.hermes" } + "/proactive-tasks"
                try {
                    val file = machine.readText(root + "/feed.json", owner.name)
                    require(!file.binary && !file.truncated)
                    val rows = mutableListOf<TaskEntry>()
                    val ranked = ProactiveTask.decode(file.text).sortedWith(
                        compareByDescending<ProactiveTask> { it.priority }.thenByDescending { it.created_at }.thenBy { it.id })
                    for (task in ranked) {
                        if (!machine.isSignedIn || machine.planEpoch != epoch || rows.size == 5) break
                        val entry = TaskEntry(machine, owner, task, epoch)
                        try { machine.readText(entry.receipt, owner.name) }
                        catch (e: RpcError) { if (e.code == 404) rows.add(entry) else throw e }
                    }
                    if (machine.isSignedIn && machine.planEpoch == epoch) next += rows
                } catch (e: CancellationException) { throw e }
                catch (e: RpcError) { if (e.code != 404) failed++ }
                catch (e: Exception) { failed++ }
            }
            entries = next.filter { it.current }
            failures = failed
        } finally { loading = false }
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(key, lifecycle) {
        entries = emptyList()
        dismissed.clear()
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) { refresh(); delay(60_000) }
        }
    }
    val visible = entries.filter { it.current && it.id !in dismissed && it.task.expires_at > System.currentTimeMillis() / 1000 }
        .sortedWith(compareByDescending<TaskEntry> { it.task.priority }.thenByDescending { it.task.created_at }.thenBy { it.id })
        .take(5).filter { e -> query.isBlank() || listOf(e.task.title, e.task.reason, e.task.kind, e.task.source, e.machine.label).any { it.contains(query.trim(), true) } }

    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        TopBar("Tasks", titleContent = { MenuTitle("Tasks", openMenu) }) {
            IconButton({ scope.launch { refresh() } }, enabled = !loading) { Icon(Icons.Default.Refresh, "Refresh tasks") }
        }
        PullToRefreshBox(isRefreshing = loading, onRefresh = { scope.launch { refresh() } },
            modifier = Modifier.weight(1f).widthIn(max = Theme.maxContentWidth).fillMaxWidth()) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                item {
                    Text("Suggested for you", style = MaterialTheme.typography.headlineSmall, color = Theme.textPrimary)
                    Spacer(Modifier.height(6.dp))
                    Text("Your bots surface important work. Review a suggestion before starting a chat.", color = Theme.textSecondary)
                }
                error?.let { item { Text(it, color = Theme.danger) } }
                if (failures > 0) item { Text("Couldn't refresh $failures machine(s). Pull to retry.", color = Theme.textSecondary) }
                if (!loading && visible.isEmpty()) item {
                    Text(if (query.isBlank()) "No suggestions yet" else "No matches", style = MaterialTheme.typography.titleMedium, color = Theme.textPrimary)
                    Text(if (query.isBlank()) "Tasks published by your connected Hermes bots will appear here." else "Try a different search.", color = Theme.textSecondary)
                }
                items(visible, key = { it.id }) { entry ->
                    Column(Modifier.fillMaxWidth().background(Theme.surface, RoundedCornerShape(18.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val icon = when (entry.task.kind) {
                                "email" -> Icons.Default.Email
                                "meeting" -> Icons.Default.DateRange
                                "reminder" -> Icons.Default.Notifications
                                "document" -> Icons.Default.Description
                                "goal" -> Icons.Default.Flag
                                else -> Icons.Default.Checklist
                            }
                            Icon(icon, null, tint = Theme.textSecondary)
                            Text(entry.task.kind.replaceFirstChar { it.uppercase() }, color = Theme.textSecondary, style = MaterialTheme.typography.labelMedium)
                            Spacer(Modifier.weight(1f))
                            if (entry.task.priority >= 80) Text("High priority", style = MaterialTheme.typography.labelMedium)
                        }
                        Text(entry.task.title, style = MaterialTheme.typography.titleMedium, color = Theme.textPrimary)
                        Text(entry.task.reason, color = Theme.textSecondary, style = MaterialTheme.typography.bodyMedium)
                        Text((entry.sourceBot?.displayName ?: entry.task.source) + " · " + entry.machine.label, color = Theme.textSecondary, style = MaterialTheme.typography.labelMedium)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Button({
                                val bot = entry.sourceBot
                                if (entry.current && bot != null) {
                                    AppStore.closeChats()
                                    Nav.openRoute(ChatRoute.Side(bot, null, "New chat"))
                                    AppStore.chat?.takeIf { it.bot.id == bot.id }?.draft = entry.task.draft
                                }
                            }, enabled = entry.current && entry.sourceBot != null) { Text("Review in chat") }
                            Spacer(Modifier.weight(1f))
                            OutlinedButton({
                                if (!entry.current || entry.id in busy) return@OutlinedButton
                                busy.add(entry.id)
                                scope.launch {
                                    try {
                                        entry.machine.writeText(entry.receipt, "{\"dismissed\":true}", entry.owner.name)
                                        if (entry.current) { dismissed.add(entry.id); error = null }
                                    } catch (e: CancellationException) { throw e }
                                    catch (e: Exception) { if (entry.current) error = "Couldn't dismiss this task. Try again." }
                                    finally { busy.remove(entry.id) }
                                }
                            }, enabled = entry.id !in busy) { Text("Dismiss") }
                        }
                    }
                }
            }
        }
        HomeDock(query, { query = it }, Nav.Tab.TASKS, "Search tasks")
    }
}
