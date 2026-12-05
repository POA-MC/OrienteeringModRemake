package com.poamc.orienteeringmod

import net.fabricmc.api.ModInitializer
import net.minecraft.resources.Identifier
import com.poamc.orienteeringmod.game.CourseMaps
import com.poamc.orienteeringmod.game.RaceServer
import com.poamc.orienteeringmod.game.RaceSounds
import com.poamc.orienteeringmod.game.Stations
import com.poamc.orienteeringmod.game.RaceTools
import com.poamc.orienteeringmod.cartography.TerrainSketch

/** Common entry point: registers blocks, items, payloads, commands and the active session. */
object OrienteeringMod : ModInitializer {
    const val MOD_ID: String = "orienteeringmod"

    override fun onInitialize() {
        Stations.register()
        CourseMaps.register()
        RaceTools.register()
        RaceSounds.register()
        RaceServer.register()
        TerrainSketch.register()
    }

    fun id(path: String): Identifier = Identifier.fromNamespaceAndPath(MOD_ID, path)
}
