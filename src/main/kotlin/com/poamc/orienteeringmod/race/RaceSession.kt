package com.poamc.orienteeringmod.race

import java.nio.file.Files
import java.nio.file.Path
import java.util.*

/**
 * Runtime state of one round: the match rules, roster, world mode and every player's entry.
 * All mutations are persisted to `rounds/<round>/players/` before they take effect.
 */
class RaceSession internal constructor(
    val directory: Path,
    private val round: Path,
    val match: RaceMatch,
    private val roster: RaceRoster,
    private var settings: RoundSettings,
    initialPlayers: Map<UUID, PlayerEntry>,
) {
    private val players = initialPlayers.toMutableMap()

    // Offline runners keep their roster slot until the round is cleared.
    private val groupRunnerIds = mutableMapOf<String, UUID>()

    init {
        if (match.type != MatchType.SINGLE) {
            restoreGroupRunners()
        }
    }

    private fun restoreGroupRunners() {
        for ((id, entry) in players) {
            val run = requireNotNull(entry.run) { "队伍存档中存在未出发的选手记录" }
            require(entry.assignedCourse == null && roster.courseOf(run.playerName) == run.courseName) {
                "选手 ${run.playerName} 的存档路线与队伍名册不符"
            }
            require(groupRunnerIds.put(run.playerName, id) == null) { "多个存档占用了 ${run.playerName} 的名额" }
        }
    }

    val roundId: UUID = UUID.fromString(round.fileName.toString())

    val mode: WorldMode get() = settings.mode

    /** Organizers may run the race, open it, switch modes and edit everyone's course. */
    fun organizer(name: String, operator: Boolean) =
        name !in match.spectators && (operator || name in match.admins || mode == WorldMode.ADMIN)

    /** A roster-enabled race only admits listed runners, spectators and organizers. */
    fun admitted(name: String, operator: Boolean): Boolean =
        !match.useRoster || roster.groupOf(name) != null || name in match.spectators || organizer(name, operator)

    /** Resolve the course a player currently runs or will run on their next start. */
    fun courseFor(player: UUID, name: String, operator: Boolean = false): RaceCourse {
        require(name !in match.spectators) { "旁观者没有参赛路线" }
        require(admitted(name, operator)) { "$name 不在本场比赛名册中" }
        val assigned = roster.courseOf(name)
        require(match.type == MatchType.SINGLE || assigned != null) { "$name 没有队伍名额" }
        return match.course(players[player]?.assignedCourse ?: assigned ?: match.defaultCourse)
    }

    /** Team or relay label shown in chat; relays also include the leg number. */
    fun groupLabel(name: String): String? {
        if (match.type == MatchType.SINGLE) {
            return null
        }
        val group = roster.groupOf(name) ?: return null
        return if (match.type == MatchType.RELAY) {
            "${group.name} · 第 ${group.members.indexOfFirst { it.name == name } + 1} 棒"
        } else {
            group.name
        }
    }

    fun run(player: UUID): PlayerRun? = players[player]?.run

    /** True while the player has started but not yet punched the finish. */
    fun isRunning(player: UUID): Boolean = run(player)?.let { it.finishTick == null } == true

    private fun running(player: UUID): PlayerRun = run(player)?.takeIf { it.finishTick == null }
        ?: throw IllegalArgumentException("你当前没有进行中的比赛")

    /** Open or close the start for races that use manual opening. */
    fun setOpen(open: Boolean) {
        require(match.manualOpening) { "本场比赛自动开放" }
        configure(settings.copy(opened = open))
    }

    /** Cycle training → match → admin and persist the new mode. */
    fun cycleMode(): WorldMode {
        configure(settings.copy(mode = mode.next()))
        return mode
    }

    private fun configure(next: RoundSettings) {
        writeJson(round.resolve("settings.json"), next)
        settings = next
    }

    /** Archive the current round and start a fresh one, keeping course assignments. */
    fun clearPlayers(): RaceSession {
        val assignments = players.filterValues { it.assignedCourse != null }.mapValues { it.value.copy(run = null) }
        return RaceStorage(directory.parent).newRound(directory, match, roster.definitions, settings, assignments)
    }

    /**
     * Assign a new course. Organizers may do this at any time; runners only when allowed and not on course.
     * An unfinished run keeps its start, punches and penalties but is graded against the new course.
     */
    fun changeCourse(player: UUID, name: String, course: String, operator: Boolean, byOrganizer: Boolean) {
        require(match.type == MatchType.SINGLE) { "队伍路线由名册固定，不能换线" }
        courseFor(player, name, operator)
        match.course(course)
        if (!byOrganizer) {
            require(!isRunning(player)) { "比赛中无法自行换线" }
            val canChooseCourse = organizer(name, operator) || (!match.useRoster && mode != WorldMode.MATCH)
            require(canChooseCourse) { "当前赛事只允许管理员调整路线" }
        }
        val entry = players[player] ?: PlayerEntry()
        val run = entry.run
        val updated = if (run != null && run.finishTick == null) {
            run.copy(courseName = course)
        } else {
            run
        }
        save(player, PlayerEntry(course, updated))
    }

    /**
     * Start a run at [tick], enforcing mode, roster and relay hand-off rules.
     * [teleport] moves the player when the course sends them to its own start.
     */
    fun start(
        player: UUID, name: String, tick: Long, position: RacePosition? = null, operator: Boolean = false,
        teleport: (RacePosition) -> Unit = {},
    ): PlayerRun {
        requireFileName(name)
        val course = courseFor(player, name, operator)
        require(settings.opened) { "比赛尚未开放出发" }
        require(mode != WorldMode.MATCH || run(player) == null) { "正式比赛只能出发一次" }
        if (match.type != MatchType.SINGLE) {
            val owner = groupRunnerIds[name]
            val previous = run(player)
            require((owner == null || owner == player) && (previous == null || previous.playerName == name)) {
                "该选手或队伍名额已有其他参赛记录"
            }
            if (match.type == MatchType.RELAY) {
                checkHandoff(name)
            }
        }
        val start = if (course.teleportToStart && position != null) {
            RacePosition.at(course.start, position.dimension, 0.5)
        } else {
            position
        }
        val run = PlayerRun(name, course.name, tick, startPosition = start, attemptId = UUID.randomUUID().toString())
        val started = saveRun(player, run) {
            if (course.teleportToStart && start != null) {
                teleport(start)
            }
        }
        if (match.type != MatchType.SINGLE) {
            groupRunnerIds[name] = player
        }
        return started
    }

    private fun groupRun(name: String): PlayerRun? = groupRunnerIds[name]?.let(::run)

    /** A relay leg may only start after the previous leg finished, and a started leg cannot restart. */
    private fun checkHandoff(name: String) {
        val members = requireNotNull(roster.groupOf(name)).members
        val leg = members.indexOfFirst { it.name == name }
        for ((index, member) in members.withIndex()) {
            val run = groupRun(member.name)
            require(index >= leg || run?.finishTick != null) { "请等待第 ${index + 1} 棒 ${member.name} 结束后交棒" }
            require(index <= leg || run == null) { "第 ${index + 1} 棒 ${member.name} 已出发，不能重新起跑" }
        }
    }

    /** Record a control punch on the player's current run. */
    fun punch(player: UUID, code: Int, tick: Long, position: RacePosition? = null) =
        saveRun(player, running(player).punch(code, tick, position))

    /** End the current run and optionally send the player back to the race center. */
    fun finish(player: UUID, tick: Long, returnToCenter: () -> Unit = {}) =
        saveRun(player, running(player).finish(tick), returnToCenter)

    /** Teleport the player back to their last punch (or the start) and count a penalty. */
    fun back(player: UUID, tick: Long, from: RacePosition, teleport: (RacePosition) -> Unit = {}): BackRecord {
        val run = running(player)
        val record = run.back(tick, from, match)
        saveRun(player, run.copy(backs = run.backs + record)) { teleport(record.destination) }
        return record
    }

    /** Escape a stuck spot; counts as a death while on course, free otherwise. */
    fun stuck(player: UUID, tick: Long, from: RacePosition, teleport: () -> Unit = {}) {
        if (isRunning(player)) {
            val run = running(player).recordDeath(tick, from, PenaltyCause.STUCK)
            saveRun(player, run, teleport)
        } else {
            teleport()
        }
    }

    /** Apply the death policy: disqualify immediately or keep running with a penalty and pending respawn. */
    fun died(player: UUID, tick: Long, from: RacePosition, respawn: RacePosition) {
        val run = running(player).recordDeath(tick, from, PenaltyCause.DEATH)
        val abort = match.deathPolicy == DeathPolicy.ABORT
        val finishTick = if (abort) {
            tick
        } else {
            null
        }
        saveRun(player, run.copy(aborted = abort, finishTick = finishTick, pendingRespawn = respawn))
    }

    /** Clear the pending respawn once the player has been moved back into the race. */
    fun respawned(player: UUID) {
        val run = run(player) ?: return
        saveRun(player, run.copy(pendingRespawn = null))
    }

    /** Persist [run] first, then [move]; restore the previous entry if the move fails. */
    private fun saveRun(player: UUID, run: PlayerRun, move: () -> Unit = {}): PlayerRun {
        val previous = players[player]
        save(player, PlayerEntry(previous?.assignedCourse, run))
        try {
            move()
        } catch (failure: RuntimeException) {
            // A missing dimension or a rejected teleport must not consume a start or penalty.
            if (previous != null) {
                save(player, previous)
            } else {
                Files.delete(round.resolve("players/$player.json"))
                players.remove(player)
            }
            throw failure
        }
        return run
    }

    private fun save(player: UUID, entry: PlayerEntry) {
        writeJson(round.resolve("players/$player.json"), entry)
        players[player] = entry
    }

    /**
     * Result shown when a runner right-clicks the main station: writes the receipt file and returns
     * the text for chat. Team and relay races delegate to [GroupResult].
     */
    fun gradeStrip(player: UUID, playerName: String? = null): String {
        if (match.type != MatchType.SINGLE) {
            val name = run(player)?.playerName ?: playerName
            val group = requireNotNull(name?.let(roster::groupOf)) { "你没有队伍名额" }
            val result = GroupResult(match, group, ::groupRun)
            val suffix = if (match.type == MatchType.TEAM) {
                "_teammatch"
            } else {
                ""
            }
            writeAtomically(directory.resolveSibling("${match.name}_$name$suffix.txt"), result.strip().toByteArray())
            return result.strip(name, forChat = true).trimEnd()
        }
        val run = run(player) ?: throw IllegalArgumentException("还没有参赛记录")
        val result = RaceResult.of(match, run) ?: throw IllegalArgumentException("请先到终点完成比赛")
        writeAtomically(directory.resolveSibling("${match.name}_${run.playerName}.txt"), result.strip().toByteArray())
        return result.strip(forChat = true).trimEnd()
    }

    /** Write `0_stat.txt` and `1_statdetail.txt`; returns the number of summary rows. */
    fun exportStatistics(): Int {
        val runs = players.values.mapNotNull { it.run }.sortedBy { it.playerName }
        val rows = if (match.type == MatchType.SINGLE) {
            runs.mapNotNull { RaceResult.of(match, it) }.map { it.summaryRow() to it.splitRow() }
        } else {
            roster.groups.sortedBy { it.name }.mapNotNull { group ->
                GroupResult(match, group, ::groupRun).summaryRow()?.let { it to "" }
            }
        }
        val summary = buildString { rows.forEach { (summaryRow, _) -> appendLine(summaryRow) } }
        val detail = buildString {
            rows.forEach { (_, splitRow) -> appendLine(splitRow) }
            appendLine().appendLine("# Back records")
            appendLine("# match\tplayer\tcourse\tindex\tmatch_time\ttarget\ttarget_x\ttarget_y\ttarget_z\tfrom_x\tfrom_y\tfrom_z")
            for (run in runs) {
                run.backRows(match.name).forEach { appendLine(it) }
            }
        }
        writeAtomically(directory.resolve("0_stat.txt"), summary.toByteArray())
        writeAtomically(directory.resolve("1_statdetail.txt"), detail.toByteArray())
        return rows.size
    }
}
