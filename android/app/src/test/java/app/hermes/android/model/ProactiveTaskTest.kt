package app.hermes.android.model

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class ProactiveTaskTest {
    private val json = """
        {"version":1,"tasks":[
        {"id":"report","title":"Review report","reason":"Due soon","context":"Draft only","source":"default","kind":"document","priority":80,"created_at":1,"expires_at":200},
        {"id":"../escape","title":"Invalid","reason":"Due","context":"Draft","source":"default","kind":"custom","priority":100,"created_at":1,"expires_at":200},
        {"id":"expired","title":"Expired","reason":"Due","context":"Draft","source":"default","kind":"custom","priority":100,"created_at":1,"expires_at":50}
        ]}
    """.trimIndent()

    @Test fun filtersExpiredAndUnsafeIds() {
        val tasks = ProactiveTask.decode(json, 100)
        assertEquals(listOf("report"), tasks.map { it.id })
        assertTrue(tasks.single().draft.contains("Ask me before taking external actions"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnknownVersion() {
        ProactiveTask.decode(json.replace("\"version\":1", "\"version\":2"), 100)
    }

    private val known = listOf("a", "b", "c")

    @Test fun switchIsOffUnlessTheMachineSaysOn() {
        assertEquals("{\"version\":1,\"enabled\":true}", SuggestionSetting(true).json)
        assertEquals("{\"version\":1,\"enabled\":false}", SuggestionSetting(false).json)
        assertTrue(SuggestionSetting.decode(SuggestionSetting(true).json).enabled)
        for (off in listOf("", "not json", "[]", "null", "{\"enabled\":true}", "{\"version\":2,\"enabled\":true}",
            "{\"version\":1,\"enabled\":1}", "{\"version\":1,\"enabled\":\"true\"}", "{\"version\":1}", SuggestionSetting(false).json)) {
            assertFalse(off, SuggestionSetting.decode(off).enabled)
        }
    }

    @Test fun savingCountsOnlyWhenTheMachineConfirms() {
        fun problem(wanted: Boolean, saved: Boolean, says: Boolean?) = SuggestionSetting.saveProblem(wanted, saved, says, "Mac")
        assertNull(problem(true, true, true))
        assertNull(problem(false, true, false))
        assertNull(problem(true, false, true))
        assertTrue(problem(true, false, false)!!.contains("proactive_tasks.py --status"))
        assertTrue(problem(true, false, null)!!.contains("Couldn't save this on Mac"))
        assertTrue(problem(true, true, null)!!.contains("Couldn't confirm"))
        assertEquals("Mac didn't keep the change. Try again.", problem(true, true, false))
        assertNotNull(problem(false, false, true))
        // Retry after the folder exists: the same request now succeeds and the problem clears.
        assertNull(problem(true, true, true))
    }

    private val prompt = SuggestionRoutine.prompt("~/.hermes", "default")
    private val ours = SuggestionRoutine.Job("j1", SuggestionRoutine.NAME, prompt, true)
    private val oursPaused = ours.copy(enabled = false)
    private val legacy = SuggestionRoutine.Job("j2", "Morning suggestions", "Publish each via proactive_tasks.py", true)
    private val lookalike = SuggestionRoutine.Job("j3", SuggestionRoutine.NAME, "My own routine", true)
    private fun steps(on: Boolean, publisher: SuggestionRoutine.Publisher = SuggestionRoutine.Publisher.CURRENT, jobs: List<SuggestionRoutine.Job> = emptyList()) =
        SuggestionRoutine.steps(on, publisher, jobs, "Mac", "~/.hermes", "default")
    private fun blocked(steps: List<SuggestionRoutine.Step>, text: String) =
        steps.size == 1 && (steps[0] as? SuggestionRoutine.Step.Blocked)?.why?.contains(text) == true

    @Test fun managedRoutineIsRecognisedByNameAndMarker() {
        assertTrue(prompt.startsWith(SuggestionRoutine.MARKER))
        assertTrue(prompt.contains("python3 \"\$HOME\"'/.hermes/tools/proactive_tasks.py' --home=\"\$HOME\"'/.hermes' --status"))
        assertTrue(prompt.contains("--source='default'") && prompt.contains("gather nothing, publish nothing"))
        assertEquals(listOf(ours), SuggestionRoutine.managed(listOf(legacy, ours, lookalike)))
        assertTrue(SuggestionRoutine.nameTaken(listOf(lookalike)))
        assertFalse(SuggestionRoutine.nameTaken(listOf(ours, legacy)))
    }

    /** The same vectors are run for real by the Python tests. */
    @Test fun pathsAndNamesArePassedAsSingleShellArguments() {
        assertEquals("'it'\\''s'", SuggestionRoutine.shellQuote("it's"))
        assertEquals("\"\$HOME\"", SuggestionRoutine.shellPath("~"))
        val file = listOf("tests", "../tests", "../../tests").map { java.io.File(it, "suggestion_command_vectors.json") }.first { it.exists() }
        val vectors = kotlinx.serialization.json.Json.parseToJsonElement(file.readText()).jsonArray
        assertTrue(vectors.size >= 7)
        for (vector in vectors) {
            fun real(key: String) = vector.jsonObject.getValue(key).jsonPrimitive.content.replace("{TMP}", "/tmp/x")
            assertEquals(real("status"), SuggestionRoutine.statusCommand(real("home")))
            assertEquals(real("publish"), SuggestionRoutine.publishCommand(real("home"), real("profile")))
            assertEquals(8, SuggestionRoutine.prompt(real("home"), real("profile")).split("\n").size)
        }
        assertTrue(SuggestionRoutine.isSafeForCommand("a b'c"))
        for (bad in listOf("", "a\nb", "a\u2028b")) assertFalse(SuggestionRoutine.isSafeForCommand(bad))
    }

    @Test fun unsafeNamesRefuseOnButNeverBlockOff() {
        val on = SuggestionRoutine.Publisher.CURRENT
        assertTrue(blocked(SuggestionRoutine.steps(true, on, emptyList(), "Mac", "/srv/a\nb", "default"), "can't be passed safely"))
        assertTrue(blocked(SuggestionRoutine.steps(true, on, emptyList(), "Mac", "~/.hermes", "x\ny"), "can't be passed safely"))
        assertEquals(listOf(SuggestionRoutine.Step.SaveSwitch(false), SuggestionRoutine.Step.Pause("j1")),
            SuggestionRoutine.steps(false, on, listOf(ours), "Mac", "/srv/a\nb", "x\ny"))
    }

    @Test fun turningOnSavesTheSwitchThenSchedulesOnce() {
        val save = SuggestionRoutine.Step.SaveSwitch(true)
        assertEquals(listOf(save, SuggestionRoutine.Step.Add), steps(true))
        assertEquals(listOf(save, SuggestionRoutine.Step.Add), steps(true, jobs = listOf(legacy)))
        // After a restart the same listing gives the same answer: nothing is added twice.
        assertEquals(listOf(save), steps(true, jobs = listOf(ours, legacy)))
        assertEquals(listOf(save, SuggestionRoutine.Step.Resume("j1")), steps(true, jobs = listOf(oursPaused)))
    }

    @Test fun turningOnIsRefusedWithoutACurrentPublisher() {
        assertTrue(blocked(steps(true, SuggestionRoutine.Publisher.MISSING), "Copy scripts/proactive_tasks.py to ~/.hermes/tools/proactive_tasks.py"))
        assertTrue(blocked(steps(true, SuggestionRoutine.Publisher.OUTDATED, listOf(ours)), "older copy that ignores the switch"))
        assertTrue(blocked(steps(true, SuggestionRoutine.Publisher.UNKNOWN), "nothing was changed"))
        assertTrue(blocked(steps(true, jobs = listOf(lookalike)), "didn't create"))
    }

    @Test fun turningOffClosesPublishingThenPausesOnlyTheManagedRoutine() {
        val save = SuggestionRoutine.Step.SaveSwitch(false)
        assertEquals(listOf(save, SuggestionRoutine.Step.Pause("j1")), steps(false, jobs = listOf(legacy, ours, lookalike)))
        assertEquals(listOf(save), steps(false, SuggestionRoutine.Publisher.MISSING, listOf(oursPaused, legacy)))
        assertEquals(listOf(save), steps(false))
        assertTrue(SuggestionRoutine.stillScheduled("Scout", "Not confirmed.").contains("still scheduled and will use Scout's model"))
    }

    @Test fun publisherVersionIsChecked() {
        assertTrue(SuggestionRoutine.publisherIsCurrent("class SuggestionsOff(Exception):\ndef is_enabled(home):"))
        assertFalse(SuggestionRoutine.publisherIsCurrent("def publish(home, task):"))
    }

    @Test fun olderPublishersAreRecognised() {
        assertTrue(SuggestionSetting.feedHonoursSwitch("{\"version\":1,\"gate\":1,\"tasks\":[]}"))
        assertFalse(SuggestionSetting.feedHonoursSwitch("{\"version\":1,\"tasks\":[]}"))
        assertFalse(SuggestionSetting.feedHonoursSwitch("oops"))
    }

    @Test fun onlyMachinesThatSayOnAreConfigured() {
        assertTrue(SuggestionMachines().configured(known).isEmpty() && SuggestionMachines().shown(known).isEmpty())
        val one = SuggestionMachines(setOf("b"))
        assertEquals(listOf("b"), one.configured(known))
        assertFalse(one.isOn("a"))
        val picks = SuggestionMachines(setOf("a", "b", "c", "gone"))
        assertEquals(known, picks.configured(known))
        assertEquals("All machines", picks.filterLabel(known) { it })
    }

    @Test fun machineFilterChangesTheViewOnly() {
        var picks = SuggestionMachines(setOf("a", "b", "c"))
        picks = picks.toggleShown("b", known)
        assertEquals(listOf("a", "c"), picks.shown(known))
        assertEquals("2 of 3 machines", picks.filterLabel(known) { it })
        assertEquals(known, picks.configured(known))
        picks = picks.toggleShown("a", known)
        assertEquals("C only", picks.filterLabel(known) { it.uppercase() })
        assertEquals(listOf("c"), picks.toggleShown("c", known).shown(known))
        assertEquals(listOf("a", "c"), picks.toggleShown("a", known).shown(known))
        assertEquals(picks, picks.toggleShown("never-on", known))
        assertEquals(known, picks.showAll().shown(known))
        assertEquals(setOf("a", "b", "c"), picks.enabled)
    }

    @Test fun aMachineThatTurnedOffLeavesTheOthers() {
        val picks = SuggestionMachines(setOf("a", "b"), setOf("a", "b"))
        assertEquals(listOf("a", "b"), picks.configured(known))
        assertEquals(listOf("a", "b"), picks.shown(known))
    }
}
