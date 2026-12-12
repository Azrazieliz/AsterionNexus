package com.asterion.nexus

import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale
import kotlin.math.*

/** Render the fitted two-link curve in its own metric coordinates. Neither a
 * synthetic example nor the recording is ever substituted for an invalid fit. */
@Composable
internal fun CreatorMotionDraft(task: NexusCreatorTask) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    var requested by remember(task.id) { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var current by remember(task.workName) { mutableStateOf<JSONObject?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf("") }
    LaunchedEffect(task.workName, requested, reload) {
        busy = true
        current = null
        failure = ""
        val revision = requested
        try {
            current = withContext(Dispatchers.IO) { NexusCreatorCore.motion(app, task.id, revision) }
            if (current == null && (revision != null || task.stage == NexusCreatorTask.Stage.PREPARED))
                failure = "The saved draft couldn’t be found."
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failure = "The draft couldn’t be independently reopened." }
        finally { busy = false }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (failure.isNotBlank()) {
        Text(failure, color = MaterialTheme.colorScheme.error)
        TextButton(onClick = { requested = null; reload++ }, enabled = !busy) { Text("Reload current draft") }
    }
    val curve = current ?: return
    val digest = curve.getString("draftDigest")
    val parent = curve.optString("parentDraftDigest").takeIf { it.isNotBlank() }
    val edition = curve.getInt("edition")
    HorizontalDivider()
    Text("Motion draft · revision " + edition, style = MaterialTheme.typography.titleMedium)
    Text("Private controls, not a signed Motion file.", style = MaterialTheme.typography.bodyMedium)
    key(digest) {
        CurvePlayer(curve, context as? ComponentActivity, requested == null && edition < 256, busy) { frame, a, b ->
            if (!busy) {
                busy = true
                failure = ""
                scope.launch {
                    try {
                        current = withContext(Dispatchers.IO) {
                            NexusCreatorCore.editMotion(app, task.id, digest, frame, a, b)
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { failure = "Couldn’t save against this revision. Check the current draft and storage." }
                    finally { busy = false }
                }
            }
        }
    }
    if (curve.has("maxObservationResidualM"))
        Text("Maximum fitted endpoint error · " + String.format(Locale.ROOT, "%.3f mm", curve.getDouble("maxObservationResidualM") * 1000),
            style = MaterialTheme.typography.bodySmall)
    else Text("Edited controls. No fit or qualification result is claimed for this revision.", style = MaterialTheme.typography.bodySmall)
    if (edition >= 256 && requested == null) Text("This draft has reached its 256-revision limit.")
    Row {
        if (parent != null) TextButton(onClick = { requested = parent }, enabled = !busy) { Text("Previous revision") }
        if (requested != null) TextButton(onClick = { requested = null }, enabled = !busy) { Text("Current draft") }
    }
    CreatorPin("Draft SHA-256", digest)
    CreatorPin("Observation SHA-256", curve.getString("sourceSha256"))
}

@Composable
private fun CurvePlayer(curve: JSONObject, owner: ComponentActivity?, editable: Boolean, busy: Boolean,
                        save: (Int, Double, Double) -> Unit) {
    val keys = curve.getJSONArray("controlsRadians")
    val count = keys.length()
    val fps = curve.getInt("fps")
    val lengths = curve.getJSONObject("rig").getJSONArray("link_lengths_m")
    val upper = lengths.getDouble(0)
    val lower = lengths.getDouble(1)
    var playing by remember { mutableStateOf(false) }
    var frame by remember { mutableIntStateOf(curve.optInt("editedFrame", 0).coerceIn(0, count - 1)) }
    var time by remember { mutableDoubleStateOf(frame.toDouble() / fps) }
    val first = keys.getJSONArray(frame).getDouble(0)
    val second = keys.getJSONArray(frame).getDouble(1)
    var a by remember(frame) { mutableDoubleStateOf(first) }
    var b by remember(frame) { mutableDoubleStateOf(second) }
    val dirty = a != first || b != second
    fun seek(at: Int) {
        playing = false
        frame = at.coerceIn(0, count - 1)
        time = frame.toDouble() / fps
    }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE && playing) seek((time * fps).roundToInt() % count)
        }
        owner?.lifecycle?.addObserver(observer)
        onDispose { owner?.lifecycle?.removeObserver(observer) }
    }
    LaunchedEffect(playing) {
        if (playing) {
            val start = withFrameNanos { it }
            val offset = time
            while (playing) {
                val tick = withFrameNanos { it }
                time = (offset + (tick - start) / 1e9) % (count.toDouble() / fps)
            }
        }
    }
    val angles = if (playing) NexusCreatorMotion.evaluate(curve, time) else doubleArrayOf(a, b)
    val position = if (playing) floor(time * fps).toInt().coerceIn(0, count - 1) else frame
    val colors = MaterialTheme.colorScheme
    val description = "Sample " + (position + 1) + " of " + count + " · " + fps + " fps"
    val trail = remember(curve) {
        List(count) { i ->
            val key = keys.getJSONArray(i)
            val u = key.getDouble(0)
            val v = u + key.getDouble(1)
            Offset((upper * cos(u) + lower * cos(v)).toFloat(), (-upper * sin(u) - lower * sin(v)).toFloat())
        }
    }
    Canvas(Modifier.fillMaxWidth().height(220.dp).background(colors.surfaceVariant, MaterialTheme.shapes.medium)
        .semantics { contentDescription = "Two-link motion. " + description }) {
        val scale = (size.minDimension * .43 / (upper + lower)).toFloat()
        val origin = center
        fun arm(angle: Double, length: Double) = Offset((length * cos(angle) * scale).toFloat(), (-length * sin(angle) * scale).toFloat())
        val elbow = origin + arm(angles[0], upper)
        val tip = elbow + arm(angles[0] + angles[1], lower)
        drawCircle(colors.outline, size.minDimension * .43f, origin, style = Stroke(1.dp.toPx()))
        for (sample in trail) drawCircle(colors.primary.copy(alpha = .30f), 1.5.dp.toPx(), origin + sample * scale)
        drawLine(colors.primary, origin, elbow, 5.dp.toPx(), StrokeCap.Round)
        drawLine(colors.onSurface, elbow, tip, 4.dp.toPx(), StrokeCap.Round)
        drawCircle(colors.primary, 5.dp.toPx(), origin)
        drawCircle(colors.onSurface, 6.dp.toPx(), elbow)
        drawCircle(colors.surface, 3.dp.toPx(), elbow)
        drawCircle(colors.onSurface, 5.dp.toPx(), tip)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(description, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
        TextButton(enabled = !dirty && !busy, onClick = {
            if (playing) seek((time * fps).roundToInt() % count) else playing = true
        }) { Text(if (playing) "Pause" else "Play") }
    }
    Slider(value = position.toFloat(), onValueChange = { seek(it.roundToInt()) },
        modifier = Modifier.semantics { contentDescription = "Motion sample" }, enabled = !dirty && !busy,
        steps = count - 2, valueRange = 0f..(count - 1).toFloat())
    if (editable && !playing) {
        AngleControl("Shoulder", a, first, !busy) { a = it }
        AngleControl("Elbow", b, second, !busy) { b = it }
        if (dirty) Row {
            Button(onClick = { save(frame, a, b) }, enabled = !busy) { Text("Save revision") }
            TextButton(onClick = { a = first; b = second }, enabled = !busy) { Text("Discard edit") }
        }
    }
}

@Composable private fun AngleControl(label: String, radians: Double, basis: Double, enabled: Boolean, change: (Double) -> Unit) {
    Text(label + String.format(Locale.ROOT, " · %.1f°", Math.toDegrees(radians)), style = MaterialTheme.typography.labelLarge)
    Slider(value = (radians - basis).toFloat(), onValueChange = { change((basis + it).coerceIn(-100 * PI, 100 * PI)) },
        modifier = Modifier.semantics { contentDescription = label + " angle" }, enabled = enabled,
        valueRange = -PI.toFloat()..PI.toFloat())
}
