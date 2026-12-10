package com.movtery.zalithlauncher.launch

import net.kdt.pojavlaunch.JMinecraftVersionList
import net.kdt.pojavlaunch.Logger
import java.io.File

/**
 * Runs [FabricCacheRepair] for a launch and puts its outcome in the game log, which is where a player can see
 * why the loader is preparing its jars again.
 */
object FabricBootstrap {
    /**
     * Clears the Fabric cache of [gameDir] when [versionInfo] is a Fabric profile whose cache was prepared for
     * another loader or game version. A non-Fabric profile, or a current cache, does nothing.
     */
    @JvmStatic
    fun repairFabricCache(gameDir: File, versionInfo: JMinecraftVersionList.Version?, versionName: String?) {
        val loaderVersion = FabricCacheRepair.loaderVersionFrom(
            versionInfo?.libraries?.map { it?.name }
        ) ?: return
        val message = FabricCacheRepair.repair(gameDir, loaderVersion, versionName) ?: return
        Logger.appendToLog("Info: $message")
    }
}
