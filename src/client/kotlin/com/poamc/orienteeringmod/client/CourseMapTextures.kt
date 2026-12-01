package com.poamc.orienteeringmod.client

import com.poamc.orienteeringmod.OrienteeringMod.id
import com.poamc.orienteeringmod.game.CourseMaps
import com.poamc.orienteeringmod.map.PaperView
import com.poamc.orienteeringmod.game.MapImage
import com.poamc.orienteeringmod.game.MapRequest
import com.mojang.blaze3d.platform.NativeImage
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.state.MapRenderState
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.world.item.ItemStack
import org.slf4j.LoggerFactory
import java.io.IOException

/** Downloads map textures, keeps an LRU cache and pads non-square images onto a paper square. */
object CourseMapTextures {
    private val textures = LinkedHashMap<String, Identifier>(8, 0.75f, true)
    private val thumbnails = LinkedHashMap<String, Identifier>(64, 0.75f, true)
    private val views = mutableMapOf<String, PaperView>()
    private val requested = mutableMapOf<String, Long>()
    private val logger = LoggerFactory.getLogger("orienteeringmod.maps")

    fun register() {
        ClientTickEvents.END_CLIENT_TICK.register tick@{ client ->
            val player = client.player ?: return@tick
            player.mainHandItem.get(CourseMaps.reference)?.let(::requestHeld)
            player.offhandItem.get(CourseMaps.reference)?.let(::requestHeld)
            if (client.gui.screen() is AbstractContainerScreen<*>) {
                requestInventoryPreview(client)
            }
        }
        ClientPlayNetworking.registerGlobalReceiver(MapImage.TYPE) { image, context ->
            receiveImage(context.client(), image)
        }
        ClientPlayConnectionEvents.DISCONNECT.register { _, client ->
            client.execute {
                textures.values.forEach(client.textureManager::release)
                thumbnails.values.forEach(client.textureManager::release)
                thumbnails.clear()
                textures.clear()
                views.clear()
                requested.clear()
            }
        }
    }

    /** Verify a downloaded image, build its textures and remember the paper view. */
    private fun receiveImage(client: Minecraft, image: MapImage) {
        if (!requested.containsKey(image.digest)) {
            return
        }
        try {
            CourseMaps.validatePng(image.bytes)
            require(CourseMaps.digest(image.bytes) == image.digest) { "图片校验失败" }
            val source = NativeImage.read(image.bytes)
            views.getOrPut(image.digest) { PaperView(source.width, source.height) }
            val paper = squareImage(source)
            registerPreview(client, image.digest, paper)
            registerTexture(client, textures, image.digest, "maps", paper, 4)
            requested.remove(image.digest)
        } catch (e: Exception) {
            if (e !is IOException && e !is IllegalArgumentException) {
                throw e
            }
            logger.warn("无法显示路线图 {}", image.digest, e)
            client.player?.sendSystemMessage(Component.literal("路线图读取失败，请重新领取地图"))
        }
    }

    private fun registerPreview(client: Minecraft, hash: String, paper: NativeImage) {
        if (thumbnails.containsKey(hash)) {
            return
        }
        val side = minOf(128, paper.width)
        val preview = NativeImage(side, side, false)
        paper.resizeSubRectTo(0, 0, paper.width, paper.height, preview)
        registerTexture(client, thumbnails, hash, "map_icons", preview, 64)
    }

    /** Register a texture and evict the least recently used one that is not held in hand. */
    private fun registerTexture(
        client: Minecraft, cache: LinkedHashMap<String, Identifier>, hash: String,
        folder: String, pixels: NativeImage, limit: Int
    ) {
        val location = id("$folder/$hash")
        client.textureManager.register(location, DynamicTexture({ "Orienteering course map" }, pixels))
        cache[hash] = location
        if (cache.size > limit) {
            val inHand = HeldCourseMaps.heldHashes()
            val oldest = cache.entries.first { it.key !in inHand }
            client.textureManager.release(oldest.value)
            cache.remove(oldest.key)
        }
    }

    private fun requestInventoryPreview(client: Minecraft) {
        val inventory = client.player?.inventory ?: return
        val now = System.nanoTime()
        if (requested.values.any { now - it < 2_000_000_000L }) {
            return
        }
        val hash = (0 until inventory.containerSize).asSequence()
            .mapNotNull { inventory.getItem(it).get(CourseMaps.reference) }
            .firstOrNull { !thumbnails.containsKey(it) && now - (requested[it] ?: (now - RETRY_NANOS)) >= RETRY_NANOS }
        hash?.let(::request)
    }

    private const val RETRY_NANOS = 30_000_000_000L

    private fun requestHeld(hash: String) {
        if (!textures.containsKey(hash)) {
            request(hash)
        }
    }

    private fun request(hash: String) {
        if (!ClientPlayNetworking.canSend(MapRequest.TYPE)) {
            return
        }
        val now = System.nanoTime()
        val last = requested[hash]
        if (last != null && now - last < RETRY_NANOS) {
            return
        }
        requested[hash] = now
        ClientPlayNetworking.send(MapRequest(hash))
    }

    private fun squareImage(source: NativeImage): NativeImage {
        if (source.width == source.height) {
            return source
        }
        return source.use {
            val side = maxOf(source.width, source.height)
            val paper = NativeImage(side, side, false)
            paper.fillRect(0, 0, side, side, 0xfff6f0df.toInt())
            source.copyRect(
                paper, 0, 0, (side - source.width) / 2, (side - source.height) / 2,
                source.width, source.height, false, false
            )
            paper
        }
    }

    internal fun texture(hash: String): Identifier? = textures[hash] ?: thumbnails[hash]
    internal fun view(hash: String): PaperView? = views[hash]

    /** Feed the vanilla first-person map renderer with our texture instead of a filled map. */
    @JvmStatic
    fun extract(stack: ItemStack, state: MapRenderState): Boolean {
        val hash = stack.get(CourseMaps.reference) ?: return false
        val texture = texture(hash) ?: return false
        state.texture = texture
        state.decorations.clear()
        return true
    }
}
