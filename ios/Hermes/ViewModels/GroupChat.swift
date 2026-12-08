import Foundation
import Observation

/// A Bot Mode group chat: a room hosted by one machine's gateway where several
/// bots deliberate. Messages are the room's append-only log (`groups.log`);
/// `groups.changed` events (with a slow poll as backstop) pull new entries.
@MainActor
@Observable
final class GroupChat: Identifiable {
    let roomID: String
    nonisolated let id: String
    @ObservationIgnored private(set) weak var machine: Machine?
    var name: String

    var messages: [RoomMessage] = []
    var members: [String] = []
    var working: [String] = []        // member profiles with a live task
    var isWorking = false
    var isLoading = false
    var error: String?
    var draft = ""

    @ObservationIgnored private var cursor = 0
    @ObservationIgnored private var pollTask: Task<Void, Never>?

    init(machine: Machine, roomID: String, name: String) {
        self.machine = machine
        self.roomID = roomID
        self.id = roomID
        self.name = name
    }

    func close() { pollTask?.cancel(); pollTask = nil }

    func load() async {
        isLoading = messages.isEmpty
        defer { isLoading = false }
        await poll()
        pollTask?.cancel()
        pollTask = Task { [weak self] in
            while !Task.isCancelled {
                let busy = self?.isWorking ?? false
                try? await Task.sleep(for: .seconds(busy ? 3 : 12))
                guard let self, !Task.isCancelled else { return }
                await self.poll()
            }
        }
    }

    func poll() async {
        guard let g = machine?.gateway, g.state == .ready else { return }
        do {
            var more = true
            while more {
                let res = try await g.request("groups.log", ["room_id": roomID, "since_seq": cursor, "limit": 200])
                let new = (res["events"]?.array ?? []).compactMap(RoomMessage.init(event:))
                let known = Set(messages.map(\.id))
                messages += new.filter { !known.contains($0.id) }
                cursor = Int(res["cursor"]?.double ?? Double(cursor))
                more = res["has_more"]?.bool ?? false
            }
            let state = try await g.request("groups.state", ["room_id": roomID])
            if let room = state["room"] {
                name = room["name"]?.string ?? name
                members = (room["members"]?.array ?? []).compactMap { $0["profile"]?.string ?? $0["handle"]?.string }
            }
            let driver = state["driver_status"]
            isWorking = driver?["working"]?.bool ?? false
            working = (driver?["member_activity"]?.array ?? [])
                .filter { $0["status"]?.string == "running" }
                .compactMap { $0["member_id"]?.string }
            if let e = driver?["last_error"]?.string, !e.isEmpty { error = e }
        } catch {
            self.error = error.localizedDescription
        }
    }

    func send() async {
        let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, let g = machine?.gateway else { return }
        draft = ""
        Haptics.tap()
        let eventID = UUID().uuidString.lowercased()
        do {
            try await g.request("groups.send", ["room_id": roomID, "event_id": eventID,
                                                "payload": ["text": text, "thread_id": eventID]])
            isWorking = true
            await poll()
        } catch {
            draft = text
            self.error = error.localizedDescription
        }
    }

    func stop() async {
        guard let g = machine?.gateway else { return }
        Haptics.soft()
        _ = try? await g.request("groups.stop", ["room_id": roomID, "cancel_id": UUID().uuidString.lowercased()])
        await poll()
    }

    func leave() async throws {
        guard let g = machine?.gateway else { return }
        try await g.request("groups.disband", ["room_id": roomID])
        await machine?.loadRooms()
    }
}
