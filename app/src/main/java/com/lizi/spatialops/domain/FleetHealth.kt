package com.lizi.spatialops.domain

/**
 * Fleet health overview for the fourth (glance) window.
 *
 * The other three windows each answer one question in depth — who is
 * running what, which pool dies first, which incident is firing. This
 * roll-up answers the peripheral-vision question instead: "is the fleet
 * OK right now, and if not, what is dragging it down?" It composes the
 * existing engines ([QuotaEngine] alerts, [LogTriage] incidents) rather
 * than re-deriving their verdicts, so the overview can never disagree
 * with the window an operator turns to for detail.
 *
 * Scoring is a transparent deduction ledger starting at 100: every point
 * lost names its driver in [Overview.drivers], worst first, so the score
 * is explainable at a glance instead of being a magic number.
 */
object FleetHealth {

    enum class Grade { HEALTHY, WATCH, DEGRADED, CRITICAL }

    data class Overview(
        /** 0..100, higher is healthier. See the deduction ledger in [overview]. */
        val score: Int,
        val grade: Grade,
        /** One-line verdict, e.g. "Fleet degraded — 1 offline · 1 pool critical". */
        val headline: String,
        /** Why points were lost, worst deduction first; empty when perfect. */
        val drivers: List<String>,
        val agentsUp: Int,
        val agentsTotal: Int,
        val agentsDegraded: Int,
        val agentsOffline: Int,
        /** Sum of free concurrency slots across agents that can take work. */
        val freeSlots: Int,
        val runningTasks: Int,
        /** Sum of concurrency ceilings across agents that are not offline. */
        val capacity: Int,
        /** runningTasks / capacity, 0.0 when nothing can run. */
        val loadRatio: Double,
        /** Mean success rate of agents that are not offline; 0.0 when none are up. */
        val meanSuccessRate: Double,
        /** Median of up agents' median latencies, seconds; 0 when none are up. */
        val medianLatencySec: Int,
        val poolsTotal: Int,
        /** Pools at WARNING or CRITICAL alert level. */
        val poolsAlerting: Int,
        val poolsCritical: Int,
        /** Most urgent pool by [QuotaEngine.rankByUrgency]; null with no pools. */
        val worstPoolId: String?,
        /** Glanceable countdown for [worstPoolId]; null with no pools. */
        val worstPoolCountdown: String?,
        val incidentsTotal: Int,
        /** Firing incidents at/above the attention threshold (acked/silenced excluded). */
        val incidentsNeedingAttention: Int,
        val worstIncidentScore: Int,
        /** Up agents per capability; every capability present, zero when uncovered. */
        val capabilityCoverage: Map<Capability, Int>,
        /** Capabilities no up agent can serve right now. */
        val uncoveredCapabilities: List<Capability>,
    )

    /**
     * Roll [snapshot] up into an [Overview] as of [nowMinute].
     *
     * [desk] is optional because the overview window does not own the
     * operator's ack/silence state (the incident window does): when a desk
     * is supplied, acked/silenced incidents stop counting against the
     * score; without one, every incident at/above [attentionThreshold]
     * counts as needing attention.
     */
    fun overview(
        snapshot: OpsSnapshot,
        nowMinute: Long,
        desk: IncidentDesk? = null,
        attentionThreshold: Int = 60,
    ): Overview {
        val agents = snapshot.agents
        val up = agents.filter { it.status != AgentStatus.OFFLINE }
        val degraded = agents.count { it.status == AgentStatus.DEGRADED }
        val offline = agents.count { it.status == AgentStatus.OFFLINE }
        val capacity = up.sumOf { it.maxConcurrency }
        val running = agents.sumOf { it.runningTasks }
        val freeSlots = up.sumOf { (it.maxConcurrency - it.runningTasks).coerceAtLeast(0) }
        val loadRatio = if (capacity <= 0) 0.0 else running.toDouble() / capacity.toDouble()
        val meanSuccess =
            if (up.isEmpty()) 0.0 else up.sumOf { it.successRate } / up.size
        val medianLatency = median(up.map { it.medianLatencySec })

        val alerts = QuotaEngine.alerts(snapshot.quotas)
        val poolsCritical = alerts.count { it.level == QuotaEngine.AlertLevel.CRITICAL }
        val poolsWarning = alerts.count { it.level == QuotaEngine.AlertLevel.WARNING }
        val worstForecast = QuotaEngine.rankByUrgency(snapshot.quotas).firstOrNull()

        val incidents = LogTriage.triage(snapshot.logs, nowMinute)
        val needingAttention = if (desk != null) {
            desk.needsAttention(incidents, nowMinute, attentionThreshold).size
        } else {
            incidents.count { it.score >= attentionThreshold }
        }
        val worstIncidentScore = incidents.maxOfOrNull { it.score } ?: 0

        val coverage = Capability.entries.associateWith { capability ->
            up.count { capability in it.capabilities }
        }
        val uncovered = coverage.filterValues { it == 0 }.keys.toList()

        // Deduction ledger: (points lost, driver label). Caps keep one
        // broken subsystem from masking everything else — except a fully
        // offline fleet, which is critical no matter what else is true.
        val deductions = mutableListOf<Pair<Int, String>>()
        fun deduct(points: Int, label: String) {
            if (points > 0) deductions += points to label
        }
        deduct(minOf(offline * 12, 36), "$offline agent(s) offline")
        deduct(minOf(degraded * 6, 18), "$degraded agent(s) degraded")
        deduct(minOf(poolsCritical * 15, 30), "$poolsCritical quota pool(s) critical")
        deduct(minOf(poolsWarning * 6, 12), "$poolsWarning quota pool(s) warning")
        deduct(
            minOf(needingAttention * 8, 24),
            "$needingAttention incident(s) need attention",
        )
        deduct(minOf(uncovered.size * 5, 15), "no cover for ${uncovered.joinToString()}")
        when {
            capacity > 0 && loadRatio > 0.9 ->
                deduct(10, "fleet load ${(loadRatio * 100).toInt()}% of capacity")
            capacity > 0 && loadRatio > 0.75 ->
                deduct(5, "fleet load ${(loadRatio * 100).toInt()}% of capacity")
        }
        when {
            up.isNotEmpty() && meanSuccess < 0.90 ->
                deduct(10, "mean success ${(meanSuccess * 100).toInt()}%")
            up.isNotEmpty() && meanSuccess < 0.95 ->
                deduct(5, "mean success ${(meanSuccess * 100).toInt()}%")
        }

        var score = (100 - deductions.sumOf { it.first }).coerceIn(0, 100)
        if (agents.isNotEmpty() && up.isEmpty()) score = minOf(score, 10)
        val grade = when {
            score >= 85 -> Grade.HEALTHY
            score >= 65 -> Grade.WATCH
            score >= 40 -> Grade.DEGRADED
            else -> Grade.CRITICAL
        }
        val drivers = deductions.sortedByDescending { it.first }
            .map { "-${it.first} ${it.second}" }

        val headline = buildString {
            append("Fleet ")
            append(grade.name.lowercase())
            val parts = mutableListOf<String>()
            if (offline > 0) parts += "$offline offline"
            if (degraded > 0) parts += "$degraded degraded"
            if (poolsCritical > 0) parts += "$poolsCritical pool(s) critical"
            else if (poolsWarning > 0) parts += "$poolsWarning pool(s) warning"
            if (needingAttention > 0) parts += "$needingAttention incident(s) need attention"
            if (uncovered.isNotEmpty()) parts += "no ${uncovered.joinToString()} cover"
            if (parts.isEmpty()) {
                append(" — ${up.size}/${agents.size} agents up, no quota alerts")
            } else {
                append(" — ")
                append(parts.joinToString(" · "))
            }
        }

        return Overview(
            score = score,
            grade = grade,
            headline = headline,
            drivers = drivers,
            agentsUp = up.size,
            agentsTotal = agents.size,
            agentsDegraded = degraded,
            agentsOffline = offline,
            freeSlots = freeSlots,
            runningTasks = running,
            capacity = capacity,
            loadRatio = loadRatio,
            meanSuccessRate = meanSuccess,
            medianLatencySec = medianLatency,
            poolsTotal = snapshot.quotas.size,
            poolsAlerting = poolsCritical + poolsWarning,
            poolsCritical = poolsCritical,
            worstPoolId = worstForecast?.pool?.id,
            worstPoolCountdown = worstForecast?.let { QuotaEngine.countdownLabel(it) },
            incidentsTotal = incidents.size,
            incidentsNeedingAttention = needingAttention,
            worstIncidentScore = worstIncidentScore,
            capabilityCoverage = coverage,
            uncoveredCapabilities = uncovered,
        )
    }

    /** Median of [values]; 0 for empty, lower-middle element for even counts. */
    private fun median(values: List<Int>): Int {
        if (values.isEmpty()) return 0
        val sorted = values.sorted()
        return sorted[(sorted.size - 1) / 2]
    }
}
