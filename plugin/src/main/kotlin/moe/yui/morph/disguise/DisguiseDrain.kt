package moe.yui.morph.disguise

import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.logging.Level
import java.util.logging.Logger

/** 排空期间禁止发布新会话（包括迟到的皮肤回调）。锁只保护入口，不跨线程等待或包住实体操作。 */
internal class DisguiseDrain<P : Any>(
    private val logger: Logger,
    private val activeIds: () -> List<UUID>,
    private val findPlayer: (UUID) -> P?,
    private val schedule: (P, Runnable, Runnable) -> Boolean,
    private val owned: (P) -> Boolean,
    private val remember: (UUID) -> Unit,
    private val restore: (P) -> Boolean,
    private val timeoutMs: Long = 2_000, // 早于 YuiReloader 默认的 2500 ms
) {
    @Volatile private var attempt: CompletableFuture<Boolean>? = null
    @Volatile private var stopping = false

    val accepting: Boolean get() = !stopping && attempt == null

    @Synchronized
    fun publish(insert: () -> Unit): Boolean {
        if (!accepting) return false
        insert()
        return true
    }

    fun prepare(): CompletableFuture<Boolean> {
        val result = synchronized(this) {
            if (stopping) return CompletableFuture.completedFuture(false)
            attempt?.let { return it }
            CompletableFuture<Boolean>().also { attempt = it }
        }
        val tasks = activeIds().associateWith { scheduleRestore(it, result) }
        CompletableFuture.allOf(*tasks.values.toTypedArray()).orTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .whenComplete { _, error ->
                val remaining = activeIds()
                val success = !stopping && error == null && remaining.isEmpty()
                if (!success) {
                    attempt = null
                    val pending = tasks.filterValues { !it.isDone || it.isCompletedExceptionally }.keys + remaining
                    val reason = if (error is TimeoutException) "超时（${timeoutMs}ms）" else "失败"
                    logger.log(Level.WARNING, "热卸载排空$reason，拒绝卸载；未确认玩家=$pending", error)
                }
                result.complete(success)
            }
        return result
    }

    private fun scheduleRestore(id: UUID, result: CompletableFuture<Boolean>): CompletableFuture<Void> {
        // 先挂同步回调，再调度；由实体线程完成，不能在提交后才挂回调或使用 thenAcceptAsync。
        val scheduled = CompletableFuture<P>()
        val task = scheduled.thenAccept { player ->
            if (stopping || attempt !== result) return@thenAccept // 超时后迟到的旧任务
            check(owned(player)) { "不在玩家所属区域：$id" }
            remember(id)
            check(restore(player)) { "恢复伪装失败：$id" }
        }
        try {
            val player = checkNotNull(findPlayer(id)) { "找不到玩家：$id" }
            val retired = Runnable { scheduled.completeExceptionally(IllegalStateException("实体已退役：$id")) }
            check(schedule(player, { scheduled.complete(player) }, retired)) { "实体调度被拒绝：$id" }
        } catch (e: Exception) {
            scheduled.completeExceptionally(e)
        }
        return task
    }

    /** 停服时不能再调度任务；仍保存跨区玩家的伪装 ID，但不碰实体。 */
    fun stop() {
        synchronized(this) { stopping = true }
        var skipped = 0
        var failed = 0
        for (id in activeIds()) {
            try {
                remember(id)
                val player = findPlayer(id)
                if (player == null || !owned(player)) {
                    skipped++
                    continue
                }
                check(restore(player)) { "恢复伪装失败：$id" }
            } catch (e: Exception) {
                failed++
                logger.log(Level.WARNING, "停用时恢复玩家 $id 失败", e)
            }
        }
        if (skipped + failed > 0) logger.warning("停用恢复汇总：跨区或离线跳过 $skipped，失败 $failed")
    }
}
