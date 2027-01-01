package moe.yui.morph.listener

import com.destroystokyo.paper.event.player.PlayerPostRespawnEvent
import moe.yui.morph.Permissions
import moe.yui.morph.YuiMorphPlugin
import moe.yui.morph.disguise.DisguiseId
import moe.yui.morph.storage.PlayerData
import moe.yui.morph.util.runOnRegion
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDeathEvent
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.player.AsyncPlayerPreLoginEvent
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import java.util.logging.Level

class PlayerListener(private val plugin: YuiMorphPlugin) : Listener {
    private val manager get() = plugin.disguises

    /** 登录前在异步线程加载数据，进服时数据已就绪。 */
    @EventHandler(priority = EventPriority.MONITOR)
    fun onPreLogin(event: AsyncPlayerPreLoginEvent) {
        if (event.loginResult == AsyncPlayerPreLoginEvent.Result.ALLOWED) plugin.store.load(event.uniqueId)
    }

    /** 兜底：插件在玩家在线时启用，或者预登录事件被其他插件拦截后又放行。 */
    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        val player = event.player
        // 即使预登录命中过缓存，旧连接的退出也可能在两个事件之间排入 IO 队列。
        plugin.store.loadAsync(player.uniqueId).thenAccept { data ->
            player.runOnRegion(plugin) { restoreOrForce(player, data) }
        }
        plugin.renderer.sendProfilesTo(player)
    }

    /** 进服时：强制伪装优先；否则恢复下线前的伪装（仍然检查解锁和权限）。 */
    private fun restoreOrForce(player: Player, data: PlayerData) {
        if (!manager.drain.accepting) return
        // 登录途中被解除的交换已经清掉了恢复记录，这里没有旧会话要收回
        data.revoking.clear()
        val saved = data.current?.let(DisguiseId::parse)
        data.current = null
        val forced = plugin.morphConfig.forcedDisguise?.let(DisguiseId::parse)
        when {
            forced != null && manager.isForced(player) -> manager.morph(player, forced, force = true)
            saved != null && plugin.morphConfig.restoreOnJoin -> manager.morph(player, saved)
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onQuit(event: PlayerQuitEvent) {
        val player = event.player
        val id = player.uniqueId
        // 单项清理失败不能阻断后续清理和存档。
        fun cleanup(step: String, action: () -> Unit) {
            try {
                action()
            } catch (e: Exception) {
                plugin.logger.log(Level.WARNING, "玩家 $id 退出时${step}失败", e)
            }
        }
        // 排空完成到正式注销之间下线，不要用空会话覆盖刚保存的伪装。
        val session = manager.current(player)
        if (session != null || manager.drain.accepting) plugin.store[id]?.current = session?.disguise?.toString()
        cleanup("恢复伪装") { manager.onQuit(player) }
        cleanup("清理请求") { plugin.requests.onQuit(id) }
        cleanup("清理音效") { plugin.sounds.onQuit(id) }
        cleanup("清理客户端") { plugin.client.onQuit(id) }
        cleanup("保存数据") { plugin.store.unload(id) }
    }

    /** 重生后玩家属性会重建，重新应用碰撞箱和血量。 */
    @EventHandler
    fun onRespawn(event: PlayerPostRespawnEvent) {
        val player = event.player
        manager.syncEntityId(player)
        manager.current(player)?.let {
            plugin.effects.apply(player, it)
            // 重生后客户端世界重建，代理实体需要重新生成
            plugin.renderer.respawnProxy(player, it)
        }
    }

    /** 死亡时解除伪装（强制伪装不受影响）。 */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onPlayerDeath(event: PlayerDeathEvent) {
        val player = event.player
        if (plugin.morphConfig.unmorphOnDeath && manager.current(player) != null && manager.unmorph(player, silent = true)) {
            plugin.messages.send(player, "morph.death-removed")
        }
    }

    @EventHandler
    fun onChangeWorld(event: PlayerChangedWorldEvent) {
        val player = event.player
        manager.syncEntityId(player)
        manager.current(player)?.let { plugin.renderer.respawnProxy(player, it) }
        if (manager.current(player) != null && plugin.morphConfig.isWorldDisabled(player.world.name)) {
            manager.unmorph(player, silent = true, force = true)
            plugin.messages.send(player, "morph.world-disabled-removed")
        }
    }

    /** 击杀解锁。事件在死者所在区域线程触发，解锁操作切到击杀者的线程执行。 */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onDeath(event: EntityDeathEvent) {
        val victim = event.entity
        if (!plugin.morphConfig.grantsOnKill(victim is Player)) return
        val killer = victim.killer ?: return
        if (killer == victim || NO_GRANT_TAG in victim.scoreboardTags) return

        val id = when (victim) {
            is Player -> DisguiseId.Player(victim.name)
            else -> DisguiseId.of(victim.type) ?: return
        }
        if (!plugin.morphConfig.grantsOnKill(id)) return
        killer.runOnRegion(plugin) {
            if (killer.hasPermission(Permissions.ACQUIRE)) manager.unlock(killer, id)
        }
    }

    private companion object {
        const val NO_GRANT_TAG = "yuimorph_nogrant"
    }
}
