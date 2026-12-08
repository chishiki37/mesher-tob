import SwiftUI
import UIKit

@main
struct HermesApp: App {
    /// Applies the appearance to every window, so open sheets (Settings) switch live too;
    /// `.preferredColorScheme` alone doesn't reach a sheet that is already showing.
    private func applyAppearance(_ mode: AppearanceMode) {
        let style: UIUserInterfaceStyle = mode == .dark ? .dark : mode == .light ? .light : .unspecified
        for scene in UIApplication.shared.connectedScenes {
            (scene as? UIWindowScene)?.windows.forEach { $0.overrideUserInterfaceStyle = style }
        }
    }

    @State private var store = AppStore()
    @AppStorage("appearance") private var appearance: AppearanceMode = .dark

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(store)
                .preferredColorScheme(appearance.colorScheme)
                .task { await store.connectAll() }
                .onAppear { applyAppearance(appearance) }
                .onChange(of: appearance) { _, mode in applyAppearance(mode) }
        }
    }
}

/// Two tabs: **Bots** (the default, Bot Mode across every machine) and
/// **Chats** (every ordinary conversation, newest first). Each tab keeps its
/// own navigation stack; Settings is on both tabs' top bars.
struct RootView: View {
    enum Tab: Hashable { case bots, chats }

    @Environment(AppStore.self) private var store
    @Environment(\.scenePhase) private var scenePhase
    @State private var tab: Tab = .bots
    @State private var botsPath: [ChatRoute] = []
    @State private var chatsPath: [ChatRoute] = []
    @State private var showSettings = false

    var body: some View {
        TabView(selection: $tab) {
            NavigationStack(path: $botsPath) {
                BotsHomeView(showSettings: $showSettings)
                    .navigationDestination(for: ChatRoute.self, destination: destination)
            }
            .environment(\.openChatRoute, { route in botsPath.append(route) })
            .tabItem { Label("Bots", systemImage: "person.2.fill") }
            .tag(Tab.bots)

            NavigationStack(path: $chatsPath) {
                ChatsView(showSettings: $showSettings)
                    .navigationDestination(for: ChatRoute.self, destination: destination)
            }
            .environment(\.openChatRoute, { route in chatsPath.append(route) })
            .tabItem { Label("Chats", systemImage: "bubble.left.and.bubble.right.fill") }
            .tag(Tab.chats)
        }
        .tint(Theme.textPrimary)
        .toolbarBackground(Theme.background, for: .tabBar)
        .toolbarBackground(.visible, for: .tabBar)
        .sheet(isPresented: $showSettings) {
            SettingsView().presentationBackground(Theme.background)
        }
        .onAppear { if !store.anySignedIn { showSettings = true } }
        .onChange(of: botsPath) { old, new in pathChanged(old, new, visible: tab == .bots) }
        .onChange(of: chatsPath) { old, new in pathChanged(old, new, visible: tab == .chats) }
        .onChange(of: tab) { _, newTab in
            // Re-attach the chat on top of the tab you switch to (only one chat is live at a time).
            let top = (newTab == .bots ? botsPath : chatsPath).last
            reopen(top)
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active { Task { await store.wakeAll() } }
        }
    }

    @ViewBuilder
    private func destination(_ route: ChatRoute) -> some View {
        switch route {
        case .bot(let bot):
            BotChatView(bot: bot)
        case .side(let bot, let sid, let title):
            BotChatView(bot: bot, sideSessionID: sid, isSideChat: true, initialTitle: title)
        case .group(let mid, let rid, let name):
            GroupChatView(machineID: mid, roomID: rid, name: name)
        }
    }

    private func pathChanged(_ old: [ChatRoute], _ new: [ChatRoute], visible: Bool) {
        guard visible else { return }
        if new.isEmpty { store.closeChats(); return }
        // Popping back onto an earlier chat re-attaches it.
        if new.count < old.count { reopen(new.last) }
    }

    private func reopen(_ route: ChatRoute?) {
        switch route {
        case .bot(let b)?: store.openBotChat(b)
        case .side(let b, let sid, _)?: store.openBotChat(b, sessionID: sid, side: true)
        case .group(let mid, let rid, let name)?: store.openGroup(machineID: mid, roomID: rid, name: name)
        case nil: break
        }
    }
}
