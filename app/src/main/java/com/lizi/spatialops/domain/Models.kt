package com.lizi.spatialops.domain

/**
 * Pure-Kotlin domain model for the Spatial Agent Ops Room.
 *
 * Nothing in this package imports Android or the PICO Spatial SDK, so the
 * whole operations brain can be unit-tested on the JVM and reused by every
 * spatial window. Windows only render an [OpsSnapshot]; all decisions
 * (quota forecasts, log triage, task routing) happen here.
 */

enum class AgentStatus { ONLINE, BUSY, DEGRADED, OFFLINE }

enum class Capability { CODE, RESEARCH, MEDIA, OPS, CHAT }

/** One AI agent worker shown as a card in the agent window. */
data class AgentNode(
    val id: String,
    val displayName: String,
    val model: String,
    val capabilities: Set<Capability>,
    val status: AgentStatus,
    /** Tasks currently running on this agent. */
    val runningTasks: Int,
    /** Hard concurrency ceiling for this agent. */
    val maxConcurrency: Int,
    /** Median task latency over the last hour, seconds. */
    val medianLatencySec: Int,
    /** Fraction of tasks that finished without a retry, 0.0..1.0. */
    val successRate: Double,
    /** Id of the [QuotaPool] this agent spends from. */
    val quotaPoolId: String,
) {
    val loadRatio: Double
        get() = if (maxConcurrency <= 0) 1.0
        else runningTasks.toDouble() / maxConcurrency.toDouble()

    val hasFreeSlot: Boolean
        get() = status != AgentStatus.OFFLINE && runningTasks < maxConcurrency
}

/** A metered API credit pool (e.g. a frontier-model provider balance). */
data class QuotaPool(
    val id: String,
    val provider: String,
    val unit: String,
    val totalUnits: Long,
    val usedUnits: Long,
    /** Observed spend over the trailing window, units per day. */
    val burnPerDay: Double,
    /** Days until the pool resets/refills; null for pay-as-you-go balances. */
    val resetsInDays: Int?,
) {
    val remainingUnits: Long get() = (totalUnits - usedUnits).coerceAtLeast(0)
    val usedRatio: Double
        get() = if (totalUnits <= 0) 1.0 else usedUnits.toDouble() / totalUnits.toDouble()
}

enum class Severity { INFO, WARN, ERROR, CRITICAL }

/** One line in the operations log stream. */
data class LogEvent(
    val id: Long,
    val epochMinute: Long,
    val sourceAgentId: String,
    val severity: Severity,
    val message: String,
)

/** A unit of work the operator (or a frontier model) wants dispatched. */
data class OpsTask(
    val id: String,
    val title: String,
    val capability: Capability,
    /** Estimated quota cost in the target pool's units. */
    val estimatedUnits: Long,
    /** Higher runs sooner; used only to order a dispatch batch. */
    val priority: Int = 0,
)

/** Immutable view of the whole room, rendered identically by all windows. */
data class OpsSnapshot(
    val agents: List<AgentNode>,
    val quotas: List<QuotaPool>,
    val logs: List<LogEvent>,
    val tick: Long,
) {
    fun agent(id: String): AgentNode? = agents.firstOrNull { it.id == id }
    fun quota(id: String): QuotaPool? = quotas.firstOrNull { it.id == id }
}
