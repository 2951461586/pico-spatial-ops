package com.lizi.spatialops.domain

/**
 * Log triage for the log window: collapse a noisy stream into the handful
 * of incidents a human in a headset actually needs to look at.
 *
 * Pipeline: fingerprint each event (numbers/ids stripped) -> cluster repeats
 * -> score clusters by severity, volume and recency -> escalate the top.
 */
object LogTriage {

    data class Incident(
        val fingerprint: String,
        val representative: LogEvent,
        val count: Int,
        val worstSeverity: Severity,
        val firstSeenMinute: Long,
        val lastSeenMinute: Long,
        val sources: Set<String>,
        /** 0..100 urgency; drives ordering and the escalation banner. */
        val score: Int,
    )

    /**
     * Operator filter for the incident window, applied to raw events
     * *before* triage so incident counts and scores describe exactly the
     * slice on screen.
     *
     * [query] is whitespace-tokenised with AND semantics: every token must
     * appear (case-insensitively) in the message, the source agent id or
     * the severity name, so "coder timeout" and "error coder-1" both work
     * the way an operator typing in a headset would expect. A blank query
     * matches everything. [minimumSeverity] is inclusive; null means all
     * levels.
     */
    data class LogFilter(
        val query: String = "",
        val minimumSeverity: Severity? = null,
    ) {
        val isActive: Boolean
            get() = query.isNotBlank() || minimumSeverity != null

        fun matches(event: LogEvent): Boolean {
            if (minimumSeverity != null && event.severity.ordinal < minimumSeverity.ordinal) {
                return false
            }
            val tokens = query.lowercase().split(Regex("""\s+""")).filter { it.isNotEmpty() }
            if (tokens.isEmpty()) return true
            val haystack = "${event.message} ${event.sourceAgentId} ${event.severity.name}"
                .lowercase()
            return tokens.all { it in haystack }
        }
    }

    /** Events passing [filter], input order preserved. */
    fun filter(events: List<LogEvent>, filter: LogFilter): List<LogEvent> =
        if (!filter.isActive) events else events.filter { filter.matches(it) }

    /** Per-severity line counts (every level present, zero-filled) for filter chips. */
    fun severityCounts(events: List<LogEvent>): Map<Severity, Int> {
        val counts = Severity.entries.associateWith { 0 }.toMutableMap()
        for (event in events) counts[event.severity] = (counts[event.severity] ?: 0) + 1
        return counts
    }

    private val volatileToken = Regex("""\b[0-9a-f]{8,}\b|\b\d+(\.\d+)?\b""")

    /** Normalise a message so "timeout after 3000ms" == "timeout after 5120ms". */
    fun fingerprint(message: String): String =
        message.lowercase()
            .replace(volatileToken, "#")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(120)

    private fun severityWeight(s: Severity): Int = when (s) {
        Severity.INFO -> 2
        Severity.WARN -> 18
        Severity.ERROR -> 45
        Severity.CRITICAL -> 80
    }

    /**
     * Cluster [events] into incidents. [nowMinute] is the room clock so
     * recency scoring is deterministic and testable.
     */
    fun triage(events: List<LogEvent>, nowMinute: Long): List<Incident> {
        if (events.isEmpty()) return emptyList()
        return events
            .groupBy { fingerprint(it.message) }
            .map { (fp, group) ->
                val worst = group.maxByOrNull { it.severity.ordinal }!!.severity
                val last = group.maxOf { it.epochMinute }
                val ageMinutes = (nowMinute - last).coerceAtLeast(0)
                // Volume matters, but with diminishing returns past ~20 repeats.
                val volumeBonus = minOf(20, group.size)
                val recencyBonus = when {
                    ageMinutes <= 5 -> 12
                    ageMinutes <= 30 -> 6
                    ageMinutes <= 120 -> 2
                    else -> 0
                }
                val spreadBonus = if (group.map { it.sourceAgentId }.distinct().size > 1) 8 else 0
                val score = (severityWeight(worst) + volumeBonus + recencyBonus + spreadBonus)
                    .coerceIn(0, 100)
                Incident(
                    fingerprint = fp,
                    representative = group.maxByOrNull { it.epochMinute }!!,
                    count = group.size,
                    worstSeverity = worst,
                    firstSeenMinute = group.minOf { it.epochMinute },
                    lastSeenMinute = last,
                    sources = group.map { it.sourceAgentId }.toSet(),
                    score = score,
                )
            }
            .sortedWith(compareByDescending<Incident> { it.score }.thenByDescending { it.lastSeenMinute })
    }

    /** Incidents that should interrupt the operator, worst first. */
    fun escalations(events: List<LogEvent>, nowMinute: Long, threshold: Int = 60): List<Incident> =
        triage(events, nowMinute).filter { it.score >= threshold }
}
