package com.lizi.spatialops.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lizi.spatialops.domain.Accessibility
import com.lizi.spatialops.domain.AgentDetail
import com.lizi.spatialops.domain.AgentNode
import com.lizi.spatialops.domain.AgentRouter
import com.lizi.spatialops.domain.AgentStatus
import com.lizi.spatialops.domain.Capability
import com.lizi.spatialops.domain.FleetHealth
import com.lizi.spatialops.domain.IncidentDesk
import com.lizi.spatialops.domain.LogTriage
import com.lizi.spatialops.domain.OpsSnapshot
import com.lizi.spatialops.domain.OpsStore
import com.lizi.spatialops.domain.OpsTask
import com.lizi.spatialops.domain.QuotaEngine
import com.lizi.spatialops.domain.QuotaPool
import com.lizi.spatialops.domain.SeedData
import com.lizi.spatialops.domain.Severity
import kotlinx.coroutines.delay

/**
 * The four spatial windows. Each is a plain Compose surface hosted by a
 * PICO WindowContainer (declared in Main.kt); they share one [OpsStore] so
 * every window renders the same snapshot of the fleet.
 *
 * Only the default window runs the simulation clock; the quota, log and
 * fleet windows are read-only views, which keeps tick ownership obvious.
 */

/**
 * Compose colours for one [Accessibility.Palette]. The domain layer owns
 * the hex values and their WCAG contrast ratios; this is only the wrapper
 * that lets windows render them. Provided by [WindowScaffold] through
 * [LocalRoomColors], so the high-contrast toggle repaints every window.
 */
private class RoomColors(palette: Accessibility.Palette) {
    val ink = Color(palette.ink)
    val panel = Color(palette.panel)
    val selected = Color(palette.selected)
    val primaryText = Color(palette.primaryText)
    val muted = Color(palette.muted)
    val accent = Color(palette.accent)
    val good = Color(palette.good)
    val warn = Color(palette.warn)
    val bad = Color(palette.bad)
    val critical = Color(palette.critical)
}

private val LocalRoomColors = staticCompositionLocalOf {
    RoomColors(Accessibility.STANDARD_PALETTE)
}

@Composable
private fun WindowScaffold(
    title: String,
    subtitle: String,
    settings: Accessibility.Settings = Accessibility.Settings(),
    content: @Composable () -> Unit,
) {
    val colors = RoomColors(Accessibility.paletteFor(settings))
    val density = LocalDensity.current
    // Text scale rides on LocalDensity.fontScale, so every .sp size in the
    // window scales together without each call site knowing about it.
    CompositionLocalProvider(
        LocalRoomColors provides colors,
        LocalDensity provides Density(
            density.density,
            density.fontScale * settings.textScale.toFloat(),
        ),
    ) {
        MaterialTheme {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.ink)
                    .padding(24.dp),
            ) {
                Text(
                    title, color = colors.primaryText,
                    fontSize = 30.sp, fontWeight = FontWeight.Bold,
                )
                Text(subtitle, color = colors.muted, fontSize = 16.sp)
                Spacer(Modifier.height(16.dp))
                content()
            }
        }
    }
}

private fun statusColor(status: AgentStatus, colors: RoomColors): Color = when (status) {
    AgentStatus.ONLINE -> colors.good
    AgentStatus.BUSY -> colors.accent
    AgentStatus.DEGRADED -> colors.warn
    AgentStatus.OFFLINE -> colors.bad
}

private fun severityColor(severity: Severity, colors: RoomColors): Color = when (severity) {
    Severity.INFO -> colors.muted
    Severity.WARN -> colors.warn
    Severity.ERROR -> colors.bad
    Severity.CRITICAL -> colors.critical
}

/** Default window: the agent board plus the dispatch console. */
@Composable
fun AgentBoardWindow(store: OpsStore) {
    var snapshot by remember { mutableStateOf(store.snapshot) }
    var running by remember { mutableStateOf(true) }
    var lastDecision by remember { mutableStateOf<AgentRouter.Decision?>(null) }
    var lastExplanation by remember { mutableStateOf<AgentRouter.Explanation?>(null) }
    var selectedAgentId by remember { mutableStateOf<String?>(null) }
    var scenario by remember { mutableStateOf(store.scenario) }
    // Display settings mirror the store's copy; writing through to the
    // store is what carries them to the other three windows.
    var accessibility by remember { mutableStateOf(store.accessibility) }

    LaunchedEffect(running) {
        while (running) {
            delay(2_000)
            snapshot = store.advance()
        }
    }

    WindowScaffold(
        title = "Spatial Agent Ops Room",
        settings = accessibility,
        subtitle = "Tick ${snapshot.tick} · ${snapshot.agents.count { it.status != AgentStatus.OFFLINE }} agents up · " +
            "${snapshot.agents.sumOf { it.runningTasks }} tasks running",
    ) {
        val colors = LocalRoomColors.current
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { running = !running }) {
                Text(if (running) "Pause clock" else "Resume clock")
            }
            Button(onClick = {
                val task = OpsTask(
                    id = "dispatch-${snapshot.tick}",
                    title = "Code review sweep",
                    capability = Capability.CODE,
                    estimatedUnits = 120_000,
                    priority = 5,
                )
                // Keep the full explanation, not just the winner, so the
                // detail panel can show runner-up scores and rejections.
                lastExplanation = AgentRouter.explain(task, snapshot)
                lastDecision = AgentRouter.route(task, snapshot)
                lastDecision?.agent?.let { selectedAgentId = it.id }
            }) { Text("Dispatch code task") }
            Button(onClick = { snapshot = store.advance() }) { Text("Step +1 min") }
        }
        // Scenario switcher: re-seeds the shared store, so the quota,
        // incident and fleet windows follow within their 2s poll. Stale
        // dispatch/detail state from the old room is cleared with it.
        Spacer(Modifier.height(10.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Scenario:", color = colors.muted, fontSize = 16.sp)
            SeedData.Scenario.entries.forEach { option ->
                Button(onClick = {
                    snapshot = store.loadScenario(option)
                    scenario = option
                    lastDecision = null
                    lastExplanation = null
                    selectedAgentId = null
                }) {
                    Text(if (option == scenario) "✓ ${option.label}" else option.label)
                }
            }
        }
        scenario?.let { current ->
            Spacer(Modifier.height(6.dp))
            Text(current.description, color = colors.muted, fontSize = 14.sp)
        }
        // Accessibility controls: text scale cycles 85/100/115/130%, and
        // the contrast toggle swaps in the AA-verified palette. Both write
        // through to the shared store, so all four windows follow.
        Spacer(Modifier.height(10.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Display:", color = colors.muted, fontSize = 16.sp)
            Button(
                onClick = {
                    accessibility = accessibility.cycleTextScale()
                    store.updateAccessibility(accessibility)
                },
                modifier = Modifier.heightIn(min = Accessibility.MIN_TARGET_DP.dp),
            ) { Text("Text ${accessibility.textScaleLabel}") }
            Button(
                onClick = {
                    accessibility = accessibility.toggledContrast()
                    store.updateAccessibility(accessibility)
                },
                modifier = Modifier.heightIn(min = Accessibility.MIN_TARGET_DP.dp),
            ) {
                Text(
                    if (accessibility.highContrast) "✓ High contrast"
                    else "High contrast",
                )
            }
        }
        lastDecision?.let { decision ->
            Spacer(Modifier.height(10.dp))
            Text(
                text = if (decision.agent == null) {
                    "Router: no legal agent (${decision.reasons.joinToString()})"
                } else {
                    "Router -> ${decision.agent.displayName} " +
                        "(score ${"%.1f".format(decision.score)}: ${decision.reasons.joinToString(" · ")})"
                },
                color = colors.accent,
                fontSize = 16.sp,
            )
        }
        // Detail panel for the tapped (or just-dispatched-to) agent, with
        // the routing explanation underneath when a dispatch has happened.
        selectedAgentId?.let { id ->
            AgentDetail.detail(id, snapshot)?.let { detail ->
                Spacer(Modifier.height(14.dp))
                AgentDetailPanel(detail, lastExplanation)
            }
        }
        Spacer(Modifier.height(14.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(snapshot.agents) { agent ->
                AgentCard(agent, snapshot, selected = agent.id == selectedAgentId) {
                    selectedAgentId = agent.id
                }
            }
        }
    }
}

@Composable
private fun AgentCard(
    agent: AgentNode,
    snapshot: OpsSnapshot,
    selected: Boolean = false,
    onClick: () -> Unit = {},
) {
    val colors = LocalRoomColors.current
    val pool = snapshot.quota(agent.quotaPoolId)
    Card(
        onClick = onClick,
        colors = CardDefaults.cardColors(
            containerColor = if (selected) Color(0xFF24304A) else colors.panel,
        ),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .width(14.dp)
                        .height(14.dp)
                        .background(statusColor(agent.status, colors), RoundedCornerShape(7.dp))
                        .semantics {
                            contentDescription = "status ${agent.status.name}"
                        },
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    "${agent.displayName} · ${agent.model}",
                    color = colors.primaryText, fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.weight(1f))
                // Glyph + name, never colour alone (see Accessibility).
                Text(
                    "${Accessibility.statusGlyph(agent.status)} ${agent.status.name}",
                    color = statusColor(agent.status, colors), fontSize = 15.sp,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "capabilities ${agent.capabilities.joinToString { it.name.lowercase() }} · " +
                    "load ${agent.runningTasks}/${agent.maxConcurrency} · " +
                    "median ${agent.medianLatencySec}s · success ${(agent.successRate * 100).toInt()}%",
                color = colors.muted, fontSize = 15.sp,
            )
            if (pool != null) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { pool.usedRatio.toFloat() },
                    modifier = Modifier.fillMaxWidth().semantics {
                        contentDescription =
                            "${pool.provider} ${(pool.usedRatio * 100).toInt()}% used"
                    },
                    color = if (pool.usedRatio > 0.85) colors.bad else colors.accent,
                    trackColor = colors.ink,
                )
                Text(
                    "${pool.provider}: ${pool.remainingUnits} ${pool.unit} left",
                    color = colors.muted, fontSize = 14.sp,
                )
            }
        }
    }
}

/**
 * Detail panel under the dispatch console: one agent up close (pool health,
 * pool peers, recent logs) plus, after a dispatch, the router's full
 * explanation — ranked candidates with score reasons and every rejection.
 */
@Composable
private fun AgentDetailPanel(
    detail: AgentDetail.Detail,
    explanation: AgentRouter.Explanation?,
) {
    val colors = LocalRoomColors.current
    val agent = detail.agent
    Card(
        colors = CardDefaults.cardColors(containerColor = colors.panel),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                detail.headline,
                color = colors.primaryText, fontSize = 19.sp, fontWeight = FontWeight.SemiBold,
            )
            Text(
                "model ${agent.model} · capabilities " +
                    agent.capabilities.joinToString { it.name.lowercase() } +
                    " · median ${agent.medianLatencySec}s · " +
                    "success ${(agent.successRate * 100).toInt()}%",
                color = colors.muted, fontSize = 15.sp,
            )
            detail.pool?.let { pool ->
                val forecast = detail.forecast
                Text(
                    "pool ${pool.provider}: ${pool.remainingUnits} ${pool.unit} left" +
                        (forecast?.let {
                            " · ${it.health.name} · safety ${it.safetyScore} · " +
                                QuotaEngine.countdownLabel(it)
                        } ?: "") +
                        if (detail.poolPeers.isEmpty()) " · sole spender"
                        else " · shared with " +
                            detail.poolPeers.joinToString { it.displayName },
                    color = colors.muted, fontSize = 15.sp,
                )
            }
            detail.alert?.takeIf { it.level != QuotaEngine.AlertLevel.NONE }?.let { alert ->
                Text(
                    "pool alert ${alert.level.name}: ${alert.reasons.joinToString(" · ")}",
                    color = if (alert.level == QuotaEngine.AlertLevel.CRITICAL) colors.bad else colors.warn,
                    fontSize = 15.sp,
                )
            }
            if (detail.recentLogs.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "recent logs" + (detail.worstRecentSeverity?.let {
                        " (worst ${it.name})"
                    } ?: ""),
                    color = colors.accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                )
                detail.recentLogs.forEach { log ->
                    Text(
                        "${Accessibility.severityGlyph(log.severity)} " +
                            "${log.severity.name} · ${log.message}",
                        color = severityColor(log.severity, colors), fontSize = 14.sp,
                    )
                }
            }
            explanation?.let { why ->
                Spacer(Modifier.height(10.dp))
                Text(
                    "why routed \"${why.task.title}\" (${why.task.capability.name.lowercase()})" +
                        (why.margin?.let { " · margin ${"%.1f".format(it)}" } ?: ""),
                    color = colors.accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                )
                if (why.ranked.isEmpty()) {
                    Text("no legal agent for this task", color = colors.bad, fontSize = 15.sp)
                }
                why.ranked.forEachIndexed { index, decision ->
                    Text(
                        "${index + 1}. ${decision.agent?.displayName} " +
                            "score ${"%.1f".format(decision.score)}: " +
                            decision.reasons.joinToString(" · "),
                        color = if (index == 0) colors.good else colors.muted, fontSize = 14.sp,
                    )
                }
                why.rejected.forEach { rejection ->
                    Text(
                        "✕ ${rejection.displayName}: ${rejection.reason}",
                        color = colors.muted, fontSize = 14.sp,
                    )
                }
            }
        }
    }
}

/** Second window: quota pools ranked by urgency, plus the what-if simulator. */
@Composable
fun QuotaWindow(store: OpsStore) {
    // Re-read on a slow cadence; the default window owns the clock.
    var snapshot by remember { mutableStateOf(store.snapshot) }
    // Simulator state: which pool, burn scale, one-off spend as a share of
    // what remains. Simulation runs on a copy in QuotaEngine, so exploring
    // scenarios never spends the live pool.
    var selectedPoolId by remember { mutableStateOf<String?>(null) }
    var burnMultiplier by remember { mutableStateOf(1f) }
    var oneOffShare by remember { mutableStateOf(0f) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(2_000)
            snapshot = store.snapshot
        }
    }
    val forecasts = QuotaEngine.rankByUrgency(snapshot.quotas)
    val alertsByPool = QuotaEngine.alerts(snapshot.quotas).associateBy { it.poolId }
    val criticalCount = alertsByPool.values.count { it.level == QuotaEngine.AlertLevel.CRITICAL }
    val warningCount = alertsByPool.values.count { it.level == QuotaEngine.AlertLevel.WARNING }
    // Default the simulator to the most urgent pool until the operator taps one.
    val simulatedPool = snapshot.quotas.firstOrNull { it.id == selectedPoolId }
        ?: forecasts.firstOrNull()?.pool
    WindowScaffold(
        title = "Quota Wall",
        settings = store.accessibility,
        subtitle = "$criticalCount critical · $warningCount warning · most urgent pool first · " +
            "tap a pool to simulate it",
    ) {
        val colors = LocalRoomColors.current
        simulatedPool?.let { pool ->
            WhatIfSimulator(
                pool = pool,
                burnMultiplier = burnMultiplier,
                oneOffShare = oneOffShare,
                onBurnMultiplier = { burnMultiplier = it },
                onOneOffShare = { oneOffShare = it },
                onPreset = { scenario ->
                    burnMultiplier = scenario.burnMultiplier.toFloat()
                    oneOffShare = if (pool.remainingUnits > 0) {
                        scenario.oneOffUnits.toFloat() / pool.remainingUnits.toFloat()
                    } else {
                        0f
                    }
                },
                onReset = { burnMultiplier = 1f; oneOffShare = 0f },
            )
            Spacer(Modifier.height(14.dp))
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(forecasts) { forecast ->
                val pool = forecast.pool
                val color = when (forecast.health) {
                    QuotaEngine.Health.HEALTHY -> colors.good
                    QuotaEngine.Health.WATCH -> colors.warn
                    QuotaEngine.Health.AT_RISK, QuotaEngine.Health.EXHAUSTED -> colors.bad
                }
                Card(
                    onClick = { selectedPoolId = pool.id },
                    colors = CardDefaults.cardColors(
                        containerColor = if (pool.id == simulatedPool?.id) {
                            Color(0xFF24304A)
                        } else {
                            colors.panel
                        },
                    ),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Row {
                            Text(
                                pool.provider, color = colors.primaryText,
                                fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.weight(1f))
                            Text(
                                "${forecast.health.name} · safety ${forecast.safetyScore}",
                                color = color, fontSize = 15.sp,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { pool.usedRatio.toFloat() },
                            modifier = Modifier.fillMaxWidth().semantics {
                                contentDescription =
                                    "${pool.provider} ${(pool.usedRatio * 100).toInt()}% used"
                            },
                            color = color,
                            trackColor = colors.ink,
                        )
                        Spacer(Modifier.height(6.dp))
                        // Countdown is the glanceable number; the alert line
                        // below it says which threshold tripped and why.
                        Text(
                            QuotaEngine.countdownLabel(forecast),
                            color = color, fontSize = 19.sp, fontWeight = FontWeight.SemiBold,
                        )
                        alertsByPool[pool.id]?.let { alert ->
                            Text(
                                "${alert.level.name}: ${alert.reasons.joinToString(" · ")}",
                                color = if (alert.level == QuotaEngine.AlertLevel.CRITICAL) colors.bad else colors.warn,
                                fontSize = 15.sp,
                            )
                        }
                        Text(
                            "${pool.usedUnits} / ${pool.totalUnits} ${pool.unit} used" +
                                (pool.resetsInDays?.let {
                                    " · resets in ${it}d · " +
                                        if (forecast.survivesToReset) "survives to reset" else "DIES BEFORE RESET"
                                } ?: " · pay as you go"),
                            color = colors.muted, fontSize = 15.sp,
                        )
                        Text(
                            "alerts: warning ≥80% used or <3d left · critical ≥95% used or <1d left",
                            color = colors.muted, fontSize = 13.sp,
                        )
                    }
                }
            }
        }
    }
}

/**
 * What-if simulator panel for one pool: burn-scale and one-off-spend sliders
 * plus one-tap presets, all evaluated by [QuotaEngine.simulate] on a copy of
 * the pool. Shows baseline -> projected countdown, health, safety, alert and
 * the plain-language verdict, so "what if I move this batch here / throttle
 * this pool?" is answered before any real work moves.
 */
@Composable
private fun WhatIfSimulator(
    pool: QuotaPool,
    burnMultiplier: Float,
    oneOffShare: Float,
    onBurnMultiplier: (Float) -> Unit,
    onOneOffShare: (Float) -> Unit,
    onPreset: (QuotaEngine.WhatIfScenario) -> Unit,
    onReset: () -> Unit,
) {
    val colors = LocalRoomColors.current
    val scenario = QuotaEngine.WhatIfScenario(
        burnMultiplier = burnMultiplier.toDouble(),
        oneOffUnits = (pool.remainingUnits * oneOffShare).toLong(),
    )
    val simulation = QuotaEngine.simulate(pool, scenario)
    val projected = simulation.projected
    val verdictColor = when {
        scenario.isBaseline -> colors.muted
        projected.health == QuotaEngine.Health.EXHAUSTED -> colors.bad
        (simulation.daysLost ?: 0.0) < -0.05 -> colors.good
        (simulation.daysLost ?: 0.0) > 0.05 -> colors.warn
        else -> colors.accent
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = colors.panel),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                "What-if: ${pool.provider}",
                color = colors.primaryText, fontSize = 19.sp, fontWeight = FontWeight.SemiBold,
            )
            Text(
                "burn x${"%.2f".format(burnMultiplier)} of ${pool.burnPerDay.toLong()} " +
                    "${pool.unit}/day · one-off ${scenario.oneOffUnits} ${pool.unit} now",
                color = colors.muted, fontSize = 15.sp,
            )
            Slider(
                value = burnMultiplier,
                onValueChange = onBurnMultiplier,
                valueRange = 0f..3f,
                steps = 29,
            )
            Text(
                "one-off spend ${(oneOffShare * 100).toInt()}% of remaining " +
                    "(${pool.remainingUnits} ${pool.unit})",
                color = colors.muted, fontSize = 15.sp,
            )
            Slider(
                value = oneOffShare,
                onValueChange = onOneOffShare,
                valueRange = 0f..1f,
                steps = 19,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QuotaEngine.whatIfPresets(pool).forEach { (label, preset) ->
                    Button(onClick = { onPreset(preset) }) {
                        Text(label.substringBefore(" ("))
                    }
                }
                Button(onClick = onReset) { Text("Reset") }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "${QuotaEngine.countdownLabel(simulation.baseline)} -> " +
                    QuotaEngine.countdownLabel(projected),
                color = verdictColor, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
            )
            Text(
                "projected ${projected.health.name} · safety ${projected.safetyScore} · " +
                    if (projected.survivesToReset) "survives to reset" else "DIES BEFORE RESET",
                color = colors.muted, fontSize = 15.sp,
            )
            Text(simulation.verdict, color = verdictColor, fontSize = 15.sp)
            simulation.projectedAlert
                .takeIf { it.level != QuotaEngine.AlertLevel.NONE }
                ?.let { alert ->
                    Text(
                        "projected alert ${alert.level.name}: " +
                            alert.reasons.joinToString(" · "),
                        color = if (alert.level == QuotaEngine.AlertLevel.CRITICAL) colors.bad else colors.warn,
                        fontSize = 15.sp,
                    )
                }
        }
    }
}

/** Third window: triaged incidents instead of a raw log firehose. */
@Composable
fun LogWindow(store: OpsStore) {
    var snapshot by remember { mutableStateOf(store.snapshot) }
    var query by remember { mutableStateOf("") }
    var minimumSeverity by remember { mutableStateOf<Severity?>(null) }
    // Operator ack/silence state, keyed by fingerprint in the domain desk.
    // deskVersion forces recomposition after a transition, since the desk
    // itself is plain mutable state, not a Compose snapshot state.
    val desk = remember { IncidentDesk() }
    var deskVersion by remember { mutableStateOf(0) }
    // Incremental clustering: polls and search keystrokes diff against the
    // previous slice instead of re-fingerprinting the whole stream. A
    // second index tracks the unfiltered stream for ack/silence pruning.
    val logIndex = remember { LogTriage.IncrementalIndex() }
    val pruneIndex = remember { LogTriage.IncrementalIndex() }
    // Virtualised list window: compose one page of incident cards at a
    // time; changing the filter starts again from the first page.
    var visibleCount by remember(query, minimumSeverity) {
        mutableStateOf(LogTriage.DEFAULT_PAGE_SIZE)
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(2_000)
            snapshot = store.snapshot
            // Forget ack/silence for fingerprints that left the stream.
            desk.prune(
                pruneIndex.update(snapshot.logs, store.nowMinute)
                    .map { it.fingerprint }.toSet(),
            )
        }
    }
    // Filtering happens on raw events before triage, so the counts and
    // scores on screen always describe the filtered slice, not the whole
    // firehose hiding behind it.
    val filter = LogTriage.LogFilter(query = query, minimumSeverity = minimumSeverity)
    val filtered = LogTriage.filter(snapshot.logs, filter)
    val counts = LogTriage.severityCounts(snapshot.logs)
    // Keyed on the slice identity, so ack/silence recompositions reuse the
    // clustered result (and its update stats) instead of re-diffing.
    val incidents = remember(snapshot.logs, query, minimumSeverity, store.nowMinute) {
        logIndex.update(
            LogTriage.filter(snapshot.logs, filter),
            store.nowMinute,
        )
    }
    val indexStats = logIndex.lastStats
    val incidentPage = LogTriage.page(incidents, offset = 0, limit = visibleCount)
    // Reading deskVersion subscribes this window to ack/silence transitions
    // so they recompose it; "need attention" counts firing incidents only.
    val deskTick = deskVersion
    check(deskTick >= 0)
    val summary = desk.summary(incidents, store.nowMinute)
    WindowScaffold(
        title = "Incident Stream",
        settings = store.accessibility,
        subtitle = "${filtered.size} of ${snapshot.logs.size} log lines collapsed to " +
            "${incidents.size} incidents · ${summary.needAttention} need attention · " +
            "${summary.acknowledged} acked · ${summary.silenced} silenced · " +
            "index +${indexStats.addedLines}/-${indexStats.removedLines} lines, " +
            "${indexStats.clustersTouched}/${indexStats.clustersTotal} clusters touched",
    ) {
        val colors = LocalRoomColors.current
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("Search message, agent or level (space = AND)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = colors.primaryText,
                unfocusedTextColor = colors.primaryText,
                focusedBorderColor = colors.accent,
                unfocusedBorderColor = colors.muted,
                focusedLabelColor = colors.accent,
                unfocusedLabelColor = colors.muted,
                cursorColor = colors.accent,
            ),
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SeverityFilterButton("All (${snapshot.logs.size})", minimumSeverity == null) {
                minimumSeverity = null
            }
            SeverityFilterButton(
                "Warn+ (${(counts[Severity.WARN] ?: 0) + (counts[Severity.ERROR] ?: 0) + (counts[Severity.CRITICAL] ?: 0)})",
                minimumSeverity == Severity.WARN,
            ) { minimumSeverity = Severity.WARN }
            SeverityFilterButton(
                "Error+ (${(counts[Severity.ERROR] ?: 0) + (counts[Severity.CRITICAL] ?: 0)})",
                minimumSeverity == Severity.ERROR,
            ) { minimumSeverity = Severity.ERROR }
            SeverityFilterButton(
                "Critical (${counts[Severity.CRITICAL] ?: 0})",
                minimumSeverity == Severity.CRITICAL,
            ) { minimumSeverity = Severity.CRITICAL }
            if (filter.isActive) {
                Button(onClick = { query = ""; minimumSeverity = null }) { Text("Clear") }
            }
        }
        Spacer(Modifier.height(14.dp))
        if (incidents.isEmpty()) {
            Text(
                "No log lines match this filter.",
                color = colors.muted, fontSize = 16.sp,
            )
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // Stable fingerprint keys let Compose reuse card state as
            // scores re-sort incidents between polls; only the current
            // page is composed, however deep the storm clusters.
            items(
                incidentPage.items,
                key = { it.fingerprint },
                contentType = { "incident" },
            ) { incident ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = colors.panel),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Row {
                            Text(
                                "${Accessibility.severityGlyph(incident.worstSeverity)} " +
                                    incident.worstSeverity.name,
                                color = severityColor(incident.worstSeverity, colors),
                                fontSize = 15.sp, fontWeight = FontWeight.Bold,
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                "x${incident.count} · score ${incident.score} · " +
                                    incident.sources.joinToString(),
                                color = colors.muted, fontSize = 14.sp,
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            incident.representative.message,
                            color = colors.primaryText, fontSize = 17.sp,
                        )
                        Spacer(Modifier.height(6.dp))
                        val status = desk.statusOf(incident, store.nowMinute)
                        Text(
                            desk.statusLabel(incident, store.nowMinute),
                            color = when (status) {
                                IncidentDesk.Status.FIRING ->
                                    if (incident.score >= 60) colors.bad else colors.muted
                                IncidentDesk.Status.ACKNOWLEDGED -> colors.warn
                                IncidentDesk.Status.SILENCED -> colors.muted
                            },
                            fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (status != IncidentDesk.Status.ACKNOWLEDGED) {
                                Button(onClick = {
                                    desk.acknowledge(incident, store.nowMinute)
                                    deskVersion++
                                }) { Text("Ack") }
                            }
                            if (status != IncidentDesk.Status.SILENCED) {
                                Button(onClick = {
                                    desk.silence(incident, store.nowMinute, 30)
                                    deskVersion++
                                }) { Text("Silence 30m") }
                            }
                            if (status != IncidentDesk.Status.FIRING) {
                                Button(onClick = {
                                    desk.reopen(incident.fingerprint)
                                    deskVersion++
                                }) { Text("Reopen") }
                            }
                        }
                    }
                }
            }
            if (incidentPage.hasMore) {
                item(key = "show-more", contentType = "show-more") {
                    Button(
                        onClick = { visibleCount += LogTriage.DEFAULT_PAGE_SIZE },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = Accessibility.MIN_TARGET_DP.dp),
                    ) {
                        Text(
                            "Show more incidents " +
                                "(${incidentPage.shownThrough} of ${incidentPage.total} shown)",
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SeverityFilterButton(label: String, selected: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.heightIn(min = Accessibility.MIN_TARGET_DP.dp),
    ) {
        Text(if (selected) "● $label" else label)
    }
}

private fun gradeColor(grade: FleetHealth.Grade, colors: RoomColors): Color = when (grade) {
    FleetHealth.Grade.HEALTHY -> colors.good
    FleetHealth.Grade.WATCH -> colors.accent
    FleetHealth.Grade.DEGRADED -> colors.warn
    FleetHealth.Grade.CRITICAL -> colors.bad
}

/**
 * Fourth window: the fleet health overview. Read-only like the quota and
 * log windows — it polls the shared store and renders the [FleetHealth]
 * roll-up, so the score, its drivers and the per-capability cover always
 * agree with the detail windows. Ack/silence state lives in the incident
 * window, so this overview counts every hot incident as needing attention.
 */
@Composable
fun FleetWindow(store: OpsStore) {
    var snapshot by remember { mutableStateOf(store.snapshot) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(2_000)
            snapshot = store.snapshot
        }
    }
    val overview = FleetHealth.overview(snapshot, store.nowMinute)
    WindowScaffold(
        title = "Fleet Health",
        subtitle = overview.headline,
        settings = store.accessibility,
    ) {
        val colors = LocalRoomColors.current
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = colors.panel),
            shape = RoundedCornerShape(16.dp),
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${overview.score}",
                        color = gradeColor(overview.grade, colors),
                        fontSize = 64.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text(
                            overview.grade.name,
                            color = gradeColor(overview.grade, colors),
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            "${overview.agentsUp}/${overview.agentsTotal} agents up · " +
                                "${overview.freeSlots} free slots · " +
                                "${overview.runningTasks}/${overview.capacity} tasks",
                            color = colors.muted,
                            fontSize = 16.sp,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                LinearProgressIndicator(
                    progress = { overview.score / 100f },
                    modifier = Modifier.fillMaxWidth(),
                    color = gradeColor(overview.grade, colors),
                )
                if (overview.drivers.isEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text("No deductions — nothing is dragging the fleet down.", color = colors.good)
                } else {
                    Spacer(Modifier.height(12.dp))
                    overview.drivers.forEach { driver ->
                        Text(driver, color = colors.warn, fontSize = 16.sp)
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = colors.panel),
            shape = RoundedCornerShape(16.dp),
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Text(
                    "Load ${(overview.loadRatio * 100).toInt()}% · " +
                        "mean success ${(overview.meanSuccessRate * 100).toInt()}% · " +
                        "median latency ${overview.medianLatencySec}s",
                    color = colors.primaryText,
                    fontSize = 16.sp,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Quota: ${overview.poolsAlerting}/${overview.poolsTotal} pools alerting" +
                        (overview.worstPoolId?.let {
                            " · worst $it (${overview.worstPoolCountdown})"
                        } ?: ""),
                    color = if (overview.poolsCritical > 0) colors.bad else colors.muted,
                    fontSize = 16.sp,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Incidents: ${overview.incidentsTotal} open · " +
                        "${overview.incidentsNeedingAttention} need attention · " +
                        "worst score ${overview.worstIncidentScore}",
                    color = if (overview.incidentsNeedingAttention > 0) colors.warn else colors.muted,
                    fontSize = 16.sp,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Cover: " + overview.capabilityCoverage.entries.joinToString(" · ") {
                        "${it.key.name} ${it.value}"
                    },
                    color = if (overview.uncoveredCapabilities.isEmpty()) colors.muted else colors.bad,
                    fontSize = 16.sp,
                )
            }
        }
    }
}
