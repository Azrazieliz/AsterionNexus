package com.asterion.nexus

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.CancellationSignal
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.atomic.AtomicReference

/** Owner-only text. Never put source pins, account metadata or public trust
 * documents in a result Intent or use an opaque approval ID as a file name. */
internal object ControlApprovalDetails {
    fun label(value: String) = value.filterNot {
        it.isISOControl() || it.category == CharCategory.FORMAT ||
            it.category == CharCategory.LINE_SEPARATOR || it.category == CharCategory.PARAGRAPH_SEPARATOR
    }.take(96).trim().ifEmpty { "Original" }

    fun summary(record: ControlApproval): String {
        val write = record.write
        if (write != null) {
            val right = if (record.consumed) "Creation used · Receipt only" else "Create one file"
            return right + " · Control / " + write.projectId +
                "\nSigning trust " + NexusCorpusProtocol.digest(write.trustJson).take(12) +
                (write.requestPin?.let { " · exact request " + it.take(12) + " · " + write.maxBytes + " bytes" } ?: "")
        }
        return record.items.joinToString("\n") { item ->
            val name = try { label(NexusControlLibraryProvider.matched(item).label) }
            catch (_: Exception) { if (item.type == "K01") "Character" else "Original" }
            name + " · " + (if (item.type == "K01") "revision " + item.revision.take(12)
                else "revision " + item.revision.take(12) + " · SHA-256 " + item.sha256.take(12))
        }
    }
}

/** Public only for an authenticated startActivityForResult from the signed
 * Control app. A signed brief may propose a plan, never approve or name a path. */
class NexusControlLibraryConsentActivity : ComponentActivity() {
    private val grants get() = NexusControlGrants(noBackupFilesDir)
    private lateinit var principal: ControlPrincipal
    private var callerUid = -1
    private var exactWrite:NexusControlArtifactStore.Request?=null
    private var exactWriteProject:String?=null
    private val expiry get() = System.currentTimeMillis() + 15 * 60_000L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(Activity.RESULT_CANCELED)
        val mode = intent?.action
        if (mode !in setOf(NexusControlLibraryProvider.APPROVE_READ, NexusControlLibraryProvider.APPROVE_ORIGINAL, "asterion.control.library.v1.request_native_revision", NexusControlLibraryProvider.APPROVE_WRITE,
                NexusControlCreativeBrief.SUBMIT, NexusControlCreativeBrief.RESULT, NexusControlAssets.ACTION) ||
            callingPackage != NexusControlCaller.PACKAGE) {
            finish()
            return
        }
        try {
            callerUid = packageManager.getPackageUid(NexusControlCaller.PACKAGE, 0)
            principal = NexusControlCaller.check(applicationContext, callerUid)
        } catch (_: Exception) {
            finish()
            return
        }
        if(mode==NexusControlLibraryProvider.APPROVE_WRITE&&
            (intent.hasExtra("write_request_json")||intent.hasExtra("write_project"))){
            try{
                val raw=checkNotNull(intent.getStringExtra("write_request_json"))
                require(raw.toByteArray(Charsets.UTF_8).size in 1..8192)
                val project=checkNotNull(intent.getStringExtra("write_project"))
                require(project.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")))
                exactWrite=NexusControlArtifactStore.Request.parse(org.json.JSONObject(raw));exactWriteProject=project
            }catch(_:Exception){finish();return}
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.decorView.filterTouchesWhenObscured = true
        setContent { NexusSkin {
            when (mode) {
                NexusControlLibraryProvider.APPROVE_READ -> ReadConsent()
                NexusControlLibraryProvider.APPROVE_ORIGINAL -> OriginalConsent()
                "asterion.control.library.v1.request_native_revision" -> ControlPortableRevisionConsent(applicationContext,{finish()}){pin->
                    deliver{expiry->grants.issueRead(principal,listOf(ControlItem(pin.itemId,pin.revision,pin.sha256,pin.bytes,pin.type,pin.json().toString())),expiry)}
                }
                NexusControlLibraryProvider.APPROVE_WRITE -> WriteConsent()
                NexusControlAssets.ACTION -> AssetConsent()
                NexusControlCreativeBrief.SUBMIT -> AnimationConsent(false)
                NexusControlCreativeBrief.RESULT -> AnimationConsent(true)
                else -> Unit
            }
        } }
    }

    private fun scopeReady() {
        check(!isFinishing && !isDestroyed && callingPackage == NexusControlCaller.PACKAGE)
        check(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        check(NexusControlCaller.check(applicationContext, callerUid) == principal)
    }

    private fun reply(token: String, expiresAt: Long) {
        setResult(Activity.RESULT_OK, Intent().putExtra(NexusControlLibraryProvider.SCOPE, token)
            .putExtra("contract", NexusControlLibraryProvider.CONTRACT)
            .putExtra("authority", packageName + ".control-library")
            .putExtra("expires_at_ms", expiresAt))
        finish()
    }

    private suspend fun deliver(create: (Long) -> String) {
        scopeReady()
        val expiresAt = expiry
        val pending = AtomicReference<String?>(null)
        try {
            val token = withContext(Dispatchers.IO) {
                ensureActive()
                create(expiresAt).also(pending::set)
            }
            scopeReady()
            reply(token, expiresAt)
            pending.set(null)
        } finally {
            pending.getAndSet(null)?.let { abandoned ->
                withContext(Dispatchers.IO + NonCancellable) { grants.revoke(abandoned) }
            }
        }
    }

    @Composable private fun AssetConsent() {
        val scope = rememberCoroutineScope()
        val service = NexusControlAssets
        val signal = remember { CancellationSignal() }
        var active by remember { mutableStateOf<NexusControlAssets.Offer?>(null) }
        var refresh by remember { mutableIntStateOf(0) }
        var selected by remember { mutableStateOf<NexusControlAssets.Selected?>(null) }
        val workspace = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            // Nothing returned by a production surface is authority to choose a result.
            refresh++; selected = null
        }
        var local by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(true) }
        var error by remember { mutableStateOf("") }
        var confirm by remember { mutableStateOf(false) }
        DisposableEffect(Unit) { onDispose { signal.cancel() } }
        LaunchedEffect(Unit) {
            try {
                val wire = requireNotNull(intent.getStringExtra("brief_json"))
                active = withContext(Dispatchers.IO) { service.inspect(applicationContext, principal, wire) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "Project, signature, format or prior delivery unavailable. No access granted." }
            finally { busy = false }
        }
        ControlLibraryPane("Share a retained result", "Control · this file and its signed receipt only · 15 minutes") {
            if (busy) Text("Checking the project and actual output…")
            if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            active?.let { offer ->
                val q = offer.request
                val body = q.body
                Text(q.project+" · "+body.getString("name")+" · "+q.profile+" · revision "+body.getInt("revision"),
                    style = MaterialTheme.typography.titleMedium)
                Text(body.getString("engine")+" "+body.getString("engineVersion")+" · "+body.getString("target"))
                Text("Scope: "+body.getString("scope")+"\nUse: "+body.getString("usage"))
                Text("Direction: "+body.getString("direction")+"\nAcceptance: "+body.getString("acceptance"))
                Text("Source declaration: "+body.getString("provenance")+"\nLicense: "+body.getString("license"))
                Text("Signing key "+q.key+"\nTechnical requirements:\n"+body.getJSONObject("constraints").toString(2))
                q.feedback?.let { feedback ->
                    Text("Replace only this slot · "+body.getString("slot")+"\nParent "+feedback.getString("asset")+
                        "\nIntegration "+feedback.getString("integration"))
                    Text(feedback.getString("diagnostics")+"\nObserved: "+feedback.getString("observed")+
                        "\nViolated: "+feedback.getString("violated")+"\nRequested change: "+feedback.getString("correction"))
                    feedback.optJSONObject("soundEdit")?.let{edit->
                        Text("Only score section ${edit.getInt("section")} may change; the original clock and remaining samples must match.")
                    }
                    feedback.optJSONObject("writingEdit")?.let{edit->
                        Text("Only section ${edit.getInt("section")} may change; the other passages must match.")
                    }
                    feedback.optJSONObject("voiceEdit")?.let{edit->
                        Text("Only phrase ${edit.getInt("phrase")} may change. Nexus checks the actual retained samples and keeps original pauses and unselected phrases private until separately approved.")
                    }
                }
                val motion = NexusControlRigClip.requested(body)
                if (motion) {
                    Text("This is a single shot’s rig motion, not a movie. Prepare the exact shot’s GLB in Director, then choose its completed sequence here. The full texture, material, weights and pivots travel with the mesh.")
                    if(body.getJSONObject("constraints").opt("morph")==true)
                        Text("One editable shape, its rest-position and normal changes, and its full timing curve will also be shared.")
                    if(body.getJSONObject("constraints").has("cueDelivery"))
                        Text("The curve follows one earlier sound delivery. This shares the sound’s identity, timing proof and resulting weights, not the recording.")
                }
                if (q.profile == "E03" && body.getJSONObject("constraints").opt("skin") == true)
                    Text("This delivers the generated texture, material, pivot hierarchy, inverse binds and all skin weights. Check the license and preserve the joint order on import. No motion or engine compatibility is implied.")
                else if (q.profile == "E03") Text("The mesh shares the full left reference image as a texture, including any visible background. Camera calibration and private receipt fields are removed. Check image rights before continuing.")
                Text("Check the local project and your rights to deliver the content. Only results saved under that project are eligible. This request is read-only. Creating a result in Nexus is a separate choice.")
                for ((id, label) in offer.local) OutlinedButton(enabled = !busy, onClick = {
                    local = id; selected = null; error = ""
                }) { Text((if (local == id) "Selected · " else "") + label + " · " + id.take(10)) }
                fun select(item: NexusIntegratedResults.Saved) {
                    busy = true; error = ""; selected = null
                    val chosen = local
                    scope.launch {
                        try {
                            selected = withContext(Dispatchers.IO) {
                                service.select(applicationContext, offer, chosen, item, signal)
                            }
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { error = if (motion)
                            "Choose the matching completed sequence after preparing its joint clip. Check the project, shot, rig and frame rate."
                            else if(q.feedback?.has("voiceEdit")==true)
                                "Choose the retained edit that changes only the signed phrase. The earlier delivery and untouched samples must still verify."
                            else if(q.feedback?.has("soundEdit")==true||q.feedback?.has("writingEdit")==true)
                                "Choose the retained correction for the signed section. The earlier delivery and all unselected passages must still verify."
                            else "This item does not match the project, requested format, dimensions or exact revision." }
                        finally { busy = false }
                    }
                }
                if (local.isNotBlank()) {
                    if (offer.fixed == null) {
                        Text("Open the selected workspace with a private copy of this request. Choose any inputs yourself. Control gets no access unless you return and approve a result.")
                        OutlinedButton(enabled = !busy, onClick = {
                            val chosen = local
                            busy = true; selected = null; error = ""
                            scope.launch {
                                try {
                                    scopeReady()
                                    val wire = requireNotNull(intent.getStringExtra("brief_json"))
                                    val target = withContext(Dispatchers.IO) {
                                        NexusControlAssetWork.prepare(applicationContext, principal, wire, offer, chosen)
                                    }
                                    signal.throwIfCanceled()
                                    scopeReady()
                                    workspace.launch(target)
                                } catch (e: CancellationException) { throw e }
                                catch (_: Exception) { error = "A matching project and general edition are required. No access granted." }
                                finally { busy = false }
                            }
                        }) { Text("Work on this request privately") }
                        key(local, refresh) {
                            CreativeResultPicker(listOf(q.profile), NexusCreativeMedia.picker(q.profile), !busy, local) { select(it) }
                        }
                    }
                    else OutlinedButton(enabled = !busy, onClick = { select(offer.fixed) }) {
                        Text("Reopen approved revision · "+offer.fixed.sha.take(12))
                    }
                }
                selected?.let { picked ->
                    val output = picked.output
                    Text(ControlApprovalDetails.label(picked.saved.name) + "\n" + output.mime + " · " +
                        output.file.length() + " bytes\n" + output.sha)
                    if (motion) Text("This preview shows the original sequence. Only local rig motion travels with the model, not placement, contact adjustments, sound, lighting or camera.")
                    NexusResultPreview(picked.saved,compact = true)
                    val surfaceAllowed = if (q.profile == "E03" || motion) TextureDisclosure(output, !busy) else true
                    Text("Control receives these generation and dependency facts, in addition to the signed brief and the file. No source recordings, executable bytes, project paths or credentials.")
                    val facts = remember(picked) { output.detail.toString(2) }
                    var page by remember(picked) { mutableIntStateOf(0) }
                    Text(facts.substring(page, minOf(page + 2048, facts.length)), style = MaterialTheme.typography.bodySmall)
                    if (facts.length > 2048) Row {
                        TextButton(enabled = page > 0, onClick = { page -= 2048 }) { Text("Previous") }
                        TextButton(enabled = page + 2048 < facts.length, onClick = { page += 2048 }) { Text("More facts") }
                    }
                    Button(enabled = !busy && surfaceAllowed, onClick = { confirm = true }) { Text("Review delivery") }
                    if (confirm && surfaceAllowed) AlertDialog(
                        onDismissRequest = { confirm = false },
                        title = { Text("Allow this delivery?") },
                        text = { Text(q.project+" · "+body.getString("name")+"\n"+output.sha+
                            "\nRead-only for 15 minutes. This is not quality approval or training permission.") },
                        confirmButton = { TextButton(onClick = {
                            busy = true; confirm = false
                            scope.launch {
                                try {
                                    deliver { expires ->
                                        val items = service.share(applicationContext, offer, picked, signal)
                                        signal.throwIfCanceled()
                                        grants.issueRead(principal, items, expires)
                                    }
                                } catch (e: CancellationException) { throw e }
                                catch (_: Exception) { error = "No access returned. Retry with the same signed request." }
                                finally { busy = false }
                            }
                        }) { Text("Allow read access") } },
                        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Back") } }
                    )
                }
            }
            TextButton(onClick = { signal.cancel(); finish() }) { Text("Cancel") }
        }
    }

    @Composable private fun AnimationConsent(sharing: Boolean) {
        val scope = rememberCoroutineScope()
        val exchange = NexusControlAnimation
        val signal = remember { CancellationSignal() }
        var showing by remember { mutableStateOf<NexusControlAnimation.Proposal?>(null) }
        var project by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(true) }
        var error by remember { mutableStateOf("") }
        var confirm by remember { mutableStateOf(false) }
        DisposableEffect(Unit) { onDispose { signal.cancel() } }
        LaunchedEffect(Unit) {
            try {
                val wire = requireNotNull(intent.getStringExtra("brief_json"))
                showing = withContext(Dispatchers.IO) {
                    exchange.inspect(applicationContext, principal, wire, sharing, signal)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                error = if (sharing) "No exact deliverable. Check this signed brief, its saved plan and retained Animation result."
                    else "Check the project signature and constraints, a named Astra project, the retained Animation edition and every dependency."
            } finally { busy = false }
        }
        ControlLibraryPane(if (sharing) "Deliver this animation?" else "Control · Animation brief",
            if (sharing) "Two read-only items · 15 minutes" else "Prepare only · no read, production or training grant") {
            if (busy) Text("Checking the exact project and sources…")
            if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            showing?.let { review ->
                val request = review.request
                val q = request.body
                val result = review.result
                Text(request.project + " · " + q.getString("name") + " · revision " + request.version,
                    style = MaterialTheme.typography.titleMedium)
                Text(q.getString("engine") + " " + q.getString("engineVersion") + " · " + q.getString("target"))
                Text("Scope: " + q.getString("scope") + "\nUsage: " + q.getString("usage"))
                Text("Project signing key · " + request.key + "\nBrief · " + request.digest +
                    "\nAnimation edition · " + review.edition.revision)
                Text("Acceptance: " + q.getString("acceptance"))
                val format = if (request.timed) "QuickTime · PNG + stereo PCM" else "Silent APNG"
                Text(format + " · " + q.getInt("fps") + " fps · learned grid · no engine or quality approval")
                request.staging?.takeIf { it.assets.isNotEmpty() }?.let { staged ->
                    Text("Previously delivered assets", style = MaterialTheme.typography.titleMedium)
                    Text("Approve their use in this sequence only. This doesn’t renew an earlier read grant, share the source files again or let Nexus train on them.")
                    for ((id, input) in staged.assets) {
                        Text(input.getString("profile") + " · slot " + input.getString("slot") + " · revision " +
                            input.getInt("revision") + "\nOutput " + input.getString("sha256") + "\nReceipt " + id)
                        Text(input.getString("license") + " · " + input.getString("provenance"))
                    }
                    if (staged.assets.values.any { it.get("profile") == "E03" })
                        Text("This can display the observed surface and parts of its baked texture, including the background.")
                    if (staged.assets.values.any { it.get("profile") == "E06" })
                        Text("This includes the previously delivered vocal performance. Check permission for this use; no voice imitation is authorized.")
                    val placements = remember(staged) { q.getJSONArray("placements").toString(2) }
                    var start by remember(staged) { mutableIntStateOf(0) }
                    Text("Placement and cue details · " + staged.projection)
                    Text(placements.substring(start, minOf(start + 2048, placements.length)), style = MaterialTheme.typography.bodySmall)
                    if (placements.length > 2048) Row {
                        TextButton(enabled = start > 0, onClick = { start -= 2048 }) { Text("Previous") }
                        TextButton(enabled = start + 2048 < placements.length, onClick = { start += 2048 }) { Text("More details") }
                    }
                }
                request.feedback?.let { f ->
                    Text("Correct only shot " + (request.shots.indexOfFirst { it.id == f.getString("shot") } + 1) +
                        " · prior asset " + f.getString("asset") + "\nIntegration " + f.getString("integration"))
                    f.optJSONObject("repair")?.let { bound ->
                        val area = E04Repair.read(bound)
                        Text("Only parent pixels x " + area.left + "–" + (area.right-1) + ", y " + area.top +
                            "–" + (area.bottom-1) + " during frames " + area.first + "–" + (area.until-1) +
                            " of that shot can change. Other pixels must match the parent.")
                        area.threshold?.let { minimum -> Text("Further narrow to learned edit scores ≥ " + minimum + " / 255.") }
                    }
                    Text("Observed: " + f.getString("observed") + "\nDiagnostics: " + f.getString("diagnostics") +
                        "\nViolated: " + f.getString("violated") + "\nCorrection: " + f.getString("correction"))
                }
                Text("Shot list · appearance recall " + q.getDouble("recall"))
                if (q.has("motionClock")) Text("Motion uses the complete shot clock. Repeated studies must agree wherever they overlap.")
                request.shots.forEachIndexed { index, shot ->
                    Text("${index + 1} · ${shot.frames} frames · ${shot.instruction}\n" +
                        shot.from.joinToString() + " → " + shot.to.joinToString() + if (shot.ease) " · eased" else " · linear")
                    shot.focus?.let { Text("Track layer " + it + ". Aim values are offsets from its moving center.") }
                    shot.transport?.let { Text("Follow features between the placed drawings at " + it.strength + "% strength. Matches and motion are not independently qualified.") }
                    if (shot.cameraKeys.isNotEmpty()) {
                        var key by remember(shot) { mutableIntStateOf(0) }
                        val entry=shot.cameraKeys[key]
                        Text("Camera key " + (key+1) + " / " + shot.cameraKeys.size +
                            " · frame " + entry.frame + "\n" + entry.pose.joinToString())
                        if (shot.cameraKeys.size>1) Row {
                            TextButton(enabled=key>0,onClick={key--}) { Text("Previous key") }
                            TextButton(enabled=key<shot.cameraKeys.lastIndex,onClick={key++}) { Text("Next key") }
                        }
                    }
                }
                for (source in request.sources) Text(source.getString("profile") + " · " + source.getString("namespace") +
                    "\n" + source.getString("revision") + " · " + source.getString("sha256") +
                    "\n" + source.getString("license") + " · " + source.getString("provenance"))
                if (result != null) {
                    Text("Astra project · " + review.local.single().second)
                    val asset = checkNotNull(review.output)
                    Text("${result.codec.w} × ${result.codec.h} · ${result.codec.count} frames · ${asset.length} bytes" +
                        "\n" + asset.digest + "\nOut-of-view samples before any protected pixels are restored: " + result.record.getLong("coverageGaps"))
                    AnimationPlayback(review.edition, result.record.getString("plan"), 0, !busy, expectedSaved = result.saved,
                        expectedSelection = checkNotNull(review.selection))
                    Text("Control can read the displayed output and signed editable shot list, including this brief, camera, exact dependency IDs and hashes, generation evidence and limitations. No originals, model bytes, write access or permission to train.")
                } else {
                    Text(if (review.accepted) "Reopen the same private plan" else "Choose the destination in Astra")
                    for ((local, name) in review.local) OutlinedButton(enabled = !busy, onClick = { project = local }) {
                        Text((if (project == local) "Selected · " else "") + name + " · " + local.take(10))
                    }
                    Text("Confirm your rights to these sources and the mapping to this Control project. Nexus saves a private plan. Generate separately in Animation.")
                }
                Button(enabled = !busy && (sharing || project.isNotBlank()), onClick = { confirm = true }) {
                    Text(if (sharing) "Review read access" else "Review private plan")
                }
                if (confirm) AlertDialog(
                    onDismissRequest = { confirm = false },
                    title = { Text(if (sharing) "Allow these two reads?" else "Save this plan in Astra?") },
                    text = { Text(request.project + " · " + request.digest.take(12) + "\n" +
                        if (sharing) "Control receives read access to this result and editable timeline for 15 minutes."
                        else "Project: " + review.local.single { it.first == project }.second + ". Open Animation without running it.") },
                    confirmButton = { TextButton(onClick = {
                        confirm = false
                        busy = true
                        error = ""
                        scope.launch {
                            try {
                                scopeReady()
                                if (sharing) {
                                    deliver { expiry ->
                                        val items = exchange.share(applicationContext, review, signal)
                                        signal.throwIfCanceled()
                                        grants.issueRead(principal, items, expiry)
                                    }
                                } else {
                                    val key = withContext(Dispatchers.IO) {
                                        signal.throwIfCanceled()
                                        exchange.accept(applicationContext, review, project)
                                    }
                                    scopeReady()
                                    startActivity(Intent(this@NexusControlLibraryConsentActivity, NexusAnimationSequenceActivity::class.java)
                                        .setData(NexusPrivateReviewSource.uri(applicationContext, review.edition))
                                        .putExtra("project", project).putExtra("plan", key))
                                    setResult(Activity.RESULT_OK, Intent().putExtra("contract", NexusControlLibraryProvider.CONTRACT)
                                        .putExtra("brief", request.digest).putExtra("state", "private-plan-retained"))
                                    finish()
                                }
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { error = "No access returned. Reopen this exact brief to resume." }
                            finally { busy = false }
                        }
                    }) { Text(if (sharing) "Allow read access" else "Save and direct") } },
                    dismissButton = { TextButton(onClick = { confirm = false }) { Text("Back") } }
                )
            }
            TextButton(onClick = { signal.cancel(); finish() }) { Text("Cancel") }
        }
    }

    /** Local indexed discovery, followed by an independently verified exact
     * selection. Neither the query nor any unselected metadata leaves Nexus. */
    @Composable private fun OriginalConsent(){
        val scope=rememberCoroutineScope()
        var name by remember{mutableStateOf("")};var query by remember{mutableStateOf("")}
        var offset by remember{mutableIntStateOf(0)};var selection by remember{mutableStateOf<NexusRegistry.Item?>(null)}
        var rows by remember{mutableStateOf<List<NexusRegistry.Item>>(emptyList())}
        var busy by remember{mutableStateOf(false)};var error by remember{mutableStateOf("")};var confirm by remember{mutableStateOf(false)}
        val pageSize=48
        LaunchedEffect(query,offset){
            if(query.isBlank()){rows=emptyList();return@LaunchedEffect}
            busy=true;error=""
            try{rows=withContext(Dispatchers.IO){NexusRegistry(applicationContext).searchPage(query,offset,pageSize)}}
            catch(e:CancellationException){throw e}catch(_:Exception){error="The local Library index could not be read."}
            finally{busy=false}
        }
        ControlLibraryPane("Share a Library original","Read only · 15 minutes"){
            Text("Search and choose an exact registered file. Control sees only your chosen revision; this is not blanket Library access.")
            OutlinedTextField(name,{name=it},label={Text("Filename")},singleLine=true,enabled=!busy,modifier=Modifier.fillMaxWidth())
            TextButton(enabled=!busy&&name.isNotBlank(),onClick={offset=0;query=name.trim();selection=null}){Text("Find originals")}
            if(busy)Text("Checking…")
            if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
            rows.forEach{item->OutlinedButton(enabled=!busy,onClick={selection=item},modifier=Modifier.fillMaxWidth()){
                Text((if(selection?.locationId==item.locationId)"Selected · " else "")+ControlApprovalDetails.label(item.displayName)+" · "+item.length+" bytes · "+item.sha256.take(12))}}
            Row(horizontalArrangement=Arrangement.spacedBy(12.dp)){
                TextButton(enabled=!busy&&offset>0,onClick={offset=(offset-pageSize).coerceAtLeast(0)}){Text("Previous")}
                TextButton(enabled=!busy&&rows.size==pageSize,onClick={offset+=pageSize}){Text("Next")}
            }
            Button(enabled=!busy&&selection!=null,onClick={confirm=true}){Text("Review exact original")}
            TextButton(onClick={finish()}){Text("Cancel")}
        }
        if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text("Allow this exact original?")},text={
            val item=checkNotNull(selection);Text(ControlApprovalDetails.label(item.displayName)+"\nSHA-256 "+item.sha256+"\n"+item.length+" bytes\nRead only; no write, training or unrelated media access.")
        },confirmButton={TextButton(onClick={
            val item=checkNotNull(selection);confirm=false;busy=true;scope.launch{
                try{
                    val pin=withContext(Dispatchers.IO){val call=kotlin.coroutines.coroutineContext;NexusControlSources.independent(applicationContext,item){call.ensureActive()}}
                    val approved=ControlItem(pin.itemId,pin.revision,pin.sha256,pin.bytes,pin.type,pin.json().toString())
                    deliver{expiry->grants.issueRead(principal,listOf(approved),expiry)}
                }catch(e:CancellationException){throw e}catch(_:Exception){error="The exact original is no longer verifiable. No access granted."}finally{busy=false}
            }
        }){Text("Allow read access")}},dismissButton={TextButton(onClick={confirm=false}){Text("Back")}})
    }

    @Composable private fun ReadConsent() {
        val scope = rememberCoroutineScope()
        var choices by remember { mutableStateOf<List<NexusControlSources.Pin>>(emptyList()) }
        var page by remember { mutableIntStateOf(0) }
        var character by remember { mutableStateOf<NexusControlSources.Pin?>(null) }
        var prepared by remember { mutableStateOf<NexusControlKnowledge.Offer?>(null) }
        var preparing by remember { mutableStateOf<CancellationSignal?>(null) }
        val pending = remember { AtomicReference<NexusControlSources.Pin?>(null) }
        fun retirePrepared() {
            pending.getAndSet(null)?.let { NexusControlKnowledge.abandon(noBackupFilesDir, it) }
            if (prepared != null) character = null
            prepared = null
        }
        DisposableEffect(Unit) {
            onDispose {
                preparing?.cancel()
                pending.getAndSet(null)?.let { NexusControlKnowledge.abandon(noBackupFilesDir, it) }
            }
        }
        var original by remember { mutableStateOf<NexusRegistry.Item?>(null) }
        var search by remember { mutableStateOf("") }
        var matches by remember { mutableStateOf<List<NexusRegistry.Item>>(emptyList()) }
        var busy by remember { mutableStateOf(true) }
        var error by remember { mutableStateOf("") }
        var confirm by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            try { choices = withContext(Dispatchers.IO) { NexusControlSources.choices(applicationContext) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "Nexus couldn’t read the retained Character list." }
            finally { busy = false }
        }
        ControlLibraryPane("Share selected Character knowledge", "Read only · 15 minutes") {
            Text("Control will get only the exact Character revision and any original you explicitly select here. This does not grant Library browsing or permission to write.")
            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            if (busy) Text("Checking Nexus…")
            ControlLibraryKnowledgePicker(!busy) { selected ->
                retirePrepared()
                character = null; original = null; matches = emptyList(); error = ""
                val signal = CancellationSignal()
                preparing = signal
                busy = true
                scope.launch {
                    val notTransferred = AtomicReference<NexusControlSources.Pin?>(null)
                    try {
                        val reviewed = withContext(Dispatchers.IO) {
                            NexusControlKnowledge.prepare(applicationContext, selected, signal)
                                .also { notTransferred.set(it.pin) }
                        }
                        signal.throwIfCanceled()
                        pending.set(reviewed.pin)
                        notTransferred.set(null)
                        prepared = reviewed
                        character = reviewed.pin
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = if (signal.isCanceled) "Preparation stopped. No access granted."
                        else "This Character could not be verified as a self-contained signed revision within the phone allowance. No access granted." }
                    catch (_: LinkageError) { error = "This runtime cannot prepare a signed Character. No access granted." }
                    finally {
                        notTransferred.getAndSet(null)?.let { NexusControlKnowledge.abandon(noBackupFilesDir, it) }
                        preparing = null; busy = false
                    }
                }
            }
            preparing?.let { signal -> TextButton(onClick = { signal.cancel() }) { Text("Stop preparation") } }
            if (!busy && choices.isEmpty() && error.isEmpty()) Text("No separate first-edition Character files are retained.")
            if (choices.isNotEmpty()) Text("First editions",style=MaterialTheme.typography.titleSmall)
            if (choices.size > 12) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TextButton(enabled = !busy && page > 0, onClick = { page = (page - 1).coerceAtLeast(0) }) { Text("Previous") }
                    TextButton(enabled = !busy && (page + 1) * 12 < choices.size,
                        onClick = { page = (page + 1).coerceAtMost((choices.size - 1) / 12) }) { Text("Next") }
                }
                Text("Characters " + (page * 12 + 1) + " to " + minOf(choices.size, (page + 1) * 12) +
                    " of " + choices.size)
            }
            choices.subList(page * 12, minOf(choices.size, (page + 1) * 12)).forEach { pin ->
                OutlinedButton(enabled = !busy, onClick = {
                    retirePrepared()
                    character = pin
                    original = null
                    matches = emptyList()
                }, modifier = Modifier.fillMaxWidth()) {
                    Text((if (character == pin) "Selected: " else "") + pin.label + " · " + pin.revision.take(12))
                }
            }
            character?.let { active ->
                Text("Selected: " + active.label + " · revision " + active.revision.take(12))
                if (active.knowledge != null) {
                    val offer = checkNotNull(prepared)
                    require(offer.pin == active)
                    Text(ControlApprovalDetails.label(offer.facts.title) + "\nRevision " + active.revision +
                        "\nProject " + (offer.project?.let { ControlApprovalDetails.label(it) }?.ifBlank { "Unassigned" } ?: "Not recorded") +
                        "\nSigned manifest " + offer.facts.manifest + "\nPortable SHA-256 " + active.sha256 +
                        "\n" + active.bytes + " bytes · " + offer.facts.evidence + " signed evidence roots")
                    Text("The file includes its signed identity, embedded depictions, studies, mechanisms and evidence. Review your rights to all of it. No extra originals, model access, write authority or permission to learn.")
                    TextButton(enabled = !busy,onClick = { retirePrepared() }) { Text("Discard prepared file") }
                } else {
                Text("Related original (optional)", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(search, { search = it.take(100) }, label = { Text("Search registered files by name") },
                    singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
                OutlinedButton(enabled = !busy && search.trim().length >= 2, onClick = {
                    val query = search.trim()
                    busy = true
                    error = ""
                    scope.launch {
                        try {
                            matches = withContext(Dispatchers.IO) { NexusRegistry(applicationContext).search(query, 24) }
                            if (matches.isEmpty()) error = "No registered original matched."
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { error = "Library search failed." }
                        finally { busy = false }
                    }
                }) { Text("Find originals") }
                matches.forEach { item ->
                    OutlinedButton(enabled = !busy, onClick = { original = item }, modifier = Modifier.fillMaxWidth()) {
                        Text((if (original?.locationId == item.locationId) "Selected: " else "") +
                            ControlApprovalDetails.label(item.displayName) + " · location " + item.locationId + " · " + item.sha256.take(12))
                    }
                }
                original?.let { row ->
                    Text("Related original: " + ControlApprovalDetails.label(row.displayName) + " · location " + row.locationId)
                    TextButton(onClick = { original = null }, enabled = !busy) { Text("Remove original from scope") }
                }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(enabled = !busy && character != null, onClick = { confirm = true }) { Text("Review read access") }
                TextButton(onClick = { finish() }) { Text("Cancel") }
            }
        }
        if (confirm) AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Allow these exact files?") },
            text = { Text(checkNotNull(character).let { it.label + "\nRevision " + it.revision.take(12) } +
                (prepared?.let { "\nPortable SHA-256 " + it.pin.sha256 + "\nIncludes the signed Character and its embedded evidence. Not authorization to train." } ?: "") +
                (original?.let { "\n\n" + ControlApprovalDetails.label(it.displayName) + "\nLocation " +
                    it.locationId + " · SHA-256 " + it.sha256.take(12) } ?: "") +
                "\n\nRead access expires in 15 minutes and can be revoked in Nexus. No write permission is granted.",
                modifier = Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = {
                confirm = false
                val selected = checkNotNull(character)
                val related = original
                busy = true
                error = ""
                scope.launch {
                    try {
                        val pins = withContext(Dispatchers.IO) {
                            val call = kotlin.coroutines.coroutineContext
                            val live = { call.ensureActive() }
                            if (related == null) {
                                NexusControlSources.verify(applicationContext, selected, live)
                                listOf(selected)
                            } else listOf(selected, NexusControlSources.related(applicationContext, selected, related, live))
                        }
                        val items = pins.map { pin ->
                            ControlItem(pin.itemId, pin.revision, pin.sha256, pin.bytes, pin.type, pin.json().toString())
                        }
                        deliver { expiresAt ->
                            grants.issueRead(principal, items, expiresAt).also { pending.compareAndSet(selected, null) }
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = "Nexus couldn’t verify the selected revision or original. No access was granted." }
                    finally { busy = false }
                }
            }) { Text("Allow read access") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Back") } }
        )
    }

    @Composable private fun WriteConsent() {
        val scope = rememberCoroutineScope()
        var project by remember { mutableStateOf(exactWriteProject?:"") }
        var trust by remember { mutableStateOf<String?>(null) }
        var busy by remember { mutableStateOf(false) }
        var confirm by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf("") }
        val selectTrust = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                busy = true
                error = ""
                trust = null
                scope.launch {
                    try {
                        trust = withContext(Dispatchers.IO) {
                            val raw = NexusNativeMigration.readText(applicationContext, uri, CancellationSignal(), 256 shl 10)
                            NexusNativeDocumentSession.validatedTrust(raw).toString()
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = "Select a valid public Asterion trust document, not a private key." }
                    finally { busy = false }
                }
            }
        }
        ControlLibraryPane("Allow one new Control artifact", "Create only · 15 minutes") {
            val exact=exactWrite
            Text(if(exact==null) "Control can add one validated Knowledge file under the older 32 MiB grant. It cannot replace an existing file or gain read access."
                else "Control can add this one exact ${exact.profile} Knowledge file to its dedicated project collection. Revision ${exact.revision.take(12)} · ${exact.bytes} bytes · SHA-256 ${exact.sha256.take(12)}. It cannot replace an existing file or gain read access.")
            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            OutlinedTextField(project, { project = it.take(64) }, label = { Text("Control project ID") },
                enabled = !busy&&exactWriteProject==null, singleLine = true, modifier = Modifier.fillMaxWidth())
            if(exactWriteProject==null)Text("Use letters, numbers, underscores, or hyphens.")
            OutlinedButton(enabled = !busy, onClick = {
                selectTrust.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
            }) { Text(if (trust == null) "Select public signing trust" else "Replace selected signing trust") }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(enabled = !busy && trust != null && project.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")),
                    onClick = { confirm = true }) { Text("Review create access") }
                TextButton(onClick = { finish() }) { Text("Cancel") }
            }
        }
        if (confirm) AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Allow one new file?") },
            text = { Text("Control / " + project + "\nSigning trust " +
                NexusCorpusProtocol.digest(checkNotNull(trust)).take(12) +
                "\n\nNo overwrite or Library reading is allowed.") },
            confirmButton = { TextButton(onClick = {
                confirm = false
                val exact=exactWrite
                val write = ControlWrite(project, checkNotNull(trust), exact?.bytes?:(32L shl 20),exact?.pin())
                busy = true
                scope.launch {
                    try { deliver { expiresAt -> grants.issueWrite(principal, write, expiresAt) } }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = "Nexus couldn’t save the separate write approval." }
                    finally { busy = false }
                }
            }) { Text("Allow one creation") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Back") } }
        )
    }
}

/** Local-only revocation. Never accept a Control Intent or reveal a token. */
class NexusControlLibraryManageActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.decorView.filterTouchesWhenObscured = true
        setContent { NexusSkin {
            val store = remember { NexusControlGrants(noBackupFilesDir) }
            val scope = rememberCoroutineScope()
            var approvals by remember { mutableStateOf<List<ControlApproval>>(emptyList()) }
            var busy by remember { mutableStateOf(true) }
            var error by remember { mutableStateOf("") }
            var revoking by remember { mutableStateOf<ControlApproval?>(null) }
            var refresh by remember { mutableIntStateOf(0) }
            var saving by remember { mutableStateOf(false) }
            DisposableEffect(lifecycle) {
                val listener = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) refresh++
                }
                lifecycle.addObserver(listener)
                onDispose { lifecycle.removeObserver(listener) }
            }
            LaunchedEffect(refresh) {
                busy = true
                try {
                    approvals = withContext(Dispatchers.IO) { store.approvals() }
                    if (revoking !in approvals) revoking = null
                    error = ""
                }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    revoking = null
                    approvals = emptyList()
                    error = "Nexus couldn’t read its Control approvals."
                }
                finally { busy = false }
            }
            LaunchedEffect(approvals, busy, saving) {
                if (!busy && !saving) approvals.minOfOrNull { it.expiresAt }?.let { deadline ->
                    delay((deadline - System.currentTimeMillis()).coerceAtLeast(1L))
                    refresh++
                }
            }
            ControlLibraryPane("Control Library access", "Separate from embedded Asterion") {
                Text("Control starts a request from its own app. Nexus asks you to select the exact files or approve one separate creation.")
                Text("Revoking a scope stops new reads and future reads on open files. It cannot recall bytes Control already read.")
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                if (busy || saving) Text(if (saving) "Revoking access…" else "Checking approvals…")
                TextButton(enabled = !busy && !saving, onClick = { refresh++ }) { Text("Refresh approvals") }
                if (!busy && approvals.isEmpty() && error.isEmpty()) Text("No active Control approvals.")
                approvals.forEach { record ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp)) {
                            Text(if (record.write == null) "Read only" else "Control project",
                                style = MaterialTheme.typography.titleMedium)
                            Text(remember(record) { ControlApprovalDetails.summary(record) })
                            Text("Expires " + DateFormat.getTimeInstance().format(Date(record.expiresAt)) +
                                " · Approval " + record.id.take(12), style = MaterialTheme.typography.bodySmall)
                            TextButton(enabled = !busy && !saving, onClick = { revoking = record }) { Text("Revoke") }
                        }
                    }
                }
                TextButton(onClick = { finish() }) { Text("Done") }
            }
            revoking?.let { row ->
                AlertDialog(
                    onDismissRequest = { revoking = null },
                    title = { Text("Revoke this Control approval?") },
                    text = { Text(ControlApprovalDetails.summary(row) + "\n\nFuture access under this approval will stop. Nexus keeps the original files and any previously committed artifact.",
                        modifier = Modifier.verticalScroll(rememberScrollState())) },
                    confirmButton = { TextButton(enabled = !busy && !saving, onClick = {
                        revoking = null
                        saving = true
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { store.revokeId(row.id) }
                                approvals = approvals.filterNot { it.id == row.id }
                                refresh++
                            }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { error = "Nexus couldn’t revoke this approval." }
                            finally { saving = false }
                        }
                    }) { Text("Revoke access") } },
                    dismissButton = { TextButton(onClick = { revoking = null }) { Text("Cancel") } }
                )
            }
        } }
    }
}

@Composable
private fun ControlLibraryPane(title: String, subtitle: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        Text(subtitle, style = MaterialTheme.typography.labelLarge)
        HorizontalDivider()
        content()
    }
}

/** A mesh thumbnail alone is not sufficient disclosure of a full embedded image. */
@Composable
private fun TextureDisclosure(output: NexusCreativeMedia.Asset, enabled: Boolean): Boolean {
    var sample by remember(output) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var accepted by remember(output) { mutableStateOf(false) }
    var failed by remember(output) { mutableStateOf(false) }
    LaunchedEffect(output) {
        try {
            sample = withContext(Dispatchers.IO) {
                val w = output.format.getInt("textureWidth")
                val h = output.format.getInt("textureHeight")
                val options = android.graphics.BitmapFactory.Options().apply {
                    inScaled = false
                    inSampleSize = 1
                    while (maxOf(w, h) / inSampleSize > 768) inSampleSize *= 2
                }
                output.file.inputStream().use { source ->
                    source.channel.position(output.detail.getJSONObject("surface").getLong("pngOffset"))
                    requireNotNull(android.graphics.BitmapFactory.decodeStream(source, null, options))
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
        catch (_: OutOfMemoryError) { failed = true }
    }
    if (failed) Text("Cannot display the embedded image. Sharing is unavailable.", color = MaterialTheme.colorScheme.error)
    sample?.let {
        androidx.compose.foundation.Image(it.asImageBitmap(), "Full embedded texture, reduced for review",
            modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp))
        Row {
            androidx.compose.material3.Checkbox(accepted, { accepted = it }, enabled = enabled)
            Text(if (output.format.opt("skin")==true)
                "Allow this full-resolution generated texture, material and complete pivot rig to travel with the mesh."
            else "Allow the full-resolution left reference image to travel with this mesh, including the background.")
        }
    }
    return accepted && sample != null
}
