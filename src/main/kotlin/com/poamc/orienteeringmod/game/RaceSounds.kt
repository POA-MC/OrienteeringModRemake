package com.poamc.orienteeringmod.game

import com.poamc.orienteeringmod.OrienteeringMod.id
import net.minecraft.core.BlockPos
import net.minecraft.core.Registry
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundSource
import net.minecraft.world.level.Level

/** Electronic feedback shared by start, checkpoint and finish stations. */
object RaceSounds {
    private val electronicPunch = SoundEvent.createVariableRangeEvent(id("electronic_punch"))

    fun register() {
        Registry.register(BuiltInRegistries.SOUND_EVENT, electronicPunch.location, electronicPunch)
    }

    fun playPunch(level: Level, pos: BlockPos) {
        level.playSound(null, pos, electronicPunch, SoundSource.BLOCKS, 1.0f, 1.0f)
    }
}
