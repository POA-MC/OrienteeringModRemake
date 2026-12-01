package com.poamc.orienteeringmod.race

import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import java.util.*
import kotlin.test.*

class IndividualMeetTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val store get() = RaceStorage(temporary.root.toPath())
    private val alice = UUID.randomUUID()
    private val origin = RacePosition(3.25, -43.0, 18.75)
    private val cp = RacePosition(11.25, 65.0, 0.5, "minecraft:the_nether")

    private fun example(): RaceSession {
        val directory = Files.createDirectory(store.root.resolve("demo"))
        for (file in listOf("matchseed.json", "roster.json")) {
            Files.copy(Path.of("examples/individual-demo", file), directory.resolve(file))
        }
        return store.generate("demo")
    }

    @Test
    fun fullPointAcceptsReverseOrderButRequiresEachControl() {
        val course = RaceCourse("all", listOf(31, 32), 10, CourseType.FULL_POINT)
        val run = PlayerRun("Alice", "all", 0).punch(32, 20).punch(32, 50).punch(99, 80)
        assertFalse(run.finish(100).grade(course)!!.qualified)
        val grade = run.punch(31, 120).finish(140).grade(course)!!
        assertTrue(grade.qualified)
        assertEquals(listOf(true, false, false, true, true), grade.splits.map { it.correct })
    }

    @Test
    fun scoreUsesDistinctControlsAndRoundsUpAdjustedOvertime() {
        val course = RaceCourse(
            "p", listOf(31, 132), 1, CourseType.SCORE, defaultScores = false,
            scores = listOf(4, 7), overtimeMinutes = 1, pointsPerOvertimeMinute = 12
        )
        val run = PlayerRun("Bob", "p", 0).punch(31, 1).punch(132, 3).punch(31, 30).punch(98, 51)
        fun grade(tick: Long) = run.finish(tick).grade(course)!!
        assertEquals(11L, grade(1200).score)
        assertEquals(-1L, grade(1202).score)
        assertTrue(grade(2400).qualified)
        assertFalse(grade(2402).qualified)
        assertEquals(-13L, grade(2402).score)
        assertEquals(-1L, run.copy(deaths = 1).finish(52).grade(course, deathMinutes = 1)!!.score)
        val defaults = course.copy(defaultScores = true)
        assertEquals(16L, run.finish(60).grade(defaults)!!.score)
    }

    @Test
    fun rosterOpeningAssignmentsModesAndClearSurviveReload() {
        var race = example()
        val bob = UUID.randomUUID()
        assertEquals("points", race.courseFor(bob, "Bob").name)
        assertFalse(race.admitted("Stranger", false))
        assertTrue(race.admitted("Stranger", true))
        assertTrue(race.admitted("Observer", false))
        assertTrue(race.organizer("Organizer", false))
        assertFailsWith<IllegalArgumentException> { race.start(bob, "Bob", 0) }
        race.setOpen(true)
        assertFailsWith<IllegalArgumentException> { race.start(UUID.randomUUID(), "Observer", 0) }
        assertFailsWith<IllegalArgumentException> {
            race.changeCourse(
                bob, "Bob", "all",
                operator = false,
                byOrganizer = false
            )
        }
        race.start(alice, "Alice", 0, origin)
        race.punch(alice, 32, 30, cp)
        race.setOpen(false)
        race.changeCourse(alice, "Alice", "points", operator = false, byOrganizer = true)
        Files.delete(race.directory.resolve("roster.json"))
        race = store.load("demo")
        assertEquals(0L, race.run(alice)!!.startTick)
        assertEquals(cp, race.run(alice)!!.punches.single().position)
        assertEquals("points", race.run(alice)!!.courseName)
        assertFailsWith<IllegalArgumentException> { race.start(bob, "Bob", 40) }
        race.finish(alice, 50)
        race.changeCourse(alice, "Alice", "all", operator = false, byOrganizer = true)
        race = store.load("demo")
        assertEquals("points", race.run(alice)!!.courseName)
        assertEquals("all", race.courseFor(alice, "Alice").name)
        race.setOpen(true)
        race.start(alice, "Alice", 60)
        assertTrue(race.run(alice)!!.punches.isEmpty())
        assertEquals(WorldMode.MATCH, race.cycleMode())
        assertFailsWith<IllegalArgumentException> { race.start(alice, "Alice", 65) }
        race.changeCourse(alice, "Alice", "points", operator = false, byOrganizer = true)
        race.clearPlayers()
        race = store.load("demo")
        assertNull(race.run(alice))
        assertEquals(WorldMode.MATCH, race.mode)
        assertEquals("points", race.start(alice, "Alice", 80).courseName)
        assertEquals(WorldMode.ADMIN, race.cycleMode())
        assertTrue(race.organizer("Stranger", false))
        assertEquals(WorldMode.TRAINING, race.cycleMode())
    }

    @Test
    fun backUsesRealPositionsAndIncludesInProgressRecordsInExports() {
        var race = example()
        race.setOpen(true)
        race.start(alice, "Alice", 100, origin)
        val first = race.back(alice, 120, cp)
        assertEquals("START", first.label)
        assertEquals(origin, first.destination)
        race.punch(alice, 32, 150, cp)
        race = store.load("demo")
        val second = race.back(alice, 160, origin)
        assertEquals("CP 32", second.label)
        assertEquals(cp, second.destination)
        assertEquals(0, race.exportStatistics())
        val backRows =
            Files.readAllLines(race.directory.resolve("1_statdetail.txt")).filter { it.startsWith("individual-demo") }
        assertEquals(2, backRows.size)
        assertEquals(listOf("1", "00:00:01.0", "START", "3.3", "-43.0", "18.8"), backRows[0].split('\t').subList(3, 9))
        race.stuck(alice, 165, cp)
        race.died(alice, 170, cp, origin)
        race = store.load("demo")
        assertEquals(origin, race.run(alice)!!.pendingRespawn)
        assertEquals(
            listOf(DeathRecord(165, cp, PenaltyCause.STUCK), DeathRecord(170, cp, PenaltyCause.DEATH)),
            race.run(alice)!!.deathRecords
        )
        race.respawned(alice)
        race.punch(alice, 31, 180, cp)
        race.finish(alice, 200)
        assertEquals(1, race.exportStatistics())
        val row = Files.readString(race.directory.resolve("0_stat.txt")).trim().split('\t')
        assertEquals(listOf("00:00:05.0", "2", "2", "00:06:05.0", "T"), row.drop(4))
        val strip = race.gradeStrip(alice)
        assertFalse('\t' in strip)
        assertTrue("#2 · 00:00:03.0 · 回到 CP 32 (11.3, 65.0, 0.5) · 原位 (3.3, -43.0, 18.8)" in strip)
        assertTrue(Files.readString(store.root.resolve("individual-demo_Alice.txt")).contains(backRows[1]))
    }

    @Test
    fun disqualificationKeepsPunchesWithoutInventingAFinish() {
        val race = example()
        race.setOpen(true)
        race.start(alice, "Alice", 100, origin)
        race.punch(alice, 32, 125, cp)
        val abortMatch = race.match.copy(deathPolicy = DeathPolicy.ABORT)
        val abortRace = store.newRound(
            race.directory,
            abortMatch,
            listOf(RosterGroup("Alice", listOf("all"))),
            RoundSettings(WorldMode.MATCH, true),
            mapOf(alice to PlayerEntry(run = race.run(alice)))
        )
        abortRace.died(alice, 150, cp, origin)
        val restored = store.load("demo")
        val run = restored.run(alice)!!
        val grade = run.grade(abortMatch.course("all"), abortMatch.deathMinutes)!!
        assertFalse(grade.qualified)
        assertEquals(listOf(32), grade.splits.map { it.code })
        assertEquals(12, grade.totalTenths)
        assertTrue(restored.gradeStrip(alice).contains("DSQ"))
        assertFailsWith<IllegalArgumentException> { restored.start(alice, "Alice", 160) }
    }

    @Test
    fun rejectedTeleportLeavesNoBackPenaltyOrFinish() {
        val race = example()
        race.setOpen(true)
        val original = race.start(alice, "Alice", 100, origin)
        assertFailsWith<IllegalArgumentException> {
            race.back(alice, 120, cp) { throw IllegalArgumentException("dimension unavailable") }
        }
        assertFailsWith<IllegalArgumentException> {
            race.finish(alice, 130) { throw IllegalArgumentException("teleport rejected") }
        }
        assertEquals(original, race.run(alice))
        assertEquals(original, store.load("demo").run(alice))
    }

    @Test
    fun configuredStartRecordsTheArrivalAndFailedStartCanBeRetried() {
        val seed = example()
        val course = seed.match.course("all").copy(teleportToStart = true, start = listOf(4, -20, 5))
        val match = seed.match.copy(courses = listOf(course))
        val race = store.newRound(
            seed.directory,
            match,
            listOf(RosterGroup("Alice", listOf("all"))),
            RoundSettings(WorldMode.MATCH, true),
            emptyMap()
        )
        assertFailsWith<IllegalArgumentException> {
            race.start(alice, "Alice", 100, cp) { throw IllegalArgumentException("teleport rejected") }
        }
        val loaded = store.load("demo")
        assertNull(loaded.run(alice))
        val expected = RacePosition(4.5, -19.5, 5.5, cp.dimension)
        loaded.start(alice, "Alice", 120, cp) { assertEquals(expected, it) }
        val back = loaded.back(alice, 140, cp)
        assertEquals("START", back.label)
        assertEquals(expected, back.destination)
    }

    @Test
    fun stageOneFilesResumeAndUseSpawnOnlyWhenPositionIsMissing() {
        val dir = store.root.resolve("spring")
        val id = UUID.randomUUID().toString()
        val round = dir.resolve("rounds/$id")
        Files.createDirectories(round.resolve("players"))
        Files.writeString(dir.resolve("current-round"), id)
        Files.writeString(
            round.resolve("match.json"),
            """{"format":1,"match":{"version":4,"matchname":"spring","matchtype":"single","defaultcourse":"short","courses":[{"name":"short","cplist":[31,32],"validtime":10}],"spawn":[0,65,2]}}"""
        )
        Files.writeString(
            round.resolve("players/$alice.json"),
            """{"playerName":"Alice","courseName":"short","startTick":100,"punches":[{"code":31,"tick":120}]}"""
        )
        var race = store.load("spring")
        assertFalse(race.match.customFallDamage)
        val back = race.back(alice, 130, cp)
        assertEquals("SPAWN", back.label)
        assertEquals("minecraft:overworld", back.destination.dimension)
        race.punch(alice, 32, 160, cp)
        race.cycleMode()
        race = store.load("spring")
        race.finish(alice, 190)
        assertTrue(race.gradeStrip(alice).contains("合格"))
        assertEquals(WorldMode.MATCH, race.mode)
        assertEquals(listOf(31, 32), race.run(alice)!!.punches.map { it.code })
    }

    @Test
    fun stageTwoIndividualRosterAndInRaceOverrideSurviveUpgradeAndClear() {
        val dir = store.root.resolve("legacy")
        val id = UUID.randomUUID()
        val round = dir.resolve("rounds/$id")
        Files.createDirectories(round.resolve("players"))
        Files.writeString(dir.resolve("current-round"), id.toString())
        val oldMatch = Files.readString(Path.of("examples/individual-demo/matchseed.json"))
        Files.writeString(
            round.resolve("match.json"),
            """{"format":2,"match":$oldMatch,"roster":{"Alice":"all","Bob":"points"}}"""
        )
        Files.writeString(round.resolve("settings.json"), """{"mode":"match","opened":true}""")
        Files.writeString(
            round.resolve("players/$alice.json"),
            """{"assignedCourse":"points","run":{"playerName":"Alice","courseName":"points","startTick":100,"punches":[{"code":31,"tick":120}]}}"""
        )

        val race = store.load("legacy")
        assertEquals("points", race.courseFor(alice, "Alice").name)
        assertEquals("points", race.courseFor(UUID.randomUUID(), "Bob").name)
        race.punch(alice, 32, 140)
        race.finish(alice, 160)
        assertEquals(1, race.exportStatistics())
        assertEquals(
            "individual-demo\tScore\tpoints\tAlice\t00:00:03.0\t0\t0\t00:00:03.0\tT\t11",
            Files.readString(dir.resolve("0_stat.txt")).trimEnd()
        )
        race.clearPlayers()
        val fresh = store.load("legacy")
        assertFalse(fresh.admitted("Unknown", false))
        assertEquals("points", fresh.start(alice, "Alice", 200).courseName)
    }
}
