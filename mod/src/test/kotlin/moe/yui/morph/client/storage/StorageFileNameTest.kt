package moe.yui.morph.client.storage

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class StorageFileNameTest {
    @Test
    fun `remote hosts cannot write the global settings or singleplayer data`() {
        assertNotEquals("settings.json", storageFileName("Settings"))
        assertNotEquals(storageFileName(null), storageFileName("SinglePlayer"))
        assertNotEquals(storageFileName("Settings"), storageFileName("SinglePlayer"))
    }

    @Test
    fun `existing singleplayer and ordinary server files stay in place`() {
        assertEquals("singleplayer.json", storageFileName(null))
        assertEquals("play.example.org_25565.json", storageFileName("Play.Example.org:25565"))
    }
}
