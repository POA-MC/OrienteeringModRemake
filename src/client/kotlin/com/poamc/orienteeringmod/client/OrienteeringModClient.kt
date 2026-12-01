package com.poamc.orienteeringmod.client

import net.fabricmc.api.ClientModInitializer

/** Client entry point: map textures, HUD and key bindings. */
object OrienteeringModClient : ClientModInitializer {
    override fun onInitializeClient() {
        CourseMapTextures.register()
        RaceHud.register()
        NavigationKeys.register()
    }
}
