package moe.yui.morph.storage

import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import moe.yui.morph.disguise.DisguiseId
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.logging.Level
import java.util.logging.Logger

/** 和某个玩家的一次交换。双方各存一份，[id] 相同；[names] 是交换时对方的名字（改名后再次交换会有多个）。 */
data class Exchange(val id: String, val names: List<String>)

/** 单个玩家的数据，所有字段线程安全。 */
class PlayerData(
    unlocked: Collection<String>,
    properties: Map<String, Map<String, String>>,
    current: String?,
    granted: Collection<String> = emptyList(),
    suspended: Collection<String> = emptyList(),
    exchanges: Map<UUID, Exchange> = emptyMap(),
    /** 存档里无法识别的交换条目，原样写回。存在时来源不可信，不能建立或解除交换。 */
    internal val damagedExchanges: Map<String, JsonElement> = emptyMap(),
) {
    /**
     * 已解锁的生物，以及来源不明的玩家伪装（旧数据、导入）。未知 ID 也保留，防止版本回退时丢数据。
     * 判断能否使用请用 [isUnlocked] / [usable]，它们还包含 [granted] 和 [exchanges]。
     */
    val unlocked: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply { addAll(unlocked) }

    /** 单独获得（管理员授予、击杀）的玩家伪装 ID，解除交换时不受影响。 */
    val granted: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply { addAll(granted) }

    /** 解除交换时暂停的旧记录，只留底，不能使用。 */
    val suspended: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply { addAll(suspended) }

    /** 交换记录：对方 UUID -> 交换。 */
    val exchanges: MutableMap<UUID, Exchange> = ConcurrentHashMap(exchanges)

    /** 每个伪装上次使用的属性：伪装 ID -> (属性键 -> 值)。内层 Map 不可变，修改时整体替换。 */
    val properties: MutableMap<String, Map<String, String>> = ConcurrentHashMap(properties)

    /** 下线时的伪装 ID，进服恢复后清空。 */
    @Volatile
    var current: String? = current

    /**
     * 刚解除交换、玩家线程还没来得及收回的玩家伪装（小写 ID），只在内存里。
     * 在此期间下线，存档不会记下它；迟到的皮肤回调也不会让它生效。
     */
    val revoking: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun isRevoking(id: String): Boolean = idKey(id) in revoking && !isUnlocked(id)

    fun copy() = PlayerData(unlocked, properties, current, granted, suspended, exchanges, damagedExchanges)

    /** 所有来源合并后可以使用的伪装 ID。 */
    fun usable(): List<String> = (unlocked + granted + exchangedIds()).distinctBy(::idKey)

    fun isUnlocked(id: String): Boolean = if (isPlayerId(id)) usable().containsId(id) else id in unlocked

    /** 单独授予（和交换、旧记录分开记）。已经授予过返回 false。 */
    fun grant(id: String): Boolean =
        if (isPlayerId(id)) !granted.containsId(id) && granted.add(id) else unlocked.add(id)

    /** 移除所有来源的授权。没有可移除的返回 false。 */
    fun remove(id: String): Boolean {
        val had = isUnlocked(id)
        unlocked.removeIf { idKey(it) == idKey(id) }
        granted.removeIf { idKey(it) == idKey(id) }
        for (partner in exchanges.keys) exchanges.computeIfPresent(partner) { _, exchange ->
            val names = exchange.names.filterNot { idKey(playerId(it)) == idKey(id) }
            if (names.isEmpty()) null else exchange.copy(names = names)
        }
        return had
    }

    internal fun exchangedIds(): List<String> = exchanges.values.flatMap { it.names }.map(::playerId)

    companion object {
        private const val PLAYER_PREFIX = "${DisguiseId.Player.NAMESPACE}:"

        fun playerId(name: String) = PLAYER_PREFIX + name
        fun isPlayerId(id: String) = id.startsWith(PLAYER_PREFIX)

        /** 比较用的键：玩家名不区分大小写。 */
        fun idKey(id: String) = if (isPlayerId(id)) id.lowercase() else id
        fun Collection<String>.containsId(id: String) = idKey(id).let { key -> any { idKey(it) == key } }
    }
}

/**
 * 磁盘格式。字段名就是 JSON 键，改名前要考虑兼容旧数据。Gson 可能写入 null，所以字段可空。
 *
 * [unlocked] 始终是当前可用的全部伪装，旧版插件只认识它也能正常工作；其余字段说明来源：
 * 不在 [granted] / [exchanges] 里的玩家伪装来源不明，和它们重叠的来源不明记录另存在 [legacy]。
 */
private class PlayerDataFile(
    var version: Int = 1,
    var unlocked: List<String>? = null,
    var properties: Map<String, Map<String, String>>? = null,
    var current: String? = null,
    var granted: List<String>? = null,
    var legacy: List<String>? = null,
    var suspended: List<String>? = null,
    var exchanges: Map<String, JsonElement>? = null,
)

/**
 * 每个玩家一个 JSON 文件：`playerdata/<uuid>.json`。
 *
 * - 加载：在玩家登录前（异步线程，可阻塞）调用 [load]
 * - 保存：修改后调用 [save]，先写临时文件再原子替换
 * - 离线修改：[update]（数据导入等）
 *
 * 所有磁盘读写都在同一个单线程 IO 执行器上串行执行，所以「下线保存」「快速重进读取」「导入写入」
 * 之间不会读到旧数据或互相覆盖。
 */
class PlayerDataStore(
    dataFolder: File,
    private val logger: Logger,
    private val replaceFile: (Path, Path) -> Unit = { from, to ->
        Files.move(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    },
    private val deleteFile: (Path) -> Unit = { Files.deleteIfExists(it) },
) {
    private val dir = File(dataFolder, "playerdata").apply { mkdirs() }
    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()
    private val cache = ConcurrentHashMap<UUID, PlayerData>()
    private val io: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "YuiMorph-IO").apply { isDaemon = true } }

    /** 已加载的玩家数据。未加载（不在线）返回 null。 */
    operator fun get(uuid: UUID): PlayerData? = cache[uuid]

    /** 阻塞读取磁盘并缓存。只能在异步线程调用（读取排在已提交的写入之后，不会读到旧数据）。 */
    fun load(uuid: UUID): PlayerData = loadAsync(uuid).get()

    /** 在调用当下排队，而不是另起一个异步任务稍后排队，保证和下线事件的顺序一致。 */
    fun loadAsync(uuid: UUID): CompletableFuture<PlayerData> =
        CompletableFuture.supplyAsync({ cache.computeIfAbsent(uuid, ::readData) }, io).whenComplete { _, error ->
            if (error != null) logger.log(Level.SEVERE, "加载玩家数据失败：$uuid", error)
        }

    private fun readData(uuid: UUID, quarantineCorrupt: Boolean = true): PlayerData =
        toData(read(uuid, quarantineCorrupt))

    private fun toData(f: PlayerDataFile): PlayerData {
        val exchanges = HashMap<UUID, Exchange>()
        val damaged = HashMap<String, JsonElement>()
        for ((key, value) in f.exchanges.orEmpty()) {
            val partner = runCatching { UUID.fromString(key) }.getOrNull()
            val exchange = parseExchange(value)
            // 空值写回时会被 Gson 省略，用空对象代替，保证损坏状态不会丢
            if (partner != null && exchange != null) exchanges[partner] = exchange
            else damaged[key] = value.takeUnless { it.isJsonNull } ?: JsonObject()
        }
        val data = PlayerData(
            f.legacy.orEmpty(), f.properties.orEmpty(), f.current, f.granted.orEmpty(), f.suspended.orEmpty(), exchanges, damaged,
        )
        val sourced = (data.granted + data.exchangedIds()).mapTo(HashSet(), PlayerData::idKey)
        f.unlocked.orEmpty().filterTo(data.unlocked) { PlayerData.idKey(it) !in sourced }
        return data
    }

    private fun parseExchange(json: JsonElement): Exchange? = runCatching {
        val fields = json.asJsonObject
        Exchange(fields["id"].asString, fields["names"].asJsonArray.map { it.asString })
    }.getOrNull()?.takeIf { it.id.isNotBlank() && it.names.isNotEmpty() && it.names.none(String::isBlank) }

    /**
     * 修改任意玩家（在线或离线）的数据，阻塞直到写入完成。只能在异步线程调用。
     * [block] 返回 true 表示有改动需要保存。在线玩家改内存并保存；离线玩家读 → 改 → 写，都在 IO 线程内完成。
     */
    fun update(uuid: UUID, block: (PlayerData) -> Boolean): Boolean = io.submit<Boolean> {
        val data = cache[uuid] ?: readData(uuid)
        val changed = block(data)
        if (changed) write(uuid, snapshot(data))
        changed
    }.get()

    /** 读取玩家数据的副本（在线取内存，离线读磁盘），修改它不会影响实际数据。只能在异步线程调用。 */
    fun peek(uuid: UUID): PlayerData = io.submit<PlayerData> {
        cache[uuid]?.copy() ?: readData(uuid, quarantineCorrupt = false)
    }.get()

    /** 对两名玩家的一次修改。[apply] 会先后作用于副本和实际数据，必须可以重复执行。 */
    class PairChange<T>(val result: T, val apply: (PlayerData, PlayerData) -> Unit)

    /**
     * 同时修改两名玩家（在线或离线）的数据。两份都写入成功后才修改内存；任一失败则还原并以异常结束。
     * [prepare] 在 IO 线程检查最新数据，返回 null 表示放弃；[onWritten] 在写入成功后、内存生效前执行。
     */
    fun <T : Any> updatePair(
        first: UUID,
        second: UUID,
        onWritten: () -> Unit = {},
        prepare: (PlayerData, PlayerData) -> PairChange<T>?,
    ): CompletableFuture<T?> = try {
        CompletableFuture.supplyAsync({ applyPair(first, second, onWritten, prepare) }, io)
    } catch (e: RejectedExecutionException) {
        // 正在停服
        CompletableFuture.failedFuture(e)
    }

    private fun <T : Any> applyPair(
        first: UUID,
        second: UUID,
        onWritten: () -> Unit,
        prepare: (PlayerData, PlayerData) -> PairChange<T>?,
    ): T? {
        require(first != second)
        val a = cache[first] ?: readStrict(first)
        val b = cache[second] ?: readStrict(second)
        for ((uuid, data) in listOf(first to a, second to b)) {
            if (data.damagedExchanges.isNotEmpty()) throw JsonParseException("$uuid 的交换记录无法识别：${data.damagedExchanges.keys}")
        }
        val change = prepare(a, b) ?: return null
        val nextA = a.copy()
        val nextB = b.copy()
        change.apply(nextA, nextB)
        writePair(first, snapshot(nextA), snapshot(a), second, snapshot(nextB))
        onWritten()
        change.apply(a, b)
        return change.result
    }

    /** 先把新内容和还原用的原内容都写成临时文件，再依次替换，这样写到一半磁盘满也不会只改一边。 */
    private fun writePair(first: UUID, newFirst: PlayerDataFile, oldFirst: PlayerDataFile, second: UUID, newSecond: PlayerDataFile) {
        val staged = mutableListOf<Path>()
        try {
            val undo = stage(first, oldFirst).also(staged::add)
            val nextFirst = stage(first, newFirst).also(staged::add)
            val nextSecond = stage(second, newSecond).also(staged::add)
            replace(first, nextFirst)
            try {
                replace(second, nextSecond)
            } catch (e: Exception) {
                try {
                    replace(first, undo)
                } catch (failed: Exception) {
                    staged.remove(undo)
                    e.addSuppressed(failed)
                    logger.log(Level.SEVERE, "还原玩家数据失败：$first，原内容保留在 ${undo.fileName}", failed)
                }
                throw e
            }
        } finally {
            staged.forEach(::discard)
        }
    }

    /** 清理临时文件。失败只记录，不能让已经写成功的存档被当成失败。 */
    private fun discard(tmp: Path) {
        try {
            deleteFile(tmp)
        } catch (e: Exception) {
            logger.log(Level.WARNING, "清理临时文件失败：${tmp.fileName}", e)
        }
    }

    /** 文件损坏或为空时抛出异常，不当成空数据覆盖。 */
    private fun readStrict(uuid: UUID): PlayerData {
        val file = file(uuid)
        if (!file.exists()) return toData(PlayerDataFile())
        val data = gson.fromJson(file.readText(Charsets.UTF_8), PlayerDataFile::class.java)
            ?: throw JsonParseException("玩家数据为空：${file.name}")
        return toData(data)
    }

    /** 备份整个数据目录，返回备份目录。 */
    fun backup(tag: String): File = io.submit<File> {
        val target = File(dir.parentFile, "playerdata-backup-$tag")
        dir.copyRecursively(target, overwrite = false)
        target
    }.get()

    private fun snapshot(data: PlayerData): PlayerDataFile {
        val sourced = (data.granted + data.exchangedIds()).mapTo(HashSet(), PlayerData::idKey)
        return PlayerDataFile(
            unlocked = data.usable().sorted(),
            properties = data.properties.toSortedMap(),
            current = data.current?.takeUnless(data::isRevoking),
            granted = data.granted.sorted().ifEmpty { null },
            legacy = data.unlocked.filter { PlayerData.idKey(it) in sourced }.sorted().ifEmpty { null },
            suspended = data.suspended.sorted().ifEmpty { null },
            exchanges = (data.damagedExchanges + data.exchanges.entries.associate { (k, v) ->
                k.toString() to gson.toJsonTree(mapOf("id" to v.id, "names" to v.names))
            }).toSortedMap().ifEmpty { null },
        )
    }

    private fun read(uuid: UUID, quarantineCorrupt: Boolean): PlayerDataFile {
        val file = file(uuid)
        if (!file.exists()) return PlayerDataFile()
        return try {
            gson.fromJson(file.readText(Charsets.UTF_8), PlayerDataFile::class.java) ?: PlayerDataFile()
        } catch (e: JsonParseException) {
            if (quarantineCorrupt) {
                val broken = File(dir, "$uuid.json.broken-${System.currentTimeMillis()}")
                Files.move(file.toPath(), broken.toPath())
                logger.log(Level.SEVERE, "玩家数据损坏，已备份为 ${broken.name}", e)
            } else {
                logger.log(Level.WARNING, "玩家数据损坏，预览未修改 ${file.name}", e)
            }
            PlayerDataFile()
        }
    }

    /** 异步保存玩家当前数据。 */
    fun save(uuid: UUID) {
        io.execute { cache[uuid]?.let { write(uuid, snapshot(it)) } }
    }

    /** 在 IO 队列中移出缓存并保存；此前的导入先完成，此后的登录排在写入之后。 */
    fun unload(uuid: UUID) {
        io.execute { cache.remove(uuid)?.let { write(uuid, snapshot(it)) } }
    }

    private fun write(uuid: UUID, data: PlayerDataFile) {
        try {
            writeOrThrow(uuid, data)
        } catch (e: Exception) {
            logger.log(Level.SEVERE, "保存玩家数据失败：$uuid", e)
        }
    }

    private fun writeOrThrow(uuid: UUID, data: PlayerDataFile) {
        val tmp = stage(uuid, data)
        try {
            replace(uuid, tmp)
        } finally {
            discard(tmp)
        }
    }

    private fun stage(uuid: UUID, data: PlayerDataFile): Path {
        val tmp = Files.createTempFile(dir.toPath(), "$uuid", ".tmp")
        try {
            return Files.writeString(tmp, gson.toJson(data))
        } catch (e: Exception) {
            discard(tmp)
            throw e
        }
    }

    private fun replace(uuid: UUID, tmp: Path) {
        replaceFile(tmp, file(uuid).toPath())
    }

    /** 插件停用时调用：保存所有在线玩家数据并等待写入完成。 */
    fun shutdown() {
        io.execute { cache.forEach { (uuid, data) -> write(uuid, snapshot(data)) } }
        io.shutdown()
        if (!io.awaitTermination(10, TimeUnit.SECONDS)) logger.severe("等待玩家数据写入超时，部分数据可能未保存")
    }

    private fun file(uuid: UUID) = File(dir, "$uuid.json")
}
