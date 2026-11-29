package com.poamc.orienteeringmod.race

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ClassicRaceTest {
    private val course = RaceCourse("short", listOf(31, 32), 1)

    @Test
    fun wrongPunchCanBeCorrectedAndStillAppearsInSplits() {
        val run = PlayerRun("Alice", "short", 100)
            .punch(32, 113).punch(31, 141).punch(32, 162).finish(190)
        val grade = requireNotNull(run.grade(course))
        assertTrue(grade.qualified)
        assertEquals(listOf(32, 31, 32, null), grade.splits.map { it.code })
        assertEquals(listOf(false, true, true, true), grade.splits.map { it.correct })
        assertEquals(listOf(6L, 14L, 10L, 14L), grade.splits.map { it.tenths })
        assertEquals(45L, grade.totalTenths)
    }

    @Test
    fun missingPointCanFinishAndUnfinishedRunHasNoGrade() {
        val run = PlayerRun("Bob", "short", 10).punch(32, 32).punch(31, 60)
        assertNull(run.grade(course))
        assertFalse(requireNotNull(run.finish(80).grade(course)).qualified)
    }

    @Test
    fun repeatedClickUsesOneSplitAndTimeLimitIsInclusive() {
        val run = PlayerRun("Alice", "short", 0).punch(31, 11).punch(31, 24).punch(32, 50)
        val exact = requireNotNull(run.finish(1200).grade(course))
        assertTrue(exact.qualified)
        assertEquals(listOf(11L, 13L, 575L), exact.splits.map { it.tenths })
        assertFalse(requireNotNull(run.finish(1202).grade(course)).qualified)
        assertEquals("00:01:00.0", formatRaceTime(exact.totalTenths))
    }
}
