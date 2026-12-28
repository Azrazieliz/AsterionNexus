package com.asterion.nexus

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONObject

@Composable internal fun NexusAudioMethodologyPicker(rows:List<JSONObject>,selected:JSONObject?,missing:Boolean,
                                                     enabled:Boolean,choose:(JSONObject?)->Unit){
    var open by remember{mutableStateOf(false)}
    if(missing)Text("The exact saved Methodology is unavailable. Select a replacement or explicitly continue without one.",color=MaterialTheme.colorScheme.error)
    OutlinedButton(enabled=enabled,onClick={open=true}){
        Text(selected?.let{NexusVisualKnowledge.label(it)}?:if(missing)"Select replacement Methodology" else "Methodology · independent")
    }
    if(open)AlertDialog(onDismissRequest={open=false},title={Text("Choose a Methodology")},text={
        Column(Modifier.heightIn(max=300.dp).verticalScroll(rememberScrollState())){
            TextButton(onClick={choose(null);open=false}){Text("Independent production")}
            for(row in rows)TextButton(onClick={choose(row);open=false}){Text(NexusVisualKnowledge.label(row))}
            if(rows.isEmpty())Text("No retained source-procedure Methodology available.")
        }
    },confirmButton={TextButton(onClick={open=false}){Text("Close")}})
}
