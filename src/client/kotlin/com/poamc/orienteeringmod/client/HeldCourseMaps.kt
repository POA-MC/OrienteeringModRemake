package com.poamc.orienteeringmod.client

import com.poamc.orienteeringmod.client.mixin.HandProjectionAccessor
import com.poamc.orienteeringmod.game.CourseMaps
import com.poamc.orienteeringmod.map.PaperPoint
import com.poamc.orienteeringmod.map.PaperView
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.world.entity.HumanoidArm
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.ItemStack
import org.joml.Matrix3f
import org.joml.Matrix4f
import org.joml.Vector3f
import java.util.EnumMap

/** Restrict the actual first-person projection to the plane of this piece of paper. */
/** A held map projected onto its real in-world plane, so the cursor maps to paper coordinates. */
internal class ProjectedPaper(val hash: String, clip: Matrix4f) {
    private val plane = Matrix3f(
        clip.m00() * 128, clip.m01() * 128, clip.m03() * 128,
        clip.m10() * 128, clip.m11() * 128, clip.m13() * 128,
        clip.m30() - .01f * clip.m20(), clip.m31() - .01f * clip.m21(), clip.m33() - .01f * clip.m23()
    )
    private val inverse = plane.invert(Matrix3f())

    /** Convert a screen pixel to a paper coordinate, or null when the ray misses the sheet. */
    fun at(x: Double, y: Double, width: Int, height: Int): PaperPoint? {
        val p = inverse.transform(Vector3f((2 * x / width - 1).toFloat(), (1 - 2 * y / height).toFloat(), 1f))
        if (!p.z.isFinite() || p.z <= 0f) {
            return null
        }
        return PaperPoint((p.x / p.z).toDouble(), (p.y / p.z).toDouble())
    }

    /** Project a paper coordinate back to a screen pixel. */
    fun screen(point: PaperPoint, width: Int, height: Int): PaperPoint {
        val p = plane.transform(Vector3f(point.x.toFloat(), point.y.toFloat(), 1f))
        return PaperPoint((1.0 + p.x / p.z) * width / 2, (1.0 - p.y / p.z) * height / 2)
    }

    fun centerDistance(x: Double, y: Double, width: Int, height: Int): Double {
        val center = screen(PaperPoint.CENTER, width, height)
        return kotlin.math.hypot(center.x - x, center.y - y)
    }
}

/** Draws held course maps as flat paper and tracks their projection for the inspect screen. */
object HeldCourseMaps {
    internal val papers = EnumMap<InteractionHand, ProjectedPaper>(InteractionHand::class.java)
    private val corners = listOf(PaperPoint(0.0, 1.0), PaperPoint(1.0, 1.0), PaperPoint(1.0, 0.0), PaperPoint(0.0, 0.0))

    @JvmStatic
    fun beginFrame() = papers.clear()

    private fun project(hash: String, poses: PoseStack): ProjectedPaper {
        val renderer = Minecraft.getInstance().gameRenderer as HandProjectionAccessor
        val clip = renderer.orienteeringHandProjection.getMatrix(Matrix4f())
            .mul(RenderSystem.getModelViewStack()).mul(poses.last().pose())
        return ProjectedPaper(hash, clip)
    }

    /** Keep a single-handed sheet on its own side and inside the window, even at narrow aspects. */
    @JvmStatic
    fun fitOneHand(stack: ItemStack, poses: PoseStack, main: Boolean, offHandEmpty: Boolean) {
        val hash = stack.get(CourseMaps.reference) ?: return
        if (main && offHandEmpty) {
            return
        }
        val client = Minecraft.getInstance()
        val width = client.window.guiScaledWidth
        val height = client.window.guiScaledHeight
        val paper = project(hash, poses)
        val center = paper.screen(PaperPoint.CENTER, width, height)
        val edges = corners.map { paper.screen(it, width, height) }
        val span = edges.maxOf { it.x } - edges.minOf { it.x }
        if (!span.isFinite() || span < 1) {
            return
        }
        val scale = minOf(1.0, .44 * width / span)
        val right = (client.player?.mainArm == HumanoidArm.RIGHT) == main
        val half = .55 * span * scale
        val targetX = if (right) {
            center.x.coerceIn(width * .5 + half, width - half)
        } else {
            center.x.coerceIn(half, width * .5 - half)
        }
        val target = paper.at(targetX, center.y, width, height) ?: return
        poses.translate((target.x * 128).toFloat(), (target.y * 128).toFloat(), 0f)
        poses.scale(scale.toFloat(), scale.toFloat(), 1f)
        poses.translate(-64f, -64f, 0f)
    }

    /** Draw the paper quad for the held item, returning false to keep the vanilla map renderer. */
    @JvmStatic
    fun render(stack: ItemStack, main: Boolean, poses: PoseStack, collector: SubmitNodeCollector, light: Int): Boolean {
        val hash = stack.get(CourseMaps.reference) ?: return false
        val texture = CourseMapTextures.texture(hash) ?: return false
        val view = CourseMapTextures.view(hash) ?: return false
        val client = Minecraft.getInstance()
        if (client.gui.screen() is MapInspectionScreen) {
            val hand = if (main) {
                InteractionHand.MAIN_HAND
            } else {
                InteractionHand.OFF_HAND
            }
            papers[hand] = project(hash, poses)
        }
        val coordinates = corners.map(view::textureAt)
        collector.submitCustomGeometry(poses, RenderTypes.text(texture)) { pose, buffer ->
            for ((index, corner) in corners.withIndex()) {
                val uv = coordinates[index]
                val vertex = buffer.addVertex(pose, corner.x.toFloat() * 128, corner.y.toFloat() * 128, -.01f)
                vertex.setColor(-1).setUv(uv.x.toFloat(), uv.y.toFloat()).setLight(light)
            }
        }
        return true
    }

    /** Draw the map inventory icon using the sheet's current rotation and zoom. */
    @JvmStatic
    fun icon(graphics: GuiGraphicsExtractor, stack: ItemStack, x: Int, y: Int): Boolean {
        val hash = stack.get(CourseMaps.reference) ?: return false
        val texture = CourseMapTextures.texture(hash) ?: return false
        val view = CourseMapTextures.view(hash) ?: return false
        val center = view.textureAt(PaperPoint.CENTER)
        val radius = .5 / view.zoom
        val pose = graphics.pose()
        pose.pushMatrix().translate(x + 8f, y + 8f).rotate((view.turns * Math.PI / 2).toFloat())
        graphics.blit(
            texture, -8, -8, 8, 8, (center.x - radius).toFloat(), (center.x + radius).toFloat(),
            (center.y - radius).toFloat(), (center.y + radius).toFloat()
        )
        pose.popMatrix()
        return true
    }

    internal fun heldHashes(): List<String> {
        val player = Minecraft.getInstance().player ?: return emptyList()
        return listOfNotNull(
            player.mainHandItem.get(CourseMaps.reference),
            player.offhandItem.get(CourseMaps.reference)
        ).distinct()
    }

    internal fun views(): List<PaperView> = heldHashes().mapNotNull(CourseMapTextures::view)
}
