package com.magnostico.radarrio

import android.app.Application
import org.osmdroid.config.Configuration
import java.io.File

class RadarRioApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val osmCfg = Configuration.getInstance()
        osmCfg.userAgentValue = "RadarRioAndroid/1.2 (com.magnostico.radarrio)"

        val basePath = File(cacheDir, "osmdroid")
        val legacyTiles = File(basePath, "tiles")
        val tileCache = File(basePath, "tiles_v2")
        if (!tileCache.exists()) {
            tileCache.mkdirs()
            // Clear any legacy tile DB that could have been left locked/corrupted from v1.2.0 freezes
            if (legacyTiles.exists()) {
                runCatching { legacyTiles.deleteRecursively() }
            }
        }
        osmCfg.osmdroidBasePath = basePath
        osmCfg.osmdroidTileCache = tileCache
    }
}
