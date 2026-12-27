package com.olbyine.music.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * 纯 Kotlin 的最佳直链查找核心：与 Android 解耦，便于在 JVM 集成测试里验证
 * 多平台并发、全平台覆盖、超时跳过、候选流式更新与测速信息。
 *
 * 排序只按真实音质（无损/码率/采样率/格式/体积），速度只作信息展示，绝不参与选链。
 */
data class LinkPlatformDecl(val key: String, val name: String, val qualitys: List<String>)

data class LinkScriptSpec(val id: String, val name: String, val declared: List<LinkPlatformDecl>)

data class LinkTrack(
    val platform: String,
    val id: String,
    val code: String = "",
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0L,
    val albumId: Long = 0L,
    val albumCode: String = "",
    val copyrightId: String = "",
)

data class PlatformSearchOutcome(
    val platform: String,
    val track: LinkTrack?,
    /** matched / no_match / timeout / error / unsupported */
    val status: String,
    val detail: String = "",
)

data class LinkResolved(
    val url: String,
    val level: String,
    val headers: List<LinkHeader> = emptyList(),
    /** 产出该解析结果的已导入音源（LxScript）id；内置平台直链为空 */
    val sourceId: String = "",
)

class BestLinkCore(
    private val scripts: List<LinkScriptSpec>,
    private val original: LinkTrack,
    private val allowedLevels: List<String>,
    private val durationMs: Long,
    private val searchablePlatforms: Set<String> = setOf("kw", "wy", "tx", "kg", "mg"),
    private val builtinResolvers: Set<String> = setOf("kw", "wy"),
    private val searchBudgetMs: Long = 8_000L,
    private val prepareBudgetMs: Long = 6_000L,
    private val resolveBudgetMs: Long = 8_000L,
    private val retryBudgetMs: Long = 5_000L,
    private val speedBudgetMs: Long = 5_000L,
    private val totalBudgetMs: Long = 70_000L,
    private val searchParallel: Int = 5,
    private val resolveParallel: Int = 6,
    private val probeParallel: Int = 6,
    private val speedTop: Int = 6,
    private val emit: (String) -> Unit = {},
    private val trace: (String) -> Unit = {},
    private val onCandidate: (List<LxCandidate>) -> Unit = {},
    private val isCancelled: () -> Boolean = { false },
    private val prepareScript: suspend (String) -> List<LinkPlatformDecl>? = { null },
    private val searchPlatform: suspend (String, String) -> PlatformSearchOutcome,
    private val resolveScript: suspend (String, String, String, LinkTrack) -> LinkResolved?,
    private val resolveBuiltin: suspend (String, String, LinkTrack) -> LinkResolved? = { _, _, _ -> null },
    private val builtinLevels: (String) -> List<String> = { emptyList() },
    private val verify: suspend (String, String, String, String, List<LinkHeader>) -> LxCandidate?,
    private val speedTest: suspend (LxCandidate) -> Long = { 0L },
) {
    private data class PreparedScript(val spec: LinkScriptSpec, val decls: List<LinkPlatformDecl>)

    private data class ResolvedOffer(
        val resolved: LinkResolved,
        val platform: String,
        val level: String,
        val origin: String,
    )

    private data class ResolveTask(
        val scriptId: String?,
        val platform: String,
        val level: String,
        val track: LinkTrack,
        val origin: String,
    )

    suspend fun search(): LxBestPick? {
        // 首条进度必须立即 emit，不能让平台规划/对象初始化挡住界面反馈（T15）
        runCatching { emit("准备：开始查找最高音质直链…") }
        val t0 = System.nanoTime()
        val verified = CopyOnWriteArrayList<LxCandidate>()
        val offers = Channel<ResolvedOffer>(Channel.UNLIMITED)
        val offeredUrls = ConcurrentHashMap.newKeySet<String>()
        val coverage = ConcurrentHashMap<String, PlatformCoverage>()
        val tracks = ConcurrentHashMap<String, LinkTrack>()
        val platforms = Collections.synchronizedSet(LinkedHashSet<String>())
        val platformDone = AtomicInteger(0)
        val velocity = AtomicInteger(0)

        fun elapsed(): Long = (System.nanoTime() - t0) / 1_000_000L
        fun tr(phase: String, detail: String = "") {
            trace("+${elapsed()}ms | $phase" + if (detail.isBlank()) "" else " | $detail")
        }
        fun active() {
            if (isCancelled()) throw CancellationException("已取消查找")
        }
        fun emitProgress(text: String) {
            runCatching { emit(text) }
        }
        fun label(key: String) = BestLinkFormat.platformLabel(key)
        fun offerSnapshot(): List<LxCandidate> = BestLinkFormat.sortLx(verified.toList(), durationMs)

        val keyword = "${original.title} ${original.artist}".trim()

        /**** 准备阶段：平台清单立即成形，平台搜索与脚本初始化并行 ****/
        fun planPlatforms(decls: Collection<LinkPlatformDecl>): List<String> {
            val set = LinkedHashSet<String>()
            decls.forEach { set += it.key.trim().lowercase() }
            set += original.platform
            set += builtinResolvers
            return set.filter { it.isNotBlank() }
        }

        val initialPlatforms = planPlatforms(scripts.flatMap { it.declared })
        platforms.addAll(initialPlatforms)
        initialPlatforms.forEach { key ->
            if (key != original.platform && key !in searchablePlatforms) {
                coverage[key] = PlatformCoverage(key, label(key), "unsupported", "缺少该平台搜索接口")
            }
        }
        tr("search_enter", "scripts=${scripts.size} platforms=${initialPlatforms.joinToString(",")}")
        emitProgress("准备：已读取 ${scripts.size} 个音源，开始并行搜索 ${initialPlatforms.size} 个平台…")

        var result: LxBestPick? = null
        val completed = withTimeoutOrNull(totalBudgetMs) {
            coroutineScope {
                val searchSem = Semaphore(searchParallel.coerceAtLeast(1))
                val probeJobs = List(probeParallel.coerceAtLeast(1)) {
                    launch(Dispatchers.IO) {
                        for (offer in offers) {
                            active()
                            val candidate = try {
                                withTimeoutOrNull(resolveBudgetMs * 2) {
                                    verify(offer.resolved.url, offer.platform, offer.level, offer.origin, offer.resolved.headers)
                                }
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Throwable) {
                                null
                            }
                            if (candidate == null) continue
                            if (BestLinkFormat.isFakeLossless(candidate.level, candidate.audioType, candidate.sizeBytes, durationMs)) continue
                            val normalized = candidate.copy(
                                platform = offer.platform.ifBlank { candidate.platform },
                                scriptId = offer.resolved.sourceId,
                            )
                            val first = verified.isEmpty()
                            verified += normalized
                            if (first) tr("first_candidate", "platform=${offer.platform} level=${offer.level} elapsed=${elapsed()}ms")
                            val done = platformDone.get()
                            val total = platforms.size
                            emitProgress(
                                "已查 $done/$total 个平台 · 候选 ${verified.size} 条 · 当前最佳：" +
                                    "${label(normalized.platform)} ${KuwoClient.qualityShortLabel(normalized.level)}" +
                                    if (normalized.sizeBytes > 0) " ${BestLinkFormat.formatBytes(normalized.sizeBytes)}" else "",
                            )
                            runCatching { onCandidate(offerSnapshot()) }
                        }
                    }
                }

                fun launchSearch(key: String) = launch(Dispatchers.IO) {
                    active()
                    val started = System.nanoTime()
                    val outcome: PlatformSearchOutcome = try {
                        if (key == original.platform) {
                            PlatformSearchOutcome(key, original, "matched", "来源平台曲目")
                        } else if (key !in searchablePlatforms) {
                            PlatformSearchOutcome(key, null, "unsupported", "缺少该平台搜索接口")
                        } else {
                            searchSem.withPermit {
                                withTimeoutOrNull(searchBudgetMs) { searchPlatform(key, keyword) }
                                    ?: PlatformSearchOutcome(key, null, "timeout", if (searchBudgetMs < 1000L) "超过 ${searchBudgetMs}ms" else "超过 ${searchBudgetMs / 1000} 秒")
                            }
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Throwable) {
                        PlatformSearchOutcome(key, null, "error", error.message?.takeIf(String::isNotBlank) ?: "请求失败")
                    }
                    val ms = (System.nanoTime() - started) / 1_000_000L
                    synchronized(platforms) {
                        if (outcome.track != null) tracks[key] = outcome.track
                        coverage[key] = PlatformCoverage(key, label(key), outcome.status, outcome.detail)
                    }
                    val done = platformDone.incrementAndGet()
                    tr("platform_done", "platform=$key status=${outcome.status} matched=${outcome.track != null} elapsed=${ms}ms")
                    val state = when (outcome.status) {
                        "matched" -> "已匹配同一首"
                        "no_match" -> "未找到同一首，已跳过"
                        "timeout" -> "搜索超时，已跳过"
                        "unsupported" -> "无搜索接口，已跳过"
                        else -> "搜索失败，已跳过"
                    }
                    emitProgress("已查 $done/${platforms.size} 个平台 · 当前${label(key)}：$state · 已找到 ${verified.size} 条候选")
                }

                val prepDone = AtomicInteger(0)
                val prepJob = async(Dispatchers.IO) {
                    coroutineScope {
                        scripts.map { script ->
                            async(Dispatchers.IO) {
                                active()
                                val started = System.nanoTime()
                                val decls = try {
                                    withTimeoutOrNull(prepareBudgetMs) { prepareScript(script.id) }.orEmpty()
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (_: Throwable) {
                                    emptyList()
                                }
                                val done = prepDone.incrementAndGet()
                                tr("script_prepare", "script=${script.id} ok=${decls.isNotEmpty()} elapsed=${(System.nanoTime() - started) / 1_000_000L}ms")
                                emitProgress(
                                    "已初始化音源 $done/${scripts.size}「${script.name}」：" +
                                        if (decls.isEmpty()) "不可用，已跳过" else decls.joinToString("、") { label(it.key) },
                                )
                                PreparedScript(script, decls)
                            }
                        }.awaitAll()
                    }
                }

                val searchJobs = initialPlatforms.map { launchSearch(it) }
                val prepared = withTimeoutOrNull(totalBudgetMs - 5_000L) { prepJob.await() }.orEmpty()
                val extraKeys = planPlatforms(prepared.flatMap { it.decls }).filter { it !in platforms }
                platforms.addAll(extraKeys)
                extraKeys.forEach { key ->
                    if (key != original.platform && key !in searchablePlatforms) {
                        coverage[key] = PlatformCoverage(key, label(key), "unsupported", "缺少该平台搜索接口")
                    }
                }
                if (extraKeys.isNotEmpty()) {
                    tr("platforms_plan_extended", "added=${extraKeys.joinToString(",")} total=${platforms.size}")
                }
                val extraJobs = extraKeys.map { launchSearch(it) }
                (searchJobs + extraJobs).joinAll()
                tr("platforms_all_done", "platforms=${platforms.size} matchedTracks=${tracks.size}")
                emitProgress("平台搜索完成：已查 ${platformDone.get()}/${platforms.size} 个平台，${tracks.size} 个平台有曲目，正在并行解析直链并验活…")

                /**** 逐档解析：内置与脚本源并发；脚本源按共享 WebView 顺序分组，组内并行 ****/
                val resolveSem = Semaphore(resolveParallel.coerceAtLeast(1))
                val resolvedDone = AtomicInteger(0)
                val totalTasks = AtomicInteger(0)
                val allOffers = ConcurrentHashMap.newKeySet<String>()

                suspend fun resolveTask(task: ResolveTask, budgetMs: Long, retry: Boolean = false) {
                    active()
                    val started = System.nanoTime()
                    val resolved = try {
                        withTimeoutOrNull(budgetMs) {
                            if (task.scriptId == null) resolveBuiltin(task.platform, task.level, task.track)
                            else resolveScript(task.scriptId, task.platform, task.level, task.track)
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Throwable) {
                        null
                    }
                    val ms = (System.nanoTime() - started) / 1_000_000L
                    if (resolved != null && resolved.url.startsWith("http") && allOffers.add(resolved.url)) {
                        val level = resolved.level.ifBlank { task.level }
                        offers.send(ResolvedOffer(resolved.copy(level = level), task.platform, level, task.origin))
                        emitProgress(
                            "已解析候选 ${allOffers.size} 条 · 已查 ${platformDone.get()}/${platforms.size} 个平台 · " +
                                "${label(task.platform)} ${KuwoClient.qualityShortLabel(level)}" + if (retry) "（高档补测成功）" else "",
                        )
                    }
                    resolvedDone.incrementAndGet()
                    tr("resolve_done", "script=${task.scriptId ?: "builtin"} platform=${task.platform} level=${task.level} ok=${resolved != null} elapsed=${ms}ms")
                }

                suspend fun runTasks(tasks: List<ResolveTask>, budgetMs: Long): List<ResolveTask> {
                    val retries = Collections.synchronizedList(ArrayList<ResolveTask>())
                    coroutineScope {
                        tasks.forEach { task ->
                            launch(Dispatchers.IO) {
                                resolveSem.withPermit {
                                    val before = allOffers.size
                                    resolveTask(task, budgetMs)
                                    if (allOffers.size == before && task.level in HIGH_LEVELS) retries += task
                                }
                            }
                        }
                    }
                    return retries.toList()
                }

                val retryQueue = Collections.synchronizedList(ArrayList<ResolveTask>())
                val builtinTasks = tracks.values.filter { it.platform in builtinResolvers }.flatMap { track ->
                    builtinLevels(track.platform).map { level ->
                        ResolveTask(null, track.platform, level, track, label(track.platform))
                    }
                }
                totalTasks.addAndGet(builtinTasks.size)
                val builtinJob = async(Dispatchers.IO) {
                    val retries = runTasks(builtinTasks, resolveBudgetMs)
                    retries.take(4).forEach { retryQueue += it.copy(origin = it.origin + "·补测") }
                }
                builtinJob.await()

                // 音源×平台并发：各家音源独立并发解析，单个音源慢/失败不拖累其他音源
                coroutineScope {
                    prepared.map { ps ->
                        async(Dispatchers.IO) {
                            if (ps.decls.isEmpty()) return@async
                            val tasks = ArrayList<ResolveTask>()
                            ps.decls.forEach { decl ->
                                val track = tracks[decl.key] ?: return@forEach
                                val declared = decl.qualitys.map { BestLinkFormat.normalizeLevel(it) }.distinct()
                                val levels = allowedLevels.filter { level ->
                                    level in declared || KuwoClient.normalizeQuality(level) in declared
                                }.map { BestLinkFormat.normalizeLevel(it) }.distinct()
                                levels.forEach { level ->
                                    tasks += ResolveTask(
                                        ps.spec.id,
                                        decl.key,
                                        level,
                                        track,
                                        decl.name.ifBlank { ps.spec.name } + "·" + label(decl.key),
                                    )
                                }
                            }
                            if (tasks.isEmpty()) return@async
                            totalTasks.addAndGet(tasks.size)
                            tr("script_resolve_start", "script=${ps.spec.id} tasks=${tasks.size}")
                            val retries = runTasks(tasks, resolveBudgetMs)
                            retries.take(4).forEach { retryQueue += it.copy(origin = it.origin + "·补测") }
                        }
                    }.awaitAll()
                }
                val retryList = retryQueue.distinctBy { "${it.scriptId}|${it.platform}|${it.level}|${it.track.id}" }.take(4)
                if (retryList.isNotEmpty()) {
                    tr("retry_start", "tasks=${retryList.size}")
                    emitProgress("正在补测高档位（最多 ${retryList.size} 条），已找到 ${verified.size} 条候选…")
                    runTasks(retryList, retryBudgetMs)
                }
                tr("resolve_all_done", "tasks=${totalTasks.get()} offers=${allOffers.size}")
                offers.close()
                probeJobs.joinAll()
                tr("verify_all_done", "verified=${verified.size}")

                if (verified.isEmpty()) {
                    result = null
                    return@coroutineScope
                }

                /**** 测速只作信息展示：对音质最靠前候选小段 Range 测速，不改变排序 ****/
                val forSpeed = BestLinkFormat.sortLx(verified.toList(), durationMs).take(speedTop)
                val speeds = ConcurrentHashMap<String, Long>()
                val speedDone = AtomicInteger(0)
                val speedSem = Semaphore(4)
                tr("speed_start", "candidates=${forSpeed.size} verified=${verified.size}")
                emitProgress("音质排序完成，正在对前 ${forSpeed.size} 条候选做小段 Range 测速（不影响音质排序）…")
                coroutineScope {
                    forSpeed.forEach { candidate ->
                        launch(Dispatchers.IO) {
                            speedSem.withPermit {
                                active()
                                val started = System.nanoTime()
                                val bps = try {
                                    withTimeoutOrNull(speedBudgetMs) { speedTest(candidate) } ?: 0L
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (_: Throwable) {
                                    0L
                                }
                                if (bps > 0L) speeds[candidate.url] = bps
                                val k = speedDone.incrementAndGet()
                                emitProgress(
                                    "测速 $k/${forSpeed.size}：${label(candidate.platform)} ${KuwoClient.qualityShortLabel(candidate.level)} " +
                                        BestLinkFormat.formatSpeed(bps).ifBlank { "未测到" } + "（音质排序不变）",
                                )
                                tr("speed_done", "platform=${candidate.platform} level=${candidate.level} speed=${bps}Bps elapsed=${(System.nanoTime() - started) / 1_000_000L}ms")
                            }
                        }
                    }
                }

                val finalList = BestLinkFormat.sortLx(verified.toList(), durationMs).map { c ->
                    val bps = speeds[c.url] ?: c.speedBytesPerSec
                    c.copy(
                        speedBytesPerSec = bps,
                        connectionsHint = if (c.rangeSupported == true) 8 else 1,
                    )
                }
                val counts = finalList.groupingBy { it.platform }.eachCount()
                val finalCoverage = platforms.map { key ->
                    val base = coverage[key] ?: PlatformCoverage(key, label(key), if (tracks.containsKey(key)) "matched" else "no_match")
                    base.copy(candidateCount = counts[key] ?: 0)
                }
                val checkedPlatforms = finalCoverage.count { it.status != "unsupported" }
                val matchedPlatforms = finalCoverage.count { it.candidateCount > 0 }
                tr("all_done", "best=${finalList.first().platform}/${finalList.first().level} checkedPlatforms=$checkedPlatforms matchedPlatforms=$matchedPlatforms elapsed=${elapsed()}ms")
                result = LxBestPick(
                    candidate = finalList.first(),
                    probed = finalList.size,
                    all = finalList,
                    coverage = finalCoverage,
                    checkedPlatforms = checkedPlatforms,
                    matchedPlatforms = matchedPlatforms,
                )
            }
            result
        }
        if (completed != null) return completed

        // 总预算耗尽：保留已验活候选，按纯音质返回，绝不降档
        if (verified.isEmpty()) {
            tr("all_done_timeout_empty", "elapsed=${elapsed()}ms")
            return null
        }
        val fallback = BestLinkFormat.sortLx(verified.toList(), durationMs)
        tr("all_done_timeout_partial", "candidates=${fallback.size} elapsed=${elapsed()}ms")
        val cov = platforms.map { key ->
            val base = coverage[key] ?: PlatformCoverage(key, label(key), "timeout", "总预算耗尽")
            base.copy(candidateCount = fallback.count { it.platform == key })
        }
        return LxBestPick(
            candidate = fallback.first(),
            probed = fallback.size,
            all = fallback,
            coverage = cov,
            checkedPlatforms = cov.count { it.status != "unsupported" },
            matchedPlatforms = cov.count { it.candidateCount > 0 },
        )
    }

    companion object {
        private val HIGH_LEVELS = setOf("master", "atmos_plus", "atmos", "hires", "flac24bit", "flac")
    }
}