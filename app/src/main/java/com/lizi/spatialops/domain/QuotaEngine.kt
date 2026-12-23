package com.lizi.spatialops.domain

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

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

    /** Can this pool absorb a one-off task without dropping below reserve? */
    fun canAfford(pool: QuotaPool, taskUnits: Long, reserveRatio: Double = 0.05): Boolean {
        val reserve = (pool.totalUnits * reserveRatio).toLong()
        return pool.remainingUnits - taskUnits >= reserve
    }
}
