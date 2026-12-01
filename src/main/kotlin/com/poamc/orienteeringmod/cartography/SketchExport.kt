package com.poamc.orienteeringmod.cartography

import java.awt.image.BufferedImage
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.concurrent.CancellationException
import javax.imageio.ImageIO

/** Writes the four output files into a staging directory and swaps them in on publish. */
internal class SketchExport private constructor(private val directory: Path, private val staging: Path) :
    AutoCloseable {
    companion object {
        val names = listOf("ground.png", "foliage.png", "ground-height.png", "ground-height.csv")

        fun prepare(directory: Path, survey: TerrainSurvey, cancelled: () -> Boolean = { false }): SketchExport {
            val export = SketchExport(directory, Files.createTempDirectory(directory, ".sketch-"))
            try {
                export.write(survey, cancelled)
                return export
            } catch (e: Exception) {
                export.close()
                throw e
            }
        }
    }

    /** Render all images and the height CSV into the staging directory. */
    private fun write(survey: TerrainSurvey, cancelled: () -> Boolean) {
        val region = survey.region
        val image = BufferedImage(region.width, region.depth, BufferedImage.TYPE_INT_ARGB)
        for ((name, pixels) in listOf("ground.png" to survey.ground, "foliage.png" to survey.foliage)) {
            checkActive(cancelled)
            image.setRGB(0, 0, region.width, region.depth, pixels, 0, region.width)
            if (pixels === survey.foliage) {
                TerrainImages.contours(image, survey)
            }
            writePng(name, image)
        }
        image.flush()
        checkActive(cancelled)
        writePng("ground-height.png", TerrainImages.elevation(survey))
        writeCsv(survey, cancelled)
    }

    private fun writePng(name: String, image: BufferedImage) {
        Files.newOutputStream(staging.resolve(name)).use { stream ->
            if (!ImageIO.write(image, "png", stream)) {
                throw IOException("无法编码 $name")
            }
        }
    }

    private fun writeCsv(survey: TerrainSurvey, cancelled: () -> Boolean) {
        val region = survey.region
        val xCoordinates = region.originX until region.originX + region.width
        Files.newBufferedWriter(staging.resolve("ground-height.csv")).use { out ->
            out.appendLine(xCoordinates.joinToString(",", prefix = "Z/X,"))
            for (z in 0 until region.depth) {
                checkActive(cancelled)
                val start = z * region.width
                val row = (start until start + region.width).joinToString(",") { heightText(survey.heights[it]) }
                out.appendLine("${region.originZ + z},$row")
            }
        }
    }

    private fun heightText(y: Int): String = if (y == NO_HEIGHT) {
        ""
    } else {
        y.toString()
    }

    private fun checkActive(cancelled: () -> Boolean) {
        if (cancelled()) {
            throw CancellationException("已取消制图")
        }
    }

    /** Replace the previous export, rolling back if a move fails partway. */
    fun publish() {
        val existing = names.filter { Files.exists(directory.resolve(it), NOFOLLOW_LINKS) }
        val regular = existing.all { Files.isRegularFile(directory.resolve(it), NOFOLLOW_LINKS) }
        require(regular) { "制图输出路径须为普通文件" }
        val backedUp = mutableListOf<String>()
        val installed = mutableListOf<String>()
        try {
            for (name in existing) {
                Files.move(directory.resolve(name), staging.resolve("$name.bak"))
                backedUp.add(name)
            }
            for (name in names) {
                Files.move(staging.resolve(name), directory.resolve(name))
                installed.add(name)
            }
        } catch (e: IOException) {
            installed.forEach { Files.delete(directory.resolve(it)) }
            backedUp.forEach { Files.move(staging.resolve("$it.bak"), directory.resolve(it)) }
            throw e
        }
        backedUp.forEach { Files.delete(staging.resolve("$it.bak")) }
    }

    override fun close() {
        names.forEach { Files.deleteIfExists(staging.resolve(it)) }
        Files.deleteIfExists(staging)
    }
}
