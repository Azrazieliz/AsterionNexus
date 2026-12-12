package com.asterion.nexus

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Render one authenticated source observation on explicit request. This
 * screen has no model inference, file creation or publication affordance. */
@Composable
internal fun CreatorMeshPreview(task: NexusCreatorTask, fit: NexusCreatorFit, enabled: Boolean, busy: (Boolean) -> Unit) {
    val source = fit.mesh ?: return
    val app = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var showing by remember { mutableStateOf(false) }
    var mesh by remember { mutableStateOf<NexusCreatorMesh?>(null) }
    var failed by remember { mutableStateOf(false) }
    fun close() { mesh = null; failed = false; showing = false }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) close() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); close() }
    }
    LaunchedEffect(showing) {
        if (!showing) return@LaunchedEffect
        busy(true)
        try {
            val result = withContext(Dispatchers.IO) { NexusCreatorJobs.observedMesh(app, task, fit) }
            if (showing && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) mesh = result
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (showing) failed = true }
        catch (_: LinkageError) { if (showing) failed = true }
        finally { busy(false) }
    }
    HorizontalDivider()
    Text("Source geometry", style = MaterialTheme.typography.titleMedium)
    if (!showing) {
        OutlinedButton(enabled = enabled, onClick = { showing = true }) { Text("Inspect the last measured mesh patch") }
        return
    }
    val observed = mesh
    when {
        failed -> Text("Couldn’t verify this observation. No other mesh was opened.", color = MaterialTheme.colorScheme.error)
        observed == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        else -> {
            Text("Sample " + (source.ordinal + 1) + " · " + observed.points.size + " vertices · " +
                observed.triangles.size + " distinct faces", style = MaterialTheme.typography.labelLarge)
            Text("Normalized OBJ input, not a generated model or the whole file.", style = MaterialTheme.typography.bodyMedium)
            MeshOrbit(observed)
            CreatorPin("Original SHA-256", observed.original)
        }
    }
    TextButton(onClick = ::close) { Text("Close source view") }
}

@Composable
private fun MeshOrbit(mesh: NexusCreatorMesh) {
    val colors = MaterialTheme.colorScheme
    val label = MaterialTheme.typography.labelLarge
    var yaw by remember { mutableFloatStateOf(28f) }
    var tilt by remember { mutableFloatStateOf(-24f) }
    var face by remember { mutableIntStateOf(0) }
    val selected = mesh.triangles[face]
    val projected = remember(mesh, yaw, tilt) { mesh.project(yaw.toDouble(), tilt.toDouble()) }
    val view = "Orbit " + yaw.roundToInt() + "° · Tilt " + tilt.roundToInt() + "°"
    val corners = "Vertex order " + selected.joinToString(" → ") { (it + 1).toString() }
    Canvas(Modifier.fillMaxWidth().height(222.dp).background(colors.surfaceVariant, MaterialTheme.shapes.medium)
        .semantics { contentDescription = "Measured wireframe. $view. $corners" }) {
        fun vertex(i: Int) = center + Offset(projected[i].x.toFloat(), -projected[i].y.toFloat()) * (size.minDimension * .44f)
        fun edges(face: List<Int>, selected: Boolean) {
            for (i in 0..2) drawLine(if (selected) colors.primary else colors.onSurfaceVariant.copy(alpha = .55f),
                vertex(face[i]), vertex(face[(i+1) % 3]), (if (selected) 2.dp else 1.dp).toPx())
        }
        mesh.triangles.forEach { edges(it, false) }
        val points = selected.map(::vertex)
        drawPath(Path().apply {
            moveTo(points[0].x, points[0].y)
            lineTo(points[1].x, points[1].y)
            lineTo(points[2].x, points[2].y)
            close()
        }, colors.primary.copy(alpha = .2f))
        edges(selected, true)
        points.forEachIndexed { index, point ->
            drawCircle(if (index == 0) colors.tertiary else colors.primary, (if (index == 0) 5.dp else 3.dp).toPx(), point)
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(view, Modifier.weight(1f), style = label)
        TextButton(onClick = { yaw = 28f; tilt = -24f }) { Text("Reset view") }
    }
    Slider(yaw, { yaw = it }, Modifier.semantics { contentDescription = "Orbit" }, valueRange = -180f..180f)
    Slider(tilt, { tilt = it }, Modifier.semantics { contentDescription = "Tilt" }, valueRange = -90f..90f)
    Text("Face " + (face + 1) + " · " + corners, style = label)
    if (mesh.triangles.size > 1)
        Slider(face.toFloat(), { face = it.roundToInt() }, Modifier.semantics { contentDescription = "Selected face" },
            valueRange = 0f..mesh.triangles.lastIndex.toFloat(), steps = mesh.triangles.size - 2)
}
