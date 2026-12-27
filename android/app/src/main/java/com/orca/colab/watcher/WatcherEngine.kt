package com.orca.colab.watcher

import com.orca.colab.data.LogEntry
import com.orca.colab.data.NtfyResult
import com.orca.colab.data.Phase
import com.orca.colab.data.RuntimeInfo
import com.orca.colab.data.TargetSpec
import com.orca.colab.data.WatcherConfig
import com.orca.colab.data.WatcherState
import com.orca.colab.data.matchesTargetSpec
import com.orca.colab.data.resolveEligibleTargets
import com.orca.colab.network.ColabException
import com.orca.colab.network.ColabFailure
import com.orca.colab.network.ColabGateway
import com.orca.colab.network.OperationResult
import com.orca.colab.notify.Notifier
import com.orca.colab.util.Sanitize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.time.Instant

interface WatcherListener {
    suspend fun onState(state: WatcherState)
    suspend fun onAcquired(state: WatcherState, runtime: RuntimeInfo)
}

class WatcherEngine(
    private val api: ColabGateway,
    private val notifier: Notifier,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val opPollMs: Long = 2500L,
    private val maxConsecutiveTransientErrors: Int = 12,
) {
    suspend fun run(
        config: WatcherConfig,
        prior: WatcherState,
        ackUnconfirmed: Boolean,
        listener: WatcherListener,
    ): WatcherState {
        val cfg = config.normalized()
        val targets = cfg.targets
        if ((prior.phase == Phase.UNCONFIRMED || prior.requestPending) && !ackUnconfirmed) {
            val msg = "上次运行结束于 phase=unconfirmed。请先核对 Colab 活跃实例，再确认解锁后重新开始。"
            return prior.copy(statusText = msg, updatedAt = clock())
        }

        val now0 = clock()
        var state = WatcherState(
            running = true,
            phase = Phase.STARTING,
            nextRequestAt = prior.nextRequestAt,
            roundMaxAttempts = targets.sumOf { it.attempts },
            intervalSec = cfg.intervalSec,
            roundPauseSec = cfg.roundPauseSec,
            maxRounds = cfg.maxRounds,
            maxDurationSec = cfg.maxDurationSec,
            policy = cfg.policyText(),
            targets = targets,
            startedAt = now0,
            updatedAt = now0,
            statusText = "正在启动 Colab GPU 守候…",
            ntfyNotifiedRuntime = prior.ntfyNotifiedRuntime,
        )
        var deadlineHit = false
        val deadlineAt = if (cfg.maxDurationSec > 0) now0 + cfg.maxDurationSec * 1000L else 0L

        suspend fun persist() {
            state = state.copy(updatedAt = clock())
            listener.onState(state)
        }

        suspend fun addLog(message: String, level: String = "info") {
            val clean = Sanitize.message(message)
            state = state.copy(
                logs = (listOf(LogEntry(clock(), level, clean)) + state.logs).take(80)
            )
            persist()
        }

        suspend fun finish(phase: Phase, statusText: String, lastError: String = ""): WatcherState {
            state = state.copy(
                running = false,
                requestPending = phase == Phase.UNCONFIRMED,
                phase = phase,
                finishedAt = clock(),
                statusText = statusText,
                lastError = if (lastError.isNotBlank()) lastError else state.lastError,
            )
            if (state.logs.firstOrNull()?.message != statusText) {
                addLog(statusText, if (phase == Phase.ERROR || phase == Phase.UNCONFIRMED) "error" else "info")
            } else {
                persist()
            }
            return state
        }

        suspend fun safeNotify(
            event: String,
            title: String,
            message: String,
            priority: Int,
            tags: List<String>,
        ): NtfyResult {
            return try {
                notifier.send(cfg, event, title, message, priority, tags)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                NtfyResult(ok = false, error = Sanitize.message(e.message, "ntfy 发送失败"))
            }
        }

        suspend fun notifyStopError(title: String, message: String) {
            val res = safeNotify("watcher_stopped_error", title, message, 4, listOf("rotating_light"))
            state = state.copy(ntfyLastResult = res)
            persist()
        }

        suspend fun notifyRoundFailed(title: String, message: String) {
            val res = safeNotify("round_failed", title, message, 3, listOf("arrows_counterclockwise"))
            state = state.copy(ntfyLastResult = res)
            persist()
        }

        suspend fun notifyAcquired(rt: RuntimeInfo, sourceLabel: String) {
            val alreadyNotified = state.ntfyNotifiedRuntime == rt.name
            val accel = rt.accelerator.ifBlank { state.activeTarget?.accelerator ?: "GPU" }
            val shape = rt.shape.ifBlank { state.activeTarget?.shape ?: "" }
            val lines = buildList {
                add("状态：$sourceLabel")
                add("规格：$accel (${shape.removePrefix("SHAPE_")})")
                add("实例：${rt.name}")
                if (rt.host.isNotBlank()) add("主机：${rt.host}")
                add("进度：第 ${state.round} 轮，共 ${state.totalAttempts} 次尝试")
                add("时间：${Instant.ofEpochMilli(clock())}")
                add("提醒：已分配实例会持续消耗 CU，请在 Colab 或应用中释放。")
            }
            val res = if (alreadyNotified) {
                NtfyResult(ok = true, skipped = true, reason = "已发送过 gpu_acquired 通知")
            } else {
                safeNotify(
                    "gpu_acquired",
                    "Colab GPU 已分配：$accel (${shape.removePrefix("SHAPE_")})",
                    lines.joinToString("\n"),
                    5,
                    listOf("tada", "zap"),
                )
            }
            if (res.ok && !alreadyNotified) state = state.copy(ntfyNotifiedRuntime = rt.name)
            state = state.copy(ntfyLastResult = res)
            if (!alreadyNotified) {
                addLog(
                    if (res.ok) "ntfy gpu_acquired 已发送（HTTP ${res.status}）"
                    else "ntfy gpu_acquired 跳过/失败：${res.reason.ifBlank { res.error }}",
                    if (res.ok) "info" else "warn",
                )
            }
            val refreshed = try {
                api.listRuntimes()
            } catch (_: Exception) {
                emptyList()
            }
            state = state.copy(
                acquiredRuntime = rt,
                existingRuntimes = (refreshed.ifEmpty { listOf(rt) }).let { list ->
                    if (list.any { it.name == rt.name }) list else list + rt
                },
            )
            persist()
            listener.onAcquired(state, rt)
        }

        suspend fun sleepSafe(ms: Long, deadline: Long): Boolean {
            var remaining = ms
            while (remaining > 0) {
                if (!currentCoroutineContext().isActive) return false
                if (deadline > 0 && clock() >= deadline) {
                    deadlineHit = true
                    return false
                }
                var step = minOf(remaining, 1000L)
                if (deadline > 0) step = minOf(step, (deadline - clock()).coerceAtLeast(1L))
                try {
                    sleep(step)
                } catch (_: CancellationException) {
                    return false
                }
                remaining -= step
            }
            return true
        }

        suspend fun pollOperation(
            opName: String,
            timeoutMs: Long,
            deadline: Long,
        ): OperationResult? {
            val clean = opName.trim().removePrefix("/")
            if (!Regex("^operations/[A-Za-z0-9._~%-]+$").matches(clean)) {
                throw IllegalStateException("缺少或无效的 Colab operation 名称")
            }
            val started = clock()
            val until = started + timeoutMs
            var pollErrors = 0
            while (clock() < until) {
                if (!currentCoroutineContext().isActive) return null
                try {
                    val op = api.getOperation(clean)
                    pollErrors = 0
                    if (op.done) return op
                } catch (e: CancellationException) {
                    return null
                } catch (e: Exception) {
                    if (!currentCoroutineContext().isActive) return null
                    pollErrors++
                    val failure = (e as? ColabException)?.failure
                    if (failure?.fatal == true ||
                        (failure != null && failure.status in 400..499 && !failure.rateLimit) ||
                        pollErrors >= 3
                    ) {
                        throw e
                    }
                    addLog("轮询操作瞬时错误（$pollErrors/3）：${Sanitize.message(e.message, "未知错误")}", "warn")
                }
                val elapsed = clock() - started
                val step = if (elapsed >= 30_000L) maxOf(opPollMs, 5000L) else opPollMs
                if (!sleepSafe(step, deadline)) return null
            }
            throw IllegalStateException("等待 Colab 分配操作超时（${timeoutMs / 1000}s）")
        }

        suspend fun markUnconfirmed(warnMsg: String, errorMsg: String): WatcherState = withContext(NonCancellable) {
            state = state.copy(phase = Phase.UNCONFIRMED, requestPending = true)
            persist()
            notifyStopError("Colab 守候停止：申请结果不明", "$warnMsg\n错误：$errorMsg")
            finish(Phase.UNCONFIRMED, warnMsg, errorMsg)
        }

        try {
            persist()
            addLog(
                "守候启动（${cfg.policyText()}；间隔=${cfg.intervalSec}s，轮间暂停=${cfg.roundPauseSec}s，" +
                    "最大轮数=${if (cfg.maxRounds > 0) cfg.maxRounds else "无限"}）"
            )

            try {
                api.checkAuth()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = Sanitize.message(e.message, "OAuth 凭据不可用")
                notifyStopError("Colab 守候停止：OAuth 错误", msg)
                return finish(Phase.ERROR, msg, msg)
            }

            var consecutiveTransientErrors = 0
            rounds@ while (currentCoroutineContext().isActive) {
                if (deadlineAt > 0 && clock() >= deadlineAt) break
                if (cfg.maxRounds > 0 && state.round >= cfg.maxRounds) {
                    return finish(Phase.EXHAUSTED, "达到配置的最大轮数（${cfg.maxRounds}），未获得 GPU。")
                }
                if (state.nextRequestAt > clock()) {
                    if (!sleepSafe(state.nextRequestAt - clock(), deadlineAt)) break
                }

                // 1. Always inspect active runtimes before attempting allocation.
                val activeRuntimes = try {
                    api.listRuntimes()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val msg = Sanitize.message(e.message, "读取活跃实例失败")
                    val failure = (e as? ColabException)?.failure
                    if (failure?.fatal == true) {
                        notifyStopError("Colab 守候停止：账号/授权错误", msg)
                        return finish(Phase.ERROR, "因账号或授权限制停止。", msg)
                    }
                    consecutiveTransientErrors++
                    addLog("检查活跃实例失败（$consecutiveTransientErrors/$maxConsecutiveTransientErrors）：$msg", "warn")
                    if (consecutiveTransientErrors >= maxConsecutiveTransientErrors) {
                        notifyStopError("Colab 守候停止：连续 API 失败", msg)
                        return finish(Phase.ERROR, "连续检查活跃实例失败次数过多。", msg)
                    }
                    state = state.copy(
                        nextRequestAt = clock() + maxOf(cfg.intervalSec * 1000L, failure?.retryAfterMs ?: 0L)
                    )
                    persist()
                    continue
                }

                val matchingExisting = activeRuntimes.firstOrNull { matchesTargetSpec(it, targets) }
                if (matchingExisting != null) {
                    state = state.copy(
                        acquiredRuntime = matchingExisting,
                        statusText = "检测到已有目标实例（${matchingExisting.accelerator}/${matchingExisting.shape}），停止以避免重复申请。",
                    )
                    addLog(state.statusText, "info")
                    notifyAcquired(matchingExisting, "检测到已有目标 GPU（未重复申请）")
                    return finish(Phase.ACQUIRED, state.statusText)
                }

                state = state.copy(ntfyNotifiedRuntime = "")
                if (activeRuntimes.isNotEmpty() && !cfg.allowMultipleRuntimes) {
                    state = state.copy(
                        existingRuntimes = activeRuntimes,
                        statusText = "发现 ${activeRuntimes.size} 个活跃实例；为避免重复申请已停止。",
                    )
                    persist()
                    notifyStopError("Colab 守候停止：已有活跃实例", state.statusText)
                    return finish(Phase.EXISTING, state.statusText)
                }

                // 2. Refresh eligible runtime specs before attempting allocations.
                val availableSpecs = try {
                    api.getSpecs()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val msg = Sanitize.message(e.message, "读取规格失败")
                    val failure = (e as? ColabException)?.failure
                    if (failure?.fatal == true) {
                        notifyStopError("Colab 守候停止：账号/授权错误", msg)
                        return finish(Phase.ERROR, "因账号或授权限制停止。", msg)
                    }
                    consecutiveTransientErrors++
                    addLog("检查规格失败（$consecutiveTransientErrors/$maxConsecutiveTransientErrors）：$msg", "warn")
                    if (consecutiveTransientErrors >= maxConsecutiveTransientErrors) {
                        notifyStopError("Colab 守候停止：连续 API 失败", msg)
                        return finish(Phase.ERROR, "连续检查规格失败次数过多。", msg)
                    }
                    state = state.copy(
                        nextRequestAt = clock() + maxOf(cfg.intervalSec * 1000L, failure?.retryAfterMs ?: 0L)
                    )
                    persist()
                    continue
                }

                consecutiveTransientErrors = 0
                val resolved = resolveEligibleTargets(targets, availableSpecs)
                if (resolved.eligible.isEmpty()) {
                    val msg = "当前账号没有可用目标规格（${cfg.policyText()}）。"
                    notifyStopError("Colab 守候停止：目标规格不可用", msg)
                    return finish(Phase.INELIGIBLE, msg, msg)
                }
                for ((skipped, otherShapes) in resolved.skipped) {
                    val note = if (otherShapes.isNotEmpty()) "（账号仅可用：${otherShapes.joinToString(", ")}）" else ""
                    addLog("跳过 ${skipped.accelerator}/${skipped.shape.removePrefix("SHAPE_")}：账号无资格$note", "warn")
                }

                // 3. Execute one bounded round across eligible targets.
                state = state.copy(
                    round = state.round + 1,
                    roundAttempts = 0,
                    phase = Phase.CHECKING,
                    statusText = "第 ${state.round + 1} 轮：检查目标规格…",
                )
                addLog(
                    "开始第 ${state.round} 轮：" +
                        resolved.eligible.joinToString(" -> ") { "${it.accelerator}/${it.shape.removePrefix("SHAPE_")} x ${it.attempts}" }
                )

                for ((tIdx, target) in resolved.eligible.withIndex()) {
                    if (!currentCoroutineContext().isActive) break
                    state = state.copy(
                        phase = if (tIdx == 0) Phase.PRIMARY else Phase.FALLBACK,
                        activeTarget = target,
                    )
                    var backoffMs = cfg.intervalSec * 1000L

                    for (attemptIdx in 1..target.attempts) {
                        if (!currentCoroutineContext().isActive) break
                        if (state.nextRequestAt > clock()) {
                            if (!sleepSafe(state.nextRequestAt - clock(), deadlineAt)) break
                        }
                        if (deadlineAt > 0 && clock() >= deadlineAt) break@rounds
                        state = state.copy(
                            requestPending = true,
                            roundAttempts = state.roundAttempts + 1,
                            totalAttempts = state.totalAttempts + 1,
                            statusText = "[第 ${state.round} 轮 ${target.accelerator}/${target.shape.removePrefix("SHAPE_")}] " +
                                "尝试 ${state.roundAttempts + 1}/${state.roundMaxAttempts}…",
                        )
                        val rAtt = state.roundAttempts
                        persist()
                        if (!currentCoroutineContext().isActive || (deadlineAt > 0 && clock() >= deadlineAt)) {
                            state = state.copy(requestPending = false)
                            break@rounds
                        }

                        var pending = true
                        var op: OperationResult? = null
                        try {
                            op = api.createRuntime(target, cfg.runtimeId)
                        } catch (e: CancellationException) {
                            if (pending) {
                                return markUnconfirmed(
                                    "在已提交的分配请求未确认时停止。请先核对 Colab 实例，再确认解锁。",
                                    "操作已取消"
                                )
                            }
                            throw e
                        } catch (e: Exception) {
                            val failure = (e as? ColabException)?.failure
                            if (failure != null && failure.status in 400..499 && failure.status != 408) {
                                pending = false
                                state = state.copy(requestPending = false)
                            }
                            val msg = Sanitize.message(e.message, "申请失败")
                            state = state.copy(lastError = msg)
                            if (pending) {
                                return markUnconfirmed(
                                    "已提交的运行时申请未收到明确响应。停止并标记 phase=unconfirmed；请先核对 Colab 实例再重新开始。",
                                    msg
                                )
                            }
                            if (failure == null || failure.fatal) {
                                notifyStopError("Colab 守候停止：账号/授权错误", msg)
                                return finish(Phase.ERROR, "因账号或授权限制停止。", msg)
                            }
                            if (!failure.capacity && !failure.rateLimit) {
                                notifyStopError("Colab 守候停止：未预期的 API 错误", msg)
                                return finish(Phase.ERROR, "因未预期的 API 错误停止。", msg)
                            }
                            if (failure.rateLimit) {
                                backoffMs = maxOf(
                                    minOf(backoffMs * 2, 300_000L),
                                    cfg.intervalSec * 1000L,
                                    failure.retryAfterMs,
                                )
                                state = state.copy(nextRequestAt = clock() + backoffMs)
                                addLog(
                                    "R${state.round}#$rAtt (${target.accelerator}) 被限流；退避 ${backoffMs / 1000}s",
                                    "warn",
                                )
                            } else {
                                backoffMs = cfg.intervalSec * 1000L
                                addLog("R${state.round}#$rAtt (${target.accelerator}) 容量不可用：$msg", "warn")
                            }
                            op = null
                        }

                        if (op != null && !op.done) {
                            state = state.copy(
                                phase = Phase.ALLOCATING,
                                statusText = "[第 ${state.round} 轮 ${target.accelerator}] 等待 Colab 分配操作…",
                            )
                            persist()
                            try {
                                op = pollOperation(op.name, cfg.opTimeoutSec * 1000L, deadlineAt)
                            } catch (e: CancellationException) {
                                return markUnconfirmed(
                                    "在等待分配操作时停止。请先核对 Colab 实例，再确认解锁。",
                                    "操作已取消"
                                )
                            } catch (e: Exception) {
                                val msg = Sanitize.message(e.message, "轮询操作失败")
                                return markUnconfirmed(
                                    "轮询分配操作时失去确认。停止并标记 phase=unconfirmed；请先核对 Colab 实例再重新开始。",
                                    msg
                                )
                            }
                            if (op == null) {
                                return markUnconfirmed(
                                    "在已提交的分配操作仍在进行时停止。请核对 Colab 实例以确认是否已分配。",
                                    "等待被取消或达到运行时限"
                                )
                            }
                        }

                        if (op != null && op.error != null) {
                            pending = false
                            state = state.copy(requestPending = false)
                            val failure = op.error
                            val msg = Sanitize.message(failure.message, "分配操作失败")
                            state = state.copy(lastError = msg)
                            if (failure.fatal || (!failure.capacity && !failure.rateLimit)) {
                                notifyStopError("Colab 守候停止：分配错误", msg)
                                return finish(Phase.ERROR, "分配操作返回不可重试错误。", msg)
                            }
                            if (failure.rateLimit) {
                                backoffMs = maxOf(cfg.intervalSec * 1000L, minOf(backoffMs * 2, 300_000L))
                                state = state.copy(nextRequestAt = clock() + backoffMs)
                                addLog(
                                    "R${state.round}#$rAtt (${target.accelerator}) 操作被限流；退避 ${backoffMs / 1000}s",
                                    "warn",
                                )
                            } else {
                                backoffMs = cfg.intervalSec * 1000L
                                addLog(
                                    "R${state.round}#$rAtt (${target.accelerator}) 容量不可用（code ${failure.status}）。",
                                    "warn",
                                )
                            }
                            op = null
                        }

                        if (op != null) {
                            val rt = op.runtime
                            if (rt == null || !rt.name.startsWith("runtimes/")) {
                                val msg = "分配响应成功但缺少有效的 runtime 名称。"
                                return markUnconfirmed(msg, msg)
                            }
                            state = state.copy(
                                acquiredRuntime = rt,
                                requestPending = false,
                                phase = Phase.ACQUIRED,
                                statusText = "已获得 ${target.accelerator}（${target.shape.removePrefix("SHAPE_")}），" +
                                    "第 ${state.round} 轮第 $rAtt 次尝试。",
                            )
                            addLog(state.statusText, "info")
                            notifyAcquired(rt, "第 ${state.round} 轮获得")
                            return finish(Phase.ACQUIRED, state.statusText)
                        }

                        val moreInTarget = attemptIdx < target.attempts
                        val moreTargets = tIdx + 1 < resolved.eligible.size
                        if (moreInTarget || moreTargets) {
                            state = state.copy(
                                statusText = "[第 ${state.round} 轮] 等待 ${backoffMs / 1000}s 后重试…"
                            )
                            persist()
                            if (!sleepSafe(backoffMs, deadlineAt)) break
                        }
                    }
                }

                if (!currentCoroutineContext().isActive) break

                // 4. End of round: send a single summary notification, then pause.
                val finalRound = cfg.maxRounds > 0 && state.round >= cfg.maxRounds
                state = state.copy(
                    phase = if (finalRound) Phase.EXHAUSTED else Phase.COOLING_DOWN,
                    statusText = if (finalRound) {
                        "第 ${state.round}/${cfg.maxRounds} 轮结束，无可用容量，停止。"
                    } else {
                        "第 ${state.round} 轮结束（${state.roundAttempts} 次尝试，无容量）；暂停 ${cfg.roundPauseSec}s…"
                    },
                )
                addLog(state.statusText, "info")
                val failTitle = if (finalRound) {
                    "Colab 守候完成 ${state.round} 轮仍未获得 GPU"
                } else {
                    "Colab 第 ${state.round} 轮无可用容量，继续守候"
                }
                val failMessage = listOf(
                    "策略：${cfg.policyText()}",
                    "本轮结果：${state.roundAttempts} 次尝试无容量（累计 ${state.totalAttempts}）",
                    "最后状态：${state.lastError.ifBlank { "无空闲容量" }}",
                    if (finalRound) "下一步：达到 max_rounds（${cfg.maxRounds}），正常停止。"
                    else "下一步：暂停 ${cfg.roundPauseSec}s 后进入第 ${state.round + 1} 轮。",
                    "时间：${Instant.ofEpochMilli(clock())}",
                ).joinToString("\n")
                notifyRoundFailed(failTitle, failMessage)

                if (finalRound) {
                    return finish(Phase.EXHAUSTED, state.statusText)
                }
                if (!sleepSafe(cfg.roundPauseSec * 1000L, deadlineAt)) break
            }

            val final = if (!currentCoroutineContext().isActive) {
                withContext(NonCancellable) { finish(Phase.STOPPED, "已手动停止。") }
            } else if (deadlineHit || (deadlineAt > 0 && clock() >= deadlineAt)) {
                finish(Phase.DEADLINE, "达到最长运行时间（${cfg.maxDurationSec}s），正常停止。")
            } else {
                finish(Phase.STOPPED, "已停止。")
            }
            return final
        } catch (e: CancellationException) {
            return withContext(NonCancellable) {
                if (state.requestPending) {
                    state = state.copy(phase = Phase.UNCONFIRMED, requestPending = true)
                    persist()
                    finish(Phase.UNCONFIRMED, "在申请未确认时停止，请核对 Colab 实例后确认解锁。")
                } else {
                    finish(Phase.STOPPED, "已手动停止。")
                }
            }
        }
    }
}
