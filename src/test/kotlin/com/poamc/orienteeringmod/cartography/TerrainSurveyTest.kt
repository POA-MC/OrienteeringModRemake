package com.poamc.orienteeringmod.cartography

import com.poamc.orienteeringmod.race.raceJson
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.util.concurrent.CancellationException
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TerrainSurveyTest {
    @get:Rule
    val temporary = TemporaryFolder()
    private val air = TerrainMaterial(permeable = true)
    private val soil = TerrainMaterial(ground = 0xff828282.toInt())
    private val leaves =
        TerrainMaterial(ground = 0xff508050.toInt(), canopy = 0xff28781e.toInt(), vegetation = true, shadeGap = true)
    private val region = SketchRegion(-1, -1, -1, -1)

    @Test
    fun colorRulesReadUppercaseRgbKeysFromExistingConfigs() {
        val rule = raceJson.decodeFromString<MaterialColor>("""{"material":"stone","R":18,"G":52,"B":86}""")
        assertEquals(0xff123456.toInt(), rule.argb())
    }

    @Test
    fun groundCanBridgeShortGapsWhileHeightAndCanopyLookDownFromTheTop() {
        val survey = TerrainSurvey(region, 3, 5)
        val blocks = mapOf(-2 to soil, -1 to soil, 2 to leaves)
        survey.sample(0, -64, 319) { blocks[it] ?: air }
        assertEquals(-1, survey.heights[0])
        assertEquals(0xff467646.toInt(), survey.ground[0])
        assertEquals(leaves.canopy, survey.foliage[0])
        val openGap = mapOf(-1 to soil, 3 to leaves)
        survey.sample(1, -64, 319) { openGap[it] ?: air }
        assertEquals(soil.ground, survey.ground[1])
        assertEquals(leaves.canopy, survey.foliage[1])
        val distant = blocks + (277 to soil)
        survey.sample(2, -64, 319) { distant[it] ?: air }
        assertEquals(277, survey.heights[2])
        assertEquals(survey.ground[0], survey.ground[2])
        assertEquals(soil.ground, survey.foliage[2])
        survey.sample(3, -64, 319) { air }
        assertEquals(NO_HEIGHT, survey.heights[3])
        assertEquals(0, survey.ground[3])
        assertEquals(0, survey.foliage[3])
    }

    @Test
    fun emphasisStopsTheLowerScanAndGapShadingClampsBothDarkAndLightColors() {
        val trunk = TerrainMaterial(ground = 0xff694d2f.toInt(), emphasized = true, vegetation = true)
        val survey = TerrainSurvey(region, 5, 3)
        val blocks = listOf(soil, air, trunk, leaves)
        survey.sample(0, 0, 3) { blocks[it] }
        assertEquals(trunk.ground, survey.ground[0])
        assertEquals(leaves.canopy, survey.foliage[0])
        assertEquals(0, survey.heights[0])
        assertEquals(0xff000000.toInt(), leaves.groundColor(400, Int.MAX_VALUE))
        assertEquals(0xffffffff.toInt(), leaves.groundColor(400, Int.MIN_VALUE))
    }

    @Test
    fun boundsRoundOutwardsAndInvalidConfigIsRejectedBeforeAllocation() {
        val config = SketchConfig(listOf(-17, -16), listOf(0, -1), 4, emptyList())
        assertEquals(SketchRegion(-2, -1, 0, -1), config.region())
        assertEquals(48 * 16, config.region().cells())
        assertFailsWith<IllegalArgumentException> { config.copy(maxairgap = 0).region() }
        assertFailsWith<IllegalArgumentException> { config.copy(regionSE = listOf(-18, -16)).region() }
        assertFailsWith<IllegalArgumentException> { config.copy(regionNW = listOf(2)).region() }
        assertFailsWith<IllegalArgumentException> { SketchRegion(-100000, -100000, 100000, 100000).cells() }
        assertFailsWith<IllegalArgumentException> { MaterialColor("stone", -1, 4, 256).argb() }
    }

    @Test
    fun filesAgreeOnWorldCoordinatesAndFiveBlockContoursAcrossZero() {
        val survey = TerrainSurvey(region, 2, 0)
        for (i in survey.heights.indices) {
            survey.heights[i] = i % 16 - 7
            survey.foliage[i] = soil.ground
        }
        survey.heights[255] = NO_HEIGHT
        val directory = temporary.root.toPath()
        SketchExport.prepare(directory, survey).use { it.publish() }
        val csv = Files.readAllLines(directory.resolve("ground-height.csv"))
        assertEquals("Z/X," + (-16..-1).joinToString(","), csv.first())
        assertEquals("-16," + (-7..8).joinToString(","), csv[1])
        assertTrue(csv.last().startsWith("-1,") && csv.last().endsWith(","))
        val foliage = ImageIO.read(directory.resolve("foliage.png").toFile())
        assertEquals(listOf(2, 7, 12), (0..15).filter { foliage.getRGB(it, 5) == TerrainImages.CONTOUR })
        val elevation = ImageIO.read(directory.resolve("ground-height.png").toFile())
        assertEquals(16, (0..15).map { elevation.getRGB(it, 0) }.distinct().size)
        assertEquals(TerrainImages.NO_DATA, elevation.getRGB(15, 15))
    }

    @Test
    fun cancellationAndObstructedDestinationsKeepPreviousExports() {
        val survey = TerrainSurvey(region, 2, 0)
        val directory = temporary.root.toPath()
        val previous = directory.resolve("ground.png")
        Files.writeString(previous, "previous survey")
        Files.createDirectory(directory.resolve("foliage.png"))
        assertFailsWith<CancellationException> { SketchExport.prepare(directory, survey) { true } }
        SketchExport.prepare(directory, survey).use { ready ->
            assertFailsWith<IllegalArgumentException> { ready.publish() }
        }
        assertEquals("previous survey", Files.readString(previous))
        Files.list(directory).use { assertEquals(2L, it.count()) }
    }
}
