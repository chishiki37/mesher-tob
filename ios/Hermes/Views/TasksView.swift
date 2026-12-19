import SwiftUI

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

    private var machinesKey: String {
        store.machines.filter(\.isSignedIn).map { "\($0.id):\($0.planEpoch):\($0.bots.map(\.name).joined(separator: ","))" }.joined(separator: "|")
    }
    private var visible: [TaskEntry] {
        entries.filter { $0.current && !dismissed.contains($0.id) && $0.task.expires_at > Int64(Date().timeIntervalSince1970) }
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
                Text("Your bots surface important work. Review a suggestion before starting a chat.").font(.subheadline).foregroundStyle(.secondary)
                if loading && visible.isEmpty { ProgressView().frame(maxWidth: .infinity).padding() }
                if let error { Text(error).font(.footnote).foregroundStyle(Theme.danger) }
                if failures > 0 { Text("Couldn't refresh \(failures) machine(s). Pull to retry.").font(.footnote).foregroundStyle(.secondary) }
                if !loading && visible.isEmpty {
                    if query.isEmpty {
                        Text("No suggestions yet. Tasks your Hermes bots publish will appear here.")
                            .font(.footnote).foregroundStyle(.secondary)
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
                ideasSection
            }.frame(maxWidth: Theme.maxContentWidth, alignment: .leading).padding(20).frame(maxWidth: .infinity)
        }
        .background(Theme.background)
        .navigationTitle("Tasks").navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarLeading) { MenuToggle(action: menu) }
            ToolbarItem(placement: .topBarTrailing) { Button { Task { await refresh() } } label: { Image(systemName: "arrow.clockwise") }.accessibilityLabel("Refresh tasks").disabled(loading) }
        }
        .safeAreaInset(edge: .bottom) { HomeDock(query: $query, selected: .tasks, placeholder: "Search tasks", selectTab: selectTab, capabilities: capabilities) }
        .refreshable { await refresh() }
        .task(id: machinesKey + String(describing: scenePhase)) {
            entries = []; dismissed = []
            guard scenePhase == .active else { return }
            while !Task.isCancelled {
                await refresh()
                try? await Task.sleep(for: .seconds(60))
            }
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
        for m in store.machines where m.isSignedIn {
            guard let owner = m.pulseDefault else { continue }
            let epoch = m.planEpoch
            let root = (owner.path.isEmpty ? "~/.hermes" : owner.path) + "/proactive-tasks"
            do {
                let file = try await m.readText(path: root + "/feed.json", profile: owner.name)
                guard !file.truncated && !file.binary else { throw CocoaError(.fileReadCorruptFile) }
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
        } catch { if entry.current { self.error = "Couldn't dismiss this task. Try again." } }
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
