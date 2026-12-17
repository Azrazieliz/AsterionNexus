package com.asterion.nexus

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

private const val VISUAL_LIBRARY_PAGE = 50
private const val VISUAL_LIBRARY_MAX_START = 1_000_000

/** Browsing only reads bounded owner-visible local metadata. No bitmap is
 * decoded and no reservation, retained read or lesson is created here. */
@Composable
internal fun NexusVisualLessonLibraryPicker(close: () -> Unit, selected: (Uri, String) -> Unit) =
    VisualLibraryPicker(close,selected,null,null)

@Composable
internal fun NexusVisualLessonReservePicker(learningSha:String,close:()->Unit,
                                            selected:(List<NexusVisualLessonLibrary.Reserve>)->Unit) =
    VisualLibraryPicker(close,null,learningSha,selected)

@Composable
private fun VisualLibraryPicker(close:()->Unit,selected:((Uri,String)->Unit)?,
                                learningSha:String?,reserved:((List<NexusVisualLessonLibrary.Reserve>)->Unit)?) {
    val context = LocalContext.current.applicationContext
    var query by remember { mutableStateOf("") }
    var start by remember { mutableIntStateOf(0) }
    var shown by remember { mutableStateOf<List<NexusRegistry.Item>>(emptyList()) }
    var more by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var choices by remember(learningSha) { mutableStateOf<Map<String,NexusVisualLessonLibrary.Reserve>>(emptyMap()) }
    val reserving=learningSha!=null

    fun reload(offset: Int) {
        shown = emptyList()
        more = false
        loading = true
        failed = false
        start = offset
        retry++
    }

    LaunchedEffect(query, start, retry) {
        val phrase = query
        val offset = start
        try {
            if (phrase.isNotBlank()) delay(160)
            val page = NexusRetainedRead.await(8_000L) {
                val registry = NexusRegistry(context)
                val candidates = registry.searchDevicePage(phrase, offset, VISUAL_LIBRARY_PAGE, "Images")
                (candidates.size == VISUAL_LIBRARY_PAGE) to candidates.filter {
                    (if(learningSha==null)NexusVisualLessonLibrary.candidate(it)
                     else NexusVisualLessonLibrary.reserveCandidate(it,learningSha)) && registry.localPresent(it)
                }
            }
            if (page == null) failed = true else {
                more = page.first && offset < VISUAL_LIBRARY_MAX_START
                shown = page.second
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
        loading = false
    }

    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false,
        securePolicy = SecureFlagPolicy.SecureOn)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if(reserving)"Set aside Library pictures" else "Choose a Library picture",
                        Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
                    TextButton(onClick = close) { Text("Close") }
                }
                Text(if(reserving)"Choose unrelated PNG originals saved on this phone. They won’t be used for learning."
                    else "Choose a PNG or JPEG saved on this phone. Selecting a picture doesn’t start learning.",
                    style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(query, { next ->
                    if (next != query) {
                        query = next.take(256).replace("\u0000", "")
                        reload(0)
                    }
                }, modifier = Modifier.fillMaxWidth(), label = { Text("Search pictures") }, singleLine = true)
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (failed) {
                    Text("Couldn’t open saved pictures.")
                    TextButton(onClick = { reload(start) }) { Text("Try again") }
                } else if (!loading && shown.isEmpty()) {
                    val formats=if(reserving)"PNG originals" else "PNG or JPEG originals"
                    Text(if(more || start>0)"No available "+formats+" on this page."
                         else "No available "+formats+" found.")
                }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(shown, key = { it.locationId }) { item ->
                        if(!reserving) {
                            TextButton(onClick={
                                selected?.invoke(NexusLibraryProvider.uriForLocalReceipt(context,item),item.displayName)
                            },enabled=!loading,modifier=Modifier.fillMaxWidth()) {
                                Text(item.displayName,Modifier.fillMaxWidth(),maxLines=2,overflow=TextOverflow.Ellipsis)
                            }
                        } else {
                            val key=item.registeredSelectionKey()
                            val saved=choices[item.sha256]
                            val checked=saved?.exactKey==key
                            // A same-digest file in another folder can never
                            // silently replace the exact checked receipt.
                            val canToggle=!loading && (checked || (saved==null &&
                                choices.size<NexusVisualLessonSource.MAX_RESERVED_ORIGINALS))
                            Row(Modifier.fillMaxWidth().toggleable(checked,enabled=canToggle,role=Role.Checkbox) { include ->
                                if(include) {
                                    if(choices[item.sha256]==null && choices.size<NexusVisualLessonSource.MAX_RESERVED_ORIGINALS)
                                        choices=choices+(item.sha256 to NexusVisualLessonLibrary.Reserve(
                                            NexusLibraryProvider.uriForLocalReceipt(context,item),key,item.sha256,item.displayName))
                                } else if(choices[item.sha256]?.exactKey==key)choices=choices-item.sha256
                            }.padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically,
                                horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                                Checkbox(checked=checked,onCheckedChange=null,enabled=canToggle)
                                Text(item.displayName,Modifier.weight(1f),maxLines=2,overflow=TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                if (!loading && !failed && (start > 0 || more)) Row {
                    if (start > 0) TextButton(onClick = { reload(start - VISUAL_LIBRARY_PAGE) }) { Text("Previous") }
                    if (more) TextButton(onClick = { reload(start + VISUAL_LIBRARY_PAGE) }) { Text("More pictures") }
                }
                if(reserving)Row(verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    Button(onClick={reserved?.invoke(choices.values.toList())},enabled=choices.isNotEmpty(),
                        modifier=Modifier.weight(1f)) { Text("Set aside "+choices.size+" selected") }
                    if(choices.isNotEmpty())TextButton(onClick={choices=emptyMap()}) { Text("Clear") }
                }
            }
        }
    }
}
