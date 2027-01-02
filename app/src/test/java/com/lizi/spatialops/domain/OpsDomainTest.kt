package com.lizi.spatialops.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuotaEngineTest {

    private fun pool(
        used: Long,
        total: Long = 1_000_000,
        burn: Double = 100_000.0,
        resetsInDays: Int? = 20,
    ) = QuotaPool("p", "Provider", "tokens", total, used, burn, resetsInDays)

    @Test
    fun `exhausted pool is flagged with zero safety`() {
        val forecast = QuotaEngine.forecast(pool(used = 1_000_000))
        assertEquals(QuotaEngine.Health.EXHAUSTED, forecast.health)
        assertEquals(0, forecast.safetyScore)
        assertFalse(forecast.survivesToReset)
    }

    @Test
    fun `pool that dies before reset is at risk`() {
        // 100k left, burning 100k/day, reset in 20 days -> dies tomorrow.
        val forecast = QuotaEngine.forecast(pool(used = 900_000))
        assertEquals(1.0, forecast.daysUntilExhaustion, 0.001)
        assertFalse(forecast.survivesToReset)
        assertEquals(QuotaEngine.Health.AT_RISK, forecast.health)
    }

    @Test
    fun `idle pool never exhausts`() {
        val forecast = QuotaEngine.forecast(pool(used = 10_000, burn = 0.0))
        assertTrue(forecast.daysUntilExhaustion.isInfinite())
        assertTrue(forecast.survivesToReset)
        assertEquals(QuotaEngine.Health.HEALTHY, forecast.health)
    }

    @Test
    fun `urgency ranking puts the dying pool first`() {
        val ranked = QuotaEngine.rankByUrgency(
            listOf(pool(used = 100_000), pool(used = 950_000), pool(used = 500_000))
        )
        assertEquals(950_000L, ranked.first().pool.usedUnits)
        assertEquals(100_000L, ranked.last().pool.usedUnits)
    }

    @Test
    fun `canAfford keeps a reserve`() {
        val p = pool(used = 900_000) // 100k left, 5% reserve = 50k
        assertTrue(QuotaEngine.canAfford(p, 40_000))
        assertFalse(QuotaEngine.canAfford(p, 60_000))
    }

    @Test
    fun `extra burn pulls exhaustion earlier`() {
        val p = pool(used = 0, burn = 50_000.0) // 20 days at current burn
        // Doubling burn halves lifetime: 10 days earlier.
        assertEquals(10, QuotaEngine.exhaustionShiftDays(p, 50_000.0))
        assertEquals(0, QuotaEngine.exhaustionShiftDays(p, 0.0))
    }

    @Test
    fun `healthy pool raises no alert`() {
        // 10% used, 9 days left, reset in 5 days: no threshold trips.
        val alert = QuotaEngine.alert(pool(used = 100_000, resetsInDays = 5))
        assertEquals(QuotaEngine.AlertLevel.NONE, alert.level)
        assertTrue(alert.reasons.isEmpty())
    }

    @Test
    fun `used ratio crosses warning then critical thresholds`() {
        // Slow burn keeps the days-left signal quiet; only the ratio speaks.
        val warning = QuotaEngine.alert(pool(used = 850_000, burn = 1_000.0, resetsInDays = null))
        assertEquals(QuotaEngine.AlertLevel.WARNING, warning.level)
        assertTrue(warning.reasons.any { it.contains("85% used") })
        val critical = QuotaEngine.alert(pool(used = 960_000, burn = 1_000.0, resetsInDays = null))
        assertEquals(QuotaEngine.AlertLevel.CRITICAL, critical.level)
    }

    @Test
    fun `fast burn alerts on days left even at low usage`() {
        // Half used but burning 400k/day: 1.25 days left, reset far away.
        val alert = QuotaEngine.alert(pool(used = 500_000, burn = 400_000.0, resetsInDays = 20))
        assertEquals(QuotaEngine.AlertLevel.WARNING, alert.level)
        assertTrue(alert.reasons.any { it.contains("dies before reset") })
        // Under one day left is critical regardless of the ratio.
        val critical = QuotaEngine.alert(pool(used = 500_000, burn = 900_000.0, resetsInDays = null))
        assertEquals(QuotaEngine.AlertLevel.CRITICAL, critical.level)
    }

    @Test
    fun `exhausted pool is a critical alert and custom thresholds apply`() {
        assertEquals(
            QuotaEngine.AlertLevel.CRITICAL,
            QuotaEngine.alert(pool(used = 1_000_000)).level,
        )
        val strict = QuotaEngine.AlertThresholds(warningUsedRatio = 0.50, criticalUsedRatio = 0.75)
        val alert = QuotaEngine.alert(pool(used = 600_000, burn = 1_000.0, resetsInDays = null), strict)
        assertEquals(QuotaEngine.AlertLevel.WARNING, alert.level)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `inverted thresholds are rejected`() {
        QuotaEngine.AlertThresholds(warningUsedRatio = 0.95, criticalUsedRatio = 0.80)
    }

    @Test
    fun `alerts list keeps only pools needing attention, critical first`() {
        val pools = listOf(
            pool(used = 100_000, resetsInDays = 5).copy(id = "ok"),
            pool(used = 850_000, burn = 1_000.0, resetsInDays = null).copy(id = "warn"),
            pool(used = 1_000_000).copy(id = "dead"),
        )
        val alerts = QuotaEngine.alerts(pools)
        assertEquals(listOf("dead", "warn"), alerts.map { it.poolId })
    }

    @Test
    fun `countdown label formats days, hours and minutes`() {
        // 550k left at 100k/day = 5.5 days.
        assertEquals(
            "5d 12h to exhaustion",
            QuotaEngine.countdownLabel(QuotaEngine.forecast(pool(used = 450_000))),
        )
        // 25k left at 100k/day = 6 hours.
        assertEquals(
            "6h 0m to exhaustion",
            QuotaEngine.countdownLabel(QuotaEngine.forecast(pool(used = 975_000))),
        )
        // 1k left at 100k/day = 14.4 minutes, rounded to 14m.
        assertEquals(
            "14m to exhaustion",
            QuotaEngine.countdownLabel(QuotaEngine.forecast(pool(used = 999_000))),
        )
        assertEquals(
            "no burn — no exhaustion forecast",
            QuotaEngine.countdownLabel(QuotaEngine.forecast(pool(used = 10_000, burn = 0.0))),
        )
        assertEquals(
            "exhausted now",
            QuotaEngine.countdownLabel(QuotaEngine.forecast(pool(used = 1_000_000))),
        )
    }

    @Test
    fun `what-if baseline changes nothing and never mutates the pool`() {
        val p = pool(used = 500_000) // 5 days left at 100k/day
        val sim = QuotaEngine.simulate(p)
        assertEquals(5.0, sim.baseline.daysUntilExhaustion, 0.001)
        assertEquals(5.0, sim.projected.daysUntilExhaustion, 0.001)
        assertEquals(0.0, sim.daysLost!!, 0.001)
        assertTrue(sim.verdict.contains("baseline"))
        assertEquals(500_000L, p.usedUnits)
    }

    @Test
    fun `what-if doubling burn halves lifetime, halving doubles it`() {
        val p = pool(used = 500_000, resetsInDays = null)
        val doubled = QuotaEngine.simulate(p, QuotaEngine.WhatIfScenario(burnMultiplier = 2.0))
        assertEquals(2.5, doubled.projected.daysUntilExhaustion, 0.001)
        assertEquals(2.5, doubled.daysLost!!, 0.001)
        assertTrue(doubled.verdict.contains("loses 2.5d"))
        val throttled = QuotaEngine.simulate(p, QuotaEngine.WhatIfScenario(burnMultiplier = 0.5))
        assertEquals(10.0, throttled.projected.daysUntilExhaustion, 0.001)
        assertEquals(-5.0, throttled.daysLost!!, 0.001)
        assertTrue(throttled.verdict.contains("gains 5.0d"))
    }

    @Test
    fun `what-if throttle can rescue a pool that dies before reset`() {
        // 400k left at 100k/day dies in 4d, reset in 6d; half burn lasts 8d.
        val p = pool(used = 600_000, resetsInDays = 6)
        val sim = QuotaEngine.simulate(p, QuotaEngine.WhatIfScenario(burnMultiplier = 0.5))
        assertFalse(sim.baseline.survivesToReset)
        assertTrue(sim.projected.survivesToReset)
        assertTrue(sim.verdict.contains("now survives to reset"))
    }

    @Test
    fun `what-if one-off spend and extra burn compose, clamped at exhaustion`() {
        val p = pool(used = 500_000, resetsInDays = null)
        // Spend 100k now, then burn 200k/day: 400k left lasts 2 days.
        val sim = QuotaEngine.simulate(
            p,
            QuotaEngine.WhatIfScenario(extraBurnPerDay = 100_000.0, oneOffUnits = 100_000),
        )
        assertEquals(2.0, sim.projected.daysUntilExhaustion, 0.001)
        // Overspending the pool exhausts it, never overdraws.
        val drained = QuotaEngine.simulate(
            p,
            QuotaEngine.WhatIfScenario(oneOffUnits = 999_000_000),
        )
        assertEquals(QuotaEngine.Health.EXHAUSTED, drained.projected.health)
        assertEquals(QuotaEngine.AlertLevel.CRITICAL, drained.projectedAlert.level)
        assertTrue(drained.verdict.contains("exhausts the pool immediately"))
    }

    @Test
    fun `what-if shedding all load idles the pool with no finite delta`() {
        val p = pool(used = 500_000)
        val sim = QuotaEngine.simulate(
            p,
            QuotaEngine.WhatIfScenario(extraBurnPerDay = -500_000.0),
        )
        assertTrue(sim.projected.daysUntilExhaustion.isInfinite())
        assertNull(sim.daysLost)
        assertTrue(sim.verdict.contains("never exhausts"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `what-if rejects a negative burn multiplier`() {
        QuotaEngine.WhatIfScenario(burnMultiplier = -1.0)
    }

    @Test
    fun `what-if presets are throttle-first and scale the one-off to remaining`() {
        val p = pool(used = 600_000) // 400k remaining
        val presets = QuotaEngine.whatIfPresets(p)
        assertEquals(4, presets.size)
        assertTrue(presets.first().first.contains("Throttle"))
        assertEquals(100_000L, presets.last().second.oneOffUnits)
        // Every preset is runnable as-is.
        presets.forEach { (_, scenario) -> QuotaEngine.simulate(p, scenario) }
    }
}

class LogTriageTest {

    private fun log(id: Long, minute: Long, agent: String, sev: Severity, msg: String) =
        LogEvent(id, minute, agent, sev, msg)

    @Test
    fun `fingerprint strips volatile numbers and ids`() {
        assertEquals(
            LogTriage.fingerprint("provider timeout after 30000ms on attempt 1"),
            LogTriage.fingerprint("provider timeout after 51200ms on attempt 3"),
        )
    }

    @Test
    fun `repeats collapse into one incident`() {
        val events = listOf(
            log(1, 100, "a", Severity.ERROR, "provider timeout after 30000ms"),
            log(2, 101, "b", Severity.ERROR, "provider timeout after 41000ms"),
            log(3, 102, "a", Severity.INFO, "task done in 12s"),
        )
        val incidents = LogTriage.triage(events, nowMinute = 103)
        assertEquals(2, incidents.size)
        val timeout = incidents.first()
        assertEquals(2, timeout.count)
        assertEquals(setOf("a", "b"), timeout.sources)
        assertEquals(Severity.ERROR, timeout.worstSeverity)
    }

    @Test
    fun `critical recent incident escalates, stale info does not`() {
        val events = listOf(
            log(1, 10, "a", Severity.INFO, "digest published"),
            log(2, 99, "ops", Severity.CRITICAL, "quota pool x forecast exhaustion before reset"),
        )
        val escalations = LogTriage.escalations(events, nowMinute = 100)
        assertEquals(1, escalations.size)
        assertEquals(Severity.CRITICAL, escalations.first().worstSeverity)
    }

    private fun filterFixture() = listOf(
        log(1, 100, "coder-1", Severity.INFO, "task finished in 12s"),
        log(2, 101, "coder-1", Severity.ERROR, "provider timeout after 30000ms"),
        log(3, 102, "ops-1", Severity.WARN, "retry budget at 2 of 3"),
        log(4, 103, "ops-1", Severity.CRITICAL, "quota pool frontier-b forecast exhaustion"),
    )

    @Test
    fun `blank filter passes everything in order`() {
        val events = filterFixture()
        assertEquals(events, LogTriage.filter(events, LogTriage.LogFilter()))
        assertEquals(events, LogTriage.filter(events, LogTriage.LogFilter(query = "  ")))
        assertFalse(LogTriage.LogFilter().isActive)
    }

    @Test
    fun `search tokens are ANDed across message, source and level`() {
        val events = filterFixture()
        // Message token + source token, case-insensitive.
        assertEquals(
            listOf(2L),
            LogTriage.filter(events, LogTriage.LogFilter(query = "TIMEOUT coder-1")).map { it.id },
        )
        // Level name is searchable too.
        assertEquals(
            listOf(4L),
            LogTriage.filter(events, LogTriage.LogFilter(query = "critical quota")).map { it.id },
        )
        // One unmatched token kills the match.
        assertTrue(
            LogTriage.filter(events, LogTriage.LogFilter(query = "timeout ops-1")).isEmpty(),
        )
    }

    @Test
    fun `minimum severity is inclusive and combines with search`() {
        val events = filterFixture()
        assertEquals(
            listOf(2L, 3L, 4L),
            LogTriage.filter(
                events,
                LogTriage.LogFilter(minimumSeverity = Severity.WARN),
            ).map { it.id },
        )
        assertEquals(
            listOf(4L),
            LogTriage.filter(
                events,
                LogTriage.LogFilter(query = "ops-1", minimumSeverity = Severity.ERROR),
            ).map { it.id },
        )
        assertTrue(LogTriage.LogFilter(minimumSeverity = Severity.WARN).isActive)
    }

    @Test
    fun `severity counts are zero-filled for every level`() {
        val counts = LogTriage.severityCounts(filterFixture())
        assertEquals(
            mapOf(
                Severity.INFO to 1,
                Severity.WARN to 1,
                Severity.ERROR to 1,
                Severity.CRITICAL to 1,
            ),
            counts,
        )
        assertEquals(0, LogTriage.severityCounts(emptyList())[Severity.ERROR])
    }

    @Test
    fun `filtering before triage keeps counts honest`() {
        // Two timeouts, but only one survives the source search, so the
        // incident must report x1 rather than the unfiltered x2.
        val events = listOf(
            log(1, 100, "coder-1", Severity.ERROR, "provider timeout after 30000ms"),
            log(2, 101, "coder-2", Severity.ERROR, "provider timeout after 41000ms"),
        )
        val incidents = LogTriage.triage(
            LogTriage.filter(events, LogTriage.LogFilter(query = "coder-1")),
            nowMinute = 102,
        )
        assertEquals(1, incidents.size)
        assertEquals(1, incidents.first().count)
    }

    @Test
    fun `empty stream triages to nothing`() {
        assertTrue(LogTriage.triage(emptyList(), nowMinute = 0).isEmpty())
    }
}

class AgentRouterTest {

    private fun snapshot(): OpsSnapshot = SeedData.initialSnapshot()

    @Test
    fun `code task routes to a free capable agent, never the offline one`() {
        val task = OpsTask("t1", "review", Capability.CODE, estimatedUnits = 10_000)
        val decision = AgentRouter.route(task, snapshot())
        assertNotNull(decision.agent)
        assertTrue(decision.agent!!.id != "coder-3")
        assertTrue(Capability.CODE in decision.agent!!.capabilities)
        assertTrue(decision.reasons.isNotEmpty())
    }

    @Test
    fun `media task can use the degraded studio but pays the penalty`() {
        val task = OpsTask("t2", "render", Capability.MEDIA, estimatedUnits = 100)
        val decision = AgentRouter.route(task, snapshot())
        assertEquals("studio-1", decision.agent?.id)
        assertTrue(decision.reasons.any { it.contains("degraded") })
    }

    @Test
    fun `task nobody can afford routes nowhere with a reason`() {
        val task = OpsTask("t3", "huge", Capability.CODE, estimatedUnits = 999_000_000)
        val decision = AgentRouter.route(task, snapshot())
        assertNull(decision.agent)
        assertTrue(decision.reasons.isNotEmpty())
    }

    @Test
    fun `batch routing reserves slots`() {
        // coder-1 has 1 free slot, coder-2 has 2, coder-3 is offline:
        // at most 3 code tasks can be placed from one batch.
        val tasks = (1..5).map {
            OpsTask("b$it", "batch $it", Capability.CODE, estimatedUnits = 1_000, priority = it)
        }
        val decisions = AgentRouter.routeBatch(tasks, snapshot())
        assertEquals(3, decisions.count { it.agent != null })
        assertEquals(2, decisions.count { it.agent == null })
    }
}

class OpsStoreTest {

    @Test
    fun `same seed reproduces the same room history`() {
        val a = OpsStore(seed = 7)
        val b = OpsStore(seed = 7)
        repeat(30) { a.advance(); b.advance() }
        assertEquals(a.snapshot, b.snapshot)
    }

    @Test
    fun `quota never overdraws and logs stay capped`() {
        val store = OpsStore(seed = 3)
        repeat(500) { store.advance() }
        assertTrue(store.snapshot.quotas.all { it.usedUnits <= it.totalUnits })
        assertTrue(store.snapshot.logs.size <= OpsStore.MAX_LOG_LINES)
        assertEquals(500L, store.snapshot.tick)
    }

    @Test
    fun `seed fleet has a dying pool for the demo narrative`() {
        val forecasts = QuotaEngine.rankByUrgency(SeedData.initialSnapshot().quotas)
        assertEquals("frontier-b", forecasts.first().pool.id)
        assertFalse(forecasts.first().survivesToReset)
    }
}

class RoutingExplanationTest {

    private fun snapshot(): OpsSnapshot = SeedData.initialSnapshot()

    @Test
    fun `explanation ranks legal candidates and names every rejection`() {
        val task = OpsTask("t1", "review", Capability.CODE, estimatedUnits = 10_000)
        val why = AgentRouter.explain(task, snapshot())
        // Only coder-1 and coder-2 can legally take a code task in the seed.
        assertEquals(setOf("coder-1", "coder-2"), why.ranked.map { it.agent?.id }.toSet())
        assertTrue(why.ranked[0].score >= why.ranked[1].score)
        assertEquals(AgentRouter.route(task, snapshot()).agent?.id, why.winner?.agent?.id)
        assertNotNull(why.runnerUp)
        assertNotNull(why.margin)
        val rejected = why.rejected.associateBy { it.agentId }
        assertEquals("offline", rejected["coder-3"]?.reason)
        assertTrue(rejected["scout-1"]?.reason?.contains("no code capability") == true)
        assertTrue(rejected["studio-1"]?.reason?.contains("no code capability") == true)
        // Every agent is accounted for exactly once.
        assertEquals(snapshot().agents.size, why.ranked.size + why.rejected.size)
    }

    @Test
    fun `unaffordable task rejects on quota with the numbers shown`() {
        val task = OpsTask("t2", "huge", Capability.CODE, estimatedUnits = 999_000_000)
        val why = AgentRouter.explain(task, snapshot())
        assertTrue(why.ranked.isEmpty())
        assertNull(why.winner)
        assertNull(why.margin)
        val coder1 = why.rejected.first { it.agentId == "coder-1" }
        assertTrue(coder1.reason.contains("cannot afford"))
    }

    @Test
    fun `full agent is rejected for having no free slot`() {
        val snap = snapshot()
        val full = snap.copy(
            agents = snap.agents.map {
                if (it.id == "coder-1") it.copy(runningTasks = it.maxConcurrency) else it
            },
        )
        val task = OpsTask("t3", "review", Capability.CODE, estimatedUnits = 1_000)
        val reason = AgentRouter.rejectionReason(task, full.agent("coder-1")!!, full)
        assertTrue(reason?.contains("no free slot") == true)
        // The other coder still routes, uncontested.
        val why = AgentRouter.explain(task, full)
        assertEquals(listOf("coder-2"), why.ranked.map { it.agent?.id })
        assertNull(why.margin)
    }
}

class AgentDetailTest {

    private fun snapshot(): OpsSnapshot = SeedData.initialSnapshot()

    @Test
    fun `detail assembles pool, peers and newest logs first`() {
        val detail = AgentDetail.detail("coder-1", snapshot(), logLimit = 2)
        assertNotNull(detail)
        detail!!
        assertEquals("frontier-a", detail.pool?.id)
        assertNotNull(detail.forecast)
        // Ops Watch is the only other spender on Frontier A.
        assertEquals(listOf("ops-1"), detail.poolPeers.map { it.id })
        assertEquals(2, detail.recentLogs.size)
        assertTrue(detail.recentLogs.first().message.contains("review-2210"))
        assertTrue(
            detail.recentLogs[0].epochMinute > detail.recentLogs[1].epochMinute,
        )
        assertEquals(Severity.ERROR, detail.worstRecentSeverity)
        assertTrue(detail.headline.contains("Coder One"))
    }

    @Test
    fun `detail surfaces the dying pool alert for coder two`() {
        val detail = AgentDetail.detail("coder-2", snapshot())!!
        assertEquals("frontier-b", detail.pool?.id)
        assertEquals(QuotaEngine.Health.AT_RISK, detail.forecast?.health)
        assertEquals(QuotaEngine.AlertLevel.WARNING, detail.alert?.level)
        assertEquals(listOf("coder-3"), detail.poolPeers.map { it.id })
    }

    @Test
    fun `unknown agent has no detail and zero log limit hides logs`() {
        assertNull(AgentDetail.detail("nope", snapshot()))
        assertTrue(
            AgentDetail.detail("coder-1", snapshot(), logLimit = 0)!!
                .recentLogs.isEmpty(),
        )
    }
}

class IncidentDeskTest {

    private fun incident(
        fingerprint: String = "provider timeout after #ms",
        count: Int = 3,
        worst: Severity = Severity.ERROR,
        score: Int = 70,
    ) = LogTriage.Incident(
        fingerprint = fingerprint,
        representative = LogEvent(1, 100, "coder-1", worst, "provider timeout"),
        count = count,
        worstSeverity = worst,
        firstSeenMinute = 90,
        lastSeenMinute = 100,
        sources = setOf("coder-1"),
        score = score,
    )

    @Test
    fun `unknown incident fires and needs attention above threshold`() {
        val desk = IncidentDesk()
        val hot = incident(score = 70)
        val cold = incident(fingerprint = "digest published", score = 10)
        assertEquals(IncidentDesk.Status.FIRING, desk.statusOf(hot, nowMinute = 100))
        assertEquals(listOf(hot), desk.needsAttention(listOf(hot, cold), nowMinute = 100))
        assertEquals("FIRING", desk.statusLabel(hot, nowMinute = 100))
    }

    @Test
    fun `ack mutes repeats but counts them, escalation re-fires`() {
        val desk = IncidentDesk()
        desk.acknowledge(incident(count = 3), nowMinute = 100)
        // More repeats of the same severity: still acked, label shows growth.
        val grown = incident(count = 7)
        assertEquals(IncidentDesk.Status.ACKNOWLEDGED, desk.statusOf(grown, nowMinute = 110))
        assertEquals("ACKED · +4 since ack", desk.statusLabel(grown, nowMinute = 110))
        assertTrue(desk.needsAttention(listOf(grown), nowMinute = 110).isEmpty())
        // Same fingerprint turning CRITICAL breaks the ack.
        val escalated = incident(count = 8, worst = Severity.CRITICAL, score = 95)
        assertEquals(IncidentDesk.Status.FIRING, desk.statusOf(escalated, nowMinute = 111))
        assertEquals(
            "FIRING · escalated since ack",
            desk.statusLabel(escalated, nowMinute = 111),
        )
        // Re-acking at the new severity mutes it again.
        desk.acknowledge(escalated, nowMinute = 112)
        assertEquals(
            IncidentDesk.Status.ACKNOWLEDGED,
            desk.statusOf(escalated, nowMinute = 113),
        )
    }

    @Test
    fun `silence holds through growth and worsening until expiry`() {
        val desk = IncidentDesk()
        desk.silence(incident(), nowMinute = 100, durationMinutes = 30)
        val worse = incident(count = 50, worst = Severity.CRITICAL, score = 100)
        assertEquals(IncidentDesk.Status.SILENCED, desk.statusOf(worse, nowMinute = 129))
        assertEquals("SILENCED · 1m left", desk.statusLabel(worse, nowMinute = 129))
        assertTrue(desk.needsAttention(listOf(worse), nowMinute = 129).isEmpty())
        // Expiry minute itself fires again.
        assertEquals(IncidentDesk.Status.FIRING, desk.statusOf(worse, nowMinute = 130))
        assertEquals(
            "FIRING · silence expired",
            desk.statusLabel(worse, nowMinute = 130),
        )
    }

    @Test
    fun `silence duration must be positive`() {
        val desk = IncidentDesk()
        assertTrue(
            runCatching { desk.silence(incident(), nowMinute = 100, durationMinutes = 0) }
                .isFailure,
        )
        assertEquals(
            IncidentDesk.Status.FIRING,
            desk.statusOf(incident(), nowMinute = 100),
        )
    }

    @Test
    fun `ack clears silence, silence overrides ack, reopen forgets`() {
        val desk = IncidentDesk()
        val inc = incident()
        desk.silence(inc, nowMinute = 100, durationMinutes = 30)
        desk.acknowledge(inc, nowMinute = 105)
        assertEquals(IncidentDesk.Status.ACKNOWLEDGED, desk.statusOf(inc, nowMinute = 106))
        assertNull(desk.entry(inc.fingerprint)?.silencedUntilMinute)
        desk.silence(inc, nowMinute = 110, durationMinutes = 10)
        assertEquals(IncidentDesk.Status.SILENCED, desk.statusOf(inc, nowMinute = 111))
        assertTrue(desk.reopen(inc.fingerprint))
        assertEquals(IncidentDesk.Status.FIRING, desk.statusOf(inc, nowMinute = 111))
        assertFalse(desk.reopen(inc.fingerprint))
    }

    @Test
    fun `summary buckets every incident exactly once`() {
        val desk = IncidentDesk()
        val firing = incident(fingerprint = "a", score = 80)
        val acked = incident(fingerprint = "b", score = 90)
        val silenced = incident(fingerprint = "c", score = 95)
        val quiet = incident(fingerprint = "d", score = 5)
        desk.acknowledge(acked, nowMinute = 100)
        desk.silence(silenced, nowMinute = 100, durationMinutes = 60)
        val summary = desk.summary(listOf(firing, acked, silenced, quiet), nowMinute = 101)
        assertEquals(
            IncidentDesk.Summary(firing = 2, acknowledged = 1, silenced = 1, needAttention = 1),
            summary,
        )
    }

    @Test
    fun `prune drops dead fingerprints so a return starts fresh`() {
        val desk = IncidentDesk()
        val inc = incident()
        desk.acknowledge(inc, nowMinute = 100)
        desk.prune(setOf("some other fingerprint"))
        assertNull(desk.entry(inc.fingerprint))
        assertEquals(IncidentDesk.Status.FIRING, desk.statusOf(inc, nowMinute = 200))
    }
}

class FleetHealthTest {

    private fun agent(
        id: String,
        capabilities: Set<Capability>,
        status: AgentStatus = AgentStatus.ONLINE,
        running: Int = 1,
        max: Int = 4,
        latency: Int = 20,
        success: Double = 0.99,
    ) = AgentNode(id, id, "model", capabilities, status, running, max, latency, success, "p")

    /** Two healthy agents covering every capability between them. */
    private fun healthyAgents() = listOf(
        agent("a1", setOf(Capability.CODE, Capability.RESEARCH, Capability.MEDIA)),
        agent(
            "a2", setOf(Capability.OPS, Capability.CHAT),
            latency = 30, success = 0.98,
        ),
    )

    private fun healthyPool() =
        QuotaPool("p", "Provider", "tokens", 1_000_000, 100_000, 10_000.0, 20)

    private fun snapshot(
        agents: List<AgentNode> = healthyAgents(),
        quotas: List<QuotaPool> = listOf(healthyPool()),
        logs: List<LogEvent> = emptyList(),
    ) = OpsSnapshot(agents = agents, quotas = quotas, logs = logs, tick = 0)

    @Test
    fun `healthy fleet scores 100 with no drivers`() {
        val overview = FleetHealth.overview(snapshot(), nowMinute = 1_000)
        assertEquals(100, overview.score)
        assertEquals(FleetHealth.Grade.HEALTHY, overview.grade)
        assertTrue(overview.drivers.isEmpty())
        assertTrue(overview.headline.startsWith("Fleet healthy"))
        assertEquals(2, overview.agentsUp)
        assertEquals(6, overview.freeSlots)
        assertEquals(20, overview.medianLatencySec)
        assertTrue(overview.uncoveredCapabilities.isEmpty())
        assertEquals("p", overview.worstPoolId)
    }

    @Test
    fun `seed fleet roll-up agrees with the detail engines`() {
        val overview = FleetHealth.overview(
            SeedData.initialSnapshot(), nowMinute = SeedData.START_MINUTE,
        )
        assertEquals(5, overview.agentsUp)
        assertEquals(6, overview.agentsTotal)
        assertEquals(1, overview.agentsOffline)
        assertEquals(1, overview.agentsDegraded)
        // frontier-a and frontier-b both warn (die before reset); none critical.
        assertEquals(2, overview.poolsAlerting)
        assertEquals(0, overview.poolsCritical)
        assertEquals("frontier-b", overview.worstPoolId)
        assertTrue(overview.uncoveredCapabilities.isEmpty())
        assertTrue(overview.drivers.contains("-12 1 agent(s) offline"))
        assertFalse(overview.grade == FleetHealth.Grade.HEALTHY)
    }

    @Test
    fun `fully offline fleet is capped critical`() {
        val agents = healthyAgents().map { it.copy(status = AgentStatus.OFFLINE) }
        val overview = FleetHealth.overview(
            snapshot(agents = agents, quotas = emptyList()), nowMinute = 1_000,
        )
        assertEquals(10, overview.score)
        assertEquals(FleetHealth.Grade.CRITICAL, overview.grade)
        assertEquals(0, overview.agentsUp)
        assertEquals(0.0, overview.loadRatio, 0.001)
        assertEquals(0.0, overview.meanSuccessRate, 0.001)
        assertEquals(Capability.entries.toSet(), overview.uncoveredCapabilities.toSet())
        assertNull(overview.worstPoolId)
    }

    @Test
    fun `acked incident stops counting against the score`() {
        val logs = listOf(
            LogEvent(1, 1_000, "a1", Severity.CRITICAL, "pool forecast exhaustion"),
        )
        val snap = snapshot(logs = logs)
        val bare = FleetHealth.overview(snap, nowMinute = 1_000)
        assertEquals(1, bare.incidentsNeedingAttention)
        assertEquals(92, bare.score)

        val desk = IncidentDesk()
        desk.acknowledge(LogTriage.triage(logs, 1_000).single(), nowMinute = 1_000)
        val acked = FleetHealth.overview(snap, nowMinute = 1_000, desk = desk)
        assertEquals(0, acked.incidentsNeedingAttention)
        assertEquals(100, acked.score)
    }

    @Test
    fun `quota deductions name their drivers worst first`() {
        val critical = QuotaPool("c", "C", "tokens", 1_000_000, 960_000, 10_000.0, 20)
        val warning = QuotaPool("w", "W", "tokens", 1_000_000, 850_000, 10_000.0, 20)
        val overview = FleetHealth.overview(
            snapshot(quotas = listOf(healthyPool(), warning, critical)),
            nowMinute = 1_000,
        )
        assertEquals(1, overview.poolsCritical)
        assertEquals(2, overview.poolsAlerting)
        assertEquals(79, overview.score)
        assertEquals(FleetHealth.Grade.WATCH, overview.grade)
        assertEquals("-15 1 quota pool(s) critical", overview.drivers.first())
    }

    @Test
    fun `saturated load and weak success both deduct`() {
        val agents = healthyAgents().map {
            it.copy(runningTasks = it.maxConcurrency, successRate = 0.85)
        }
        val overview = FleetHealth.overview(snapshot(agents = agents), nowMinute = 1_000)
        assertEquals(1.0, overview.loadRatio, 0.001)
        assertEquals(0, overview.freeSlots)
        assertEquals(80, overview.score)
        assertTrue(overview.drivers.any { it.contains("fleet load 100%") })
        assertTrue(overview.drivers.any { it.contains("mean success 85%") })
    }
}

class SeedScenarioTest {

    @Test
    fun `normal scenario is calm on every axis`() {
        val snap = SeedData.scenarioSnapshot(SeedData.Scenario.NORMAL)
        assertEquals(0L, snap.tick)
        assertTrue(QuotaEngine.alerts(snap.quotas).isEmpty())
        assertTrue(snap.quotas.all { QuotaEngine.forecast(it).survivesToReset })
        assertTrue(snap.agents.none { it.status == AgentStatus.OFFLINE })
        assertTrue(snap.agents.none { it.status == AgentStatus.DEGRADED })
        assertTrue(snap.logs.none { it.severity.ordinal >= Severity.ERROR.ordinal })
    }

    @Test
    fun `quota crisis scenario puts most pools critical`() {
        val snap = SeedData.scenarioSnapshot(SeedData.Scenario.QUOTA_CRISIS)
        val alerts = QuotaEngine.alerts(snap.quotas)
        assertEquals(snap.quotas.size, alerts.size)
        assertTrue(
            alerts.count { it.level == QuotaEngine.AlertLevel.CRITICAL } >= 3,
        )
        assertTrue(snap.quotas.none { QuotaEngine.forecast(it).survivesToReset })
        // Fleet saturated: every agent still up is at full concurrency.
        assertTrue(
            snap.agents.filter { it.status != AgentStatus.OFFLINE }
                .all { it.runningTasks == it.maxConcurrency },
        )
        // A critical alarm naming every pool (the seed stream already
        // carries one), ids unique across the whole stream.
        for (pool in snap.quotas) {
            assertTrue(
                snap.logs.any {
                    it.severity == Severity.CRITICAL &&
                        it.message.contains(pool.id)
                },
            )
        }
        assertEquals(snap.logs.size, snap.logs.map { it.id }.distinct().size)
    }

    @Test
    fun `log storm collapses into a few scored incidents`() {
        val snap = SeedData.scenarioSnapshot(SeedData.Scenario.LOG_STORM)
        assertTrue(snap.logs.size >= 60)
        assertEquals(snap.logs.size, snap.logs.map { it.id }.distinct().size)
        val incidents = LogTriage.triage(snap.logs, SeedData.START_MINUTE)
        // The firehose is a handful of repeating failures, not 60 rows.
        assertTrue(incidents.size <= 12)
        assertTrue(incidents.first().count >= 10)
        assertEquals(Severity.CRITICAL, incidents.first().worstSeverity)
        assertTrue(
            LogTriage.escalations(snap.logs, SeedData.START_MINUTE).isNotEmpty(),
        )
        // Degraded agents carry the storm; quotas stay unremarkable.
        assertTrue(snap.agents.count { it.status == AgentStatus.DEGRADED } >= 2)
        assertTrue(
            QuotaEngine.alerts(snap.quotas)
                .none { it.level == QuotaEngine.AlertLevel.CRITICAL },
        )
    }

    @Test
    fun `scenarios are deterministic and keep the same fleet shape`() {
        for (scenario in SeedData.Scenario.entries) {
            val a = SeedData.scenarioSnapshot(scenario)
            val b = SeedData.scenarioSnapshot(scenario)
            assertEquals(a, b)
            // Same agents and pools in every scenario: only their state
            // changes, so windows never see a different fleet roster.
            assertEquals(
                SeedData.initialSnapshot().agents.map { it.id },
                a.agents.map { it.id },
            )
            assertEquals(
                SeedData.initialSnapshot().quotas.map { it.id },
                a.quotas.map { it.id },
            )
            assertTrue(a.quotas.all { it.usedUnits in 0..it.totalUnits })
            assertTrue(a.logs.all { it.epochMinute <= SeedData.START_MINUTE })
        }
    }

    @Test
    fun `loading a scenario resets the store and replays identically`() {
        val store = OpsStore(seed = 7)
        repeat(10) { store.advance() }
        val loaded = store.loadScenario(SeedData.Scenario.LOG_STORM)
        assertEquals(SeedData.Scenario.LOG_STORM, store.scenario)
        assertEquals(0L, loaded.tick)
        assertEquals(SeedData.scenarioSnapshot(SeedData.Scenario.LOG_STORM), loaded)

        // Same scenario loaded twice replays the same history, and new
        // log lines never reuse a seeded id.
        repeat(20) { store.advance() }
        val firstRun = store.snapshot
        store.loadScenario(SeedData.Scenario.LOG_STORM)
        repeat(20) { store.advance() }
        assertEquals(firstRun, store.snapshot)
        assertEquals(
            store.snapshot.logs.size,
            store.snapshot.logs.map { it.id }.distinct().size,
        )
    }
}

class AccessibilityTest {

    @Test
    fun `text scale cycles through every step and wraps`() {
        var settings = Accessibility.Settings()
        assertEquals(1.0, settings.textScale, 0.0)
        assertEquals("100%", settings.textScaleLabel)
        val seen = mutableListOf<Double>()
        repeat(Accessibility.TEXT_SCALES.size) {
            settings = settings.cycleTextScale()
            seen += settings.textScale
        }
        // Full cycle visits every step and lands back at 100%.
        assertEquals(Accessibility.TEXT_SCALES.toSet(), seen.toSet())
        assertEquals(1.0, settings.textScale, 0.0)
        assertEquals(19.55, Accessibility.Settings(textScale = 1.15).scaledSp(17.0), 0.001)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `off-step text scale is rejected`() {
        Accessibility.Settings(textScale = 1.07)
    }

    @Test
    fun `contrast ratio matches WCAG reference values`() {
        // Black on white is the 21:1 ceiling; identical colours are 1:1.
        assertEquals(21.0, Accessibility.contrastRatio(0xFF000000, 0xFFFFFFFF), 0.01)
        assertEquals(1.0, Accessibility.contrastRatio(0xFF4CC9F0, 0xFF4CC9F0), 0.001)
        // Order does not matter.
        assertEquals(
            Accessibility.contrastRatio(0xFF9AA7BD, 0xFF1B2230),
            Accessibility.contrastRatio(0xFF1B2230, 0xFF9AA7BD),
            0.0001,
        )
    }

    @Test
    fun `high contrast palette clears AA on every background`() {
        val palette = Accessibility.HIGH_CONTRAST_PALETTE
        for (fg in palette.foregrounds) {
            for (bg in palette.backgrounds) {
                assertTrue(
                    "fg ${fg.toString(16)} on bg ${bg.toString(16)}",
                    Accessibility.meetsAA(fg, bg),
                )
            }
        }
        assertTrue(palette.worstContrast() >= Accessibility.AA_NORMAL_TEXT)
    }

    @Test
    fun `standard palette critical pink is the known AA miss`() {
        val standard = Accessibility.STANDARD_PALETTE
        // ~4.4:1 on panel: fine for large text, under the normal-text bar.
        assertFalse(Accessibility.meetsAA(standard.critical, standard.panel))
        assertTrue(Accessibility.meetsAA(standard.critical, standard.panel, largeText = true))
        // The high-contrast palette fixes exactly this pair.
        val high = Accessibility.HIGH_CONTRAST_PALETTE
        assertTrue(Accessibility.meetsAA(high.critical, high.panel))
        assertTrue(high.worstContrast() > standard.worstContrast())
    }

    @Test
    fun `palette follows the contrast toggle`() {
        assertEquals(
            Accessibility.STANDARD_PALETTE,
            Accessibility.paletteFor(Accessibility.Settings()),
        )
        assertEquals(
            Accessibility.HIGH_CONTRAST_PALETTE,
            Accessibility.paletteFor(Accessibility.Settings().toggledContrast()),
        )
        assertFalse(Accessibility.Settings().toggledContrast().toggledContrast().highContrast)
    }

    @Test
    fun `glyphs are distinct per status and severity`() {
        // Non-colour encoding only works if no two states share a shape.
        assertEquals(
            AgentStatus.entries.size,
            AgentStatus.entries.map { Accessibility.statusGlyph(it) }.distinct().size,
        )
        assertEquals(
            Severity.entries.size,
            Severity.entries.map { Accessibility.severityGlyph(it) }.distinct().size,
        )
    }

    @Test
    fun `store holds display settings across scenario loads`() {
        val store = OpsStore(seed = 7)
        assertEquals(Accessibility.Settings(), store.accessibility)
        val big = Accessibility.Settings(textScale = 1.3, highContrast = true)
        store.updateAccessibility(big)
        // Re-seeding the room must not reset the operator's display needs.
        store.loadScenario(SeedData.Scenario.LOG_STORM)
        assertEquals(big, store.accessibility)
    }
}

class LogIndexTest {

    private fun log(id: Long, minute: Long, agent: String, sev: Severity, msg: String) =
        LogEvent(id, minute, agent, sev, msg)

    private fun stream() = listOf(
        log(1, 100, "coder-1", Severity.ERROR, "provider timeout after 30000ms"),
        log(2, 101, "coder-2", Severity.ERROR, "provider timeout after 41000ms"),
        log(3, 102, "ops-1", Severity.INFO, "task finished in 12s"),
        log(4, 103, "ops-1", Severity.CRITICAL, "quota pool frontier-b forecast exhaustion"),
        log(5, 104, "coder-1", Severity.WARN, "retry budget at 2 of 3"),
    )

    @Test
    fun `incremental index matches batch triage across appends and evictions`() {
        val index = LogTriage.IncrementalIndex()
        val all = stream()
        // Grow line by line, then evict from the front like the store's
        // ring buffer; every step must equal a from-scratch triage.
        for (end in 1..all.size) {
            val slice = all.take(end)
            assertEquals(LogTriage.triage(slice, 110), index.update(slice, 110))
        }
        for (start in 1..all.size) {
            val slice = all.drop(start)
            assertEquals(LogTriage.triage(slice, 110), index.update(slice, 110))
        }
        assertEquals(0, index.lineCount)
        assertEquals(0, index.clusterCount)
    }

    @Test
    fun `append touches only its own cluster and fingerprints only new lines`() {
        val index = LogTriage.IncrementalIndex()
        index.update(stream(), nowMinute = 110)
        val grown = stream() + log(6, 105, "coder-1", Severity.ERROR, "provider timeout after 99000ms")
        val incidents = index.update(grown, nowMinute = 110)
        assertEquals(LogTriage.triage(grown, 110), incidents)
        val stats = index.lastStats
        assertEquals(1, stats.addedLines)
        assertEquals(0, stats.removedLines)
        assertEquals(1, stats.fingerprintsComputed)
        assertEquals(1, stats.clustersTouched)
        assertTrue(stats.clustersTotal > 1)
        assertEquals(grown.size, stats.linesTotal)
        // Re-running the identical slice is a no-op diff.
        assertEquals(incidents, index.update(grown, nowMinute = 110))
        assertEquals(0, index.lastStats.addedLines)
        assertEquals(0, index.lastStats.clustersTouched)
        assertEquals(0, index.lastStats.fingerprintsComputed)
    }

    @Test
    fun `filter narrowing and widening stay honest through the index`() {
        val index = LogTriage.IncrementalIndex()
        val all = stream()
        index.update(all, nowMinute = 110)
        val narrowed = LogTriage.filter(all, LogTriage.LogFilter(query = "coder-1"))
        val incidents = index.update(narrowed, nowMinute = 110)
        assertEquals(LogTriage.triage(narrowed, 110), incidents)
        assertEquals(all.size - narrowed.size, index.lastStats.removedLines)
        // Widening back restores the full clustering exactly.
        assertEquals(LogTriage.triage(all, 110), index.update(all, 110))
    }

    @Test
    fun `removing the worst line de-escalates and re-picks the representative`() {
        val index = LogTriage.IncrementalIndex()
        val events = listOf(
            log(1, 100, "a", Severity.WARN, "provider timeout after 30000ms"),
            log(2, 105, "b", Severity.CRITICAL, "provider timeout after 41000ms"),
        )
        val hot = index.update(events, nowMinute = 106).single()
        assertEquals(Severity.CRITICAL, hot.worstSeverity)
        assertEquals(2L, hot.representative.id)
        val cooled = index.update(events.take(1), nowMinute = 106).single()
        assertEquals(Severity.WARN, cooled.worstSeverity)
        assertEquals(1L, cooled.representative.id)
        assertEquals(setOf("a"), cooled.sources)
        assertEquals(100L, cooled.lastSeenMinute)
    }

    @Test
    fun `duplicate lines count with multiplicity`() {
        val index = LogTriage.IncrementalIndex()
        val line = log(1, 100, "a", Severity.ERROR, "provider timeout after 30000ms")
        assertEquals(3, index.update(listOf(line, line, line), 101).single().count)
        assertEquals(1, index.update(listOf(line), 101).single().count)
        assertEquals(2, index.lastStats.removedLines)
    }

    @Test
    fun `scenario re-seed replacement and reset rebuild cleanly`() {
        val index = LogTriage.IncrementalIndex()
        index.update(SeedData.initialSnapshot().logs, SeedData.START_MINUTE)
        val storm = SeedData.scenarioSnapshot(SeedData.Scenario.LOG_STORM).logs
        assertEquals(
            LogTriage.triage(storm, SeedData.START_MINUTE),
            index.update(storm, SeedData.START_MINUTE),
        )
        index.reset()
        assertEquals(0, index.lineCount)
        assertEquals(
            LogTriage.triage(storm, SeedData.START_MINUTE),
            index.update(storm, SeedData.START_MINUTE),
        )
        assertEquals(storm.size, index.lastStats.addedLines)
    }

    @Test
    fun `recency rescoring needs no new lines`() {
        val index = LogTriage.IncrementalIndex()
        val fresh = index.update(stream(), nowMinute = 105)
        val stale = index.incidents(nowMinute = 500)
        assertEquals(LogTriage.triage(stream(), 500), stale)
        assertTrue(stale.maxOf { it.score } < fresh.maxOf { it.score })
    }

    @Test
    fun `incident pages slice clamp and report hasMore`() {
        // Fingerprints strip numbers, so distinct clusters need distinct text.
        val distinct = LogTriage.triage(
            (1..45).map {
                log(it.toLong(), 100, "a", Severity.INFO, "event ${"x".repeat(it)} done")
            },
            nowMinute = 100,
        )
        assertEquals(45, distinct.size)
        val first = LogTriage.page(distinct)
        assertEquals(LogTriage.DEFAULT_PAGE_SIZE, first.items.size)
        assertTrue(first.hasMore)
        assertEquals(LogTriage.DEFAULT_PAGE_SIZE, first.nextOffset)
        val last = LogTriage.page(distinct, offset = 40, limit = 20)
        assertEquals(5, last.items.size)
        assertFalse(last.hasMore)
        assertEquals(45, last.shownThrough)
        // Offsets clamp instead of throwing when the list shrinks under us.
        val clamped = LogTriage.page(distinct, offset = 999, limit = 20)
        assertEquals(45, clamped.offset)
        assertTrue(clamped.items.isEmpty())
        assertEquals(0, LogTriage.page(distinct, offset = -3).offset)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `page limit must be positive`() {
        LogTriage.page(emptyList(), limit = 0)
    }
}
