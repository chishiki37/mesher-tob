package app.hermes.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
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
    var hiddenIdeas by remember { mutableStateOf(loadHiddenIdeas()) }
    val ideas = StarterIdea.all.filter { it.id !in hiddenIdeas &&
        (query.isBlank() || it.title.contains(query.trim(), true) || it.detail.contains(query.trim(), true)) }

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
                    if (query.isBlank()) Text("No suggestions yet. Tasks your Hermes bots publish will appear here.", color = Theme.textSecondary)
                    else if (ideas.isEmpty()) {
                        Text("No matches", style = MaterialTheme.typography.titleMedium, color = Theme.textPrimary)
                        Text("Try a different search.", color = Theme.textSecondary)
                    }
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
                if (ideas.isNotEmpty()) item {
                    Text("Ideas", style = MaterialTheme.typography.titleLarge, color = Theme.textPrimary, modifier = Modifier.padding(top = 8.dp))
                    Text("Things to try with Hermes.", color = Theme.textSecondary)
                }
                items(ideas, key = { "idea-" + it.id }) { idea ->
                    Column(Modifier.fillMaxWidth().background(Theme.surface, RoundedCornerShape(18.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(idea.icon, style = MaterialTheme.typography.headlineSmall)
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(idea.title, style = MaterialTheme.typography.titleMedium, color = Theme.textPrimary)
                                Text(idea.detail, color = Theme.textSecondary, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Button({ Nav.push("idea-" + idea.id) { StarterIdeaScreen(idea) } },
                                enabled = AppStore.machines.any { it.isSignedIn }) { Text(idea.actionLabel) }
                            Spacer(Modifier.weight(1f))
                            OutlinedButton({ hiddenIdeas = hiddenIdeas + idea.id; saveHiddenIdeas(hiddenIdeas) }) { Text("Hide") }
                        }
                    }
                }
                if (hiddenIdeas.isNotEmpty() && query.isBlank()) item {
                    TextButton({ hiddenIdeas = emptySet(); saveHiddenIdeas(hiddenIdeas) }) {
                        Text("Show ${hiddenIdeas.size} hidden idea" + (if (hiddenIdeas.size == 1) "" else "s"), color = Theme.textSecondary)
                    }
                }
            }
        }
        HomeDock(query, { query = it }, Nav.Tab.TASKS, "Search tasks")
    }
}

/**
 * Built-in starter ideas, after Mazin's Muse-style Ideas feed (mazinb/mesher-tob 3967d4a): the ones that
 * work on any Hermes machine. Chat ideas only fill in a draft; nothing is sent until you send it.
 */
data class StarterIdea(
    val id: String, val icon: String, val title: String, val detail: String,
    val questions: List<Question> = emptyList(), val actionLabel: String,
    /** "spaces", "new-bot", or a chat prompt. */
    val action: String,
) {
    /** [options] empty: a text answer. */
    data class Question(val id: String, val label: String, val placeholder: String = "", val options: List<String> = emptyList())

    val needsBot get() = action != "spaces" && action != "new-bot"
    /** Make a new Bot asks for a machine; every other idea asks which bot does it. */
    val picksMachine get() = action == "new-bot"

    fun draft(answers: Map<String, String>): String =
        (listOf(action) + questions.mapNotNull { q -> answers[q.id]?.trim()?.takeIf { it.isNotEmpty() }?.let { "- ${q.label} $it" } })
            .joinToString("\n")

    companion object {
        val all = listOf(
            StarterIdea("space", "🗂️", "Create a Space", "Follow a topic or project with its own researched updates and reading list.",
                actionLabel = "Open Spaces", action = "spaces"),
            StarterIdea("bot", "🤖", "Make a new Bot", "Spin up a focused assistant with its own personality, memory, routines and model.",
                listOf(Question("role", "What should this bot handle?", "e.g. Research scout, travel planner")),
                actionLabel = "Design new Bot", action = "new-bot"),
            StarterIdea("web-artifact", "🌐", "Create a web artifact",
                "Have Hermes build an interactive page, calculator or mini dashboard you can preview and share.",
                listOf(Question("kind", "What kind of web artifact?", options = listOf("Interactive dashboard", "Calculator / tool", "One-page brief", "Prototype UI")),
                    Question("topic", "Topic or data:", "e.g. Portfolio allocation, sprint tracker")),
                actionLabel = "Build web artifact", action = "Build an interactive web artifact for me:"),
            StarterIdea("scheduled-task", "⏰", "Create a scheduled task",
                "A morning briefing, price watch or background check that reports back only when something changes.",
                listOf(Question("what", "What should run on schedule?", "e.g. Weekday 8 AM calendar & weather brief"),
                    Question("when", "Schedule:", options = listOf("Every morning", "Weekdays", "Weekly", "Hourly"))),
                actionLabel = "Create scheduled task", action = "Set up a recurring scheduled task for me:"),
            StarterIdea("a2a", "🔗", "Set up A2A messaging", "Let Hermes delegate work or exchange updates with another agent.",
                listOf(Question("target", "Target agent or endpoint:", "e.g. Finance advisor, or a URL"),
                    Question("goal", "Goal:", options = listOf("Run handshake test", "Set up recurring handoff", "Inspect connected agents"))),
                actionLabel = "Test A2A messaging", action = "Help me set up and test A2A messaging with another agent:"),
        )
    }
}

private val ideaPrefs get() = app.hermes.android.core.AppContext.app.getSharedPreferences("hermes", android.content.Context.MODE_PRIVATE)
private fun loadHiddenIdeas(): Set<String> = ideaPrefs.getStringSet("hiddenStarterIdeas", emptySet()).orEmpty().toSet()
private fun saveHiddenIdeas(ids: Set<String>) { ideaPrefs.edit().putStringSet("hiddenStarterIdeas", ids).apply() }

/** The bot that answers an idea's chat: the default bot of the first signed-in machine. */
private fun ideaBot(): Bot? = AppStore.machines.firstOrNull { it.isSignedIn }?.pulseDefault

private fun runStarterIdea(idea: StarterIdea, answers: Map<String, String>, botID: String?, machineID: String?) {
    val chosen = botID?.let { id -> AppStore.machines.filter { it.isSignedIn }.flatMap { it.bots }.firstOrNull { it.id == id } } ?: ideaBot()
    when (idea.action) {
        "spaces" -> showHub("Spaces", chosen?.id)
        "new-bot" -> Nav.push("new-bot") { NewBotScreen(answers["role"].orEmpty(), machineID) }
        else -> {
            val bot = chosen ?: return
            AppStore.closeChats()
            Nav.openRoute(ChatRoute.Side(bot, null, "New chat"))
            AppStore.chat?.takeIf { it.bot.id == bot.id }?.draft = idea.draft(answers)
        }
    }
}

/** An idea's questions, then its action. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun StarterIdeaScreen(idea: StarterIdea) {
    val answers = remember { mutableStateMapOf<String, String>().apply { idea.questions.filter { it.options.isNotEmpty() }.forEach { put(it.id, it.options[0]) } } }
    val machines = AppStore.machines.filter { it.isSignedIn }
    var botID by remember { mutableStateOf(ideaBot()?.id ?: machines.flatMap { it.bots }.firstOrNull()?.id) }
    var machineID by remember { mutableStateOf((machines.firstOrNull { it.isConnected } ?: machines.firstOrNull())?.id) }
    OverlayScreen(idea.icon + " " + idea.title) {
        Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(idea.detail, color = Theme.textSecondary)
            Text("Who does it", color = Theme.textPrimary, style = MaterialTheme.typography.titleSmall)
            if (idea.picksMachine) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (m in machines) FilterChip(machineID == m.id, { machineID = m.id }, { Text(m.label) })
            } else for (m in machines) {
                if (machines.size > 1) Text(m.label, color = Theme.textTertiary, style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (b in m.bots) FilterChip(botID == b.id, { botID = b.id }, { Text(b.displayName) },
                        leadingIcon = { BotAvatar(b, 18.dp) })
                }
            }
            for (q in idea.questions) {
                Text(q.label, color = Theme.textPrimary, style = MaterialTheme.typography.titleSmall)
                if (q.options.isEmpty()) Field(answers[q.id].orEmpty(), { answers[q.id] = it }, q.placeholder, singleLine = false, minLines = 2)
                else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (o in q.options) FilterChip(answers[q.id] == o, { answers[q.id] = o }, { Text(o) })
                }
            }
            Button({ Nav.pop(); runStarterIdea(idea, answers.toMap(), botID, machineID) }, Modifier.fillMaxWidth(),
                enabled = if (idea.picksMachine) machineID != null else botID != null) { Text(idea.actionLabel) }
            if (idea.needsBot) Text("Opens a chat with a draft you can edit. Nothing is sent until you send it.",
                color = Theme.textTertiary, style = MaterialTheme.typography.bodySmall)
        }
    }
}
