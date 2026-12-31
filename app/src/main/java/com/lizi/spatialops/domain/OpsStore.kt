package com.lizi.spatialops.domain

import kotlin.random.Random

/**
 * Deterministic room simulation. One store instance is shared by every
 * spatial window, so the agent board, quota wall and log stream can never
 * disagree about the state of the fleet.
 *
 * [advance] is a pure function of the previous snapshot plus a seeded RNG:
 * same seed, same room history. That keeps demos reproducible and lets the
 * unit tests assert exact state transitions.
 */
class OpsStore(private val seed: Long = 42L) {

    private var rng = Random(seed)
    private var nextLogId: Long = 10_000L

    var snapshot: OpsSnapshot = SeedData.initialSnapshot()
        private set

    /**
     * Scenario the room was last re-seeded into, or null for the original
     * seed fleet the room boots with. The agent board highlights the
     * matching scenario button; the other windows just render [snapshot]
     * and pick the switch up on their next poll.
     */
    var scenario: SeedData.Scenario? = null
        private set

    /**
     * Room-wide accessibility settings (text scale, contrast). Held here
     * rather than in one window's Compose state so a change on the agent
     * board reaches the quota, incident and fleet windows on their next
     * poll, like every other piece of shared room state. Survives scenario
     * re-seeds: loading a demo scenario must not shrink the operator's text.
     */
    var accessibility: Accessibility.Settings = Accessibility.Settings()
        private set

    fun updateAccessibility(settings: Accessibility.Settings) {
        accessibility = settings
    }

    val nowMinute: Long get() = SeedData.START_MINUTE + snapshot.tick

    /**
     * Re-seed the whole room into [scenario] at tick 0. The RNG is
     * re-seeded per scenario, so loading the same scenario twice replays
     * the same history — a demo can be rehearsed and repeated exactly.
     * Log ids restart above every seeded id, so triage never sees a
     * duplicate id across the switch.
     */
    fun loadScenario(scenario: SeedData.Scenario): OpsSnapshot {
        this.scenario = scenario
        rng = Random(seed + (scenario.ordinal + 1) * 1_000L)
        snapshot = SeedData.scenarioSnapshot(scenario)
        nextLogId = maxOf(10_000L, (snapshot.logs.maxOfOrNull { it.id } ?: 0L) + 1)
        return snapshot
    }

    /** Advance the room by one simulated minute. */
    fun advance(): OpsSnapshot {
        val tick = snapshot.tick + 1

        // Agents finish/start work; degraded agents recover slowly.
        val agents = snapshot.agents.map { agent ->
            when (agent.status) {
                AgentStatus.OFFLINE ->
                    if (rng.nextDouble() < 0.08) agent.copy(status = AgentStatus.ONLINE) else agent
                AgentStatus.DEGRADED ->
                    if (rng.nextDouble() < 0.18) agent.copy(status = AgentStatus.ONLINE) else agent
                else -> {
                    val finished = if (agent.runningTasks > 0 && rng.nextDouble() < 0.45) 1 else 0
                    val started =
                        if (agent.runningTasks - finished < agent.maxConcurrency &&
                            rng.nextDouble() < 0.35
                        ) 1 else 0
                    val running = (agent.runningTasks - finished + started)
                        .coerceIn(0, agent.maxConcurrency)
                    agent.copy(
                        runningTasks = running,
                        status = if (running >= agent.maxConcurrency) AgentStatus.BUSY
                        else AgentStatus.ONLINE,
                    )
                }
            }
        }

        // Quota burn is proportional to how busy the pool's agents are.
        val quotas = snapshot.quotas.map { pool ->
            val busyAgents = agents.count { it.quotaPoolId == pool.id && it.runningTasks > 0 }
            val perMinute = pool.burnPerDay / (24.0 * 60.0)
            val spent = (perMinute * (0.4 + 0.6 * busyAgents)).toLong().coerceAtLeast(0)
            pool.copy(usedUnits = minOf(pool.totalUnits, pool.usedUnits + spent))
        }

        // Occasional log lines, biased to whichever agent is busiest.
        val newLogs = mutableListOf<LogEvent>()
        if (rng.nextDouble() < 0.55) {
            val busy = agents.filter { it.status != AgentStatus.OFFLINE }
            if (busy.isNotEmpty()) {
                val agent = busy[rng.nextInt(busy.size)]
                val roll = rng.nextDouble()
                val (severity, message) = when {
                    roll < 0.70 -> Severity.INFO to
                        "task ${agent.id}-${1000 + rng.nextInt(9000)} finished in ${12 + rng.nextInt(80)}s"
                    roll < 0.88 -> Severity.WARN to
                        "retry budget for task sync-${rng.nextInt(200)} at ${1 + rng.nextInt(3)} of 3"
                    roll < 0.97 -> Severity.ERROR to
                        "provider timeout after ${20000 + rng.nextInt(40000)}ms on attempt ${1 + rng.nextInt(3)}"
                    else -> Severity.CRITICAL to
                        "quota pool ${agent.quotaPoolId} forecast exhaustion before reset"
                }
                newLogs += LogEvent(
                    id = nextLogId++,
                    epochMinute = SeedData.START_MINUTE + tick,
                    sourceAgentId = agent.id,
                    severity = severity,
                    message = message,
                )
            }
        }

        snapshot = snapshot.copy(
            agents = agents,
            quotas = quotas,
            logs = (snapshot.logs + newLogs).takeLast(MAX_LOG_LINES),
            tick = tick,
        )
        return snapshot
    }

    companion object {
        const val MAX_LOG_LINES = 240
    }
}
