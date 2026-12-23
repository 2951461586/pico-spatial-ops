package com.lizi.spatialops.platform

import com.pico.spatial.ui.platform.stub.SpatialLaunchActivity

/**
 * Launch stub required by the PICO Spatial SDK. The window itself is
 * declared in AndroidManifest.xml (meta-data pico.spatial.windowcontainer.*)
 * and its content in Main.kt's DefaultWindowContainer block; this activity
 * only tells the SDK where to mount it.
 */
class LaunchActivity : SpatialLaunchActivity()
