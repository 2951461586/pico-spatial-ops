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

    /** Score one already-clustered group; shared by batch and incremental paths. */
    private fun incident(
        fingerprint: String,
        representative: LogEvent,
        count: Int,
        worstSeverity: Severity,
        firstSeenMinute: Long,
        lastSeenMinute: Long,
        sources: Set<String>,
        nowMinute: Long,
    ): Incident {
        val ageMinutes = (nowMinute - lastSeenMinute).coerceAtLeast(0)
        // Volume matters, but with diminishing returns past ~20 repeats.
        val volumeBonus = minOf(20, count)
        val recencyBonus = when {
            ageMinutes <= 5 -> 12
            ageMinutes <= 30 -> 6
            ageMinutes <= 120 -> 2
            else -> 0
        }
        val spreadBonus = if (sources.size > 1) 8 else 0
        val score = (severityWeight(worstSeverity) + volumeBonus + recencyBonus + spreadBonus)
            .coerceIn(0, 100)
        return Incident(
            fingerprint = fingerprint,
            representative = representative,
            count = count,
            worstSeverity = worstSeverity,
            firstSeenMinute = firstSeenMinute,
            lastSeenMinute = lastSeenMinute,
            sources = sources,
            score = score,
        )
    }

    private val incidentOrder: Comparator<Incident> =
        compareByDescending<Incident> { it.score }.thenByDescending { it.lastSeenMinute }

    /**
     * Cluster [events] into incidents. [nowMinute] is the room clock so
     * recency scoring is deterministic and testable.
     */
    fun triage(events: List<LogEvent>, nowMinute: Long): List<Incident> {
        if (events.isEmpty()) return emptyList()
        return events
            .groupBy { fingerprint(it.message) }
            .map { (fp, group) ->
                incident(
                    fingerprint = fp,
                    representative = group.maxByOrNull { it.epochMinute }!!,
                    count = group.size,
                    worstSeverity = group.maxByOrNull { it.severity.ordinal }!!.severity,
                    firstSeenMinute = group.minOf { it.epochMinute },
                    lastSeenMinute = group.maxOf { it.epochMinute },
                    sources = group.map { it.sourceAgentId }.toSet(),
                    nowMinute = nowMinute,
                )
            }
            .sortedWith(incidentOrder)
    }

    /** Incidents that should interrupt the operator, worst first. */
    fun escalations(events: List<LogEvent>, nowMinute: Long, threshold: Int = 60): List<Incident> =
        triage(events, nowMinute).filter { it.score >= threshold }

    /** Incident cards composed per window page before "show more". */
    const val DEFAULT_PAGE_SIZE: Int = 20

    /**
     * One virtualised slice of the incident list. The window composes only
     * [items] (keyed by fingerprint in its LazyColumn) instead of every
     * cluster a log storm can produce; [nextOffset] feeds the next page.
     */
    data class IncidentPage(
        val items: List<Incident>,
        /** Clamped start index into the full list. */
        val offset: Int,
        val total: Int,
        val limit: Int,
    ) {
        val hasMore: Boolean get() = offset + items.size < total
        val nextOffset: Int get() = offset + items.size
        /** Human "showing X of Y" numerator: items visible through this page. */
        val shownThrough: Int get() = offset + items.size
    }

    /** Page [incidents] for display; [offset] is clamped, [limit] must be positive. */
    fun page(
        incidents: List<Incident>,
        offset: Int = 0,
        limit: Int = DEFAULT_PAGE_SIZE,
    ): IncidentPage {
        require(limit > 0) { "page limit must be positive, was $limit" }
        val start = offset.coerceIn(0, incidents.size)
        val end = minOf(incidents.size, start + limit)
        return IncidentPage(
            items = incidents.subList(start, end).toList(),
            offset = start,
            total = incidents.size,
            limit = limit,
        )
    }

    /**
     * Incremental clustering for a stream that mostly appends.
     *
     * The incident window polls every couple of seconds and re-runs triage
     * on every search keystroke; batch [triage] re-fingerprints (regex over
     * every message) and re-groups the whole stream each time. This index
     * instead diffs the incoming slice against the previous one by event
     * value (with multiplicity, so duplicate lines still count), computes
     * a fingerprint only for lines it has never seen, and touches only the
     * clusters those lines belong to. Removals — the store's ring buffer
     * evicting old lines, a filter narrowing, a scenario re-seed replacing
     * the stream — shrink or drop their clusters the same way, so the
     * result always equals batch [triage] of the latest slice, including
     * representative and ordering ties (broken by position in that slice).
     *
     * Scoring still runs per cluster on every [update], because recency
     * depends on the room clock; that is O(clusters) of plain arithmetic,
     * not O(lines) of regex. [lastStats] reports what the last update
     * actually had to do, so the window can show the saving honestly.
     */
    class IncrementalIndex {

        /** Work the most recent [update] performed. */
        data class UpdateStats(
            val addedLines: Int = 0,
            val removedLines: Int = 0,
            /** Clusters whose membership changed; untouched clusters were not rebuilt. */
            val clustersTouched: Int = 0,
            val clustersTotal: Int = 0,
            val linesTotal: Int = 0,
            /** Regex fingerprints computed; zero when every line was already known. */
            val fingerprintsComputed: Int = 0,
        )

        var lastStats: UpdateStats = UpdateStats()
            private set

        /** Lines in the latest slice, duplicates included. */
        val lineCount: Int get() = current.values.sum()

        val clusterCount: Int get() = clusters.size

        // Latest slice as event -> multiplicity, plus each known event's
        // fingerprint and first position in that slice (tie-breaking).
        private val current = LinkedHashMap<LogEvent, Int>()
        private val fingerprintOf = HashMap<LogEvent, String>()
        private val orderOf = HashMap<LogEvent, Int>()
        // Fingerprint -> (event -> multiplicity) for lines in the slice.
        private val clusters = LinkedHashMap<String, LinkedHashMap<LogEvent, Int>>()

        /** Forget the stream; the next [update] rebuilds from scratch. */
        fun reset() {
            current.clear()
            fingerprintOf.clear()
            orderOf.clear()
            clusters.clear()
            lastStats = UpdateStats()
        }

        /**
         * Fold [events] (the new full slice, e.g. after filtering) into the
         * index and return its incidents, worst first — the same list
         * batch [triage] would return for this slice.
         */
        fun update(events: List<LogEvent>, nowMinute: Long): List<Incident> {
            val incoming = LinkedHashMap<LogEvent, Int>()
            for ((position, event) in events.withIndex()) {
                // First occurrence wins, matching batch group order; positions
                // are refreshed every update so ties follow the latest slice.
                if (event !in incoming) orderOf[event] = position
                incoming[event] = (incoming[event] ?: 0) + 1
            }
            val touched = mutableSetOf<String>()
            var added = 0
            var removed = 0
            var fingerprintsComputed = 0

            // Shrink/drop lines that left the slice (eviction, filter, re-seed).
            for ((event, oldCount) in current.entries.toList()) {
                val newCount = incoming[event] ?: 0
                if (newCount >= oldCount) continue
                removed += oldCount - newCount
                val fp = fingerprintOf.getValue(event)
                touched += fp
                adjustCluster(fp, event, newCount)
                if (newCount == 0) {
                    current.remove(event)
                    fingerprintOf.remove(event)
                    orderOf.remove(event)
                } else {
                    current[event] = newCount
                }
            }
            // Grow/add lines that entered it; only these need fingerprinting.
            for ((event, newCount) in incoming) {
                val oldCount = current[event] ?: 0
                if (newCount <= oldCount) continue
                added += newCount - oldCount
                val fp = fingerprintOf[event] ?: fingerprint(event.message).also {
                    fingerprintsComputed++
                    fingerprintOf[event] = it
                }
                touched += fp
                adjustCluster(fp, event, newCount)
                current[event] = newCount
            }
            // Drop clusters emptied by removals.
            val iterator = clusters.entries.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().value.isEmpty()) iterator.remove()
            }

            lastStats = UpdateStats(
                addedLines = added,
                removedLines = removed,
                clustersTouched = touched.size,
                clustersTotal = clusters.size,
                linesTotal = lineCount,
                fingerprintsComputed = fingerprintsComputed,
            )
            return incidents(nowMinute)
        }

        /** Incidents for the current slice at [nowMinute], worst first. */
        fun incidents(nowMinute: Long): List<Incident> =
            clusters.entries
                .map { (fp, members) ->
                    val events = members.keys
                    // Sources in first-appearance order, like batch triage.
                    val sources = events
                        .groupBy { it.sourceAgentId }
                        .entries
                        .sortedBy { (_, fromSource) ->
                            fromSource.minOf { orderOf[it] ?: Int.MAX_VALUE }
                        }
                        .map { it.key }
                        .toCollection(LinkedHashSet())
                    val built = incident(
                        fingerprint = fp,
                        // Newest line; ties go to the earliest in the slice,
                        // matching batch maxByOrNull over the input order.
                        representative = events.maxWithOrNull(
                            compareBy<LogEvent> { it.epochMinute }
                                .thenByDescending { orderOf[it] ?: Int.MAX_VALUE },
                        )!!,
                        count = members.values.sum(),
                        worstSeverity = events.maxByOrNull { it.severity.ordinal }!!.severity,
                        firstSeenMinute = events.minOf { it.epochMinute },
                        lastSeenMinute = events.maxOf { it.epochMinute },
                        sources = sources,
                        nowMinute = nowMinute,
                    )
                    built to events.minOf { orderOf[it] ?: Int.MAX_VALUE }
                }
                // Tertiary key replicates batch triage's stable-sort order:
                // clusters first seen earlier in the slice stay ahead on ties.
                .sortedWith(
                    compareByDescending<Pair<Incident, Int>> { it.first.score }
                        .thenByDescending { it.first.lastSeenMinute }
                        .thenBy { it.second },
                )
                .map { it.first }

        private fun adjustCluster(fingerprint: String, event: LogEvent, newCount: Int) {
            val members = clusters.getOrPut(fingerprint) { LinkedHashMap() }
            if (newCount == 0) members.remove(event) else members[event] = newCount
        }
    }
}
