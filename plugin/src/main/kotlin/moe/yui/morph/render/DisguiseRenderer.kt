package moe.yui.morph.render

import com.github.retrooper.packetevents.PacketEvents
import com.github.retrooper.packetevents.event.PacketListenerAbstract
import com.github.retrooper.packetevents.event.PacketListenerPriority
import com.github.retrooper.packetevents.event.PacketSendEvent
import com.github.retrooper.packetevents.protocol.entity.data.EntityData
import com.github.retrooper.packetevents.protocol.entity.type.EntityType as PeEntityType
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes
import com.github.retrooper.packetevents.protocol.packettype.PacketType
import com.github.retrooper.packetevents.protocol.player.Equipment
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot as PeSlot
import com.github.retrooper.packetevents.protocol.player.GameMode
import com.github.retrooper.packetevents.protocol.player.TextureProperty
import com.github.retrooper.packetevents.protocol.player.UserProfile
import com.github.retrooper.packetevents.util.Vector3d
import com.github.retrooper.packetevents.wrapper.PacketWrapper
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoRemove
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPassengers
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes
import io.github.retrooper.packetevents.util.SpigotConversionUtil
import moe.yui.morph.disguise.DisguiseProfile
import moe.yui.morph.disguise.DisguiseSession
import moe.yui.morph.disguise.SessionRegistry
import moe.yui.morph.effect.DisguiseSounds
import org.bukkit.Server
import org.bukkit.entity.Player
import org.bukkit.inventory.EquipmentSlot
import java.util.EnumSet
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.Optional
import java.util.logging.Level
import java.util.logging.Logger

/**
 * 服务端渲染：改写发给**其他玩家**的数据包，把伪装中的玩家显示成伪装实体。
 *
 * 伪装实体沿用玩家的 entity id，所以移动、转头、动画等包不需要处理。
 * 监听器运行在 Netty 线程，只读取 [SessionRegistry]，不访问世界状态。
 *
 * 玩家伪装需要客户端先有对应 UUID 的玩家信息，所以会向所有在线玩家发送一个
 * 不显示在 Tab 列表中的虚拟玩家信息（[broadcastProfile]）。
 */
class DisguiseRenderer(
    private val server: Server,
    private val sessions: SessionRegistry,
    private val logger: Logger,
    private val sounds: DisguiseSounds,
) : PacketListenerAbstract(PacketListenerPriority.HIGH) {

    private val pm get() = PacketEvents.getAPI().playerManager

    /**
     * 装了客户端 Mod 的玩家各有一个只发给本人的「代理实体」，用于第三人称看到自己的伪装。
     * 代理 ID 用负数，不会和服务器实体冲突。
     */
    private data class Proxy(val entityId: Int, val uuid: UUID)

    private val proxies = ConcurrentHashMap<UUID, Proxy>()
    private val proxyIds = AtomicInteger(-1000)

    fun register() {
        PacketEvents.getAPI().eventManager.registerListener(this)
    }

    fun unregister() {
        PacketEvents.getAPI().eventManager.unregisterListener(this)
    }

    // ---------------- 被动改写：服务器正常发出的包 ----------------

    override fun onPacketSend(event: PacketSendEvent) {
        if (sessions.isEmpty) return
        try {
            when (event.packetType) {
                PacketType.Play.Server.SPAWN_ENTITY -> onSpawn(event)
                PacketType.Play.Server.ENTITY_METADATA -> onMetadata(event)
                PacketType.Play.Server.UPDATE_ATTRIBUTES -> onAttributes(event)
                PacketType.Play.Server.SOUND_EFFECT -> sounds.rewrite(event)
                PacketType.Play.Server.ENTITY_SOUND_EFFECT -> sounds.rewriteEntity(event)
                PacketType.Play.Server.HURT_ANIMATION -> sounds.onHurtAnimation(event)
                PacketType.Play.Server.DAMAGE_EVENT -> sounds.onDamageEvent(event)
            }
        } catch (e: Exception) {
            logger.log(Level.WARNING, "改写数据包失败：${event.packetType}", e)
        }
    }

    /** 找到这个包对应的伪装会话；发给伪装者自己的包不处理。 */
    private fun sessionFor(event: PacketSendEvent, entityId: Int): DisguiseSession? {
        val session = sessions.byEntityId(entityId) ?: return null
        return if (event.user.uuid == session.playerId) null else session
    }

    private fun onSpawn(event: PacketSendEvent) {
        val packet = WrapperPlayServerSpawnEntity(event)
        val session = sessionFor(event, packet.entityId) ?: return
        packet.entityType = session.entityType
        session.profile?.let { packet.uuid = Optional.of(it.uuid) }
        event.markForReEncode(true)

        // 服务器随后发出的元数据会被过滤，属性覆盖值要在生成之后补发
        if (session.allMetadata.isNotEmpty()) {
            val user = event.user
            val meta = WrapperPlayServerEntityMetadata(session.entityId, session.allMetadata)
            event.tasksAfterSend.add { user.sendPacketSilently(meta) }
        }
    }

    private fun onMetadata(event: PacketSendEvent) {
        val packet = WrapperPlayServerEntityMetadata(event)
        val any = sessions.byEntityId(packet.entityId) ?: return
        if (event.user.uuid == any.playerId) {
            // 发给本人的自身元数据（潜行、姿态等）同步一份给代理实体，本身不改
            val proxy = proxies[any.playerId] ?: return
            val filtered = filterMetadata(any, packet.entityMetadata)
            if (filtered.isNotEmpty()) {
                val copy = WrapperPlayServerEntityMetadata(proxy.entityId, filtered)
                event.tasksAfterSend.add { event.user.sendPacketSilently(copy) }
            }
            return
        }
        val session = any
        val filtered = filterMetadata(session, packet.entityMetadata)
        if (filtered.isEmpty()) {
            event.isCancelled = true
        } else if (filtered.size != packet.entityMetadata.size) {
            packet.entityMetadata = filtered
            event.markForReEncode(true)
        }
    }

    /** 伪装实体没有玩家的属性，客户端收到未知属性会刷警告，直接丢弃。 */
    private fun onAttributes(event: PacketSendEvent) {
        val entityId = WrapperPlayServerUpdateAttributes(event).entityId
        if (sessionFor(event, entityId) != null) event.isCancelled = true
    }

    /**
     * 只保留所有生物通用的字段（索引 0..14），并且去掉被属性覆盖的字段。
     * 血量只在 ≤ 0 时转发（用于死亡动画），否则伪装实体会按玩家血量显示受损外观。
     */
    private fun filterMetadata(session: DisguiseSession, data: List<EntityData<*>>): List<EntityData<*>> = data.filter {
        when {
            it.index > EntityIndex.LAST_COMMON -> false
            it.index in session.overriddenIndices -> false
            it.index == EntityIndex.HEALTH -> (it.value as? Float ?: 1f) <= 0f
            else -> true
        }
    }

    // ---------------- 主动刷新：变身 / 解除时重新生成实体 ----------------

    /**
     * 从 [old] 切换到 [new]（null 表示玩家本体），对所有观察者生效。
     * 必须在玩家所在区域线程调用。
     */
    fun apply(player: Player, old: DisguiseSession?, new: DisguiseSession?) {
        new?.profile?.let { broadcastProfile(it, except = player) }
        refresh(player, new)
        if (proxies.containsKey(player.uniqueId)) respawnProxy(player, new)
        val oldProfile = old?.profile
        if (oldProfile != null && oldProfile.uuid != new?.profile?.uuid) broadcastProfileRemoval(oldProfile)
    }

    /** 对当前所有观察者重新生成该玩家的实体。必须在玩家所在区域线程调用。 */
    fun refresh(player: Player, session: DisguiseSession?) {
        val viewers = player.trackedBy
        if (viewers.isEmpty()) return
        val packets = buildList<PacketWrapper<*>> {
            add(WrapperPlayServerDestroyEntities(player.entityId))
            addAll(spawnPackets(player, session))
        }
        viewers.forEach { send(it, packets) }
    }

    /** 向当前观察者发送元数据更新（动作变化时用，不重新生成实体）。必须在玩家所在区域线程调用。 */
    fun sendMetadata(player: Player, data: List<EntityData<*>>) {
        if (data.isEmpty()) return
        val packet = WrapperPlayServerEntityMetadata(player.entityId, data)
        player.trackedBy.forEach { send(it, listOf(packet)) }
        proxies[player.uniqueId]?.let { send(player, listOf(WrapperPlayServerEntityMetadata(it.entityId, data))) }
    }

    /**
     * 发给客户端界面里的预览实体（只存在于客户端）。
     *
     * [type] 不为 null 时先发一个生成包（客户端 Mod 会拦下，不会真的生成）。服务器装了 ViaVersion / ViaBackwards 时，
     * Via 只对收到过生成包的实体按类型转换元数据（字段增删、索引平移、新生物替换成旧生物），
     * 没有它，其他版本的客户端收到的就是错位的元数据。
     */
    fun sendPreview(player: Player, entityId: Int, type: PeEntityType?, data: List<EntityData<*>>) {
        val packets = buildList<PacketWrapper<*>> {
            if (type != null) {
                val loc = player.location
                add(
                    WrapperPlayServerSpawnEntity(
                        entityId, Optional.of(UUID.randomUUID()), type,
                        Vector3d(loc.x, loc.y, loc.z), 0f, 0f, 0f, 0, Optional.empty(),
                    ),
                )
            }
            if (data.isNotEmpty()) add(WrapperPlayServerEntityMetadata(entityId, data))
        }
        if (packets.isNotEmpty()) send(player, packets)
    }

    // ---------------- 代理实体（客户端 Mod） ----------------

    /** 为装了 Mod 的玩家启用代理，返回代理 ID。 */
    fun enableProxy(player: Player): Int =
        proxies.computeIfAbsent(player.uniqueId) { Proxy(proxyIds.getAndDecrement(), UUID.randomUUID()) }.entityId

    fun disableProxy(uuid: UUID) {
        proxies.remove(uuid)
    }

    fun proxyId(uuid: UUID): Int? = proxies[uuid]?.entityId

    /**
     * 给本人重新生成代理实体（[session] 为 null 时只销毁）。必须在玩家所在区域线程调用。
     * 换世界、重生后客户端会清空实体，也要调用。
     */
    fun respawnProxy(player: Player, session: DisguiseSession?) {
        val proxy = proxies[player.uniqueId] ?: return
        val packets = buildList<PacketWrapper<*>> {
            add(WrapperPlayServerDestroyEntities(proxy.entityId))
            if (session != null) {
                // 玩家伪装需要本人的客户端也认识这个虚拟档案
                session.profile?.let { add(profileAdd(it)) }
                addAll(spawnPackets(player, session, proxy.entityId, session.profile?.uuid ?: proxy.uuid, passengers = false))
            }
        }
        send(player, packets)
    }

    /** 代理实体的装备更新（服务器不会给本人发自己的装备包）。 */
    fun sendProxyEquipment(player: Player) {
        val proxy = proxies[player.uniqueId] ?: return
        send(player, listOf(WrapperPlayServerEntityEquipment(proxy.entityId, equipment(player))))
    }

    /** 让所有在线玩家（除 [except]）知道这个虚拟档案，玩家伪装的实体才能生成。 */
    fun broadcastProfile(profile: DisguiseProfile, except: Player?) {
        val packet = profileAdd(profile)
        server.onlinePlayers.forEach { if (it != except) send(it, listOf(packet)) }
    }

    fun broadcastProfileRemoval(profile: DisguiseProfile) {
        val packet = WrapperPlayServerPlayerInfoRemove(profile.uuid)
        server.onlinePlayers.forEach { send(it, listOf(packet)) }
    }

    /** 新进服的玩家需要补发所有玩家伪装的虚拟档案。 */
    fun sendProfilesTo(viewer: Player) {
        val packets = sessions.all().filter { it.playerId != viewer.uniqueId }.mapNotNull { it.profile }.map(::profileAdd)
        if (packets.isNotEmpty()) send(viewer, packets)
    }

    private fun profileAdd(profile: DisguiseProfile): WrapperPlayServerPlayerInfoUpdate {
        val textures = profile.skin?.let { listOf(TextureProperty("textures", it.value, it.signature)) }.orEmpty()
        val info = WrapperPlayServerPlayerInfoUpdate.PlayerInfo(
            UserProfile(profile.uuid, profile.name, textures), false, 0, GameMode.SURVIVAL, null, null,
        )
        return WrapperPlayServerPlayerInfoUpdate(
            EnumSet.of(
                WrapperPlayServerPlayerInfoUpdate.Action.ADD_PLAYER,
                WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LISTED,
                WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_GAME_MODE,
                WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LATENCY,
            ),
            info,
        )
    }

    private fun send(viewer: Player, packets: List<PacketWrapper<*>>) {
        // 假人插件（FakePlayer 等）的玩家没有真实连接，PacketEvents 没有接管，跳过
        if (pm.getUser(viewer) == null) return
        try {
            // 用 silently 发送，避免被自己的监听器再处理一遍
            packets.forEach { pm.sendPacketSilently(viewer, it) }
        } catch (e: Exception) {
            logger.log(Level.FINE, "向 ${viewer.name} 发送伪装数据失败", e)
        }
    }

    private fun spawnPackets(
        player: Player,
        session: DisguiseSession?,
        entityId: Int = player.entityId,
        uuid: UUID = session?.profile?.uuid ?: player.uniqueId,
        passengers: Boolean = true,
    ): List<PacketWrapper<*>> {
        val loc = player.location
        val vel = player.velocity
        val type = session?.entityType ?: EntityTypes.PLAYER
        val metadata = if (session == null) {
            EntitySnapshot.realPlayer(player)
        } else {
            EntitySnapshot.common(player).filter { it.index !in session.overriddenIndices } + session.allMetadata
        }

        return buildList {
            add(
                WrapperPlayServerSpawnEntity(
                    entityId, Optional.of(uuid), type,
                    Vector3d(loc.x, loc.y, loc.z), loc.pitch, loc.yaw, loc.yaw, 0,
                    Optional.of(Vector3d(vel.x, vel.y, vel.z)),
                ),
            )
            add(WrapperPlayServerEntityMetadata(entityId, metadata))
            add(WrapperPlayServerEntityEquipment(entityId, equipment(player)))
            if (!passengers) return@buildList
            // 实体被销毁后客户端会丢失乘坐关系，需要补发
            player.vehicle?.let { v -> add(WrapperPlayServerSetPassengers(v.entityId, v.passengers.map { it.entityId }.toIntArray())) }
            if (player.passengers.isNotEmpty()) {
                add(WrapperPlayServerSetPassengers(player.entityId, player.passengers.map { it.entityId }.toIntArray()))
            }
        }
    }

    private fun equipment(player: Player): List<Equipment> {
        val eq = player.equipment
        return SLOTS.map { (bukkit, pe) -> Equipment(pe, SpigotConversionUtil.fromBukkitItemStack(eq.getItem(bukkit))) }
    }

    private companion object {
        val SLOTS = listOf(
            EquipmentSlot.HAND to PeSlot.MAIN_HAND,
            EquipmentSlot.OFF_HAND to PeSlot.OFF_HAND,
            EquipmentSlot.FEET to PeSlot.BOOTS,
            EquipmentSlot.LEGS to PeSlot.LEGGINGS,
            EquipmentSlot.CHEST to PeSlot.CHEST_PLATE,
            EquipmentSlot.HEAD to PeSlot.HELMET,
        )
    }
}
