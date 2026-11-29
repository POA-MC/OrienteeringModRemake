package com.poamc.orienteeringmod.client

import net.fabricmc.api.ClientModInitializer

object OrienteeringModClient : ClientModInitializer {
    override fun onInitializeClient() {
        CourseMapTextures.register()
        RaceHud.register()
        NavigationKeys.register()
    }
}
