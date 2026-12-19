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
    let open: (Bot, String) -> Void
    @State private var entries: [TaskEntry] = []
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
                    ContentUnavailableView(query.isEmpty ? "No suggestions yet" : "No matches", systemImage: "checklist",
                        description: Text(query.isEmpty ? "Tasks published by your connected Hermes bots will appear here." : "Try a different search."))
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
