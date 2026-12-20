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
import app.hermes.android.model.SuggestionMachines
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
        .sortedWith(compareByDescending<TaskEntry> { it.task.priority }.thenByDescending { it.task.created_at }.thenBy { it.id })
        .take(5).filter { e -> query.isBlank() || listOf(e.task.title, e.task.reason, e.task.kind, e.task.source, e.machine.label).any { it.contains(query.trim(), true) } }
    var hiddenIdeas by remember { mutableStateOf(loadHiddenIdeas()) }
    val ideas = StarterIdea.all.filter { it.id !in hiddenIdeas &&
        (query.isBlank() || it.title.contains(query.trim(), true) || it.detail.contains(query.trim(), true)) }

    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        TopBar("Suggestions", titleContent = { MenuTitle("Suggestions", openMenu) }) {
            IconButton({ scope.launch { refresh() } }, enabled = !loading) { Icon(Icons.Default.Refresh, "Refresh suggestions") }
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

    enum class RoutineState { ABSENT, SCHEDULED, PAUSED, FOREIGN, UNKNOWN }
    /** The managed suggestion routine on each machine, as last listed. Only the setup screen asks. */
    val routine = mutableStateMapOf<String, RoutineState>()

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
            ours.any { it.enabled } -> RoutineState.SCHEDULED
            ours.isNotEmpty() -> RoutineState.PAUSED
            SuggestionRoutine.nameTaken(all) -> RoutineState.FOREIGN
            else -> RoutineState.ABSENT
        }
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
        status[m.id] = when (SuggestionSetting.effective(read(m, canonical, owner), read(m, fallback, owner))) {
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
        val (canonical, fallback) = SuggestionSetting.paths(home(owner))
        val text = SuggestionSetting(value).json
        val secondExists = read(m, fallback, owner) != MachineFile.Missing
        var saved = write(m, canonical, text, owner)
        var secondFailed = false
        if (SuggestionSetting.alsoWriteSecond(saved, secondExists)) {
            if (write(m, fallback, text, owner)) saved = true else secondFailed = true
        }
        load(m)
        val problem = SuggestionSetting.saveProblem(value, saved, answer(m.id), m.label)
        return if (problem == null && !value && secondFailed && secondExists) SuggestionSetting.staleCopy(m.label, fallback) else problem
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
    OverlayScreen("Suggestion machines") {
        Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(bottom = 24.dp)) {
            FormSection("Suggest from", footer = "Off by default, and saved on the machine itself. The first time, turning a machine on also saves the publisher script into its default bot's folder; a different file already there is never overwritten. Turning a machine on adds one routine to its default bot, \"${SuggestionRoutine.NAME}\", ${SuggestionRoutine.SCHEDULE}. It asks that bot to look for suggestions with its own model. Turning a machine off closes publishing first, then pauses that routine. It is shown as paused only once the machine lists it that way, and a paused routine starts no runs. A run already in progress finishes and uses the model, but can't publish. The routine's own first step, checking the switch, is an instruction to the bot and not a guarantee. Routines you made yourself are never changed; pause those under the bot's Routines. Other machines aren't affected.") {
                if (machines.isEmpty()) FormRow("Connect a machine first.")
                for (m in machines) {
                    val state = SuggestionSetup.status[m.id]
                    val routine = SuggestionSetup.routine[m.id]
                    val note = SuggestionSetup.saveError[m.id] ?: when {
                        state == null -> "Checking…"
                        state == SuggestionSetup.Status.NO_DEFAULT_BOT -> "Needs exactly one default bot. Its profile holds the switch and the feed."
                        state == SuggestionSetup.Status.UNREACHABLE -> "Couldn't check this machine. Its suggestions stay hidden until it answers."
                        state == SuggestionSetup.Status.ON && m.id in SuggestionSetup.outdated -> "The publisher on this machine is an older copy that ignores this switch. Replace it with the current scripts/proactive_tasks.py."
                        state == SuggestionSetup.Status.ON -> when (routine) {
                            SuggestionSetup.RoutineState.SCHEDULED -> "Its default bot looks for suggestions ${SuggestionRoutine.SCHEDULE}."
                            SuggestionSetup.RoutineState.ABSENT, SuggestionSetup.RoutineState.PAUSED -> "On, but the suggestion routine isn't scheduled. Routines you made yourself can still publish."
                            SuggestionSetup.RoutineState.FOREIGN -> SuggestionRoutine.FOREIGN
                            SuggestionSetup.RoutineState.UNKNOWN -> "Couldn't read this machine's routines."
                            null -> null
                        }
                        state == SuggestionSetup.Status.OFF && routine == SuggestionSetup.RoutineState.SCHEDULED -> "Publishing is off, but the suggestion routine is still scheduled."
                        state == SuggestionSetup.Status.OFF && routine == SuggestionSetup.RoutineState.PAUSED -> "Publishing is off and the suggestion routine is paused."
                        state == SuggestionSetup.Status.OFF && routine == SuggestionSetup.RoutineState.UNKNOWN -> "Publishing is off. Couldn't read this machine's routines to check the suggestion routine."
                        else -> null
                    }
                    // A leftover from a failed or cancelled step, or from another phone: offer to finish it.
                    val fix = when {
                        state == SuggestionSetup.Status.OFF && routine == SuggestionSetup.RoutineState.SCHEDULED -> "Pause suggestion routine" to false
                        state == SuggestionSetup.Status.ON && (routine == SuggestionSetup.RoutineState.ABSENT || routine == SuggestionSetup.RoutineState.PAUSED) -> "Schedule suggestion routine" to true
                        else -> null
                    }
                    // An unreachable machine can be tried again; one without a default bot has nowhere to save.
                    val canChange = state != null && state != SuggestionSetup.Status.NO_DEFAULT_BOT && m.id !in SuggestionSetup.saving
                    FormToggle(m.label, state == SuggestionSetup.Status.ON, subtitle = note) { on ->
                        if (canChange) scope.launch { SuggestionSetup.set(m, on) }
                    }
                    if (fix != null) FormRow(fix.first, onClick = { if (canChange) scope.launch { SuggestionSetup.set(m, fix.second) } })
                }
            }
            for (note in listOf(
                "Suggestions are written on each machine by its bots, with the model set up for that bot. This phone doesn't write them.",
                "A suggestion only opens a chat draft with the bot that published it. Nothing is sent until you send it.",
                "Apps are connected per machine in Add capabilities. This screen doesn't connect apps or move data between machines.",
            )) Text(note, color = Theme.textSecondary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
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
