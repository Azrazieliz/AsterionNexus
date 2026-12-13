package com.asterion.nexus

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType

/** A resource choice belongs to the existing reviewed approval. Editing it
 * creates a different job identity; no preference can broaden a saved job. */
@Composable
internal fun NexusLearningStorageUi(value:String,onChange:(String)->Unit,enabled:Boolean) {
    val available=NexusPhoneBudget.spendable(LocalContext.current.noBackupFilesDir)
    Column {
        OutlinedTextField(value=value,onValueChange={text->
            if(text.length<=10&&text.all{it in '0'..'9'})onChange(text)
        },enabled=enabled,singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),
            label={Text("Private learning storage limit (MiB)")},
            isError=value.isNotEmpty()&&NexusCreatorSpans.fromMiB(value)==null,
            supportingText={Text("4 MiB minimum · ${available/(1L shl 20)} MiB after reserve")})
        Text("Covers retained samples and learning state. Review the same limit to resume a saved run; changing it creates a separate approval.")
    }
}
