package com.poamc.orienteeringmod.game

import com.poamc.orienteeringmod.race.DeathPolicy
import com.poamc.orienteeringmod.race.RacePosition
import com.poamc.orienteeringmod.race.RaceSession
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.damagesource.DamageTypes
import net.minecraft.world.effect.MobEffectInstance
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.level.GameType
import net.minecraft.world.level.levelgen.Heightmap
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.util.Properties
import java.util.WeakHashMap

/** Applies race-wide rules every tick: roles, food, night vision, fall damage and death handling. */
internal object RaceEnvironment {
    private var forceFoodLevel = false
    private val raceNightVision = WeakHashMap<ServerPlayer, MobEffectInstance>()

    /** Read the server-wide `orienteering.cfg`, creating it with defaults on first start. */
    fun readConfig() {
        forceFoodLevel = false
        val file = FabricLoader.getInstance().configDir.resolve("orienteering.cfg")
        RaceServer.guarded({ LoggerFactory.getLogger("orienteeringmod").warn("无法读取饥饿设置：{}", it) }) {
            if (Files.notExists(file)) {
                Files.createDirectories(file.parent)
                Files.writeString(file, "forceFoodLevel=false\n")
            }
            val config = Properties()
            Files.newBufferedReader(file).use(config::load)
            forceFoodLevel = config.getProperty("forceFoodLevel", "false").trim().toBoolean()
        }
    }

    /** Admit or kick roster outsiders and force spectator or adventure mode where required. */
    fun applyRole(player: ServerPlayer): Boolean {
        if (!player.connection.isAcceptingMessages) {
            return false
        }
        val race = RaceServer.active ?: return true
        val name = player.gameProfile.name
        val operator = player.isOperator()
        if (!race.admitted(name, operator) && player.level().server.isDedicatedServer) {
            player.connection.disconnect(Component.literal("$name 不在本场比赛名册中"))
            return false
        }
        if (name in race.match.spectators) {
            if (!player.isSpectator) {
                player.setGameMode(GameType.SPECTATOR)
            }
            return true
        }
        if (!race.organizer(name, operator) && player.gameMode.gameModeForPlayer != GameType.ADVENTURE) {
            player.setGameMode(GameType.ADVENTURE)
        }
        return true
    }

    fun register() {
        ServerPlayerEvents.JOIN.register { player -> applyRole(player) }
        ServerPlayerEvents.LEAVE.register { player -> updateNightVision(player, false) }
        ServerTickEvents.END_SERVER_TICK.register tick@{ server ->
            val race = RaceServer.active ?: return@tick
            val refreshRoles = server.tickCount % 20 == 0
            for (player in server.playerList.players) {
                updatePlayer(player, race, refreshRoles)
            }
        }
        ServerLivingEntityEvents.ALLOW_DAMAGE.register(::allowDamage)
        ServerLivingEntityEvents.AFTER_DEATH.register { entity, _ ->
            if (entity is ServerPlayer) {
                afterDeath(entity)
            }
        }
        ServerPlayerEvents.AFTER_RESPAWN.register { _, player, alive ->
            if (!alive) {
                afterRespawn(player)
            }
        }
    }

    private fun updatePlayer(player: ServerPlayer, race: RaceSession, refreshRoles: Boolean) {
        val running = race.isRunning(player.uuid)
        if (forceFoodLevel) {
            player.foodData.foodLevel = if (running) {
                15
            } else {
                20
            }
        }
        if (refreshRoles && applyRole(player)) {
            updateNightVision(player, running && race.match.nightVision)
        }
    }

    /** Custom fall damage: heavy falls become lethal void damage, light falls are halved. */
    private fun allowDamage(entity: LivingEntity, source: DamageSource, amount: Float): Boolean {
        if (entity !is ServerPlayer || !source.`is`(DamageTypes.FALL) || RaceServer.active?.match?.customFallDamage != true) {
            return true
        }
        val damage = if (amount > entity.maxHealth / 2) {
            100f
        } else {
            amount / 2
        }
        entity.hurtServer(entity.level(), entity.damageSources().fellOutOfWorld(), damage)
        return false
    }

    /** Record the death and pick where the runner comes back: near the body or at the center. */
    private fun afterDeath(player: ServerPlayer) {
        val race = RaceServer.active ?: return
        if (!race.isRunning(player.uuid)) {
            return
        }
        val abort = race.match.deathPolicy == DeathPolicy.ABORT
        val respawn = if (abort) {
            player.raceCenter(race)
        } else {
            surfaceNear(player, race.match.spawnRadius) ?: player.raceCenter(race)
        }
        RaceServer.guarded(player::tell) {
            race.died(player.uuid, player.raceTick(), player.racePosition(), respawn)
            RaceNavigation.send(player)
            val message = if (abort) {
                "本次比赛因死亡取消资格"
            } else {
                "死亡罚时 ${race.match.deathMinutes} 分钟"
            }
            player.tell(message)
        }
    }

    /** Move the player to the respawn point stored at death time. */
    private fun afterRespawn(player: ServerPlayer) {
        val race = RaceServer.active ?: return
        val destination = race.run(player.uuid)?.pendingRespawn ?: return
        RaceServer.guarded(player::tell) {
            player.moveToRacePosition(destination)
            race.respawned(player.uuid)
        }
    }

    /** Add or remove the hidden race night vision effect without touching potions the player owns. */
    private fun updateNightVision(player: ServerPlayer, enabled: Boolean) {
        val current = player.getEffect(MobEffects.NIGHT_VISION)
        val owned = current != null && current === raceNightVision[player] &&
                current.isAmbient && !current.isVisible && current.amplifier == 0 && current.duration in 1..310
        if (!enabled) {
            if (owned) {
                player.removeEffect(MobEffects.NIGHT_VISION)
            }
            raceNightVision.remove(player)
            return
        }
        if (current == null || (owned && current.duration < 250)) {
            player.addEffect(MobEffectInstance(MobEffects.NIGHT_VISION, 310, 0, true, false))
            player.getEffect(MobEffects.NIGHT_VISION)?.let { raceNightVision[player] = it }
        }
    }

    /** Find a random standable surface within [radius] of the player, or null if none is loaded. */
    fun surfaceNear(player: ServerPlayer, radius: Int): RacePosition? {
        val level = player.level()
        val center = player.blockPosition()
        val random = level.random
        val attempts = if (radius == 0) {
            1
        } else {
            32
        }
        repeat(attempts) {
            val dx = kotlin.math.round((random.nextDouble() * 2 - 1) * radius).toInt()
            val dz = kotlin.math.round((random.nextDouble() * 2 - 1) * radius).toInt()
            val x = center.x.toLong() + dx
            val z = center.z.toLong() + dz
            if (x !in -30_000_000..30_000_000 || z !in -30_000_000..30_000_000) {
                return@repeat
            }
            val pos = BlockPos(x.toInt(), center.y, z.toInt())
            if (!level.worldBorder.isWithinBounds(pos) || !level.chunkSource.hasChunk(pos.x shr 4, pos.z shr 4)) {
                return@repeat
            }
            val feet = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, pos)
            val floor = feet.below()
            if (level.getBlockState(floor).isFaceSturdy(level, floor, Direction.UP) &&
                level.getBlockState(feet).isAir && level.getBlockState(feet.above()).isAir
            ) {
                return RacePosition(x + 0.5, feet.y.toDouble(), z + 0.5, level.dimension().identifier().toString())
            }
        }
        return null
    }
}
