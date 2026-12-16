package com.asterion.nexus

import android.graphics.Bitmap
import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Unapproved authoring survives rotation, while every inspection and
 * foreground execution confirmation is discarded. Approved lessons have a
 * separately signed, exact-source durable record. */
internal class NexusGuidedSpatialDraft : ViewModel() {
    val documents = mutableStateOf<Map<String, Uri>>(emptyMap())
    val choosing = mutableStateOf<String?>(null)
    val brief = mutableStateOf("")
    val movement = mutableStateOf("")
    val scene = mutableStateOf("")
    val appearance = mutableStateOf("")
    val depth = mutableStateOf("")
    val rig = mutableStateOf("")
    val partLabels = mutableStateOf(listOf("", "", "", ""))
    val jointLabels = mutableStateOf(listOf("joint 1", "joint 2", "joint 3", "joint 4"))
    val first = mutableStateOf(List<Offset?>(NexusSpatialIntake.NODES) { null })
    val last = mutableStateOf(List<Offset?>(NexusSpatialIntake.NODES) { null })
    val editable = mutableStateOf<Set<Int>>(emptySet())
    val protectAll = mutableStateOf(false)
    val media = mutableStateOf<NexusGuidedSpatialForeground.Companion.Media?>(null)
    val model = mutableStateOf<NexusGuidedGeometryOriginal.Window?>(null)
    val interrupted = mutableStateOf(false)
}

@Composable
internal fun NexusGuidedSpatialLessonUi(profile: String, protect: (Uri) -> Unit, onAcquired: () -> Unit) {
    require(profile in setOf("E03", "E04"))
    val host = LocalContext.current
    val app = host.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val draft = remember(host, profile) {
        if (host is NexusExecutableLearningActivity)
            ViewModelProvider(host)["guided-spatial:$profile", NexusGuidedSpatialDraft::class.java]
        else NexusGuidedSpatialDraft()
    }
    val roles = remember(profile) { NexusGuidedSpatialForeground.roles(profile) }
    var docs by draft.documents
    var choosing by draft.choosing
    var brief by draft.brief
    var movement by draft.movement
    var scene by draft.scene
    var appearance by draft.appearance
    var depth by draft.depth
    var rig by draft.rig
    var labels by draft.partLabels
    var joints by draft.jointLabels
    var first by draft.first
    var last by draft.last
    var editable by draft.editable
    var protectAll by draft.protectAll
    var media by draft.media
    var model by draft.model
    var marking by remember { mutableIntStateOf(0) }
    var moreParts by remember { mutableStateOf(false) }
    var renameJoints by remember { mutableStateOf(false) }
    var rights by remember { mutableStateOf(false) }
    var review by remember { mutableStateOf<NexusGuidedSpatialForeground.Companion.Review?>(null) }
    var approved by remember { mutableStateOf<NexusGuidedSpatialForeground?>(null) }
    var saved by remember { mutableStateOf<List<NexusGuidedSpatialForeground>>(emptyList()) }
    var savedProblem by remember { mutableStateOf("") }
    var active by remember { mutableStateOf<CancellationSignal?>(null) }
    var asking by remember { mutableStateOf(false) }
    var complete by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf(if (draft.interrupted.value)
        "Learning was interrupted. Reopen the same approved lesson to resume its saved checkpoint." else "") }
    val available by produceState<Boolean?>(null, profile) {
        value = withContext(Dispatchers.IO) { NexusFirstUse.canLearn(profile) }
    }

    fun stop() {
        if (active != null && (review != null || approved != null)) draft.interrupted.value = true
        asking = false
        rights = false
        active?.cancel()
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) stop() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); stop() }
    }
    LaunchedEffect(profile) {
        try {
            val found = withContext(Dispatchers.IO) { NexusGuidedSpatialForeground.saved(app, profile, CancellationSignal()) }
            saved = found.lessons
            savedProblem = if (found.unreadable > 0) "${found.unreadable} saved lesson approval(s) could not be verified. Existing learned state was preserved; restore the original approval before resuming that lesson." else ""
        } catch (failure: CancellationException) { throw failure }
        catch (failure: android.os.OperationCanceledException) { throw failure }
        catch (_: Exception) {
            savedProblem = "Couldn’t read saved lesson approvals. Existing learned state was preserved; try reopening Learning after local storage access is restored."
        }
        docs.values.forEach(protect)
    }

    fun changed() {
        review = null; approved = null; rights = false; complete = false; asking = false; status = ""
    }

    val picker = rememberLauncherForActivityResult(NexusGenesisDocument()) { uri ->
        val role = choosing
        choosing = null
        if (role != null && uri != null && active == null && review == null && approved == null) {
            if (!NexusCreatorWriting.local(app, uri) || docs.any { it.key != role && it.value == uri })
                status = "Choose a distinct original in authorized local storage."
            else {
                protect(uri)
                docs = docs + (role to uri)
                if (role == "clip") {
                    media = null; first = List(4) { null }; last = List(4) { null }
                    editable = emptySet(); protectAll = false
                }
                if (role == "model") model = null
                changed()
            }
        }
    }

    fun <T> work(message: String, action: (CancellationSignal) -> T, done: (T) -> Unit) {
        if (active != null || choosing != null || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val signal = CancellationSignal()
        active = signal; status = message
        scope.launch {
            try {
                val value = withContext(Dispatchers.IO) { action(signal) }
                signal.throwIfCanceled()
                done(value)
            } catch (e: CancellationException) { throw e }
            catch (_: LinkageError) { status = "This lesson needs the compatible native phone runtime." }
            catch (e: Exception) {
                status = when {
                    signal.isCanceled -> "Stopped. An approved lesson can resume from its last retained checkpoint."
                    e is NexusCreatorSpans.StorageUnavailable -> checkNotNull(e.message)
                    else -> e.message?.takeIf { it.isNotBlank() } ?: "Couldn’t read this exact lesson. Check the original files and their annotations."
                }
            } finally {
                if (active === signal) active = null
            }
        }
    }

    fun inspect() {
        val originals = roles.map { docs[it.role] ?: return }
        val observedSource = if (profile == "E04") media?.sha ?: return
            else model?.provenance?.getString("sourceSha256") ?: return
        val annotations = try {
            if (profile == "E04") {
                val observed = media ?: return
                val parts = labels.mapIndexedNotNull { i, name ->
                    if (name.isBlank()) null else {
                        val a = first[i] ?: error("Mark $name in the first frame.")
                        val b = last[i] ?: error("Mark $name in the last frame.")
                        NexusGuidedSpatialTeaching.Part(name.trim(), a.x, a.y, b.x, b.y)
                    }
                }
                NexusGuidedSpatialTeaching.animation(observed.sha, observed.clock, brief, movement, scene, appearance,
                    parts, editable, protectAll)
            } else NexusGuidedSpatialTeaching.geometry(brief, movement, appearance, depth, rig, joints)
        } catch (e: Exception) { status = e.message ?: "Complete the original's teaching notes before review."; return }
        work("Checking the selected originals and your teaching notes…", { signal ->
            NexusGuidedSpatialForeground.inspect(app, profile, originals, annotations, observedSource, signal)
        }) {
            review = it
            status = "Exact originals and notes checked. No learning has started."
        }
    }

    fun learn() {
        if (!asking || !rights || active != null || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val inspected = review
        val resumed = approved
        if (inspected == null && resumed == null) return
        asking = false
        rights = false
        work(if (resumed == null) "Saving your exact lesson approval…" else "Reopening the same approved originals…", { signal ->
            val source = resumed ?: NexusGuidedSpatialForeground.approve(app, checkNotNull(inspected), signal)
            source.recheck(app, signal)
            val result = NexusCreatorTraining.runFull(app, source, signal) { label ->
                scope.launch { if (active === signal && !signal.isCanceled) status = label }
            }
            require(result.getString("job") == source.job && result.getString("profile") == profile &&
                result.getString("approvalBinding") == source.binding && result.get("accepted") == false &&
                result.get("qualityVerified") == false && result.get("packageCreated") == false)
            val step = result.getInt("step")
            require(step in 0..16 && step % 4 == 0 && result.getBoolean("complete") == (step == 16))
            Triple(source, step, NexusGuidedSpatialForeground.saved(app, profile, signal))
        }) { (source, step, lessons) ->
            approved = source; saved = lessons.lessons; complete = step == 16
            savedProblem = if (lessons.unreadable > 0) "${lessons.unreadable} other saved lesson approval(s) could not be verified. Their existing learned state was preserved." else ""
            draft.interrupted.value = false
            status = if (complete) "Learning checkpoint saved. Open the saved state below to prepare a request and produce an output. Independent qualification is still separate."
                else "Paused at $step of 16 updates. Reopen this approved lesson to continue the same state."
            if (complete) onAcquired()
        }
    }

    val idle = active == null && choosing == null && !asking
    val editableForm = idle && review == null && approved == null
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(if (profile == "E04") "Animation lesson" else "3D lesson", style = MaterialTheme.typography.titleMedium)
        Text(if (profile == "E04")
            "Choose an original digital animation, describe its movement and mark what you can actually see. Nexus creates the notes and local approval in the app."
        else "Choose a rigged GLB original and describe what to learn. Nexus reads the model's real surface, UVs and joints and shows the digital view before you approve learning.")
        if (available == false) Text("Learning needs the compatible phone runtime. Your saved work is preserved.", color = MaterialTheme.colorScheme.error)
        if (profile == "E04") Text("This learning route currently supports an eight-frame, 16 × 16 full-frame RGBA PNG animation. It keeps the original pixels and timing; it cannot learn an arbitrary video by renaming it.",
            style = MaterialTheme.typography.bodySmall)
        else Text("The current route learns one eight-vertex rest-pose window with an actual four-joint skin. Its 16 × 16 reference, fitting-depth and texture views are derived from that exact digital model; they are not physical measurements or independent evidence. Missing skin, weights, normals or UVs are not guessed.",
            style = MaterialTheme.typography.bodySmall)
        if (review == null && approved == null) {
            roles.forEach { role ->
                val label = when (role.role) {
                    "clip" -> "Choose animation original"
                    "model" -> "Choose rigged GLB original"
                    "mesh" -> "Choose measured surface and rig"
                    "reference" -> "Choose matching reference"
                    "depth" -> "Choose fitting-depth original"
                    "texture" -> "Choose original texture"
                    else -> role.label
                }
                OutlinedButton(enabled = editableForm, onClick = {
                    choosing = role.role
                    try {
                        picker.launch(if (role.role == "model") arrayOf("model/gltf-binary", "application/octet-stream")
                            else if (role.role in setOf("clip", "reference", "texture")) arrayOf("image/png", "image/apng")
                            else arrayOf("application/json", "application/octet-stream", "text/plain"))
                    } catch (_: Exception) { choosing = null; status = "The system file picker is unavailable." }
                }, modifier = Modifier.fillMaxWidth()) { Text(label + if (docs[role.role] == null) "" else " · selected") }
            }
            if (profile == "E04" && docs["clip"] != null) OutlinedButton(enabled = editableForm,
                onClick = {
                    val uri = docs["clip"] ?: return@OutlinedButton
                    work("Reading the original frames…", { signal -> NexusGuidedSpatialForeground.frames(app, uri, signal) }) {
                        if (media?.sha != it.sha) {
                            first = List(4) { null }; last = List(4) { null }
                            editable = emptySet(); protectAll = false
                        }
                        media = it; status = "Original timing and pixels checked. Add your teaching notes and marks."
                    }
                }) { Text(if (media == null) "Open original frames for marking" else "Recheck original frames") }
            if (profile == "E03" && docs["model"] != null) OutlinedButton(enabled = editableForm,
                onClick = {
                    val uri = docs["model"] ?: return@OutlinedButton
                    work("Reading the original model and its digital learning view…", { signal -> NexusGuidedSpatialForeground.model(app, uri, signal) }) {
                        model = it; joints = it.jointNames
                        if (depth.isBlank()) depth = "Use the supplied digital front view"
                        if (rig.isBlank()) rig = "Preserve the supplied joint hierarchy"
                        status = "Actual model window and joints checked. Review the digital view and add your teaching notes."
                    }
                }) { Text(if (model == null) "Open model and learning view" else "Recheck original model") }
            if (profile == "E03" && model != null) {
                SpatialMarkFrame("Digital model view · selected source window", checkNotNull(model).preview, null, emptySet(),
                    Modifier.fillMaxWidth().heightIn(max = 260.dp), false) { }
                Text("The complete original stays unchanged. This bounded lesson uses ${checkNotNull(model).provenance.getJSONArray("sourceVertices").length()} actual source vertices and the source's four rest joints.",
                    style = MaterialTheme.typography.bodySmall)
            }
            SpatialNote("What should this lesson teach?", brief, { brief = it; changed() }, 46, editableForm)
            SpatialNote(if (profile == "E04") "Describe the movement" else "Describe the surface construction",
                movement, { movement = it; changed() }, 95, editableForm)
            if (profile == "E04") SpatialNote("Describe the scene and arrangement", scene,
                { scene = it; changed() }, 95, editableForm)
            SpatialNote("What appearance should stay consistent?", appearance,
                { appearance = it; changed() }, 95, editableForm)
            if (profile == "E03") {
                SpatialNote("Direction for the digital depth view", depth, { depth = it; changed() }, 95, editableForm)
                SpatialNote("How do the supplied joints relate?", rig, { rig = it; changed() }, 95, editableForm)
                Text("Joint 1–4 are stable labels in the supplied root-first order, not guessed anatomical names.", style = MaterialTheme.typography.bodySmall)
                TextButton(enabled = editableForm, onClick = { renameJoints = !renameJoints }) { Text(if (renameJoints) "Hide joint labels" else "Rename joint labels") }
                if (renameJoints) joints.forEachIndexed { index, value ->
                    SpatialNote("Joint ${index + 1}", value, { text -> joints = joints.toMutableList().apply { set(index, text) }; changed() }, 16, editableForm)
                }
            }
            if (profile == "E04" && media != null) {
                Text("Name a visible part and mark its position in both frames. These are 2D observations; Nexus will not invent unseen depth or contact.")
                val count = if (moreParts) 4 else 1
                for (i in 0 until count) {
                    SpatialNote("Visible part ${i + 1}", labels[i], { text ->
                        labels = labels.toMutableList().apply { set(i, text) }; changed()
                    }, 16, editableForm)
                    TextButton(enabled = editableForm && labels[i].isNotBlank(), onClick = { marking = i }) {
                        Text(if (marking == i) "Marking ${labels[i].ifBlank { "part ${i + 1}" }}" else "Mark ${labels[i].ifBlank { "part ${i + 1}" }}")
                    }
                }
                TextButton(enabled = editableForm, onClick = { moreParts = !moreParts }) { Text(if (moreParts) "Show first part" else "Add more visible parts") }
                val current = checkNotNull(media)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SpatialMarkFrame("First frame", current.firstFrame, first[marking], emptySet(),
                        Modifier.weight(1f), editableForm && labels[marking].isNotBlank()) { point ->
                        first = first.toMutableList().apply { set(marking, point) }; changed()
                    }
                    SpatialMarkFrame("Last frame", current.lastFrame, last[marking], emptySet(),
                        Modifier.weight(1f), editableForm && labels[marking].isNotBlank()) { point ->
                        last = last.toMutableList().apply { set(marking, point) }; changed()
                    }
                }
                Text("Tap first-frame cells that may change. Unmarked cells remain unknown unless you explicitly protect the complete frame.")
                Row {
                    Checkbox(protectAll, enabled = editableForm, onCheckedChange = {
                        protectAll = it; if (it) editable = emptySet(); changed()
                    })
                    Text("Protect the complete first frame", Modifier.padding(top = 12.dp))
                }
                SpatialMarkFrame("Editable area · ${editable.size} marked cells", current.firstFrame, null, editable,
                    Modifier.fillMaxWidth().heightIn(max = 260.dp), editableForm && !protectAll) { point ->
                    val cell = (point.y * 16).toInt().coerceIn(0, 15) * 16 + (point.x * 16).toInt().coerceIn(0, 15)
                    editable = if (cell in editable) editable - cell else editable + cell; changed()
                }
                TextButton(enabled = editableForm && editable.isNotEmpty(), onClick = { editable = emptySet(); changed() }) { Text("Clear editable marks") }
            }
            Button(enabled = editableForm && available == true && roles.all { docs[it.role] != null } &&
                (if (profile == "E03") model != null else media != null), onClick = ::inspect) { Text("Review this lesson") }
        } else {
            Text(approved?.title ?: review?.body?.getJSONObject("annotations")?.getString("instruction").orEmpty(),
                style = MaterialTheme.typography.titleSmall)
            Text("These exact originals and your authored notes form one private construction lesson. Nexus will retain learned state and optimizer progress on this phone. It will not publish an edition, qualify the result or turn learning examples into test evidence.")
            Text("Up to 16 updates in checkpoints of four · private learning storage allowance: " +
                NexusCreatorSpans.label(approved?.maximumStorageBytes ?: NexusCreatorSpans.LEGACY_BYTES),
                style = MaterialTheme.typography.bodySmall)
            if (!complete) Button(enabled = idle && available == true, onClick = { rights = false; asking = true }) {
                Text(if (approved == null) "Approve and learn" else "Resume this lesson")
            }
            TextButton(enabled = idle, onClick = { changed() }) { Text("Create or change a lesson") }
        }
        if (active != null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            OutlinedButton(onClick = ::stop) { Text("Stop") }
        }
        if (status.isNotBlank()) Text(status)
        if (savedProblem.isNotBlank()) Text(savedProblem, color = MaterialTheme.colorScheme.error)
        if (saved.isNotEmpty() && active == null) {
            HorizontalDivider()
            Text("Saved approved lessons", style = MaterialTheme.typography.titleSmall)
            Text("Reopen uses the same original locations and bytes. It never substitutes another file or silently downloads it.", style = MaterialTheme.typography.bodySmall)
            saved.forEachIndexed { index, lesson ->
                OutlinedButton(enabled = idle && available == true, onClick = {
                    review = null; approved = lesson; rights = false; complete = false; asking = true
                }, modifier = Modifier.fillMaxWidth()) { Text("Reopen lesson ${index + 1} · ${lesson.title}") }
            }
        }
    }
    if (asking) AlertDialog(onDismissRequest = { asking = false; rights = false }, title = { Text("Approve this learning step?") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Use these exact local originals and your notes for up to 16 learning updates on this phone. Existing usable state is preserved. Learning progress is not independent qualification or a guaranteed quality result.")
            Row {
                Checkbox(rights, onCheckedChange = { rights = it })
                Text("I have the rights to use these originals for this private learning and approve these notes.", Modifier.padding(top = 8.dp))
            }
        } }, confirmButton = { TextButton(enabled = rights, onClick = ::learn) { Text("Learn on this phone") } },
        dismissButton = { TextButton(onClick = { asking = false; rights = false }) { Text("Cancel") } })
}

@Composable
private fun SpatialNote(label: String, value: String, change: (String) -> Unit, maximum: Int, enabled: Boolean) {
    val used = NexusCorpusProtocol.utf8(value.trim()).size
    OutlinedTextField(value, change, label = { Text(label) }, modifier = Modifier.fillMaxWidth(), enabled = enabled,
        isError = used > maximum, supportingText = {
            Text(if (used > maximum) "Shorten this note for the current learning route." else "Keep this note short and specific.")
        })
}

@Composable
private fun SpatialMarkFrame(label: String, pixels: IntArray, point: Offset?, editable: Set<Int>, modifier: Modifier,
                             enabled: Boolean, mark: (Offset) -> Unit) {
    val image = remember(pixels) { Bitmap.createBitmap(pixels, 16, 16, Bitmap.Config.ARGB_8888).asImageBitmap() }
    val ink = MaterialTheme.colorScheme.primary
    val highlight = MaterialTheme.colorScheme.tertiary.copy(alpha = .55f)
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        Canvas(Modifier.fillMaxWidth().aspectRatio(1f).pointerInput(enabled, pixels) {
            if (enabled) detectTapGestures { tap ->
                mark(Offset((tap.x / size.width).coerceIn(0f, .99999f), (tap.y / size.height).coerceIn(0f, .99999f)))
            }
        }) {
            drawImage(image, dstOffset = IntOffset.Zero, dstSize = IntSize(size.width.toInt(), size.height.toInt()))
            val cell = Size(size.width / 16, size.height / 16)
            for (index in editable) drawRect(highlight, Offset((index % 16) * cell.width, (index / 16) * cell.height), cell)
            if (point != null) {
                val at = Offset(point.x * size.width, point.y * size.height)
                drawCircle(ink, 7.dp.toPx(), at, style = Stroke(2.dp.toPx()))
            }
        }
    }
}
