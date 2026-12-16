package com.asterion.nexus

import android.content.Intent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle

@Composable
internal fun NexusCharacterWorkbookDialog(
    owner: ComponentActivity,
    controller: NexusCharacterWorkbook,
    choose: () -> Unit,
    taxonomy: () -> Unit,
) {
    val current by controller.state.collectAsState()
    val step = current ?: return
    fun close() = controller.dismiss(step)
    when (step) {
        is NexusCharacterWorkbook.Picking -> return
        is NexusCharacterWorkbook.Reading, is NexusCharacterWorkbook.Saving -> {
            val saving = step is NexusCharacterWorkbook.Saving
            AlertDialog(onDismissRequest = { close() },
                title = { Text(if (saving) "Saving character references" else "Checking the workbook") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(if (saving) "Checking relationships and reconciling Fusion. Wait for the result."
                            else "Nothing is imported until you approve the rows.", Modifier.padding(top = 12.dp))
                    }
                },
                confirmButton = {
                    if (!saving) TextButton(onClick = { close() }) { Text("Cancel") }
                })
        }
        is NexusCharacterWorkbook.Notice -> AlertDialog(
            onDismissRequest = { close() },
            title = { Text(step.title) },
            text = { Text(step.detail, Modifier.verticalScroll(rememberScrollState())) },
            dismissButton = {
                if (step.action != NexusCharacterWorkbook.Action.CLOSE)
                    TextButton(onClick = { close() }) { Text("Close") }
            },
            confirmButton = {
                when (step.action) {
                    NexusCharacterWorkbook.Action.CHOOSE -> TextButton(onClick = {
                        if (close()) choose()
                    }) { Text("Choose workbook") }
                    NexusCharacterWorkbook.Action.TAXONOMY -> TextButton(onClick = {
                        if (close()) taxonomy()
                    }) { Text("Open Taxonomy") }
                    NexusCharacterWorkbook.Action.K07 -> TextButton(onClick = {
                        try {
                            owner.startActivity(Intent(owner, NexusNativeMigrationActivity::class.java))
                            close()
                        } catch (_: Exception) {
                            Toast.makeText(owner, "K07 status is unavailable.", Toast.LENGTH_LONG).show()
                        }
                    }) { Text("K07 migration and status") }
                    NexusCharacterWorkbook.Action.CLOSE -> TextButton(onClick = { close() }) { Text("Close") }
                }
            })
        is NexusCharacterWorkbook.Review -> {
            val book = step.workbook
            var expanded by remember(step) { mutableStateOf<String?>(null) }
            var flaggedOnly by remember(step) { mutableStateOf(false) }
            Dialog(onDismissRequest = { close() }) {
                Surface(shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        LazyColumn(Modifier.weight(1f, fill = false)) {
                            item {
                                Text("Review character references", Modifier.semantics { heading() },
                                    style = MaterialTheme.typography.titleLarge)
                                Text(book.name, Modifier.padding(vertical = 8.dp))
                                Text("Characters: ${book.entries.size} · Transformations: ${book.transformations} · Flagged for review: ${book.flagged.size}")
                                if (book.skipped > 0) Text("Rows without an ID or name skipped: ${book.skipped}.")
                                Text("Merge this snapshot into local Knowledge. Existing values win conflicts. Aliases, features and missing details can be added to existing IDs. Flagged rows aren’t approvals.",
                                    Modifier.padding(top = 8.dp))
                                Text("Series and parent links are checked when saving. No training or upload.",
                                    Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
                                if (book.flagged.isNotEmpty() && book.flagged.size < book.entries.size) {
                                    TextButton(onClick = { expanded = null; flaggedOnly = !flaggedOnly }) {
                                        Text(if (flaggedOnly) "See all rows" else "Inspect flagged rows")
                                    }
                                    if (flaggedOnly) Text("Preview filter only. Merge includes all rows.")
                                }
                            }
                            items(if (flaggedOnly) book.flagged else book.entries, key = { it.id }) { row ->
                                val open = expanded == row.id
                                HorizontalDivider()
                                Column(Modifier.fillMaxWidth().semantics {
                                    stateDescription = if (open) "Expanded" else "Collapsed"
                                }.clickable(onClickLabel = if (open) "Hide details" else "Show details") {
                                    expanded = if (open) null else row.id
                                }.padding(vertical = 12.dp)) {
                                    Text(row.name, style = MaterialTheme.typography.titleMedium)
                                    Text(listOf(row.id, row.series, row.type).filter(String::isNotBlank).joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall)
                                    if (row.flagged) Text("Needs review", color = MaterialTheme.colorScheme.primary)
                                    if (open) Text(remember(row) { row.details() },
                                        Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = { close() }) { Text("Cancel") }
                            Button(onClick = {
                                if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                                    controller.approve(owner, step)
                            }) { Text("Merge all ${book.entries.size}") }
                        }
                    }
                }
            }
        }
    }
}
