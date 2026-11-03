package moe.yui.morph.client.ui

import moe.yui.morph.client.MorphClientState
import moe.yui.morph.protocol.C2SPreview
import moe.yui.morph.protocol.PropertySpec
import moe.yui.morph.protocol.S2CPreview
import net.minecraft.client.Minecraft
import net.minecraft.network.syncher.SynchedEntityData
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.LivingEntity
import org.slf4j.LoggerFactory

/**
 * 选择界面右侧的预览状态。只在客户端主线程使用。
 *
 * 流程：选中伪装或修改属性 → 发送 [C2SPreview] → 服务器回复 [S2CPreview]（属性表、实际生效的属性）
 * → 新建一个默认外观的预览实体 → 服务器随后发来的原版生成包（[handleSpawn]）和元数据包（[handleMetadata]）应用到它上面。
 *
 * 生成包只是为了让服务器上的 ViaVersion / ViaBackwards 记住实体类型、按类型转换元数据，客户端拦下它，不生成实体。
 * 它带的实体类型是 Via 转换后的：客户端版本没有的生物会变成 Via 替换的生物，预览就换成这种生物。
 * 每次请求带递增的 ID，只接受最新一次的回复，快速连点不会显示错乱。
 */
object PreviewController {
    private val logger = LoggerFactory.getLogger("YuiMorph")

    var selectedId: String? = null
        private set

    /** 当前预览使用的属性（服务器回复后以服务器校验的结果为准）。 */
    var properties: Map<String, String> = emptyMap()
        private set
    var specs: List<PropertySpec> = emptyList()
        private set
    var actions: List<String> = emptyList()
        private set
    var entity: LivingEntity? = null
        private set

    /** 每次收到服务器回复都会变化，界面据此重建属性控件。 */
    var revision = 0
        private set

    private var requestSeq = 0
    private var pendingRequest = -1
    private var previewEntityId = Int.MIN_VALUE

    /** 最近一次收到的回复是不是当前这次请求的。过期回复后面跟着的生成包和元数据只拦下、不应用。 */
    private var replyCurrent = false

    fun select(id: String, properties: Map<String, String>? = null) {
        selectedId = id
        specs = emptyList()
        actions = emptyList()
        this.properties = properties.orEmpty()
        // 先显示默认外观，服务器回复后再换成带属性的
        entity = PreviewEntities.create(id, properties?.get("skin"))
        request(properties)
        revision++
    }

    fun set(key: String, value: String?) {
        val updated = properties.toMutableMap().apply { if (value == null) remove(key) else put(key, value) }
        properties = updated
        request(updated)
    }

    fun reset() {
        properties = emptyMap()
        request(emptyMap())
    }

    private fun request(properties: Map<String, String>?) {
        val id = selectedId ?: return
        if (!MorphClientState.accepted) return
        pendingRequest = ++requestSeq
        MorphClientState.send(C2SPreview(pendingRequest, id, properties))
    }

    fun onPreview(packet: S2CPreview) {
        // 过期的回复也要记下实体 ID：它后面的生成包必须拦下，否则会在世界里真的生成一个实体
        previewEntityId = packet.previewEntityId
        replyCurrent = packet.requestId == pendingRequest && packet.disguiseId == selectedId
        if (!replyCurrent) return
        properties = packet.properties
        specs = packet.specs
        actions = packet.actions
        val skinName = packet.properties["skin"] ?: packet.disguiseId.removePrefix(PreviewEntities.PLAYER_PREFIX)
        packet.skin?.let { SkinCache.put(skinName, it) }
        entity = PreviewEntities.create(packet.disguiseId, packet.properties["skin"], packet.skin)
        revision++
    }

    /**
     * 由 Mixin 调用（ClientPacketListener#handleAddEntity）：是预览实体的生成包就拦下并返回 true。
     * 实体类型和当前预览不同（Via 替换了生物，或者客户端根本没有这种生物）时按它重建预览。
     * 在网络线程上先放行，让原版把包转到主线程再处理。
     */
    @JvmStatic
    fun handleSpawn(entityId: Int, type: EntityType<*>): Boolean {
        if (!Minecraft.getInstance().isSameThread) return false
        if (entityId != previewEntityId) return false
        if (!replyCurrent) return true
        val id = selectedId ?: return true
        // 玩家伪装用假人预览，和生成包里的玩家类型无关
        if (id.startsWith(PreviewEntities.PLAYER_PREFIX) || entity?.type == type) return true
        PreviewEntities.create(type)?.let { entity = it }
        return true
    }

    /**
     * 由 Mixin 调用（ClientPacketListener#handleSetEntityData）：是发给预览实体的元数据就应用并返回 true。
     * 在网络线程上先放行，让原版把包转到主线程再处理。
     */
    @JvmStatic
    fun handleMetadata(entityId: Int, items: List<SynchedEntityData.DataValue<*>>): Boolean {
        if (!Minecraft.getInstance().isSameThread) return false
        if (entityId != previewEntityId) return false
        if (!replyCurrent) return true
        try {
            entity?.entityData?.assignValues(items)
        } catch (e: Exception) {
            logger.warn("无法应用预览外观：{}", e.toString())
        }
        return true
    }

    fun clear() {
        selectedId = null
        properties = emptyMap()
        specs = emptyList()
        actions = emptyList()
        entity = null
        pendingRequest = -1
        replyCurrent = false
    }
}
