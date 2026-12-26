package com.lizi.spatialops.domain

/**
 * Everything the agent detail panel shows for one selected agent, assembled
 * in the domain layer so the window only renders it: the agent itself, the
 * quota pool it spends from (with forecast and alert), who else shares that
 * pool, and its most recent log lines.
 */
object AgentDetail {

    data class Detail(
        val agent: AgentNode,
        /** Null only when the agent points at a pool the snapshot lacks. */
        val pool: QuotaPool?,
        val forecast: QuotaEngine.Forecast?,
        val alert: QuotaEngine.QuotaAlert?,
        /** Other agents spending from the same pool, fleet order. */
        val poolPeers: List<AgentNode>,
        /** This agent's newest log lines first, capped at the requested limit. */
        val recentLogs: List<LogEvent>,
        /** Worst severity this agent has logged in the retained window. */
        val worstRecentSeverity: Severity?,
    ) {
        /** One-line operator summary, e.g. for the panel header. */
        val headline: String
            get() {
                val slots = "${agent.runningTasks}/${agent.maxConcurrency} tasks"
                val poolPart = when {
                    pool == null -> "no quota pool"
                    forecast == null -> pool.provider
                    else -> "${pool.provider} safety ${forecast.safetyScore} " +
                        "(${QuotaEngine.countdownLabel(forecast)})"
                }
                return "${agent.displayName} · ${agent.status.name.lowercase()} · " +
                    "$slots · $poolPart"
            }
    }

    /**
     * Build the detail for [agentId], or null when no such agent exists.
     * [logLimit] caps the recent-log slice; a non-positive limit means the
     * panel shows no log lines at all.
     */
    fun detail(agentId: String, snapshot: OpsSnapshot, logLimit: Int = 5): Detail? {
        val agent = snapshot.agent(agentId) ?: return null
        val pool = snapshot.quota(agent.quotaPoolId)
        val ownLogs = snapshot.logs.filter { it.sourceAgentId == agent.id }
        return Detail(
            agent = agent,
            pool = pool,
            forecast = pool?.let { QuotaEngine.forecast(it) },
            alert = pool?.let { QuotaEngine.alert(it) },
            poolPeers = snapshot.agents.filter {
                it.quotaPoolId == agent.quotaPoolId && it.id != agent.id
            },
            recentLogs = if (logLimit <= 0) emptyList()
            else ownLogs.sortedByDescending { it.epochMinute }.take(logLimit),
            worstRecentSeverity = ownLogs.maxByOrNull { it.severity.ordinal }?.severity,
        )
    }
}
