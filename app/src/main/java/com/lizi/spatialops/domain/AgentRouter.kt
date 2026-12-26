package com.lizi.spatialops.domain

/**
 * Task routing: pick which agent takes a job.
 *
 * This is the "frontier model as dispatcher" seam of the app. Today the
 * scoring is a transparent heuristic; the same interface is where a
 * frontier-model call would plug in to explain or override a route.
 * Every decision carries its reasons so the agent window can show *why*.
 */
object AgentRouter {

    data class Decision(
        val task: OpsTask,
        val agent: AgentNode?,
        val score: Double,
        val reasons: List<String>,
    )

    /** Why one agent was not even a legal target for a task. */
    data class Rejection(
        val agentId: String,
        val displayName: String,
        val reason: String,
    )

    /**
     * Full routing explanation for the detail panel: every legal candidate
     * ranked best-first with its score breakdown, plus every rejected agent
     * with the exact rule that excluded it. The operator can answer both
     * "why this agent?" and "why not that one?" from one value.
     */
    data class Explanation(
        val task: OpsTask,
        val ranked: List<Decision>,
        val rejected: List<Rejection>,
    ) {
        val winner: Decision? get() = ranked.firstOrNull()
        val runnerUp: Decision? get() = ranked.getOrNull(1)

        /** Score gap between winner and runner-up; null when uncontested. */
        val margin: Double?
            get() = if (ranked.size >= 2) ranked[0].score - ranked[1].score else null
    }

    /**
     * The single source of truth for legality. Returns the rejection reason
     * when [agent] cannot take [task] at all (offline, wrong capability, no
     * free slot, missing pool, or its quota pool cannot afford the task),
     * and null when the agent is a legal target worth scoring.
     */
    fun rejectionReason(task: OpsTask, agent: AgentNode, snapshot: OpsSnapshot): String? {
        if (agent.status == AgentStatus.OFFLINE) return "offline"
        if (task.capability !in agent.capabilities) {
            return "no ${task.capability.name.lowercase()} capability"
        }
        if (!agent.hasFreeSlot) {
            return "no free slot (${agent.runningTasks}/${agent.maxConcurrency} busy)"
        }
        val pool = snapshot.quota(agent.quotaPoolId)
            ?: return "quota pool ${agent.quotaPoolId} not found"
        if (!QuotaEngine.canAfford(pool, task.estimatedUnits)) {
            return "pool ${pool.provider} cannot afford ${task.estimatedUnits} ${pool.unit} " +
                "(${pool.remainingUnits} left, reserve kept)"
        }
        return null
    }

    /**
     * Score one agent for one task. Returns null when the agent is not a
     * legal target at all; call [rejectionReason] for the reason.
     */
    fun score(task: OpsTask, agent: AgentNode, snapshot: OpsSnapshot): Decision? {
        if (rejectionReason(task, agent, snapshot) != null) return null
        val pool = snapshot.quota(agent.quotaPoolId) ?: return null

        val reasons = mutableListOf<String>()
        var score = 0.0

        // Reliability dominates: a fast agent that retries is not fast.
        score += agent.successRate * 40.0
        reasons += "success ${(agent.successRate * 100).toInt()}%"

        // Prefer emptier agents so load spreads across the room.
        score += (1.0 - agent.loadRatio) * 25.0
        reasons += "load ${agent.runningTasks}/${agent.maxConcurrency}"

        // Latency, normalised against a 120s reference task.
        val latencyFactor = (1.0 - (agent.medianLatencySec / 120.0)).coerceIn(0.0, 1.0)
        score += latencyFactor * 20.0
        reasons += "median ${agent.medianLatencySec}s"

        // Quota safety: avoid draining a pool that is already at risk.
        val forecast = QuotaEngine.forecast(pool)
        score += forecast.safetyScore * 0.15
        reasons += "pool ${pool.provider} safety ${forecast.safetyScore}"

        if (agent.status == AgentStatus.DEGRADED) {
            score -= 15.0
            reasons += "degraded -15"
        }
        return Decision(task, agent, score, reasons)
    }

    /** Best legal agent for [task], or a decision with agent=null. */
    fun route(task: OpsTask, snapshot: OpsSnapshot): Decision =
        explain(task, snapshot).winner
            ?: Decision(task, null, 0.0, listOf("no legal agent: capability, slot or quota"))

    /** Rank every candidate and name every rejection, for the detail panel. */
    fun explain(task: OpsTask, snapshot: OpsSnapshot): Explanation {
        val ranked = mutableListOf<Decision>()
        val rejected = mutableListOf<Rejection>()
        for (agent in snapshot.agents) {
            val reason = rejectionReason(task, agent, snapshot)
            if (reason != null) {
                rejected += Rejection(agent.id, agent.displayName, reason)
            } else {
                // Legal agents always score; the null branch is unreachable
                // unless legality and scoring drift apart, so fail loudly
                // in tests rather than silently dropping a candidate.
                ranked += requireNotNull(score(task, agent, snapshot)) {
                    "legal agent ${agent.id} produced no score"
                }
            }
        }
        return Explanation(
            task = task,
            ranked = ranked.sortedByDescending { it.score },
            rejected = rejected,
        )
    }

    /**
     * Route a batch in priority order, reserving slots as we go so two
     * tasks in the same batch cannot both claim the last free slot.
     */
    fun routeBatch(tasks: List<OpsTask>, snapshot: OpsSnapshot): List<Decision> {
        var agents = snapshot.agents
        return tasks.sortedByDescending { it.priority }.map { task ->
            val decision = route(task, snapshot.copy(agents = agents))
            val chosen = decision.agent
            if (chosen != null) {
                agents = agents.map {
                    if (it.id == chosen.id) it.copy(runningTasks = it.runningTasks + 1) else it
                }
            }
            decision
        }
    }
}
