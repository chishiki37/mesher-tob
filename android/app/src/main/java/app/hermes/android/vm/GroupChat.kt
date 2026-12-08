package app.hermes.android.vm

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.hermes.android.core.AppScope
import app.hermes.android.core.Haptics
import app.hermes.android.core.arr
import app.hermes.android.core.bool
import app.hermes.android.core.dbl
import app.hermes.android.core.get
import app.hermes.android.core.newId
import app.hermes.android.core.str
import app.hermes.android.model.RoomMessage
import app.hermes.android.net.GatewayClient
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference

/**
 * A Bot Mode group chat: a room hosted by one machine's gateway where several bots deliberate.
 * Messages are the room's append-only log (`groups.log`); `groups.changed` events and a slow poll pull new entries.
 */
class GroupChat(machine: Machine, val roomID: String, name: String) {
    private val machineRef = WeakReference(machine)
    val machine: Machine? get() = machineRef.get()

    var name by mutableStateOf(name)
    var messages by mutableStateOf<List<RoomMessage>>(emptyList())
    var members by mutableStateOf<List<String>>(emptyList())
    var working by mutableStateOf<List<String>>(emptyList())
    var isWorking by mutableStateOf(false)
    var isLoading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var draft by mutableStateOf("")

    private var cursor = 0
    private var pollJob: Job? = null

    fun close() { pollJob?.cancel(); pollJob = null }

    suspend fun load() {
        isLoading = messages.isEmpty()
        poll()
        isLoading = false
        pollJob?.cancel()
        pollJob = AppScope.launch {
            while (true) {
                delay(if (isWorking) 3_000 else 12_000)
                poll()
            }
        }
    }

    suspend fun poll() {
        val g = machine?.gateway ?: return
        if (g.state != GatewayClient.State.Ready) return
        try {
            var more = true
            while (more) {
                val res = g.request("groups.log", mapOf("room_id" to roomID, "since_seq" to cursor, "limit" to 200))
                val new = res["events"].arr.orEmpty().mapNotNull { RoomMessage.fromEvent(it) }
                val known = messages.map { it.id }.toSet()
                messages = messages + new.filter { it.id !in known }
                cursor = res["cursor"].dbl?.toInt() ?: cursor
                more = res["has_more"].bool ?: false
            }
            val state = g.request("groups.state", mapOf("room_id" to roomID))
            state["room"]?.let { room ->
                name = room["name"].str ?: name
                members = room["members"].arr.orEmpty().mapNotNull { it["profile"].str ?: it["handle"].str }
            }
            val driver = state["driver_status"]
            isWorking = driver["working"].bool ?: false
            working = driver["member_activity"].arr.orEmpty().filter { it["status"].str == "running" }.mapNotNull { it["member_id"].str }
            driver["last_error"].str?.takeIf { it.isNotEmpty() }?.let { error = it }
        } catch (e: Exception) {
            error = e.message
        }
    }

    suspend fun send() {
        val text = draft.trim()
        val g = machine?.gateway ?: return
        if (text.isEmpty()) return
        draft = ""
        Haptics.tap()
        val eventID = newId()
        try {
            g.request("groups.send", mapOf("room_id" to roomID, "event_id" to eventID, "payload" to mapOf("text" to text, "thread_id" to eventID)))
            isWorking = true
            poll()
        } catch (e: Exception) {
            draft = text
            error = e.message
        }
    }

    suspend fun stop() {
        val g = machine?.gateway ?: return
        Haptics.soft()
        try { g.request("groups.stop", mapOf("room_id" to roomID, "cancel_id" to newId())) } catch (_: Exception) {}
        poll()
    }

    suspend fun leave() {
        val g = machine?.gateway ?: return
        g.request("groups.disband", mapOf("room_id" to roomID))
        machine?.loadRooms()
    }
}
