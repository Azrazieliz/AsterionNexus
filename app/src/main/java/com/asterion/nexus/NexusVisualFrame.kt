package com.asterion.nexus

import com.asterion.nexus.NexusVisualLesson.Crop
import com.asterion.nexus.NexusVisualLesson.Problem
import org.json.JSONObject
import kotlin.math.abs

/** A whole original and a single supervised E01 example are distinct.
 * The source extent, reduction method and resulting lattice are all signed.
 * A local crop is never silently upgraded to whole-picture permission. */
internal data class NexusVisualFrame(val width: Int, val height: Int) {
    init { require(width >= 16 && height >= 16 && width.toLong() * height <= Int.MAX_VALUE / 4L) }

    fun wire(): JSONObject = JSONObject().put("schema", SCHEMA).put("width", width).put("height", height)

    /** Prefer full scale, otherwise the most resolved fit in both axes.
     * Respect the acquired grid's non-shrinking contract and avoid enlarging
     * source pixels. An active component intervention keeps its exact shape. */
    fun grid(minW: Int = 16, minH: Int = 16, fixed: Boolean = false): Crop {
        require(NexusVisualGrid.accepts(minW, minH))
        if (minW > width || minH > height)
            throw Problem("This lesson needs a picture at least " + minW + " × " + minH + " pixels.")
        var grid = Crop(0, 0, minW, minH)
        if (fixed) return grid
        var best = -1L
        var skew = Long.MAX_VALUE
        NexusVisualGrid.developments(minW, minH) { w, h ->
            if (w <= width && h <= height) {
                val x = w.toLong() * height
                val y = h.toLong() * width
                val fit = minOf(x, y)
                if (fit > best || (fit == best && abs(x - y) < skew)) {
                    grid = Crop(0, 0, w, h)
                    best = fit
                    skew = abs(x - y)
                }
            }
        }
        return grid
    }

    fun check(grid: Crop) {
        require(grid.x == 0 && grid.y == 0)
        grid.check(width, height)
    }

    fun summary(grid: Crop): String {
        check(grid)
        val dimensions = width.toString() + " × " + height
        return if (width == grid.width && height == grid.height)
            "Whole picture at original resolution: " + dimensions + "."
        else "Whole picture: " + dimensions + ". This line lesson uses a reduced " +
            grid.width + " × " + grid.height + " image, not full-resolution detail."
    }

    /** Native-size detail navigation independent of thumbnail scale. Each step
     * moves one window, except for a final overlapping window at a short edge. */
    fun move(crop: Crop, dx: Int, dy: Int): Crop {
        crop.check(width, height)
        require(dx in -1..1 && dy in -1..1)
        return crop.copy(x = (crop.x + dx * crop.width).coerceIn(0, width - crop.width),
            y = (crop.y + dy * crop.height).coerceIn(0, height - crop.height))
    }

    /** Decode unsampled sRGB blocks, never a picker thumbnail or whole-image
     * bitmap. Assign every source pixel once by integer coordinates across
     * seams. Straight alpha in/out; transparent pixels contribute no colour.
     * Even the largest admitted original fits Long sums. */
    fun project(grid: Crop, checkCancelled: () -> Unit,
                read: (Int, Int, Int, Int, IntArray) -> Unit): IntArray {
        check(grid)
        val cells = grid.width * grid.height
        if (width == grid.width && height == grid.height) {
            checkCancelled()
            return IntArray(cells).also { read(0, 0, width, height, it); checkCancelled() }
        }
        val count = LongArray(cells)
        val alpha = LongArray(cells)
        val red = LongArray(cells)
        val green = LongArray(cells)
        val blue = LongArray(cells)
        val span = minOf(2048, width)
        val rows = minOf(height, 2048, (512 * 1024) / span)
        val block = IntArray(span * rows)
        val columns = IntArray(span)
        for (top in 0 until height step rows) {
            val h = minOf(rows, height - top)
            for (left in 0 until width step span) {
                checkCancelled()
                val w = minOf(span, width - left)
                read(left, top, w, h, block)
                for (x in 0 until w) columns[x] = ((left + x).toLong() * grid.width / width).toInt()
                for (y in 0 until h) {
                    checkCancelled()
                    val row = ((top + y).toLong() * grid.height / height).toInt() * grid.width
                    for (x in 0 until w) {
                        val index = row + columns[x]
                        val pixel = block[y * w + x]
                        val a = (pixel ushr 24).toLong()
                        count[index]++
                        alpha[index] += a
                        red[index] += (pixel ushr 16 and 255) * a
                        green[index] += (pixel ushr 8 and 255) * a
                        blue[index] += (pixel and 255) * a
                    }
                }
            }
        }
        checkCancelled()
        require(count.sum() == width.toLong() * height && count.all { it > 0 })
        fun mean(sum: Long, weight: Long) = ((sum + weight / 2) / weight).toInt()
        return IntArray(cells) { i ->
            val a = alpha[i]
            if (a == 0L) 0 else (mean(a, count[i]) shl 24) or (mean(red[i], a) shl 16) or
                (mean(green[i], a) shl 8) or mean(blue[i], a)
        }
    }

    companion object {
        private const val SCHEMA = "nexus.whole-picture-srgb-alpha-box/1"
        fun read(row: JSONObject): NexusVisualFrame {
            require(row.getString("schema") == SCHEMA)
            return NexusVisualFrame(row.getInt("width"), row.getInt("height"))
        }
    }
}
