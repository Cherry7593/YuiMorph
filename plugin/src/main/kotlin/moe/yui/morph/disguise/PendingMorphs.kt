package moe.yui.morph.disguise

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** 等待皮肤的玩家伪装：只保留每个玩家最新一次请求，过期或被取消的结果直接丢弃。 */
internal class PendingMorphs {
    data class Pending(val token: Long, val id: DisguiseId.Player)

    private val seq = AtomicLong()
    private val pending = ConcurrentHashMap<UUID, Pending>()

    fun start(player: UUID, id: DisguiseId.Player): Pending =
        Pending(seq.incrementAndGet(), id).also { pending[player] = it }

    /** 结果到达。返回 false 表示这次请求已经失效。 */
    fun finish(player: UUID, request: Pending): Boolean = pending.remove(player, request)

    fun cancel(player: UUID): Boolean = pending.remove(player) != null

    fun cancelIf(player: UUID, match: (DisguiseId.Player) -> Boolean) {
        pending[player]?.takeIf { match(it.id) }?.let { pending.remove(player, it) }
    }
}
