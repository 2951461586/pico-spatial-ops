package com.lizi.spatialops.domain

/**
 * Operator state for triaged incidents: acknowledge / silence.
 *
 * [LogTriage] is stateless — every tick it re-clusters the raw stream from
 * scratch. This desk is the memory on top of it: what the operator has
 * already seen and chosen not to be interrupted by again. Entries are
 * keyed by incident fingerprint, so repeats of the same failure keep the
 * state the operator gave the cluster, not each individual log line.
 *
 * State machine (all times are room-clock minutes, passed in by callers so
 * transitions stay deterministic and testable):
 *
 * ```
 * FIRING       --acknowledge-->            ACKNOWLEDGED
 * FIRING       --silence(d minutes)-->     SILENCED (until now + d)
 * ACKNOWLEDGED --silence(d minutes)-->     SILENCED
 * SILENCED     --acknowledge-->            ACKNOWLEDGED (silence cleared)
 * ACKNOWLEDGED --severity escalates-->     FIRING (derived, see [statusOf])
 * SILENCED     --clock reaches expiry-->   FIRING (derived, see [statusOf])
 * any state    --reopen-->                 FIRING (entry forgotten)
 * ```
 *
 * Two deliberate choices:
 * - Repeats alone never re-fire an acknowledged incident; the label just
 *   reports how many new repeats arrived since the ack. A severity
 *   escalation does re-fire: acking an ERROR must not mute the CRITICAL
 *   it later turns into.
 * - Silence holds until expiry even if the incident grows or worsens.
 *   Silencing is the operator saying "do not interrupt me about this
 *   until T", and second-guessing that would make the button untrustworthy.
 */
class IncidentDesk {

    enum class Status { FIRING, ACKNOWLEDGED, SILENCED }

    data class Entry(
        val fingerprint: String,
        val status: Status,
        /** Room minute of the last explicit operator transition. */
        val updatedAtMinute: Long,
        /** Expiry for [Status.SILENCED]; null in every other state. */
        val silencedUntilMinute: Long? = null,
        /** Incident count when acknowledged, for "+N since ack" labels. */
        val acknowledgedCount: Int = 0,
        /** Worst severity when acknowledged; escalation past it re-fires. */
        val acknowledgedSeverity: Severity? = null,
    )

    data class Summary(
        val firing: Int,
        val acknowledged: Int,
        val silenced: Int,
        /** Firing incidents at/above the escalation threshold. */
        val needAttention: Int,
    )

    private val entries = mutableMapOf<String, Entry>()

    fun entry(fingerprint: String): Entry? = entries[fingerprint]

    /**
     * Effective status of [incident] at [nowMinute], applying the derived
     * transitions (silence expiry, ack escalation) on top of the stored
     * entry. Unknown incidents are [Status.FIRING].
     */
    fun statusOf(incident: LogTriage.Incident, nowMinute: Long): Status {
        val entry = entries[incident.fingerprint] ?: return Status.FIRING
        return when (entry.status) {
            Status.FIRING -> Status.FIRING
            Status.SILENCED ->
                if (entry.silencedUntilMinute != null &&
                    nowMinute >= entry.silencedUntilMinute
                ) {
                    Status.FIRING
                } else {
                    Status.SILENCED
                }
            Status.ACKNOWLEDGED -> {
                val acked = entry.acknowledgedSeverity
                if (acked != null && incident.worstSeverity.ordinal > acked.ordinal) {
                    Status.FIRING
                } else {
                    Status.ACKNOWLEDGED
                }
            }
        }
    }

    /** Acknowledge [incident] at its current count/severity. Re-acking refreshes both. */
    fun acknowledge(incident: LogTriage.Incident, nowMinute: Long): Entry {
        val entry = Entry(
            fingerprint = incident.fingerprint,
            status = Status.ACKNOWLEDGED,
            updatedAtMinute = nowMinute,
            acknowledgedCount = incident.count,
            acknowledgedSeverity = incident.worstSeverity,
        )
        entries[incident.fingerprint] = entry
        return entry
    }

    /** Silence [incident] for [durationMinutes] from [nowMinute]. */
    fun silence(
        incident: LogTriage.Incident,
        nowMinute: Long,
        durationMinutes: Long,
    ): Entry {
        require(durationMinutes > 0) { "silence duration must be positive" }
        val entry = Entry(
            fingerprint = incident.fingerprint,
            status = Status.SILENCED,
            updatedAtMinute = nowMinute,
            silencedUntilMinute = nowMinute + durationMinutes,
            acknowledgedCount = incident.count,
            acknowledgedSeverity = incident.worstSeverity,
        )
        entries[incident.fingerprint] = entry
        return entry
    }

    /** Forget any operator state for [fingerprint]; it fires again. */
    fun reopen(fingerprint: String): Boolean = entries.remove(fingerprint) != null

    /**
     * Drop entries whose fingerprint no longer appears in the stream, so a
     * long-running room does not accumulate state for dead incidents (and a
     * fingerprint that returns much later starts fresh, as FIRING).
     */
    fun prune(activeFingerprints: Set<String>) {
        entries.keys.retainAll(activeFingerprints)
    }

    /** Firing incidents at/above [threshold], worst first (input order kept). */
    fun needsAttention(
        incidents: List<LogTriage.Incident>,
        nowMinute: Long,
        threshold: Int = 60,
    ): List<LogTriage.Incident> = incidents.filter {
        it.score >= threshold && statusOf(it, nowMinute) == Status.FIRING
    }

    fun summary(
        incidents: List<LogTriage.Incident>,
        nowMinute: Long,
        threshold: Int = 60,
    ): Summary {
        var firing = 0
        var acknowledged = 0
        var silenced = 0
        var needAttention = 0
        for (incident in incidents) {
            when (statusOf(incident, nowMinute)) {
                Status.FIRING -> {
                    firing++
                    if (incident.score >= threshold) needAttention++
                }
                Status.ACKNOWLEDGED -> acknowledged++
                Status.SILENCED -> silenced++
            }
        }
        return Summary(firing, acknowledged, silenced, needAttention)
    }

    /** Short operator-facing label for an incident card. */
    fun statusLabel(incident: LogTriage.Incident, nowMinute: Long): String {
        val entry = entries[incident.fingerprint]
        return when (statusOf(incident, nowMinute)) {
            Status.FIRING -> when {
                entry?.status == Status.SILENCED -> "FIRING · silence expired"
                entry?.status == Status.ACKNOWLEDGED -> "FIRING · escalated since ack"
                else -> "FIRING"
            }
            Status.ACKNOWLEDGED -> {
                val sinceAck = incident.count - (entry?.acknowledgedCount ?: incident.count)
                if (sinceAck > 0) "ACKED · +$sinceAck since ack" else "ACKED"
            }
            Status.SILENCED -> {
                val left = (entry?.silencedUntilMinute ?: nowMinute) - nowMinute
                "SILENCED · ${left.coerceAtLeast(0)}m left"
            }
        }
    }
}
