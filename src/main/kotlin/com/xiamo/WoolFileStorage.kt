package com.xiamo

import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import net.fabricmc.api.ModInitializer
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback
import net.minecraft.block.Blocks
import net.minecraft.server.command.CommandManager.argument
import net.minecraft.server.command.CommandManager.literal
import net.minecraft.server.command.CommandManager.RegistrationEnvironment
import net.minecraft.server.command.ServerCommandSource
import net.minecraft.text.Text
import net.minecraft.util.math.BlockPos
import com.mojang.brigadier.CommandDispatcher
import net.minecraft.command.CommandRegistryAccess
import net.minecraft.world.World
import java.io.File
import java.io.FileInputStream
import java.io.ByteArrayOutputStream
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import java.util.zip.GZIPInputStream


object WoolFileStorage : ModInitializer {
    private const val MAX_FILE_SIZE = 100 * 1024 * 1024
    private const val MAX_LAYERS = 1000
    private const val HEADER_SIZE_BYTES = 4
    private const val HEADER_SIZE_wools = HEADER_SIZE_BYTES * 2

    private val woolColors = arrayOf(
        Blocks.WHITE_WOOL, Blocks.ORANGE_WOOL, Blocks.MAGENTA_WOOL, Blocks.LIGHT_BLUE_WOOL,
        Blocks.YELLOW_WOOL, Blocks.LIME_WOOL, Blocks.PINK_WOOL, Blocks.GRAY_WOOL,
        Blocks.LIGHT_GRAY_WOOL, Blocks.CYAN_WOOL, Blocks.PURPLE_WOOL, Blocks.BLUE_WOOL,
        Blocks.BROWN_WOOL, Blocks.GREEN_WOOL, Blocks.RED_WOOL, Blocks.BLACK_WOOL
    )

    override fun onInitialize() {
        CommandRegistrationCallback.EVENT.register { dispatcher: CommandDispatcher<ServerCommandSource>, registryAccess: CommandRegistryAccess, environment: RegistrationEnvironment ->
            dispatcher.register(
                literal("woolstore")
                    .then(argument("path", StringArgumentType.string())
                        .then(argument("X", IntegerArgumentType.integer())
                            .then(argument("Y", IntegerArgumentType.integer())
                                .then(argument("Z", IntegerArgumentType.integer())
                                    .then(argument("width", IntegerArgumentType.integer(1))
                                        .then(argument("depth", IntegerArgumentType.integer(1))
                                            .executes { ctx ->
                                                val src = ctx.source
                                                val path = StringArgumentType.getString(ctx, "path")
                                                val x = IntegerArgumentType.getInteger(ctx, "X")
                                                val y = IntegerArgumentType.getInteger(ctx, "Y")
                                                val z = IntegerArgumentType.getInteger(ctx, "Z")
                                                val width = IntegerArgumentType.getInteger(ctx, "width")
                                                val depth = IntegerArgumentType.getInteger(ctx, "depth")
                                                storeFileLayered(src, path, x, y, z, width, depth)
                                                1
                                            })))))))

            dispatcher.register(
                literal("woolload")
                    .then(argument("outPath", StringArgumentType.string())
                        .then(argument("X", IntegerArgumentType.integer())
                            .then(argument("Y", IntegerArgumentType.integer())
                                .then(argument("Z", IntegerArgumentType.integer())
                                    .then(argument("width", IntegerArgumentType.integer(1))
                                        .then(argument("depth", IntegerArgumentType.integer(1))
                                            .executes { ctx ->
                                                val src = ctx.source
                                                val outPath = StringArgumentType.getString(ctx, "outPath")
                                                val x = IntegerArgumentType.getInteger(ctx, "X")
                                                val y = IntegerArgumentType.getInteger(ctx, "Y")
                                                val z = IntegerArgumentType.getInteger(ctx, "Z")
                                                val width = IntegerArgumentType.getInteger(ctx, "width")
                                                val depth = IntegerArgumentType.getInteger(ctx, "depth")
                                                loadFileLayered(src, outPath, x, y, z, width, depth)
                                                1
                                            })))))))
        }
    }

    private fun storeFileLayered(src: ServerCommandSource, path: String, X: Int, Y: Int, Z: Int, width: Int, depth: Int) {
        val bytes = readBytes(path)
        if (bytes == null) {
            src.sendFeedback({ Text.literal("§c未知错误读取不了: $path") }, false)
            return
        }

        val originalSize = bytes.size

        if (originalSize > MAX_FILE_SIZE) {
            src.sendFeedback({ Text.literal("§c文件过大，最大支持 ${MAX_FILE_SIZE / 1024 / 1024}MB，当前文件: ${originalSize / 1024 / 1024}MB") }, false)
            return
        }

        src.sendFeedback({ Text.literal("§e正在压缩文件...") }, false)
        val compressedBytes = try {
            compressData(bytes)
        } catch (e: Exception) {
            src.sendFeedback({ Text.literal("§c压缩失败: ${e.message}") }, false)
            return
        }

        val compressedSize = compressedBytes.size
        val lengthBytes = intToBytes(compressedSize, HEADER_SIZE_BYTES)
        val allBytes = lengthBytes + compressedBytes
        val wools = bytesToWools(allBytes)

        val layerSize = width * depth
        val totalLayers = (wools.size + layerSize - 1) / layerSize

        src.sendFeedback({ Text.literal("§a开始写入羊毛方块... (${totalLayers} 层)") }, false)

        for (layer in 0 until totalLayers) {
            val start = layer * layerSize
            val end = minOf(start + layerSize, wools.size)
            val layerwools = wools.subList(start, end)

            for (i in layerwools.indices) {
                val nx = i % width
                val nz = i / width
                val ny = Y + layer
                val colorIndex = layerwools[i].coerceIn(0, 15)
                val block = woolColors[colorIndex].defaultState
                src.world.setBlockState(BlockPos(X + nx, ny, Z + nz), block, 3)
            }

            if (layer % 5 == 0 || layer == totalLayers - 1) {
                src.sendFeedback({ Text.literal("§e进度: $layer / $totalLayers 层") }, false)
            }
        }
        src.sendFeedback({ Text.literal("§a写入完成！总计 ${wools.size} 半字节，分 ${totalLayers} 层存储") }, false)
    }

    private fun loadFileLayered(src: ServerCommandSource, outPath: String, X: Int, Y: Int, Z: Int, width: Int, depth: Int) {
        val layerSize = width * depth
        val wools = mutableListOf<Int>()
        src.sendFeedback({ Text.literal("§a开始读取羊毛数据...") }, false)
        var layer = 0
        while (layer < MAX_LAYERS) {
            var readAny = false
            for (i in 0 until layerSize) {
                val nx = i % width
                val nz = i / width
                val ny = Y + layer
                val block = src.world.getBlockState(BlockPos(X + nx, ny, Z + nz)).block
                val idx = woolColors.indexOf(block)
                if (idx >= 0) {
                    wools.add(idx)
                    readAny = true
                } else {
                    wools.add(0)
                }
            }
            if (!readAny) break
            layer++

            if (layer % 10 == 0) {
                src.sendFeedback({ Text.literal("§e已读取 $layer 层...") }, false)
            }
        }

        if (wools.size < HEADER_SIZE_wools) {
            src.sendFeedback({ Text.literal("§c错误：读取的数据不足，至少需要${HEADER_SIZE_wools}个半字节来存储文件长度信息") }, false)
            return
        }


        val lengthBytes = ByteArray(HEADER_SIZE_BYTES)
        for (i in 0 until HEADER_SIZE_BYTES) {
            if (i*2+1 >= wools.size) {
                src.sendFeedback({ Text.literal("§c错误：数据损坏，无法读取文件长度") }, false)
                return
            }
            lengthBytes[i] = woolsToByte(wools[i*2], wools[i*2+1])
        }
        val fileSize = bytesToInt(lengthBytes)


        if (fileSize <= 0 || fileSize > MAX_FILE_SIZE) {
            src.sendFeedback({ Text.literal("§c错误：文件大小异常 ($fileSize bytes)，可能数据已损坏") }, false)
            return
        }


        val requiredwools = HEADER_SIZE_wools + fileSize * 2
        if (wools.size < requiredwools) {
            src.sendFeedback({ Text.literal("§c错误：数据不完整，需要 $requiredwools 个半字节，但只有 ${wools.size} 个") }, false)
            return
        }

        val bytes = ByteArray(fileSize)
        for (i in 0 until fileSize) {
            val highNibbleIdx = (i + HEADER_SIZE_BYTES) * 2
            val lowNibbleIdx = (i + HEADER_SIZE_BYTES) * 2 + 1
            if (highNibbleIdx >= wools.size || lowNibbleIdx >= wools.size) {
                src.sendFeedback({ Text.literal("§c错误：在恢复第 $i 字节时索引越界") }, false)
                return
            }
            bytes[i] = woolsToByte(wools[highNibbleIdx], wools[lowNibbleIdx])
        }

        src.sendFeedback({ Text.literal("§e正在解压缩数据...") }, false)
        val decompressedBytes = try {
            decompressData(bytes)
        } catch (e: Exception) {
            src.sendFeedback({ Text.literal("§c解压失败: ${e.message}，可能数据已损坏") }, false)
            return
        }

        val decompressedSize = decompressedBytes.size
        src.sendFeedback({ Text.literal("§a解压完成！压缩数据: ${formatSize(fileSize)}, 原始大小: ${formatSize(decompressedSize)}") }, false)

        try {
            Files.write(File(outPath).toPath(), decompressedBytes)
            src.sendFeedback({ Text.literal("§a恢复完成！文件: $outPath (${layer} 层羊毛)") }, false)
        } catch (e: Exception) {
            src.sendFeedback({ Text.literal("§c写入文件失败: ${e.message}") }, false)
        }
    }


    private fun formatSize(bytes: Int): String {
        return when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> "%.2f KB".format(bytes / 1024.0)
            else -> "%.2f MB".format(bytes / (1024.0 * 1024.0))
        }
    }


    private fun compressData(data: ByteArray): ByteArray {
        val outputStream = ByteArrayOutputStream()
        GZIPOutputStream(outputStream).use { gzip ->
            gzip.write(data)
        }
        return outputStream.toByteArray()
    }


    private fun decompressData(compressedData: ByteArray): ByteArray {
        val inputStream = ByteArrayInputStream(compressedData)
        return GZIPInputStream(inputStream).use { gzip ->
            gzip.readAllBytes()
        }
    }


    private fun bytesToWools(bytes: ByteArray): List<Int> {
        val wools = mutableListOf<Int>()
        for (b in bytes) {
            val ub = b.toInt() and 0xFF
            wools.add(ub shr 4)
            wools.add(ub and 0x0F)
        }
        return wools
    }


    private fun woolsToByte(highNibble: Int, lowNibble: Int): Byte {
        return ((highNibble shl 4) or lowNibble).toByte()
    }


    private fun intToBytes(value: Int, size: Int): ByteArray {
        val bytes = ByteArray(size)
        for (i in 0 until size) {
            bytes[i] = ((value shr (8 * (size - 1 - i))) and 0xFF).toByte()
        }
        return bytes
    }


    private fun bytesToInt(bytes: ByteArray): Int {
        var result = 0
        for (i in bytes.indices) {
            result = (result shl 8) or (bytes[i].toInt() and 0xFF)
        }
        return result
    }


    private fun readBytes(path: String): ByteArray? {
        return try {
            val file = File(path)
            if (!file.exists()) {
                println("[WoolFileStorage] 文件不存在: $path")
                return null
            }
            if (!file.canRead()) {
                println("[WoolFileStorage] 无权限读取文件: $path")
                return null
            }
            FileInputStream(file).use { it.readAllBytes() }
        } catch (e: Exception) {
            println("[WoolFileStorage] 读取文件异常: ${e.message}")
            e.printStackTrace()
            null
        }
    }
}