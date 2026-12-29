package moe.yui.morph.request

import moe.yui.morph.Permissions
import moe.yui.morph.disguise.DisguiseDrain
import moe.yui.morph.disguise.DisguiseId
import moe.yui.morph.disguise.PendingMorphs
import moe.yui.morph.migrate.importCurrent
import moe.yui.morph.migrate.importUnlocked
import moe.yui.morph.storage.Exchange
import moe.yui.morph.storage.PlayerData
import moe.yui.morph.storage.PlayerDataStore
import org.bukkit.configuration.file.YamlConfiguration
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit.SECONDS
import java.util.logging.Logger

class ExchangeRevokeTest {
    @TempDir lateinit var folder: Path
    private val alice = UUID.randomUUID()
    private val bob = UUID.randomUUID()
    private val bobPartner = Partner(bob, "Bob", "Bob")
    private val logger = Logger.getAnonymousLogger().apply { useParentHandlers = false }
    private lateinit var store: PlayerDataStore
    private lateinit var ledger: ExchangeLedger

    @BeforeEach
    fun open() {
        store = PlayerDataStore(folder.toFile(), logger)
        ledger = ExchangeLedger(store)
    }

    @AfterEach
    fun close() = store.shutdown()

    /** 重启插件：之后读到的都来自磁盘。 */
    private fun restart() {
        close()
        open()
    }

    private fun move(from: Path, to: Path) {
        Files.move(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    /** 换成可以模拟文件故障的存储。 */
    private fun reopen(replace: (Path, Path) -> Unit = ::move, delete: (Path) -> Unit = { Files.deleteIfExists(it) }) {
        close()
        store = PlayerDataStore(folder.toFile(), logger, replace, delete)
        ledger = ExchangeLedger(store)
    }

    private fun temps() = File(folder.toFile(), "playerdata").listFiles()!!.filter { it.name.endsWith(".tmp") }

    private fun file(uuid: UUID) = File(folder.toFile(), "playerdata/$uuid.json")
    private fun legacy(uuid: UUID, vararg ids: String) =
        file(uuid).writeText("""{"version":1,"unlocked":[${ids.joinToString { "\"$it\"" }}],"properties":{}}""")

    private fun exchange() = assertNotNull(ledger.exchange(alice, "Alice", bob, "Bob") { true }.get(10, SECONDS))
    private fun plan(partner: Partner = bobPartner) =
        ExchangeLedger.plan(store.peek(alice), store.peek(partner.uuid), alice, "Alice", partner)

    private fun revoke(plan: RevokePlan? = plan(), partner: Partner = bobPartner) =
        ledger.revoke(alice, "Alice", partner, plan!!) {}.get(10, SECONDS)

    private fun can(uuid: UUID, id: String) = store.peek(uuid).isUnlocked(id)

    // ---------------- 交换与独立授予 ----------------

    @Test
    fun `解除交换后双方立即失效并持久化，其他伪装不受影响`() {
        store.load(alice).unlocked.add("minecraft:pig")
        exchange()
        ledger.exchange(alice, "Alice", UUID.randomUUID(), "Carol") { true }.get(10, SECONDS)
        restart()
        store.load(alice)
        assertTrue(can(alice, "player:bob") && can(bob, "player:ALICE"))

        assertNotNull(revoke())
        assertFalse(store[alice]!!.isUnlocked("player:Bob"))
        restart()
        assertFalse(can(alice, "player:Bob") || can(bob, "player:Alice"))
        assertTrue(can(alice, "minecraft:pig") && can(alice, "player:Carol"))
    }

    @Test
    fun `对方离线时清掉重进恢复，无关的恢复保留`() {
        exchange()
        store.update(bob) { it.current = "player:alice"; true }
        store.update(alice) { it.current = "minecraft:pig"; true }
        revoke()
        restart()
        assertNull(store.peek(bob).current)
        assertEquals("minecraft:pig", store.peek(alice).current)
    }

    @Test
    fun `解除和退出同时发生时，立刻重进也读不到旧的恢复状态`() {
        for (quitFirst in listOf(true, false)) {
            exchange()
            val expected = plan()!!
            val online = store.load(bob)
            // 暂停 IO，固定退出、解除、重进的排队顺序
            val busy = CountDownLatch(1)
            val resume = CountDownLatch(1)
            val block = CompletableFuture.runAsync {
                store.update(UUID.randomUUID()) { busy.countDown(); check(resume.await(10, SECONDS)); false }
            }
            assertTrue(busy.await(10, SECONDS))
            val quit = { online.current = "player:Alice"; store.unload(bob) }
            if (quitFirst) quit()
            val revoked = ledger.revoke(alice, "Alice", bobPartner, expected) {}
            if (!quitFirst) quit()
            val joined = store.loadAsync(bob)
            resume.countDown()
            block.get(10, SECONDS)
            assertNotNull(revoked.get(10, SECONDS))
            val data = joined.get(10, SECONDS)
            assertNotSame(online, data)
            assertNull(data.current, "quitFirst=$quitFirst")
            store.unload(bob)
        }
    }

    @Test
    fun `解除写入后才退出时不留恢复状态，收回完成后重新变身可以正常保存`() {
        exchange()
        val online = store.load(bob)
        val lost = revoke()!!.partner
        assertTrue(online.isRevoking("player:ALICE"), "迟到的皮肤回调靠它丢弃")
        assertFalse(online.isRevoking("player:Carol"))
        online.current = "player:Alice"
        store.unload(bob)
        assertNull(store.load(bob).current)

        // 收回完成后（例如有任意伪装权限的玩家）再次变身，不受上次解除影响
        val again = store.load(bob)
        again.revoking += lost
        assertFalse(again.finishRevoking(lost))
        again.current = "player:Alice"
        store.unload(bob)
        assertEquals("player:Alice", store.load(bob).current)
    }

    @Test
    fun `热卸载排空抢在收回前记下旧伪装时，停用存档仍不会保留`() {
        for (reclaimed in listOf(true, false)) {
            exchange()
            val online = store.load(bob)
            var disguised = true
            val queued = mutableListOf<Runnable>()
            val drain = DisguiseDrain<UUID>(
                logger, activeIds = { if (disguised) listOf(bob) else emptyList() }, findPlayer = { it },
                schedule = { _, run, _ -> queued.add(run) }, owned = { true },
                remember = { store[it]!!.current = "player:Alice" }, restore = { disguised = false; true },
            )
            val drained = drain.prepare()
            val lost = revoke()!!.partner
            queued.single().run()
            assertTrue(drained.get(10, SECONDS))
            assertEquals("player:Alice", online.current)
            // 收回任务可能赶上，也可能在停用前没机会执行
            if (reclaimed) assertTrue(online.finishRevoking(lost))
            restart()
            assertNull(store.peek(bob).current, "reclaimed=$reclaimed")
        }
    }

    @Test
    fun `解除后又获得单独授予时不再算作正在收回`() {
        exchange()
        val online = store.load(bob)
        revoke()
        assertTrue(online.isRevoking("player:Alice"))
        online.grant("player:Alice")
        assertFalse(online.isRevoking("player:Alice"))
    }

    @Test
    fun `单独授予在交换前后都能保留，恢复状态也保留`() {
        store.update(alice) { it.grant("player:Bob") }
        exchange()
        store.update(bob) { it.grant("player:Alice") }
        store.update(bob) { it.current = "player:Alice"; true }
        restart()
        revoke()
        restart()
        assertTrue(can(alice, "player:Bob") && can(bob, "player:Alice"))
        assertEquals("player:Alice", store.peek(bob).current)
        assertTrue(store.peek(alice).exchanges.isEmpty() && store.peek(bob).exchanges.isEmpty())
        assertNull(plan(), "只剩单独授予时没有可解除的记录")
    }

    @Test
    fun `只有一方留有交换记录时仍可解除`() {
        exchange()
        store.update(alice) { it.remove("player:Bob") }
        assertFalse(can(alice, "player:Bob"))
        assertNotNull(revoke())
        assertFalse(can(bob, "player:Alice"))
    }

    // ---------------- 旧数据 ----------------

    @Test
    fun `旧记录双方互有时暂停并留底，管理员可以重新授予`() {
        legacy(alice, "minecraft:pig", "player:Bob", "player:Carol")
        legacy(bob, "player:alice")
        assertEquals(RevokePlan(null, null, legacy = true), plan())
        revoke()
        restart()
        assertFalse(can(alice, "player:Bob") || can(bob, "player:Alice"))
        assertTrue(can(alice, "minecraft:pig") && can(alice, "player:Carol"))
        assertEquals(setOf("player:Bob"), store.peek(alice).suspended.toSet())
        assertEquals(setOf("player:alice"), store.peek(bob).suspended.toSet())

        assertTrue(store.update(alice) { it.grant("player:Bob") })
        restart()
        assertTrue(can(alice, "player:Bob"))
        assertNull(plan())
    }

    @Test
    fun `旧记录暂停后重复导入不会恢复授权和下线伪装`() {
        legacy(alice, "player:Bob")
        legacy(bob, "player:Alice")
        revoke()
        val import = { data: PlayerData ->
            val added = data.importUnlocked(listOf("player:BOB", "player:Carol", "minecraft:pig"))
            val restored = data.importCurrent("player:bob")
            added > 0 || restored
        }
        assertTrue(store.update(alice, import))
        assertFalse(store.update(alice, import), "再次导入应当没有变化")
        restart()
        val data = store.peek(alice)
        assertFalse(data.isUnlocked("player:Bob"))
        assertNull(data.current)
        assertTrue(data.isUnlocked("player:Carol") && data.isUnlocked("minecraft:pig"))

        store.update(alice) { it.grant("player:Bob") }
        assertTrue(store.update(alice) { it.importCurrent("player:Bob") }, "重新授予后可以导入")
    }

    @Test
    fun `对方和另一个同名的人交换过时，旧记录有歧义不解除`() {
        legacy(alice, "player:Bob")
        legacy(bob, "player:Alice")
        val oldAlice = UUID.randomUUID()
        ledger.exchange(oldAlice, "Alice", bob, "Bob") { true }.get(10, SECONDS)
        assertTrue(ExchangeLedger.isAmbiguous(store.peek(bob), alice, "Alice"))
        assertNull(plan())
    }

    @Test
    fun `单向旧记录不能解除，解除新交换时也不动它`() {
        legacy(alice, "player:Bob")
        assertNull(plan())
        exchange()
        restart()
        assertEquals(false, plan()!!.legacy)
        revoke()
        restart()
        assertTrue(can(alice, "player:Bob"))
        assertFalse(can(bob, "player:Alice"))
        assertTrue(store.peek(alice).suspended.isEmpty())
    }

    @Test
    fun `旧文件保存后不增加字段，新数据对旧版插件仍给出正确的可用列表`() {
        legacy(alice, "minecraft:pig", "player:Carol")
        store.update(alice) { it.current = "minecraft:pig"; true }
        val plain = file(alice).readText()
        for (field in listOf("granted", "legacy", "suspended", "exchanges")) assertFalse(field in plain)

        exchange()
        fun unlocked() = Regex(""""unlocked": \[(.*?)]""", RegexOption.DOT_MATCHES_ALL).find(file(alice).readText())!!.groupValues[1]
        assertTrue("player:Bob" in unlocked() && "player:Carol" in unlocked())
        revoke()
        assertFalse("player:Bob" in unlocked())
    }

    // ---------------- 身份 ----------------

    private fun identify(input: String, owner: UUID?, names: Map<UUID, String>) =
        ExchangeLedger.identify(store.peek(alice), alice, input, owner, names::get)

    @Test
    fun `离线和改名后按交换记录找到同一个人，名字易主时拒绝`() {
        exchange()
        val names = mapOf(bob to "Bobby")
        // 缓存里完全没有对方：交换记录带 UUID，仍能确定
        assertEquals(Identity.Found(Partner(bob, "BOB", null)), identify("BOB", null, emptyMap()))
        val renamed = Partner(bob, "Bobby", null)
        assertEquals(Identity.Found(renamed), identify("bob", null, names))
        assertEquals(Identity.Found(renamed.copy(legacyName = "Bobby")), identify("Bobby", bob, names))

        val newBob = UUID.randomUUID()
        assertEquals(Identity.Unclear, identify("Bob", newBob, names + (newBob to "Bob")))
        assertNotNull(revoke(plan(renamed), renamed))
        assertFalse(can(alice, "player:Bob") || can(bob, "player:Alice"))
    }

    @Test
    fun `只靠过期缓存找到的人，名字对不上或查不到时不认`() {
        ledger.exchange(alice, "Alice", bob, "Charlie") { true }.get(10, SECONDS)
        assertEquals(Identity.Unclear, identify("Bob", bob, mapOf(bob to "Charlie")))
        assertEquals(Identity.Unclear, identify("Bob", bob, emptyMap()))
        assertEquals(Identity.Found(Partner(bob, "Charlie", "Charlie")), identify("charlie", bob, mapOf(bob to "Charlie")))
    }

    @Test
    fun `旧记录查不到主人或主人已改名时不解除`() {
        legacy(alice, "player:Bob")
        legacy(bob, "player:Alice")
        assertEquals(Identity.Unclear, identify("Bob", null, emptyMap()))
        assertEquals(Identity.Unclear, identify("Bob", bob, mapOf(bob to "Bobby")))
        assertNull(plan(Partner(bob, "Bobby", null)))
        assertEquals(Identity.Found(bobPartner), identify("bob", bob, mapOf(bob to "Bob")))
        assertEquals(Identity.NoRecord, identify("Nobody", null, emptyMap()))
        assertEquals(Identity.NoRecord, identify("Alice", alice, mapOf(alice to "Alice")))
    }

    // ---------------- 确认、并发与失败 ----------------

    @Test
    fun `重复确认和重新交换后的旧确认都不会误伤`() {
        exchange()
        val old = plan()
        assertNotNull(revoke(old))
        assertNull(revoke(old))
        exchange()
        assertNotEquals(old, plan())
        assertNull(revoke(old))
        assertTrue(can(alice, "player:Bob") && can(bob, "player:Alice"))
    }

    @Test
    fun `确认码只能本人使用一次，过期或被新的确认替换后失效`() {
        var time = 0L
        val confirmations = RevokeConfirmations { time }
        val plan = RevokePlan("a", "a", false)
        val first = confirmations.open(alice, "Alice", "Bob", bobPartner, plan)
        assertNull(confirmations.take(bob, first.token))
        val second = confirmations.open(alice, "Alice", "Bob", bobPartner, plan)
        assertNull(confirmations.take(alice, first.token))
        assertNotNull(confirmations.take(alice, second.token))
        assertNull(confirmations.take(alice, second.token))
        val third = confirmations.open(alice, "Alice", "Bob", bobPartner, plan)
        time = RevokeConfirmations.TIMEOUT_MS
        assertNull(confirmations.take(alice, third.token))
    }

    @Test
    fun `解除会作废双向旧请求和已点接受但未写入的请求`() {
        exchange()
        val carol = UUID.randomUUID()
        val book = RequestBook()
        assertTrue(book.open(alice, "Alice", bob, 60_000))
        assertTrue(book.open(bob, "Bob", alice, 60_000))
        assertTrue(book.open(carol, "Carol", alice, 60_000))
        val (key, request) = book.accept(alice, "bob")!!
        ledger.revoke(alice, "Alice", bobPartner, plan()!!) { book.cancelBetween(alice, bob) }.get(10, SECONDS)

        assertNull(ledger.exchange(alice, "Alice", bob, "Bob") { book.complete(key, request) }.get(10, SECONDS))
        assertFalse(can(alice, "player:Bob"))
        assertNull(book.accept(bob, "Alice"))
        assertEquals(listOf("Carol"), book.pendingFor(alice))
    }

    @Test
    fun `皮肤迟到时已取消的变身不会生效，其他等待中的变身不受影响`() {
        val pending = PendingMorphs()
        val late = pending.start(alice, DisguiseId.Player("Bob"))
        pending.cancelIf(alice) { it.name.equals("carol", true) }
        pending.cancelIf(alice) { it.name.equals("bob", true) }
        assertFalse(pending.finish(alice, late))
        val other = pending.start(alice, DisguiseId.Player("Carol"))
        pending.cancelIf(alice) { it.name.equals("bob", true) }
        assertTrue(pending.finish(alice, other))
    }

    @Test
    fun `任一方写入失败时整体不生效，可以重试`() {
        for (failing in listOf(alice, bob)) {
            exchange()
            val before = listOf(alice, bob).map { file(it).readText() }
            var fail = true
            reopen(replace = { from, to ->
                if (fail && to.fileName.toString() == "$failing.json") throw IOException("模拟写入失败")
                move(from, to)
            })
            store.load(alice)
            store.load(bob)
            assertThrows(ExecutionException::class.java) { revoke() }
            assertTrue(can(alice, "player:Bob") && can(bob, "player:Alice"))
            assertEquals(before, listOf(alice, bob).map { file(it).readText() })
            assertTrue(temps().isEmpty())

            fail = false
            assertNotNull(revoke())
            restart()
            assertFalse(can(alice, "player:Bob") || can(bob, "player:Alice"))
        }
    }

    @Test
    fun `还原也失败时保留原内容并报告失败`() {
        exchange()
        val before = file(alice).readText()
        var calls = 0
        reopen(replace = { from, to -> if (++calls > 1) throw IOException("模拟写入失败") else move(from, to) })
        assertThrows(ExecutionException::class.java) { revoke() }
        assertEquals(before, temps().single().readText())
    }

    @Test
    fun `临时文件清理失败不影响已经写成功的解除`() {
        exchange()
        reopen(delete = { throw IOException("模拟清理失败") })
        val online = store.load(alice)
        var written = false
        assertNotNull(ledger.revoke(alice, "Alice", bobPartner, plan()!!) { written = true }.get(10, SECONDS))
        assertTrue(written)
        assertFalse(online.isUnlocked("player:Bob"))
        restart()
        assertFalse(can(alice, "player:Bob") || can(bob, "player:Alice"))
    }

    @Test
    fun `停服后提交以失败结束，不会直接抛出`() {
        exchange()
        val expected = plan()!!
        store.shutdown()
        val result = ledger.revoke(alice, "Alice", bobPartner, expected) {}
        assertThrows(ExecutionException::class.java) { result.get(10, SECONDS) }
        open()
        assertTrue(can(alice, "player:Bob") && can(bob, "player:Alice"))
    }

    @Test
    fun `对方带着损坏的交换条目在线或重登后，仍拒绝解除并原样保留条目`() {
        exchange()
        val before = plan()!!
        file(bob).writeText("""{"unlocked":["player:Alice"],"exchanges":{"$alice":{"names":["Alice"]},"${UUID.randomUUID()}":null}}""")
        repeat(2) {
            store.load(bob)
            for (plan in listOf(before, before.copy(partnerExchange = null))) {
                assertThrows(ExecutionException::class.java) { revoke(plan) }
            }
            store.unload(bob)
            restart()
            assertEquals(2, store.peek(bob).damagedExchanges.size)
            assertTrue(can(alice, "player:Bob") && can(bob, "player:Alice"))
        }
    }

    @Test
    fun `对方存档损坏时拒绝，不覆盖原文件`() {
        exchange()
        val before = plan()
        val broken = listOf(
            "{broken", "", "null",
            """{"unlocked":["player:Alice"],"exchanges":{"not-a-uuid":{"id":"x","names":["Alice"]}}}""",
            """{"unlocked":["player:Alice"],"exchanges":{"$alice":{"names":["Alice"]}}}""",
            """{"unlocked":["player:Alice"],"exchanges":{"$alice":null}}""",
            """{"unlocked":["player:Alice"],"exchanges":{"$alice":{"id":"","names":["Alice"]}}}""",
            """{"unlocked":["player:Alice"],"exchanges":{"$alice":{"id":"x","names":[]}}}""",
            """{"unlocked":["player:Alice"],"exchanges":{"$alice":{"id":"x","names":[null]}}}""",
        )
        // 只看己方记录就足以通过比对的计划，确保拒绝来自严格读取
        for (plan in listOf(before, before!!.copy(partnerExchange = null))) for (text in broken) {
            file(bob).writeText(text)
            assertThrows(ExecutionException::class.java, { revoke(plan) }, text)
            assertEquals(text, file(bob).readText())
            assertTrue(can(alice, "player:Bob"))
        }
    }

    // ---------------- 权限 ----------------

    @Test
    fun `解除权限默认开放，命令和界面都检查它`() {
        val yaml = YamlConfiguration().apply { options().pathSeparator('/'); load(File("src/main/resources/paper-plugin.yml")) }
        assertEquals(true, yaml.get("permissions/${Permissions.REQUEST_REVOKE}/default"))
        for (path in listOf("command/RequestCommands.kt", "gui/DisguiseMenu.kt", "request/RequestManager.kt")) {
            assertTrue("hasPermission(Permissions.REQUEST_REVOKE)" in File("src/main/kotlin/moe/yui/morph/$path").readText(), path)
        }
        // 命令节点只检查发送者；发起、确认、取消都必须先检查实际执行的玩家
        val manager = File("src/main/kotlin/moe/yui/morph/request/RequestManager.kt").readText()
        for (entry in listOf("askRevoke", "confirmRevoke", "cancelRevoke")) {
            val first = manager.substringAfter("fun $entry(").lines()[1].trim()
            assertEquals("if (!player.hasPermission(Permissions.REQUEST_REVOKE)) return", first, entry)
        }
    }

    @Test
    fun `管理员移除会清掉所有来源`() {
        val carol = UUID.randomUUID()
        val data = PlayerData(
            listOf("player:bob", "minecraft:pig"), emptyMap(), null, granted = listOf("player:Bob"),
            exchanges = mapOf(bob to Exchange("a", listOf("Bob", "Bobby")), carol to Exchange("b", listOf("Carol"))),
        )
        assertTrue(data.remove("player:BOB"))
        assertFalse(data.isUnlocked("player:Bob"))
        assertFalse(data.remove("player:Bob"))
        assertEquals(mapOf(bob to Exchange("a", listOf("Bobby")), carol to Exchange("b", listOf("Carol"))), data.exchanges.toMap())
        assertTrue(data.isUnlocked("minecraft:pig"))
    }
}
