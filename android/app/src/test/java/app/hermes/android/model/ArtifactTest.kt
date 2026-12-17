package app.hermes.android.model

import org.junit.Assert.*
import org.junit.Test

class ArtifactTest {
    @Test fun replayDoesNotDuplicateVersions() {
        val tool = ToolActivity("id", "write_file", "", true,
            args = """{"path":"./sample.MD","content":"one"}""")
        val initial = ArtifactLogic.ingest(ArtifactState(), listOf(tool), "/work", 1.0, true).state
        val replay = ArtifactLogic.ingest(initial, listOf(tool), "/work", 2.0, true).state
        assertEquals("/work/sample.MD", replay.artifacts.single().path)
        assertEquals(1, replay.artifacts.single().versions.size)
        assertEquals(initial, replay)
    }

    @Test fun sandboxPrecedesScripts() {
        val doc = ArtifactLogic.sandboxed("<!doctype html><script>test()</script>")
        assertTrue(doc.indexOf("connect-src 'none'") in 0 until doc.indexOf("<script>"))
        assertTrue(doc.contains("form-action 'none'"))
        assertNull(ArtifactKind.of("sample.html.exe"))
    }
}
