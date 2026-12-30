package com.lizi.spatialops.domain

/**
 * Synthetic demo fleet. All names, balances and logs are seeded sample
 * data so the room is alive on first launch in the emulator; swapping in a
 * real telemetry source only means replacing [initialSnapshot].
 */
object SeedData {

    const val START_MINUTE: Long = 1_000L

    /**
     * Demo scenarios the operator can swap the whole room into from the
     * agent board. Each one reshapes the same seeded fleet so a demo (or a
     * screenshot) can show a calm room, a quota emergency or a log storm
     * on demand instead of waiting for the simulation to drift there.
     * Switching is a pure re-seed: [scenarioSnapshot] is deterministic and
     * never mutates the live snapshot, so exploring a scenario cannot
     * spend quota or lose the room's history by accident — the store
     * decides when to adopt the new snapshot.
     */
    enum class Scenario(val label: String, val description: String) {
        NORMAL("Normal", "Healthy pools, fleet up, quiet logs"),
        QUOTA_CRISIS("Quota crisis", "Pools near exhaustion, fleet saturated"),
        LOG_STORM("Log storm", "Error firehose collapsing into incidents"),
    }

    /** Deterministic tick-0 snapshot for [scenario], built from the seed fleet. */
    fun scenarioSnapshot(scenario: Scenario): OpsSnapshot {
        val base = initialSnapshot()
        return when (scenario) {
            Scenario.NORMAL -> normalSnapshot(base)
            Scenario.QUOTA_CRISIS -> quotaCrisisSnapshot(base)
            Scenario.LOG_STORM -> logStormSnapshot(base)
        }
    }

    private fun normalSnapshot(base: OpsSnapshot): OpsSnapshot = base.copy(
        // Cap every pool at 40% used and ease the burn, so no pool alerts
        // and every pool survives to its reset.
        quotas = base.quotas.map { pool ->
            pool.copy(
                usedUnits = minOf(pool.usedUnits, pool.totalUnits * 2 / 5),
                burnPerDay = pool.burnPerDay * 0.6,
            )
        },
        agents = base.agents.map { agent ->
            when (agent.status) {
                AgentStatus.OFFLINE, AgentStatus.DEGRADED ->
                    agent.copy(status = AgentStatus.ONLINE)
                else -> agent
            }
        },
        // A calm stream: keep the informational lines, drop the failures
        // that belong to the crisis narrative.
        logs = base.logs.filter { it.severity.ordinal <= Severity.WARN.ordinal },
    )

    private fun quotaCrisisSnapshot(base: OpsSnapshot): OpsSnapshot {
        // Remaining headroom per pool, worst first in seed order: three
        // pools land critical (<1 day or >=95% used), the media pool
        // lands warning, so the quota wall shows a spread of alerts.
        val remainingShare = listOf(0.04, 0.015, 0.08, 0.03)
        val quotas = base.quotas.mapIndexed { index, pool ->
            val share = remainingShare.getOrElse(index) { 0.05 }
            pool.copy(
                usedUnits = pool.totalUnits - (pool.totalUnits * share).toLong(),
                burnPerDay = pool.burnPerDay * 2.2,
                // Reset is far away for every pool: nothing saves itself.
                resetsInDays = maxOf(pool.resetsInDays ?: 14, 14),
            )
        }
        var nextId = (base.logs.maxOfOrNull { it.id } ?: 0L) + 1
        val alarms = quotas.mapIndexed { index, pool ->
            LogEvent(
                id = nextId++,
                epochMinute = START_MINUTE - (quotas.size - index),
                sourceAgentId = "ops-1",
                severity = Severity.CRITICAL,
                message = "quota pool ${pool.id} forecast exhaustion before reset",
            )
        }
        return base.copy(
            quotas = quotas,
            // Everyone still up is saturated: the fleet is burning the
            // last of the pools at full concurrency.
            agents = base.agents.map { agent ->
                if (agent.status == AgentStatus.OFFLINE) agent
                else agent.copy(
                    status = AgentStatus.BUSY,
                    runningTasks = agent.maxConcurrency,
                )
            },
            logs = (base.logs + alarms).sortedBy { it.epochMinute },
        )
    }

    private fun logStormSnapshot(base: OpsSnapshot): OpsSnapshot {
        // Sixty lines over the last half hour from a handful of repeating
        // failure templates (only the numbers vary), so triage collapses
        // the firehose into a few scored incidents instead of 60 rows.
        val templates = listOf(
            Severity.ERROR to "provider timeout after %dms on attempt %d",
            Severity.ERROR to "render worker heartbeat missed %d intervals",
            Severity.WARN to "media render queue depth %d above soft limit 10",
            Severity.WARN to "retry budget for task sync-%d at %d of 3",
            Severity.CRITICAL to "quota pool frontier-b forecast exhaustion before reset",
            Severity.INFO to "task build-%d finished in %ds",
        )
        val sources = listOf("coder-1", "coder-2", "studio-1", "ops-1", "scout-1")
        var nextId = (base.logs.maxOfOrNull { it.id } ?: 0L) + 1
        val storm = (0 until 60).map { i ->
            val (severity, template) = templates[i % templates.size]
            LogEvent(
                id = nextId++,
                epochMinute = START_MINUTE - 30 + i / 2,
                sourceAgentId = sources[i % sources.size],
                severity = severity,
                message = template.format(20_000 + i * 733, 1 + i % 3),
            )
        }
        return base.copy(
            // Quotas are unremarkable here; the story is the log stream.
            quotas = base.quotas.map { pool ->
                pool.copy(
                    usedUnits = minOf(pool.usedUnits, pool.totalUnits * 11 / 20),
                    burnPerDay = pool.burnPerDay * 1.3,
                )
            },
            agents = base.agents.map { agent ->
                val degraded = agent.id == "studio-1" || agent.id == "coder-2"
                agent.copy(
                    status = when {
                        agent.status == AgentStatus.OFFLINE -> AgentStatus.OFFLINE
                        degraded -> AgentStatus.DEGRADED
                        else -> agent.status
                    },
                    successRate = (agent.successRate - 0.07).coerceAtLeast(0.70),
                )
            },
            logs = (base.logs + storm).sortedBy { it.epochMinute },
        )
    }

    fun initialSnapshot(): OpsSnapshot = OpsSnapshot(
        tick = 0,
        quotas = listOf(
            QuotaPool(
                id = "frontier-a", provider = "Frontier A", unit = "tokens",
                totalUnits = 10_000_000, usedUnits = 6_420_000,
                burnPerDay = 890_000.0, resetsInDays = 9,
            ),
            QuotaPool(
                id = "frontier-b", provider = "Frontier B", unit = "tokens",
                totalUnits = 5_000_000, usedUnits = 4_610_000,
                burnPerDay = 310_000.0, resetsInDays = 12,
            ),
            QuotaPool(
                id = "media-credits", provider = "Media Credits", unit = "credits",
                totalUnits = 20_000, usedUnits = 3_150,
                burnPerDay = 420.0, resetsInDays = 30,
            ),
            QuotaPool(
                id = "search-api", provider = "Search API", unit = "calls",
                totalUnits = 100_000, usedUnits = 18_400,
                burnPerDay = 2_900.0, resetsInDays = null,
            ),
        ),
        agents = listOf(
            AgentNode(
                id = "coder-1", displayName = "Coder One", model = "frontier-code",
                capabilities = setOf(Capability.CODE, Capability.OPS),
                status = AgentStatus.BUSY, runningTasks = 2, maxConcurrency = 3,
                medianLatencySec = 46, successRate = 0.94, quotaPoolId = "frontier-a",
            ),
            AgentNode(
                id = "coder-2", displayName = "Coder Two", model = "frontier-code",
                capabilities = setOf(Capability.CODE),
                status = AgentStatus.ONLINE, runningTasks = 0, maxConcurrency = 2,
                medianLatencySec = 61, successRate = 0.91, quotaPoolId = "frontier-b",
            ),
            AgentNode(
                id = "scout-1", displayName = "Scout", model = "frontier-research",
                capabilities = setOf(Capability.RESEARCH, Capability.CHAT),
                status = AgentStatus.ONLINE, runningTasks = 1, maxConcurrency = 4,
                medianLatencySec = 28, successRate = 0.97, quotaPoolId = "search-api",
            ),
            AgentNode(
                id = "studio-1", displayName = "Studio", model = "media-gen",
                capabilities = setOf(Capability.MEDIA),
                status = AgentStatus.DEGRADED, runningTasks = 1, maxConcurrency = 2,
                medianLatencySec = 95, successRate = 0.82, quotaPoolId = "media-credits",
            ),
            AgentNode(
                id = "ops-1", displayName = "Ops Watch", model = "frontier-ops",
                capabilities = setOf(Capability.OPS, Capability.CHAT),
                status = AgentStatus.ONLINE, runningTasks = 1, maxConcurrency = 3,
                medianLatencySec = 19, successRate = 0.99, quotaPoolId = "frontier-a",
            ),
            AgentNode(
                id = "coder-3", displayName = "Coder Three", model = "frontier-code",
                capabilities = setOf(Capability.CODE, Capability.RESEARCH),
                status = AgentStatus.OFFLINE, runningTasks = 0, maxConcurrency = 2,
                medianLatencySec = 54, successRate = 0.89, quotaPoolId = "frontier-b",
            ),
        ),
        logs = seedLogs(),
    )

    private fun seedLogs(): List<LogEvent> {
        var id = 0L
        fun log(minuteOffset: Long, agent: String, severity: Severity, message: String) =
            LogEvent(++id, START_MINUTE + minuteOffset, agent, severity, message)

        return listOf(
            log(-42, "coder-1", Severity.INFO, "task build-1042 finished in 38s"),
            log(-35, "scout-1", Severity.INFO, "search batch 77 returned 120 results"),
            log(-28, "studio-1", Severity.WARN, "media render queue depth 14 above soft limit 10"),
            log(-21, "coder-2", Severity.ERROR, "provider timeout after 30000ms on attempt 1"),
            log(-19, "coder-1", Severity.ERROR, "provider timeout after 51200ms on attempt 2"),
            log(-17, "coder-2", Severity.ERROR, "provider timeout after 29800ms on attempt 3"),
            log(-12, "ops-1", Severity.WARN, "quota pool frontier-b below 10 percent remaining"),
            log(-9, "studio-1", Severity.ERROR, "render worker heartbeat missed 3 intervals"),
            log(-6, "coder-1", Severity.INFO, "task review-2210 finished in 51s"),
            log(-4, "ops-1", Severity.CRITICAL, "quota pool frontier-b forecast exhaustion before reset"),
            log(-2, "scout-1", Severity.INFO, "digest published to ops channel"),
            log(-1, "coder-2", Severity.WARN, "retry budget for task sync-88 at 2 of 3"),
        )
    }
}
