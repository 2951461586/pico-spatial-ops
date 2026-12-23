package com.lizi.spatialops.domain

/**
 * Synthetic demo fleet. All names, balances and logs are seeded sample
 * data so the room is alive on first launch in the emulator; swapping in a
 * real telemetry source only means replacing [initialSnapshot].
 */
object SeedData {

    const val START_MINUTE: Long = 1_000L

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
