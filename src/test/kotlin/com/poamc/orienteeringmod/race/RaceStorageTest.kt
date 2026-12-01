package com.poamc.orienteeringmod.race

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import java.util.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RaceStorageTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val seed = """{
        "version":4, "matchtype":"single", "matchname":"spring", "defaultcourse":"short",
        "spawn":[0,65,2], "courses":[{"name":"short","cplist":[31,32],"validtime":20}]
    }"""

    @Test
    fun exampleRacesEnableTheCompass() {
        for (name in listOf("classic-demo", "individual-demo", "relay-demo", "team-demo")) {
            val file = Path.of("examples", name, "matchseed.json")
            val match = raceJson.decodeFromString<RaceMatch>(Files.readString(file))
            assertTrue(match.drawCompass, name)
        }
    }

    @Test
    fun interruptedRaceAndTwoIndependentResultsSurviveReload() {
        val root = temporary.root.toPath()
        val dir = Files.createDirectory(root.resolve("spring"))
        val source = dir.resolve("matchseed.json")
        Files.writeString(source, seed)
        val store = RaceStorage(root)
        val first = store.generate("spring")
        val alice = UUID.randomUUID()
        val bob = UUID.randomUUID()
        first.start(alice, "Alice", 100)
        first.start(bob, "Bob", 110)
        first.punch(alice, 32, 120)
        first.punch(alice, 31, 140)
        first.punch(bob, 31, 150)
        Files.writeString(source, "{ }")
        assertFailsWith<IllegalArgumentException> { store.generate("spring") }
        val loaded = store.load("spring")
        loaded.punch(alice, 32, 160)
        loaded.finish(bob, 170)
        assertEquals(1, loaded.exportStatistics())
        loaded.finish(alice, 180)
        assertEquals(2, loaded.exportStatistics())
        assertEquals(
            listOf(
                "spring\tClassic\tshort\tAlice\t00:00:04.0\t0\t0\t00:00:04.0\tT",
                "spring\tClassic\tshort\tBob\t00:00:03.0\t0\t0\t00:00:03.0\tF",
            ), Files.readAllLines(dir.resolve("0_stat.txt"))
        )
        assertEquals(
            "spring\tshort\tAlice\t32\t00:00:01.0\t31\t00:00:01.0\t32\t00:00:01.0\tEN\t00:00:01.0\t",
            Files.readAllLines(dir.resolve("1_statdetail.txt")).first()
        )
        val strip = loaded.gradeStrip(alice)
        assertEquals(strip, store.load("spring").gradeStrip(alice))
        assertFalse('\t' in strip)
        assertEquals(
            listOf(
                "spring",
                "Alice · short · 00:00:04.0 · 合格",
                "32 · 00:00:01.0 · ×",
                "31 · 00:00:01.0 · ✓",
                "32 · 00:00:01.0 · ✓",
                "EN · 00:00:01.0 · ✓",
            ).joinToString("\n"),
            strip
        )
        assertEquals(
            listOf(
                "spring",
                "Alice · short · 00:00:04.0 · 合格",
                "32\t00:00:01.0\t×",
                "31\t00:00:01.0\t✓",
                "32\t00:00:01.0\t✓",
                "EN\t00:00:01.0\t✓",
            ).joinToString("\n"),
            Files.readString(root.resolve("spring_Alice.txt")).trimEnd()
        )
        assertTrue(loaded.gradeStrip(bob).contains("不合格"))
    }

    @Test
    fun newGenerationStartsAnIndependentRound() {
        val root = temporary.root.toPath()
        val dir = Files.createDirectory(root.resolve("spring"))
        Files.writeString(dir.resolve("matchseed.json"), seed)
        val store = RaceStorage(root)
        val alice = UUID.randomUUID()
        val first = store.generate("spring")
        first.start(alice, "Alice", 0)
        first.finish(alice, 42)
        val oldRound = Files.readString(dir.resolve("current-round"))
        store.generate("spring")
        val second = store.load("spring")
        assertFailsWith<IllegalArgumentException> { second.gradeStrip(alice) }
        assertEquals(0, second.exportStatistics())
        assertTrue(Files.isRegularFile(dir.resolve("rounds/$oldRound/players/$alice.json")))
        assertFailsWith<IllegalArgumentException> { store.generate("../spring") }
    }

    @Test
    fun invalidDeathRulesAreRejectedBeforeReplacingTheCurrentRound() {
        val root = temporary.root.toPath()
        val directory = Files.createDirectory(root.resolve("spring"))
        val source = directory.resolve("matchseed.json")
        Files.writeString(source, seed)
        val store = RaceStorage(root)
        store.generate("spring")
        val pointer = directory.resolve("current-round")
        val round = Files.readString(pointer)
        val original = Json.parseToJsonElement(seed).jsonObject
        val rules = mapOf("deathpolicy" to JsonPrimitive("invalid"), "deathpenalty" to JsonPrimitive(-1))
        for ((key, value) in rules) {
            Files.writeString(source, JsonObject(original + (key to value)).toString())
            assertFailsWith<IllegalArgumentException> { store.generate("spring") }
            assertEquals(round, Files.readString(pointer))
        }
    }
}
