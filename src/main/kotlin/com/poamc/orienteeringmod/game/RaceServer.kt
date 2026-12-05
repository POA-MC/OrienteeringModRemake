package com.poamc.orienteeringmod.game

import com.poamc.orienteeringmod.race.RacePosition
import com.poamc.orienteeringmod.race.RaceSession
import com.poamc.orienteeringmod.race.RaceStorage
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.players.NameAndId
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files

/** Server-side entry point; holds the active [RaceSession] and routes station interactions. */
object RaceServer {
    private val logger = LoggerFactory.getLogger("orienteeringmod")
    internal var active: RaceSession? = null
        private set

    internal fun storage(server: MinecraftServer) = RaceStorage(server.serverDirectory.resolve(".orienteering"))
    /** The active session, or an error asking the operator to generate or load one first. */
    internal fun session(): RaceSession = active ?: throw IllegalArgumentException("请先生成或载入一场比赛")

    fun register() {
        ServerLifecycleEvents.SERVER_STARTED.register { server ->
            RaceEnvironment.readConfig()
            val name = server.worldData.levelName
            val storage = storage(server)
            if (server.isSingleplayer && Files.isRegularFile(storage.root.resolve(name).resolve("current-round"))) {
                guarded({ logger.warn("无法载入比赛 {}", it) }) { activate(server, storage.load(name)) }
            }
        }
        ServerLifecycleEvents.SERVER_STOPPED.register { active = null }
        RaceCommands.register()
        RaceEnvironment.register()
        RaceNavigation.register()
    }

    /** Swap in a new session and re-apply roles and navigation for everyone online. */
    internal fun activate(server: MinecraftServer, next: RaceSession) {
        active = next
        refreshPlayers(server)
    }

    /** Re-evaluate game modes, commands and navigation after a mode change. */
    internal fun refreshPlayers(server: MinecraftServer) {
        for (player in server.playerList.players.toList()) {
            if (RaceEnvironment.applyRole(player)) {
                server.commands.sendCommands(player)
                RaceNavigation.send(player)
            }
        }
    }

    /** Run [action], translating data and file errors into feedback for the player. Returns 1 on success. */
    internal fun guarded(onError: (String) -> Unit, action: () -> Unit): Int {
        try {
            action()
            return 1
        } catch (e: IllegalArgumentException) {
            onError(e.message ?: "赛事数据无效")
        } catch (e: IOException) {
            logger.warn("赛事文件读写失败", e)
            onError("赛事文件读写失败：${e.message}")
        }
        return 0
    }

    /** Change a player's course and hand out the matching map images. */
    internal fun selectCourse(player: ServerPlayer, course: String, byOrganizer: Boolean): String {
        val race = session()
        val name = player.gameProfile.name
        race.changeCourse(player.uuid, name, course, player.isOperator(), byOrganizer)
        var mapStatus = ""
        guarded({ mapStatus = it }) { mapStatus = CourseMaps.give(race, player, course) }
        RaceNavigation.send(player)
        val message = "$name 的路线为 $course。$mapStatus"
        if (byOrganizer) {
            player.tell(message)
        }
        return message
    }

    /** Right-click handler for a station block; unnumbered checkpoints open the numbering dialog. */
    fun use(kind: Station, player: ServerPlayer, pos: BlockPos) {
        guarded(player::tell) {
            val level = player.level()
            val checkpoint = level.getBlockEntity(pos) as? CheckpointEntity
            if (kind == Station.CHECKPOINT && checkpoint != null && checkpoint.code < 0) {
                CheckpointEditor.open(player, pos)
                return@guarded
            }
            player.tell(useRaceStation(kind, player, checkpoint))
            when (kind) {
                Station.START, Station.CHECKPOINT, Station.FINISH -> RaceSounds.playPunch(level, pos)
                else -> {}
            }
        }
    }

    /** Start, punch, finish, show results or hand out maps, depending on the station. */
    private fun useRaceStation(kind: Station, player: ServerPlayer, checkpoint: CheckpointEntity?): String {
        val race = session()
        val tick = player.raceTick()
        val name = player.gameProfile.name
        return when (kind) {
            Station.START -> {
                startRace(race, player, tick)
            }

            Station.CHECKPOINT -> {
                val code = requireNotNull(checkpoint) { "检查点数据缺失" }.code
                race.punch(player.uuid, code, tick, player.racePosition())
                "打卡 $code"
            }

            Station.FINISH -> {
                race.finish(player.uuid, tick) { player.moveToRacePosition(player.raceCenter(race)) }
                RaceNavigation.send(player)
                "已冲线，请到主站查看成绩"
            }

            Station.RESULTS -> {
                race.gradeStrip(player.uuid, name).also { RaceNavigation.send(player, export = true) }
            }

            Station.MAPS -> {
                CourseMaps.give(race, player, race.courseFor(player.uuid, name, player.isOperator()).name)
            }
        }
    }

    private fun startRace(race: RaceSession, player: ServerPlayer, tick: Long): String {
        val name = player.gameProfile.name
        val run =
            race.start(player.uuid, name, tick, player.racePosition(), player.isOperator(), player::moveToRacePosition)
        RaceNavigation.send(player)
        val course = race.match.course(run.courseName)
        return listOfNotNull("出发！路线 ${course.name}", race.groupLabel(name), course.welcome).joinToString("\n")
    }
}

internal fun ServerPlayer.tell(text: String) = sendSystemMessage(Component.literal(text))
internal fun ServerPlayer.isOperator(): Boolean {
    val profile = NameAndId(gameProfile)
    val server = level().server
    return server.playerList.isOp(profile) || server.isSingleplayerOwner(profile)
}

/** Game-tick clock shared by every race, taken from the overworld. */
internal fun ServerPlayer.raceTick() = level().server.overworld().gameTime

/** The player's position tagged with the current dimension. */
internal fun ServerPlayer.racePosition() = RacePosition(x, y, z, level().dimension().identifier().toString())

/** The configured race center (the match `spawn`) in the player's dimension wrapper. */
internal fun ServerPlayer.raceCenter(race: RaceSession) =
    RacePosition.at(race.match.spawn, level().server.overworld().dimension().identifier().toString())

/** Teleport across dimensions to a saved race position and clear accumulated fall distance. */
internal fun ServerPlayer.moveToRacePosition(pos: RacePosition) {
    val world = level().server.allLevels.firstOrNull { it.dimension().identifier().toString() == pos.dimension }
    requireNotNull(world) { "赛事位置所在维度未加载：${pos.dimension}" }
    require(teleportTo(world, pos.x, pos.y, pos.z, emptySet(), yRot, xRot, false)) { "无法传送到赛事位置" }
    resetFallDistance()
}
