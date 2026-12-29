package moe.yui.morph.disguise

import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes
import com.github.retrooper.packetevents.protocol.entity.type.EntityType as PeEntityType
import io.github.retrooper.packetevents.util.SpigotConversionUtil
import moe.yui.morph.Permissions
import moe.yui.morph.YuiMorphPlugin
import moe.yui.morph.disguise.property.DisguiseProperties
import moe.yui.morph.disguise.property.PropertyDefs
import moe.yui.morph.i18n.ph
import moe.yui.morph.render.PeMetadata
import moe.yui.morph.request.finishRevoking
import moe.yui.morph.skin.ResolvedSkin
import moe.yui.morph.util.runOnRegion
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import java.util.UUID

/**
 * 伪装的增删、属性和解锁管理。
 *
 * 所有 `morph` / `unmorph` / `setProperty` 调用都必须在目标玩家的区域线程执行（使用 `player.runOnRegion`）。
 */
class DisguiseManager(private val plugin: YuiMorphPlugin) {
    val sessions = SessionRegistry()
    internal val drain = DisguiseDrain<Player>(
        logger = plugin.logger,
        activeIds = { sessions.all().map { it.playerId } },
        findPlayer = plugin.server::getPlayer,
        schedule = { player, run, retired -> player.scheduler.run(plugin, { run.run() }, retired) != null },
        owned = Bukkit::isOwnedByCurrentRegion,
        remember = { id -> sessions[id]?.let { plugin.store[id]?.current = it.disguise.toString() } },
        restore = { player -> current(player) == null || unmorph(player, silent = true, force = true) },
    )

    /** 玩家伪装需要异步获取皮肤；记录每个玩家最新一次请求，过期的结果直接丢弃。 */
    private val pending = PendingMorphs()

    private val msg get() = plugin.messages
    private val props get() = plugin.properties

    fun current(player: Player): DisguiseSession? = sessions[player.uniqueId]

    /** 配置了强制伪装，并且玩家没有绕过权限。 */
    fun isForced(player: Player): Boolean =
        plugin.morphConfig.forcedDisguise != null && !player.hasPermission(Permissions.FORCED_BYPASS)

    /** 任一来源（单独授予、交换、旧记录）有授权即可；玩家名不区分大小写。 */
    fun isUnlocked(player: Player, id: DisguiseId): Boolean =
        plugin.store[player.uniqueId]?.isUnlocked(id.toString()) ?: false

    /** 玩家可以选择的伪装：已解锁的，或者拥有 [Permissions.MORPH_ANY] 时的全部生物。 */
    fun available(player: Player): List<DisguiseId> {
        val unlocked = plugin.store[player.uniqueId]?.usable().orEmpty().mapNotNull(DisguiseId::parse)
        val all = if (player.hasPermission(Permissions.MORPH_ANY)) DisguiseId.allMobs() + unlocked else unlocked
        return all.distinct().filter { !plugin.morphConfig.isBanned(it) && Permissions.canMorphAs(player, it) }
    }

    /**
     * 变身。[force] 为 true 时跳过解锁、权限和封禁检查（管理员强制）。
     * 返回 true 表示已开始变身（玩家伪装在皮肤获取完成后才生效）；失败时已经给玩家发送了原因。
     */
    /**
     * [properties] 为 null 时使用该伪装上次保存的属性；否则使用这组属性（校验、按权限过滤后保存）。
     * 已经是这个伪装时，带属性的请求会直接更新属性。
     */
    fun morph(player: Player, id: DisguiseId, force: Boolean = false, properties: Map<String, String>? = null): Boolean {
        if (!drain.accepting) return false
        val name = ph("disguise", id.displayName())

        if (!force) {
            val reason = when {
                isForced(player) -> "morph.forced"
                plugin.morphConfig.isWorldDisabled(player.world.name) -> "morph.world-disabled"
                plugin.morphConfig.isBanned(id) -> "morph.banned"
                !Permissions.canMorphAs(player, id) -> "morph.no-permission"
                !isUnlocked(player, id) && !player.hasPermission(Permissions.MORPH_ANY) -> "morph.not-unlocked"
                else -> null
            }
            if (reason != null) {
                msg.send(player, reason, name)
                return false
            }
        }

        val requested = properties?.let { allowedProperties(player, id, it).also { p -> saveProperties(player, id, p) } }
        val current = current(player)
        if (current?.disguise == id) {
            if (requested == null || requested == current.properties) {
                msg.send(player, "morph.already", name)
                return false
            }
            // 同一个伪装只换属性：玩家伪装换皮肤需要重新获取档案
            if (id is DisguiseId.Player && requested[PropertyDefs.SKIN] != current.properties[PropertyDefs.SKIN]) {
                morphAsPlayer(player, id, requested)
            } else {
                if (!activate(player, buildSession(player, id, requested, current.profile))) return false
                msg.send(player, "morph.success", name)
            }
            return true
        }

        val saved = requested ?: savedProperties(player, id)
        if (!plugin.effects.hasSpaceFor(player, id, props.retain(typeKey(id), saved))) {
            msg.send(player, "morph.no-space", name)
            return false
        }
        when (id) {
            is DisguiseId.Mob -> {
                pending.cancel(player.uniqueId)
                if (!activate(player, buildSession(player, id, saved, null))) return false
                msg.send(player, "morph.success", name)
            }
            is DisguiseId.Player -> morphAsPlayer(player, id, saved)
        }
        return true
    }

    /** 玩家伪装：先获取皮肤（可以用 `skin` 属性换成别人的皮肤），再回到玩家线程生效。 */
    private fun morphAsPlayer(player: Player, id: DisguiseId.Player, properties: Map<String, String>) {
        val request = pending.start(player.uniqueId, id)
        val skinName = properties[PropertyDefs.SKIN] ?: id.name
        msg.send(player, "morph.fetching-skin", ph("name", skinName))

        plugin.skins.resolve(skinName).whenComplete { result, _ ->
            player.runOnRegion(plugin) {
                // 期间玩家又变身成别的、解除了伪装或解除了交换，丢弃这次结果
                if (!pending.finish(player.uniqueId, request) || isRevoking(player, id)) return@runOnRegion
                val skin = result ?: ResolvedSkin(skinName, null)
                if (skin.skin == null) msg.send(player, "morph.skin-failed", ph("name", skinName))

                // 用 Mojang 返回的正确大小写作为显示名
                val shown = if (skinName.equals(id.name, ignoreCase = true)) DisguiseId.Player(skin.name) else id
                val profile = DisguiseProfile(virtualUuid(player.uniqueId, shown.name, skinName), shown.name, skin.skin)
                if (!activate(player, buildSession(player, shown, properties, profile))) return@runOnRegion
                msg.send(player, "morph.success", ph("disguise", shown.displayName()))
            }
        }
    }

    private fun buildSession(
        player: Player,
        id: DisguiseId,
        properties: Map<String, String>,
        profile: DisguiseProfile?,
    ): DisguiseSession {
        val entityType = entityType(id)
        val typeKey = typeKey(id)
        val valid = props.retain(typeKey, properties)
        return DisguiseSession(
            playerId = player.uniqueId,
            entityId = player.entityId,
            disguise = id,
            entityType = entityType,
            properties = valid,
            metadata = props.metadata(typeKey, valid).mapNotNull(PeMetadata::toEntityData),
            profile = profile,
        )
    }

    private fun activate(player: Player, session: DisguiseSession): Boolean {
        val old = current(player)
        if (!drain.publish { sessions.put(session) }) return false
        plugin.actions.forget(player)
        plugin.renderer.apply(player, old, session)
        plugin.effects.apply(player, session)
        plugin.client.onDisguiseChanged(player, session)
        return true
    }

    /** 解除伪装。没有伪装时返回 false。[force] 为 true 时无视强制伪装（管理员、死亡等）。 */
    fun unmorph(player: Player, silent: Boolean = false, force: Boolean = false): Boolean {
        if (!force && isForced(player)) {
            if (!silent) msg.send(player, "morph.forced")
            return false
        }
        val hadPending = pending.cancel(player.uniqueId)
        plugin.actions.forget(player)
        val old = current(player)
        if (old == null) {
            if (!silent && !hadPending) msg.send(player, "morph.not-disguised")
            return hadPending
        }
        clearSession(player, old)
        if (!silent) msg.send(player, "morph.unmorph")
        return true
    }

    private fun clearSession(player: Player, old: DisguiseSession) {
        plugin.effects.clear(player)
        plugin.renderer.apply(player, old, null)
        plugin.client.onDisguiseChanged(player, null)
        // 全部恢复成功才移除；中途抛错时保留会话，避免下一次排空误报成功。
        sessions.remove(player.uniqueId)
    }

    // ---------------- 属性 ----------------

    /**
     * 设置（[value] 非 null）或重置当前伪装的属性，并保存为该伪装的默认属性。
     * 校验失败时已经给玩家发送了原因。
     */
    fun setProperty(player: Player, key: String, value: String?): Boolean {
        if (!drain.accepting) return false
        val session = current(player) ?: run {
            msg.send(player, "property.not-disguised")
            return false
        }
        val typeKey = typeKey(session.disguise)
        val propKey = props.key(typeKey, key) ?: run {
            msg.send(player, "property.unknown-key", ph("key", key))
            return false
        }
        if (propKey.permission != null && !player.hasPermission(propKey.permission)) {
            msg.send(player, "property.no-permission", ph("key", propKey.name))
            return false
        }

        val updated = session.properties.toMutableMap()
        if (value == null) {
            updated.remove(propKey.name)
        } else {
            val normalized = props.normalize(propKey, value) ?: run {
                msg.send(player, "property.invalid-value", ph("key", propKey.name), ph("value", value))
                return false
            }
            updated[propKey.name] = normalized
        }
        saveProperties(player, session.disguise, updated)

        if (propKey.name == PropertyDefs.SKIN) {
            // 换皮肤需要重新获取档案
            morphAsPlayer(player, session.disguise as DisguiseId.Player, updated)
        } else {
            if (!activate(player, buildSession(player, session.disguise, updated, session.profile))) return false
        }
        val key2 = if (value == null) "property.reset" else "property.set"
        msg.send(player, key2, ph("key", propKey.name), ph("value", updated[propKey.name] ?: ""))
        return true
    }

    private fun propertyStoreKey(id: DisguiseId) = if (id is DisguiseId.Player) id.toString().lowercase() else id.toString()

    /** 校验属性值，并去掉玩家没有权限设置的属性（例如没有 yuimorph.property.skin 时的 skin）。 */
    fun allowedProperties(player: Player, id: DisguiseId, raw: Map<String, String>): Map<String, String> {
        val typeKey = typeKey(id)
        val normalized = raw.mapNotNull { (k, v) ->
            val key = props.key(typeKey, k) ?: return@mapNotNull null
            if (key.permission != null && !player.hasPermission(key.permission)) return@mapNotNull null
            props.normalize(key, v)?.let { key.name to it }
        }.toMap()
        return props.retain(typeKey, normalized)
    }

    /** 玩家能看到和设置的属性（按权限过滤）。 */
    fun allowedKeys(player: Player, id: DisguiseId) =
        props.keys(typeKey(id)).filter { it.permission == null || player.hasPermission(it.permission) }

    fun savedProperties(player: Player, id: DisguiseId): Map<String, String> =
        plugin.store[player.uniqueId]?.properties?.get(propertyStoreKey(id)).orEmpty()

    private fun saveProperties(player: Player, id: DisguiseId, properties: Map<String, String>) {
        val data = plugin.store[player.uniqueId] ?: return
        val key = propertyStoreKey(id)
        if (properties.isEmpty()) data.properties.remove(key) else data.properties[key] = properties.toMap()
        plugin.store.save(player.uniqueId)
    }

    // ---------------- 解锁 ----------------

    /** 单独授予伪装并保存。已经单独授予过返回 false；通过交换或旧记录拥有时也会补记，但不重复提示。 */
    fun unlock(player: Player, id: DisguiseId, notify: Boolean = true): Boolean {
        val data = plugin.store[player.uniqueId] ?: return false
        val usable = isUnlocked(player, id)
        if (!data.grant(id.toString())) return false
        plugin.store.save(player.uniqueId)
        plugin.client.syncAvailable(player)
        if (notify && !usable) msg.send(player, "unlock.new", ph("disguise", id.displayName()))
        return true
    }

    fun revoke(player: Player, id: DisguiseId): Boolean {
        val data = plugin.store[player.uniqueId] ?: return false
        if (!data.remove(id.toString())) return false
        plugin.store.save(player.uniqueId)
        plugin.client.syncAvailable(player)
        if (current(player)?.disguise == id) unmorph(player, force = true)
        return true
    }

    /** 交换写入后，刷新获得新伪装的玩家。必须在玩家区域线程调用。 */
    fun onExchanged(player: Player, id: DisguiseId.Player) {
        plugin.client.syncAvailable(player)
        msg.send(player, "unlock.new", ph("disguise", id.displayName()))
    }

    /**
     * 解除交换后，收回不再有授权的玩家伪装 [lost]（小写 ID）：取消还在等皮肤的变身，解除正在使用的伪装。
     * 必须在交换记录删除之后、于玩家区域线程调用。其他伪装和强制伪装不受影响。
     */
    fun onExchangeRevoked(player: Player, lost: Set<String>) {
        val data = plugin.store[player.uniqueId] ?: return
        // 解除和进服恢复交错时，标记可能已被清掉，重新标上再检查
        data.revoking += lost
        pending.cancelIf(player.uniqueId) { isRevoking(player, it) }
        current(player)?.takeIf { isRevoking(player, it.disguise) }?.let {
            plugin.actions.forget(player)
            clearSession(player, it)
        }
        // 收回成功才结束标记；中途抛错时保留，退出存档不会记下旧伪装
        if (data.finishRevoking(lost)) plugin.store.save(player.uniqueId)
        plugin.client.syncAvailable(player)
    }

    /** 授权刚随交换解除、还没收回的伪装；配置强制的伪装除外。 */
    private fun isRevoking(player: Player, id: DisguiseId): Boolean {
        val text = id.toString()
        if (plugin.store[player.uniqueId]?.isRevoking(text) != true) return false
        return !(isForced(player) && text.equals(plugin.morphConfig.forcedDisguise, ignoreCase = true))
    }

    // ---------------- 生命周期 ----------------

    /** 玩家下线：丢弃会话；玩家伪装的虚拟档案需要从其他客户端移除。 */
    fun onQuit(player: Player) {
        pending.cancel(player.uniqueId)
        plugin.actions.forget(player)
        if (current(player) == null) return
        // 在玩家存档之前恢复血量上限，避免下次进服时血量被截断
        try {
            if (Bukkit.isOwnedByCurrentRegion(player)) plugin.effects.clear(player)
            else plugin.logger.warning("退出时不在玩家所属区域，跳过属性恢复：${player.uniqueId}")
        } finally {
            sessions.remove(player.uniqueId)?.profile?.let(plugin.renderer::broadcastProfileRemoval)
        }
    }

    /** 玩家重生 / 换世界后 entity id 可能变化，重新登记。 */
    fun syncEntityId(player: Player) {
        val session = current(player) ?: return
        if (session.entityId != player.entityId) sessions.put(session.copy(entityId = player.entityId))
    }

    companion object {
        /** 伪装实体在数据包里的类型。 */
        fun entityType(id: DisguiseId): PeEntityType = when (id) {
            is DisguiseId.Mob -> SpigotConversionUtil.fromBukkitEntityType(id.type)
            is DisguiseId.Player -> EntityTypes.PLAYER
        }

        fun typeKey(id: DisguiseId): String = when (id) {
            is DisguiseId.Mob -> id.type.key.asString()
            is DisguiseId.Player -> DisguiseProperties.PLAYER
        }

        /** 虚拟 UUID：由伪装者、伪装名和皮肤来源决定。换皮肤会得到新 UUID，客户端才会重新加载皮肤。 */
        fun virtualUuid(owner: UUID, name: String, skinName: String): UUID =
            UUID.nameUUIDFromBytes("yuimorph:$owner:${name.lowercase()}:${skinName.lowercase()}".toByteArray())
    }
}
