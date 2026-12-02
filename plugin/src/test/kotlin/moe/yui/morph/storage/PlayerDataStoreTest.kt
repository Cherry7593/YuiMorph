package moe.yui.morph.storage

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import java.util.logging.Logger

class PlayerDataStoreTest {
    @TempDir lateinit var folder: Path
    private val uuid = UUID.randomUUID()
    private fun store() = PlayerDataStore(folder.toFile(), Logger.getLogger("PlayerDataStoreTest"))

    @Test
    fun `导入预览不移动损坏的数据文件，正式加载时才备份`() {
        val store = store()
        val dir = folder.resolve("playerdata").toFile()
        val file = dir.resolve("$uuid.json")
        val corrupt = "{broken"
        file.writeText(corrupt)
        try {
            assertTrue(store.peek(uuid).unlocked.isEmpty())
            assertEquals(listOf(file), dir.listFiles()!!.toList())
            assertEquals(corrupt, file.readText())

            assertTrue(store.load(uuid).unlocked.isEmpty())
            val backup = dir.listFiles()!!.single()
            assertTrue(backup.name.startsWith("$uuid.json.broken-"))
            assertEquals(corrupt, backup.readText())
        } finally {
            store.shutdown()
        }
    }

    @Test
    fun `下线保存不会覆盖正在导入的解锁，重进读取合并结果`() {
        val store = store()
        val updating = CountDownLatch(1)
        val resume = CountDownLatch(1)
        try {
            val player = store.load(uuid)
            player.unlocked.add("minecraft:pig")
            val import = CompletableFuture.supplyAsync {
                store.update(uuid) { data ->
                    updating.countDown()
                    check(resume.await(10, SECONDS))
                    data.unlocked.add("minecraft:cat")
                }
            }
            assertTrue(updating.await(10, SECONDS))
            player.current = "minecraft:pig"
            store.unload(uuid)
            resume.countDown()
            assertTrue(import.get(10, SECONDS))

            val rejoined = store.load(uuid)
            assertEquals(setOf("minecraft:pig", "minecraft:cat"), rejoined.unlocked)
            assertEquals("minecraft:pig", rejoined.current)
        } finally {
            resume.countDown()
            store.shutdown()
        }
    }
}
