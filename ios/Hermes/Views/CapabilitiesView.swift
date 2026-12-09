import SwiftUI

// "Add capabilities": Grok-style "Connect apps" for Hermes. Two kinds of capability, both per bot:
//  - Apps: Hermes's hosted connectors (Gmail, Notion, Google Calendar…), the Webapp's Capabilities →
//    Apps tab (`connectors.catalog`, `connectors.list`, `connectors.connect`, `connectors.operation.status`).
//    Connecting opens the provider's sign-in in the browser; the machine finishes the link.
//  - Skills: the Skills Hub (`skills.manage` browse / search / install).

struct ConnectorApp: Identifiable, Hashable {
    var id: String { slug }
    let slug: String
    let name: String
    let description: String
    let category: String
    let logoURL: URL?
}

struct HubSkill: Identifiable, Hashable {
    var id: String { identifier ?? name }
    let name: String
    let description: String
    let source: String
    let identifier: String?
}

/// One app's sign-in as the machine tracks it.
struct ConnectOperation {
    let opID: String
    let settled: Bool
    let state: String          // pending / initiated / connected / skipped / failed / expired / not_connected
    let connectURL: URL?
    let detail: String?
}

extension Machine {
    func connectorCatalog(_ bot: Bot) async throws -> [ConnectorApp] {
        let res = try await gateway.request("connectors.catalog", ["profile": bot.name], timeout: 60)
        return (res["connectors"]?.array ?? []).compactMap { c in
            guard let slug = c["slug"]?.string else { return nil }
            return ConnectorApp(slug: slug, name: c["name"]?.string ?? slug, description: c["description"]?.string ?? "",
                                category: c["category"]?.string ?? "", logoURL: c["logo_url"]?.string.flatMap(URL.init(string:)))
        }
    }

    /// Which apps this bot's machine has connected. `available` is false when the machine can't offer apps.
    func connectorStates(_ bot: Bot) async throws -> (available: Bool, connected: Set<String>) {
        let res = try await gateway.request("connectors.list", ["owner": ["type": "account"], "profile": bot.name], timeout: 60)
        let rows = res["connectors"]?.array ?? []
        return (res["available"]?.bool ?? false,
                Set(rows.filter { $0["connected"]?.bool == true }.compactMap { $0["connector"]?.string }))
    }

    func connectApp(_ slug: String, bot: Bot) async throws -> ConnectOperation {
        let res = try await gateway.request("connectors.connect",
                                            ["owner": ["type": "account"], "connectors": [slug], "profile": bot.name], timeout: 90)
        return Self.operation(res, slug: slug)
    }

    func connectStatus(_ opID: String, slug: String, bot: Bot) async throws -> ConnectOperation {
        let res = try await gateway.request("connectors.operation.status",
                                            ["owner": ["type": "account"], "op_id": opID, "profile": bot.name], timeout: 30)
        return Self.operation(res, slug: slug)
    }

    private static func operation(_ res: JSONValue, slug: String) -> ConnectOperation {
        let targets = res["targets"]?.array ?? []
        let t = targets.first { $0["name"]?.string == slug } ?? targets.first
        return ConnectOperation(opID: res["op_id"]?.string ?? "", settled: res["settled"]?.bool ?? false,
                                state: t?["state"]?.string ?? "pending",
                                connectURL: t?["connect_url"]?.string.flatMap(URL.init(string:)),
                                detail: t?["detail"]?.string ?? t?["instructions"]?.string)
    }

    func browseSkills(_ bot: Bot) async throws -> [HubSkill] {
        let res = try await gateway.request("skills.manage", ["action": "browse", "query": "1", "page": 1, "page_size": 30,
                                                              "profile": bot.name], timeout: 60)
        return (res["items"]?.array ?? []).compactMap(Self.hubSkill)
    }

    func searchSkills(_ q: String, bot: Bot) async throws -> [HubSkill] {
        let res = try await gateway.request("skills.manage", ["action": "search", "query": q, "profile": bot.name], timeout: 60)
        return (res["results"]?.array ?? []).compactMap(Self.hubSkill)
    }

    private static func hubSkill(_ j: JSONValue) -> HubSkill? {
        guard let n = j["name"]?.string, !n.isEmpty else { return nil }
        return HubSkill(name: n, description: j["description"]?.string ?? "", source: j["source"]?.string ?? "",
                        identifier: j["identifier"]?.string)
    }
}

/// The home screen's grid+ button.
struct CapabilitiesButton: View {
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            Image(systemName: "square.grid.2x2")
                .font(.system(size: 20, weight: .medium))
                .overlay(alignment: .bottomTrailing) {
                    Image(systemName: "plus").font(.system(size: 11, weight: .heavy)).offset(x: 6, y: 6)
                }
                .foregroundStyle(Theme.textPrimary)
                .frame(width: 56, height: 56)
                .background(.ultraThinMaterial, in: Circle())
                .overlay(Circle().stroke(Theme.strokeStrong))
                .shadow(color: .black.opacity(0.25), radius: 10, y: 4)
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Add capabilities")
    }
}

struct CapabilitiesSheet: View {
    @Environment(AppStore.self) private var store
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @Environment(\.scenePhase) private var scenePhase

    enum Filter: Hashable { case all, apps, skills, category(String) }

    @State private var machineID: UUID?
    @State private var filter: Filter = .all
    @State private var query = ""
    @State private var apps: [ConnectorApp] = []
    @State private var appsAvailable = true
    @State private var appsReason: String?
    @State private var connected: Set<String> = []
    @State private var connecting: [String: String] = [:]      // slug → status line
    @State private var featured: [HubSkill] = []
    @State private var found: [HubSkill] = []
    /// Skill names each bot on the machine already has.
    @State private var installedByBot: [String: Set<String>] = [:]
    @State private var installing: Set<String> = []
    @State private var loading = false
    @State private var error: String?

    private var machines: [Machine] { store.machines.filter { $0.isConnected && !$0.bots.isEmpty } }
    /// The chosen machine, and the bot whose profile answers machine-wide questions (its default bot).
    private var scope: (Machine, Bot)? {
        guard let m = machines.first(where: { $0.id == machineID }) ?? machines.first,
              let b = m.bots.first(where: \.isDefault) ?? m.bots.first else { return nil }
        return (m, b)
    }
    /// A skill counts as added once every bot on the machine has it.
    private func isInstalled(_ s: HubSkill) -> Bool {
        guard let m = scope?.0, !m.bots.isEmpty else { return false }
        return m.bots.allSatisfy { installedByBot[$0.name]?.contains(s.name) == true }
    }

    private var categories: [String] {
        Array(Set(apps.map(\.category).filter { !$0.isEmpty })).sorted()
    }

    private var shownApps: [ConnectorApp] {
        guard filter != .skills else { return [] }
        var list = apps
        if case .category(let c) = filter { list = list.filter { $0.category == c } }
        let q = query.trimmingCharacters(in: .whitespaces)
        if !q.isEmpty { list = list.filter { $0.name.localizedCaseInsensitiveContains(q) || $0.description.localizedCaseInsensitiveContains(q) } }
        // Connected first, then by name.
        return list.sorted { (connected.contains($0.slug) ? 0 : 1, $0.name) < (connected.contains($1.slug) ? 0 : 1, $1.name) }
    }

    private var shownSkills: [HubSkill] {
        switch filter { case .apps, .category: return [] default: break }
        return query.trimmingCharacters(in: .whitespaces).isEmpty ? featured : found
    }

    var body: some View {
        NavigationStack {
            List {
                if case let (m, b)? = scope {
                    if machines.count > 1 {
                        Section {
                            Menu {
                                ForEach(machines) { mm in
                                    Button { machineID = mm.id } label: {
                                        if mm.id == m.id { Label(mm.label, systemImage: "checkmark") } else { Text(mm.label) }
                                    }
                                }
                            } label: {
                                HStack(spacing: 10) {
                                    Image(systemName: "desktopcomputer").foregroundStyle(Theme.textSecondary)
                                    Text(m.label).font(.subheadline.weight(.semibold)).foregroundStyle(Theme.textPrimary)
                                    Spacer()
                                    Image(systemName: "chevron.up.chevron.down").font(.caption).foregroundStyle(Theme.textSecondary)
                                }
                            }
                        }
                        .listRowBackground(Theme.surface)
                    }

                    Section {
                        chips
                            .listRowInsets(EdgeInsets())
                            .listRowBackground(Color.clear)
                    }

                    if let error {
                        Text(error).font(.footnote).foregroundStyle(Theme.danger).listRowBackground(Color.clear)
                    }

                    if filter != .skills {
                        Section {
                            if !appsAvailable {
                                VStack(alignment: .leading, spacing: 6) {
                                    Text("Apps aren't turned on for \(m.label).").font(.footnote.weight(.semibold)).foregroundStyle(Theme.textPrimary)
                                    Text("Hermes offers apps only when the machine is signed in to a Nous account that has apps, and apps aren't switched off in its settings. Check Hermes on that machine (Settings → Providers).")
                                        .font(.footnote).foregroundStyle(Theme.textSecondary)
                                    if let appsReason {
                                        Text("\(m.label) says: \(appsReason)").font(.caption).foregroundStyle(Theme.textTertiary)
                                    }
                                }
                            } else if loading && apps.isEmpty {
                                ProgressView().frame(maxWidth: .infinity)
                            } else if shownApps.isEmpty {
                                Text(query.isEmpty ? "No apps here." : "No apps match.").font(.footnote).foregroundStyle(Theme.textTertiary)
                            }
                            ForEach(shownApps) { app in appRow(app, bot: b, machine: m) }
                        } header: { header("Apps", count: shownApps.count) } footer: {
                            if appsAvailable && !apps.isEmpty {
                                Text("Apps connected here are available to the bots on \(m.label).")
                            }
                        }
                        .listRowBackground(Theme.surface)
                    }

                    if filter == .all || filter == .skills {
                        Section {
                            if shownSkills.isEmpty {
                                Text(loading ? "Loading…" : (query.isEmpty ? "No featured skills right now." : "No skills match. Press Search on the keyboard to search the Skills Hub."))
                                    .font(.footnote).foregroundStyle(Theme.textTertiary)
                            }
                            ForEach(shownSkills) { s in skillRow(s, bot: b, machine: m) }
                        } header: { header(query.isEmpty ? "Featured skills" : "Skills", count: shownSkills.count) } footer: {
                            Text("Skills are added to every bot on \(m.label). To remove one from a single bot, open that bot's Skills.")
                        }
                        .listRowBackground(Theme.surface)
                    }
                } else {
                    Text("Connect a machine first.").foregroundStyle(Theme.textSecondary)
                }
            }
            .scrollContentBackground(.hidden)
            .background(Theme.background)
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search apps and skills")
            .onSubmit(of: .search) { Task { await search() } }
            .onChange(of: query) { _, q in if q.isEmpty { found = [] } }
            .navigationTitle("Add capabilities")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button { dismiss() } label: { Image(systemName: "xmark") }.accessibilityLabel("Close")
                }
                ToolbarItem(placement: .topBarTrailing) {
                    if !connected.isEmpty {
                        Text("\(connected.count) connected").font(.footnote.weight(.semibold)).foregroundStyle(Theme.textSecondary)
                    }
                }
            }
            .refreshable { await load() }
            .task(id: scope?.0.id) { await load() }
            // Coming back from the browser: pick up a connection the machine just finished.
            .onChange(of: scenePhase) { _, phase in if phase == .active { Task { await refreshConnected() } } }
        }
        .tint(Theme.textPrimary)
        .presentationBackground(Theme.background)
    }

    private var chips: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                chip("All", .all)
                chip("Apps", .apps)
                chip("Skills", .skills)
                ForEach(categories, id: \.self) { c in chip(c.capitalized, .category(c)) }
            }
            .padding(.horizontal, 4)
            .padding(.vertical, 6)
        }
    }

    private func chip(_ title: String, _ f: Filter) -> some View {
        Button { withAnimation(.snappy) { filter = f } } label: {
            Text(title).font(.subheadline.weight(.medium))
                .padding(.horizontal, 14).frame(height: 34)
                .foregroundStyle(filter == f ? Theme.onPrimary : Theme.textPrimary)
                .background(filter == f ? Theme.textPrimary : Theme.surfaceRaised, in: Capsule())
        }
        .buttonStyle(.plain)
    }

    private func header(_ title: String, count: Int) -> some View {
        HStack { Text(title); Spacer(); if count > 0 { Text("\(count)") } }
    }

    private func appRow(_ app: ConnectorApp, bot: Bot, machine: Machine) -> some View {
        HStack(spacing: 12) {
            AsyncImage(url: app.logoURL) { img in img.resizable().scaledToFit() } placeholder: {
                Text(String(app.name.prefix(1))).font(.headline).foregroundStyle(Theme.textSecondary)
            }
            .frame(width: 30, height: 30)
            .frame(width: 44, height: 44)
            .background(.white, in: RoundedRectangle(cornerRadius: 11, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 11, style: .continuous).stroke(Theme.stroke))
            VStack(alignment: .leading, spacing: 2) {
                Text(app.name).font(.subheadline.weight(.semibold)).foregroundStyle(Theme.textPrimary)
                Text(connecting[app.slug] ?? app.description).font(.caption).foregroundStyle(Theme.textSecondary).lineLimit(2)
            }
            Spacer(minLength: 8)
            if connected.contains(app.slug) {
                pill("Connected", filled: false) {}.disabled(true)
            } else if connecting[app.slug] != nil {
                ProgressView().controlSize(.small)
            } else {
                pill("Connect", filled: true) { Task { await connect(app, bot: bot, machine: machine) } }
            }
        }
        .padding(.vertical, 4)
    }

    private func skillRow(_ s: HubSkill, bot: Bot, machine: Machine) -> some View {
        HStack(spacing: 12) {
            Image(systemName: "puzzlepiece.extension").font(.title3).foregroundStyle(Theme.textSecondary)
                .frame(width: 44, height: 44)
                .background(Theme.surfaceRaised, in: RoundedRectangle(cornerRadius: 11, style: .continuous))
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 6) {
                    Text(s.name).font(.subheadline.weight(.semibold)).foregroundStyle(Theme.textPrimary)
                    if !s.source.isEmpty {
                        Text(s.source).font(.caption2.weight(.semibold)).foregroundStyle(Theme.textSecondary)
                            .padding(.horizontal, 6).padding(.vertical, 2).background(Theme.surfaceRaised, in: Capsule())
                    }
                }
                if !s.description.isEmpty {
                    Text(s.description).font(.caption).foregroundStyle(Theme.textSecondary).lineLimit(2)
                }
            }
            Spacer(minLength: 8)
            if isInstalled(s) {
                pill("Added", filled: false) {}.disabled(true)
            } else if installing.contains(s.id) {
                ProgressView().controlSize(.small)
            } else {
                pill("Add", filled: true) { Task { await install(s, bot: bot, machine: machine) } }
            }
        }
        .padding(.vertical, 4)
    }

    private func pill(_ title: String, filled: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title).font(.footnote.weight(.semibold))
                .padding(.horizontal, 14).frame(height: 32)
                .foregroundStyle(filled ? Theme.onPrimary : Theme.textSecondary)
                .background(filled ? Theme.textPrimary : Theme.surfaceRaised, in: Capsule())
        }
        .buttonStyle(.plain)
    }

    // MARK: Data

    private func load() async {
        guard case let (m, b)? = scope else { return }
        // Start clean: nothing from the previous machine may linger while this one loads.
        apps = []; connected = []; featured = []; found = []; installedByBot = [:]
        appsAvailable = true; appsReason = nil; error = nil
        loading = true
        defer { if scope?.0.id == m.id { loading = false } }
        let c = await Self.attempt { try await m.connectorCatalog(b) }
        let s = await Self.attempt { try await m.connectorStates(b) }
        let f = await Self.attempt { try await m.browseSkills(b) }
        var have: [String: Set<String>] = [:]
        for bot in m.bots { have[bot.name] = Set(((try? await m.installedSkills(for: bot)) ?? []).map(\.name)) }
        // A switch to another machine cancelled this load: drop what it found.
        guard !Task.isCancelled, scope?.0.id == m.id else { return }
        apps = c.value ?? []
        let available = s.value?.available ?? false
        appsAvailable = available || !apps.isEmpty
        appsReason = appsAvailable ? nil : (c.error ?? s.error)
        connected = available ? (s.value?.connected ?? []) : []
        featured = f.value ?? []
        installedByBot = have
        if let e = f.error, featured.isEmpty { error = "Couldn't load skills from \(m.label): \(e)" }
    }

    /// A result or the machine's error message, so the screen can say why something is missing.
    private static func attempt<T>(_ body: () async throws -> T) async -> (value: T?, error: String?) {
        do { return (try await body(), nil) } catch { return (nil, error.localizedDescription) }
    }

    private func refreshConnected() async {
        guard case let (m, b)? = scope, let s = try? await m.connectorStates(b), s.available else { return }
        connected = s.connected
    }

    private func search() async {
        guard case let (m, b)? = scope else { return }
        let q = query.trimmingCharacters(in: .whitespaces)
        guard !q.isEmpty, filter != .apps else { return }
        do { found = try await m.searchSkills(q, bot: b) } catch { self.error = error.localizedDescription }
    }

    /// Adds the skill to every bot on the machine that doesn't have it yet.
    private func install(_ s: HubSkill, bot _: Bot, machine: Machine) async {
        installing.insert(s.id)
        defer { installing.remove(s.id) }
        var failed: [String] = []
        for b in machine.bots where installedByBot[b.name]?.contains(s.name) != true {
            do {
                try await machine.installSkill(s.identifier ?? s.name, bot: b)
                installedByBot[b.name, default: []].insert(s.name)
            } catch {
                failed.append(b.displayName)
            }
        }
        if failed.isEmpty { Haptics.success() }
        else { self.error = "Couldn't add \(s.name) to \(failed.joined(separator: ", "))." }
    }

    /// Starts the app's sign-in on the machine, opens the provider's page once the machine has the link,
    /// and follows the operation until it connects, fails or times out (about 5 minutes).
    private func connect(_ app: ConnectorApp, bot: Bot, machine: Machine) async {
        error = nil
        connecting[app.slug] = "Starting sign-in…"
        defer { connecting[app.slug] = nil }
        do {
            var op = try await machine.connectApp(app.slug, bot: bot)
            var opened = false
            for _ in 0..<150 {
                if op.state == "connected" { connected.insert(app.slug); Haptics.success(); return }
                if ["failed", "expired", "skipped"].contains(op.state) {
                    error = op.detail ?? "\(app.name) didn't connect. Try again."
                    return
                }
                if let url = op.connectURL, !opened {
                    opened = true
                    connecting[app.slug] = "Finish signing in to \(app.name) in the browser…"
                    openURL(url)
                }
                if op.settled { break }
                try await Task.sleep(for: .seconds(2))
                guard !op.opID.isEmpty else { break }
                op = try await machine.connectStatus(op.opID, slug: app.slug, bot: bot)
            }
            await refreshConnected()
            if !connected.contains(app.slug) && !opened {
                error = op.detail ?? "\(app.name) needs setting up in Hermes on \(machine.label)."
            }
        } catch {
            self.error = error.localizedDescription
        }
    }
}
