package io.github.alien2003.cotorra.data

import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SchemaTest {
    @Serializable
    private data class Doc(
        val schemaVersion: Int = Schema.VERSION,
        val name: String,
    )

    @Test
    fun `unknown keys from a newer writer are ignored and defaults are written`() {
        val decoded = Schema.json.decodeFromString(Doc.serializer(), """{"schemaVersion":1,"name":"a","future":true}""")
        assertEquals(Doc(name = "a"), decoded)
        assertEquals("""{"schemaVersion":1,"name":"a"}""", Schema.json.encodeToString(Doc.serializer(), Doc(name = "a")))
    }
}
