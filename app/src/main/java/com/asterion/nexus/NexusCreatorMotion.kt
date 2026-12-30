package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile
import java.io.File
import kotlin.math.*

/**
 * Local K06 authoring from calibrated digital observations. Neither a checker
 * nor precomputed joint tracks are inputs. Only public rig, camera, clocks
 * and frame pixels participate in solving motion. This intermediate is
 * editable and evaluable, not an accepted or signed Knowledge revision.
 */
internal object NexusCreatorMotion {
    private val p = NexusCorpusProtocol
    private val png = Regex("frames/frame_[0-9]{4,}\\.png")
    private val manifest = Regex("([a-f0-9]{64})  ([^\\s]+)")
    private val rgb = Regex("#[a-fA-F0-9]{6}")

    private fun digest(bytes: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun freeHeap():Long=Runtime.getRuntime().let{(it.maxMemory()-(it.totalMemory()-it.freeMemory())).coerceAtLeast(0)}
    private fun fileDigest(file:File,check:()->Unit):String{
        val hash=MessageDigest.getInstance("SHA-256")
        file.inputStream().use{input->val block=ByteArray(65536);while(true){
            check();val n=input.read(block);if(n<0)break;require(n>0);hash.update(block,0,n)
        }}
        return p.hex(hash.digest())
    }

    /** Keep only central-directory/manifest metadata and one selected entry
     * in memory. Every member (including unused media) has exact SHA/CRC
     * custody; no extracted archive paths or executable files are created. */
    private class Archive(private val zip:ZipFile,private val check:()->Unit){
        private val entries=LinkedHashMap<String,java.util.zip.ZipEntry>()
        private val expected=HashMap<String,String>()
        private val verified=HashSet<String>()
        init{
            val initial=freeHeap()/8
            var held=0L
            val iterator=zip.entries()
            while(iterator.hasMoreElements()){
                check();val entry=iterator.nextElement();val name=entry.name
                held=Math.addExact(held,Math.addExact(768L,4L*name.length))
                require(held<=initial){"Motion archive manifest exceeds available memory"}
                require(name.isNotEmpty()&&name !in entries&&!entry.isDirectory&&entry.size>=0&&entry.crc>=0&&
                    !name.contains('\\')&&name.split('/').none{it.isBlank()||it=="."||it==".."}){"Duplicate or unsafe entry in motion archive"}
                entries[name]=entry
            }
            val text=raw("MANIFEST.sha256",true)!!.toString(Charsets.UTF_8)
            for(line in text.trimEnd().lineSequence()){
                check();val (sha,name)=manifest.matchEntire(line)?.destructured?:error("Invalid motion manifest")
                require(name!="MANIFEST.sha256"&&entries.containsKey(name)&&expected.put(name,sha)==null){"Invalid motion manifest roster"}
            }
            require(expected.keys==entries.keys-"MANIFEST.sha256"){"Unbound motion archive contents"}
            // Verify all remaining passive members without allocating them.
            for(name in expected.keys)if(!png.matches(name)&&name !in setOf("camera.json","rig_rest.json","frame_times.csv"))raw(name,false)
        }
        fun frameCount()=entries.keys.count(png::matches)
        fun get(name:String):ByteArray=checkNotNull(raw(name,true))
        fun complete()=require(verified.containsAll(expected.keys)){"Not every original archive member was verified"}
        private fun raw(name:String,keep:Boolean):ByteArray?{
            val entry=entries[name]?:error("Missing original archive member")
            if(keep)require(entry.size in 1..minOf(Int.MAX_VALUE.toLong(),freeHeap()/4)){"Motion member exceeds the current live decode workspace"}
            val out=if(keep)ByteArrayOutputStream()else null
            val hash=MessageDigest.getInstance("SHA-256");val crc=java.util.zip.CRC32()
            val block=ByteArray(65536);var count=0L
            zip.getInputStream(entry).use{input->
                while(true){
                    check();val n=input.read(block);if(n<0)break
                    require(n>0&&n<=entry.size-count){"Motion member extent changed"}
                    count+=n;hash.update(block,0,n);crc.update(block,0,n);out?.write(block,0,n)
                }
            }
            require(count==entry.size&&crc.value==entry.crc){"Motion member extent or CRC changed"}
            if(name!="MANIFEST.sha256")require(p.hex(hash.digest())==expected[name]){"Motion archive contents do not match their manifest"}
            verified+=name
            return out?.toByteArray()
        }
    }

    private data class Point(val x: Double, val y: Double) {
        operator fun minus(b: Point) = Point(x - b.x, y - b.y)
        operator fun plus(b: Point) = Point(x + b.x, y + b.y)
        val length get() = hypot(x, y)
        val angle get() = atan2(y, x)
    }

    private class Camera(c: JSONObject) {
        val width = p.integer(c, "width_px", 32, Int.MAX_VALUE.toLong()).toInt()
        val height = p.integer(c, "height_px", 32, Int.MAX_VALUE.toLong()).toInt()
        private val m = c.getJSONArray("projection_world_to_image")
        private val a = m.getJSONArray(0)
        private val b = m.getJSONArray(1)
        private val xx = a.getDouble(0)
        private val xy = a.getDouble(1)
        private val yx = b.getDouble(0)
        private val yy = b.getDouble(1)
        private val dx = a.getDouble(3)
        private val dy = b.getDouble(3)
        private val det = xx * yy - xy * yx
        val pixel = max(hypot(xx, xy), hypot(yx, yy)) / abs(det)
        init {
            require(width.toLong()*height<=Int.MAX_VALUE && c.getString("model") == "orthographic" &&
                c.getString("lens_distortion") == "none" && !c.getBoolean("rolling_shutter") &&
                m.length() == 2 && a.length() == 4 && b.length() == 4 &&
                a.getDouble(2) == 0.0 && b.getDouble(2) == 0.0 &&
                listOf(dx, dy, xx, xy, yx, yy, det, pixel).all { it.isFinite() } && abs(det) > 1e-8) {
                "This motion pass needs a calibrated orthographic XY camera"
            }
        }
        fun world(u: Double, v: Double) = Point(((u - dx) * yy - (v - dy) * xy) / det,
            ((v - dy) * xx - (u - dx) * yx) / det)
    }

    private class Marker(val color: Int) {
        var count = 0
        var left = Int.MAX_VALUE
        var top = Int.MAX_VALUE
        var right = 0
        var bottom = 0
        fun add(x: Int, y: Int) {
            count++
            left = min(left, x); right = max(right, x)
            top = min(top, y); bottom = max(bottom, y)
        }
        fun center(image: IntArray, camera: Camera): Point {
            require(count >= 16 && right - left <= 64 && bottom - top <= 64 &&
                left >= 3 && top >= 3 && right + 3 < camera.width && bottom + 3 < camera.height) {
                "A motion marker is clipped, missing or ambiguous"
            }
            // Infer the most frequent adjacent ring; only colors on its
            // linear segment to the disk core contribute subpixel coverage.
            val ring = HashMap<Int, Int>()
            for (y in top - 3..bottom + 3) for (x in left - 3..right + 3) {
                val value = image[y * camera.width + x] and 0xffffff
                if (value != color) ring[value] = (ring[value] ?: 0) + 1
            }
            val base = ring.entries.maxByOrNull { it.value }?.key ?: error("Marker has no visible edge")
            val r = base shr 16; val g = (base shr 8) and 255; val b = base and 255
            val dr = (color shr 16) - r; val dg = ((color shr 8) and 255) - g; val db = (color and 255) - b
            val norm = (dr * dr + dg * dg + db * db).toDouble()
            require(norm > 1.0)
            var weight = 0.0; var u = 0.0; var v = 0.0
            for (y in top - 3..bottom + 3) for (x in left - 3..right + 3) {
                val value = image[y * camera.width + x]
                val rr = ((value shr 16) and 255) - r
                val gg = ((value shr 8) and 255) - g
                val bb = (value and 255) - b
                val w = ((rr * dr + gg * dg + bb * db) / norm).coerceIn(0.0, 1.0)
                val er = rr - w * dr; val eg = gg - w * dg; val eb = bb - w * db
                if (er * er + eg * eg + eb * eb > 3.1) continue
                weight += w; u += (x + .5) * w; v += (y + .5) * w
            }
            require(weight >= count * .99 && weight <= count * 1.8 &&
                weight > .45 * (right - left + 1) * (bottom - top + 1)) { "Motion marker has no unique center" }
            return camera.world(u / weight, v / weight)
        }
    }

    private class Rig(val source: JSONObject) {
        val fps = p.integer(source, "fps", 1, 240).toInt()
        val count = p.integer(source, "frame_count", 4, (Int.MAX_VALUE-2).toLong()).toInt()
        val first = source.getJSONArray("link_lengths_m").getDouble(0)
        val second = source.getJSONArray("link_lengths_m").getDouble(1)
        val colors = listOf("root", "elbow", "tip").map {
            val s = source.getJSONObject("landmark_materials_srgb").getString(it)
            require(rgb.matches(s))
            s.drop(1).toInt(16)
        }
        init {
            val joints = source.getJSONArray("joints")
            val names = listOf("Root", "Shoulder", "Elbow", "Tip")
            require(source.getString("units") == "m" && colors.distinct().size == 3 &&
                abs(source.getDouble("duration_s") * fps - count) < 1e-8 &&
                joints.length() == 4 && first in .0001..1000.0 && second in .0001..1000.0) {
                "Motion rig scale, clock or markers are inconsistent"
            }
            fun JSONArray.matches(vararg values: Double) =
                length() == values.size && values.indices.all { getDouble(it) == values[it] }
            for (i in names.indices) {
                val j = joints.getJSONObject(i)
                val length = when (i) { 2 -> first; 3 -> second; else -> 0.0 }
                require(j.getString("name") == names[i] &&
                    (if (i == 0) j.isNull("parent") && j.getBoolean("fixed") else j.getString("parent") == names[i - 1]) &&
                    j.getJSONArray("rest_translation_m").matches(length, 0.0, 0.0) &&
                    j.getJSONArray("rest_rotation_xyzw").matches(0.0, 0.0, 0.0, 1.0) &&
                    (i !in 1..2 || (j.getString("type") == "revolute" && j.getJSONArray("axis_local").matches(0.0, 0.0, 1.0)))) {
                    "Choose a planar, fixed-root two-link rig with local Z hinges"
                }
            }
        }
    }

    private fun unwrap(a: Double, prior: Double) = prior + atan2(sin(a - prior), cos(a - prior))
    private fun polar(length: Double, angle: Double) = Point(length * cos(angle), length * sin(angle))

    /** Joint-space fit minimizes both visible endpoint errors simultaneously. */
    private fun solve(elbow: Point, tip: Point, rig: Rig): DoubleArray {
        var a = elbow.angle
        var b = (tip - elbow).angle
        repeat(5) {
            val u = polar(rig.first, a); val v = polar(rig.second, b)
            val e = elbow - u; val t = tip - (u + v)
            val aa = 2 * rig.first * rig.first; val bb = rig.second * rig.second
            val ab = u.x * v.x + u.y * v.y; val d = aa * bb - ab * ab
            val x = u.x * (e.y + t.y) - u.y * (e.x + t.x)
            val y = v.x * t.y - v.y * t.x
            a += (x * bb - y * ab) / d; b += (y * aa - x * ab) / d
        }
        return doubleArrayOf(a, unwrap(b - a, 0.0))
    }

    /** Evaluable periodic Catmull-Rom controls; no frame lookup or rendered output replay. */
    fun evaluate(curve: JSONObject, seconds: Double): DoubleArray {
        val keys = curve.getJSONArray("controlsRadians")
        val n = keys.length()
        val t = seconds * curve.getInt("fps")
        require(n>=4 && t.isFinite())
        val at = ((t % n) + n) % n
        val i = floor(at).toInt() % n; val f = at - floor(at)
        return DoubleArray(2) { channel ->
            fun value(delta: Int) = keys.getJSONArray(((i.toLong()+delta+n)%n).toInt()).getDouble(channel)
            val b = value(0); val a = unwrap(value(-1), b); val c = unwrap(value(1), b)
            val d = unwrap(value(2), c)
            b + .5 * f * (c - a + f * (2 * a - 5 * b + 4 * c - d + f * (3 * (b - c) + d - a)))
        }
    }

    fun author(bytes: ByteArray, decode: (ByteArray, Int, Int) -> IntArray,
               check: () -> Unit, progress: (String) -> Unit,
               observe: ((index: Int, frames: Int, width: Int, height: Int, pixels: IntArray) -> Unit)? = null): JSONObject {
        val staged=File.createTempFile("nexus-motion-",".zip")
        return try{
            staged.outputStream().use{out->var at=0;while(at<bytes.size){check();val n=minOf(65536,bytes.size-at);out.write(bytes,at,n);at+=n}}
            author(staged,digest(bytes),decode,check,progress,observe)
        }finally{staged.delete()}
    }

    fun author(file:File,sourceSha:String,decode:(ByteArray,Int,Int)->IntArray,
               check:()->Unit,progress:(String)->Unit,
               observe:((index:Int,frames:Int,width:Int,height:Int,pixels:IntArray)->Unit)?=null):JSONObject=
        ZipFile(file).use{zip->
        val contents=Archive(zip,check)
        val cameraBytes=contents.get("camera.json")
        val rigBytes=contents.get("rig_rest.json")
        val clockBytes=contents.get("frame_times.csv")
        val camera = Camera(JSONObject(cameraBytes.toString(Charsets.UTF_8)))
        val rig = Rig(JSONObject(rigBytes.toString(Charsets.UTF_8)))
        require(camera.pixel * 8 < min(rig.first, rig.second)){"Motion scale unsupported"}
        // All controls and residual observations persist in the editable
        // draft, while pixel decode needs only one frame of live workspace.
        val live=Math.addExact(Math.multiplyExact(rig.count.toLong(),512L),Math.multiplyExact(camera.width.toLong()*camera.height,16L))
        require(live<=freeHeap()/2){"Complete motion controls and one original raster require more live workspace"}
        val lines=clockBytes.toString(Charsets.UTF_8).trimEnd().lineSequence().iterator()
        require(lines.hasNext()&&lines.next()=="frame_index,file,time_numerator,time_denominator,time_s,png_sha256"&&contents.frameCount()==rig.count){"Incomplete motion clock"}
        val keys = JSONArray()
        var worst = 0.0
        val observed = ArrayList<Pair<Point, Point>>(rig.count)
        for (index in 0 until rig.count) {
            check()
            if (index % 12 == 0) progress("Reconstructing motion " + (index + 1) + "/" + rig.count)
            require(lines.hasNext()){"Incomplete motion clock"}
            val row = lines.next().split(',')
            require(row.size == 6 && row[0].toInt() == index && row[1] == "frames/frame_" + index.toString().padStart(4, '0') + ".png" &&
                row[2].toInt() == index && row[3].toInt() == rig.fps &&
                abs(row[4].toDouble() - index.toDouble() / rig.fps) <= 1e-9) { "Unexpected motion time or frame order" }
            val raw = contents.get(row[1])
            require(digest(raw) == row[5] && raw.size > 33 &&
                raw.take(8) == listOf(-119,80,78,71,13,10,26,10).map { it.toByte() } &&
                raw[24].toInt() == 8 && raw[25].toInt() == 2) { "Expected bound lossless RGB frame" }
            val pixels = decode(raw, camera.width, camera.height)
            require(pixels.size == camera.width * camera.height)
            val markers = rig.colors.map { Marker(it) }
            val c0 = rig.colors[0]; val c1 = rig.colors[1]; val c2 = rig.colors[2]
            for (y in 0 until camera.height) {
                if (y % 64 == 0) check()
                for (x in 0 until camera.width) when (pixels[y * camera.width + x] and 0xffffff) {
                    c0 -> markers[0].add(x, y)
                    c1 -> markers[1].add(x, y)
                    c2 -> markers[2].add(x, y)
                }
            }
            val (root, elbow, tip) = markers.map { it.center(pixels, camera) }
            require(root.length < .5 * camera.pixel && abs(elbow.length - rig.first) < camera.pixel &&
                abs((tip - elbow).length - rig.second) < camera.pixel) { "Motion observations disagree with camera or rig" }
            val controls = solve(elbow, tip, rig)
            if (index > 0) for (j in 0..1) controls[j] = unwrap(controls[j], keys.getJSONArray(index - 1).getDouble(j))
            keys.put(JSONArray(controls.toList()))
            observed.add(elbow to tip)
            // E04 may measure the same authenticated pixels here. The K06
            // author and its independent verification remain unchanged.
            observe?.invoke(index, rig.count, camera.width, camera.height, pixels)
        }
        require(!lines.hasNext()){"Unexpected additional motion clock rows"}
        contents.complete()
        require(fileDigest(file,check)==sourceSha){"Staged Motion original changed"}
        val curve = JSONObject().put("protocol", "nexus.creator.motion-controls/1")
            .put("basis", "periodic-catmull-rom").put("fps", rig.fps).put("controlsRadians", keys)
            .put("rig", rig.source).put("sourceSha256", sourceSha)
            .put("cameraSha256", digest(cameraBytes)).put("clockSha256", digest(clockBytes))
        for ((i, pair) in observed.withIndex()) {
            if(i%1024==0)check()
            val (a, b) = evaluate(curve, i.toDouble() / rig.fps)
            val elbow = polar(rig.first, a); val tip = elbow + polar(rig.second, a + b)
            worst = max(worst, max((elbow - pair.first).length, (tip - pair.second).length))
        }
        require(worst < camera.pixel) { "Reconstructed rig exceeds one projected pixel of residual" }
        curve.put("maxObservationResidualM", worst)
    }
}
