package moe.yui.morph.request

import moe.yui.morph.Permissions
import moe.yui.morph.YuiMorphPlugin
import moe.yui.morph.command.RootCommand
import moe.yui.morph.disguise.DisguiseId
import moe.yui.morph.i18n.ph
import moe.yui.morph.storage.PlayerData
import moe.yui.morph.util.runAsync
import moe.yui.morph.util.runOnRegion
import net.kyori.adventure.text.event.ClickEvent
import org.bukkit.entity.Player
import java.util.UUID
import java.util.logging.Level

/**
 * 玩家间的伪装交换：A 向 B 发送请求，B 接受后双方可以使用对方的玩家伪装；任一方之后可以单方面解除。
 *
 * 请求和待确认的解除只存在内存里，超时或下线后失效；交换记录由 [ExchangeLedger] 写入双方存档。
 * 涉及某个玩家的操作（伪装、发消息）会切到该玩家的区域线程执行。
 */
class RequestManager(private val plugin: YuiMorphPlugin) {
    private val book = RequestBook()
    private val confirmations = RevokeConfirmations()
    private val ledger = ExchangeLedger(plugin.store)
    private val msg get() = plugin.messages

    fun send(from: Player, to: Player) {
        when {
            from == to -> return msg.send(from, "request.self")
            plugin.disguises.isUnlocked(from, DisguiseId.Player(to.name)) &&
                plugin.disguises.isUnlocked(to, DisguiseId.Player(from.name)) ->
                return msg.send(from, "request.already-exchanged", ph("player", to.name))
        }
        val timeout = plugin.morphConfig.requestTimeoutSeconds
        if (!book.open(from.uniqueId, from.name, to.uniqueId, timeout * 1000L)) {
            return msg.send(from, "request.pending", ph("player", to.name))
        }
        msg.send(from, "request.sent", ph("player", to.name), ph("seconds", timeout.toString()))

        val accept = msg.get("request.accept-button").clickEvent(ClickEvent.runCommand("/${RootCommand.ALIAS} request accept ${from.name}"))
        val deny = msg.get("request.deny-button").clickEvent(ClickEvent.runCommand("/${RootCommand.ALIAS} request deny ${from.name}"))
        to.runOnRegion(plugin) {
            val received = msg.get("request.received", ph("player", from.name), ph("seconds", timeout.toString()))
            msg.send(to, received.appendSpace().append(accept).appendSpace().append(deny))
        }
    }

    /** [target] 接受来自 [fromName] 的请求。 */
    fun accept(target: Player, fromName: String) {
        val (key, request) = book.accept(target.uniqueId, fromName)
            ?: return msg.send(target, "request.not-found", ph("player", fromName))
        val from = plugin.server.getPlayer(key.from)
        if (from == null) {
            book.complete(key, request)
            return msg.send(target, "request.offline", ph("player", request.fromName))
        }

        val fromId = DisguiseId.Player(from.name)
        val targetId = DisguiseId.Player(target.name)
        ledger.exchange(target.uniqueId, targetId.name, from.uniqueId, fromId.name) { book.complete(key, request) }
            .whenComplete { result, error ->
                if (error != null) {
                    plugin.logger.log(Level.SEVERE, "保存伪装交换失败：${key.from} / ${key.to}", error)
                    for (player in listOf(target, from)) player.runOnRegion(plugin) { msg.send(player, "request.save-failed") }
                    return@whenComplete
                }
                target.runOnRegion(plugin) {
                    if (result == null) return@runOnRegion msg.send(target, "request.not-found", ph("player", fromId.name))
                    if (result.firstNew) plugin.disguises.onExchanged(target, fromId)
                    msg.send(target, "request.accepted", ph("player", fromId.name))
                }
                if (result != null) from.runOnRegion(plugin) {
                    if (result.secondNew) plugin.disguises.onExchanged(from, targetId)
                    msg.send(from, "request.accepted-by", ph("player", targetId.name))
                }
            }
    }

    fun deny(target: Player, fromName: String) {
        val (key, request) = book.take(target.uniqueId, fromName)
            ?: return msg.send(target, "request.not-found", ph("player", fromName))
        msg.send(target, "request.denied", ph("player", request.fromName))
        plugin.server.getPlayer(key.from)?.let { from ->
            from.runOnRegion(plugin) { msg.send(from, "request.denied-by", ph("player", target.name)) }
        }
    }

    // ---------------- 解除交换 ----------------

    private sealed interface Lookup {
        class Ready(val partner: Partner, val plan: RevokePlan) : Lookup
        class Failed(val message: String) : Lookup
    }

    /** 查找和 [name] 的交换并请玩家确认，此时不做任何修改。命令和界面共用。 */
    fun askRevoke(player: Player, name: String) {
        if (!player.hasPermission(Permissions.REQUEST_REVOKE)) return
        val self = player.uniqueId
        val selfName = player.name
        plugin.runAsync {
            val found = lookup(self, selfName, name)
            player.runOnRegion(plugin) {
                when (found) {
                    is Lookup.Ready -> prompt(player, confirmations.open(self, selfName, name, found.partner, found.plan))
                    is Lookup.Failed -> msg.send(player, found.message)
                }
            }
        }
    }

    /** 阻塞读取双方存档，只能在异步线程调用。 */
    private fun lookup(self: UUID, selfName: String, name: String): Lookup = try {
        val server = plugin.server
        val own = plugin.store.peek(self)
        val owner = server.getPlayerExact(name)?.uniqueId ?: server.getOfflinePlayerIfCached(name)?.uniqueId
        val identity = ExchangeLedger.identify(own, self, name, owner) { id ->
            server.getPlayer(id)?.name ?: server.getOfflinePlayer(id).name
        }
        when (identity) {
            is Identity.Found -> {
                val other = plugin.store.peek(identity.partner.uuid)
                val plan = ExchangeLedger.plan(own, other, self, selfName, identity.partner)
                when {
                    plan != null -> Lookup.Ready(identity.partner, plan)
                    ExchangeLedger.isAmbiguous(other, self, selfName) -> Lookup.Failed("request.revoke-unclear")
                    else -> Lookup.Failed("request.revoke-none")
                }
            }
            Identity.Unclear -> Lookup.Failed("request.revoke-unclear")
            Identity.NoRecord -> Lookup.Failed("request.revoke-none")
        }
    } catch (e: Exception) {
        plugin.logger.log(Level.WARNING, "读取伪装交换记录失败：$self", e)
        Lookup.Failed("request.save-failed")
    }

    private fun prompt(player: Player, entry: RevokeConfirmations.Entry) {
        val command = "/${RootCommand.ALIAS} request revoke ${entry.partner.name} ${entry.token}"
        var text = msg.get("request.revoke-confirm", ph("player", entry.partner.name))
            .appendNewline().append(msg.get("request.revoke-notice"))
        if (entry.plan.legacy) text = text.appendNewline().append(msg.get("request.revoke-legacy"))
        msg.send(
            player,
            text.appendNewline()
                .append(msg.get("request.revoke-confirm-button").clickEvent(ClickEvent.runCommand(command)))
                .appendSpace()
                .append(msg.get("request.revoke-cancel-button").clickEvent(ClickEvent.runCommand("$command cancel"))),
        )
    }

    fun cancelRevoke(player: Player, token: String) {
        if (!player.hasPermission(Permissions.REQUEST_REVOKE)) return
        if (confirmations.take(player.uniqueId, token) == null) msg.send(player, "request.revoke-expired")
    }

    /** 玩家确认解除。身份或记录和确认时不一致（名字易主、已解除、又重新交换等）则不做修改。 */
    fun confirmRevoke(player: Player, token: String) {
        if (!player.hasPermission(Permissions.REQUEST_REVOKE)) return
        val self = player.uniqueId
        val entry = confirmations.take(self, token) ?: return msg.send(player, "request.revoke-expired")
        val partner = entry.partner
        plugin.runAsync {
            val found = lookup(self, entry.selfName, entry.input)
            if (found !is Lookup.Ready || found.partner != partner || found.plan != entry.plan) {
                val message = (found as? Lookup.Failed)?.message?.takeIf { it == "request.save-failed" } ?: "request.revoke-expired"
                return@runAsync player.runOnRegion(plugin) { msg.send(player, message) }
            }
            ledger.revoke(self, entry.selfName, partner, entry.plan) { book.cancelBetween(self, partner.uuid) }
                .whenComplete { revoked, error ->
                    if (error != null) {
                        plugin.logger.log(Level.SEVERE, "解除伪装交换失败：$self / ${partner.uuid}", error)
                        return@whenComplete player.runOnRegion(plugin) { msg.send(player, "request.save-failed") }
                    }
                    if (revoked == null) {
                        return@whenComplete player.runOnRegion(plugin) { msg.send(player, "request.revoke-expired") }
                    }
                    settle(self, revoked.own, "request.revoked", partner.name)
                    settle(partner.uuid, revoked.partner, "request.revoked-by", entry.selfName)
                }
        }
    }

    /**
     * 收回在线玩家正在使用的伪装并通知。离线玩家的存档已经处理完；
     * 恰好在此时下线也不用补清，[PlayerData.revoking] 保证退出存档不会记下它。
     */
    private fun settle(uuid: UUID, lost: Set<String>, message: String, otherName: String) {
        val player = plugin.server.getPlayer(uuid) ?: return
        player.runOnRegion(plugin) {
            reclaim(player, lost, retry = true)
            msg.send(player, message, ph("player", otherName))
            if (plugin.disguises.isUnlocked(player, DisguiseId.Player(otherName))) msg.send(player, "request.revoke-kept")
        }
    }

    /** 收回失败时不影响通知，稍后再试一次（重复执行是安全的）。 */
    private fun reclaim(player: Player, lost: Set<String>, retry: Boolean) {
        try {
            plugin.disguises.onExchangeRevoked(player, lost)
        } catch (e: Exception) {
            plugin.logger.log(Level.SEVERE, "收回已解除交换的伪装失败：${player.uniqueId}", e)
            if (retry) player.scheduler.runDelayed(plugin, { reclaim(player, lost, retry = false) }, null, RECLAIM_RETRY_TICKS)
        }
    }

    /** 可能可以解除的名字（用于补全和界面提示）；对方是否也有记录要到确认前才检查。 */
    fun revocableNames(uuid: UUID): List<String> {
        val data = plugin.store[uuid] ?: return emptyList()
        val legacy = data.unlocked.mapNotNull { (DisguiseId.parse(it) as? DisguiseId.Player)?.name }
        return (data.exchanges.values.flatMap { it.names } + legacy).distinctBy { it.lowercase() }
    }

    // ---------------- 生命周期 ----------------

    /** 发给 [target] 的有效请求的发送者名字（用于补全）。 */
    fun pendingFor(target: UUID): List<String> = book.pendingFor(target)

    /** 玩家下线时清理与其相关的请求。 */
    fun onQuit(uuid: UUID) {
        book.cancelAll(uuid)
        confirmations.cancel(uuid)
    }

    /** 定期清理过期请求（由异步定时任务调用）。 */
    fun purgeExpired() {
        book.purgeExpired()
        confirmations.purgeExpired()
    }

    private companion object {
        const val RECLAIM_RETRY_TICKS = 20L
    }
}
