package com.asterion.nexus

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal data class NexusSelectionAction(val label:String,val enabled:Boolean=true,val run:()->Unit)

/** The selection owns this surface, not the immersive navigation timeout.
 * Keep the primary action reachable on a narrow phone without scrolling a
 * row of controls. Changing selection closes its menu; it cannot switch
 * the target of an already-displayed confirmation. */
@Composable
internal fun NexusSelectionBar(key:String,caption:String,modifier:Modifier=Modifier,
    primary:NexusSelectionAction?,options:List<NexusSelectionAction>,onClear:()->Unit){
    var menu by remember(key){mutableStateOf(false)}
    NexusFloatingPill(modifier){
        NexusFloatingAction("Close","Clear selection",onClear)
        Text(caption,Modifier.weight(1f).padding(end=4.dp),fontSize=12.sp,
            color=NexusVisual.text,maxLines=2,overflow=TextOverflow.Ellipsis)
        primary?.let{command->
            TextButton(onClick=command.run,enabled=command.enabled,
                modifier=Modifier.heightIn(min=48.dp)){
                Text(command.label,maxLines=2,overflow=TextOverflow.Ellipsis)
            }
        }
        if(options.isNotEmpty())Box{
            NexusFloatingAction("More","More selection actions"){menu=true}
            DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                options.forEach{command->
                    DropdownMenuItem(text={Text(command.label)},enabled=command.enabled,onClick={
                        menu=false
                        command.run()
                    })
                }
            }
        }
    }
}
