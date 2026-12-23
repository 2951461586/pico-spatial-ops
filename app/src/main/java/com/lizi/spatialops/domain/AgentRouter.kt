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

    /**
     * Score one agent for one task. Returns null when the agent is not a
     * legal target at all (offline, wrong capability, no free slot, or its
     * quota pool cannot afford the task).
     */
    fun score(task: OpsTask, agent: AgentNode, snapshot: OpsSnapshot): Decision? {
        if (agent.status == AgentStatus.OFFLINE) return null
        if (task.capability !in agent.capabilities) return null
        if (!agent.hasFreeSlot) return null
        val pool = snapshot.quota(agent.quotaPoolId) ?: return null
        if (!QuotaEngine.canAfford(pool, task.estimatedUnits)) return null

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
        snapshot.agents
            .mapNotNull { score(task, it, snapshot) }
            .maxByOrNull { it.score }
            ?: Decision(task, null, 0.0, listOf("no legal agent: capability, slot or quota"))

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
