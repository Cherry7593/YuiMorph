package moe.yui.morph.disguise

import moe.yui.morph.YuiMorphPlugin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Modifier
import java.util.UUID
import java.util.concurrent.CompletionStage
import java.util.concurrent.TimeUnit
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger

class DisguiseDrainTest {
    private val first = UUID.randomUUID()
    private val second = UUID.randomUUID()
    private val active = mutableSetOf(first, second)
    private val queued = mutableMapOf<UUID, Runnable>()
    private val retired = mutableMapOf<UUID, Runnable>()
    private val restored = mutableListOf<UUID>()
    private val remembered = mutableSetOf<UUID>()
    private val rejected = mutableSetOf<UUID>()
    private val warnings = mutableListOf<String>()
    private val logger = Logger.getAnonymousLogger().apply {
        useParentHandlers = false
        addHandler(object : Handler() {
            override fun publish(record: LogRecord) {
                if (record.level == Level.WARNING) warnings += record.message
            }
            override fun flush() = Unit
            override fun close() = Unit
        })
    }

    private fun drain(timeoutMs: Long = 2_000, owned: (UUID) -> Boolean = { true }, fail: UUID? = null) =
        DisguiseDrain(
            logger, active::toList, findPlayer = { it },
            schedule = { id, task, onRetired ->
                if (id !in rejected) {
                    queued[id] = task
                    retired[id] = onRetired
                }
                id !in rejected
            },
            owned = owned,
            remember = { remembered += it },
            restore = { id ->
                check(id != fail) { "属性恢复失败" }
                restored += id
                active.remove(id)
            },
            timeoutMs = timeoutMs,
        )

    @Test
    fun `YuiReloader discovers public no-arg instance hook`() {
        val method = YuiMorphPlugin::class.java.getMethod("prepareHotUnload")
        assertFalse(Modifier.isStatic(method.modifiers))
        assertTrue(CompletionStage::class.java.isAssignableFrom(method.returnType))
    }

    @Test
    fun `barrier waits for all player callbacks and blocks late activations until disable`() {
        val drain = drain()
        val result = drain.prepare()
        assertSame(result, drain.prepare())
        assertTrue(restored.isEmpty())
        assertFalse(drain.publish { error("排空中不能新建会话") })
        queued.getValue(second).run()
        assertFalse(result.isDone)
        queued.getValue(first).run()
        assertTrue(result.get(1, TimeUnit.SECONDS))
        assertFalse(drain.publish { error("注销前不能新建会话") })
        assertEquals(listOf(second, first), restored)
        assertEquals(setOf(first, second), remembered)
        assertTrue(warnings.isEmpty())
    }

    @Test
    fun `single restore failure waits for peers then rejects unload and reopens admission`() {
        val drain = drain(fail = first)
        val result = drain.prepare()
        queued.getValue(first).run()
        assertFalse(result.isDone)
        queued.getValue(second).run()
        assertFalse(result.get(1, TimeUnit.SECONDS))
        assertEquals(setOf(first), active)
        assertTrue(warnings.single().contains(first.toString()))
        assertTrue(drain.publish { active.add(second) })
    }

    @Test
    fun `scheduler rejection blocks unload but permits a fresh attempt`() {
        active.remove(second)
        rejected.add(first)
        val drain = drain()
        assertFalse(drain.prepare().get(1, TimeUnit.SECONDS))
        assertTrue(warnings.single().contains(first.toString()))
        rejected.clear()
        val retry = drain.prepare()
        queued.getValue(first).run()
        assertTrue(retry.get(1, TimeUnit.SECONDS))
    }

    @Test
    fun `retired entity and wrong owner cannot confirm restoration`() {
        val drain = drain(owned = { false })
        val result = drain.prepare()
        retired.getValue(first).run()
        queued.getValue(second).run()
        assertFalse(result.get(1, TimeUnit.SECONDS))
        assertTrue(restored.isEmpty())
    }

    @Test
    fun `timeout rejects unload and stale callback cannot restore a later session`() {
        active.remove(second)
        val drain = drain(timeoutMs = 40)
        assertFalse(drain.prepare().get(2, TimeUnit.SECONDS))
        assertTrue(warnings.single().contains("超时"))
        assertTrue(drain.publish { active.add(second) })
        queued.getValue(first).run()
        assertTrue(restored.isEmpty())
        assertTrue(remembered.isEmpty())
    }

    @Test
    fun `stop remembers both sessions but only restores local player and warns about skipped region`() {
        drain(owned = { it == second }).stop()
        assertEquals(setOf(first, second), remembered)
        assertTrue(queued.isEmpty())
        assertEquals(listOf(second), restored)
        assertTrue(warnings.single().contains("跨区或离线跳过 1"))
    }

    @Test
    fun `stop logs restore exception and continues with remaining players`() {
        drain(fail = first).stop()
        assertEquals(listOf(second), restored)
        assertTrue(warnings.any { it.contains(first.toString()) })
        assertTrue(warnings.any { it.contains("失败 1") })
    }
}
