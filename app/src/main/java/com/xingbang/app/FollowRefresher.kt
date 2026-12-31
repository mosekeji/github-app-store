package com.xingbang.app

import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 关注列表联网刷新：并发拉取各关注项目的最新快照，更新 `pushedAt` / `updatedAt` 等字段后
 * 由 [FollowStore.applyRefreshed] 按最近更新时间重排。
 *
 * - 进入关注页自动刷新，10 分钟内只自动刷新一次；右上角「刷新」可手动强制刷新。
 * - 并发 4，单请求短超时（[GithubApi.refreshRepo]）；限流或连续失败时立即停止后续请求。
 * - 刷新前查询剩余额度，预留 10 次给其他页面；额度不足时优先刷新本地时间最旧的项目。
 * - 任何失败都保留本地旧快照，不影响离线浏览与排序。
 */
object FollowRefresher {
    private const val CONCURRENCY = 4
    private const val AUTO_INTERVAL_MS = 10 * 60 * 1000L
    private const val RESERVED_QUOTA = 10

    @Volatile
    private var lastAutoAt = 0L

    /** Compose 订阅该状态显示「更新中」与刷新动画。 */
    val refreshing = mutableStateOf(false)

    data class RefreshResult(
        val updated: Int = 0,
        val attempted: Int = 0,
        val failed: Int = 0,
        val rateLimited: Boolean = false,
        val quotaSkipped: Int = 0
    ) {
        val skipped: Int get() = attempted - updated - failed
    }

    /**
     * 刷新关注快照并重排。
     * @param force true 为手动刷新（忽略自动刷新节流）；false 为进入页面时的自动刷新。
     */
    suspend fun refresh(force: Boolean): RefreshResult {
        if (refreshing.value) return RefreshResult()
        val now = System.currentTimeMillis()
        if (!force && now - lastAutoAt < AUTO_INTERVAL_MS) return RefreshResult()
        val snapshot = FollowStore.items.toList()
        if (snapshot.isEmpty()) return RefreshResult()

        refreshing.value = true
        lastAutoAt = now
        try {
            // 额度检查失败（例如接口不通）时按全部尝试处理，由连续失败熔断兜底。
            val limit = runCatching {
                withContext(Dispatchers.IO) { GithubApi.coreRateLimit() }
            }.getOrNull()
            val budget = if (limit == null) {
                snapshot.size
            } else {
                (limit.remaining - RESERVED_QUOTA).coerceAtLeast(0)
            }
            if (budget == 0) {
                return RefreshResult(rateLimited = true, quotaSkipped = snapshot.size)
            }
            // 额度有限时优先刷新本地时间最旧的记录，保证多次刷新后列表能逐步全部更新。
            val targets = if (budget >= snapshot.size) {
                snapshot
            } else {
                snapshot.sortedBy { it.updateTimeMillis() ?: Long.MIN_VALUE }.take(budget)
            }
            val quotaSkipped = snapshot.size - targets.size

            val stop = AtomicBoolean(false)
            val rateLimited = AtomicBoolean(false)
            val failed = AtomicInteger(0)
            val updated = ArrayList<Repo>(targets.size)
            val lock = Any()

            coroutineScope {
                val gate = Semaphore(CONCURRENCY)
                targets.map { repo ->
                    async(Dispatchers.IO) {
                        gate.withPermit {
                            if (stop.get()) return@withPermit
                            try {
                                val fresh = GithubApi.refreshRepo(repo.owner, repo.name)
                                synchronized(lock) { updated.add(fresh) }
                            } catch (e: ApiException) {
                                failed.incrementAndGet()
                                if (e.status == 403 || e.status == 429) {
                                    rateLimited.set(true)
                                    stop.set(true)
                                } else if (shouldTrip(lock, updated, failed)) {
                                    // 连续多个请求都失败，基本可判定网络不可用，停止剩余请求。
                                    stop.set(true)
                                }
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                failed.incrementAndGet()
                                if (shouldTrip(lock, updated, failed)) stop.set(true)
                            }
                        }
                    }
                }.awaitAll()
            }

            FollowStore.applyRefreshed(updated)
            return RefreshResult(
                updated = updated.size,
                attempted = targets.size,
                failed = failed.get(),
                rateLimited = rateLimited.get(),
                quotaSkipped = quotaSkipped
            )
        } finally {
            refreshing.value = false
        }
    }

    private fun shouldTrip(lock: Any, updated: List<Repo>, failed: AtomicInteger): Boolean =
        failed.get() >= CONCURRENCY && synchronized(lock) { updated.isEmpty() }
}
