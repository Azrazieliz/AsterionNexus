package com.asterion.nexus

import com.asterion.nexus.NexusVisualLesson.Problem
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.CRC32

/** One bounded read of the original bytes. A reservation commits to a
 * complete, static PNG container, not merely its first header. Never
 * inflate or observe the pixels of an independent reference here. */
internal object NexusVisualStill {
    const val LIBRARY_COMPONENT_SIDE = 8

    enum class Purpose(val minimumPngSide:Int) {
        PICTURE(16), RESERVE(16), RECHECK(16), LIBRARY_COMPONENT(LIBRARY_COMPONENT_SIDE)
    }

    internal fun pngExtentMessage(minimumSide:Int) =
        "Choose a PNG at least $minimumSide pixels per side within the supported canvas size."

    private fun invalid(): Nothing =
        throw Problem("Choose a complete still PNG with no extra data after the picture.")

    fun fingerprint(size: Long, purpose: Purpose, check: () -> Unit,
                    readAt: (Long, ByteArray, Int, Int) -> Int): String {
        val hash = MessageDigest.getInstance("SHA-256")
        val source = object : InputStream() {
            var at = 0L
            private val one = ByteArray(1)
            override fun read(): Int =
                if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 255

            override fun read(bytes: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                check()
                if (at == size) {
                    if (readAt(at, bytes, off, 1) != 0) throw Problem("The picture changed during selection.")
                    return -1
                }
                val requested = minOf(len.toLong(), size - at).toInt()
                val n = readAt(at, bytes, off, requested)
                if (n !in 1..requested) throw Problem("The picture could not be read completely. Reselect it.")
                at += n
                return n
            }
        }
        if (size < 8) invalid()
        try {
            DataInputStream(BufferedInputStream(DigestInputStream(source, hash), 128 * 1024)).use { input ->
                val scratch = ByteArray(32 * 1024)
                val signature = input.readLong()
                if (purpose != Purpose.RECHECK && signature == 0x89504e470d0a1a0aUL.toLong()) {
                    png(input, size, scratch, purpose.minimumPngSide, check)
                } else {
                    if (purpose == Purpose.RESERVE) throw Problem("Reserve only still PNG originals.")
                    if (purpose != Purpose.RECHECK && signature ushr 40 != 0xffd8ffL)
                        throw Problem("Choose a local PNG or JPEG picture.")
                    while (input.read(scratch) != -1) check()
                }
            }
        } catch (_: EOFException) { invalid() }
        check()
        if (source.at != size) invalid()
        return NexusCorpusProtocol.hex(hash.digest())
    }

    private fun png(input: DataInputStream, size: Long, scratch: ByteArray, minimumSide:Int, check: () -> Unit) {
        val crc = CRC32()
        val type = ByteArray(4)
        val header = ByteBuffer.wrap(type)
        var offset = 8L
        var color = -1
        var depth = -1
        var palette = false
        var data = false
        var afterData = false
        var payload = false
        while (offset <= size - 12) {
            check()
            val n = input.readInt()
            if (n < 0 || n > size - offset - 12) invalid()
            input.readFully(type)
            if (type.any { it.toInt() !in 65..90 && it.toInt() !in 97..122 } || type[2].toInt() !in 65..90) invalid()
            val tag = header.getInt(0)
            if (color == -1 && tag != 0x49484452) invalid()
            crc.reset()
            crc.update(type)
            var left = n
            while (left > 0) {
                check()
                val count = minOf(left, scratch.size)
                input.readFully(scratch, 0, count)
                crc.update(scratch, 0, count)
                left -= count
            }
            if (input.readInt() != crc.value.toInt()) invalid()
            offset += 12L + n
            if (data && tag != 0x49444154) afterData = true
            when (tag) {
                0x49484452 -> {
                    if (n != 13 || color != -1) invalid()
                    val fields = ByteBuffer.wrap(scratch)
                    val width = fields.int
                    val height = fields.int
                    if (width < minimumSide || height < minimumSide || width.toLong() * height > Int.MAX_VALUE / 4)
                        throw Problem(pngExtentMessage(minimumSide))
                    depth = fields.get().toInt()
                    color = fields.get().toInt()
                    val valid = when (color) {
                        0 -> depth in setOf(1, 2, 4, 8, 16)
                        3 -> depth in setOf(1, 2, 4, 8)
                        2, 4, 6 -> depth == 8 || depth == 16
                        else -> false
                    }
                    if (!valid || fields.get().toInt() != 0 || fields.get().toInt() != 0 ||
                        fields.get().toInt() !in 0..1) invalid()
                }
                0x6163544c, 0x6663544c, 0x66644154 ->
                    throw Problem("Choose a still picture, not an animation.")
                0x504c5445 -> {
                    if (data || palette || color == 0 || color == 4 || n !in 3..768 || n % 3 != 0 ||
                        color == 3 && n / 3 > (1 shl depth)) invalid()
                    palette = true
                }
                0x49444154 -> {
                    if (afterData || color == 3 && !palette) invalid()
                    data = true
                    payload = payload || n > 0
                }
                0x49454e44 -> {
                    if (n != 0 || !payload || offset != size || input.read() != -1) invalid()
                    return
                }
                else -> if (type[0].toInt() in 65..90) invalid()
            }
        }
        invalid()
    }
}
