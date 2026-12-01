package com.poamc.orienteeringmod.game

import com.poamc.orienteeringmod.OrienteeringMod.id
import com.mojang.serialization.Codec
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry
import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents
import net.fabricmc.fabric.api.event.player.UseBlockCallback
import net.minecraft.core.BlockPos
import net.minecraft.core.Registry
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.core.registries.Registries
import net.minecraft.resources.ResourceKey
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.clock.WorldClocks
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.CreativeModeTabs
import net.minecraft.world.item.Item
import net.minecraft.world.item.ToolMaterial
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.BlockHitResult

/** The race shovel (clears blocks on course with a cooldown) and the sunrise clock item. */
object RaceTools {
    private const val COOLDOWN = 2400
    private val readyAt = AttachmentRegistry.create(id("shovel_ready_at")) { it.persistent(Codec.LONG).copyOnDeath() }
    private val shovelId = id("race_shovel")
    private val shovelKey = ResourceKey.create(Registries.ITEM, shovelId)
    private val clockKey = ResourceKey.create(Registries.ITEM, id("sunrise_clock"))
    private val shovel =
        Item(Item.Properties().setId(shovelKey).shovel(ToolMaterial.DIAMOND, 1.5f, -3f).durability(65536))

    fun register() {
        val clock = Registry.register(BuiltInRegistries.ITEM, clockKey, SunriseClock(Item.Properties().setId(clockKey)))
        Registry.register(BuiltInRegistries.ITEM, shovelKey, shovel)
        CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.TOOLS_AND_UTILITIES).register {
            it.accept(clock)
            it.accept(shovel)
        }
        UseBlockCallback.EVENT.register(::useShovel)
        ServerPlayerEvents.JOIN.register(::restoreCooldown)
        ServerPlayerEvents.AFTER_RESPAWN.register { _, player, _ -> restoreCooldown(player) }
    }

    fun registerClient(isRunning: () -> Boolean) {
        UseBlockCallback.EVENT.register { player, level, hand, hit ->
            if (level.isClientSide && isRunning() && target(player, hand, hit.blockPos) != null) {
                InteractionResult.SUCCESS
            } else {
                InteractionResult.PASS
            }
        }
    }

    /** The block the shovel may clear: not air and not a race station. */
    private fun target(player: Player, hand: InteractionHand, pos: BlockPos): BlockState? {
        if (player.isSpectator || !player.getItemInHand(hand).`is`(shovel)) {
            return null
        }
        return player.level().getBlockState(pos).takeUnless { it.isAir || Stations.kind(it) != null }
    }

    /** Consume the shovel: remove one block without drops while a runner is on course. */
    private fun useShovel(player: Player, level: Level, hand: InteractionHand, hit: BlockHitResult): InteractionResult {
        if (player !is ServerPlayer || level !is ServerLevel) {
            return InteractionResult.PASS
        }
        if (RaceServer.active?.isRunning(player.uuid) != true) {
            return InteractionResult.PASS
        }
        val pos = hit.blockPos
        val state = target(player, hand, pos) ?: return InteractionResult.PASS
        if (remaining(player) > 0 || !player.mayInteract(level, pos) || !player.isWithinBlockInteractionRange(
                pos,
                0.0
            )
        ) {
            return InteractionResult.FAIL
        }
        if (!removeWithoutDrops(level, pos, state)) {
            return InteractionResult.FAIL
        }
        player.setAttached(readyAt, player.raceTick() + COOLDOWN)
        player.cooldowns.addCooldown(shovelId, COOLDOWN)
        player.tell("赛事铲已使用，两分钟后可再次使用")
        return InteractionResult.SUCCESS
    }

    private fun removeWithoutDrops(level: ServerLevel, pos: BlockPos, state: BlockState): Boolean {
        val flags = Block.UPDATE_ALL or Block.UPDATE_SUPPRESS_DROPS or Block.UPDATE_SKIP_BLOCK_ENTITY_SIDEEFFECTS
        val replacement = state.fluidState.createLegacyBlock()
        if (replacement == state || !level.setBlock(pos, replacement, flags)) {
            return false
        }
        level.levelEvent(2001, pos, Block.getId(state))
        return true
    }

    private fun remaining(player: ServerPlayer): Int =
        (player.getAttachedOrElse(readyAt, 0L) - player.raceTick()).coerceIn(0L, COOLDOWN.toLong()).toInt()

    private fun restoreCooldown(player: ServerPlayer) {
        val ticks = remaining(player)
        if (ticks > 0) {
            player.cooldowns.addCooldown(shovelId, ticks)
        }
    }
}

/** Right-click to move the overworld clock to sunrise without changing the race clock. */
private class SunriseClock(properties: Properties) : Item(properties) {
    override fun use(level: Level, player: Player, hand: InteractionHand): InteractionResult {
        if (level is ServerLevel) {
            val clock = level.registryAccess().getOrThrow(WorldClocks.OVERWORLD)
            val dayStart = Math.floorDiv(level.overworldClockTime, 24000L) * 24000L
            level.clockManager().setTotalTicks(clock, dayStart + 23250L)
        }
        return InteractionResult.SUCCESS
    }
}
