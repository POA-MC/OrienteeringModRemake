package com.poamc.orienteeringmod.game

import com.poamc.orienteeringmod.OrienteeringMod.id
import com.poamc.orienteeringmod.race.RaceSession
import com.poamc.orienteeringmod.race.writeAtomically
import com.mojang.serialization.Codec
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking
import net.minecraft.core.Registry
import net.minecraft.core.component.DataComponentType
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.core.registries.Registries
import net.minecraft.network.chat.Component
import net.minecraft.network.codec.ByteBufCodecs
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.ResourceKey
import net.minecraft.server.level.ServerPlayer
import net.minecraft.util.Prediction
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import org.slf4j.LoggerFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import javax.imageio.ImageIO
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.*
import kotlin.io.path.extension
import kotlin.io.path.nameWithoutExtension

/** Client asks for a map texture by its SHA-256 digest; the server only answers for maps in the inventory. */
data class MapRequest(val digest: String) : CustomPacketPayload {
    override fun type(): CustomPacketPayload.Type<MapRequest> = TYPE

    companion object {
        val TYPE = CustomPacketPayload.Type<MapRequest>(id("map_request"))
        val CODEC = ByteBufCodecs.stringUtf8(64).map(::MapRequest, MapRequest::digest)
    }
}

/** Server answer carrying the raw PNG for a requested digest. */
class MapImage(val digest: String, val bytes: ByteArray) : CustomPacketPayload {
    override fun type(): CustomPacketPayload.Type<MapImage> = TYPE

    companion object {
        val TYPE = CustomPacketPayload.Type<MapImage>(id("map_image"))
        val CODEC = StreamCodec.composite(
            ByteBufCodecs.stringUtf8(64), MapImage::digest,
            ByteBufCodecs.byteArray(CourseMaps.MAX_BYTES), MapImage::bytes, ::MapImage
        )
    }
}

/**
 * Course map item registry and texture server. Images in `<match>/maps/` are converted to PNG,
 * cached by digest under `.map-images/` and streamed to clients that hold the matching item.
 */
object CourseMaps {
    const val MAX_BYTES: Int = 64 * 1024 * 1024
    private const val MAX_SIDE = 4096
    private val logger = LoggerFactory.getLogger("orienteeringmod.maps")
    private val lastRequest = WeakHashMap<ServerPlayer, Pair<String, Long>>()
    val reference: DataComponentType<String> = Registry.register(
        BuiltInRegistries.DATA_COMPONENT_TYPE, id("map_image"),
        DataComponentType.builder<String>().persistent(Codec.STRING).networkSynchronized(ByteBufCodecs.stringUtf8(64))
            .build()
    )
    private val itemKey = ResourceKey.create(Registries.ITEM, id("course_map"))
    private val item =
        Registry.register(BuiltInRegistries.ITEM, itemKey, Item(Item.Properties().setId(itemKey).stacksTo(1)))

    /** Register the payload channels and answer map requests for items the player actually holds. */
    fun register() {
        PayloadTypeRegistry.serverboundPlay().register(MapRequest.TYPE, MapRequest.CODEC)
        PayloadTypeRegistry.clientboundPlay().registerLarge(MapImage.TYPE, MapImage.CODEC, MAX_BYTES + 128)
        ServerPlayNetworking.registerGlobalReceiver(MapRequest.TYPE) { request, context ->
            val player = context.player()
            val digest = request.digest
            if (digest.length != 64 || digest.any { it !in '0'..'9' && it !in 'a'..'f' }) {
                return@registerGlobalReceiver
            }
            val inventory = player.inventory
            if ((0 until inventory.containerSize).none { inventory.getItem(it).get(reference) == digest }) {
                return@registerGlobalReceiver
            }
            val now = player.level().gameTime
            val last = lastRequest[player]
            if (last != null && last.first == digest && now - last.second in 0..19) {
                return@registerGlobalReceiver
            }
            lastRequest[player] = digest to now
            val bytes = try {
                readImage(context.server().serverDirectory.resolve(".orienteering/.map-images/$digest.png"))
            } catch (e: IOException) {
                logger.warn("无法读取路线图 {}", digest, e)
                byteArrayOf()
            } catch (e: IllegalArgumentException) {
                logger.warn("无效的路线图 {}", digest, e)
                byteArrayOf()
            }
            ServerPlayNetworking.send(player, MapImage(digest, bytes))
        }
    }

    private fun readImage(path: Path): ByteArray {
        require(Files.size(path) in 1..MAX_BYTES.toLong()) { "地图文件大小必须在 1 字节到 64 MiB 之间" }
        val bytes = Files.newInputStream(path).use { it.readNBytes(MAX_BYTES + 1) }
        validatePng(bytes)
        return bytes
    }

    /** Check the PNG signature, size limits and dimensions without decoding the pixels. */
    fun validatePng(bytes: ByteArray) {
        require(bytes.size in 33..MAX_BYTES) { "无效的 PNG 文件大小" }
        val header = ByteBuffer.wrap(bytes)
        require(header.getLong(0) == 0x89504e470d0a1a0auL.toLong() && header.getInt(12) == 0x49484452) { "地图必须是 PNG 图片" }
        require(header.getInt(16) in 1..MAX_SIDE && header.getInt(20) in 1..MAX_SIDE) { "地图的每边须为 1–$MAX_SIDE 像素" }
    }

    fun digest(bytes: ByteArray): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    /**
     * Replace the player's existing course maps with every image whose file name starts with
     * [course] (case-insensitive). An exact name match is handed out first.
     */
    fun give(race: RaceSession, player: ServerPlayer, course: String): String {
        clear(player)
        val directory = race.directory.resolve("maps")
        require(Files.isDirectory(directory)) { "请在比赛目录的 maps/ 中放入路线图" }
        val priority = compareBy<Path> { !it.nameWithoutExtension.equals(course, ignoreCase = true) }
            .thenBy { it.fileName.toString() }
        val matches = Files.newDirectoryStream(directory) { path ->
            val supported = path.extension.lowercase(Locale.ROOT) in imageExtensions
            supported && path.nameWithoutExtension.startsWith(course, ignoreCase = true) && Files.isRegularFile(path)
        }
        val files = matches.use { it.sortedWith(priority) }
        val maps = mutableListOf<ItemStack>()
        val skipped = mutableListOf<String>()
        for (file in files) {
            RaceServer.guarded({ error -> skipped.add("${file.fileName}（$error）") }) {
                maps.add(mapItem(file, race.directory.parent))
            }
        }
        require(maps.isNotEmpty()) { "找不到路线 $course 的可用地图。 ${skipped.joinToString()}" }
        val names = maps.joinToString("、") { it.hoverName.string }
        maps.forEach { player.inventory.placeItemBackInInventory(it, Prediction.SERVER_ONLY) }
        return if (skipped.isEmpty()) {
            "已领取地图 $names"
        } else {
            "已领取地图 $names；跳过 ${skipped.joinToString()}"
        }
    }

    private val imageExtensions = setOf("png", "jpg", "jpeg")

    /** Build the map item, converting JPEG to PNG and caching the bytes by digest. */
    private fun mapItem(file: Path, root: Path): ItemStack {
        val bytes = if (file.extension.equals("png", ignoreCase = true)) {
            readImage(file)
        } else {
            jpegAsPng(file)
        }
        val hash = digest(bytes)
        val cached = root.resolve(".map-images/$hash.png")
        if (!Files.isRegularFile(cached)) {
            writeAtomically(cached, bytes)
        }
        return ItemStack(item).apply {
            set(reference, hash)
            set(DataComponents.CUSTOM_NAME, Component.literal(file.nameWithoutExtension))
        }
    }

    private fun jpegAsPng(file: Path): ByteArray {
        require(Files.size(file) in 1..MAX_BYTES.toLong()) { "地图文件大小须在 1 字节到 64 MiB 之间" }
        val reader = ImageIO.getImageReadersByFormatName("JPEG").next()
        val bytes = Files.newInputStream(file).use { it.readNBytes(MAX_BYTES + 1) }
        require(bytes.size <= MAX_BYTES) { "地图超过 64 MiB" }
        val image = try {
            ImageIO.createImageInputStream(ByteArrayInputStream(bytes)).use { input ->
                reader.setInput(input, true, true)
                require(reader.getWidth(0) in 1..MAX_SIDE && reader.getHeight(0) in 1..MAX_SIDE) { "地图每边须为 1–$MAX_SIDE 像素" }
                reader.read(0)
            }
        } finally {
            reader.dispose()
        }
        return ByteArrayOutputStream().use { output ->
            ImageIO.write(image, "png", output)
            output.toByteArray().also(::validatePng)
        }
    }

    private fun clear(player: ServerPlayer) {
        val inventory = player.inventory
        for (slot in 0 until inventory.containerSize) {
            if (inventory.getItem(slot).item === item) {
                inventory.setItem(slot, ItemStack.EMPTY)
            }
        }
    }
}
