package moe.yui.morph.request

import moe.yui.morph.storage.Exchange
import moe.yui.morph.storage.PlayerData
import moe.yui.morph.storage.PlayerData.Companion.containsId
import moe.yui.morph.storage.PlayerData.Companion.idKey
import moe.yui.morph.storage.PlayerData.Companion.playerId
import moe.yui.morph.storage.PlayerDataStore
import java.util.UUID
import java.util.concurrent.CompletableFuture

/**
 * 解除交换的对象。[name] 是已知的最新名字，用于显示；
 * [legacyName] 只在玩家输入的就是最新名字时有值，旧记录只有名字，靠它匹配。
 */
internal data class Partner(val uuid: UUID, val name: String, val legacyName: String?)

internal sealed interface Identity {
    data class Found(val partner: Partner) : Identity
    /** 同名对应多人、名字已易主，或旧记录里的名字查不到是谁。 */
    data object Unclear : Identity
    data object NoRecord : Identity
}

/** 确认时看到的记录。提交时必须完全一致，否则说明期间有变化，要重新确认。 */
internal data class RevokePlan(val ownExchange: String?, val partnerExchange: String?, val legacy: Boolean)

/** 解除后双方各自失去的玩家伪装（小写 ID）。 */
internal data class Revoked(val own: Set<String>, val partner: Set<String>)

/** 双方是否因为这次交换获得了新伪装。 */
internal data class Exchanged(val firstNew: Boolean, val secondNew: Boolean)

/** 交换记录的建立和解除，不涉及 Bukkit。 */
internal class ExchangeLedger(private val store: PlayerDataStore) {

    /** 记录一次交换。[claim] 在 IO 线程执行，返回 false 表示请求已失效，放弃写入并返回 null。 */
    fun exchange(first: UUID, firstName: String, second: UUID, secondName: String, claim: () -> Boolean): CompletableFuture<Exchanged?> {
        val id = UUID.randomUUID().toString()
        return store.updatePair(first, second) { a, b ->
            if (!claim()) return@updatePair null
            val result = Exchanged(!a.isUnlocked(playerId(secondName)), !b.isUnlocked(playerId(firstName)))
            PlayerDataStore.PairChange(result) { x, y ->
                x.addExchange(second, id, secondName)
                y.addExchange(first, id, firstName)
            }
        }
    }

    /** 按 [expected] 解除。记录已变化时返回 null。 */
    fun revoke(
        self: UUID,
        selfName: String,
        partner: Partner,
        expected: RevokePlan,
        onWritten: () -> Unit,
    ): CompletableFuture<Revoked?> = store.updatePair(self, partner.uuid, onWritten) { a, b ->
        if (plan(a, b, self, selfName, partner) != expected) return@updatePair null
        val lost = Revoked(lostIds(a, partner.uuid, partner.name), lostIds(b, self, selfName))
        PlayerDataStore.PairChange(lost) { x, y ->
            // 先标记再删记录，其他线程不会看到「已删除但没标记」的状态
            x.revoking += lost.own
            y.revoking += lost.partner
            x.exchanges.remove(partner.uuid)
            y.exchanges.remove(self)
            if (expected.legacy) {
                x.suspend(playerId(partner.legacyName!!))
                y.suspend(playerId(selfName))
            }
            x.forgetCurrent(lost.own)
            y.forgetCurrent(lost.partner)
        }
    }

    private fun lostIds(data: PlayerData, other: UUID, otherName: String): Set<String> =
        (data.exchanges[other]?.names.orEmpty() + otherName).mapTo(HashSet()) { idKey(playerId(it)) }

    private fun PlayerData.addExchange(other: UUID, id: String, name: String) {
        exchanges.compute(other) { _, old ->
            Exchange(id, old?.names.orEmpty().filterNot { it.equals(name, ignoreCase = true) } + name)
        }
    }

    private fun PlayerData.suspend(id: String) {
        val matched = unlocked.filter { idKey(it) == idKey(id) }
        suspended.addAll(matched)
        unlocked.removeAll(matched.toSet())
    }

    companion object {
        /** 可以解除的记录；没有时返回 null。任一方有交换记录即可，旧记录必须双方互有且没有歧义。 */
        fun plan(own: PlayerData, other: PlayerData, self: UUID, selfName: String, partner: Partner): RevokePlan? {
            val legacy = partner.legacyName != null &&
                own.unlocked.containsId(playerId(partner.legacyName)) && other.unlocked.containsId(playerId(selfName)) &&
                !isAmbiguous(other, self, selfName)
            val plan = RevokePlan(own.exchanges[partner.uuid]?.id, other.exchanges[self]?.id, legacy)
            return plan.takeIf { it.ownExchange != null || it.partnerExchange != null || it.legacy }
        }

        /** 对方的旧记录里有 [selfName]，但也和用过这个名字的另一个人交换过，分不清旧记录指谁。 */
        fun isAmbiguous(other: PlayerData, self: UUID, selfName: String): Boolean =
            other.unlocked.containsId(playerId(selfName)) &&
                other.exchanges.any { (uuid, e) -> uuid != self && e.names.any { it.equals(selfName, ignoreCase = true) } }

        /**
         * 确定 [input] 指的是谁。[owner] 是服务器已知的该名字的主人，[latestName] 查询 UUID 的最新名字。
         * 交换记录里的旧名字也能用，但和名字现在的主人不一致时拒绝；
         * 没有交换记录、只靠服务器缓存找到的人，最新名字必须和输入一致（缓存可能过期）。
         */
        fun identify(own: PlayerData, self: UUID, input: String, owner: UUID?, latestName: (UUID) -> String?): Identity {
            val recorded = own.exchanges.filterValues { e -> e.names.any { it.equals(input, ignoreCase = true) } }.keys
            val candidates = recorded + setOfNotNull(owner)
            if (candidates.size > 1) return Identity.Unclear
            val uuid = candidates.singleOrNull()
                ?: return if (own.unlocked.containsId(playerId(input))) Identity.Unclear else Identity.NoRecord
            if (uuid == self) return Identity.NoRecord
            val name = latestName(uuid)
            val current = name?.takeIf { it.equals(input, ignoreCase = true) }
            if (uuid !in recorded && current == null) return Identity.Unclear
            return Identity.Found(Partner(uuid, name ?: input, current))
        }
    }
}

/** 下线伪装属于 [lost] 且没有其他授权时清掉，重进后不再恢复。返回是否有改动。 */
internal fun PlayerData.forgetCurrent(lost: Set<String>): Boolean {
    val id = current ?: return false
    if (idKey(id) !in lost || isUnlocked(id)) return false
    current = null
    return true
}

/**
 * 玩家线程收回 [lost] 之后调用：结束标记。热卸载排空可能在收回前又把旧伪装记进 current，一并清掉。
 * 返回 current 是否有改动。
 */
internal fun PlayerData.finishRevoking(lost: Set<String>): Boolean {
    val changed = forgetCurrent(lost)
    revoking.removeAll(lost)
    return changed
}
