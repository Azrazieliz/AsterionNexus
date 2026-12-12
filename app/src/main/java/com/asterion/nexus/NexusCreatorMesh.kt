package com.asterion.nexus

import org.json.JSONObject
import java.security.MessageDigest
import kotlin.math.*

/** A view of measured, normalized construction inputs. Not the output of
 * GeometryModel, a complete OBJ, or permission to re-read the source. */
internal class NexusCreatorMesh private constructor(
    val points: List<Point>, val triangles: List<List<Int>>, val original: String
) {
    data class Observation(val request: String, val ordinal: Int, val sample: String)
    data class Point(val x: Double, val y: Double, val z: Double) {
        operator fun minus(b: Point) = Point(x - b.x, y - b.y, z - b.z)
        val norm get() = sqrt(x*x + y*y + z*z)
    }
    private val center = Point(points.map { it.x }.average(), points.map { it.y }.average(), points.map { it.z }.average())
    private val radius = points.maxOf { (it - center).norm }.also { require(it.isFinite() && it > 0) }

    /** Orthographic orbit; all views use one center, one scale and the exact
     * source indices. Coincident but distinct vertices must stay distinct. */
    fun project(yawDegrees: Double, tiltDegrees: Double): List<Point> {
        require(yawDegrees in -180.0..180.0 && tiltDegrees in -90.0..90.0)
        val a = Math.toRadians(yawDegrees)
        val b = Math.toRadians(tiltDegrees)
        return points.map { point ->
            val (x, y, z) = point - center
            val depth = -x * sin(a) + z * cos(a)
            Point((x * cos(a) + z * sin(a)) / radius, (y * cos(b) - depth * sin(b)) / radius,
                (y * sin(b) + depth * cos(b)) / radius)
        }
    }

    companion object {
        private val p = NexusCorpusProtocol
        private const val L = NexusCreatorGeometry.LENGTH
        private const val F = NexusCreatorGeometry.FACES

        /** Only called on a summary returned by verified native inspection.
         * Old surface-normal-only checkpoints have no measured program. */
        fun observation(task: NexusCreatorTask, fit: NexusCreatorFit, summary: JSONObject): Observation? {
            if (!NexusCreatorJobs.study(task, "E03") || task.stage != NexusCreatorTask.Stage.PREPARED ||
                !fit.complete || fit.historical || fit.staged || fit.step != NexusCreatorCurriculum.STEPS ||
                fit.objective != "cross_entropy + mse" || fit.approvalBinding != NexusCreatorFit.binding(task) ||
                summary.opt("staged") != false || summary.opt("historical") != false) return null
            val last = summary.optJSONObject("lastObservation") ?: return null
            if (last.opt("reportedOrdinalMatches") != true) return null
            val request = summary.opt("requestSha256") as? String ?: return null
            val sample = last.opt("sampleSha256") as? String ?: return null
            val ordinal = fit.step - 1
            if (!p.sha.matches(request) || !p.sha.matches(sample) ||
                last.opt("ordinal") !in listOf<Any>(ordinal, ordinal.toLong())) return null
            return Observation(request, ordinal, sample)
        }

        /** Decode the actual event sequence and pointers, not the padded
         * vertex tensor as a triangle soup. Never synthesize missing faces. */
        fun read(task: NexusCreatorTask, fit: NexusCreatorFit, raw: ByteArray): NexusCreatorMesh {
            val selection = checkNotNull(fit.mesh)
            require(NexusCreatorJobs.study(task, "E03") && task.stage == NexusCreatorTask.Stage.PREPARED &&
                !fit.historical && !fit.staged && fit.complete && fit.step == NexusCreatorCurriculum.STEPS &&
                selection.ordinal == fit.step - 1 && fit.approvalBinding == NexusCreatorFit.binding(task) &&
                raw.size in 1..1_048_576 && p.hex(MessageDigest.getInstance("SHA-256").digest(raw)) == selection.sample)
            val page = JSONObject(String(raw, Charsets.UTF_8))
            val evidence = page.getJSONArray("evidence")
            // The one stage assigns at least one sample to each original
            // in approval order. Its last sample belongs to the last source.
            require(page.get("stage") == "stage-0" && evidence.length() == 1 &&
                evidence.get(0) == fit.originals.last() && fit.originals.size == task.originals.size)
            val fields = page.getJSONObject("fields")
            fun tensor(name: String, type: String, vararg shape: Int): List<Number> {
                val tensor = fields.getJSONObject(name)
                val dims = tensor.getJSONArray("shape")
                require(tensor.get("dtype") == type && dims.length() == shape.size &&
                    shape.indices.all { dims.get(it) == shape[it] || dims.get(it) == shape[it].toLong() })
                val values = tensor.getJSONArray("values")
                require(values.length() == shape.fold(1, Int::times))
                return List(values.length()) { values.get(it) as Number }
            }
            fun integer(v: Number) = v.toInt().also { require(it.toDouble() == v.toDouble()) }
            val program = tensor("target", "int32", 1, L).map(::integer)
            val count = program.drop(1).takeWhile { it == 9 }.size
            val faces = program.drop(1 + count).takeWhile { it == 10 }.size
            require(count in 3..3*F && faces in 1..F)
            require(program == listOf(8) + List(count) { 9 } + List(faces) { 10 } + listOf(14, 2) +
                List(L - count - faces - 3) { -100 })
            val xyz = tensor("vertices", "f32le", 1, F*3, 3)
            val coordinates = tensor("coordinates", "f32le", 1, L, 3)
            val valid = tensor("coordinates_valid", "f32le", 1, L, 3)
            val points = List(count) { i ->
                fun coordinate(axis: Int): Double {
                    val index = i * 3 + axis
                    val value = xyz[index].toDouble()
                    require(value in -1.0..1.0 && value == coordinates[index + 3].toDouble() &&
                        valid[index + 3].toDouble() == 1.0)
                    return value
                }
                Point(coordinate(0), coordinate(1), coordinate(2))
            }
            val pointers = tensor("vertex_target", "int32", 1, L, 3).map(::integer)
            val triangles = List(faces) { i ->
                val row = count + i + 1
                val face = pointers.subList(3 * row, 3 * row + 3)
                require(face.distinct().size == 3 && face.all { it in points.indices })
                face
            }
            require(triangles.flatten().toSet() == points.indices.toSet() &&
                triangles.map { it.sorted() }.distinct().size == triangles.size)
            return NexusCreatorMesh(points, triangles, fit.originals.last())
        }
    }
}
