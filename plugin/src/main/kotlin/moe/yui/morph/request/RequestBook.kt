package moe.yui.morph.request

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 内存里的交换请求。任意线程可用。
 *
 * 接受后到写入完成前，请求放在 [accepting] 里；期间双方解除交换或有人下线，[complete] 会失败，
 * 迟到的写入不会让交换复活。
 */
internal class RequestBook(private val now: () -> Long = System::currentTimeMillis) {
    data class Key(val from: UUID, val to: UUID)
    class Request(val fromName: String, val expiresAt: Long)

    private val open = ConcurrentHashMap<Key, Request>()
    private val accepting = ConcurrentHashMap<Key, Request>()

    /** 已有未过期的请求时返回 false。 */
    fun open(from: UUID, fromName: String, to: UUID, timeoutMs: Long): Boolean {
        val key = Key(from, to)
        if (open[key]?.let { it.expiresAt > now() } == true) return false
        open[key] = Request(fromName, now() + timeoutMs)
        return true
    }

    /** 取出并删除请求；不存在或已过期返回 null。 */
    fun take(to: UUID, fromName: String): Pair<Key, Request>? {
        val (key, request) = find(to, fromName) ?: return null
        return if (open.remove(key, request) && request.expiresAt > now()) key to request else null
    }

    /** 开始接受请求，写入时必须再用 [complete] 确认仍然有效。 */
    fun accept(to: UUID, fromName: String): Pair<Key, Request>? {
        val (key, request) = find(to, fromName) ?: return null
        // 先登记再移除，保证 cancel 任何时刻都能看到它
        accepting[key] = request
        if (open.remove(key, request) && request.expiresAt > now()) return key to request
        accepting.remove(key, request)
        return null
    }

    fun complete(key: Key, request: Request): Boolean = accepting.remove(key, request)

    private fun find(to: UUID, fromName: String): Pair<Key, Request>? =
        open.entries.firstOrNull { (k, r) -> k.to == to && r.fromName.equals(fromName, true) }?.toPair()

    fun pendingFor(to: UUID): List<String> {
        val t = now()
        return open.entries.filter { (k, r) -> k.to == to && r.expiresAt > t }.map { it.value.fromName }
    }

    /** 取消两人之间双向的请求。 */
    fun cancelBetween(a: UUID, b: UUID) = cancel { it == Key(a, b) || it == Key(b, a) }

    fun cancelAll(uuid: UUID) = cancel { it.from == uuid || it.to == uuid }

    private fun cancel(match: (Key) -> Boolean) {
        open.keys.removeIf(match)
        accepting.keys.removeIf(match)
    }

    fun purgeExpired() {
        val t = now()
        open.values.removeIf { it.expiresAt <= t }
    }
}

/** 等待确认的解除操作：每人最多一个，只能用一次，超时失效。 */
internal class RevokeConfirmations(private val now: () -> Long = System::currentTimeMillis) {
    class Entry(val selfName: String, val input: String, val partner: Partner, val plan: RevokePlan, val expiresAt: Long) {
        val token: String = UUID.randomUUID().toString()
    }

    private val entries = ConcurrentHashMap<UUID, Entry>()

    /** [input] 是玩家输入的名字，确认时用它重新核对身份。 */
    fun open(self: UUID, selfName: String, input: String, partner: Partner, plan: RevokePlan): Entry =
        Entry(selfName, input, partner, plan, now() + TIMEOUT_MS).also { entries[self] = it }

    fun take(self: UUID, token: String): Entry? {
        val entry = entries[self]?.takeIf { it.token == token } ?: return null
        return entry.takeIf { entries.remove(self, it) && it.expiresAt > now() }
    }

    fun cancel(self: UUID) {
        entries.remove(self)
    }

    fun purgeExpired() {
        val t = now()
        entries.values.removeIf { it.expiresAt <= t }
    }

    companion object {
        const val TIMEOUT_MS = 60_000L
    }
}
