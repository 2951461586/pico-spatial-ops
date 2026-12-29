package com.lizi.spatialops

import com.lizi.spatialops.domain.OpsStore
import com.lizi.spatialops.ui.AgentBoardWindow
import com.lizi.spatialops.ui.FleetWindow
import com.lizi.spatialops.ui.LogWindow
import com.lizi.spatialops.ui.QuotaWindow
import com.pico.spatial.ui.foundation.dsl.DefaultWindowContainer
import com.pico.spatial.ui.foundation.dsl.Form
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope
import com.pico.spatial.ui.foundation.dsl.WindowContainer

/**
 * Spatial layout of the Ops Room: four planar windows the operator can
 * arrange around themselves in Shared Space.
 *
 * - Default window ("Main", 1600x900 in the manifest): agent board +
 *   dispatch console. Owns the simulation clock.
 * - "quota" window: quota pools ranked by forecast urgency.
 * - "logs" window: triaged incidents, not raw log lines.
 * - "fleet" window: one-glance health score with its deduction drivers.
 *
 * All four render the same [OpsStore], so a dispatch decision, a quota
 * forecast, the incident that caused it and the fleet score always agree.
 */
fun SpatialAppScope.mainApp(store: OpsStore) {
    DefaultWindowContainer {
        AgentBoardWindow(store)
    }
    WindowContainer(
        id = "quota",
        form = Form.Planar,
    ) {
        QuotaWindow(store)
    }
    WindowContainer(
        id = "logs",
        form = Form.Planar,
    ) {
        LogWindow(store)
    }
    WindowContainer(
        id = "fleet",
        form = Form.Planar,
    ) {
        FleetWindow(store)
    }
}
