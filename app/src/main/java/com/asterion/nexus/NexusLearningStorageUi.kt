package com.asterion.nexus

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A resource choice belongs to the existing reviewed approval. Editing it
 * creates a different job identity; no preference can broaden a saved job. */
@Composable
internal fun NexusLearningStorageUi(value:String,onChange:(String)->Unit,enabled:Boolean) {
    val context=LocalContext.current.applicationContext
    val current=NexusCreatorSpans.fromMiB(value)
    val standard=(NexusCreatorSpans.LEGACY_BYTES/(1L shl 20)).toString()
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column {
        Text(current?.let{"Private storage: up to ${NexusCreatorSpans.label(it)}"}
            ?:"Choose a valid private storage limit.",style=MaterialTheme.typography.bodyMedium,
            color=if(current==null)MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick={expanded=!expanded}){
            Text(if(expanded)"Hide storage options" else "Storage options")
        }
        if(expanded){
            val available by produceState<Long?>(null,context){
                val spendable=withContext(Dispatchers.IO){NexusPhoneBudget.spendable(context.noBackupFilesDir)}
                this.value=spendable
            }
            OutlinedTextField(value=value,onValueChange={text->
                if(text.length<=10&&text.all{it in '0'..'9'})onChange(text)
            },enabled=enabled,singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),
                label={Text("Storage limit in MiB")},isError=current==null,
                supportingText={Text(available?.let{"4 MiB minimum · ${it/(1L shl 20)} MiB available above the reserve"}
                    ?:"4 MiB minimum")})
            if(value!=standard)TextButton(enabled=enabled,onClick={onChange(standard)}){Text("Use standard limit")}
            Text("Use the same limit to resume a saved run. Changing it needs a separate approval.",
                style=MaterialTheme.typography.bodySmall)
        }
    }
}
