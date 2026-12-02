package moe.yui.morph.storage

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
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
    fun `预登录早于旧连接退出时，进服取到的是退出保存后的数据`() {
        val store = store()
        val resume = CountDownLatch(1)
        try {
            val old = store.load(uuid)
            // 新连接的预登录此时仍然看见旧玩家。
            assertSame(old, store.load(uuid))
            // 暂停 IO，固定退出与进服事件的顺序，不依赖 sleep。
            val busy = CountDownLatch(1)
            val update = CompletableFuture.runAsync {
                store.update(uuid) {
                    busy.countDown()
                    check(resume.await(10, SECONDS))
                    false
                }
            }
            assertTrue(busy.await(10, SECONDS))
            old.current = "minecraft:pig"
            store.unload(uuid)
            val joining = store.loadAsync(uuid)
            assertFalse(joining.isDone)
            resume.countDown()
            update.get(10, SECONDS)
            val data = joining.get(10, SECONDS)
            assertNotSame(old, data)
            assertSame(data, store[uuid])
            assertEquals("minecraft:pig", data.current)
            data.unlocked.add("minecraft:cat")
            store.unload(uuid)
            assertTrue("minecraft:cat" in store.load(uuid).unlocked)
        } finally {
            resume.countDown()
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
