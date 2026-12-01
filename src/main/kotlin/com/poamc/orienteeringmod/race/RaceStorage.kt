package com.poamc.orienteeringmod.race

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.*
import kotlin.io.path.nameWithoutExtension

/** Shared JSON settings: tolerate unknown keys so older saves keep loading. */
internal val raceJson = Json { ignoreUnknownKeys = true }

/** Reject names that are empty, control characters or path separators before using them as files. */
fun requireFileName(name: String): String {
    require(
        name.isNotBlank() && name !in setOf(
            ".",
            ".."
        ) && name.none { it.isISOControl() || it == '/' || it == '\\' }) {
        "无效的文件名：$name"
    }
    return name
}

/** Write through a temp file and rename, falling back to a plain replace without atomic moves. */
fun writeAtomically(path: Path, bytes: ByteArray) {
    Files.createDirectories(path.parent)
    val temp = Files.createTempFile(path.parent, ".ort-", ".tmp")
    try {
        Files.write(temp, bytes)
        try {
            Files.move(temp, path, ATOMIC_MOVE, REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp, path, REPLACE_EXISTING)
        }
    } finally {
        Files.deleteIfExists(temp)
    }
}

@Serializable
private data class RoundDefinition(
    val format: Int, val match: RaceMatch,
    val roster: Map<String, String> = emptyMap(), // Formats 1 and 2 stored individual assignments.
    val groups: List<RosterGroup> = emptyList(),
)

@Serializable
internal data class RoundSettings(val mode: WorldMode, val opened: Boolean)

@Serializable
internal data class PlayerEntry(val assignedCourse: String? = null, val run: PlayerRun? = null)

internal inline fun <reified T> writeJson(path: Path, value: T) =
    writeAtomically(path, raceJson.encodeToString(value).toByteArray())

/** Reads and writes race directories under `.orienteering`, one `rounds/<id>/` per generation. */
class RaceStorage(val root: Path) {
    /** Build a new round from `matchseed.json` and, when enabled, `roster.json`. */
    fun generate(name: String): RaceSession {
        val directory = root.resolve(requireFileName(name))
        val match = raceJson.decodeFromString<RaceMatch>(Files.readString(directory.resolve("matchseed.json")))
        val groups = if (match.useRoster) {
            raceJson.decodeFromString<RosterFile>(Files.readString(directory.resolve("roster.json"))).groups
        } else {
            emptyList()
        }
        return newRound(directory, match, groups, RoundSettings(match.mode, !match.manualOpening), emptyMap())
    }

    /** Materialize a new round directory and point `current-round` at it. */
    internal fun newRound(
        directory: Path, match: RaceMatch, groups: List<RosterGroup>,
        settings: RoundSettings, players: Map<UUID, PlayerEntry>,
    ): RaceSession {
        val id = UUID.randomUUID().toString()
        val round = directory.resolve("rounds").resolve(id)
        val session = RaceSession(directory, round, match, RaceRoster(match, groups), settings, players)
        Files.createDirectories(round.resolve("players"))
        writeJson(round.resolve("match.json"), RoundDefinition(3, match, groups = groups))
        writeJson(round.resolve("settings.json"), settings)
        for ((player, entry) in players) {
            writeJson(round.resolve("players/$player.json"), entry)
        }
        // The pointer is the commit point for generate and clearPlayers.
        writeAtomically(directory.resolve("current-round"), id.toByteArray())
        return session
    }

    /** Reload the round referenced by `current-round`, migrating older save formats. */
    fun load(name: String): RaceSession {
        val directory = root.resolve(requireFileName(name))
        val id = UUID.fromString(Files.readString(directory.resolve("current-round")).trim())
        val round = directory.resolve("rounds").resolve(id.toString())
        val definition = raceJson.decodeFromString<RoundDefinition>(Files.readString(round.resolve("match.json")))
        require(definition.format in 1..3) { "未知的比赛存档版本 ${definition.format}" }
        // Version one did not store a fall-damage option or apply custom damage.
        val match = if (definition.format == 1) {
            definition.match.copy(customFallDamage = false)
        } else {
            definition.match
        }
        val settingsFile = round.resolve("settings.json")
        val settings = if (definition.format == 1 && Files.notExists(settingsFile)) {
            RoundSettings(match.mode, true)
        } else {
            raceJson.decodeFromString<RoundSettings>(Files.readString(settingsFile))
        }
        val entries = mutableMapOf<UUID, PlayerEntry>()
        Files.newDirectoryStream(round.resolve("players"), "*.json").use { files ->
            for (file in files) {
                val entry = readPlayer(file, match)
                entries[UUID.fromString(file.nameWithoutExtension)] = entry
            }
        }
        val groups = if (definition.format == 3) {
            definition.groups
        } else {
            definition.roster.map { (name, course) ->
                RosterGroup(name, listOf(course))
            }
        }
        return RaceSession(directory, round, match, RaceRoster(match, groups), settings, entries)
    }

    private fun readPlayer(file: Path, match: RaceMatch): PlayerEntry {
        val data = raceJson.parseToJsonElement(Files.readString(file)).jsonObject
        val entry = if ("startTick" in data) {
            PlayerEntry(run = raceJson.decodeFromJsonElement<PlayerRun>(data))
        } else {
            raceJson.decodeFromJsonElement<PlayerEntry>(data)
        }
        entry.assignedCourse?.let(match::course)
        entry.run?.let {
            requireFileName(it.playerName)
            match.course(it.courseName)
        }
        require(entry.run != null || entry.assignedCourse != null) { "无效的选手记录：${file.fileName}" }
        return entry
    }
}
