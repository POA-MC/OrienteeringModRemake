package com.poamc.orienteeringmod.game

import com.poamc.orienteeringmod.OrienteeringMod.id
import com.poamc.orienteeringmod.race.CourseType
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking
import net.minecraft.core.UUIDUtil
import net.minecraft.network.codec.ByteBufCodecs
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.server.level.ServerPlayer
import java.util.*

/** Snapshot the client needs to draw the clock, compass and track: match, round, attempt and flags. */
data class NavigationState(
    val match: String, val round: UUID, val attempt: UUID, val flags: Int, val elapsedTicks: Long,
) : CustomPacketPayload {
    override fun type() = TYPE

    /** Test a flag such as [RUNNING], [COMPASS], [SCORE_CLOCK] or [EXPORT]. */
    fun has(flag: Int): Boolean = flags and flag != 0

    companion object {
        const val RUNNING = 1
        const val COMPASS = 2
        const val SCORE_CLOCK = 4
        const val EXPORT = 8
        private val zero = UUID(0, 0)
        val EMPTY = NavigationState("", zero, zero, 0, 0)
        val TYPE = CustomPacketPayload.Type<NavigationState>(id("navigation"))
        val CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, NavigationState::match,
            UUIDUtil.STREAM_CODEC, NavigationState::round,
            UUIDUtil.STREAM_CODEC, NavigationState::attempt,
            ByteBufCodecs.VAR_INT, NavigationState::flags,
            ByteBufCodecs.VAR_LONG, NavigationState::elapsedTicks, ::NavigationState
        )
    }
}

/** Pushes [NavigationState] to clients on join, once per second while running, and after events. */
internal object RaceNavigation {
    fun register() {
        PayloadTypeRegistry.clientboundPlay().register(NavigationState.TYPE, NavigationState.CODEC)
        ServerPlayConnectionEvents.JOIN.register { handler, _, _ -> send(handler.player) }
        ServerTickEvents.END_SERVER_TICK.register tick@{ server ->
            val race = RaceServer.active ?: return@tick
            if (server.tickCount % 20 == 0) {
                server.playerList.players.filter { race.isRunning(it.uuid) }.forEach { send(it) }
            }
        }
    }

    /** Send the current state, optionally requesting a track export after finishing. */
    fun send(player: ServerPlayer, export: Boolean = false) {
        if (ServerPlayNetworking.canSend(player, NavigationState.TYPE)) {
            ServerPlayNetworking.send(player, state(player, export))
        }
    }

    /** Build the payload for one player, including penalty-adjusted elapsed ticks. */
    private fun state(player: ServerPlayer, export: Boolean): NavigationState {
        val race = RaceServer.active ?: return NavigationState.EMPTY
        val run = race.run(player.uuid) ?: return NavigationState.EMPTY
        val course = race.match.course(run.courseName)
        val attempt = run.attemptId?.let(UUID::fromString)
            ?: UUID.nameUUIDFromBytes("${race.roundId}:${player.uuid}:${run.startTick}".toByteArray())
        var flags = 0
        if (run.finishTick == null) {
            flags = NavigationState.RUNNING
            if (race.match.drawCompass) {
                flags = flags or NavigationState.COMPASS
            }
            if (course.type == CourseType.SCORE) {
                flags = flags or NavigationState.SCORE_CLOCK
            }
        }
        if (export && run.finishTick != null) {
            flags = NavigationState.EXPORT
        }
        val minutes = run.deaths.toLong() * race.match.deathMinutes + run.backs.size.toLong() * race.match.backPenalty
        val elapsed = ((run.finishTick ?: player.raceTick()) - run.startTick).coerceAtLeast(0) + minutes * 1200
        return NavigationState(race.match.name, race.roundId, attempt, flags, elapsed)
    }
}
