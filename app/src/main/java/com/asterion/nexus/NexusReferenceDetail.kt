package com.asterion.nexus

import android.graphics.Bitmap
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Native-resolution statistics in normalized spatial cells. Carry the
 * previous row across region boundaries, including the last partial strip. */
internal object NexusReferenceDetail {
    @Suppress("DEPRECATION")
    fun measure(file: File, signal: CancellationSignal, raster: java.io.OutputStream? = null): JSONObject {
        val decoder = requireNotNull(BitmapRegionDecoder.newInstance(file.path, false))
        try {
            val w = decoder.width
            val h = decoder.height
            require(w >= 16 && h >= 16 && Math.multiplyExact(w.toLong(),h.toLong())<=Long.MAX_VALUE/65025L)
            require(NexusJournalWire.admitLocal(Math.multiplyExact(w.toLong(),if(raster!=null)12L else 8L),2))
            if (raster != null) NexusCanvasCapacity.pixels(w, h)
            val rgba = if (raster != null) ByteArray(Math.multiplyExact(w, 4)) else null
            val cells = Array(256) { LongArray(7) }
            val above = IntArray(w)
            val row = IntArray(w)
            var top = 0
            val options = android.graphics.BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inScaled = false
            }
            while (top < h) {
                signal.throwIfCanceled()
                val bottom = minOf(h.toLong(), top.toLong() + (1048576 / w).coerceIn(1, 256)).toInt()
                val bitmap = requireNotNull(decoder.decodeRegion(Rect(0, top, w, bottom), options))
                try {
                    require(bitmap.width == w && bitmap.height == bottom - top)
                    for (y in top until bottom) {
                        signal.throwIfCanceled()
                        bitmap.getPixels(row, 0, w, 0, y - top, w, 1)
                        var left = 0
                        for (x in row.indices) {
                            val pixel = row[x]
                            require(pixel ushr 24 == 255) { "A full-resolution reference contains transparency" }
                            val r = pixel ushr 16 and 255
                            val g = pixel ushr 8 and 255
                            val b = pixel and 255
                            if (rgba != null) {
                                rgba[4*x] = r.toByte()
                                rgba[4*x+1] = g.toByte()
                                rgba[4*x+2] = b.toByte()
                                rgba[4*x+3] = (-1).toByte()
                            }
                            val l = (54 * r + 183 * g + 19 * b + 128) ushr 8
                            val cell = cells[(16L*y/h*16+16L*x/w).toInt()]
                            cell[0]++
                            cell[1] += l.toLong()
                            cell[2] += (l * l).toLong()
                            if (x != 0) cell[3] += kotlin.math.abs(l - left).toLong()
                            if (y != 0) cell[4] += kotlin.math.abs(l - above[x]).toLong()
                            cell[5] += (r - g).toLong()
                            cell[6] += (b - g).toLong()
                            left = l
                            above[x] = l
                        }
                        if (rgba != null) checkNotNull(raster).write(rgba)
                    }
                } finally { bitmap.recycle() }
                top = bottom
            }
            return JSONObject().put("width", w).put("height", h)
                .put("cells", JSONArray(cells.map { JSONArray(it.toList()) }))
        } finally { decoder.recycle() }
    }
}
