import SwiftUI
import Observation

/// What each machine says about suggestions, and the machines dropdown's choice. The switch itself is a
/// file on the machine (`SuggestionSetting`): this only mirrors it while the app runs.
@MainActor @Observable
private final class SuggestionSetup {
    static let shared = SuggestionSetup()
    enum Status: Equatable { case on, off, noDefaultBot, unreachable }

    /// Machine id to what that machine last said. Missing: not checked yet.
    private(set) var status: [String: Status] = [:]
    /// Machines whose feed was written by an older publisher that ignores the switch.
    var outdated = Set<String>()
    private(set) var saving = Set<String>()
    private(set) var saveError: [String: String] = [:]
    /// View filter only: it never changes which machines are on.
    var excluded = Set<String>()

    var enabledIDs: Set<String> { Set(status.filter { $0.value == .on }.keys) }
    func state(of m: Machine) -> Status? { status[m.id.uuidString] }
    func allChecked(_ machines: [Machine]) -> Bool { machines.allSatisfy { status[$0.id.uuidString] != nil } }
    func count(_ wanted: Status, in machines: [Machine]) -> Int { machines.filter { status[$0.id.uuidString] == wanted }.count }

    enum RoutineState: Equatable { case absent, scheduled, paused, foreign, unknown }
    /// The managed suggestion routine on each machine, as last listed. Only the setup screen asks.
    private(set) var routine: [String: RoutineState] = [:]

    private func home(_ owner: Bot) -> String { owner.path.isEmpty ? "~/.hermes" : owner.path }
    private func jobs(_ routines: [Routine]) -> [SuggestionRoutine.Job] {
        routines.map { SuggestionRoutine.Job(id: $0.id, name: $0.name, prompt: $0.prompt, enabled: $0.enabled) }
    }

    /// Lists the default bot's routines and notes whether the managed one is there. Changes nothing.
    func loadRoutine(_ m: Machine) async {
        let id = m.id.uuidString
        guard let owner = m.pulseDefault else { routine[id] = nil; return }
        guard let listed = try? await m.routines(for: owner) else { routine[id] = .unknown; return }
        let all = jobs(listed)
        let ours = SuggestionRoutine.managed(all)
        if ours.contains(where: \.enabled) { routine[id] = .scheduled }
        else if !ours.isEmpty { routine[id] = .paused }
        else { routine[id] = SuggestionRoutine.nameTaken(all) ? .foreign : .absent }
    }
    func loadRoutines(_ machines: [Machine]) async {
        for m in machines { await loadRoutine(m) }
    }

    /// Reads one file on the machine. Only "not there" counts as missing; any other failure is unreadable.
    private func read(_ m: Machine, _ path: String, _ owner: Bot) async -> MachineFile {
        do {
            let file = try await m.readText(path: path, profile: owner.name)
            return file.binary || file.truncated ? .unreadable : .text(file.text)
        } catch let e as GatewayClient.RPCError where e.code == 404 {
            return .missing
        } catch {
            return .unreadable
        }
    }
    private func write(_ m: Machine, _ path: String, _ text: String, _ owner: Bot) async -> Bool {
        do {
            try await m.writeText(path: path, text: text, profile: owner.name)
            return true
        } catch {
            return false
        }
    }
    private func answer(_ id: String) -> Bool? { status[id] == .on ? true : status[id] == .off ? false : nil }

    /// Asks the machine. Both places the switch can be are read; anything short of a clear on is not on.
    func load(_ m: Machine) async {
        let id = m.id.uuidString
        guard let owner = m.pulseDefault else { status[id] = .noDefaultBot; return }
        let paths = SuggestionSetting.paths(home: home(owner))
        let canonical = await read(m, paths.canonical, owner)
        let fallback = await read(m, paths.fallback, owner)
        switch SuggestionSetting.effective(canonical: canonical, fallback: fallback) {
        case true?: status[id] = .on
        case false?: status[id] = .off
        case nil: status[id] = .unreachable
        }
    }
    /// Saves the switch, then asks the machine again: only its answer counts. The usual place is tried
    /// first; the second place is written when the usual one didn't take it or when a second copy already
    /// exists, so the two can't disagree. Returns what to tell the person, if anything.
    private func saveSwitch(_ m: Machine, _ owner: Bot, _ value: Bool) async -> String? {
        let paths = SuggestionSetting.paths(home: home(owner))
        let text = SuggestionSetting(enabled: value).json
        let secondExists = await read(m, paths.fallback, owner) != .missing
        var saved = await write(m, paths.canonical, text, owner)
        var secondFailed = false
        if SuggestionSetting.alsoWriteSecond(canonicalSaved: saved, secondExists: secondExists) {
            if await write(m, paths.fallback, text, owner) { saved = true } else { secondFailed = true }
        }
        await load(m)
        let problem = SuggestionSetting.saveProblem(wanted: value, saved: saved, machineSays: answer(m.id.uuidString), machine: m.label)
        if problem == nil && !value && secondFailed && secondExists {
            return SuggestionSetting.staleCopy(machine: m.label, path: paths.fallback)
        }
        return problem
    }
    func loadAll(_ machines: [Machine]) async {
        for m in machines { await load(m) }
        let known = Set(machines.map { $0.id.uuidString })
        status = status.filter { known.contains($0.key) }
    }
    /// Turns a machine on or off: the publisher on the machine, the switch, and the one managed routine on
    /// its default bot. Every step is confirmed by the machine or reported; nothing is shown as done on the
    /// request alone. Adding, resuming or pausing a routine asks for Face ID / passcode, like any routine change.
    func set(_ m: Machine, on: Bool) async {
        let id = m.id.uuidString
        guard let owner = m.pulseDefault, saving.insert(id).inserted else { return }
        defer { saving.remove(id) }
        let base = home(owner)
        var plan = SuggestionPublisher.Plan.use("")
        if on {
            var found: [(path: String, file: MachineFile)] = []
            for path in SuggestionPublisher.candidates(home: base) {
                found.append((path, await read(m, path, owner)))
            }
            plan = SuggestionPublisher.plan(found, machine: m.label)
        }
        let listed = try? await m.routines(for: owner)
        if on && listed == nil {
            saveError[id] = "Couldn't read the routines on \(m.label), so nothing was changed. Try again."
            return
        }
        let all = jobs(listed ?? [])
        var problems: [String] = []
        // Where the publisher is on the machine, once that is known.
        var publisher = ""
        if case .use(let path) = plan { publisher = path }
        run: for step in SuggestionRoutine.steps(on: on, plan: plan, jobs: all, machine: m.label, home: base, profile: owner.name) {
            switch step {
            case .blocked(let why):
                saveError[id] = why
                return
            case .install(let paths):
                // The first place that takes the file and gives the same file back.
                for path in paths where publisher.isEmpty {
                    guard await write(m, path, SuggestionPublisher.script, owner) else { continue }
                    if SuggestionPublisher.isInstalled(await read(m, path, owner)) { publisher = path }
                }
                if publisher.isEmpty {
                    saveError[id] = SuggestionPublisher.installFailed(machine: m.label, paths: paths)
                    return
                }
            case .saveSwitch(let value):
                if let problem = await saveSwitch(m, owner, value) {
                    problems.append(problem)
                    // Not confirmed on: don't schedule model work for a machine that may still be off.
                    if value { break run }
                }
            case .add:
                guard !publisher.isEmpty else { continue }
                do {
                    try await m.addRoutine(bot: owner, name: SuggestionRoutine.name, schedule: SuggestionRoutine.schedule,
                                           prompt: SuggestionRoutine.prompt(publisher: publisher, home: base, profile: owner.name))
                } catch {
                    problems.append(SuggestionRoutine.notScheduled(machine: m.label, why: error.localizedDescription))
                }
            case .resume(let job):
                guard let found = listed?.first(where: { $0.id == job }) else { continue }
                do { try await m.setRoutine(found, enabled: true, bot: owner) }
                catch { problems.append(SuggestionRoutine.notScheduled(machine: m.label, why: error.localizedDescription)) }
            case .pause(let job):
                guard let found = listed?.first(where: { $0.id == job }) else { continue }
                do { try await m.setRoutine(found, enabled: false, bot: owner) }
                catch { problems.append(SuggestionRoutine.stillScheduled(bot: owner.displayName, why: error.localizedDescription)) }
            }
        }
        if !on && listed == nil { problems.append(SuggestionRoutine.unreadable(machine: m.label)) }
        if !on && SuggestionRoutine.nameTaken(all) { problems.append(SuggestionRoutine.foreign) }
        saveError[id] = problems.isEmpty ? nil : problems.joined(separator: " ")
        if status[id] != .on { excluded.remove(id) }
        // Ask the machine what is scheduled now, rather than assume the calls above took.
        await loadRoutine(m)
    }
}

private struct TaskEntry: Identifiable {
    let machine: Machine
    let owner: Bot
    let task: ProactiveTask
    let epoch: Int
    var id: String { machine.id.uuidString + ":" + task.id }
    var root: String { (owner.path.isEmpty ? "~/.hermes" : owner.path) + "/proactive-tasks" }
    var receipt: String { root + "/dismissed/" + task.id + ".json" }
    @MainActor var current: Bool { machine.isSignedIn && machine.planEpoch == epoch }
    @MainActor var sourceBot: Bot? { machine.bots.first { $0.name == task.source } }
}

struct TasksView: View {
    @Environment(AppStore.self) private var store
    @Environment(\.scenePhase) private var scenePhase
    let menu: () -> Void
    let capabilities: () -> Void
    let selectTab: (RootView.Tab) -> Void
    let openSpace: (HubRequest) -> Void
    let open: (Bot, String) -> Void
    @State private var entries: [TaskEntry] = []
    @AppStorage("hiddenStarterIdeas") private var hiddenIdeasRaw = ""
    @State private var activeIdea: StarterIdea?
    @State private var pendingIdea: (idea: StarterIdea, choice: StarterIdea.Choice)?
    @State private var newBot: (description: String, machineID: UUID?)?
    @State private var query = ""
    @State private var loading = false
    @State private var failures = 0
    @State private var error: String?
    @State private var busy = Set<String>()
    @State private var dismissed = Set<String>()
    /// What each machine says about suggestions (the switch is saved on the machine) and the view filter.
    @State private var setup = SuggestionSetup.shared
    @State private var choosingMachines = false

    private var scope: SuggestionMachines { SuggestionMachines(enabled: setup.enabledIDs, excluded: setup.excluded) }
    private var signedIn: [Machine] { store.machines.filter(\.isSignedIn) }
    private var knownIDs: [String] { signedIn.map { $0.id.uuidString } }
    private var configured: [Machine] {
        let picks = scope
        return signedIn.filter { picks.isOn($0.id.uuidString) }
    }
    private var shownIDs: Set<String> { Set(scope.shown(knownIDs)) }

    private var machinesKey: String {
        signedIn.map { "\($0.id):\($0.planEpoch):\($0.bots.map(\.name).joined(separator: ","))" }.joined(separator: "|")
    }
    private var visible: [TaskEntry] {
        let shown = shownIDs
        return entries.filter { $0.current && shown.contains($0.machine.id.uuidString) && !dismissed.contains($0.id) && $0.task.expires_at > Int64(Date().timeIntervalSince1970) }
            .sorted { a, b in
                if a.task.priority != b.task.priority { return a.task.priority > b.task.priority }
                if a.task.created_at != b.task.created_at { return a.task.created_at > b.task.created_at }
                return a.id < b.id
            }
            .prefix(5).filter { e in
                query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ||
                [e.task.title, e.task.reason, e.task.kind, e.task.source, e.machine.label].contains { $0.localizedCaseInsensitiveContains(query) }
            }
    }
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Text("Suggested for you").font(.title2.bold())
                suggestionsHeader
                if loading && visible.isEmpty { ProgressView().frame(maxWidth: .infinity).padding() }
                if let error { Text(error).font(.footnote).foregroundStyle(Theme.danger) }
                if failures > 0 { Text("Couldn't refresh \(failures) machine(s). Pull to retry.").font(.footnote).foregroundStyle(.secondary) }
                if !loading && visible.isEmpty {
                    if query.isEmpty {
                        if !configured.isEmpty { emptyNote }
                    } else if visibleIdeas.isEmpty {
                        ContentUnavailableView("No matches", systemImage: "checklist", description: Text("Try a different search."))
                    }
                }
                ForEach(visible) { entry in
                    VStack(alignment: .leading, spacing: 12) {
                        HStack {
                            Image(systemName: icon(entry.task.kind)).foregroundStyle(.secondary)
                            Text(entry.task.kind.capitalized).font(.caption.weight(.medium)).foregroundStyle(.secondary)
                            Spacer()
                            if entry.task.priority >= 80 { Text("High priority").font(.caption.bold()) }
                        }
                        Text(entry.task.title).font(.headline)
                        Text(entry.task.reason).font(.subheadline).foregroundStyle(.secondary)
                        Text("\(entry.sourceBot?.displayName ?? entry.task.source) · \(entry.machine.label)").font(.caption).foregroundStyle(.secondary)
                        HStack {
                            Button("Review in chat") {
                                guard entry.current, let bot = entry.sourceBot else { return }
                                open(bot, entry.task.draft)
                            }.buttonStyle(.borderedProminent).disabled(entry.sourceBot == nil || !entry.current)
                            Spacer()
                            Button("Dismiss") { Task { await dismiss(entry) } }.buttonStyle(.bordered).disabled(busy.contains(entry.id))
                        }
                    }.padding(16).frame(maxWidth: .infinity, alignment: .leading)
                        .background(Theme.surface, in: RoundedRectangle(cornerRadius: 18))
                }
                if !configured.isEmpty && setup.count(.off, in: signedIn) > 0 {
                    HStack {
                        Text(setup.count(.off, in: signedIn) == 1 ? "1 machine has suggestions off." : "\(setup.count(.off, in: signedIn)) machines have suggestions off.")
                            .font(.footnote).foregroundStyle(.secondary)
                        Spacer()
                        Button("Set up") { choosingMachines = true }.font(.footnote.weight(.semibold))
                    }
                }
                ideasSection
            }.frame(maxWidth: Theme.maxContentWidth, alignment: .leading).padding(20).frame(maxWidth: .infinity)
        }
        .background(Theme.background)
        .navigationTitle("Suggestions").navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarLeading) { MenuToggle(action: menu) }
            ToolbarItem(placement: .topBarTrailing) { Button { Task { await refresh() } } label: { Image(systemName: "arrow.clockwise") }.accessibilityLabel("Refresh suggestions").disabled(loading) }
        }
        .safeAreaInset(edge: .bottom) { HomeDock(query: $query, selected: .tasks, placeholder: "Search suggestions", selectTab: selectTab, capabilities: capabilities) }
        .refreshable { await refresh() }
        .sheet(isPresented: $choosingMachines, onDismiss: { Task { await refresh() } }) { SuggestionMachinesSheet() }
        .task(id: machinesKey + String(describing: scenePhase)) {
            entries = []; dismissed = []
            guard scenePhase == .active else { return }
            while !Task.isCancelled {
                await refresh()
                try? await Task.sleep(for: .seconds(60))
            }
        }
    }
    // MARK: Machines

    /// Off until a machine is turned on; then the machines dropdown (a view filter) and the way back to setup.
    @ViewBuilder private var suggestionsHeader: some View {
        if signedIn.isEmpty {
            Text("Connect a machine to see suggestions from its bots.").font(.subheadline).foregroundStyle(.secondary)
        } else if !configured.isEmpty {
            Text("Your bots surface important work. Review a suggestion before starting a chat.").font(.subheadline).foregroundStyle(.secondary)
            HStack(spacing: 8) {
                machineFilter
                Spacer()
                Button("Machines") { choosingMachines = true }.font(.footnote.weight(.semibold))
            }
        } else if setup.allChecked(signedIn) {
            VStack(alignment: .leading, spacing: 12) {
                Text("Suggestions are off").font(.headline)
                Text("Turn on suggestions for a machine to let its bots publish them and to see them here. Each machine is set up on its own and stays off until you turn it on.")
                    .font(.subheadline).foregroundStyle(.secondary)
                Button("Choose machines") { choosingMachines = true }.buttonStyle(.borderedProminent)
            }
            .padding(16).frame(maxWidth: .infinity, alignment: .leading)
            .background(Theme.surface, in: RoundedRectangle(cornerRadius: 18))
        }
        if setup.count(.unreachable, in: signedIn) > 0 {
            Text("Couldn't check suggestions on \(setup.count(.unreachable, in: signedIn)) machine(s), so they stay hidden. Pull to retry.")
                .font(.footnote).foregroundStyle(.secondary)
        }
    }

    /// "All machines" by default. Ticking and unticking changes this list only; setup stays as it is.
    @ViewBuilder private var machineFilter: some View {
        if configured.count > 1 {
            Menu {
                Section("Show in this list") {
                    Button { setup.excluded = [] } label: {
                        if scope.isFiltered(knownIDs) { Text("All machines") } else { Label("All machines", systemImage: "checkmark") }
                    }
                    ForEach(configured) { m in
                        Button { toggleShown(m) } label: {
                            if shownIDs.contains(m.id.uuidString) { Label(m.label, systemImage: "checkmark") } else { Text(m.label) }
                        }
                    }
                }
            } label: {
                HStack(spacing: 4) {
                    Text(filterLabel)
                    Image(systemName: "chevron.down").font(.caption2)
                }
                .font(.footnote).foregroundStyle(.secondary)
            }
            .accessibilityLabel("Machines shown: \(filterLabel)")
        } else if let only = configured.first {
            Text(only.label).font(.footnote).foregroundStyle(.secondary)
        }
    }
    private var filterLabel: String {
        let machines = configured
        return scope.filterLabel(knownIDs) { id in machines.first { $0.id.uuidString == id }?.label ?? "" }
    }
    private func toggleShown(_ m: Machine) {
        var next = scope
        next.toggleShown(m.id.uuidString, known: knownIDs)
        setup.excluded = next.excluded
    }
    @ViewBuilder private var emptyNote: some View {
        if scope.isFiltered(knownIDs) {
            HStack {
                Text("No suggestions from the machines shown.").font(.footnote).foregroundStyle(.secondary)
                Spacer()
                Button("Show all") { setup.excluded = [] }.font(.footnote.weight(.semibold))
            }
        } else {
            Text("No suggestions yet. What the bots on your machines publish will appear here.")
                .font(.footnote).foregroundStyle(.secondary)
        }
    }

    // MARK: Ideas

    private var hiddenIdeas: Set<String> { Set(hiddenIdeasRaw.split(separator: ",").map(String.init)) }
    private var visibleIdeas: [StarterIdea] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        return StarterIdea.all.filter { !hiddenIdeas.contains($0.id) &&
            (q.isEmpty || $0.title.localizedCaseInsensitiveContains(q) || $0.detail.localizedCaseInsensitiveContains(q)) }
    }
    /// The bot that answers an idea's chat: the default bot of the first signed-in machine.
    private var ideaBot: Bot? { store.machines.first(where: \.isSignedIn)?.pulseDefault }

    @ViewBuilder private var ideasSection: some View {
        if !visibleIdeas.isEmpty {
            VStack(alignment: .leading, spacing: 4) {
                Text("Ideas").font(.title3.bold())
                Text("Things to try with Hermes.").font(.subheadline).foregroundStyle(.secondary)
            }.padding(.top, 8)
            ForEach(visibleIdeas) { idea in
                VStack(alignment: .leading, spacing: 10) {
                    HStack(alignment: .top, spacing: 12) {
                        Text(idea.icon).font(.title2)
                        VStack(alignment: .leading, spacing: 4) {
                            Text(idea.title).font(.headline)
                            Text(idea.detail).font(.subheadline).foregroundStyle(.secondary)
                        }
                    }
                    HStack {
                        Button(idea.actionLabel) { activeIdea = idea }
                        .buttonStyle(.borderedProminent)
                        .disabled(idea.needsBot && ideaBot == nil)
                        Spacer()
                        Button("Hide") { hiddenIdeasRaw = (hiddenIdeas.union([idea.id])).sorted().joined(separator: ",") }
                            .buttonStyle(.bordered)
                    }
                }
                .padding(16).frame(maxWidth: .infinity, alignment: .leading)
                .background(Theme.surface, in: RoundedRectangle(cornerRadius: 18))
            }
        }
        if !hiddenIdeas.isEmpty && query.isEmpty {
            Button("Show \(hiddenIdeas.count) hidden idea\(hiddenIdeas.count == 1 ? "" : "s")") { hiddenIdeasRaw = "" }
                .font(.footnote).foregroundStyle(.secondary)
        }
        Color.clear.frame(height: 0)
            .sheet(item: $activeIdea, onDismiss: {
                // A follow-on screen opens only after the questions sheet has gone.
                if let pending = pendingIdea { pendingIdea = nil; run(pending.idea, pending.choice) }
            }) { idea in
                StarterIdeaSheet(idea: idea, defaultBotID: ideaBot?.id) { choice in pendingIdea = (idea, choice); activeIdea = nil }
            }
            .sheet(isPresented: Binding(get: { newBot != nil }, set: { if !$0 { newBot = nil } })) {
                NewBotSheet(initialDescription: newBot?.description ?? "", initialMachineID: newBot?.machineID)
            }
    }

    private func run(_ idea: StarterIdea, _ choice: StarterIdea.Choice) {
        let bot = choice.botID.flatMap { id in store.machines.filter(\.isSignedIn).flatMap(\.bots).first { $0.id == id } } ?? ideaBot
        switch idea.action {
        case .spaces: openSpace(HubRequest(.spaces, bot: bot))
        case .newBot: newBot = (choice.answers["role"] ?? "", choice.machineID)
        case .chat:
            guard let bot else { error = "Connect a machine to try this idea."; return }
            open(bot, idea.draft(choice.answers))
        }
    }

    private func icon(_ kind: String) -> String {
        switch kind {
        case "email": return "envelope"
        case "meeting": return "calendar"
        case "reminder": return "bell"
        case "document": return "doc.text"
        case "goal": return "target"
        default: return "checklist"
        }
    }
    private func refresh() async {
        guard !loading else { return }
        loading = true
        defer { loading = false }
        var next: [TaskEntry] = []
        var failed = 0
        // Each machine says whether suggestions are on. Only those feeds are read.
        await setup.loadAll(signedIn)
        for m in configured {
            guard let owner = m.pulseDefault else { continue }
            let epoch = m.planEpoch
            let root = (owner.path.isEmpty ? "~/.hermes" : owner.path) + "/proactive-tasks"
            do {
                let file = try await m.readText(path: root + "/feed.json", profile: owner.name)
                guard !file.truncated && !file.binary else { throw CocoaError(.fileReadCorruptFile) }
                if SuggestionSetting.feedHonoursSwitch(file.text) { setup.outdated.remove(m.id.uuidString) } else { setup.outdated.insert(m.id.uuidString) }
                var rows: [TaskEntry] = []
                let ranked = try ProactiveTask.decode(file.text).sorted {
                    if $0.priority != $1.priority { return $0.priority > $1.priority }
                    if $0.created_at != $1.created_at { return $0.created_at > $1.created_at }
                    return $0.id < $1.id
                }
                for task in ranked {
                    guard !Task.isCancelled, m.isSignedIn, m.planEpoch == epoch else { break }
                    if rows.count == 5 { break }
                    let entry = TaskEntry(machine: m, owner: owner, task: task, epoch: epoch)
                    do { _ = try await m.readText(path: entry.receipt, profile: owner.name) }
                    catch let e as GatewayClient.RPCError where e.code == 404 { rows.append(entry) }
                }
                if m.isSignedIn && m.planEpoch == epoch { next += rows }
            } catch let e as GatewayClient.RPCError where e.code == 404 { }
            catch { failed += 1 }
        }
        guard !Task.isCancelled else { return }
        entries = next.filter(\.current)
        failures = failed
    }
    private func dismiss(_ entry: TaskEntry) async {
        guard entry.current, busy.insert(entry.id).inserted else { return }
        defer { busy.remove(entry.id) }
        do {
            try await entry.machine.writeText(path: entry.receipt, text: "{\"dismissed\":true}", profile: entry.owner.name)
            if entry.current { dismissed.insert(entry.id); error = nil }
        } catch { if entry.current { self.error = "Couldn't dismiss this suggestion. Try again." } }
    }
}

/// Suggestions are opt-in per machine. The switch is saved on the machine, where its publisher checks it.
private struct SuggestionMachinesSheet: View {
    @Environment(AppStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var setup = SuggestionSetup.shared

    private var machines: [Machine] { store.machines.filter(\.isSignedIn) }
    private func note(_ m: Machine) -> String? {
        let id = m.id.uuidString
        if let failed = setup.saveError[id] { return failed }
        switch setup.state(of: m) {
        case nil: return "Checking…"
        case .noDefaultBot?: return "Needs exactly one default bot. Its profile holds the switch and the feed."
        case .unreachable?: return "Couldn't check this machine. Its suggestions stay hidden until it answers."
        case .on? where setup.outdated.contains(id):
            return "The publisher on this machine is an older copy that ignores this switch. Replace it with the current scripts/proactive_tasks.py."
        case .on?:
            switch setup.routine[id] {
            case .scheduled?: return "Its default bot looks for suggestions \(SuggestionRoutine.schedule)."
            case .absent?, .paused?: return "On, but the suggestion routine isn't scheduled. Routines you made yourself can still publish."
            case .foreign?: return SuggestionRoutine.foreign
            case .unknown?: return "Couldn't read this machine's routines."
            case nil: return nil
            }
        case .off?:
            switch setup.routine[id] {
            case .scheduled?: return "Publishing is off, but the suggestion routine is still scheduled."
            case .paused?: return "Publishing is off and the suggestion routine is paused."
            case .unknown?: return "Publishing is off. Couldn't read this machine's routines to check the suggestion routine."
            default: return nil
            }
        }
    }
    /// A leftover from a failed or cancelled step, or from another phone: offer to finish it.
    private func fix(_ m: Machine) -> (title: String, on: Bool)? {
        let state = setup.state(of: m), routine = setup.routine[m.id.uuidString]
        if state == .off && routine == .scheduled { return ("Pause suggestion routine", false) }
        if state == .on && (routine == .absent || routine == .paused) { return ("Schedule suggestion routine", true) }
        return nil
    }
    private func canChange(_ m: Machine) -> Bool {
        let state = setup.state(of: m)
        // An unreachable machine can be tried again; one without a default bot has nowhere to save.
        return state != nil && state != .noDefaultBot && !setup.saving.contains(m.id.uuidString)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    if machines.isEmpty { Text("Connect a machine first.").foregroundStyle(.secondary) }
                    ForEach(machines) { m in
                        Toggle(isOn: Binding(get: { setup.state(of: m) == .on }, set: { on in Task { await setup.set(m, on: on) } })) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(m.label)
                                if let note = note(m) { Text(note).font(.caption).foregroundStyle(.secondary) }
                            }
                        }
                        .tint(Theme.success)
                        .disabled(!canChange(m))
                        if let fix = fix(m) {
                            Button(fix.title) { Task { await setup.set(m, on: fix.on) } }.disabled(!canChange(m))
                        }
                    }
                } header: {
                    Text("Suggest from")
                } footer: {
                    Text("Off by default, and saved on the machine itself. The first time, turning a machine on also saves the publisher script into its default bot's folder; a different file already there is never overwritten. Turning a machine on adds one routine to its default bot, \"\(SuggestionRoutine.name)\", \(SuggestionRoutine.schedule). It asks that bot to look for suggestions with its own model. Turning a machine off closes publishing first, then pauses that routine. It is shown as paused only once the machine lists it that way, and a paused routine starts no runs. A run already in progress finishes and uses the model, but can't publish. The routine's own first step, checking the switch, is an instruction to the bot and not a guarantee. Routines you made yourself are never changed; pause those under the bot's Routines. Other machines aren't affected.")
                }
                Section {
                    Text("Suggestions are written on each machine by its bots, with the model set up for that bot. This phone doesn't write them.")
                    Text("A suggestion only opens a chat draft with the bot that published it. Nothing is sent until you send it.")
                    Text("Apps are connected per machine in Add capabilities. This screen doesn't connect apps or move data between machines.")
                } header: {
                    Text("Good to know")
                }
            }
            .listRowBackground(Theme.surface)
            .scrollContentBackground(.hidden)
            .background(Theme.background)
            .navigationTitle("Suggestion machines")
            .navigationBarTitleDisplayMode(.inline)
            .workspaceBar()
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("Done") { dismiss() }.fontWeight(.semibold) } }
            .task { await setup.loadAll(machines); await setup.loadRoutines(machines) }
            .refreshable { await setup.loadAll(machines); await setup.loadRoutines(machines) }
        }
        .tint(Theme.textPrimary)
        .presentationBackground(Theme.background)
    }
}

/// Built-in starter ideas, after Mazin's Muse-style Ideas feed (mazinb/mesher-tob 3967d4a): the ones that
/// work on any Hermes machine. Chat ideas only fill in a draft; nothing is sent until you send it.
struct StarterIdea: Identifiable, Hashable {
    enum Action: Hashable { case chat(String), newBot, spaces }
    struct Question: Identifiable, Hashable {
        let id: String
        let label: String
        var placeholder = ""
        /// Empty: a text answer.
        var options: [String] = []
    }

    let id: String
    let icon: String
    let title: String
    let detail: String
    var questions: [Question] = []
    let actionLabel: String
    let action: Action

    var needsBot: Bool { if case .chat = action { return true } else { return false } }
    /// Make a new Bot asks for a machine; every other idea asks which bot does it.
    var picksMachine: Bool { action == .newBot }

    /// What the idea's sheet hands back: the answers and who does it.
    struct Choice {
        var answers: [String: String]
        var botID: String?
        var machineID: UUID?
    }

    func draft(_ answers: [String: String]) -> String {
        guard case .chat(let prompt) = action else { return "" }
        let lines = questions.compactMap { q -> String? in
            let a = (answers[q.id] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            return a.isEmpty ? nil : "- \(q.label) \(a)"
        }
        return ([prompt] + lines).joined(separator: "\n")
    }

    static let all: [StarterIdea] = [
        StarterIdea(id: "space", icon: "🗂️", title: "Create a Space",
                    detail: "Follow a topic or project with its own researched updates and reading list.",
                    actionLabel: "Open Spaces", action: .spaces),
        StarterIdea(id: "bot", icon: "🤖", title: "Make a new Bot",
                    detail: "Spin up a focused assistant with its own personality, memory, routines and model.",
                    questions: [Question(id: "role", label: "What should this bot handle?", placeholder: "e.g. Research scout, travel planner")],
                    actionLabel: "Design new Bot", action: .newBot),
        StarterIdea(id: "web-artifact", icon: "🌐", title: "Create a web artifact",
                    detail: "Have Hermes build an interactive page, calculator or mini dashboard you can preview and share.",
                    questions: [Question(id: "kind", label: "What kind of web artifact?",
                                         options: ["Interactive dashboard", "Calculator / tool", "One-page brief", "Prototype UI"]),
                                Question(id: "topic", label: "Topic or data:", placeholder: "e.g. Portfolio allocation, sprint tracker")],
                    actionLabel: "Build web artifact", action: .chat("Build an interactive web artifact for me:")),
        StarterIdea(id: "scheduled-task", icon: "⏰", title: "Create a scheduled task",
                    detail: "A morning briefing, price watch or background check that reports back only when something changes.",
                    questions: [Question(id: "what", label: "What should run on schedule?", placeholder: "e.g. Weekday 8 AM calendar & weather brief"),
                                Question(id: "when", label: "Schedule:", options: ["Every morning", "Weekdays", "Weekly", "Hourly"])],
                    actionLabel: "Create scheduled task", action: .chat("Set up a recurring scheduled task for me:")),
        StarterIdea(id: "a2a", icon: "🔗", title: "Set up A2A messaging",
                    detail: "Let Hermes delegate work or exchange updates with another agent.",
                    questions: [Question(id: "target", label: "Target agent or endpoint:", placeholder: "e.g. Finance advisor, or a URL"),
                                Question(id: "goal", label: "Goal:", options: ["Run handshake test", "Set up recurring handoff", "Inspect connected agents"])],
                    actionLabel: "Test A2A messaging", action: .chat("Help me set up and test A2A messaging with another agent:")),
    ]
}

/// An idea's questions, then its action.
private struct StarterIdeaSheet: View {
    @Environment(AppStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    let idea: StarterIdea
    let defaultBotID: String?
    let go: (StarterIdea.Choice) -> Void
    @State private var answers: [String: String] = [:]
    @State private var botID: String?
    @State private var machineID: UUID?

    private var machines: [Machine] { store.machines.filter(\.isSignedIn) }
    private var bots: [Bot] { machines.flatMap(\.bots) }

    var body: some View {
        NavigationStack {
            Form {
                Section { Text(idea.detail).foregroundStyle(.secondary) }
                Section("Who does it") {
                    if idea.picksMachine {
                        Picker("Machine", selection: $machineID) {
                            ForEach(machines) { m in Text(m.label).tag(Optional(m.id)) }
                        }
                    } else {
                        Picker("Bot", selection: $botID) {
                            ForEach(machines) { m in
                                Section(m.label) {
                                    ForEach(m.bots) { b in Text(b.displayName).tag(Optional(b.id)) }
                                }
                            }
                        }
                        .pickerStyle(.navigationLink)
                        if machines.count > 1, let b = bots.first(where: { $0.id == botID }), let m = store.machine(b.machineID) {
                            LabeledContent("Machine", value: m.label)
                        }
                    }
                }
                ForEach(idea.questions) { q in
                    Section(q.label) {
                        if q.options.isEmpty {
                            TextField(q.placeholder, text: Binding(get: { answers[q.id] ?? "" }, set: { answers[q.id] = $0 }), axis: .vertical)
                        } else {
                            Picker(q.label, selection: Binding(get: { answers[q.id] ?? q.options[0] }, set: { answers[q.id] = $0 })) {
                                ForEach(q.options, id: \.self) { Text($0).tag($0) }
                            }
                            .labelsHidden()
                            .pickerStyle(.inline)
                        }
                    }
                }
                Section {
                    Button(idea.actionLabel) {
                        var filled = answers
                        for q in idea.questions where !q.options.isEmpty && filled[q.id] == nil { filled[q.id] = q.options[0] }
                        go(StarterIdea.Choice(answers: filled, botID: botID, machineID: machineID))
                    }
                    .fontWeight(.semibold)
                    .disabled(idea.picksMachine ? machineID == nil : botID == nil)
                } footer: {
                    if idea.needsBot { Text("Opens a chat with a draft you can edit. Nothing is sent until you send it.") }
                }
            }
            .navigationTitle("\(idea.icon) \(idea.title)")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .topBarLeading) { Button("Cancel") { dismiss() } } }
            .onAppear {
                if botID == nil { botID = defaultBotID ?? bots.first?.id }
                if machineID == nil { machineID = machines.first(where: \.isConnected)?.id ?? machines.first?.id }
            }
        }
        .presentationDetents([.large])
    }
}
