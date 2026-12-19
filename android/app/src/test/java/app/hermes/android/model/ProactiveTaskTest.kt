package app.hermes.android.model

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
}
