package com.lizi.spatialops.platform

import android.app.Application
import com.lizi.spatialops.domain.OpsStore
import com.lizi.spatialops.mainApp
import com.pico.spatial.ui.foundation.dsl.launch

/**
 * Application entry point for the PICO Spatial SDK.
 *
 * [launch] registers the container declarations in [mainApp] with the SDK;
 * PICO OS then mounts the DefaultWindowContainer when LaunchActivity starts.
 * The single [OpsStore] lives here so every spatial window shares one fleet
 * state instead of simulating three diverging copies.
 */
class SpatialOpsApplication : Application() {

    val store: OpsStore = OpsStore()

    override fun onCreate() {
        super.onCreate()
        launch { mainApp(store) }
    }
}
