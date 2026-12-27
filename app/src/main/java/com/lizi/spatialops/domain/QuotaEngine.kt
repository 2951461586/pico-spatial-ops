package com.lizi.spatialops.domain

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Quota forecasting for the quota window.
 *
 * The operator question this answers in space: "which pool dies first, and
 * do I need to move work before it does?" Every number on the quota cards
 * comes from here so the UI stays a dumb renderer.
 */
object QuotaEngine {

    enum class Health { HEALTHY, WATCH, AT_RISK, EXHAUSTED }

    data class Forecast(
        val pool: QuotaPool,
        /** Days until the pool runs dry at the current burn; +inf if idle. */
        val daysUntilExhaustion: Double,
        /** True when the pool survives until its reset day. */
        val survivesToReset: Boolean,
        val health: Health,
        /** 0..100, higher is safer. Drives the card colour and sort order. */
        val safetyScore: Int,
    )

    fun forecast(pool: QuotaPool): Forecast {
        val remaining = pool.remainingUnits
        if (remaining <= 0L) {
            return Forecast(pool, 0.0, survivesToReset = false, Health.EXHAUSTED, 0)
        }
        val days = if (pool.burnPerDay <= 0.0) Double.POSITIVE_INFINITY
        else remaining / pool.burnPerDay

        val reset = pool.resetsInDays
        val survives = reset == null || days >= reset

        val health = when {
            days < 1.0 -> Health.AT_RISK
            reset != null && days < reset -> Health.AT_RISK
            pool.usedRatio >= 0.8 || days < 3.0 -> Health.WATCH
            else -> Health.HEALTHY
        }

        // Safety blends headroom (remaining ratio) with time pressure.
        val headroom = 1.0 - pool.usedRatio
        val timeFactor = when {
            days.isInfinite() -> 1.0
            reset != null && reset > 0 -> min(1.0, days / reset)
            else -> min(1.0, days / 14.0)
        }
        val score = ((headroom * 0.55 + timeFactor * 0.45) * 100).toInt().coerceIn(0, 100)
        return Forecast(pool, days, survives, health, score)
    }

    /** Forecasts sorted most-urgent first, for the quota window list. */
    fun rankByUrgency(pools: List<QuotaPool>): List<Forecast> =
        pools.map(::forecast).sortedWith(
            compareBy<Forecast> { it.safetyScore }
                .thenBy { it.daysUntilExhaustion }
        )

    /**
     * If [extraUnitsPerDay] of new work lands on this pool, how many whole
     * days earlier does it exhaust? Used by the router's what-if check.
     */
    fun exhaustionShiftDays(pool: QuotaPool, extraUnitsPerDay: Double): Int {
        if (extraUnitsPerDay <= 0.0 || pool.remainingUnits <= 0L) return 0
        val before = if (pool.burnPerDay <= 0.0) Double.POSITIVE_INFINITY
        else pool.remainingUnits / pool.burnPerDay
        val after = pool.remainingUnits / (pool.burnPerDay + extraUnitsPerDay)
        if (before.isInfinite()) return ceil(after).toInt().coerceAtLeast(0)
        return max(0, ceil(before - after).toInt())
    }

    /** Alert severity for one pool, worst last so levels compare directly. */
    enum class AlertLevel { NONE, WARNING, CRITICAL }

    /**
     * Operator-tunable alert thresholds. A pool warns when either signal
     * crosses its warning line and goes critical at the tighter line, so a
     * nearly-full slow pool and a half-full fast-burning pool both surface.
     */
    data class AlertThresholds(
        val warningUsedRatio: Double = 0.80,
        val criticalUsedRatio: Double = 0.95,
        val warningDaysLeft: Double = 3.0,
        val criticalDaysLeft: Double = 1.0,
    ) {
        init {
            require(warningUsedRatio in 0.0..1.0 && criticalUsedRatio in 0.0..1.0) {
                "used-ratio thresholds must be within 0.0..1.0"
            }
            require(warningUsedRatio < criticalUsedRatio) {
                "warning used ratio must be below the critical used ratio"
            }
            require(criticalDaysLeft > 0.0 && warningDaysLeft > criticalDaysLeft) {
                "warning days-left must exceed critical days-left, both positive"
            }
        }
    }

    /** One pool's alert verdict plus the human-readable reasons behind it. */
    data class QuotaAlert(
        val poolId: String,
        val level: AlertLevel,
        val reasons: List<String>,
    )

    /**
     * Evaluate [pool] against [thresholds]. Exhaustion is always critical;
     * dying before the reset day is at least a warning even when neither
     * threshold has tripped yet, because the fix (move work) is the same.
     */
    fun alert(pool: QuotaPool, thresholds: AlertThresholds = AlertThresholds()): QuotaAlert {
        val forecast = forecast(pool)
        if (forecast.health == Health.EXHAUSTED) {
            return QuotaAlert(pool.id, AlertLevel.CRITICAL, listOf("pool exhausted"))
        }
        var level = AlertLevel.NONE
        val reasons = mutableListOf<String>()
        fun raise(to: AlertLevel, reason: String) {
            if (to > level) level = to
            reasons += reason
        }
        val usedPercent = (pool.usedRatio * 100).toInt()
        when {
            pool.usedRatio >= thresholds.criticalUsedRatio -> raise(
                AlertLevel.CRITICAL,
                "$usedPercent% used (critical at ${(thresholds.criticalUsedRatio * 100).toInt()}%)",
            )
            pool.usedRatio >= thresholds.warningUsedRatio -> raise(
                AlertLevel.WARNING,
                "$usedPercent% used (warning at ${(thresholds.warningUsedRatio * 100).toInt()}%)",
            )
        }
        val days = forecast.daysUntilExhaustion
        if (days.isFinite()) {
            when {
                days < thresholds.criticalDaysLeft -> raise(
                    AlertLevel.CRITICAL,
                    "exhausts in ${"%.1f".format(days)}d (critical under ${thresholds.criticalDaysLeft}d)",
                )
                days < thresholds.warningDaysLeft -> raise(
                    AlertLevel.WARNING,
                    "exhausts in ${"%.1f".format(days)}d (warning under ${thresholds.warningDaysLeft}d)",
                )
            }
        }
        val reset = pool.resetsInDays
        if (reset != null && !forecast.survivesToReset) {
            raise(AlertLevel.WARNING, "dies before reset in ${reset}d")
        }
        return QuotaAlert(pool.id, level, reasons)
    }

    /** Only the pools that need attention, critical first. */
    fun alerts(
        pools: List<QuotaPool>,
        thresholds: AlertThresholds = AlertThresholds(),
    ): List<QuotaAlert> = pools.map { alert(it, thresholds) }
        .filter { it.level != AlertLevel.NONE }
        .sortedByDescending { it.level }

    /**
     * Glanceable exhaustion countdown for a quota card, e.g. "2d 6h to
     * exhaustion". Pure formatting of [Forecast.daysUntilExhaustion] so the
     * wording is unit-tested instead of living in the Compose surface.
     */
    fun countdownLabel(forecast: Forecast): String {
        if (forecast.health == Health.EXHAUSTED) return "exhausted now"
        val days = forecast.daysUntilExhaustion
        if (days.isInfinite()) return "no burn — no exhaustion forecast"
        val totalMinutes = (days * 24 * 60).roundToLong()
        if (totalMinutes <= 0L) return "under 1m to exhaustion"
        val d = totalMinutes / (24 * 60)
        val h = (totalMinutes % (24 * 60)) / 60
        val m = totalMinutes % 60
        return when {
            d > 0 -> "${d}d ${h}h to exhaustion"
            h > 0 -> "${h}h ${m}m to exhaustion"
            else -> "${m}m to exhaustion"
        }
    }

    /**
     * One what-if scenario for the quota simulator: scale the observed burn,
     * add (or, when negative, remove) a flat daily load, and/or spend a
     * one-off chunk now. The live pool is never mutated — [simulate] works
     * on a copy, so dragging the simulator sliders cannot spend real quota.
     */
    data class WhatIfScenario(
        /** 1.0 = today's burn, 2.0 = double, 0.5 = throttled to half. */
        val burnMultiplier: Double = 1.0,
        /** Flat units/day on top of the scaled burn; negative = shed load. */
        val extraBurnPerDay: Double = 0.0,
        /** Units spent immediately, e.g. one big batch job. */
        val oneOffUnits: Long = 0L,
    ) {
        init {
            require(burnMultiplier >= 0.0) { "burn multiplier must not be negative" }
            require(oneOffUnits >= 0L) { "one-off units must not be negative" }
        }

        val isBaseline: Boolean
            get() = burnMultiplier == 1.0 && extraBurnPerDay == 0.0 && oneOffUnits == 0L
    }

    /** Baseline vs projected forecast for one [WhatIfScenario]. */
    data class Simulation(
        val scenario: WhatIfScenario,
        val baseline: Forecast,
        val projected: Forecast,
        val projectedAlert: QuotaAlert,
        /**
         * Days of lifetime lost versus baseline (negative = gained).
         * Null when either side never exhausts, where a finite delta
         * would be a lie; [verdict] words that case instead.
         */
        val daysLost: Double?,
        val verdict: String,
    )

    /**
     * Run [scenario] against [pool] without touching it. Projected burn is
     * clamped at zero (shedding more load than exists just idles the pool)
     * and the one-off spend is clamped at the pool total (exhausted, never
     * overdrawn), matching how [OpsStore] burns quota.
     */
    fun simulate(
        pool: QuotaPool,
        scenario: WhatIfScenario = WhatIfScenario(),
        thresholds: AlertThresholds = AlertThresholds(),
    ): Simulation {
        val projectedPool = pool.copy(
            usedUnits = min(pool.totalUnits, pool.usedUnits + scenario.oneOffUnits),
            burnPerDay = max(0.0, pool.burnPerDay * scenario.burnMultiplier + scenario.extraBurnPerDay),
        )
        val baseline = forecast(pool)
        val projected = forecast(projectedPool)
        val before = baseline.daysUntilExhaustion
        val after = projected.daysUntilExhaustion
        val daysLost = if (before.isFinite() && after.isFinite()) before - after else null
        val verdict = when {
            scenario.isBaseline -> "baseline — no change simulated"
            projected.health == Health.EXHAUSTED -> "exhausts the pool immediately"
            before.isFinite() && after.isInfinite() ->
                "never exhausts at the simulated burn"
            before.isInfinite() && after.isFinite() ->
                "starts exhausting: ${countdownLabel(projected)}"
            daysLost != null && daysLost > 0.05 ->
                "loses ${"%.1f".format(daysLost)}d of lifetime" +
                    if (!projected.survivesToReset && baseline.survivesToReset) {
                        " and now dies before reset"
                    } else {
                        ""
                    }
            daysLost != null && daysLost < -0.05 ->
                "gains ${"%.1f".format(-daysLost)}d of lifetime" +
                    if (projected.survivesToReset && !baseline.survivesToReset) {
                        " and now survives to reset"
                    } else {
                        ""
                    }
            else -> "no material change in lifetime"
        }
        return Simulation(
            scenario = scenario,
            baseline = baseline,
            projected = projected,
            projectedAlert = alert(projectedPool, thresholds),
            daysLost = daysLost,
            verdict = verdict,
        )
    }

    /**
     * One-tap scenarios for the simulator, ordered throttle-first so the
     * operator sees the rescue lever before the stress tests. The one-off
     * preset spends a quarter of what is left, scaled to the pool.
     */
    fun whatIfPresets(pool: QuotaPool): List<Pair<String, WhatIfScenario>> = listOf(
        "Throttle to half burn" to WhatIfScenario(burnMultiplier = 0.5),
        "Burn +50%" to WhatIfScenario(burnMultiplier = 1.5),
        "Burn x2" to WhatIfScenario(burnMultiplier = 2.0),
        "One-off batch (25% of remaining)" to
            WhatIfScenario(oneOffUnits = pool.remainingUnits / 4),
    )

    /** Can this pool absorb a one-off task without dropping below reserve? */
    fun canAfford(pool: QuotaPool, taskUnits: Long, reserveRatio: Double = 0.05): Boolean {
        val reserve = (pool.totalUnits * reserveRatio).toLong()
        return pool.remainingUnits - taskUnits >= reserve
    }
}
