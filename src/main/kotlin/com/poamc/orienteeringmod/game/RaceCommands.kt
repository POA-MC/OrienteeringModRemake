package com.poamc.orienteeringmod.game

import com.poamc.orienteeringmod.cartography.TerrainSketch

import com.poamc.orienteeringmod.mixin.CommandSourceAccessor
import com.poamc.orienteeringmod.race.RaceSession
import com.poamc.orienteeringmod.race.RaceStorage
import com.mojang.brigadier.Command
import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.suggestion.SuggestionProvider
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.commands.SharedSuggestionProvider
import net.minecraft.commands.arguments.coordinates.BlockPosArgument
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer
import java.nio.file.Files

/** The `/ORT` command tree: match lifecycle, course selection, movement and cartography. */
internal object RaceCommands {
    /** Console, operators and players the session treats as organizers may run match commands. */
    private fun organizer(source: CommandSourceStack): Boolean {
        val origin = (source as CommandSourceAccessor).orienteeringCommandSource
        if (origin === source.server) {
            return true
        }
        val player = source.player ?: return false
        if (origin !== player.commandSource()) {
            return false
        }
        val operator = player.isOperator()
        return RaceServer.active?.organizer(player.gameProfile.name, operator) ?: operator
    }

    /** Wrap a command body so errors become chat feedback instead of a stack trace. */
    private fun withFeedback(action: (CommandContext<CommandSourceStack>) -> String) =
        Command<CommandSourceStack> { ctx ->
            val source = ctx.source
            RaceServer.guarded({ source.sendFailure(Component.literal(it)) }) {
                val message = Component.literal(action(ctx))
                source.sendSuccess({ message }, false)
            }
        }

    private val courseNames = SuggestionProvider<CommandSourceStack> { _, builder ->
        SharedSuggestionProvider.suggest(RaceServer.active?.match?.courses.orEmpty().map { it.name }, builder)
    }

    private fun raceNames(filename: String) = SuggestionProvider<CommandSourceStack> { ctx, builder ->
        val root = RaceServer.storage(ctx.source.server).root
        val names = if (Files.isDirectory(root)) {
            Files.newDirectoryStream(root).use { entries ->
                entries.filter { Files.isRegularFile(it.resolve(filename)) }.map { it.fileName.toString() }
            }
        } else {
            emptyList()
        }
        SharedSuggestionProvider.suggest(names, builder)
    }

    fun register() {
        CommandRegistrationCallback.EVENT.register { dispatcher, _, _ ->
            val root = Commands.literal("ORT")
            addMatchCommands(root)
            addCourseCommands(root)
            addMovementCommands(root)
            root.then(checkpointCommand())
            val sketch = Commands.literal("sketch").requires { it.isPlayer && it.server.isSingleplayer }
            root.then(sketch.executes(withFeedback { TerrainSketch.start(it.source.playerOrException) }))
            val registered = dispatcher.register(root)
            dispatcher.register(Commands.literal("ort").redirect(registered))
        }
    }

    private fun addMatchCommands(root: LiteralArgumentBuilder<CommandSourceStack>) {
        root.then(matchCommand("generate", "matchseed.json", RaceStorage::generate))
        root.then(matchCommand("loadMatch", "current-round", RaceStorage::load))
        root.then(managementCommand("openMatch") { _, race ->
            race.setOpen(true)
            "比赛已开放出发"
        })
        root.then(managementCommand("closeMatch") { _, race ->
            race.setOpen(false)
            "比赛已关闭出发"
        })
        root.then(managementCommand("changeMode") { source, race ->
            val mode = race.cycleMode()
            RaceServer.refreshPlayers(source.server)
            "赛事模式已切换为 ${mode.name.lowercase()}"
        })
        root.then(managementCommand("clearPlayers") { source, race ->
            RaceServer.activate(source.server, race.clearPlayers())
            "已清空当前选手记录，保留路线分配"
        })
        val statistics = withFeedback {
            "已导出 ${RaceServer.session().exportStatistics()} 份成绩（0_stat.txt、1_statdetail.txt）"
        }
        root.then(Commands.literal("stat").executes(statistics))
    }

    /** `generate` or `loadMatch`, reusing the singleplayer world name as the default match. */
    private fun matchCommand(
        name: String,
        filename: String,
        load: (RaceStorage, String) -> RaceSession
    ): LiteralArgumentBuilder<CommandSourceStack> {
        fun select(source: CommandSourceStack, raceName: String): String {
            val race = load(RaceServer.storage(source.server), raceName)
            RaceServer.activate(source.server, race)
            return "已载入${race.match.type.displayName} ${race.match.name}，默认路线 ${race.match.defaultCourse}"
        }

        val namedMatch = Commands.argument("match", StringArgumentType.greedyString())
            .suggests(raceNames(filename))
            .executes(withFeedback { ctx -> select(ctx.source, StringArgumentType.getString(ctx, "match")) })
        return Commands.literal(name).requires(::organizer)
            .executes(withFeedback { ctx -> select(ctx.source, ctx.source.server.worldData.levelName) })
            .then(namedMatch)
    }

    /** `openMatch`, `closeMatch`, `changeMode` and `clearPlayers`. */
    private fun managementCommand(name: String, action: (CommandSourceStack, RaceSession) -> String) =
        Commands.literal(name).requires(::organizer)
            .executes(withFeedback { ctx -> action(ctx.source, RaceServer.session()) })

    /** Commands only players may run, always against the active session. */
    private fun playerCommand(name: String, action: (ServerPlayer, RaceSession) -> String) =
        Commands.literal(name).requires { it.isPlayer }
            .executes(withFeedback { ctx -> action(ctx.source.playerOrException, RaceServer.session()) })

    /** `setCourse` for organizers and `changeCourse` for runners, plus `getCourse`. */
    private fun addCourseCommands(root: LiteralArgumentBuilder<CommandSourceStack>) {
        val player = Commands.argument("player", StringArgumentType.word()).suggests { ctx, builder ->
            SharedSuggestionProvider.suggest(ctx.source.onlinePlayerNames, builder)
        }
        val forTarget = courseArgument { ctx, course ->
            val name = StringArgumentType.getString(ctx, "player")
            val target = requireNotNull(ctx.source.server.playerList.getPlayerByName(name)) { "选手 $name 未在线" }
            RaceServer.selectCourse(target, course, true)
        }
        val forSelf = courseArgument { ctx, course ->
            RaceServer.selectCourse(ctx.source.playerOrException, course, false)
        }
        root.then(Commands.literal("setCourse").requires(::organizer).then(player.then(forTarget)))
        root.then(Commands.literal("changeCourse").requires { it.isPlayer }.then(forSelf))
        root.then(playerCommand("getCourse") { runner, race ->
            val name = runner.gameProfile.name
            val course = race.courseFor(runner.uuid, name, runner.isOperator())
            listOfNotNull("你的路线是 ${course.name}", race.groupLabel(name)).joinToString(" · ")
        })
    }

    private fun courseArgument(action: (CommandContext<CommandSourceStack>, String) -> String) =
        Commands.argument("course", StringArgumentType.greedyString()).suggests(courseNames)
            .executes(withFeedback { ctx -> action(ctx, StringArgumentType.getString(ctx, "course")) })

    /** `home`, `back` and `stuck` teleport helpers. */
    private fun addMovementCommands(root: LiteralArgumentBuilder<CommandSourceStack>) {
        root.then(playerCommand("home") { player, race ->
            require(!race.isRunning(player.uuid)) { "比赛中不能使用 home" }
            player.moveToRacePosition(player.raceCenter(race))
            "已返回赛事中心"
        })
        root.then(playerCommand("back") { player, race ->
            val record = race.back(player.uuid, player.raceTick(), player.racePosition(), player::moveToRacePosition)
            "已回到 ${record.label}，罚时 ${race.match.backPenalty} 分钟"
        })
        root.then(playerCommand("stuck") { player, race ->
            val destination = RaceEnvironment.surfaceNear(player, 30) ?: player.raceCenter(race)
            val inRace = race.isRunning(player.uuid)
            race.stuck(player.uuid, player.raceTick(), player.racePosition()) { player.moveToRacePosition(destination) }
            if (inRace) {
                "已脱困，计一次死亡，罚时 ${race.match.deathMinutes} 分钟"
            } else {
                "已脱困"
            }
        })
    }

    /** `setPoint <pos> <code>` used by the checkpoint dialog. */
    private fun checkpointCommand(): LiteralArgumentBuilder<CommandSourceStack> {
        val number = Commands.argument("code", IntegerArgumentType.integer(0, 999)).executes(withFeedback { ctx ->
            val pos = BlockPosArgument.getBlockPos(ctx, "pos")
            val code = IntegerArgumentType.getInteger(ctx, "code")
            CheckpointEditor.assign(ctx.source.playerOrException, pos, code)
            "已设置检查点 $code"
        })
        val position = Commands.argument("pos", BlockPosArgument.blockPos()).then(number)
        return Commands.literal("setPoint").requires { it.isPlayer }.then(position)
    }
}
