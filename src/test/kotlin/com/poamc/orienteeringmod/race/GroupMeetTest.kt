package com.poamc.orienteeringmod.race

import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GroupMeetTest {
    @get:Rule
    val temporary = TemporaryFolder()
    private val store get() = RaceStorage(temporary.root.toPath())
    private val alice = UUID.randomUUID()
    private val bob = UUID.randomUUID()
    private val position = RacePosition(2.5, 65.0, 0.5)

    private fun example(name: String, roster: String? = null): RaceSession {
        val dir = Files.createDirectory(store.root.resolve(name))
        val source = Path.of("examples", name)
        Files.copy(source.resolve("matchseed.json"), dir.resolve("matchseed.json"))
        Files.writeString(dir.resolve("roster.json"), roster ?: Files.readString(source.resolve("roster.json")))
        return store.generate(name)
    }

    private fun rows(race: RaceSession): List<String> {
        val count = race.exportStatistics()
        return Files.readAllLines(race.directory.resolve("0_stat.txt")).also { assertEquals(it.size, count) }
    }

    @Test
    fun relaySumsEndedLegsWithPenaltiesAndResumesFromSnapshot() {
        var race = example("relay-demo")
        assertEquals("second", race.courseFor(bob, "Bob").name)
        assertEquals("Oak · 第 2 棒", race.groupLabel("Oak-2"))
        assertTrue(race.admitted("Organizer", false))
        assertFailsWith<IllegalArgumentException> { race.start(UUID.randomUUID(), "Organizer", 0) }
        assertFailsWith<IllegalArgumentException> { race.start(bob, "Bob", 0) }
        race.start(alice, "Alice", 0, position)
        race.back(alice, 60, position)
        assertFailsWith<IllegalArgumentException> {
            race.changeCourse(alice, "Alice", "second", operator = true, byOrganizer = true)
        }
        assertFailsWith<IllegalArgumentException> { race.start(bob, "Bob", 80) }
        assertTrue(rows(race).isEmpty())
        assertTrue(Files.readString(race.directory.resolve("1_statdetail.txt")).contains("Alice\tfirst\t1\t"))
        race.punch(alice, 31, 100)
        race.finish(alice, 7 * 1200L)
        assertEquals(listOf("Pine\t1\t00:08:00.0"), rows(race))
        val partial = race.gradeStrip(bob, "Bob")
        assertTrue("已结束 1/2" in partial && "未出发" in partial)
        val receipt = store.root.resolve("relay-demo_Bob.txt")
        assertTrue("Alice · first · 00:08:00.0" in Files.readString(receipt))
        assertFalse("Alice · first" in partial)

        Files.delete(race.directory.resolve("roster.json"))
        race = store.load("relay-demo")
        assertEquals(partial, race.gradeStrip(bob, "Bob"))
        race.start(bob, "Bob", 20000)
        assertFailsWith<IllegalArgumentException> { race.start(alice, "Alice", 20020) }
        race.punch(bob, 32, 20040)
        race.stuck(bob, 20100, position)
        race.finish(bob, 20000 + 8 * 1200L)
        assertEquals(listOf("Pine\t2\t00:18:00.0"), rows(race))
        val bobStrip = race.gradeStrip(bob)
        assertTrue("已结束 2/2" in bobStrip && "32 · 00:00:02.0 · ✓" in bobStrip)
        assertFalse('\t' in bobStrip)
        val final = Files.readString(receipt)
        assertTrue("Bob · second · 00:10:00.0" in final && "死亡 1" in final && "32\t00:00:02.0\t✓" in final)
        race.gradeStrip(bob)
        assertEquals(final, Files.readString(receipt))
        val cleared = race.clearPlayers()
        assertTrue(rows(cleared).isEmpty())
        assertNull(cleared.run(bob))
        assertEquals("Pine · 第 1 棒", store.load("relay-demo").groupLabel("Alice"))
    }

    @Test
    fun relayUsesEveryEarlierLegAllowsHandoffAfterDisqualificationAndIsolatesTeams() {
        val roster = """{"groups":[{"name":"Blue-North","courses":["first","second","first"]},
            {"name":"Red","courses":["second","first"]}]}"""
        val race = example("relay-demo", roster)
        val source = race.directory.resolve("matchseed.json")
        Files.writeString(source, raceJson.encodeToString(race.match.copy(deathPolicy = DeathPolicy.ABORT)))
        val meet = store.generate("relay-demo")
        val red = UUID.randomUUID()
        val third = UUID.randomUUID()
        assertFailsWith<IllegalArgumentException> { meet.start(third, "Blue-North-3", 0) }
        meet.start(alice, "Blue-North-1", 10)
        meet.start(red, "Red-1", 15)
        meet.punch(red, 32, 35)
        meet.finish(red, 75)
        meet.finish(alice, 110) // Missed 31, but the next leg may start.
        assertFailsWith<IllegalArgumentException> { meet.start(third, "Blue-North-3", 120) }
        meet.start(alice, "Blue-North-1", 150) // Retraining is allowed before handoff.
        meet.finish(alice, 250)
        meet.start(bob, "Blue-North-2", 260)
        assertFailsWith<IllegalArgumentException> { meet.start(alice, "Blue-North-1", 280) }
        meet.punch(bob, 32, 300)
        meet.died(bob, 340, position, position)
        val restored = store.load("relay-demo")
        restored.start(third, "Blue-North-3", 400)
        restored.punch(third, 31, 420)
        restored.finish(third, 460)
        assertEquals(listOf("Blue-North\t1\t00:00:10.0", "Red\t1\t00:00:03.0"), rows(restored))
        assertTrue("DSQ" in restored.gradeStrip(bob))
    }

    @Test
    fun officialRelayRespectsOpeningFailedFinishAndEachLegsScoringRules() {
        val example = example("relay-demo")
        val firstLeg = RaceCourse("first", listOf(31, 32), 2, CourseType.FULL_POINT)
        val secondLeg =
            RaceCourse("second", listOf(31, 42), 1, CourseType.SCORE, overtimeMinutes = 1, pointsPerOvertimeMinute = 2)
        val match =
            example.match.copy(mode = WorldMode.MATCH, manualOpening = true, courses = listOf(firstLeg, secondLeg))
        Files.writeString(example.directory.resolve("matchseed.json"), raceJson.encodeToString(match))
        val race = store.generate("relay-demo")
        assertFailsWith<IllegalArgumentException> { race.start(alice, "Alice", 0) }
        race.setOpen(true)
        race.start(alice, "Alice", 0)
        race.punch(alice, 32, 20)
        race.punch(alice, 31, 40)
        assertFailsWith<IllegalArgumentException> {
            race.finish(
                alice,
                60
            ) { throw IllegalArgumentException("unavailable finish") }
        }
        assertFailsWith<IllegalArgumentException> { race.start(bob, "Bob", 80) }
        race.setOpen(false)
        race.finish(alice, 100)
        assertFailsWith<IllegalArgumentException> { race.start(bob, "Bob", 120) }
        race.setOpen(true)
        assertFailsWith<IllegalArgumentException> { race.start(alice, "Alice", 130) }
        race.start(bob, "Bob", 140)
        race.punch(bob, 42, 160)
        race.punch(bob, 42, 200)
        race.finish(bob, 140 + 1202)
        assertEquals(listOf("Pine\t2\t00:01:05.1"), rows(race))
        assertTrue("积分 2" in race.gradeStrip(bob))
    }

    @Test
    fun teamWaitsForEveryoneAndUsesLongestAdjustedTimeAndUnionOfPunches() {
        var race = example("team-demo")
        race.start(bob, "Bob", 0)
        race.punch(bob, 42, 20)
        race.punch(bob, 31, 40)
        race.punch(bob, 32, 60)
        race.stuck(bob, 80, position)
        race.start(alice, "Alice", 4000, position)
        race.punch(alice, 41, 4020)
        race.punch(alice, 31, 4040)
        race.back(alice, 4060, position)
        race.punch(alice, 32, 4080)
        race.finish(bob, 8 * 1200L)
        assertTrue(rows(race).isEmpty())
        val pending = race.gradeStrip(bob)
        assertTrue("等待全员结束" in pending && "团队用时" !in pending)
        race = store.load("team-demo")
        race.finish(alice, 4000 + 7 * 1200L) // Alice crosses last, Bob has the longer adjusted time.
        assertEquals(listOf("Pine\tT\t00:10:00.0"), rows(race))
        val strip = race.gradeStrip(alice)
        assertTrue("分点齐全" in strip && "Alice · together · 00:08:00.0" in strip && "41 · 00:00:01.0 · 分点" in strip)
        assertFalse('\t' in strip)
        assertFalse("Bob · together" in strip)
        val receipt = Files.readString(store.root.resolve("team-demo_Alice_teammatch.txt"))
        assertTrue("Bob · together · 00:10:00.0" in receipt && "41\t00:00:01.0\t分点" in receipt)
        assertEquals(strip, store.load("team-demo").gradeStrip(alice))
    }

    @Test
    fun teamRecomputesSharedCoverageAndEachRunnersOrderedRouteAndTimeLimit() {
        val race = example("team-demo")
        race.start(alice, "Alice", 0)
        race.punch(alice, 31, 20)
        race.punch(alice, 41, 40)
        race.punch(alice, 32, 60)
        race.finish(alice, 80)
        fun bobRun(start: Long, codes: List<Int>, duration: Long = 120) {
            race.start(bob, "Bob", start)
            assertTrue(rows(race).isEmpty())
            for ((i, code) in codes.withIndex()) {
                race.punch(bob, code, start + 20 * (i + 1))
            }
            race.finish(bob, start + duration)
        }
        bobRun(100, listOf(41, 41, 31, 32))
        assertEquals(listOf("Pine\tF\t00:00:06.0"), rows(race))
        assertTrue("缺少分点 42" in race.gradeStrip(alice))
        bobRun(300, listOf(42, 32, 31))
        assertEquals(listOf("Pine\tF\t00:00:06.0"), rows(race))
        assertTrue("分点齐全" in race.gradeStrip(alice))
        bobRun(500, listOf(42, 31, 32), duration = 20 * 1200L + 2)
        assertEquals(listOf("Pine\tF\t00:20:00.1"), rows(race))
        bobRun(26000, listOf(42, 31, 32))
        assertEquals(listOf("Pine\tT\t00:00:06.0"), rows(race))
        assertFailsWith<IllegalArgumentException> {
            race.changeCourse(bob, "Bob", "together", operator = false, byOrganizer = true)
        }
        assertFailsWith<IllegalArgumentException> { race.start(alice, "Bob", 26500) }
        assertFailsWith<IllegalArgumentException> { race.start(UUID.randomUUID(), "Alice", 26520) }
    }

    @Test
    fun invalidRostersCannotReplaceAnExistingRound() {
        val relay = example("relay-demo")
        val team = example("team-demo")
        fun reject(race: RaceSession, vararg groups: String) {
            val pointer = race.directory.resolve("current-round")
            val previous = Files.readString(pointer)
            for (group in groups) {
                Files.writeString(race.directory.resolve("roster.json"), """{"groups":[$group]}""")
                assertFailsWith<IllegalArgumentException> { store.generate(race.match.name) }
                assertEquals(previous, Files.readString(pointer))
            }
        }
        reject(
            relay,
            """{"name":"A","courses":["first"]}""",
            """{"name":"A","courses":["first","unknown"]}""",
            """{"name":"A","courses":["first","second"],"players":["Solo"]}""",
            """{"name":"A","courses":["first","second"]},{"name":"B","courses":["first","second"],"players":["A-2","B-2"]}""",
        )
        reject(
            team, "", """{"name":"P","courses":["together"]}""",
            """{"name":"P","players":["A","A"],"courses":["together"]}""",
            """{"name":"P","players":["A"],"courses":["together","together"]}""",
            """{"name":"P","players":["A"],"courses":["together"]},{"name":"P","players":["B"],"courses":["together"]}""",
        )
        assertFailsWith<IllegalArgumentException> { team.match.copy(useRoster = false) }
        assertFailsWith<IllegalArgumentException> { team.match.course("together").copy(sharedCheckpoints = null) }
        assertFailsWith<IllegalArgumentException> {
            team.match.course("together").copy(sharedCheckpoints = listOf(1000))
        }
        val classic = team.match.copy(courses = listOf(RaceCourse("together", listOf(31), 20)))
        assertFailsWith<IllegalArgumentException> {
            RaceRoster(
                classic,
                listOf(RosterGroup("P", listOf("together"), listOf("A")))
            )
        }
    }
}
