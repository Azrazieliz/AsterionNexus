package com.asterion.nexus

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal const val NEXUS_HOME_SHELVES = "Home:Shelves"

internal object NexusHomeStartScroll {
    fun awaitingContent(historyChecking:Boolean,showRecent:Boolean,historyEmpty:Boolean,recentPending:Boolean)=
        historyChecking||(showRecent&&historyEmpty&&recentPending)

    // Save geometry only. The previous permission epoch's filenames, panes
    // and tap targets are never held while replacement content is checked.
    fun minimumHeight(settledDp:Float,awaitingContent:Boolean)=if(awaitingContent)settledDp else 0f
    fun measuredHeight(settledDp:Float,measuredDp:Float,awaitingContent:Boolean,opening:Boolean)=
        if(awaitingContent||opening)settledDp else measuredDp
}

/** Daily starting point, not another dashboard. All entries use the existing
 * Library, link review, and exact reading/playback continuation paths. */
@Composable
internal fun NexusHomeStart(
    modifier: Modifier,
    options: @Composable () -> Unit,
    route: (String) -> Unit,
    addLink: () -> Unit,
    continuing: List<Pair<NexusRegistry.Continuation, Boolean>>,
    checking: Boolean,
    opening: Boolean,
    issue: String?,
    retry: () -> Unit,
    recent: Result<NexusRegistry.Item?>?,
    showRecent: Boolean,
    resume: (NexusRegistry.Continuation, Boolean) -> Unit,
    continuationDetails: (NexusRegistry.Continuation) -> Unit,
    openRecent: (NexusRegistry.Item, NexusCopyChoice) -> Unit,
) {
    var expandContinue by rememberSaveable { mutableStateOf(false) }
    var settledHeight by rememberSaveable { mutableFloatStateOf(0f) }
    val density = LocalDensity.current
    val awaitingContent = NexusHomeStartScroll.awaitingContent(checking,showRecent,continuing.isEmpty(),recent==null)
    val minHeight = NexusHomeStartScroll.minimumHeight(settledHeight,awaitingContent)
    // verticalScroll clamps its position during measurement. Keep the floor
    // on its content (not on the viewport), then allow a genuinely shorter
    // refreshed history to determine its own scroll range.
    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp)
        .heightIn(min = minHeight.dp)
        .onSizeChanged { size ->
            settledHeight = NexusHomeStartScroll.measuredHeight(
                settledHeight,with(density){size.height.toDp().value},awaitingContent,opening)
        }) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Nexus", Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.headlineMedium)
            options()
        }
        BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            val paired = maxWidth >= 260.dp * LocalDensity.current.fontScale
            @Composable fun Actions() {
                if (paired) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        HomeStartAction("Search Library", "Search", Modifier.weight(1f), prominent = true) { route("Library:Search") }
                        HomeStartAction("Add a link", "Add", Modifier.weight(1f), onClick = addLink)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        HomeStartAction("TeraBox", "Cloud", Modifier.weight(1f)) { route("Folders") }
                        HomeStartAction("On this phone", "Folder", Modifier.weight(1f)) { route("Library:DeviceFolders") }
                    }
                } else {
                    HomeStartAction("Search Library", "Search", prominent = true) { route("Library:Search") }
                    HomeStartAction("Add a link", "Add", onClick = addLink)
                    HomeStartAction("TeraBox", "Cloud") { route("Folders") }
                    HomeStartAction("On this phone", "Folder") { route("Library:DeviceFolders") }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { Actions() }
        }

        if (continuing.isNotEmpty() || checking || issue != null || opening) {
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Continue", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                if (continuing.size > 2)
                    TextButton(onClick = { expandContinue = !expandContinue }) {
                        Text(if (expandContinue) "Show less" else "Show more")
                    }
            }
            if (opening || (checking && continuing.isEmpty() && issue == null)) {
                Text(if (opening) "Checking original…" else "Checking history…",
                    color = NexusVisual.muted, style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp).height(2.dp))
            }
            if (issue != null) {
                Text(issue, color = NexusVisual.muted, style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = retry) { Text("Refresh history") }
            }
            if (continuing.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val rows = if (expandContinue) continuing else continuing.take(2)
                    rows.forEach { (entry, video) ->
                        // History may reorder while a finger is down. A
                        // different original must not inherit the row's click.
                        key(video, entry.uri(), entry.identity()) {
                            val marker = NexusMediaCaption.resumePosition(video, entry.position(), entry.total())
                            HomeStartFileRow(entry.name(), if (video) "video" else "book",
                                listOfNotNull(if (video) "Watching" else "Reading", marker).joinToString(" · "),
                                enabled = !opening, action = if (video) "Continue watching" else "Continue reading",
                                fileActions = { continuationDetails(entry) }) { resume(entry, video) }
                        }
                    }
                }
            }
        }

        // Quiet, local fallback: never stack the former media gallery ahead of
        // live history and never open a provider just to paint the start page.
        if (continuing.isEmpty() && showRecent && !checking) {
            val latest = recent?.getOrNull()
            if (latest != null) {
                Spacer(Modifier.height(18.dp))
                Text("Recently added on this phone", Modifier.semantics { heading() }.padding(bottom = 8.dp),
                    style = MaterialTheme.typography.titleMedium)
                val kind = when {
                    latest.mime.startsWith("image/") -> "image"
                    latest.mime.startsWith("video/") -> "video"
                    latest.mime.startsWith("audio/") -> "audio"
                    latest.mime == "application/pdf" -> "pdf"
                    latest.mime.contains("epub") || latest.mime.contains("comic") -> "book"
                    else -> "file"
                }
                key(latest.registeredSelectionKey()) {
                    HomeStartFileRow(latest.displayName, kind, null, enabled = !opening, action = "Open original",
                        fileActions = { openRecent(latest, NexusCopyChoice.ACTIONS) }) {
                        openRecent(latest, NexusCopyChoice.OPEN)
                    }
                }
            }
            if (latest == null && recent?.isFailure == true) {
                TextButton(onClick = { route("Library:DeviceFolders") }) { Text("Recent file unavailable · Browse device") }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun HomeStartAction(label: String, icon: String, modifier: Modifier = Modifier,
                            prominent: Boolean = false, onClick: () -> Unit) {
    val ink = if (prominent) NexusVisual.accent else NexusVisual.silver
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium,
        color = if (prominent) NexusVisual.raisedPanel else NexusVisual.panel,
        border = BorderStroke(1.dp, NexusVisual.border)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NexusActionMark(icon, ink, 19)
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun HomeStartFileRow(name: String, kind: String, detail: String?, enabled: Boolean,
                             action: String, fileActions: (() -> Unit)? = null, onClick: () -> Unit) {
    Surface(Modifier.fillMaxWidth(), color = NexusVisual.panel, shape = MaterialTheme.shapes.medium) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = action, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            NexusMediaGlyph(kind, NexusVisual.silver, Modifier.size(24.dp))
            Column(Modifier.weight(1f)) {
                Text(NexusMediaCaption.title(name), maxLines = 2,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                if (detail != null) Text(detail, color = NexusVisual.muted,
                    style = MaterialTheme.typography.bodySmall)
            }
            if (fileActions != null) IconButton(onClick = fileActions, enabled = enabled) {
                NexusActionMark("More", NexusVisual.silver, 20, "File actions for $name")
            }
        }
    }
}

/** Fixed bottom navigation for Home. Viewer chrome stays immersive. Labels
 * remain available with TalkBack, large text and no discovery gesture. */
@Composable
internal fun NexusHomeDock(library: () -> Unit, downloads: () -> Unit, automation: () -> Unit,
                           astra: () -> Unit, libraryMenu: @Composable () -> Unit,
                           astraMenu: @Composable () -> Unit) {
    Surface(color = NexusVisual.panel, contentColor = NexusVisual.text) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val wrapped = maxWidth < 300.dp * LocalDensity.current.fontScale
            Column(Modifier.fillMaxWidth().selectableGroup()) {
                HorizontalDivider(color = NexusVisual.border)
                @Composable fun RowScope.Library() {
                    Box(Modifier.weight(1f)) {
                        HomeDestination("Library", "Folder", true, Modifier.fillMaxWidth(), library)
                        libraryMenu()
                    }
                }
                @Composable fun RowScope.Downloads() =
                    HomeDestination("Downloads", "Download", false, Modifier.weight(1f), downloads)
                @Composable fun RowScope.Automation() =
                    HomeDestination("Automation", "Organise", false, Modifier.weight(1f), automation)
                @Composable fun RowScope.Astra() {
                    Box(Modifier.weight(1f)) {
                        HomeDestination("Astra", "Astra", false, Modifier.fillMaxWidth(), astra)
                        astraMenu()
                    }
                }
                if (wrapped) {
                    Row(Modifier.fillMaxWidth()) { Library(); Downloads() }
                    Row(Modifier.fillMaxWidth()) { Automation(); Astra() }
                } else {
                    Row(Modifier.fillMaxWidth()) { Library(); Downloads(); Automation(); Astra() }
                }
            }
        }
    }
}

@Composable
private fun HomeDestination(label: String, icon: String, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val tint = if (active) NexusVisual.accent else NexusVisual.silver
    Column(modifier.heightIn(min = 50.dp).semantics {
        if (active) stateDescription = "Selected"
    }.selectable(selected = active, onClick = onClick, role = Role.Tab)
        .padding(horizontal = 2.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        NexusActionMark(icon, tint, 19)
        Text(label, Modifier.padding(top = 3.dp), color = tint,
            style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
    }
}
