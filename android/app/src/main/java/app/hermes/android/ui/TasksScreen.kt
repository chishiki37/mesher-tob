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
import app.hermes.android.model.MachineFile
import app.hermes.android.model.ChatRoute
import app.hermes.android.model.ProactiveTask
import app.hermes.android.model.Routine
import app.hermes.android.model.SuggestionFrequency
import app.hermes.android.model.SuggestionMachines
import app.hermes.android.model.SuggestionOptions
import app.hermes.android.model.SuggestionRun
import app.hermes.android.model.SuggestionPublisher
import app.hermes.android.model.SuggestionRoutine
import app.hermes.android.model.SuggestionSetting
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
    // Each machine says whether suggestions are on; the dropdown is a view filter and never changes setup.
    val picks = SuggestionSetup.picks
    val signedIn = AppStore.machines.filter { it.isSignedIn }
    val known = signedIn.map { it.id }
    val configured = signedIn.filter { picks.isOn(it.id) }
    val shown = picks.shown(known).toSet()
    val filtered = picks.isFiltered(known)
    var machineMenu by remember { mutableStateOf(false) }
    val chooseMachines = { Nav.push("suggestion-machines") { SuggestionMachinesScreen() } }
    val key = signedIn.map { Triple(it.id, it.planEpoch, it.bots.map(Bot::name)) }

    suspend fun refresh() {
        if (loading) return
        loading = true
        try {
            val next = mutableListOf<TaskEntry>()
            var failed = 0
            // Each machine says whether suggestions are on. Only those feeds are read.
            SuggestionSetup.loadAll(AppStore.machines.filter { it.isSignedIn })
            for (machine in AppStore.machines.filter { it.isSignedIn && SuggestionSetup.status[it.id] == SuggestionSetup.Status.ON }) {
                val owner = machine.pulseDefault ?: continue
                SuggestionSetup.loadRun(machine)
                // A check started from Options: see whether it is still waiting to start.
                if (machine.id in SuggestionSetup.queued) SuggestionSetup.loadRoutine(machine)
                val epoch = machine.planEpoch
                val root = owner.path.ifEmpty { "~/.hermes" } + "/proactive-tasks"
                try {
                    val file = machine.readText(root + "/feed.json", owner.name)
                    require(!file.binary && !file.truncated)
                    if (SuggestionSetting.feedHonoursSwitch(file.text)) SuggestionSetup.outdated.remove(machine.id)
                    else if (machine.id !in SuggestionSetup.outdated) SuggestionSetup.outdated.add(machine.id)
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
    // A machine was just turned on or off: read again.
    LaunchedEffect(SuggestionSetup.changes) { if (SuggestionSetup.changes > 0) refresh() }
    val visible = entries.filter { it.current && it.machine.id in shown && it.id !in dismissed && it.task.expires_at > System.currentTimeMillis() / 1000 }
        // What a machine now leaves out is hidden here too, until its publisher drops it from the feed.
        .filter { SuggestionSetup.options[it.machine.id]?.hides(it.task.kind, it.task.source) != true }
        .sortedWith(compareByDescending<TaskEntry> { it.task.priority }.thenByDescending { it.task.created_at }.thenBy { it.id })
        .take(5).filter { e -> query.isBlank() || listOf(e.task.title, e.task.reason, e.task.kind, e.task.source, e.machine.label).any { it.contains(query.trim(), true) } }
    var hiddenIdeas by remember { mutableStateOf(loadHiddenIdeas()) }
    val ideas = StarterIdea.all.filter { it.id !in hiddenIdeas &&
        (query.isBlank() || it.title.contains(query.trim(), true) || it.detail.contains(query.trim(), true)) }

    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        TopBar("Suggestions", titleContent = { MenuTitle("Suggestions", openMenu) }) {
            IconButton({ scope.launch { refresh() } }, enabled = !loading) { Icon(Icons.Default.Refresh, "Reload the list") }
        }
        PullToRefreshBox(isRefreshing = loading, onRefresh = { scope.launch { refresh() } },
            modifier = Modifier.weight(1f).widthIn(max = Theme.maxContentWidth).fillMaxWidth()) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                item {
                    Text("Suggested for you", style = MaterialTheme.typography.headlineSmall, color = Theme.textPrimary)
                    Spacer(Modifier.height(6.dp))
                    when {
                        signedIn.isEmpty() -> Text("Connect a machine to see suggestions from its bots.", color = Theme.textSecondary)
                        configured.isNotEmpty() -> {
                            Text("Your bots surface important work. Review a suggestion before starting a chat.", color = Theme.textSecondary)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                // "All machines" by default. Ticking and unticking changes this list only.
                                if (configured.size > 1) Box {
                                    TextButton({ machineMenu = true }) {
                                        Text(picks.filterLabel(known) { id -> configured.firstOrNull { it.id == id }?.label.orEmpty() },
                                            color = Theme.textSecondary, style = MaterialTheme.typography.labelLarge)
                                        Icon(Icons.Default.ArrowDropDown, "Machines shown", tint = Theme.textSecondary)
                                    }
                                    DropdownMenu(machineMenu, { machineMenu = false }, containerColor = Theme.surface) {
                                        DropdownMenuItem({ Text("All machines") }, { SuggestionSetup.excluded = picks.showAll().excluded },
                                            leadingIcon = { if (!filtered) Icon(Icons.Default.Check, null) else Spacer(Modifier.size(24.dp)) })
                                        for (m in configured) DropdownMenuItem({ Text(m.label) }, { SuggestionSetup.excluded = picks.toggleShown(m.id, known).excluded },
                                            leadingIcon = { if (m.id in shown) Icon(Icons.Default.Check, null) else Spacer(Modifier.size(24.dp)) })
                                    }
                                } else Text(configured.first().label, color = Theme.textSecondary, style = MaterialTheme.typography.labelLarge)
                                Spacer(Modifier.weight(1f))
                                TextButton(chooseMachines) { Text("Machines") }
                            }
                            // The most recent check among the machines shown, from the publisher's own record.
                            // Nothing is said until a machine has one; each machine's own line is under its Options.
                            val listed = configured.filter { it.id in shown }
                            val waiting = listed.firstOrNull { it.id in SuggestionSetup.queued }
                            if (waiting != null) Text("Check queued on ${waiting.label}. It starts within a minute or two, and new suggestions appear here when it finishes.",
                                color = Theme.textSecondary, style = MaterialTheme.typography.bodySmall)
                            else listed.mapNotNull { m -> SuggestionSetup.runs[m.id]?.let { m to it } }.maxByOrNull { it.second.finishedAt ?: it.second.startedAt }?.let { (machine, run) ->
                                val line = run.summary(System.currentTimeMillis() / 1000)
                                Text(if (listed.size > 1) "${machine.label}: $line" else line, color = Theme.textSecondary, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        signedIn.all { it.id in SuggestionSetup.status } -> Column(Modifier.fillMaxWidth().background(Theme.surface, RoundedCornerShape(18.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Suggestions are off", style = MaterialTheme.typography.titleMedium, color = Theme.textPrimary)
                            Text("Turn on suggestions for a machine to let its bots publish them and to see them here. Each machine is set up on its own and stays off until you turn it on.",
                                color = Theme.textSecondary, style = MaterialTheme.typography.bodyMedium)
                            Button(chooseMachines) { Text("Choose machines") }
                        }
                    }
                    val unreachable = signedIn.count { SuggestionSetup.status[it.id] == SuggestionSetup.Status.UNREACHABLE }
                    if (unreachable > 0) Text("Couldn't check suggestions on $unreachable machine(s), so they stay hidden. Pull to retry.",
                        color = Theme.textSecondary, style = MaterialTheme.typography.bodySmall)
                }
                error?.let { item { Text(it, color = Theme.danger) } }
                if (failures > 0) item { Text("Couldn't refresh $failures machine(s). Pull to retry.", color = Theme.textSecondary) }
                if (!loading && visible.isEmpty()) item {
                    if (query.isBlank()) {
                        if (configured.isNotEmpty() && filtered) Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("No suggestions from the machines shown.", color = Theme.textSecondary, modifier = Modifier.weight(1f))
                            TextButton({ SuggestionSetup.excluded = picks.showAll().excluded }) { Text("Show all") }
                        } else if (configured.isNotEmpty()) Text("No suggestions yet. What the bots on your machines publish will appear here.", color = Theme.textSecondary)
                    } else if (ideas.isEmpty()) {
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
                        if (entry.task.evidence.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("Where it was seen", color = Theme.textSecondary, style = MaterialTheme.typography.labelMedium)
                            for (line in entry.task.evidence) Text("• $line", color = Theme.textSecondary, style = MaterialTheme.typography.bodySmall)
                        }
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
                                    catch (e: Exception) { if (entry.current) error = "Couldn't dismiss this suggestion. Try again." }
                                    finally { busy.remove(entry.id) }
                                }
                            }, enabled = entry.id !in busy) { Text("Dismiss") }
                        }
                    }
                }
                val waiting = signedIn.count { SuggestionSetup.status[it.id] == SuggestionSetup.Status.OFF }
                if (configured.isNotEmpty() && waiting > 0) item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (waiting == 1) "1 machine has suggestions off." else "$waiting machines have suggestions off.",
                            color = Theme.textSecondary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        TextButton(chooseMachines) { Text("Set up") }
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
        HomeDock(query, { query = it }, Nav.Tab.TASKS, "Search suggestions")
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
/**
 * What each machine says about suggestions, and the machines dropdown's choice. The switch itself is a
 * file on the machine ([SuggestionSetting]): this only mirrors it while the app runs.
 */
private object SuggestionSetup {
    enum class Status { ON, OFF, NO_DEFAULT_BOT, UNREACHABLE }

    /** Machine id to what that machine last said. Missing: not checked yet. */
    val status = mutableStateMapOf<String, Status>()
    /** Machines whose feed was written by an older publisher that ignores the switch. */
    val outdated = mutableStateListOf<String>()
    val saving = mutableStateListOf<String>()
    val saveError = mutableStateMapOf<String, String>()
    /** View filter only: it never changes which machines are on. */
    var excluded by mutableStateOf(emptySet<String>())
    /** Counts switch changes, so the list reads again. */
    var changes by mutableIntStateOf(0)
        private set

    val picks get() = SuggestionMachines(status.filterValues { it == Status.ON }.keys.toSet(), excluded)

    /** OUTDATED: ours and scheduled, but with earlier instructions (no evidence, no record of a check). */
    enum class RoutineState { ABSENT, SCHEDULED, OUTDATED, PAUSED, FOREIGN, UNKNOWN }
    /** The managed suggestion routine on each machine, as last listed. Only the setup screen asks. */
    val routine = mutableStateMapOf<String, RoutineState>()
    /** What each machine leaves out, as its settings files say. */
    val options = mutableStateMapOf<String, SuggestionOptions>()
    /** The publisher's record of the last check on each machine. Missing: none recorded, or not read. */
    val runs = mutableStateMapOf<String, SuggestionRun>()
    /** The managed routine's schedule, as the machine lists it. */
    val listedSchedule = mutableStateMapOf<String, String>()
    /** Machines with a one-off check waiting to start. */
    val queued = mutableStateListOf<String>()
    /** What to tell the person about the last change on a machine's options screen. */
    val optionNote = mutableStateMapOf<String, String>()

    private fun home(owner: Bot) = owner.path.ifEmpty { "~/.hermes" }
    private fun jobs(routines: List<Routine>) = routines.map { SuggestionRoutine.Job(it.id, it.name, it.prompt, it.enabled) }
    private suspend fun listRoutines(m: Machine, owner: Bot): List<Routine>? =
        try { m.routines(owner) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }

    /** Lists the default bot's routines and notes whether the managed one is there. Changes nothing. */
    suspend fun loadRoutine(m: Machine) {
        val owner = m.pulseDefault
        if (owner == null) { routine.remove(m.id); return }
        val listed = listRoutines(m, owner)
        if (listed == null) { routine[m.id] = RoutineState.UNKNOWN; return }
        val all = jobs(listed)
        val ours = SuggestionRoutine.managed(all)
        routine[m.id] = when {
            ours.any { it.enabled } -> if (ours.all { SuggestionRoutine.isCurrent(it) }) RoutineState.SCHEDULED else RoutineState.OUTDATED
            ours.isNotEmpty() -> RoutineState.PAUSED
            SuggestionRoutine.nameTaken(all) -> RoutineState.FOREIGN
            else -> RoutineState.ABSENT
        }
        val schedule = ours.firstOrNull()?.let { job -> listed.firstOrNull { it.id == job.id }?.schedule }
        if (schedule == null) listedSchedule.remove(m.id) else listedSchedule[m.id] = schedule
        if (SuggestionRoutine.queued(all).any { it.enabled }) { if (m.id !in queued) queued.add(m.id) } else queued.remove(m.id)
    }
    suspend fun loadRoutines(machines: List<Machine>) { for (m in machines) loadRoutine(m) }

    /** Reads one file on the machine. Only "not there" counts as missing; any other failure is unreadable. */
    private suspend fun read(m: Machine, path: String, owner: Bot): MachineFile = try {
        val file = m.readText(path, owner.name)
        if (file.binary || file.truncated) MachineFile.Unreadable else MachineFile.Text(file.text)
    } catch (e: CancellationException) { throw e }
    catch (e: RpcError) { if (e.code == 404) MachineFile.Missing else MachineFile.Unreadable }
    catch (e: Exception) { MachineFile.Unreadable }

    private suspend fun write(m: Machine, path: String, text: String, owner: Bot): Boolean = try {
        m.writeText(path, text, owner.name)
        true
    } catch (e: CancellationException) { throw e }
    catch (e: Exception) { false }

    private fun answer(id: String) = when (status[id]) { Status.ON -> true; Status.OFF -> false; else -> null }

    /** Asks the machine. Both places the switch can be are read; anything short of a clear on is not on. */
    suspend fun load(m: Machine) {
        val owner = m.pulseDefault
        if (owner == null) { status[m.id] = Status.NO_DEFAULT_BOT; return }
        val (canonical, fallback) = SuggestionSetting.paths(home(owner))
        val usual = read(m, canonical, owner)
        val second = read(m, fallback, owner)
        options[m.id] = SuggestionOptions.effective(usual, second)
        status[m.id] = when (SuggestionSetting.effective(usual, second)) {
            true -> Status.ON
            false -> Status.OFF
            null -> Status.UNREACHABLE
        }
    }

    /**
     * Saves the switch, then asks the machine again: only its answer counts. The usual place is tried
     * first; the second place is written when the usual one didn't take it or when a second copy already
     * exists, so the two can't disagree. Returns what to tell the person, if anything.
     */
    private suspend fun saveSwitch(m: Machine, owner: Bot, value: Boolean): String? {
        val fallback = SuggestionSetting.paths(home(owner)).second
        // What the machine leaves out is kept in the same files, so it is written back with the switch.
        val (saved, secondFailed, secondExists) = saveSettings(m, owner, (options[m.id] ?: SuggestionOptions()).json(value))
        val problem = SuggestionSetting.saveProblem(value, saved, answer(m.id), m.label)
        return if (problem == null && !value && secondFailed && secondExists) SuggestionSetting.staleCopy(m.label, fallback) else problem
    }

    /**
     * Writes the settings text to the usual place, and to the second place by the shared rule, then asks
     * the machine again. Gives (saved, second write failed, second copy existed).
     */
    private suspend fun saveSettings(m: Machine, owner: Bot, text: String): Triple<Boolean, Boolean, Boolean> {
        val (canonical, fallback) = SuggestionSetting.paths(home(owner))
        val secondExists = read(m, fallback, owner) != MachineFile.Missing
        var saved = write(m, canonical, text, owner)
        var secondFailed = false
        if (SuggestionSetting.alsoWriteSecond(saved, secondExists)) {
            if (write(m, fallback, text, owner)) saved = true else secondFailed = true
        }
        load(m)
        return Triple(saved, secondFailed, secondExists)
    }

    /** Reads the publisher's record of the last check. A machine without one has no entry. */
    suspend fun loadRun(m: Machine) {
        val owner = m.pulseDefault
        val run = if (owner == null) null else (read(m, home(owner) + "/proactive-tasks/" + SuggestionRun.FILE, owner) as? MachineFile.Text)?.let { SuggestionRun.decode(it.text) }
        if (run == null) runs.remove(m.id) else runs[m.id] = run
    }

    /**
     * Saves what a machine leaves out, beside its switch, and counts it only once the machine says the same.
     * A machine that isn't on is not written to.
     */
    suspend fun setOptions(m: Machine, wanted: SuggestionOptions) {
        val owner = m.pulseDefault ?: return
        if (m.id in saving) return
        saving.add(m.id)
        try {
            load(m)
            if (status[m.id] != Status.ON) { optionNote[m.id] = "${m.label} isn't on, so nothing was saved."; return }
            val saved = saveSettings(m, owner, wanted.json(true)).first
            // Either copy leaving something out keeps it out, so a second copy that couldn't be updated shows here.
            if (saved && options[m.id] == wanted) optionNote.remove(m.id)
            else optionNote[m.id] = "${m.label} didn't keep this change. Pull to check, then try again."
        } finally { saving.remove(m.id) }
    }

    /** Where a publisher that takes the current commands is on the machine, or null. Changes nothing. */
    private suspend fun publisherPath(m: Machine, owner: Bot): String? =
        (SuggestionPublisher.plan(SuggestionPublisher.candidates(home(owner)).map { it to read(m, it, owner) }, m.label) as? SuggestionPublisher.Plan.Use)?.path

    private fun needsUpdate(machine: String) =
        "$machine has an earlier publisher or routine. Tap Update this machine on the machines screen first."

    /** Changes how often the managed routine runs, by making it again. Asks for fingerprint / face / PIN once. */
    suspend fun setFrequency(m: Machine, frequency: SuggestionFrequency) {
        val owner = m.pulseDefault ?: return
        if (status[m.id] != Status.ON || m.id in saving) return
        saving.add(m.id)
        try {
            val base = home(owner)
            val publisher = if (SuggestionRoutine.isSafeForCommand(base) && SuggestionRoutine.isSafeForCommand(owner.name)) publisherPath(m, owner) else null
            if (publisher == null) { optionNote[m.id] = needsUpdate(m.label); return }
            val listed = listRoutines(m, owner)
            val found = SuggestionRoutine.managed(jobs(listed.orEmpty())).firstOrNull()?.let { job -> listed?.firstOrNull { it.id == job.id } }
            if (found == null) { optionNote[m.id] = "The suggestion routine isn't on ${m.label}. Schedule it on the machines screen first."; return }
            try {
                m.replaceRoutine(found, owner, SuggestionRoutine.NAME, frequency.schedule, SuggestionRoutine.prompt(publisher, base, owner.name))
                optionNote.remove(m.id)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { optionNote[m.id] = SuggestionRoutine.notScheduled(m.label, e.message.orEmpty()) }
            // Ask the machine what is scheduled now, rather than assume the calls above took.
            loadRoutine(m)
        } finally { saving.remove(m.id) }
    }

    /**
     * Starts one check now: a one-off routine with the same instructions, which Hermes runs within a
     * minute or two and then removes. It uses the bot's model, like any run, and can't publish while the
     * machine is off.
     */
    suspend fun checkNow(m: Machine) {
        val owner = m.pulseDefault ?: return
        if (status[m.id] != Status.ON || m.id in saving) return
        saving.add(m.id)
        try {
            val base = home(owner)
            val publisher = if (SuggestionRoutine.isSafeForCommand(base) && SuggestionRoutine.isSafeForCommand(owner.name)) publisherPath(m, owner) else null
            if (publisher == null) { optionNote[m.id] = needsUpdate(m.label); return }
            val listed = listRoutines(m, owner)
            if (listed == null) { optionNote[m.id] = "Couldn't read the routines on ${m.label}, so nothing was started."; return }
            if (SuggestionRoutine.queued(jobs(listed)).any { it.enabled }) {
                optionNote[m.id] = "A check is already waiting to start on ${m.label}."
                if (m.id !in queued) queued.add(m.id)
                return
            }
            try {
                m.addRoutine(owner, SuggestionRoutine.NOW_NAME, SuggestionRoutine.NOW_SCHEDULE, SuggestionRoutine.prompt(publisher, base, owner.name))
                optionNote[m.id] = "Check queued. It starts within a minute or two, and new suggestions appear in the list when ${owner.displayName} finishes."
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { optionNote[m.id] = "Couldn't start a check on ${m.label} (${e.message.orEmpty()})." }
            loadRoutine(m)
        } finally { saving.remove(m.id) }
    }

    suspend fun loadAll(machines: List<Machine>) {
        for (m in machines) load(m)
        val known = machines.map { it.id }
        for (id in status.keys.toList()) if (id !in known) status.remove(id)
    }

    /**
     * Turns a machine on or off: the publisher on the machine, the switch, and the one managed routine on
     * its default bot. Every step is confirmed by the machine or reported; nothing is shown as done on the
     * request alone. Adding, resuming or pausing a routine asks for fingerprint / face / PIN, like any routine change.
     */
    suspend fun set(m: Machine, on: Boolean) {
        val owner = m.pulseDefault ?: return
        if (m.id in saving) return
        saving.add(m.id)
        try {
            val base = home(owner)
            var plan: SuggestionPublisher.Plan = SuggestionPublisher.Plan.Use("")
            if (on) plan = SuggestionPublisher.plan(SuggestionPublisher.candidates(base).map { it to read(m, it, owner) }, m.label)
            val listed = listRoutines(m, owner)
            if (on && listed == null) {
                saveError[m.id] = "Couldn't read the routines on ${m.label}, so nothing was changed. Try again."
                return
            }
            val all = jobs(listed.orEmpty())
            val problems = mutableListOf<String>()
            // Where the publisher is on the machine, once that is known.
            var publisher = (plan as? SuggestionPublisher.Plan.Use)?.path.orEmpty()
            run@ for (step in SuggestionRoutine.steps(on, plan, all, m.label, base, owner.name)) {
                when (step) {
                    is SuggestionRoutine.Step.Blocked -> { saveError[m.id] = step.why; return }
                    is SuggestionRoutine.Step.Install -> {
                        // The first place that takes the file and gives the same file back.
                        for (path in step.paths) {
                            if (publisher.isNotEmpty()) break
                            if (write(m, path, SuggestionPublisher.script, owner) && SuggestionPublisher.isInstalled(read(m, path, owner))) publisher = path
                        }
                        if (publisher.isEmpty()) {
                            saveError[m.id] = SuggestionPublisher.installFailed(m.label, step.paths)
                            return
                        }
                    }
                    is SuggestionRoutine.Step.SaveSwitch -> {
                        val problem = saveSwitch(m, owner, step.on)
                        if (problem != null) {
                            problems += problem
                            // Not confirmed on: don't schedule model work for a machine that may still be off.
                            if (step.on) break@run
                        }
                    }
                    is SuggestionRoutine.Step.Add -> if (publisher.isNotEmpty()) try {
                        m.addRoutine(owner, SuggestionRoutine.NAME, SuggestionRoutine.SCHEDULE, SuggestionRoutine.prompt(publisher, base, owner.name))
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { problems += SuggestionRoutine.notScheduled(m.label, e.message.orEmpty()) }
                    is SuggestionRoutine.Step.Resume -> {
                        val found = listed?.firstOrNull { it.id == step.id } ?: continue@run
                        try { m.setRoutine(found, true, owner) }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { problems += SuggestionRoutine.notScheduled(m.label, e.message.orEmpty()) }
                    }
                    is SuggestionRoutine.Step.Pause -> {
                        val found = listed?.firstOrNull { it.id == step.id } ?: continue@run
                        try { m.setRoutine(found, false, owner) }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { problems += SuggestionRoutine.stillScheduled(owner.displayName, e.message.orEmpty()) }
                    }
                    is SuggestionRoutine.Step.Replace -> {
                        val found = listed?.firstOrNull { it.id == step.id } ?: continue@run
                        if (publisher.isEmpty()) continue@run
                        try { m.replaceRoutine(found, owner, SuggestionRoutine.NAME, SuggestionFrequency.resend(found.schedule), SuggestionRoutine.prompt(publisher, base, owner.name)) }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { problems += SuggestionRoutine.notScheduled(m.label, e.message.orEmpty()) }
                    }
                }
            }
            if (!on && listed == null) problems += SuggestionRoutine.unreadable(m.label)
            if (!on && SuggestionRoutine.nameTaken(all)) problems += SuggestionRoutine.FOREIGN
            if (problems.isEmpty()) saveError.remove(m.id) else saveError[m.id] = problems.joinToString(" ")
            if (status[m.id] != Status.ON) excluded = excluded - m.id
            // Ask the machine what is scheduled now, rather than assume the calls above took.
            loadRoutine(m)
            changes++
        } finally { saving.remove(m.id) }
    }
}

/** Suggestions are opt-in per machine. The switch is saved on the machine, where its publisher checks it. */
@Composable
private fun SuggestionMachinesScreen() {
    val scope = rememberCoroutineScope()
    val machines = AppStore.machines.filter { it.isSignedIn }
    LaunchedEffect(Unit) {
        val all = AppStore.machines.filter { it.isSignedIn }
        SuggestionSetup.loadAll(all)
        SuggestionSetup.loadRoutines(all)
    }
    var details by remember { mutableStateOf(false) }
    OverlayScreen("Suggestion machines") {
        Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(bottom = 24.dp)) {
            FormSection("Suggest from", footer = "Each machine stays off until you turn it on. While on, its default bot checks for suggestions every day at 8am.") {
                if (machines.isEmpty()) FormRow("Connect a machine first.")
                for (m in machines) {
                    val state = SuggestionSetup.status[m.id]
                    val routine = SuggestionSetup.routine[m.id]
                    val note = SuggestionSetup.saveError[m.id] ?: when {
                        state == null -> "Checking…"
                        state == SuggestionSetup.Status.NO_DEFAULT_BOT -> "Needs exactly one default bot."
                        state == SuggestionSetup.Status.UNREACHABLE -> "Couldn't reach this machine."
                        state == SuggestionSetup.Status.ON && m.id in SuggestionSetup.outdated -> "The publisher on this machine is an older copy that ignores this switch. Replace it with the current scripts/proactive_tasks.py."
                        state == SuggestionSetup.Status.ON -> when (routine) {
                            SuggestionSetup.RoutineState.SCHEDULED -> SuggestionSetup.listedSchedule[m.id].orEmpty().let { listed ->
                                "Checks ${SuggestionFrequency.from(listed)?.label?.lowercase() ?: "on its own schedule ($listed)"}."
                            }
                            SuggestionSetup.RoutineState.OUTDATED -> "Needs a one-time update."
                            SuggestionSetup.RoutineState.ABSENT, SuggestionSetup.RoutineState.PAUSED -> "On, but its routine isn't scheduled."
                            SuggestionSetup.RoutineState.FOREIGN -> SuggestionRoutine.FOREIGN
                            SuggestionSetup.RoutineState.UNKNOWN -> "Couldn't read this machine's routines."
                            null -> null
                        }
                        state == SuggestionSetup.Status.OFF && routine == SuggestionSetup.RoutineState.SCHEDULED -> "Off, but its routine is still scheduled."
                        state == SuggestionSetup.Status.OFF && routine == SuggestionSetup.RoutineState.PAUSED -> "Off. Its routine is paused."
                        state == SuggestionSetup.Status.OFF && routine == SuggestionSetup.RoutineState.UNKNOWN -> "Off. Couldn't check its routine."
                        else -> null
                    }
                    // A leftover from a failed or cancelled step, or from another phone: offer to finish it.
                    val fix = when {
                        state == SuggestionSetup.Status.OFF && routine == SuggestionSetup.RoutineState.SCHEDULED -> "Pause suggestion routine" to false
                        state == SuggestionSetup.Status.ON && (routine == SuggestionSetup.RoutineState.ABSENT || routine == SuggestionSetup.RoutineState.PAUSED) -> "Schedule suggestion routine" to true
                        state == SuggestionSetup.Status.ON && routine == SuggestionSetup.RoutineState.OUTDATED -> "Update this machine" to true
                        else -> null
                    }
                    // An unreachable machine can be tried again; one without a default bot has nowhere to save.
                    val canChange = state != null && state != SuggestionSetup.Status.NO_DEFAULT_BOT && m.id !in SuggestionSetup.saving
                    // One row per machine: its name and state, a small options button while it is on, and the switch.
                    val isOn = state == SuggestionSetup.Status.ON
                    val toggle: (Boolean) -> Unit = { on -> if (canChange) scope.launch { SuggestionSetup.set(m, on) } }
                    FormRow(m.label, subtitle = note, onClick = { toggle(!isOn) }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (isOn) IconButton({ Nav.push("suggestion-options") { SuggestionOptionsScreen(m) } }) { Icon(Icons.Default.Tune, "Options for ${m.label}", tint = Theme.textSecondary) }
                            Switch(checked = isOn, onCheckedChange = toggle, colors = SwitchDefaults.colors(
                                checkedTrackColor = Theme.success, checkedThumbColor = androidx.compose.ui.graphics.Color.White,
                                uncheckedTrackColor = Theme.surfaceRaised, uncheckedThumbColor = Theme.textSecondary, uncheckedBorderColor = androidx.compose.ui.graphics.Color.Transparent))
                        }
                    }
                    if (fix != null) FormRow(fix.first, onClick = { if (canChange) scope.launch { SuggestionSetup.set(m, fix.second) } })
                }
            }
            // The detail is here for whoever wants it, closed until asked for.
            FormSection { FormRow("How this works", value = if (details) "Hide" else "Show", onClick = { details = !details }) }
            if (details) for ((title, text) in listOf(
                "Who writes them" to "Each machine's bots, with their own model. This phone only shows them.",
                "Tapping a suggestion" to "Opens a chat draft with the bot that wrote it. Nothing is sent until you send it.",
                "Turning a machine on" to "Saves a small publisher script in its default bot's folder and adds one routine to that bot. A different file already there is never overwritten.",
                "Turning a machine off" to "Stops publishing first, then pauses that routine. A run already in progress finishes and uses the model, but can't publish.",
                "What stays untouched" to "Routines you made yourself, other machines and your connected apps.",
                "One limit" to "The routine checks the switch as its first step. That is an instruction to the bot and not a guarantee; the publisher is what refuses.",
            )) Column(Modifier.padding(horizontal = 28.dp, vertical = 6.dp)) {
                Text(title, color = Theme.textPrimary, style = MaterialTheme.typography.labelLarge)
                Text(text, color = Theme.textSecondary, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/**
 * One machine's options: when it last checked, how often it checks, a check now, and what it leaves out.
 * Everything here is saved on the machine or is a change to its one managed routine.
 */
@Composable
private fun SuggestionOptionsScreen(m: Machine) {
    val scope = rememberCoroutineScope()
    LaunchedEffect(m.id) {
        SuggestionSetup.load(m)
        SuggestionSetup.loadRoutine(m)
        SuggestionSetup.loadRun(m)
    }
    val options = SuggestionSetup.options[m.id] ?: SuggestionOptions()
    val busy = m.id in SuggestionSetup.saving
    val listed = SuggestionSetup.listedSchedule[m.id]
    val frequency = listed?.let { SuggestionFrequency.from(it) }
    val waiting = m.id in SuggestionSetup.queued
    var choosing by remember { mutableStateOf(false) }
    OverlayScreen(m.label) {
        Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(bottom = 24.dp)) {
            FormSection("Checks", footer = "A check uses the default bot's model. Changing these asks for your fingerprint, face or PIN. Check now starts within a minute or two.") {
                FormRow(SuggestionSetup.runs[m.id]?.summary(System.currentTimeMillis() / 1000) ?: SuggestionRun.NEVER)
                if (listed != null) Box {
                    FormRow("How often", value = frequency?.label ?: listed, onClick = { if (!busy) choosing = true })
                    DropdownMenu(choosing, { choosing = false }, containerColor = Theme.surface) {
                        for (choice in SuggestionFrequency.values()) DropdownMenuItem({ Text(choice.label) }, {
                            choosing = false
                            if (choice != frequency) scope.launch { SuggestionSetup.setFrequency(m, choice) }
                        }, leadingIcon = { if (choice == frequency) Icon(Icons.Default.Check, null) else Spacer(Modifier.size(24.dp)) })
                    }
                }
                FormRow(if (waiting) "Check waiting to start" else "Check now", onClick = { if (!busy && !waiting) scope.launch { SuggestionSetup.checkNow(m) } })
                SuggestionSetup.optionNote[m.id]?.let {
                    Text(it, color = Theme.textSecondary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                }
            }
            FormSection("Kinds to include") {
                for (kind in SuggestionOptions.KINDS) FormToggle(SuggestionOptions.kindLabel(kind), kind !in options.excludedKinds) { include ->
                    if (!busy) scope.launch { SuggestionSetup.setOptions(m, options.copy(excludedKinds = if (include) options.excludedKinds - kind else options.excludedKinds + kind)) }
                }
            }
            FormSection("Bots to include", footer = "Saved on the machine. Anything turned off is refused by the publisher and hidden here. The bot is also told to skip it, but that is an instruction, not a guarantee.") {
                for (bot in m.bots) FormToggle(bot.displayName, bot.name !in options.excludedSources) { include ->
                    if (!busy) scope.launch { SuggestionSetup.setOptions(m, options.copy(excludedSources = if (include) options.excludedSources - bot.name else options.excludedSources + bot.name)) }
                }
            }
        }
    }
}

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
