package com.magnostico.radarrio

import android.app.Application
import org.osmdroid.config.Configuration
import java.io.File

class RadarRioApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val osmCfg = Configuration.getInstance()
        osmCfg.userAgentValue = "RadarRioAndroid/1.0 (com.magnostico.radarrio)"
        val basePath = File(cacheDir, "osmdroid")
        val tileCache = File(basePath, "tiles")
        tileCache.mkdirs()
        osmCfg.osmdroidBasePath = basePath
        osmCfg.osmdroidTileCache = tileCache
        osmCfg.tileDownloadThreads = 4
        osmCfg.tileFileSystemThreads = 4
        osmCfg.tileDownloadMaxQueueSize = 24
        osmCfg.tileFileSystemMaxQueueSize = 24
    }
}
