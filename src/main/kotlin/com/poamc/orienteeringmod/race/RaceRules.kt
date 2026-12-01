package com.poamc.orienteeringmod.race

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.Locale

/** Match formats: solo runners, relay legs, or a team sharing one course. */
@Serializable
enum class MatchType(val displayName: String) {
    @SerialName("single")
    SINGLE("个人赛"),

    @SerialName("relay")
    RELAY("接力赛"),

    @SerialName("team")
    TEAM("团队赛"),
}

/** How a course is scored. Ordered courses need every control in sequence. */
@Serializable
enum class CourseType(val column: String, val ordered: Boolean) {
    @SerialName("classic")
    CLASSIC("Classic", ordered = true),

    @SerialName("fullpoint")
    FULL_POINT("Full point", ordered = false),

    @SerialName("score")
    SCORE("Score", ordered = false),

    @SerialName("team")
    TEAM("Team", ordered = true),
}

/** Access level for the current round; organizers cycle through the three. */
@Serializable
enum class WorldMode {
    @SerialName("training")
    TRAINING,

    @SerialName("match")
    MATCH,

    @SerialName("admin")
    ADMIN;

    /** Advance to the next mode in training → match → admin order. */
    fun next(): WorldMode = entries[(ordinal + 1) % entries.size]
}

/** What happens when a runner dies mid-race: time penalty or disqualification. */
@Serializable
enum class DeathPolicy {
    @SerialName("penalty")
    PENALTY,

    @SerialName("abort")
    ABORT
}

/** One course from `matchseed.json`: control order, time limit and scoring options. */
@Serializable
data class RaceCourse(
    val name: String,
    @SerialName("cplist") val checkpoints: List<Int>,
    @SerialName("validtime") val minutes: Int,
    @SerialName("coursetype") val type: CourseType = CourseType.CLASSIC,
    val start: List<Int> = listOf(0, 0, 0),
    @SerialName("needteleport") val teleportToStart: Boolean = false,
    val welcome: String? = null,
    @SerialName("defaultscoresetting") val defaultScores: Boolean = true,
    @SerialName("scorelist") val scores: List<Int> = emptyList(),
    @SerialName("overtimepermit") val overtimeMinutes: Int = 0,
    @SerialName("overtimepenalty") val pointsPerOvertimeMinute: Int = 0,
    @SerialName("partitionedcp") val sharedCheckpoints: List<Int>? = null,
) {
    init {
        require(name.isNotBlank() && name.none(Char::isISOControl)) { "路线名无效" }
        require(checkpoints.all { it in 0..999 }) { "路线 $name 的点号必须在 0–999 之间" }
        require(minutes >= 0 && start.size == 3) { "请检查路线 $name 的 validtime 和 start" }
        if (type == CourseType.TEAM) {
            requireNotNull(sharedCheckpoints) { "团队路线 $name 缺少 partitionedcp，无分点时填写 []" }
            require(sharedCheckpoints.all { it in 0..999 } && sharedCheckpoints.distinct().size == sharedCheckpoints.size) {
                "路线 $name 的 partitionedcp 需要填写互不重复的 0–999 点号"
            }
        }
        if (type == CourseType.SCORE) {
            require(defaultScores || scores.size == checkpoints.size) { "路线 $name 的 scorelist 与 cplist 长度不同" }
            require(overtimeMinutes >= 0 && pointsPerOvertimeMinute >= 0) { "路线 $name 的超时设置不能为负数" }
        }
    }

    /** Points for the control at [index], derived from its code or from `scorelist`. */
    internal fun pointsAt(index: Int): Int = if (defaultScores) {
        checkpoints[index] / 10
    } else {
        scores[index]
    }
}

/** Parsed `matchseed.json`: format, courses, spawn, admins and race-wide rules. */
@Serializable
data class RaceMatch(
    val version: Int,
    @SerialName("matchname") val name: String,
    @SerialName("matchtype") val type: MatchType,
    @SerialName("defaultcourse") val defaultCourse: String,
    val courses: List<RaceCourse>,
    val spawn: List<Int>,
    @SerialName("worldmode") val mode: WorldMode = WorldMode.TRAINING,
    @SerialName("useplayerroster") val useRoster: Boolean = false,
    @SerialName("announcestart") val manualOpening: Boolean = false,
    @SerialName("deathpolicy") val deathPolicy: DeathPolicy = DeathPolicy.PENALTY,
    @SerialName("deathpenalty") val deathPenalty: Int = 0,
    @SerialName("backpenalty") val backPenalty: Int = 5,
    @SerialName("spawnradius") val spawnRadius: Int = 0,
    @SerialName("nightvision") val nightVision: Boolean = false,
    @SerialName("customfalldamage") val customFallDamage: Boolean = true,
    @SerialName("admin") val admins: Set<String> = emptySet(),
    @SerialName("spectator") val spectators: Set<String> = emptySet(),
    @SerialName("drawcompass") val drawCompass: Boolean = false,
) {
    init {
        require(version == 4) { "目前支持 version 4 的赛事配置" }
        require(type == MatchType.SINGLE || useRoster) { "${type.displayName}需要启用 useplayerroster" }
        require(type == MatchType.TEAM || courses.none { it.type == CourseType.TEAM }) { "team 路线只能用于团队赛" }
        requireFileName(name)
        require(spawn.size == 3 && spawnRadius >= 0) { "请检查 spawn 和 spawnradius" }
        require(deathPenalty >= 0 && backPenalty >= 0) { "罚时不能为负数" }
        require(admins.intersect(spectators).isEmpty()) { "管理员和旁观者名单重合" }
        require(courses.map { it.name }.distinct().size == courses.size) { "路线名重复" }
        require(courses.any { it.name == defaultCourse }) { "找不到默认路线 $defaultCourse" }
    }

    fun course(name: String): RaceCourse = courses.firstOrNull { it.name == name }
        ?: throw IllegalArgumentException("找不到路线 $name")

    /** Death penalty in minutes, or zero when deaths disqualify instead. */
    val deathMinutes: Int
        get() = if (deathPolicy == DeathPolicy.PENALTY) {
            deathPenalty
        } else {
            0
        }
}

/** A point in the world plus the dimension needed to teleport back to it. */
@Serializable
data class RacePosition(val x: Double, val y: Double, val z: Double, val dimension: String = "minecraft:overworld") {
    companion object {
        /** Build a position from block coordinates, optionally offset toward the block center. */
        fun at(coords: List<Int>, dimension: String, offset: Double = 0.0) =
            RacePosition(coords[0] + offset, coords[1] + offset, coords[2] + offset, dimension)
    }

    /** Tab-separated `x y z` columns used by the statistics files. */
    fun columns(): String = String.format(Locale.ROOT, "%.1f\t%.1f\t%.1f", x, y, z)

    /** Comma-separated `x, y, z` coordinates for chat messages. */
    fun coordinates(): String = String.format(Locale.ROOT, "%.1f, %.1f, %.1f", x, y, z)
}

/** One control punch: code, match tick and where the runner stood. */
@Serializable
data class Punch(val code: Int, val tick: Long, val position: RacePosition? = null)

/** A `/ORT back` teleport: where the runner was and where they were sent. */
@Serializable
data class BackRecord(val tick: Long, val label: String, val destination: RacePosition, val from: RacePosition)

/** Reasons a runner may receive a death penalty while on course. */
@Serializable
enum class PenaltyCause { DEATH, STUCK }

/** A death or `/ORT stuck` event kept for the detailed results. */
@Serializable
data class DeathRecord(val tick: Long, val position: RacePosition, val cause: PenaltyCause)

/** One runner's attempt on one course, from start punch to finish, plus penalties. */
@Serializable
data class PlayerRun(
    val playerName: String,
    val courseName: String,
    val startTick: Long,
    val punches: List<Punch> = emptyList(),
    val finishTick: Long? = null,
    val startPosition: RacePosition? = null,
    val deaths: Int = 0,
    val backs: List<BackRecord> = emptyList(),
    val aborted: Boolean = false,
    val pendingRespawn: RacePosition? = null,
    val deathRecords: List<DeathRecord> = emptyList(),
    val attemptId: String? = null,
) {
    /** Add a death and record where it happened. */
    fun recordDeath(tick: Long, position: RacePosition, cause: PenaltyCause): PlayerRun =
        copy(deaths = deaths + 1, deathRecords = deathRecords + DeathRecord(tick, position, cause))

    /** Append a control punch; rejected once the run has finished. */
    fun punch(code: Int, tick: Long, position: RacePosition? = null): PlayerRun {
        require(finishTick == null && code in 0..999)
        return copy(punches = punches + Punch(code, tick, position))
    }

    /** Mark the run as finished at [tick]. */
    fun finish(tick: Long): PlayerRun {
        require(finishTick == null)
        return copy(finishTick = tick)
    }

    /** Build the `/ORT back` record, targeting the last punch, the start or the race center. */
    fun back(tick: Long, from: RacePosition, match: RaceMatch): BackRecord {
        val last = punches.lastOrNull()
        if (last?.position != null) {
            return BackRecord(tick, "CP ${last.code}", last.position, from)
        }
        val course = match.course(courseName)
        // Stage-one saves contain ticks but no positions.
        val start = startPosition ?: if (course.teleportToStart) {
            RacePosition.at(course.start, "minecraft:overworld", 0.5)
        } else {
            null
        }
        return if (start != null) {
            BackRecord(tick, "START", start, from)
        } else {
            BackRecord(tick, "SPAWN", RacePosition.at(match.spawn, "minecraft:overworld", 0.5), from)
        }
    }

    /**
     * Score the recorded punches against [course]: validate the order, compute ninth-of-a-second splits,
     * add death/back penalties and decide qualification (and points for score courses).
     */
    fun grade(course: RaceCourse, deathMinutes: Int = 0, backMinutes: Int = 0): RaceGrade? {
        val end = finishTick ?: return null
        val splits = mutableListOf<Split>()
        val visitedIndices = mutableSetOf<Int>()
        var accepted = 0
        var previousTick = startTick
        for ((code, tick) in punches) {
            val elapsed = (tick - previousTick).coerceAtLeast(0)
            previousTick = tick
            val previous = splits.lastOrNull()
            if (previous != null && previous.code == code && elapsed < 20) {
                splits[splits.lastIndex] = previous.copy(tenths = previous.tenths + elapsed / 2)
                continue
            }
            val correct = if (course.type.ordered) {
                course.checkpoints.getOrNull(accepted) == code
            } else {
                val index = course.checkpoints.indexOf(code)
                index >= 0 && visitedIndices.add(index)
            }
            if (correct) {
                accepted++
            }
            splits.add(Split(code, elapsed / 2, correct))
        }
        val complete = course.type == CourseType.SCORE || accepted == course.checkpoints.size
        // An abort has no finish punch. In 4.7 the raw clock stops at the last recorded punch.
        if (!aborted) {
            splits.add(Split(null, (end - previousTick).coerceAtLeast(0) / 2, complete))
        }
        val stopTick = if (aborted) {
            previousTick
        } else {
            end
        }
        val raw = (stopTick - startTick).coerceAtLeast(0) / 2
        val total = raw + 600L * (deaths.toLong() * deathMinutes + backs.size.toLong() * backMinutes)
        val limit = course.minutes * 600L
        val isScore = course.type == CourseType.SCORE
        val allowed = if (isScore) {
            limit + course.overtimeMinutes * 600L
        } else {
            limit
        }
        val overtime = (total - limit).coerceAtLeast(0)
        val score = if (isScore) {
            val points = visitedIndices.sumOf { course.pointsAt(it).toLong() }
            points - ((overtime + 599) / 600) * course.pointsPerOvertimeMinute
        } else {
            null
        }
        return RaceGrade(splits, raw, total, !aborted && complete && total <= allowed, score)
    }
}

/** One leg of a result; `code` is null for the closing leg from the last punch to the finish. */
data class Split(val code: Int?, val tenths: Long, val correct: Boolean)

/** Fully scored run: splits, raw and penalized time, qualification and optional score. */
data class RaceGrade(
    val splits: List<Split>,
    val rawTenths: Long,
    val totalTenths: Long,
    val qualified: Boolean,
    val score: Long?
)

/** Format tenths of a second as `HH:MM:SS.t`. */
fun formatRaceTime(tenths: Long): String =
    String.format(Locale.ROOT, "%02d:%02d:%02d.%d", tenths / 36000, tenths / 600 % 60, tenths / 10 % 60, tenths % 10)
